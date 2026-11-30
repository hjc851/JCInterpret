package jcinterpret.core.ctx

import jcinterpret.core.memory.stack.*
import jcinterpret.core.memory.stack.BinaryOperator.*
import jcinterpret.signature.TypeSignature

/**
 * What has been decided along a path. This is not a solver: a condition is only known if it, or its
 * negation, or the operands making it up, were decided before.
 */
class PathConditions private constructor(private val decisions: MutableMap<StackValue, Boolean>) {
    constructor(): this(mutableMapOf())

    fun copy() = PathConditions(decisions.toMutableMap())

    fun known(condition: StackValue): Boolean? {
        if (condition is ConcreteValue<*>) return condition.number().toInt() != 0
        if (condition is NotValue) return known(condition.value)?.not()

        val (canonical, sense) = canonical(condition)
        decisions[canonical]?.let { return it == sense }

        if (condition is BinaryOperationValue && condition.type == StackType.BOOLEAN) {
            if (condition.operator == AND || condition.operator == OR) {
                val l = known(condition.lhs)
                val r = known(condition.rhs)
                val deciding = condition.operator == OR
                if (l == deciding || r == deciding) return deciding
                if (l != null && r != null) return !deciding
            }
        }
        return null
    }

    fun learn(condition: StackValue, truth: Boolean, ctx: ExecutionContext) {
        if (condition is NotValue) return learn(condition.value, !truth, ctx)

        val (canonical, sense) = canonical(condition)
        decisions[canonical] = truth == sense

        if (condition !is BinaryOperationValue) return

        val lhs = condition.lhs
        val rhs = condition.rhs
        when (condition.operator) {
            AND -> if (truth) { learn(lhs, true, ctx); learn(rhs, true, ctx) }
            OR -> if (!truth) { learn(lhs, false, ctx); learn(rhs, false, ctx) }
            EQUALS -> if (lhs is ReferenceValue && rhs is StackNil) ctx.heapArea.decideNull(lhs, truth)
            INSTANCEOF -> if (truth && lhs is ReferenceValue) {
                ctx.heapArea.decideNull(lhs, false)
                val type = ctx.heapArea.classOf(rhs as ReferenceValue)
                Operators.narrow(ctx, lhs, type)
            }
            else -> {}
        }
    }

    /** Gives conditions that are equal, or each other's negation, the same form. */
    private fun canonical(condition: StackValue): Pair<StackValue, Boolean> {
        if (condition !is BinaryOperationValue) return condition to true

        val l = condition.lhs
        val r = condition.rhs
        fun form(lhs: StackValue, rhs: StackValue, op: BinaryOperator) = BinaryOperationValue(lhs, rhs, StackType.BOOLEAN, op)

        // Not so of floating point, where both a < b and a >= b may be false
        val total = listOf(l, r).none { it.type == StackType.FLOAT || it.type == StackType.DOUBLE }
        return when (condition.operator) {
            NOTEQUALS -> form(l, r, EQUALS) to false
            GREATER -> form(r, l, LESS) to true
            GREATEREQUALS -> if (total) form(l, r, LESS) to false else form(r, l, LESSEQUALS) to true
            LESSEQUALS -> if (total) form(r, l, LESS) to false else condition to true
            else -> condition to true
        }
    }
}
