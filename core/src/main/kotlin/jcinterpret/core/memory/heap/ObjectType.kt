package jcinterpret.core.memory.heap

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.Operators
import jcinterpret.core.memory.stack.ConcreteValue
import jcinterpret.core.memory.stack.StackInt
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.core.memory.stack.SymbolicValue
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.ArrayTypeSignature
import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.ReferenceTypeSignature
import jcinterpret.signature.TypeSignature

@JsonSubTypes (
    JsonSubTypes.Type(ConcreteObject::class),
    JsonSubTypes.Type(SymbolicObject::class),
    JsonSubTypes.Type(SymbolicArray::class),
    JsonSubTypes.Type(BoxedObject::class)
)
@JsonTypeInfo(use= JsonTypeInfo.Id.CLASS, include= JsonTypeInfo.As.PROPERTY, property="@class")
abstract class ObjectType (
    override val id: Int,
    override val type: ReferenceTypeSignature,
    val fields: MutableMap<String, Field>
): HeapValue() {

    protected enum class Intent {
        GET,
        SET
    }

    protected abstract fun getField(owner: ClassTypeSignature, name: String, type: TypeSignature, intent: Intent, ctx: ExecutionContext): Field

    // Fields are identified by their declaring class, as a subclass may declare another of that name

    fun store(owner: ClassTypeSignature, name: String, type: TypeSignature, value: StackValue, ctx: ExecutionContext) {
        getField(owner, name, type, Intent.SET, ctx).value = value
    }

    fun load(owner: ClassTypeSignature, name: String, type: TypeSignature, ctx: ExecutionContext): StackValue =
        getField(owner, name, type, Intent.GET, ctx).value

    fun has(owner: ClassTypeSignature, name: String) = fields.containsKey(key(owner, name))

    protected fun key(owner: ClassTypeSignature, name: String) = "${owner.className}.$name"
}

/** An object that the program created. Its fields start out with their default values. */
@JsonTypeInfo(use= JsonTypeInfo.Id.CLASS, include= JsonTypeInfo.As.PROPERTY, property="@class")
open class ConcreteObject (
    id: Int,
    type: ClassTypeSignature,
    fields: MutableMap<String, Field>
): ObjectType(id, type, fields) {
    override val lookupType: ClassTypeSignature
        get() = type as ClassTypeSignature

    override fun getField(owner: ClassTypeSignature, name: String, type: TypeSignature, intent: Intent, ctx: ExecutionContext): Field =
        fields.getOrPut(key(owner, name)) {
            // What a library superclass put in its own fields is not known
            val declared = ctx.sourceLibrary.isDeclared(owner) || ctx.bytecodeLibrary.isDeclared(owner) || name.contains('$')
            if (declared || intent == Intent.SET) Field(name, type, ctx.descriptorLibrary.getDescriptor(type).defaultValue)
            else symbolicField(name, type, ctx)
        }
}

/** An instance of a functional interface, made from a lambda expression or method reference. */
@JsonTypeInfo(use= JsonTypeInfo.Id.CLASS, include= JsonTypeInfo.As.PROPERTY, property="@class")
class FunctionObject (
    id: Int,
    type: ClassTypeSignature,
    fields: MutableMap<String, Field>,
    /** Identifies the body to whichever library it came from. */
    val implementation: String,
    val captures: List<StackValue>
): ConcreteObject(id, type, fields)

/** An object that came from elsewhere. Its fields are symbolic, and created when first read. */
@JsonTypeInfo(use= JsonTypeInfo.Id.CLASS, include= JsonTypeInfo.As.PROPERTY, property="@class")
class SymbolicObject (
    id: Int,
    type: ClassTypeSignature,
    fields: MutableMap<String, Field>
): ObjectType(id, type, fields) {
    override val lookupType: ClassTypeSignature
        get() = type as ClassTypeSignature

    override fun getField(owner: ClassTypeSignature, name: String, type: TypeSignature, intent: Intent, ctx: ExecutionContext): Field =
        fields.getOrPut(key(owner, name)) {
            if (intent == Intent.GET) symbolicField(name, type, ctx)
            else Field(name, type, ctx.descriptorLibrary.getDescriptor(type).defaultValue)
        }
}

private fun ObjectType.symbolicField(name: String, type: TypeSignature, ctx: ExecutionContext): Field {
    val value = ctx.heapArea.allocateSymbolic(ctx, type)
    ctx.records.add(TraceRecord.DefaultInstanceFieldValue(ref(), name, value))
    return Field(name, type, value)
}

/**
 * An array. Elements are kept by index, where different index expressions are taken to be different
 * elements. Those of an array the program created are zero until stored to.
 */
@JsonTypeInfo(use= JsonTypeInfo.Id.CLASS, include= JsonTypeInfo.As.PROPERTY, property="@class")
class SymbolicArray (
    id: Int,
    type: ArrayTypeSignature,
    val storage: MutableMap<StackValue, StackValue>,
    val size: StackValue,
    zeroed: Boolean = false,
    /** For an array of arrays, the sizes of elements that have not been created yet. */
    var elementSizes: List<StackValue>? = null,
    /** Whether the program created it, so that it is of no subtype. */
    val exact: Boolean = zeroed
): ObjectType(id, type, mutableMapOf()) {
    var zeroed = zeroed
        private set

    /** Something may have assigned any of the elements. */
    fun forget() {
        storage.clear()
        elementSizes = null
        zeroed = false
    }

    override val lookupType: ClassTypeSignature
        get() = ClassTypeSignature.OBJECT

    val componentType: TypeSignature
        get() = (type as ArrayTypeSignature).componentType

    fun put(index: StackValue, value: StackValue) {
        storage[index] = value
    }

    fun get(index: StackValue, ctx: ExecutionContext): StackValue = storage.getOrPut(index) {
        val sizes = elementSizes
        when {
            sizes != null -> Operators.newArray(ctx, componentType as ArrayTypeSignature, sizes)
            zeroed && index is ConcreteValue<*> -> ctx.descriptorLibrary.getDescriptor(componentType).defaultValue
            else -> ctx.heapArea.allocateSymbolic(ctx, componentType).also { value ->
                // A byte or character of input stands for what it would usually be there
                if (value is SymbolicValue && index is ConcreteValue<*> && ctx.heapArea.isInput(id))
                    ctx.heapArea.setShadow(value, InputShape.at(index.number().toLong()))
            }
        }
    }

    override fun getField(owner: ClassTypeSignature, name: String, type: TypeSignature, intent: Intent, ctx: ExecutionContext): Field {
        throw IllegalStateException("Arrays do not have fields")
    }

    fun length(): StackValue = size
}
