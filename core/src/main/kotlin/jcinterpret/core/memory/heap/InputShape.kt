package jcinterpret.core.memory.heap

import jcinterpret.core.ctx.meta.HeapArea
import jcinterpret.core.memory.stack.*
import jcinterpret.core.memory.stack.BinaryOperator.*

/**
 * Input as it usually is: numbers, one to a line. A byte or character read from where input was put is not known,
 * but is taken to be what it would be there, so that how reading goes is decided rather than every possibility
 * being explored, a byte at a time. What is worked out from it remains symbolic.
 *
 * Only how a single byte is classified is decided: as white space, a sign, a digit or the end. What a program
 * does with what it read, such as a number of several digits or a letter, is not.
 */
object InputShape {
    private const val SHAPE = "12\n"

    /** What the byte at a place in what was read would be. */
    fun at(index: Long): Long = SHAPE[Math.floorMod(index, SHAPE.length.toLong()).toInt()].code.toLong()

    /** Whether a condition holds of input as usual, if it only classifies one byte of it. */
    fun decide(condition: StackValue, heap: HeapArea): Boolean? {
        val symbols = mutableSetOf<Int>()
        if (!classifies(condition, heap, symbols, 0) || symbols.size != 1) return null
        return evaluate(condition, heap, 0)?.let { it != 0L }
    }

    /** Characters that reading compares a byte with: white space, signs, a point, the bounds of digits, the end. */
    private val DELIMITERS = setOf(-1L, 0L, 9L, 10L, 13L, 32L, 33L, 43L, 45L, 46L, 47L, 48L, 57L, 58L)
    private val COMPARISONS = setOf(EQUALS, NOTEQUALS, LESS, GREATER, LESSEQUALS, GREATEREQUALS)

    private fun classifies(value: StackValue, heap: HeapArea, symbols: MutableSet<Int>, depth: Int): Boolean {
        if (depth > LIMIT) return false
        return when (value) {
            is ConcreteValue<*> -> true
            is SymbolicValue -> heap.shadow(value) != null && symbols.add(value.symbol).let { true }
            is CastValue -> classifies(value.value, heap, symbols, depth + 1)
            is NotValue -> classifies(value.value, heap, symbols, depth + 1)
            is BinaryOperationValue -> {
                if (value.operator in COMPARISONS) {
                    val constant = (value.lhs as? ConcreteValue<*>) ?: (value.rhs as? ConcreteValue<*>)
                    if (constant != null && constant.type != StackType.BOOLEAN && constant.number().toLong() !in DELIMITERS) return false
                }
                classifies(value.lhs, heap, symbols, depth + 1) && classifies(value.rhs, heap, symbols, depth + 1)
            }
            else -> false
        }
    }

    private fun evaluate(value: StackValue, heap: HeapArea, depth: Int): Long? {
        if (depth > LIMIT) return null
        return when (value) {
            is ConcreteValue<*> -> when (value.type) {
                StackType.FLOAT, StackType.DOUBLE -> null
                else -> value.number().toLong()
            }
            is SymbolicValue -> heap.shadow(value)
            is CastValue -> evaluate(value.value, heap, depth + 1)?.let { narrow(it, value.type) }
            is NotValue -> evaluate(value.value, heap, depth + 1)?.let { if (it == 0L) 1L else 0L }
            is BinaryOperationValue -> {
                if (value.lhs.type == StackType.FLOAT || value.lhs.type == StackType.DOUBLE || value.rhs.type == StackType.FLOAT || value.rhs.type == StackType.DOUBLE) return null
                val l = evaluate(value.lhs, heap, depth + 1) ?: return null
                val r = evaluate(value.rhs, heap, depth + 1) ?: return null
                val result = when (value.operator) {
                    ADD -> l + r
                    SUB -> l - r
                    MUL -> l * r
                    DIV -> if (r == 0L) return null else l / r
                    MOD -> if (r == 0L) return null else l % r
                    LSHIFT -> l shl r.toInt()
                    RSHIFT -> l shr r.toInt()
                    RSHIFT_UNSIGNED -> if (value.type == StackType.LONG) l ushr r.toInt() else (l.toInt() ushr r.toInt()).toLong()
                    AND -> l and r
                    OR -> l or r
                    XOR -> l xor r
                    EQUALS -> bool(l == r)
                    NOTEQUALS -> bool(l != r)
                    LESS -> bool(l < r)
                    GREATER -> bool(l > r)
                    LESSEQUALS -> bool(l <= r)
                    GREATEREQUALS -> bool(l >= r)
                    COMPARE -> l.compareTo(r).toLong()
                    else -> return null
                }
                narrow(result, value.type)
            }
            else -> null
        }
    }

    private fun bool(b: Boolean) = if (b) 1L else 0L

    private fun narrow(v: Long, type: StackType): Long? = when (type) {
        StackType.BYTE -> v.toByte().toLong()
        StackType.SHORT -> v.toShort().toLong()
        StackType.CHAR -> v.toInt().toChar().code.toLong()
        StackType.INT -> v.toInt().toLong()
        StackType.LONG -> v
        StackType.BOOLEAN -> if (v != 0L) 1L else 0L
        else -> null
    }

    private const val LIMIT = 200
}
