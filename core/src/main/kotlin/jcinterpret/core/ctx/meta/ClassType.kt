package jcinterpret.core.ctx.meta

import jcinterpret.core.descriptors.ClassTypeDescriptor
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.trace.TraceRecord
import jcinterpret.core.memory.heap.Field
import jcinterpret.signature.MethodSignature
import jcinterpret.signature.QualifiedMethodSignature
import jcinterpret.signature.TypeSignature

class ClassType(
    val classArea: ClassArea,
    val descriptor: ClassTypeDescriptor,
    val staticFields: MutableMap<String, Field>,
    val staticMethods: MutableMap<String, Method>,
    val virtualMethods: MutableMap<String, Method>
) {
    fun getStaticField(ctx: ExecutionContext, name: String, fieldType: TypeSignature): Field = staticFields.getOrPut(name) {
        val value = ctx.heapArea.allocateSymbolic(ctx, fieldType)
        ctx.records.add(TraceRecord.DefaultStaticFieldValue(descriptor.signature, name, value))
        Field(name, fieldType, value)
    }

    fun resolveStaticMethod(sig: MethodSignature): Method {
        try {
            return tryResolveStaticMethod(sig)!!
        } catch (e: Exception) {
            throw e
        }
    }

    fun tryResolveStaticMethod(sig: MethodSignature): Method? {
        return staticMethods[sig.toString()]
    }

    fun resolveSpecialMethod(sig: QualifiedMethodSignature): Method {
        try {
            return virtualMethods[sig.methodSignature.toString()]!!
        } catch (e: Exception) {
            throw e
        }
    }

    fun resolveVirtualMethod(sig: MethodSignature): Method = try {
        tryResolveVirtualMethod(sig)!!
    } catch (e: Exception) {
        System.err.println("Cannot resolve ${sig}")
        e.printStackTrace()

        val spr = this.classArea.getClass(this.descriptor.superclass!!)
        val ifaces = this.descriptor.interfaces.map { this.classArea.getClass(it) }

        throw e
    }

    fun tryResolveVirtualMethod(sig: MethodSignature): Method? {
        val sigstr = sig.toString()

        if (virtualMethods.contains(sigstr)) return virtualMethods[sigstr]

        for (iface in descriptor.interfaces) {
            val ifacedesc = classArea.getClass(iface)
            val method = ifacedesc.tryResolveVirtualMethod(sig)
            if (method != null) return method
//            if (ifacedesc.virtualMethods.containsKey(sigstr)) {
//                val method = ifacedesc.virtualMethods[sigstr]!!
//                return method
//            }
        }

        val sclasssig = descriptor.superclass
        if (sclasssig != null) {
            val sclass = classArea.getClass(sclasssig)
            val method = sclass.tryResolveVirtualMethod(sig)
            if (method != null) return method
        }

        return null
    }
}
