package jcinterpret.comparison.iterative

import jcinterpret.core.memory.stack.*
import java.util.*

/**
 * Input read a byte at a time, from a buffer that a stream filled. Programs that read so work out the numbers
 * and characters they read themselves, which the others are given.
 *
 * Some look up what a byte stands for in a table, of digits or characters, which [lookups] gives: what was
 * read from an array at an index that is not known, by what it was read at.
 */
internal class Bytes(private val lookups: Map<SymbolicValue, StackValue> = emptyMap()) {
    private val raw = IdentityHashMap<Any, Boolean>()
    private val digits = IdentityHashMap<Any, Boolean>()

    /** Whether a value is worked out only from bytes that were read, and constants. */
    fun isRaw(value: Any?): Boolean = isRaw(value, 0)

    private fun isRaw(value: Any?, depth: Int): Boolean = depth < LIMIT && check(value, raw, depth + 1) { v, d ->
        when (v) {
            is SymbolicValue -> v.type == StackType.BYTE || isLookup(v, d)
            is CastValue -> isRaw(v.value, d)
            is NotValue -> isRaw(v.value, d)
            is BinaryOperationValue -> (isRaw(v.lhs, d) || isRaw(v.rhs, d)) && (v.lhs is ConcreteValue<*> || isRaw(v.lhs, d)) && (v.rhs is ConcreteValue<*> || isRaw(v.rhs, d)) &&
                // Once a number is read, what is worked out from it is not reading, other than more of its digits or its sign
                (!isNumber(v.lhs, d) && !isNumber(v.rhs, d) || extends(v, d))
            else -> false
        }
    }

    /** What a table gives for a byte or character that was read, not for a number. */
    private fun isLookup(value: SymbolicValue, depth: Int): Boolean {
        val index = lookups[value] ?: return false
        return castsOnly(index) && isRaw(index, depth)
    }

    private fun isNumber(value: StackValue, depth: Int) = (value.type == StackType.INT || value.type == StackType.LONG) && isRaw(value, depth) && hasDigits(value, depth)

    /** `n * 10`, `n * 10 + d`, or `-n`, of a number `n` and a digit `d`. */
    private fun extends(v: BinaryOperationValue, depth: Int): Boolean {
        val l = constant(v.lhs)
        val r = constant(v.rhs)
        return when (v.operator) {
            BinaryOperator.MUL -> l == 10L || r == 10L || l == -1L || r == -1L
            // `(n << 3) + (n << 1)` is `n * 10`
            BinaryOperator.LSHIFT -> r != null
            BinaryOperator.SUB -> l == 0L || r == 48L || !isNumber(v.rhs, depth)
            BinaryOperator.ADD -> timesTen(v.lhs) || timesTen(v.rhs) || !isNumber(v.lhs, depth) || !isNumber(v.rhs, depth)
            else -> false
        }
    }

    private fun timesTen(value: StackValue): Boolean = when (value) {
        is CastValue -> timesTen(value.value)
        is BinaryOperationValue -> value.operator == BinaryOperator.MUL && (constant(value.lhs) == 10L || constant(value.rhs) == 10L) ||
            value.operator == BinaryOperator.LSHIFT && constant(value.rhs) != null ||
            value.operator == BinaryOperator.ADD && timesTen(value.lhs) && timesTen(value.rhs)
        else -> false
    }

    /** A number or character that was read, as what it would have been had it been read as such. */
    fun read(value: Any?): StackType? {
        if (value !is StackValue || !isRaw(value)) return null
        return when (value.type) {
            StackType.CHAR, StackType.BYTE -> if (castsOnly(value)) value.type else null
            StackType.INT, StackType.LONG, StackType.SHORT -> if (hasDigits(value, 0)) value.type else null
            else -> null
        }
    }

    private fun castsOnly(value: StackValue): Boolean = when (value) {
        is SymbolicValue -> value.type == StackType.BYTE || lookups.containsKey(value)
        is CastValue -> castsOnly(value.value)
        else -> false
    }

    /**
     * Whether the arithmetic of reading a decimal number is in a value: a digit, `c - '0'`, `c & 15` or from a
     * table of them, or a number so far, `n * 10`.
     */
    private fun hasDigits(value: Any?, depth: Int): Boolean = depth < LIMIT && check(value, digits, depth) { v, d ->
        when (v) {
            is BinaryOperationValue -> (v.operator == BinaryOperator.SUB && constant(v.rhs) == 48L) ||
                (v.operator == BinaryOperator.AND && (constant(v.lhs) == 15L || constant(v.rhs) == 15L)) ||
                (v.operator == BinaryOperator.MUL && (constant(v.lhs) == 10L || constant(v.rhs) == 10L)) || timesTen(v) ||
                hasDigits(v.lhs, d + 1) || hasDigits(v.rhs, d + 1)
            is CastValue -> hasDigits(v.value, d + 1)
            is SymbolicValue -> (v.type == StackType.INT || v.type == StackType.LONG) && isLookup(v, d)
            else -> false
        }
    }

    private fun constant(value: StackValue): Long? = (value as? ConcreteValue<*>)?.number()?.toLong()

    private inline fun check(value: Any?, memo: IdentityHashMap<Any, Boolean>, depth: Int, test: (Any, Int) -> Boolean): Boolean {
        if (value == null) return false
        memo[value]?.let { return it }
        return test(value, depth).also { memo[value] = it }
    }

    private companion object {
        const val LIMIT = 400
    }
}
