package jcinterpret.core.ctx

import jcinterpret.core.control.JavaFault
import jcinterpret.core.descriptors.PrimitiveTypeDescriptor
import jcinterpret.core.memory.heap.*
import jcinterpret.core.memory.stack.*
import jcinterpret.core.memory.stack.BinaryOperator.*
import jcinterpret.core.memory.stack.StackType.*
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.*

/** The operations of the Java language on values, recorded as they are performed. */
object Operators {

    //
    //  Conversion
    //

    /** The type an arithmetic operation on a [type] is performed in. */
    fun promote(type: StackType): StackType = when (type) {
        BYTE, SHORT, CHAR -> INT
        else -> type
    }

    fun promote(lhs: StackType, rhs: StackType): StackType = when {
        lhs == BOOLEAN && rhs == BOOLEAN -> BOOLEAN
        lhs == DOUBLE || rhs == DOUBLE -> DOUBLE
        lhs == FLOAT || rhs == FLOAT -> FLOAT
        lhs == LONG || rhs == LONG -> LONG
        else -> INT
    }

    /** Converts a primitive. The cast of a symbolic value is recorded if it can change the value. */
    fun convert(ctx: ExecutionContext, value: StackValue, to: StackType): StackValue {
        if (value.type == to) return value
        if (value is ConcreteValue<*>) return convert(value, to)

        val from = value.type
        val preserving = from == BOOLEAN || to == BOOLEAN || (to == INT && from in SMALL) || (from == BYTE && to == SHORT)
        if (preserving) return value

        val result = CastValue(value, to)
        ctx.records.add(TraceRecord.StackCast(value, result))
        return result
    }

    private val SMALL = setOf(BYTE, SHORT, CHAR)

    fun convert(value: ConcreteValue<*>, to: StackType): ConcreteValue<*> {
        val n = value.number()
        return when (to) {
            // Floating point values narrow to small types by way of int
            BYTE -> StackByte(n.toInt().toByte())
            SHORT -> StackShort(n.toInt().toShort())
            CHAR -> StackChar(n.toInt().toChar())
            INT -> StackInt(n.toInt())
            LONG -> StackLong(n.toLong())
            FLOAT -> StackFloat(n.toFloat())
            DOUBLE -> StackDouble(n.toDouble())
            BOOLEAN -> StackBoolean(n.toInt() and 1 != 0)
            REFERENCE, VOID -> throw IllegalArgumentException("Cannot convert $value to $to")
        }
    }

    /** Assignment or method argument conversion, including boxing and unboxing. */
    fun convert(ctx: ExecutionContext, value: StackValue, to: TypeSignature): StackValue = when (to) {
        is PrimitiveTypeSignature -> {
            val type = ctx.descriptorLibrary.getDescriptor(to)
            convert(ctx, unbox(ctx, value, type), type.stackType)
        }
        else -> if (value is ReferenceValue) value else box(ctx, value, to)
    }

    fun box(ctx: ExecutionContext, value: StackValue, to: TypeSignature): ReferenceValue {
        val type = primitiveOf(to)?.stackType ?: value.type
        return ctx.heapArea.getOrBox(convert(ctx, value, type)).ref()
    }

    /** The primitive in a box. An object of unknown type is taken to be a box of [expected]. */
    fun unbox(ctx: ExecutionContext, value: StackValue, expected: PrimitiveTypeDescriptor): StackValue {
        if (value !is ReferenceValue) return value

        val obj = ctx.heapArea.dereference(value)
        if (obj is BoxedStackValueObject) return obj.value
        if (obj !is SymbolicObject) throw JavaFault("java/lang/ClassCastException")

        ctx.heapArea.promote(ctx, value, expected.boxedType)
        return (ctx.heapArea.dereference(value) as BoxedStackValueObject).value
    }

    fun primitiveOf(boxed: TypeSignature): PrimitiveTypeDescriptor? = PRIMITIVES[boxed]

    private val PRIMITIVES = PrimitiveTypeDescriptor.entries.filter { it != PrimitiveTypeDescriptor.VOID }.associateBy<PrimitiveTypeDescriptor, TypeSignature> { it.boxedType }

    //
    //  Operators
    //

    /** Applies [op] to operands already of type [type], or, for a shift, of a type each. */
    fun binary(ctx: ExecutionContext, op: BinaryOperator, type: StackType, lhs: StackValue, rhs: StackValue): StackValue {
        // A constant zero fails whatever it divides
        if ((op == DIV || op == MOD) && (type == INT || type == LONG) && rhs is ConcreteValue<*> && rhs.number().toLong() == 0L)
            throw JavaFault("java/lang/ArithmeticException")

        val result = if (lhs is ConcreteValue<*> && rhs is ConcreteValue<*>) fold(op, type, lhs, rhs)
        else BinaryOperationValue(lhs, rhs, if (op.isComparison) BOOLEAN else type, op)

        ctx.records.add(TraceRecord.StackTransformation(lhs, rhs, result, op))
        return result
    }

    private fun fold(op: BinaryOperator, type: StackType, lhs: ConcreteValue<*>, rhs: ConcreteValue<*>): ConcreteValue<*> {
        val l = lhs.number()
        val r = rhs.number()

        return when (type) {
            BOOLEAN -> {
                val a = l.toInt() != 0
                val b = r.toInt() != 0
                StackBoolean(when (op) {
                    AND -> a && b
                    OR -> a || b
                    XOR, NOTEQUALS -> a != b
                    EQUALS -> a == b
                    else -> throw IllegalArgumentException("$op on booleans")
                })
            }

            INT -> {
                val a = l.toInt()
                val b = r.toInt()
                when (op) {
                    ADD -> StackInt(a + b)
                    SUB -> StackInt(a - b)
                    MUL -> StackInt(a * b)
                    DIV -> StackInt(a / b)
                    MOD -> StackInt(a % b)
                    AND -> StackInt(a and b)
                    OR -> StackInt(a or b)
                    XOR -> StackInt(a xor b)
                    LSHIFT -> StackInt(a shl b)
                    RSHIFT -> StackInt(a shr b)
                    RSHIFT_UNSIGNED -> StackInt(a ushr b)
                    else -> compare(op, (a < b), (a > b), (a == b))
                }
            }

            LONG -> {
                val a = l.toLong()
                val b = r.toLong()
                when (op) {
                    ADD -> StackLong(a + b)
                    SUB -> StackLong(a - b)
                    MUL -> StackLong(a * b)
                    DIV -> StackLong(a / b)
                    MOD -> StackLong(a % b)
                    AND -> StackLong(a and b)
                    OR -> StackLong(a or b)
                    XOR -> StackLong(a xor b)
                    LSHIFT -> StackLong(a shl b.toInt())
                    RSHIFT -> StackLong(a shr b.toInt())
                    RSHIFT_UNSIGNED -> StackLong(a ushr b.toInt())
                    else -> compare(op, (a < b), (a > b), (a == b))
                }
            }

            FLOAT -> {
                val a = l.toFloat()
                val b = r.toFloat()
                when (op) {
                    ADD -> StackFloat(a + b)
                    SUB -> StackFloat(a - b)
                    MUL -> StackFloat(a * b)
                    DIV -> StackFloat(a / b)
                    MOD -> StackFloat(a % b)
                    else -> compare(op, (a < b), (a > b), (a == b))
                }
            }

            DOUBLE -> {
                val a = l.toDouble()
                val b = r.toDouble()
                when (op) {
                    ADD -> StackDouble(a + b)
                    SUB -> StackDouble(a - b)
                    MUL -> StackDouble(a * b)
                    DIV -> StackDouble(a / b)
                    MOD -> StackDouble(a % b)
                    else -> compare(op, (a < b), (a > b), (a == b))
                }
            }

            else -> throw IllegalArgumentException("$op on $type")
        }
    }

    private fun compare(op: BinaryOperator, less: Boolean, greater: Boolean, equal: Boolean): ConcreteValue<*> = when (op) {
        LESS -> StackBoolean(less)
        GREATER -> StackBoolean(greater)
        LESSEQUALS -> StackBoolean(less || equal)
        GREATEREQUALS -> StackBoolean(greater || equal)
        EQUALS -> StackBoolean(equal)
        NOTEQUALS -> StackBoolean(!equal)
        // Neither less, greater nor equal means that an operand is NaN
        COMPARE, COMPARE_LESS, COMPARE_GREATER -> StackInt(when {
            less -> -1
            greater -> 1
            equal -> 0
            op == COMPARE_GREATER -> 1
            else -> -1
        })
        else -> throw IllegalArgumentException("$op on these operands")
    }

    fun not(ctx: ExecutionContext, value: StackValue): StackValue {
        val result = when (value) {
            is StackBoolean -> StackBoolean(!value.value)
            is NotValue -> value.value
            else -> NotValue(value)
        }
        ctx.records.add(TraceRecord.NotValueTransformation(value, result))
        return result
    }

    /** Whether two references are to the same object, or both null. */
    fun same(ctx: ExecutionContext, lhs: ReferenceValue, rhs: ReferenceValue): StackValue {
        val result = sameQuietly(ctx, lhs, rhs)
        ctx.records.add(TraceRecord.StackTransformation(lhs, rhs, result, EQUALS))
        return result
    }

    private fun sameQuietly(ctx: ExecutionContext, lhs: ReferenceValue, rhs: ReferenceValue): StackValue {
        val heap = ctx.heapArea
        if (lhs.id == rhs.id) return StackBoolean(true)

        val lnull = heap.isNull(lhs)
        val rnull = heap.isNull(rhs)
        return when {
            lnull && rnull -> StackBoolean(true)
            lnull && heap.mayBeNull(rhs) -> isNull(rhs)
            rnull && heap.mayBeNull(lhs) -> isNull(lhs)
            else -> StackBoolean(false)
        }
    }

    fun isNull(ref: ReferenceValue): StackValue = BinaryOperationValue(ref, StackNil, BOOLEAN, EQUALS)

    /** Whether a reference is a [type], as a condition if that is not certain. */
    fun instanceOf(ctx: ExecutionContext, ref: ReferenceValue, type: TypeSignature): StackValue {
        if (ctx.heapArea.isNull(ref)) return StackBoolean(false)

        val obj = ctx.heapArea.peek(ref)
        val library = ctx.descriptorLibrary
        if (library.isAssignable(obj.type, type))
            return if (ctx.heapArea.mayBeNull(ref)) NotValue(isNull(ref)) else StackBoolean(true)

        if (!mayBecome(ctx, obj, type)) return StackBoolean(false)
        return BinaryOperationValue(ref, ctx.heapArea.getOrAllocateClassObject(type).ref(), BOOLEAN, INSTANCEOF)
    }

    /** Whether an object, of which only a supertype may be known, could prove to be a [type]. */
    private fun mayBecome(ctx: ExecutionContext, obj: HeapValue, type: TypeSignature): Boolean {
        if (obj is SymbolicArray) return !obj.exact && ctx.descriptorLibrary.isAssignable(type, obj.type)
        if (obj !is SymbolicObject) return false

        val library = ctx.descriptorLibrary
        if (library.isAssignable(type, obj.type)) return true
        if (type !is ClassTypeSignature || obj.type !is ClassTypeSignature) return false
        return library.getDescriptor(type).isInterface || library.getDescriptor(obj.lookupType).isInterface
    }

    /** Checks a cast, making an object of unknown type into one of the type it is cast to. */
    fun cast(ctx: ExecutionContext, ref: ReferenceValue, type: TypeSignature) {
        if (ctx.heapArea.isNull(ref)) return

        val obj = ctx.heapArea.peek(ref)
        if (ctx.descriptorLibrary.isAssignable(obj.type, type)) return
        if (!mayBecome(ctx, obj, type)) throw JavaFault("java/lang/ClassCastException")
        narrow(ctx, ref, type)
    }

    /** Records that an object is a [type], unless what is known of it already says more. */
    fun narrow(ctx: ExecutionContext, ref: ReferenceValue, type: TypeSignature) {
        val obj = ctx.heapArea.peek(ref)
        if (obj is SymbolicArray) {
            if (!obj.exact && type is ArrayTypeSignature && ctx.descriptorLibrary.isAssignable(type, obj.type)) ctx.heapArea.narrowArray(ref, type)
            return
        }
        val refines = obj is SymbolicObject && ctx.descriptorLibrary.isAssignable(type, obj.type)
        val fromInterface = obj is SymbolicObject && ctx.descriptorLibrary.getDescriptor(obj.lookupType).isInterface
        if (refines || fromInterface) ctx.heapArea.promote(ctx, ref, type as ReferenceTypeSignature)
    }

    //
    //  Strings
    //

    /** The text of a value in a string concatenation. Calling `toString` is up to the caller. */
    fun stringValue(ctx: ExecutionContext, value: StackValue): StringValue {
        if (value is ReferenceValue) {
            if (ctx.heapArea.isNull(value)) return ConcreteStringValue("null")

            val obj = ctx.heapArea.peek(value)
            if (obj is BoxedStringObject) return obj.value
            if (obj is BoxedStackValueObject) return stringValue(ctx, obj.value)
        }

        val result = if (value is ConcreteValue<*>) ConcreteStringValue(value.value.toString()) else StackValueStringValue(value)
        ctx.records.add(TraceRecord.Stringification(value, result))
        return result
    }

    fun concat(ctx: ExecutionContext, lhs: StringValue, rhs: StringValue): StringValue {
        val result = if (lhs is ConcreteStringValue && rhs is ConcreteStringValue) ConcreteStringValue(lhs.value + rhs.value)
        else CompositeStringValue(lhs, rhs)

        ctx.records.add(TraceRecord.StringConcat(lhs, rhs, result))
        return result
    }

    //
    //  Arrays
    //

    fun checkIndex(array: SymbolicArray, index: StackValue) {
        if (index !is ConcreteValue<*>) return
        val i = index.number().toInt()
        val size = (array.size as? ConcreteValue<*>)?.number()?.toInt()
        if (i < 0 || (size != null && i >= size)) throw JavaFault("java/lang/ArrayIndexOutOfBoundsException")
    }

    fun arrayOf(ctx: ExecutionContext, ref: ReferenceValue): SymbolicArray {
        val obj = ctx.heapArea.dereference(ref)
        if (obj is SymbolicArray) return obj

        ctx.heapArea.promote(ctx, ref, ArrayTypeSignature(ClassTypeSignature.OBJECT))
        return ctx.heapArea.dereference(ref) as SymbolicArray
    }

    fun load(ctx: ExecutionContext, ref: ReferenceValue, index: StackValue): StackValue {
        val array = arrayOf(ctx, ref)
        val i = convert(ctx, index, INT)
        checkIndex(array, i)

        val value = array.get(i, ctx)
        ctx.records.add(TraceRecord.ArrayMemberGet(ref, i, value))
        return value
    }

    fun store(ctx: ExecutionContext, ref: ReferenceValue, index: StackValue, value: StackValue) {
        val array = arrayOf(ctx, ref)
        val i = convert(ctx, index, INT)
        checkIndex(array, i)

        val converted = convert(ctx, value, array.componentType)
        checkStore(ctx, array, converted)
        val old = array.get(i, ctx)
        array.put(i, converted)
        ctx.records.add(TraceRecord.ArrayMemberPut(ref, i, old, converted))
    }

    /** An array of a subclass can be used as one of its superclass, but not hold what that could. */
    fun checkStore(ctx: ExecutionContext, array: SymbolicArray, value: StackValue) {
        // The element type of an array from elsewhere is only an upper bound, that says nothing of what it accepts
        if (!array.exact || value !is ReferenceValue || ctx.heapArea.isNull(value)) return
        val obj = ctx.heapArea.peek(value)
        if (ctx.descriptorLibrary.isAssignable(obj.type, array.componentType)) return
        if (!mayBecome(ctx, obj, array.componentType)) throw JavaFault("java/lang/ArrayStoreException")
    }

    /** Allocates nested arrays, as many levels deep as there are [sizes]. */
    fun newArray(ctx: ExecutionContext, type: ArrayTypeSignature, sizes: List<StackValue>): ReferenceValue {
        // All sizes are checked first, even those of elements that there are none of
        val converted = sizes.map { convert(ctx, it, INT) }
        val size = converted.first()
        if (converted.any { it is StackInt && it.value < 0 }) throw JavaFault("java/lang/NegativeArraySizeException")

        val array = ctx.heapArea.allocateArray(type, size)
        val component = type.componentType
        // The elements of a large or symbolically sized array are created when they are read
        if (sizes.size > 1 && component is ArrayTypeSignature) {
            if (size is StackInt && size.value <= MAX_EAGER_ELEMENTS)
                for (i in 0 until size.value) array.put(StackInt(i), newArray(ctx, component, sizes.drop(1)))
            else
                array.elementSizes = sizes.drop(1)
        }
        return array.ref()
    }

    private const val MAX_EAGER_ELEMENTS = 64
}
