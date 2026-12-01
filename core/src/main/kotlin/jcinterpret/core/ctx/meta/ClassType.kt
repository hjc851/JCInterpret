package jcinterpret.core.ctx.meta

import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.descriptors.ClassTypeDescriptor
import jcinterpret.core.memory.heap.Field
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.MethodSignature
import jcinterpret.signature.TypeSignature

/** The methods that a class declares, which are the same on every path. */
class MethodTable(val static: Map<String, Method>, val virtual: Map<String, Method>)

class ClassType(
    val classArea: ClassArea,
    val descriptor: ClassTypeDescriptor,
    val staticFields: MutableMap<String, Field>,
    val methods: MethodTable,
    /** Whether static initialisers have been run, or at least started. */
    var initialised: Boolean
) {
    val staticMethods get() = methods.static
    val virtualMethods get() = methods.virtual

    // What was found before. A class can only be searched once those it extends are loaded, so this does not change
    private val resolved = HashMap<String, Method>()

    /** Those of a library class are created when first used. */
    fun getStaticField(ctx: ExecutionContext, name: String, fieldType: TypeSignature): Field = staticFields.getOrPut(name) {
        val value = ctx.heapArea.allocateSymbolic(ctx, fieldType, mayBeNull = false)
        ctx.records.add(TraceRecord.DefaultStaticFieldValue(descriptor.signature, name, value))
        Field(name, fieldType, value)
    }

    private val superclass get() = descriptor.superclass?.let { classArea.getClass(it) }
    private val interfaces get() = descriptor.interfaces.map { classArea.getClass(it) }

    fun resolveStaticMethod(sig: MethodSignature): Method =
        generateSequence(this) { it.superclass }.firstNotNullOfOrNull { it.staticMethods[sig.toString()] }
            ?: throw NoSuchMethodException("${descriptor.signature}$sig")

    fun resolveSpecialMethod(sig: MethodSignature): Method = tryResolveVirtualMethod(sig)
        ?: throw NoSuchMethodException("${descriptor.signature}$sig")

    fun resolveVirtualMethod(sig: MethodSignature): Method = resolveSpecialMethod(sig)

    /** Superclasses come before interfaces, and an interface method with a body before one without. */
    fun tryResolveVirtualMethod(sig: MethodSignature): Method? =
        resolved[sig.toString()] ?: findVirtualMethod(sig)?.also { resolved[sig.toString()] = it }

    private fun findVirtualMethod(sig: MethodSignature): Method? {
        val key = sig.toString()
        val classes = generateSequence(this) { it.superclass }.toList()
        val declared = classes.firstNotNullOfOrNull { it.virtualMethods[key] }
        if (declared != null && !declared.desc.isAbstract) return declared

        val all = classes.flatMap { it.interfaceMethods(key) }
        // A method is overridden by those of interfaces that extend the one declaring it
        val inherited = all.filter { method -> all.none { it !== method && overrides(it, method) } }
        return inherited.firstOrNull { !it.desc.isAbstract } ?: declared ?: inherited.firstOrNull()
            ?: if (sig.name != "<init>") objectMethod(key) else null
    }

    private fun overrides(method: Method, other: Method): Boolean =
        method.sig.declaringClassSignature != other.sig.declaringClassSignature &&
        classArea.getClass(method.sig.declaringClassSignature).extends(other.sig.declaringClassSignature)

    private fun extends(type: ClassTypeSignature): Boolean =
        descriptor.signature == type || interfaces.any { it.extends(type) }

    private fun interfaceMethods(key: String): List<Method> =
        interfaces.flatMap { listOfNotNull(it.virtualMethods[key]) + it.interfaceMethods(key) }

    /** Interfaces do not have a superclass, but can be used as an `Object`. */
    private fun objectMethod(key: String): Method? = classArea.classes["Ljava/lang/Object;"]?.virtualMethods?.get(key)
}
