package jcinterpret.core.ctx.meta

import jcinterpret.core.control.JavaFault
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.Operators
import jcinterpret.core.descriptors.MethodDescriptor
import jcinterpret.core.memory.heap.*
import jcinterpret.core.memory.stack.*
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.*
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier

/**
 * What the library methods that programs use the most do: to arrays, to collections, and to values that are
 * known. All are recorded as calls regardless. What becomes of something uncertain is to be unknown.
 */
object Library {

    /** What a call returns. Returning null instead leaves the result unknown. */
    private class Result(val value: StackValue?)

    private typealias Model = (ctx: ExecutionContext, self: ReferenceValue?, params: Array<StackValue>) -> Result?

    private val VOID = Result(null)

    fun find(descriptor: MethodDescriptor): Intrinsic? {
        val sig = descriptor.qualifiedSignature
        val owner = sig.declaringClassSignature.className
        val model: Model? = when {
            descriptor.isStatic && owner == "java/util/Arrays" -> arrays(sig)
            descriptor.isStatic && owner == "java/lang/System" && sig.methodSignature.name == "arraycopy" -> ::arraycopy
            descriptor.isStatic && owner == "java/lang/System" && sig.methodSignature.name == "getProperty" -> ::property
            descriptor.isStatic && owner == "java/util/Collections" -> collections(sig)
            owner == OPTIONAL.className -> optional(descriptor)
            !descriptor.isStatic && owner in INPUT -> input(sig)
            !descriptor.isStatic && (owner.startsWith("java/util/") || owner == "java/lang/Iterable") -> list(sig)
            else -> pure(descriptor)
        }
        return model?.let { record(descriptor, it) }
    }

    private fun record(descriptor: MethodDescriptor, model: Model): Intrinsic = call@{ ctx, self, params ->
        val result = model(ctx, self, params) ?: return@call false
        val sig = descriptor.qualifiedSignature
        val returned = result.value?.let { Operators.convert(ctx, it, sig.methodSignature.typeSignature.returnType) }
        if (returned != null) ctx.currentFrame.push(returned)
        ctx.records.add(
            if (self != null) TraceRecord.InstanceLibraryMethodCall(sig, self, params, returned)
            else TraceRecord.StaticLibraryMethodCall(sig, params, returned)
        )
        true
    }

    private fun int(value: StackValue): Int? = (value as? ConcreteValue<*>)?.takeIf { it.type != StackType.BOOLEAN }?.number()?.toInt()

    private fun result(value: Boolean) = Result(StackBoolean(value))

    //
    //  Arrays
    //

    private fun array(ctx: ExecutionContext, value: StackValue): SymbolicArray? {
        if (value !is ReferenceValue) return null
        if (ctx.heapArea.isNull(value)) throw JavaFault("java/lang/NullPointerException")
        return ctx.heapArea.dereference(value) as? SymbolicArray
    }

    /** The elements of an array in a range, if its size is known and not too large to go through. */
    private fun range(array: SymbolicArray, from: StackValue?, to: StackValue?): IntRange? {
        val size = int(array.size) ?: return null
        val start = if (from == null) 0 else int(from) ?: return null
        val end = if (to == null) size else int(to) ?: return null
        if (start > end) throw JavaFault("java/lang/IllegalArgumentException")
        if (start < 0 || end > size) throw JavaFault("java/lang/ArrayIndexOutOfBoundsException")
        return if (end - start <= MAX_ELEMENTS) start until end else null
    }

    private fun arrays(sig: QualifiedMethodSignature): Model? {
        val types = sig.methodSignature.typeSignature.argumentTypes
        // Those of a range take its bounds following the array
        val ranged = types.size >= 3 && types[1] == PrimitiveTypeSignature.INT && types[2] == PrimitiveTypeSignature.INT
        return when (sig.methodSignature.name) {
            "fill" -> { ctx, _, params -> fill(ctx, params, types.size == 4) }
            "sort", "parallelSort" -> { ctx, _, params -> sort(ctx, params, ranged, types.any { it.toString() == "Ljava/util/Comparator;" }) }
            "setAll", "parallelSetAll", "parallelPrefix" -> { ctx, _, params -> array(ctx, params[0])?.forget(); null }
            "copyOf" -> { ctx, _, params -> copy(ctx, params[0], null, params[1]) }
            "copyOfRange" -> { ctx, _, params -> copy(ctx, params[0], params[1], params[2]) }
            else -> null
        }
    }

    private fun fill(ctx: ExecutionContext, params: Array<StackValue>, ranged: Boolean): Result? {
        val array = array(ctx, params[0]) ?: return null
        val value = Operators.convert(ctx, params.last(), array.componentType)
        val range = if (ranged) range(array, params[1], params[2]) else range(array, null, null)
        if (range == null) { array.forget(); return VOID }
        for (i in range) array.put(StackInt(i), value)
        return VOID
    }

    private fun sort(ctx: ExecutionContext, params: Array<StackValue>, ranged: Boolean, compares: Boolean): Result? {
        val array = array(ctx, params[0]) ?: return null
        val range = if (ranged) range(array, params[1], params[2]) else range(array, null, null)
        val values = range?.takeIf { !compares || ctx.heapArea.isNull(params.last() as? ReferenceValue ?: StackNil) && params.last() is StackNil }
            ?.map { array.get(StackInt(it), ctx) }
        val sorted = values?.let { sorted(ctx, it) }
        if (range == null || sorted == null) { if (range == null || range.count() > 1) array.forget(); return VOID }
        range.forEachIndexed { k, i -> array.put(StackInt(i), sorted[k]) }
        return VOID
    }

    /** In order, if there is no doubt of what that is. Keeps the order of those that are equal. */
    private fun sorted(ctx: ExecutionContext, values: List<StackValue>): List<StackValue>? {
        val keys = values.map { key(ctx, it) ?: return null }
        if (keys.map { it.javaClass }.distinct().size > 1) return null
        @Suppress("UNCHECKED_CAST")
        return values.indices.sortedWith { a, b -> (keys[a] as Comparable<Any>).compareTo(keys[b]) }.map { values[it] }
    }

    private fun key(ctx: ExecutionContext, value: StackValue): Comparable<*>? = when (value) {
        is ConcreteValue<*> -> value.value as? Comparable<*>
        is ReferenceValue -> if (ctx.heapArea.isNull(value)) null else when (val obj = ctx.heapArea.peek(value)) {
            is BoxedStackValueObject -> (obj.value as? ConcreteValue<*>)?.value as? Comparable<*>
            is BoxedStringObject -> (obj.value as? ConcreteStringValue)?.value
            else -> null
        }
        else -> null
    }

    private fun copy(ctx: ExecutionContext, source: StackValue, from: StackValue?, to: StackValue): Result? {
        val array = array(ctx, source) ?: return null
        val start = if (from == null) 0 else int(from) ?: return null
        val end = int(to) ?: return null
        val size = int(array.size) ?: return null
        if (end < start) throw JavaFault(if (from == null) "java/lang/NegativeArraySizeException" else "java/lang/IllegalArgumentException")
        if (start < 0 || start > size) throw JavaFault("java/lang/ArrayIndexOutOfBoundsException")
        if (end - start > MAX_ELEMENTS) return null

        val copy = ctx.heapArea.allocateArray(array.type as ArrayTypeSignature, StackInt(end - start))
        for (i in start until minOf(end, size)) copy.put(StackInt(i - start), array.get(StackInt(i), ctx))
        return Result(copy.ref())
    }

    private fun arraycopy(ctx: ExecutionContext, self: ReferenceValue?, params: Array<StackValue>): Result? {
        val source = array(ctx, params[0]) ?: return null
        val target = array(ctx, params[2]) ?: return null
        val from = int(params[1])
        val to = int(params[3])
        val count = int(params[4])
        val sizes = int(source.size) to int(target.size)
        if (from == null || to == null || count == null || sizes.first == null || sizes.second == null || count > MAX_ELEMENTS) {
            if (count != 0) target.forget()
            return VOID
        }
        if (from < 0 || to < 0 || count < 0 || from + count > sizes.first!! || to + count > sizes.second!!)
            throw JavaFault("java/lang/ArrayIndexOutOfBoundsException")
        if ((source.componentType is PrimitiveTypeSignature || target.componentType is PrimitiveTypeSignature) && source.componentType != target.componentType)
            throw JavaFault("java/lang/ArrayStoreException")

        // As if by way of another array, as they may be the same
        val values = List(count) { source.get(StackInt(from + it), ctx) }
        for ((i, value) in values.withIndex()) {
            Operators.checkStore(ctx, target, value)
            target.put(StackInt(to + i), value)
        }
        return VOID
    }

    /** A system property that is set. A default given with it is of no use, as the property is. */
    private fun property(ctx: ExecutionContext, self: ReferenceValue?, params: Array<StackValue>): Result? {
        val name = text(ctx, params[0]) ?: return null
        val value = ctx.config.systemProperties[name] ?: return null
        return Result(ctx.heapArea.getOrAllocateString(value).ref())
    }

    //
    //  Input, if it does not run out
    //

    private val INPUT = setOf(
        "java/util/Scanner", "java/util/StringTokenizer", "java/io/BufferedReader", "java/io/Reader", "java/io/InputStreamReader",
        "java/io/InputStream", "java/io/FilterInputStream", "java/io/BufferedInputStream", "java/io/DataInputStream"
    )
    private val MORE = setOf("hasNext", "hasNextInt", "hasNextLong", "hasNextDouble", "hasNextLine", "hasMoreTokens", "hasMoreElements", "ready")

    private fun input(sig: QualifiedMethodSignature): Model? {
        val name = sig.methodSignature.name
        val arguments = sig.methodSignature.typeSignature.argumentTypes
        return when {
            name in MORE && arguments.isEmpty() -> { ctx, _, _ -> if (ctx.config.endlessInput) result(true) else null }
            // A byte or character at a time, which is what input as usual has next
            (name == "read" || name == "readByte" || name == "readUnsignedByte") && arguments.isEmpty() -> next@{ ctx, _, _ ->
                if (!ctx.config.endlessInput || !ctx.config.typicalInput) return@next null
                val byte = ctx.heapArea.allocateSymbol(ctx, PrimitiveTypeSignature.BYTE)
                ctx.heapArea.setShadow(byte, InputShape.at(ctx.heapArea.nextInputPosition().toLong()))
                Result(byte)
            }
            // What is read into the buffer is not known, but there is as much as it asked for
            name == "read" && arguments.isNotEmpty() && arguments[0] is ArrayTypeSignature -> read@{ ctx, _, params ->
                if (!ctx.config.endlessInput) return@read null
                val buffer = array(ctx, params[0]) ?: return@read null
                val count = (if (params.size == 3) int(params[2]) else int(buffer.size))?.takeIf { it > 0 } ?: return@read null
                forgetArrays(ctx, sig, params)
                if (ctx.config.typicalInput) ctx.heapArea.markInput(params[0] as ReferenceValue)
                Result(StackInt(count))
            }
            else -> null
        }
    }

    private val LINES = setOf("readLine", "nextLine", "next", "nextToken")

    /** Whether what a call returns is never null: a line or token of input, which never runs out. */
    fun neverNull(ctx: ExecutionContext, sig: QualifiedMethodSignature): Boolean =
        ctx.config.endlessInput && sig.declaringClassSignature.className in INPUT && sig.methodSignature.name in LINES

    //
    //  Calls that are not followed
    //

    /** Methods of the JDK that read the arrays they are passed, and do not write to them, whichever class they are of. */
    private val ARRAY_READERS = setOf(
        "<init>", "append", "insert", "print", "println", "printf", "format", "formatted", "write", "put", "wrap", "valueOf", "copyValueOf",
        "of", "ofEntries", "asList", "addAll", "join", "stream", "equals", "contentEquals", "hashCode", "toString", "invoke", "newInstance"
    )

    /** What a call that is not followed may have written to is no longer known. Only arrays that it takes as such are. */
    fun forgetArrays(ctx: ExecutionContext, sig: QualifiedMethodSignature, params: Array<StackValue>) {
        val owner = sig.declaringClassSignature.className
        val name = sig.methodSignature.name
        if (owner == "java/lang/reflect/Array") {
            if (name.startsWith("set")) forgetArray(ctx, params[0], 1)
            return
        }
        if (owner == "java/util/Arrays" || ((owner.startsWith("java/") || owner.startsWith("javax/")) && name in ARRAY_READERS)) return

        sig.methodSignature.typeSignature.argumentTypes.forEachIndexed { i, type ->
            var dimensions = 0
            var element = type
            while (element is ArrayTypeSignature) { dimensions++; element = element.componentType }
            forgetArray(ctx, params[i], dimensions)
        }
    }

    private fun forgetArray(ctx: ExecutionContext, value: StackValue, dimensions: Int) {
        if (dimensions == 0 || value !is ReferenceValue || ctx.heapArea.isNull(value)) return
        val array = ctx.heapArea.peek(value) as? SymbolicArray ?: return
        // Rows can be in use elsewhere, so are to be forgotten themselves
        val rows = if (dimensions > 1) array.storage.values.toList() else emptyList()
        array.forget()
        rows.forEach { forgetArray(ctx, it, dimensions - 1) }
    }

    //
    //  Optionals
    //

    private val OPTIONAL = ClassTypeSignature("java/util/Optional")
    private const val VALUE = "\$value"
    private const val PRESENT = "\$present"

    private fun optionalOf(ctx: ExecutionContext, value: StackValue?): Result {
        val obj = ctx.heapArea.allocateObject(ctx, OPTIONAL)
        obj.store(OPTIONAL, PRESENT, PrimitiveTypeSignature.BOOLEAN, StackBoolean(value != null), ctx)
        if (value != null) obj.store(OPTIONAL, VALUE, ClassTypeSignature.OBJECT, value, ctx)
        return Result(obj.ref())
    }

    /** Whether an optional holds a value, and which, if it is one that the program made. */
    private fun held(ctx: ExecutionContext, self: ReferenceValue?): Pair<Boolean, StackValue?>? {
        if (self == null || ctx.heapArea.isNull(self)) return null
        val obj = ctx.heapArea.peek(self) as? ConcreteObject ?: return null
        if (!obj.has(OPTIONAL, PRESENT)) return null
        val present = (obj.load(OPTIONAL, PRESENT, PrimitiveTypeSignature.BOOLEAN, ctx) as ConcreteValue<*>).number().toInt() != 0
        return present to if (present) obj.load(OPTIONAL, VALUE, ClassTypeSignature.OBJECT, ctx) else null
    }

    /** An optional holds what it was made of, which is given back as it was. */
    private fun optional(descriptor: MethodDescriptor): Model? {
        val sig = descriptor.qualifiedSignature
        val name = sig.methodSignature.name
        val arguments = sig.methodSignature.typeSignature.argumentTypes.size
        if (descriptor.isStatic) return when {
            name == "of" && arguments == 1 -> { ctx, _, params ->
                if (ctx.heapArea.isNull(params[0] as ReferenceValue)) throw JavaFault("java/lang/NullPointerException")
                optionalOf(ctx, params[0])
            }
            name == "ofNullable" && arguments == 1 -> { ctx, _, params ->
                val value = params[0] as ReferenceValue
                // Whether something that came from elsewhere is null is not known
                when {
                    ctx.heapArea.isNull(value) -> optionalOf(ctx, null)
                    ctx.heapArea.peek(value) is ConcreteObject || ctx.heapArea.peek(value) is BoxedObject<*> -> optionalOf(ctx, value)
                    else -> null
                }
            }
            name == "empty" && arguments == 0 -> { ctx, _, _ -> optionalOf(ctx, null) }
            else -> null
        }
        return when {
            (name == "get" || name == "orElseThrow") && arguments == 0 -> { ctx, self, _ ->
                held(ctx, self)?.let { (present, value) -> if (present) Result(value) else throw JavaFault("java/util/NoSuchElementException") }
            }
            name == "orElse" && arguments == 1 -> { ctx, self, params -> held(ctx, self)?.let { (present, value) -> Result(if (present) value else params[0]) } }
            name == "isPresent" && arguments == 0 -> { ctx, self, _ -> held(ctx, self)?.let { result(it.first) } }
            name == "isEmpty" && arguments == 0 -> { ctx, self, _ -> held(ctx, self)?.let { result(!it.first) } }
            else -> null
        }
    }

    //
    //  Lists, stacks and queues
    //

    private val LIST = ClassTypeSignature("java/util/List")
    private const val ELEMENTS = "\$list"
    private const val SIZE = "\$size"

    private val STACK = "java/util/Stack"
    private val MODELLED = setOf("java/util/ArrayList", "java/util/LinkedList", "java/util/Vector", STACK, "java/util/ArrayDeque")
    private val INDEXED = setOf("java/util/Vector", STACK)

    /** Those that do not change what a collection holds. */
    private val READERS = setOf(
        "toString", "contains", "containsAll", "indexOf", "lastIndexOf", "hashCode", "equals", "toArray", "stream", "parallelStream", "forEach",
        "trimToSize", "ensureCapacity", "capacity", "search", "getClass", "copyInto", "spliterator"
    )

    /** The elements of a collection that the program created, which are kept in an array of their own. */
    private class Elements(val ctx: ExecutionContext, val owner: ConcreteObject, private val storage: SymbolicArray, size: Int) {
        val type get() = owner.lookupType.className

        var size = size
            private set

        private fun resize(to: Int) {
            size = to
            owner.store(LIST, SIZE, PrimitiveTypeSignature.INT, StackInt(to), ctx)
        }

        operator fun get(i: Int) = storage.get(StackInt(i), ctx)
        fun set(i: Int, value: StackValue) = get(i).also { storage.put(StackInt(i), value) }

        fun insert(at: Int, value: StackValue) {
            for (i in size downTo at + 1) storage.put(StackInt(i), get(i - 1))
            storage.put(StackInt(at), value)
            resize(size + 1)
        }

        fun remove(at: Int): StackValue {
            val removed = get(at)
            for (i in at until size - 1) storage.put(StackInt(i), get(i + 1))
            resize(size - 1)
            return removed
        }

        fun clear() = resize(0)
        fun toList() = List(size) { get(it) }
        fun replace(values: List<StackValue>) {
            values.forEachIndexed { i, value -> storage.put(StackInt(i), value) }
            resize(values.size)
        }

        fun forget() = owner.store(LIST, SIZE, PrimitiveTypeSignature.INT, StackInt(-1), ctx)
    }

    private fun collection(ctx: ExecutionContext, ref: StackValue?): ConcreteObject? {
        if (ref !is ReferenceValue || ctx.heapArea.isNull(ref)) return null
        return (ctx.heapArea.peek(ref) as? ConcreteObject)?.takeIf { it.lookupType.className in MODELLED }
    }

    private fun elements(ctx: ExecutionContext, ref: StackValue?): Elements? {
        val owner = collection(ctx, ref)?.takeIf { it.has(LIST, SIZE) } ?: return null
        val size = (owner.load(LIST, SIZE, PrimitiveTypeSignature.INT, ctx) as StackInt).value
        if (size < 0) return null
        val storage = owner.load(LIST, ELEMENTS, ClassTypeSignature.OBJECT.boxToArray(1), ctx) as ReferenceValue
        return Elements(ctx, owner, ctx.heapArea.peek(storage) as SymbolicArray, size)
    }

    /** Whether what a collection holds is followed, even if it is no longer known. */
    fun isFollowed(ctx: ExecutionContext, ref: ReferenceValue) = collection(ctx, ref)?.has(LIST, SIZE) == true

    /** What a collection holds, if that is known. */
    fun elementsOf(ctx: ExecutionContext, ref: ReferenceValue): List<StackValue>? = elements(ctx, ref)?.toList()

    /** Something may have changed a collection in a way that is not known. */
    fun forget(ctx: ExecutionContext, ref: ReferenceValue) { elements(ctx, ref)?.forget() }

    private fun start(ctx: ExecutionContext, self: ReferenceValue, initial: List<StackValue>?) {
        val owner = collection(ctx, self) ?: return
        val storage = ctx.heapArea.allocateArray(ClassTypeSignature.OBJECT.boxToArray(1), StackInt(0))
        owner.store(LIST, ELEMENTS, storage.type, storage.ref(), ctx)
        owner.store(LIST, SIZE, PrimitiveTypeSignature.INT, StackInt(initial?.size ?: -1), ctx)
        initial?.forEachIndexed { i, value -> storage.put(StackInt(i), value) }
    }

    private fun list(sig: QualifiedMethodSignature): Model? {
        val name = sig.methodSignature.name
        val types = sig.methodSignature.typeSignature.argumentTypes
        if (name == "<init>") return { ctx, self, params ->
            val initial = params.singleOrNull()
            when {
                params.isEmpty() || types.all { it == PrimitiveTypeSignature.INT } -> {
                    if (initial != null && (int(initial) ?: 0) < 0 && collection(ctx, self) != null) throw JavaFault("java/lang/IllegalArgumentException")
                    start(ctx, self!!, emptyList())
                }
                else -> start(ctx, self!!, initial?.let { elements(ctx, it)?.toList() })
            }
            null
        }
        if (name in READERS) return null

        val indexed = types.firstOrNull() == PrimitiveTypeSignature.INT
        return { ctx, self, params ->
            elements(ctx, self)?.let { elements -> operate(elements, name, indexed, params).also { if (it == null) elements.forget() } }
        }
    }

    private fun index(elements: Elements, value: StackValue, end: Int): Int? {
        val index = int(value) ?: return null
        if (index < 0 || index >= end) throw JavaFault(if (elements.type in INDEXED) "java/lang/ArrayIndexOutOfBoundsException" else "java/lang/IndexOutOfBoundsException")
        return index
    }

    private fun first(elements: Elements, take: Boolean, orElse: StackValue? = null): Result = end(elements, 0, take, orElse)
    private fun last(elements: Elements, take: Boolean, orElse: StackValue? = null): Result = end(elements, elements.size - 1, take, orElse)

    private fun end(elements: Elements, at: Int, take: Boolean, orElse: StackValue?): Result {
        if (elements.size == 0) return Result(orElse ?: throw JavaFault(if (elements.type == STACK) "java/util/EmptyStackException" else "java/util/NoSuchElementException"))
        return Result(if (take) elements.remove(at) else elements[at])
    }

    private fun operate(elements: Elements, name: String, indexed: Boolean, params: Array<StackValue>): Result? {
        val isStack = elements.type == STACK
        // Only these accept null
        val added = params.lastOrNull()
        if (elements.type == "java/util/ArrayDeque" && name in ADDING && added is ReferenceValue && elements.ctx.heapArea.isNull(added))
            throw JavaFault("java/lang/NullPointerException")

        return when (name) {
            "size" -> Result(StackInt(elements.size))
            "isEmpty", "empty" -> result(elements.size == 0)
            "add" -> if (indexed && params.size == 2) index(elements, params[0], elements.size + 1)?.let { elements.insert(it, params[1]); VOID }
                else { elements.insert(elements.size, params[0]); result(true) }
            "insertElementAt" -> index(elements, params[1], elements.size + 1)?.let { elements.insert(it, params[0]); VOID }
            "offer", "offerLast" -> { elements.insert(elements.size, params[0]); result(true) }
            "addLast", "addElement" -> { elements.insert(elements.size, params[0]); VOID }
            "addFirst" -> { elements.insert(0, params[0]); VOID }
            "offerFirst" -> { elements.insert(0, params[0]); result(true) }
            "push" -> if (isStack) { elements.insert(elements.size, params[0]); Result(params[0]) } else { elements.insert(0, params[0]); VOID }
            "get", "elementAt" -> index(elements, params[0], elements.size)?.let { Result(elements[it]) } ?: return unknownElement(elements)
            "set" -> index(elements, params[0], elements.size)?.let { Result(elements.set(it, params[1])) }
            "setElementAt" -> index(elements, params[1], elements.size)?.let { elements.set(it, params[0]); VOID }
            "remove" -> when {
                params.isEmpty() -> first(elements, true)
                indexed -> index(elements, params[0], elements.size)?.let { Result(elements.remove(it)) }
                else -> removeEqual(elements, params[0])
            }
            "removeElementAt" -> index(elements, params[0], elements.size)?.let { elements.remove(it); VOID }
            "removeFirst" -> first(elements, true)
            "removeLast" -> last(elements, true)
            "poll", "pollFirst" -> first(elements, true, StackNil)
            "pollLast" -> last(elements, true, StackNil)
            "pop" -> if (isStack) last(elements, true) else first(elements, true)
            "peek" -> if (isStack) last(elements, false) else first(elements, false, StackNil)
            "peekFirst" -> first(elements, false, StackNil)
            "peekLast" -> last(elements, false, StackNil)
            "element", "getFirst", "firstElement" -> first(elements, false)
            "getLast", "lastElement" -> last(elements, false)
            "clear", "removeAllElements" -> { elements.clear(); VOID }
            "addAll" -> if (params.size != 1) null else elements(elements.ctx, params[0])?.toList()?.let { values ->
                values.forEach { elements.insert(elements.size, it) }
                result(values.isNotEmpty())
            }
            "sort" -> if (params.single() !is StackNil) null else sorted(elements.ctx, elements.toList())?.let { elements.replace(it); VOID }
            else -> null
        }
    }

    private val ADDING = setOf("add", "addFirst", "addLast", "offer", "offerFirst", "offerLast", "push")

    /** An index that is not known still does not change anything. */
    private fun unknownElement(elements: Elements): Result =
        Result(elements.ctx.heapArea.allocateSymbolic(elements.ctx, ClassTypeSignature.OBJECT))

    /** Removes the first that is equal, as long as it is known of those before it that they are not. */
    private fun removeEqual(elements: Elements, value: StackValue): Result? {
        val wanted = key(elements.ctx, value)
        for (i in 0 until elements.size) {
            if (elements[i] == value) { elements.remove(i); return result(true) }
            val other = key(elements.ctx, elements[i])
            if (wanted == null || other == null) return null
            if (other == wanted) { elements.remove(i); return result(true) }
        }
        return result(false)
    }

    private fun collections(sig: QualifiedMethodSignature): Model? {
        val types = sig.methodSignature.typeSignature.argumentTypes
        return when (sig.methodSignature.name) {
            "sort" -> { ctx, _, params -> elements(ctx, params[0])?.let { list ->
                val sorted = if (params.size == 1 || params[1] is StackNil) sorted(ctx, list.toList()) else null
                if (sorted != null) list.replace(sorted) else if (list.size > 1) list.forget()
                VOID
            } }
            "reverse" -> { ctx, _, params -> elements(ctx, params[0])?.let { it.replace(it.toList().reversed()); VOID } }
            "swap" -> { ctx, _, params -> elements(ctx, params[0])?.let { list ->
                val i = index(list, params[1], list.size)
                val j = index(list, params[2], list.size)
                if (i == null || j == null) list.forget() else list.set(i, list.set(j, list[i]))
                VOID
            } }
            "fill" -> { ctx, _, params -> elements(ctx, params[0])?.let { list -> list.replace(List(list.size) { params[1] }); VOID } }
            "shuffle", "rotate", "replaceAll", "copy" -> { ctx, _, params -> (params[0] as? ReferenceValue)?.let { forget(ctx, it) }; null }
            "addAll" -> if (types.size != 2) null else { ctx, _, params -> elements(ctx, params[0])?.let { list ->
                val values = array(ctx, params[1])?.let { array -> range(array, null, null)?.map { array.get(StackInt(it), ctx) } }
                if (values == null) { list.forget(); null } else { values.forEach { list.insert(list.size, it) }; result(values.isNotEmpty()) }
            } }
            else -> null
        }
    }

    //
    //  Functions of values
    //

    private val PURE = setOf(
        "java/lang/Math", "java/lang/StrictMath", "java/lang/String", "java/lang/Character", "java/lang/Integer", "java/lang/Long",
        "java/lang/Double", "java/lang/Float", "java/lang/Boolean", "java/lang/Byte", "java/lang/Short"
    )

    /** Those whose result depends on more than their arguments, and one that makes a difference by itself. */
    private val IMPURE = setOf("random", "getInteger", "getLong", "getBoolean", "intern", "<init>", "toString", "hashCode", "equals", "valueOf")

    /** Methods that can be called for real, as all they do is compute a primitive or a string from others. */
    private fun pure(descriptor: MethodDescriptor): Model? {
        val sig = descriptor.qualifiedSignature
        val owner = sig.declaringClassSignature.className
        val name = sig.methodSignature.name
        val isString = owner == "java/lang/String"
        if (owner !in PURE) return null
        // Those of boxes are known already, as are the first few of strings
        if (!descriptor.isStatic && !isString) return null
        if (name in IMPURE && !(descriptor.isStatic && name == "toString" && !isString)) return null

        val types = sig.methodSignature.typeSignature.argumentTypes.map { real(it) ?: return null }
        real(sig.methodSignature.typeSignature.returnType) ?: return null
        val method = try {
            Class.forName(owner.replace('/', '.')).getMethod(name, *types.toTypedArray())
        } catch (e: NoSuchMethodException) {
            return null
        }
        if (Modifier.isStatic(method.modifiers) != descriptor.isStatic) return null

        return call@{ ctx, self, params ->
            val target = if (self == null) null else text(ctx, self) ?: return@call null
            val arguments = params.mapIndexed { i, param -> argument(ctx, param, types[i]) ?: return@call null }
            val result = try {
                method.invoke(target, *arguments.toTypedArray())
            } catch (e: InvocationTargetException) {
                val cause = e.targetException
                if (cause !is Exception) return@call null
                throw JavaFault(cause.javaClass.name.replace('.', '/'))
            }
            val value: StackValue = if (result is String) {
                // Text that is this long is not worth keeping
                if (result.length > MAX_TEXT) return@call null
                ctx.heapArea.getOrAllocateString(result).ref()
            } else jcinterpret.core.ctx.frame.interpreted.Construction.constant(ctx, result, sig.methodSignature.typeSignature.returnType)
            Result(value)
        }
    }

    private fun real(type: TypeSignature): Class<*>? = when (type.toString()) {
        "I" -> Int::class.javaPrimitiveType
        "J" -> Long::class.javaPrimitiveType
        "F" -> Float::class.javaPrimitiveType
        "D" -> Double::class.javaPrimitiveType
        "C" -> Char::class.javaPrimitiveType
        "B" -> Byte::class.javaPrimitiveType
        "S" -> Short::class.javaPrimitiveType
        "Z" -> Boolean::class.javaPrimitiveType
        "Ljava/lang/String;" -> String::class.java
        "Ljava/lang/CharSequence;" -> CharSequence::class.java
        else -> null
    }

    private fun text(ctx: ExecutionContext, value: StackValue): String? {
        if (value !is ReferenceValue) return null
        if (ctx.heapArea.isNull(value)) return null
        return ((ctx.heapArea.peek(value) as? BoxedStringObject)?.value as? ConcreteStringValue)?.value
    }

    private fun argument(ctx: ExecutionContext, value: StackValue, type: Class<*>): Any? {
        if (!type.isPrimitive) return text(ctx, value)
        val concrete = value as? ConcreteValue<*> ?: return null
        val n = concrete.number()
        return when (type.name) {
            "int" -> n.toInt()
            "long" -> n.toLong()
            "float" -> n.toFloat()
            "double" -> n.toDouble()
            "char" -> n.toInt().toChar()
            "byte" -> n.toByte()
            "short" -> n.toShort()
            else -> n.toInt() != 0
        }
    }

    private const val MAX_ELEMENTS = 4096
    private const val MAX_TEXT = 1 shl 16
}
