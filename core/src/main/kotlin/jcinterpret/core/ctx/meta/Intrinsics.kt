package jcinterpret.core.ctx.meta

import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.Operators
import jcinterpret.core.descriptors.MethodBindingMethodDescriptor
import jcinterpret.core.descriptors.MethodDescriptor
import jcinterpret.core.descriptors.PrimitiveTypeDescriptor
import jcinterpret.core.memory.heap.BoxedStackValueObject
import jcinterpret.core.memory.heap.ConcreteObject
import jcinterpret.core.memory.heap.SymbolicArray
import jcinterpret.core.memory.stack.*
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

        boxing[sig.toString()]?.let { return it }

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
                    val wanted = params.single()
                    push(c, enumConstants(c, sig.declaringClassSignature).firstOrNull { enumName(c, it) == wanted })
                }
                else -> null
            }
        }

        if (name == "clone" && sig.declaringClassSignature == ClassTypeSignature.OBJECT)
            return { c, self, _ -> (c.heapArea.peek(self!!) as? SymbolicArray)?.let { push(c, cloneArray(c, it)) } ?: false }

        return null
    }

    fun cloneArray(ctx: ExecutionContext, array: SymbolicArray): ReferenceValue {
        val copy = SymbolicArray(ctx.heapArea.nextId(), array.type as ArrayTypeSignature, array.storage.toMutableMap(), array.size, array.zeroed, array.elementSizes)
        ctx.heapArea.storage[copy.id] = copy
        return copy.ref()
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
