package jcinterpret.testkit

import jcinterpret.core.memory.heap.BoxedStackValueObject
import jcinterpret.core.memory.heap.BoxedStringObject
import jcinterpret.core.memory.heap.ConcreteStringValue
import jcinterpret.core.memory.heap.SymbolicArray
import jcinterpret.core.memory.stack.*
import jcinterpret.core.trace.ExecutionTrace
import jcinterpret.core.trace.TraceRecord

/** A value that depends on something the test did not bind, so it has no concrete result. */
class UnboundSymbol(message: String): Exception(message)

/**
 * Evaluates what one path recorded against concrete entry arguments. Kept independent of the
 * interpreter's own arithmetic, because it is what that arithmetic is checked against.
 */
class PathEvaluator(private val trace: ExecutionTrace, arguments: List<Any?>, private val concreteOnly: Boolean = false) {

    private val symbols = mutableMapOf<Int, Any>()
    private val objects = mutableMapOf<Int, Any?>()

    init {
        val parameters = trace.records.filterIsInstance<TraceRecord.EntryParameter>().map { it.ref }
        check(parameters.size == arguments.size) { "Recorded ${parameters.size} parameters, given ${arguments.size}" }
        parameters.zip(arguments).forEach { (parameter, argument) -> bind(parameter, argument) }
    }

    private fun bind(parameter: StackValue, argument: Any?) {
        when (parameter) {
            is SymbolicValue -> symbols[parameter.symbol] = argument!!
            is StackReference -> {
                objects[parameter.id] = argument
                val obj = trace.heapArea.peek(parameter)
                if (obj is SymbolicArray && argument is Array<*>) symbols[(obj.size as SymbolicValue).symbol] = argument.size
                if (obj is BoxedStackValueObject && argument != null) bind(obj.value, argument)
            }
        }
    }

    /** Whether the concrete arguments satisfy every assertion made along this path. */
    fun matches(): Boolean = trace.records
        .filterIsInstance<TraceRecord.Assertion>()
        .all { evaluate(it.condition) == it.truth }

    fun outcome(className: String): Outcome {
        val halt = trace.records.filterIsInstance<TraceRecord.Halt>().firstOrNull()
        val uncaught = trace.records.filterIsInstance<TraceRecord.UncaughtException>().firstOrNull()

        val fields = trace.records.filterIsInstance<TraceRecord.StaticFieldPut>()
            .filter { it.staticType.className == className }
            .associate { it.field to coerce(evaluate(it.newValue), it.type.toString()) }

        return Outcome(fields, uncaught?.type?.className?.replace('/', '.') ?: halt?.let { "halted: ${it.msg}" })
    }

    /**
     * Widens as an assignment would. It never narrows, since a path holding a double in an int
     * field is wrong rather than merely imprecise.
     */
    private fun coerce(value: Any?, type: String): Any? = when {
        type == "J" && (value is Int || value is Short || value is Byte) -> (value as Number).toLong()
        type == "D" && value is Number -> value.toDouble()
        type == "F" && value is Number && value !is Double -> value.toFloat()
        type == "B" && value is Int && value in -128..127 -> value.toByte()
        type == "S" && value is Int && value in -32768..32767 -> value.toShort()
        type == "C" && value is Int && value in 0..65535 -> value.toChar()
        else -> value
    }

    fun evaluate(value: StackValue): Any? = when (value) {
        is ComputedValue, is SymbolicValue ->
            if (concreteOnly) throw UnboundSymbol("Not folded to a constant: $value") else compute(value)
        is ConcreteValue<*> -> value.value
        is StackReference -> dereference(value)
        is StackNil -> null
        else -> throw UnboundSymbol("Cannot evaluate $value")
    }

    private fun compute(value: StackValue): Any? = when (value) {
        is SymbolicValue -> symbols[value.symbol] ?: throw UnboundSymbol("Unbound symbol $value")
        is NotValue -> !(evaluate(value.value) as Boolean)
        is CastValue -> cast(evaluate(value.value), value.type)
        is BinaryOperationValue -> operate(value.operator, evaluate(value.lhs), evaluate(value.rhs))
        else -> throw UnboundSymbol("Cannot evaluate $value")
    }

    private fun dereference(ref: StackReference): Any? {
        if (ref.id in objects) return objects[ref.id]
        val obj = trace.heapArea.peek(ref)
        if (obj is BoxedStackValueObject) return evaluate(obj.value)
        val str = (obj as? BoxedStringObject)?.value
        if (str is ConcreteStringValue) return str.value
        throw UnboundSymbol("Not a constant: $obj")
    }

    private fun integral(value: Any?): Number = when (value) {
        is Char -> value.code
        is Number -> value
        else -> throw IllegalStateException("Not a number: $value")
    }

    private fun cast(value: Any?, type: StackType): Any? {
        if (value is Boolean) return value
        val n = integral(value)
        // Float to small integral types goes through int, as the JLS requires
        return when (type) {
            StackType.BYTE -> n.toInt().toByte()
            StackType.SHORT -> n.toInt().toShort()
            StackType.CHAR -> n.toInt().toChar()
            StackType.INT -> n.toInt()
            StackType.LONG -> n.toLong()
            StackType.FLOAT -> n.toFloat()
            StackType.DOUBLE -> n.toDouble()
            else -> throw IllegalStateException("Cannot cast to $type")
        }
    }

    private fun operate(op: BinaryOperator, lhs: Any?, rhs: Any?): Any {
        if (op == BinaryOperator.EQUALS && (lhs == null || rhs == null)) return lhs == rhs

        if (lhs is String && rhs is String && op == BinaryOperator.EQUALS) return lhs == rhs

        if (lhs is Boolean && rhs is Boolean) return when (op) {
            BinaryOperator.AND -> lhs && rhs
            BinaryOperator.OR -> lhs || rhs
            BinaryOperator.XOR -> lhs != rhs
            BinaryOperator.EQUALS -> lhs == rhs
            BinaryOperator.NOTEQUALS -> lhs != rhs
            else -> throw IllegalStateException("$op on booleans")
        }

        val l = integral(lhs)
        val r = integral(rhs)

        when (op) {
            BinaryOperator.LSHIFT -> return if (l is Long) l shl r.toInt() else l.toInt() shl r.toInt()
            BinaryOperator.RSHIFT -> return if (l is Long) l shr r.toInt() else l.toInt() shr r.toInt()
            BinaryOperator.RSHIFT_UNSIGNED -> return if (l is Long) l ushr r.toInt() else l.toInt() ushr r.toInt()
            else -> {}
        }

        return when {
            l is Double || r is Double -> l.toDouble().let { a -> r.toDouble().let { b -> when (op) {
                BinaryOperator.ADD -> a + b
                BinaryOperator.SUB -> a - b
                BinaryOperator.MUL -> a * b
                BinaryOperator.DIV -> a / b
                BinaryOperator.MOD -> a % b
                else -> compare(op, (a < b), (a > b), (a == b))
            } } }
            l is Float || r is Float -> l.toFloat().let { a -> r.toFloat().let { b -> when (op) {
                BinaryOperator.ADD -> a + b
                BinaryOperator.SUB -> a - b
                BinaryOperator.MUL -> a * b
                BinaryOperator.DIV -> a / b
                BinaryOperator.MOD -> a % b
                else -> compare(op, (a < b), (a > b), (a == b))
            } } }
            l is Long || r is Long -> l.toLong().let { a -> r.toLong().let { b -> when (op) {
                BinaryOperator.ADD -> a + b
                BinaryOperator.SUB -> a - b
                BinaryOperator.MUL -> a * b
                BinaryOperator.DIV -> a / b
                BinaryOperator.MOD -> a % b
                BinaryOperator.AND -> a and b
                BinaryOperator.OR -> a or b
                BinaryOperator.XOR -> a xor b
                else -> compare(op, (a < b), (a > b), (a == b))
            } } }
            else -> l.toInt().let { a -> r.toInt().let { b -> when (op) {
                BinaryOperator.ADD -> a + b
                BinaryOperator.SUB -> a - b
                BinaryOperator.MUL -> a * b
                BinaryOperator.DIV -> a / b
                BinaryOperator.MOD -> a % b
                BinaryOperator.AND -> a and b
                BinaryOperator.OR -> a or b
                BinaryOperator.XOR -> a xor b
                else -> compare(op, (a < b), (a > b), (a == b))
            } } }
        }
    }

    private fun compare(op: BinaryOperator, less: Boolean, greater: Boolean, equal: Boolean): Boolean = when (op) {
        BinaryOperator.LESS -> less
        BinaryOperator.GREATER -> greater
        BinaryOperator.LESSEQUALS -> less || equal
        BinaryOperator.GREATEREQUALS -> greater || equal
        BinaryOperator.EQUALS -> equal
        BinaryOperator.NOTEQUALS -> !equal
        else -> throw IllegalStateException("Not a comparison: $op")
    }
}
