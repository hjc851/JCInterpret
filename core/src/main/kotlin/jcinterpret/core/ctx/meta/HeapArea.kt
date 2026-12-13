package jcinterpret.core.ctx.meta

import jcinterpret.core.control.JavaFault
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.Operators
import jcinterpret.core.memory.heap.*
import jcinterpret.core.memory.stack.*
import jcinterpret.signature.*
import jcinterpret.core.ctx.ExecutionContextCloner
import java.io.Serializable
import java.util.BitSet

class HeapArea (
    private var counter: Int,
    val storage: MutableMap<Int, HeapValue>,
    val literalRefs: MutableMap<Any, Int>,
    // Objects that may turn out to be null, and those that have
    private val nullable: MutableSet<Int> = mutableSetOf(),
    private val nulls: MutableSet<Int> = mutableSetOf(),
    // Buffers that input was read into, and what the bytes read from them would be, were input as usual
    private val inputs: MutableSet<Int> = mutableSetOf(),
    private val shadows: MutableMap<Int, Long> = mutableMapOf(),
    // How much of input has been read a byte at a time
    private var position: Int = 0
): Serializable {
    
    //
    //  Counter
    //

    init {
        if (counter <= 0) throw IllegalArgumentException("Heap counter must not be <= 0")
    }

    @Synchronized
    fun currentId(): Int {
        return counter
    }

    @Synchronized
    fun nextId(): Int {
        return counter++
    }

    //
    //  Symbolic
    //

    /** A value of unknown origin. References may be null unless said otherwise. */
    fun allocateSymbolic(ctx: ExecutionContext, type: TypeSignature, mayBeNull: Boolean = true): StackValue = when (type) {
        is PrimitiveTypeSignature -> allocateSymbol(ctx, type)
        is ClassTypeSignature -> allocateSymbolicObject(ctx, type).ref().also { if (mayBeNull) nullable.add(it.id) }
        is ArrayTypeSignature -> allocateSymbolicArray(ctx, type).ref().also { if (mayBeNull) nullable.add(it.id) }

        else -> throw IllegalStateException("Unknown type signature $type (${type::class.java})")
    }

    //
    //  Null
    //

    fun isNull(ref: ReferenceValue) = ref.id == 0 || ref.id in nulls

    /** Whether nothing yet says if a reference is null. */
    fun mayBeNull(ref: ReferenceValue) = ref.id in nullable

    //
    //  Input
    //

    /** That input was read into an array, so that what is read from it is input. */
    fun markInput(array: ReferenceValue) { inputs.add(array.id) }

    fun isInput(array: Int) = array in inputs

    /** Where the next byte of input read a byte at a time is. */
    fun nextInputPosition(): Int = position++

    /** What a symbol of input would be, were input as usual, if it is one. */
    fun shadow(symbol: SymbolicValue): Long? = shadows[symbol.symbol]

    fun setShadow(symbol: SymbolicValue, value: Long) { shadows[symbol.symbol] = value }

    fun decideNull(ref: ReferenceValue, isNull: Boolean) {
        nullable.remove(ref.id)
        if (isNull) nulls.add(ref.id)
    }

    //
    //  Forking
    //

    // Objects that another path has as well, which are copied once this one uses them
    @Transient private var shared: BitSet? = null

    /** A copy that shares the objects there are, until either path uses them. So nothing may hold on to one across a fork. */
    fun fork(): HeapArea {
        val copy = HeapArea(currentId(), LinkedHashMap(storage), HashMap(literalRefs), HashSet(nullable), HashSet(nulls), HashSet(inputs), HashMap(shadows), position)
        shared = BitSet(counter).apply { set(0, counter) }
        copy.shared = BitSet(counter).apply { set(0, counter) }
        return copy
    }

    /** Once a path has ended, objects no longer change. */
    fun seal(): HeapArea = also { shared = null }

    private fun use(id: Int): HeapValue {
        val value = storage.getValue(id)
        val shared = shared
        if (shared == null || !shared.get(id)) return value

        shared.clear(id)
        return ExecutionContextCloner.clone(value).also { if (it !== value) storage[id] = it }
    }

    fun allocateSymbol(ctx: ExecutionContext, type: PrimitiveTypeSignature): SymbolicValue {
        val desc = ctx.descriptorLibrary.getDescriptor(type)
        return SymbolicValue(nextId(), desc.stackType)
    }

    fun allocateSymbolicObject(ctx: ExecutionContext, type: ClassTypeSignature): ObjectType {
        val obj = when {
            type == BoxedTypeSignature.CHARACTER    -> allocateSymbolicBoxedObject(ctx, type, PrimitiveTypeSignature.CHAR)
            type == BoxedTypeSignature.BOOLEAN      -> allocateSymbolicBoxedObject(ctx, type, PrimitiveTypeSignature.BOOLEAN)
            type == BoxedTypeSignature.BYTE         -> allocateSymbolicBoxedObject(ctx, type, PrimitiveTypeSignature.BYTE)
            type == BoxedTypeSignature.SHORT        -> allocateSymbolicBoxedObject(ctx, type, PrimitiveTypeSignature.SHORT)
            type == BoxedTypeSignature.INTEGER      -> allocateSymbolicBoxedObject(ctx, type, PrimitiveTypeSignature.INT)
            type == BoxedTypeSignature.LONG         -> allocateSymbolicBoxedObject(ctx, type, PrimitiveTypeSignature.LONG)
            type == BoxedTypeSignature.FLOAT        -> allocateSymbolicBoxedObject(ctx, type, PrimitiveTypeSignature.FLOAT)
            type == BoxedTypeSignature.DOUBLE       -> allocateSymbolicBoxedObject(ctx, type, PrimitiveTypeSignature.DOUBLE)

            type.className == "java/lang/String"    -> allocateSymbolicString(ctx)

            else -> SymbolicObject(nextId(), type, mutableMapOf())
        }

        storage[obj.id] = obj
        return obj
    }

    fun getOrBox(value: StackValue): BoxedStackValueObject {
        var id = literalRefs[value]

        if (id == null) {
            val type = boxedTypeForStackType(value.type)
            id = nextId()
            val obj = BoxedStackValueObject(id, type, value)

            storage[id] = obj
            literalRefs[value] = id
        }

        return storage[id] as BoxedStackValueObject
    }

    private fun boxedTypeForStackType(type: StackType): ClassTypeSignature {
        return when (type) {
            StackType.REFERENCE -> ClassTypeSignature.OBJECT
            StackType.VOID      -> BoxedTypeSignature.VOID
            StackType.BYTE      -> BoxedTypeSignature.BYTE
            StackType.SHORT     -> BoxedTypeSignature.SHORT
            StackType.INT       -> BoxedTypeSignature.INTEGER
            StackType.LONG      -> BoxedTypeSignature.LONG
            StackType.FLOAT     -> BoxedTypeSignature.FLOAT
            StackType.DOUBLE    -> BoxedTypeSignature.DOUBLE
            StackType.CHAR      -> BoxedTypeSignature.CHARACTER
            StackType.BOOLEAN   -> BoxedTypeSignature.BOOLEAN
        }
    }

    fun allocateSymbolicArray(ctx: ExecutionContext, type: ArrayTypeSignature): SymbolicArray {
        val id = nextId()
        val arr = SymbolicArray(id, type, mutableMapOf(), allocateSymbol(ctx, PrimitiveTypeSignature.INT))
        storage[id] = arr
        return arr
    }

    fun allocateSymbolicBoxedObject(ctx: ExecutionContext, objType: ClassTypeSignature, type: PrimitiveTypeSignature): BoxedStackValueObject {
        val symbol = allocateSymbol(ctx, type)
        val obj = BoxedStackValueObject(nextId(), objType, symbol)
        storage[obj.id] = obj
        return obj
    }

    fun getOrAllocateString(str: String): BoxedStringObject {
        var id = literalRefs[str]

        if (id == null) {
            val value = ConcreteStringValue(str)
            val obj = BoxedStringObject(nextId(), ClassTypeSignature("java/lang/String"), value)
            id = obj.id

            literalRefs[str] = id
            storage[id] = obj
        }

        return storage[id] as BoxedStringObject
    }

    fun getOrAllocateClassObject(type: TypeSignature): ClassObject {
        var id = literalRefs[type]

        if (id == null) {
            id = nextId()
            val obj = ClassObject(id, ClassTypeSignature("java/lang/Class"), type)

            storage[id] = obj
            literalRefs[type] = id
        }

        return storage[id] as ClassObject
    }

    fun allocateSymbolicString(ctx: ExecutionContext, value: StringValue? = null): BoxedStringObject {
        val id = nextId()
        val value = value ?: SymbolicStringValue(nextId())

        val obj = BoxedStringObject(id, ClassTypeSignature("java/lang/String"), value)
        storage[id] = obj

        return obj
    }

    fun allocateSymbolicStringValue(): SymbolicStringValue {
        val id = nextId()
        return SymbolicStringValue(id)
    }

    //
    //  Concrete
    //

    fun allocateObject(ctx: ExecutionContext, type: ClassTypeSignature): ObjectType {

        // What their constructors make of the arguments is not known
        if (type.className == "java/lang/String")
            return allocateSymbolicString(ctx)

        Operators.primitiveOf(type)?.let { return allocateSymbolicBoxedObject(ctx, type, it.signature) }

        val id = nextId()
        val obj = ConcreteObject(id, type, mutableMapOf())
        storage[id] = obj
        return obj
    }

    fun allocateArray(type: ArrayTypeSignature, size: StackValue): SymbolicArray {
        val array = SymbolicArray(nextId(), type, mutableMapOf(), size, zeroed = true)
        storage[array.id] = array
        return array
    }

    fun allocateFunction(type: ClassTypeSignature, implementation: String, captures: List<StackValue>): FunctionObject {
        val function = FunctionObject(nextId(), type, mutableMapOf(), implementation, captures)
        storage[function.id] = function
        return function
    }

    //
    //  Promotion
    //

    fun promote(ctx: ExecutionContext, value: ReferenceValue, type: ReferenceTypeSignature) {

        val id = value.id
        val existing = use(id) as ObjectType

        val obj = when {
            type == BoxedTypeSignature.CHARACTER    -> BoxedStackValueObject(id, type as ClassTypeSignature, allocateSymbol(ctx, PrimitiveTypeSignature.CHAR))
            type == BoxedTypeSignature.BOOLEAN      -> BoxedStackValueObject(id, type as ClassTypeSignature, allocateSymbol(ctx, PrimitiveTypeSignature.BOOLEAN))
            type == BoxedTypeSignature.BYTE         -> BoxedStackValueObject(id, type as ClassTypeSignature, allocateSymbol(ctx, PrimitiveTypeSignature.BYTE))
            type == BoxedTypeSignature.SHORT        -> BoxedStackValueObject(id, type as ClassTypeSignature, allocateSymbol(ctx, PrimitiveTypeSignature.SHORT))
            type == BoxedTypeSignature.INTEGER      -> BoxedStackValueObject(id, type as ClassTypeSignature, allocateSymbol(ctx, PrimitiveTypeSignature.INT))
            type == BoxedTypeSignature.LONG         -> BoxedStackValueObject(id, type as ClassTypeSignature, allocateSymbol(ctx, PrimitiveTypeSignature.LONG))
            type == BoxedTypeSignature.FLOAT        -> BoxedStackValueObject(id, type as ClassTypeSignature, allocateSymbol(ctx, PrimitiveTypeSignature.FLOAT))
            type == BoxedTypeSignature.DOUBLE       -> BoxedStackValueObject(id, type as ClassTypeSignature, allocateSymbol(ctx, PrimitiveTypeSignature.DOUBLE))

            type.toString() == "Ljava/lang/String;"     -> BoxedStringObject(id, type as ClassTypeSignature, SymbolicStringValue(nextId()))
            type is ArrayTypeSignature -> SymbolicArray(id, type, mutableMapOf(), allocateSymbol(ctx, PrimitiveTypeSignature.INT))

            type is ClassTypeSignature -> SymbolicObject(id, type, existing.fields)

            else -> throw IllegalStateException("Unexpected object type for promotion ${existing.javaClass}, ${type}")
        }

        existing.fields.toMap(obj.fields)
        storage[obj.id] = obj
    }

    /** An array from elsewhere turned out to be of a subtype. */
    fun narrowArray(ref: ReferenceValue, type: ArrayTypeSignature) {
        val array = use(ref.id) as SymbolicArray
        storage[ref.id] = SymbolicArray(array.id, type, array.storage, array.size, array.zeroed, array.elementSizes, array.exact)
    }

    //
    //  Deref
    //

    /** The object referred to. Using it settles that the reference is not null. */
    fun dereference(ref: ReferenceValue): HeapValue {
        if (isNull(ref)) throw JavaFault("java/lang/NullPointerException")
        nullable.remove(ref.id)
        return use(ref.id)
    }

    /** The object referred to, without implying that the program can use it. */
    fun peek(ref: ReferenceValue): HeapValue = use(ref.id)

    fun classOf(ref: ReferenceValue): TypeSignature = (peek(ref) as ClassObject).value
}
