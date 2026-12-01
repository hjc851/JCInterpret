package jcinterpret.core.ctx.meta

import jcinterpret.core.control.JavaFault
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.Operators
import jcinterpret.core.descriptors.MethodBindingMethodDescriptor
import jcinterpret.core.descriptors.MethodDescriptor
import jcinterpret.core.descriptors.PrimitiveTypeDescriptor
import jcinterpret.core.memory.heap.*
import jcinterpret.core.memory.stack.*
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.*

/** Library methods, and methods without a body, that the language itself relies on. */
object Intrinsics {
    private val ENUM = ClassTypeSignature("java/lang/Enum")
    private val STRING = ClassTypeSignature("java/lang/String")

    // Not names that a program could declare
    private const val NAME = "\$name"
    private const val ORDINAL = "\$ordinal"

    fun initialiseEnum(ctx: ExecutionContext, obj: ConcreteObject, name: StackValue, ordinal: StackValue) {
        obj.store(ENUM, NAME, STRING, name, ctx)
        obj.store(ENUM, ORDINAL, PrimitiveTypeSignature.INT, ordinal, ctx)
    }

    /** The constants of an enum in order of declaration, if it has been initialised. */
    fun enumConstants(ctx: ExecutionContext, type: ClassTypeSignature): List<StackReference> =
        ctx.classArea.getClass(type).staticFields.values
            .mapNotNull { it.value as? StackReference }
            .distinct()
            .mapNotNull { ref -> (ctx.heapArea.peek(ref) as? ConcreteObject)?.let { ref to it } }
            .filter { (_, obj) -> obj.has(ENUM, ORDINAL) && ctx.descriptorLibrary.isAssignable(obj.type, type) }
            .sortedBy { (_, obj) -> (obj.load(ENUM, ORDINAL, PrimitiveTypeSignature.INT, ctx) as StackInt).value }
            .map { it.first }

    fun enumName(ctx: ExecutionContext, ref: ReferenceValue): StackValue? =
        (ctx.heapArea.peek(ref) as? ConcreteObject)?.takeIf { it.has(ENUM, NAME) }?.load(ENUM, NAME, STRING, ctx)

    fun find(ctx: ExecutionContext, descriptor: MethodDescriptor): Intrinsic? {
        val sig = descriptor.qualifiedSignature
        val name = sig.methodSignature.name

        // Compilers check for null by calling this
        if (sig.toString() == "Ljava/util/Objects;requireNonNull(Ljava/lang/Object;)Ljava/lang/Object;") return recorded(sig) { c, _, params ->
            c.heapArea.dereference(params.single() as ReferenceValue)
            push(c, params.single())
        }

        // Assertions are disabled, as they are for source. Asked by the compiled form of `assert`
        if (sig.toString() == "Ljava/lang/Class;desiredAssertionStatus()Z") return { c, _, _ -> push(c, StackBoolean(false)) }

        boxing[sig.toString()]?.let { return it }
        strings[sig.toString()]?.let { return recorded(sig, it) }

        val isLibrary = !ctx.sourceLibrary.isDeclared(sig.declaringClassSignature) && !ctx.bytecodeLibrary.isDeclared(sig.declaringClassSignature)
        if (isLibrary && sig.methodSignature.toString() == "iterator()Ljava/util/Iterator;") return recorded(sig, ::iterator)
        if (sig.declaringClassSignature == ITERATOR) when (sig.methodSignature.toString()) {
            "hasNext()Z" -> return recorded(sig, ::hasNext)
            "next()Ljava/lang/Object;" -> return recorded(sig, ::next)
            // Which of the elements is gone is not followed
            "remove()V" -> return { c, self, _ ->
                position(c, self)?.let { Library.forget(c, it.iterator.load(ITERATOR, COLLECTION, ClassTypeSignature.OBJECT, c) as ReferenceValue) }
                false
            }
        }

        if (sig.declaringClassSignature == ENUM && name == "valueOf") return { c, _, params ->
            val type = (c.heapArea.peek(params[0] as ReferenceValue) as? ClassObject)?.value as? ClassTypeSignature
            push(c, type?.takeIf { c.classArea.isClassLoaded(it) }?.let { constantNamed(c, it, params[1]) })
        }

        if (sig.declaringClassSignature == ENUM) return when (name) {
            "name", "toString" -> { c, self, _ -> push(c, enumName(c, self!!)) }
            "ordinal" -> { c, self, _ ->
                val obj = c.heapArea.peek(self!!) as? ConcreteObject
                push(c, obj?.takeIf { it.has(ENUM, ORDINAL) }?.load(ENUM, ORDINAL, PrimitiveTypeSignature.INT, c))
            }
            "<init>" -> { c, self, params ->
                (c.heapArea.peek(self!!) as? ConcreteObject)?.let { initialiseEnum(c, it, params[0], params[1]) }
                true
            }
            else -> null
        }

        // An enum's values() and valueOf() are implied by the source, and not written in it
        if (descriptor is MethodBindingMethodDescriptor && descriptor.binding.declaringClass.isEnum && descriptor.isStatic
            && ctx.sourceLibrary.isDeclared(sig.declaringClassSignature) && ctx.sourceLibrary.getDeclaration(sig) == null) {
            return when (name) {
                "values" -> { c, _, _ ->
                    val constants = enumConstants(c, sig.declaringClassSignature)
                    val array = c.heapArea.allocateArray(sig.declaringClassSignature.boxToArray(1), StackInt(constants.size))
                    constants.forEachIndexed { i, constant -> array.put(StackInt(i), constant) }
                    push(c, array.ref())
                }
                "valueOf" -> { c, _, params ->
                    push(c, constantNamed(c, sig.declaringClassSignature, params.single()))
                }
                else -> null
            }
        }

        if (name == "clone" && sig.declaringClassSignature == ClassTypeSignature.OBJECT)
            return { c, self, _ -> (c.heapArea.peek(self!!) as? SymbolicArray)?.let { push(c, cloneArray(c, it)) } ?: false }

        return if (isLibrary) Library.find(descriptor) else null
    }

    fun cloneArray(ctx: ExecutionContext, array: SymbolicArray): ReferenceValue {
        val copy = SymbolicArray(ctx.heapArea.nextId(), array.type as ArrayTypeSignature, array.storage.toMutableMap(), array.size, array.zeroed, array.elementSizes, array.exact)
        ctx.heapArea.storage[copy.id] = copy
        return copy.ref()
    }

    private fun constantNamed(ctx: ExecutionContext, type: ClassTypeSignature, name: StackValue): StackReference? {
        val wanted = text(ctx, name) ?: return null
        return enumConstants(ctx, type).firstOrNull { text(ctx, enumName(ctx, it)) == wanted }
            ?: throw JavaFault("java/lang/IllegalArgumentException")
    }

    //
    //  Strings
    //

    /** The text of a string, if it is known. */
    private fun text(ctx: ExecutionContext, value: StackValue?): String? =
        (value as? ReferenceValue)?.takeIf { !ctx.heapArea.isNull(it) }
            ?.let { ctx.heapArea.peek(it) as? BoxedStringObject }
            ?.let { it.value as? ConcreteStringValue }?.value

    /** Records the call as a library call, even though its result is known. */
    private fun recorded(sig: QualifiedMethodSignature, body: Intrinsic): Intrinsic = { ctx, self, params ->
        val frame = ctx.currentFrame
        val known = body(ctx, self, params)
        // Otherwise a method of the program was called instead, whose result is not known yet
        if (known && ctx.currentFrame === frame) ctx.records.add(
            if (self != null) TraceRecord.InstanceLibraryMethodCall(sig, self, params, frame.peek())
            else TraceRecord.StaticLibraryMethodCall(sig, params, frame.peek())
        )
        known
    }

    private val TO_STRING = SignatureParser("toString()Ljava/lang/String;").parseMethodSignature()

    /** Those that compilers use to implement switches on strings, and concatenation. */
    private val strings: Map<String, Intrinsic> = mapOf(
        "${STRING}hashCode()I" to { ctx, self, _ -> push(ctx, text(ctx, self)?.let { StackInt(it.hashCode()) }) },

        "${STRING}equals(Ljava/lang/Object;)Z" to { ctx, self, params ->
            val l = text(ctx, self)
            val r = text(ctx, params.single())
            push(ctx, if (l != null && r != null) StackBoolean(l == r) else null)
        },

        "${STRING}valueOf(Ljava/lang/Object;)Ljava/lang/String;" to { ctx, _, params ->
            val ref = params.single() as ReferenceValue
            val obj = if (ctx.heapArea.isNull(ref)) null else ctx.heapArea.peek(ref)
            val toString = obj?.takeIf { ctx.classArea.isClassLoaded(it.lookupType) && !ctx.heapArea.mayBeNull(ref) }
                ?.let { ctx.classArea.getClass(it.lookupType).tryResolveVirtualMethod(TO_STRING) }

            when {
                obj is BoxedStringObject -> push(ctx, ref)
                toString?.isProvided == true -> { toString.invoke(ctx, ref, emptyArray()); true }
                obj != null && enumName(ctx, ref) != null -> push(ctx, enumName(ctx, ref))
                obj == null || obj is BoxedStackValueObject ->
                    push(ctx, ctx.heapArea.allocateSymbolicString(ctx, Operators.stringValue(ctx, ref)).ref())
                else -> false
            }
        }
    )

    //
    //  Iteration
    //

    private val ITERATOR = ClassTypeSignature("java/util/Iterator")
    private const val ELEMENTS = "\$elements"
    private const val INDEX = "\$index"
    private const val COLLECTION = "\$collection"

    private val ADDERS = setOf("add", "addFirst", "addLast", "addElement", "offer", "offerFirst", "offerLast", "push")

    /** What the program has been seen to add to a collection. */
    fun elementsOf(ctx: ExecutionContext, collection: ReferenceValue): List<StackValue>? =
        if (Library.isFollowed(ctx, collection)) Library.elementsOf(ctx, collection) else ctx.records.callsOn(collection)
            .filter { it.method.methodSignature.name in ADDERS }
            .mapNotNull { it.params.lastOrNull() }
            .ifEmpty { null }

    private fun iterator(ctx: ExecutionContext, self: ReferenceValue?, params: Array<StackValue>): Boolean {
        val elements = elementsOf(ctx, self!!) ?: return false

        val array = ctx.heapArea.allocateArray(ClassTypeSignature.OBJECT.boxToArray(1), StackInt(elements.size))
        elements.forEachIndexed { i, element -> array.put(StackInt(i), element) }

        val iterator = ctx.heapArea.allocateObject(ctx, ITERATOR) as ConcreteObject
        iterator.store(ITERATOR, ELEMENTS, array.type, array.ref(), ctx)
        iterator.store(ITERATOR, INDEX, PrimitiveTypeSignature.INT, StackInt(0), ctx)
        iterator.store(ITERATOR, COLLECTION, ClassTypeSignature.OBJECT, self, ctx)
        return push(ctx, iterator.ref())
    }

    private class Position(val iterator: ConcreteObject, val elements: SymbolicArray, val index: StackInt) {
        val hasNext get() = index.value < (elements.size as StackInt).value
    }

    private fun position(ctx: ExecutionContext, ref: ReferenceValue?): Position? {
        val iterator = ctx.heapArea.peek(ref!!) as? ConcreteObject ?: return null
        if (!iterator.has(ITERATOR, ELEMENTS)) return null

        val elements = iterator.load(ITERATOR, ELEMENTS, ClassTypeSignature.OBJECT.boxToArray(1), ctx) as ReferenceValue
        val index = iterator.load(ITERATOR, INDEX, PrimitiveTypeSignature.INT, ctx) as StackInt
        return Position(iterator, ctx.heapArea.peek(elements) as SymbolicArray, index)
    }

    private fun hasNext(ctx: ExecutionContext, self: ReferenceValue?, params: Array<StackValue>): Boolean =
        push(ctx, position(ctx, self)?.let { StackBoolean(it.hasNext) })

    private fun next(ctx: ExecutionContext, self: ReferenceValue?, params: Array<StackValue>): Boolean {
        val position = position(ctx, self) ?: return false
        if (!position.hasNext) throw JavaFault("java/util/NoSuchElementException")

        val element = position.elements.get(position.index, ctx)
        position.iterator.store(ITERATOR, INDEX, PrimitiveTypeSignature.INT, StackInt(position.index.value + 1), ctx)
        return push(ctx, element)
    }

    private fun push(ctx: ExecutionContext, value: StackValue?): Boolean {
        if (value != null) ctx.currentFrame.push(value)
        return value != null
    }

    /** Boxing is compiled to calls, so treating those as library calls would hide what they do. */
    private val boxing: Map<String, Intrinsic> = buildMap {
        for (type in PrimitiveTypeDescriptor.entries) {
            if (type == PrimitiveTypeDescriptor.VOID) continue

            put("${type.boxedType}valueOf(${type.signature})${type.boxedType}") { ctx, _, params ->
                push(ctx, Operators.box(ctx, params.single(), type.boxedType))
            }

            for (to in PrimitiveTypeDescriptor.entries) {
                if (to == PrimitiveTypeDescriptor.VOID) continue
                put("${type.boxedType}${to.name.lowercase()}Value()${to.signature}") { ctx, self, _ ->
                    val box = ctx.heapArea.peek(self!!) as? BoxedStackValueObject
                    push(ctx, box?.let { Operators.convert(ctx, it.value, to.stackType) })
                }
            }
        }
    }
}
