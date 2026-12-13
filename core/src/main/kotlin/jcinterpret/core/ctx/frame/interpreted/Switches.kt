package jcinterpret.core.ctx.frame.interpreted

import jcinterpret.core.control.HaltException
import jcinterpret.core.control.JavaFault
import jcinterpret.core.control.UnsupportedLanguageFeature
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.Operators
import jcinterpret.core.ctx.frame.interpreted.Construction.signature
import jcinterpret.core.ctx.frame.interpreted.Construction.typeOf
import jcinterpret.core.descriptors.PrimitiveTypeDescriptor
import jcinterpret.core.descriptors.qualifiedSignature
import jcinterpret.core.memory.heap.*
import jcinterpret.core.memory.stack.*
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.*
import org.eclipse.jdt.core.dom.*

private val ExecutionContext.frame get() = currentFrame as InterpretedExecutionFrame

private fun and(next: List<InterpretedInstruction>) = conditional(next, listOf(push(StackBoolean(false))))

/**
 * Replaces the value on the stack by whether it matches, having assigned the variables of the pattern
 * if so. A pattern covering [known], the type the value is known to have, matches whatever it is.
 */
class match(val pattern: Pattern, val known: ITypeBinding?): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        when (pattern) {
            is TypePattern -> {
                val variable = pattern.patternVariable2
                val type = variable.resolveBinding()?.type ?: (variable as? SingleVariableDeclaration)?.type?.resolveBinding() ?: known!!
                matchType(ctx, frame, typeOf(type), variable.name.identifier, known != null && covers(type))
            }

            is RecordPattern -> matchRecord(ctx, frame, pattern)

            is GuardedPattern -> frame.run(
                match(pattern.pattern, known),
                and(listOf(decode_expr(pattern.expression), convert(PrimitiveTypeSignature.BOOLEAN)))
            )

            is EitherOrMultiPattern -> {
                val value = frame.pop()
                val alternatives = pattern.patterns().map { it as Pattern }
                frame.run(alternatives.foldRight(listOf<InterpretedInstruction>(push(StackBoolean(false)))) { alternative, rest ->
                    listOf(push(value), match(alternative, known), conditional(listOf(push(StackBoolean(true))), rest))
                })
            }

            else -> throw IllegalArgumentException("Unknown pattern ${pattern.javaClass}")
        }
    }

    private fun covers(type: ITypeBinding) =
        type.erasure.key == known!!.erasure.key || known.erasure.isSubTypeCompatible(type.erasure)

    private fun matchType(ctx: ExecutionContext, frame: InterpretedExecutionFrame, type: TypeSignature, name: String, covered: Boolean) {
        validateSignatures(ctx, type)
        val value = frame.pop()

        fun bind(c: ExecutionContext) {
            val converted = Operators.convert(c, value, type)
            if (converted is ReferenceValue) Operators.cast(c, converted, type)
            if (name != "_") c.frame.declareFlowing(c, name, type, converted)
            c.frame.push(StackBoolean(true))
        }

        if (covered || value !is ReferenceValue) bind(ctx)
        else ctx.branch(Operators.instanceOf(ctx, value, type), ::bind) { it.frame.push(StackBoolean(false)) }
    }

    /** Calls the accessor of a component, any exception from which is replaced by one of its own. */
    private fun access(ref: ReferenceValue, accessor: QualifiedMethodSignature) = perform("access $accessor") { _, frame ->
        frame.control.push(CatchScope(frame, listOf(CatchScope.Handler(listOf(ClassTypeSignature("java/lang/Throwable"))) {
            perform("match exception") { _, _ -> throw JavaFault("java/lang/MatchException") }
        })))
        frame.run(push(ref), invoke_virtual(accessor), scope_pop)
    }

    private fun matchRecord(ctx: ExecutionContext, frame: InterpretedExecutionFrame, pattern: RecordPattern) {
        val type = pattern.patternType.resolveBinding()
        val sig = signature(type)
        validateSignatures(ctx, sig)

        val ref = frame.pop() as ReferenceValue
        val components = Construction.recordComponents(type)

        // Unless the components are used, nothing but the class of the object matters
        val parts = pattern.patterns().mapIndexed { i, part -> part as Pattern to components[i] }
        val matchParts = parts.foldRight(listOf<InterpretedInstruction>(push(StackBoolean(true)))) { (part, component), rest ->
            val accessor = component.second.methodDeclaration.qualifiedSignature()
            listOf(access(ref, accessor), match(part, component.first), and(rest))
        }

        ctx.branch(
            Operators.instanceOf(ctx, ref, sig),
            { Operators.cast(it, ref, sig); it.frame.run(matchParts) },
            { it.frame.push(StackBoolean(false)) }
        )
    }
}

/** A switch, be it a statement or an expression, reduced to what there is to compare with and where that leads. */
class Switch(val node: ASTNode, selector: Expression, statements: List<*>) {
    val statements = statements.map { it as Statement }
    val type: ITypeBinding = Fragments.bindingOf(selector)

    private val cases = this.statements.withIndex().filter { it.value is SwitchCase }.map { it.index to it.value as SwitchCase }

    class Label(val expression: Expression, val index: Int)

    private val all = cases.flatMap { (index, case) -> case.expressions().map { Label(it as Expression, index) } }

    val nullLabel = all.firstOrNull { it.expression is NullLiteral || it.expression is NullPattern }
    val labels = all.filter { it !== nullLabel && it.expression !is CaseDefaultExpression }

    /** Where to go if nothing matches, or -1. */
    val default = cases.firstOrNull { (_, case) -> case.isDefault || case.expressions().any { it is CaseDefaultExpression } }?.first ?: -1

    /** Whether the compiler has made sure that something matches. */
    val isExhaustive = node is SwitchExpression || nullLabel != null || labels.any { it.expression is Pattern }

    /** The statements to execute, which are all that follow unless the case is written with an arrow. */
    fun body(index: Int): List<InterpretedInstruction> {
        val following = statements.drop(index + 1)
        val isRule = (statements[index] as SwitchCase).isSwitchLabeledRule
        return (if (isRule) following.take(1) else following.filter { it !is SwitchCase }).map { decode_stmt(it) }
    }
}

/** Compares the value on the stack with each label in turn. */
class switch_start(val switch: Switch): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val value = frame.pop()
        val start = switch_label(switch, switch.labels, value)

        when {
            value !is ReferenceValue -> frame.run(start)

            switch.nullLabel == null -> {
                ctx.heapArea.dereference(value)
                frame.run(start)
            }

            else -> ctx.branch(
                Operators.same(ctx, value, StackNil),
                { it.frame.run(switch.body(switch.nullLabel.index)) },
                { it.frame.run(start) }
            )
        }
    }
}

class switch_label(val switch: Switch, val remaining: List<Switch.Label>, val value: StackValue): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val label = remaining.firstOrNull()
        if (label == null) {
            noneMatches(ctx, frame)
            return
        }

        val body = switch.body(label.index)
        val next = switch_label(switch, remaining.drop(1), value)

        if (label.expression is Pattern) {
            frame.run(push(value), match(label.expression, switch.type), conditional(body, listOf(next)))
            return
        }
        ctx.branch(equals(ctx, label.expression), { it.frame.run(body) }, { it.frame.run(next) })
    }

    private fun noneMatches(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        if (switch.default >= 0) {
            frame.run(switch.body(switch.default))
            return
        }
        if (!switch.isExhaustive) return

        // The type of an unknown object has been found not to be any of those it could be
        val unknown = value !is ConcreteValue<*> && (value !is ReferenceValue || ctx.heapArea.peek(value) !is ConcreteObject)
        if (unknown) throw HaltException("No case matches, which cannot happen as the switch is exhaustive")
        throw JavaFault("java/lang/MatchException")
    }

    private fun equals(ctx: ExecutionContext, label: Expression): StackValue {
        val constant = label.resolveConstantExpressionValue()

        if (constant == null && (label as? Name)?.resolveBinding() == null) return missing(ctx, label)
        if (constant == null) {
            // The name of an enum constant
            val variable = (label as Name).resolveBinding() as IVariableBinding
            val type = signature(variable.declaringClass)
            validateSignatures(ctx, type)
            ctx.classArea.requireInitialised(type)

            val other = ctx.classArea.getClass(type).getStaticField(ctx, variable.name, type).value
            return equal(ctx, value as ReferenceValue, other as ReferenceValue, ctx.heapArea.peek(value) is ConcreteObject)
        }

        if (constant is String) {
            val other = ctx.heapArea.getOrAllocateString(constant).ref()
            val text = (ctx.heapArea.peek(value as ReferenceValue) as? BoxedStringObject)?.value
            if (text !is ConcreteStringValue) return equal(ctx, value, other, false)

            val result = StackBoolean(text.value == constant)
            ctx.records.add(TraceRecord.StackTransformation(value, other, result, BinaryOperator.EQUALS))
            return result
        }

        val number = if (constant is Char) constant.code else (constant as Number).toInt()
        val unboxed = Operators.unbox(ctx, value, PrimitiveTypeDescriptor.INT)
        return Operators.binary(ctx, BinaryOperator.EQUALS, StackType.INT, Operators.convert(ctx, unboxed, StackType.INT), StackInt(number))
    }

    /** A constant that is not there, as for a fragment of a larger program, is a value that is not known. */
    private fun missing(ctx: ExecutionContext, label: Expression): StackValue {
        val owner = when {
            label is QualifiedName && Fragments.looksLikeType(label.qualifier) -> (label.qualifier.resolveBinding() as? ITypeBinding)?.let { signature(it) }
                ?: ClassTypeSignature(label.qualifier.fullyQualifiedName.replace('.', '/'))
            else -> signature(Construction.enclosingType(label))
        }
        val name = (label as? QualifiedName)?.name?.identifier ?: (label as? SimpleName)?.identifier ?: throw UnsupportedLanguageFeature("The case $label is not supported")
        validateSignatures(ctx, owner)
        ctx.classArea.requireInitialised(owner)
        if (value is ReferenceValue) {
            val other = ctx.classArea.getClass(owner).getStaticField(ctx, name, ClassTypeSignature.OBJECT).value
            return equal(ctx, value as ReferenceValue, other as ReferenceValue, false)
        }
        val other = ctx.classArea.getClass(owner).getStaticField(ctx, name, PrimitiveTypeSignature.INT).value
        return Operators.binary(ctx, BinaryOperator.EQUALS, StackType.INT, Operators.convert(ctx, value, StackType.INT), Operators.convert(ctx, other, StackType.INT))
    }

    private fun equal(ctx: ExecutionContext, lhs: ReferenceValue, rhs: ReferenceValue, isCertain: Boolean): StackValue {
        val result = if (isCertain || lhs == rhs) StackBoolean(lhs == rhs)
        else BinaryOperationValue(lhs, rhs, StackType.BOOLEAN, BinaryOperator.EQUALS)

        ctx.records.add(TraceRecord.StackTransformation(lhs, rhs, result, BinaryOperator.EQUALS))
        return result
    }
}
