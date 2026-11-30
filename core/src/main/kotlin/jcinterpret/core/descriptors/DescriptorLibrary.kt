package jcinterpret.core.descriptors

import jcinterpret.signature.*

class DescriptorLibrary (
    val resolvers: List<DescriptorResolver>
) {
    private val cache = mutableMapOf<Signature, Descriptor>()

    @Synchronized
    fun getDescriptor(sig: TypeSignature): TypeDescriptor {
        return when (sig) {
            is PrimitiveTypeSignature -> getDescriptor(sig)
            is ClassTypeSignature -> getDescriptor(sig)
            is ArrayTypeSignature -> getDescriptor(sig)

            else -> throw IllegalStateException("Unknown signature type ${sig.javaClass}")
        }
    }

    fun getDescriptor(sig: PrimitiveTypeSignature): PrimitiveTypeDescriptor {
        return when (sig.code) {
            'Z' -> PrimitiveTypeDescriptor.BOOLEAN
            'B' -> PrimitiveTypeDescriptor.BYTE
            'C' -> PrimitiveTypeDescriptor.CHAR
            'S' -> PrimitiveTypeDescriptor.SHORT
            'I' -> PrimitiveTypeDescriptor.INT
            'J' -> PrimitiveTypeDescriptor.LONG
            'F' -> PrimitiveTypeDescriptor.FLOAT
            'D' -> PrimitiveTypeDescriptor.DOUBLE
            'V' -> PrimitiveTypeDescriptor.VOID

            else -> throw IllegalStateException("Unrecognised primitive type code ${sig.code}")
        }
    }

    @Synchronized
    fun getDescriptor(sig: ClassTypeSignature): ClassTypeDescriptor {
        if (cache.containsKey(sig)) return cache[sig] as ClassTypeDescriptor

        for (resolver in resolvers) {
            val desc = resolver.tryResolveDescriptor(sig)
            if (desc != null) {
                cache[sig] = desc
                return desc
            }
        }

        throw UnresolvableDescriptorException(sig)
    }

    @Synchronized
    fun getDescriptor(sig: ArrayTypeSignature): ArrayTypeDescriptor {
        if (cache.containsKey(sig)) return cache[sig] as ArrayTypeDescriptor

        val component = getDescriptor(sig.componentType)
        val desc = ArrayTypeDescriptor(sig, component)
        cache[sig] = desc

        return desc
    }

    @Synchronized
    fun getDescriptor(sig: QualifiedMethodSignature): MethodDescriptor {
        if (cache.containsKey(sig)) return cache[sig] as MethodDescriptor

        for (resolver in resolvers) {
            val desc = resolver.tryResolveDescriptor(sig)
            if (desc != null) {
                cache[sig] = desc
                return desc
            }
        }

        throw UnresolvableDescriptorException(sig)
    }

    //
    //  Subtyping
    //

    /** Whether a value of type [from] can be assigned to [to]. Does not require either to be loaded. */
    fun isAssignable(from: TypeSignature, to: TypeSignature): Boolean {
        if (from == to) return true

        if (to is ClassTypeSignature) return when (from) {
            is ClassTypeSignature -> to == ClassTypeSignature.OBJECT || supertypes(from).any { isAssignable(it, to) }
            is ArrayTypeSignature -> to.className in ARRAY_SUPERTYPES
            else -> false
        }

        if (to is ArrayTypeSignature && from is ArrayTypeSignature) {
            val component = from.componentType
            return component is ReferenceTypeSignature && isAssignable(component, to.componentType)
        }

        return false
    }

    private fun supertypes(type: ClassTypeSignature): List<ClassTypeSignature> {
        val descriptor = getDescriptor(type)
        return listOfNotNull(descriptor.superclass) + descriptor.interfaces
    }

    private companion object {
        val ARRAY_SUPERTYPES = setOf("java/lang/Object", "java/lang/Cloneable", "java/io/Serializable")
    }
}
