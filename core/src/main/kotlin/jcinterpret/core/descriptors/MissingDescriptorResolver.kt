package jcinterpret.core.descriptors

import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.QualifiedMethodSignature

/**
 * Describes a class that is not there, as for a fragment of a larger program: one that extends Object and of
 * which nothing is known. What is done with it is recorded as calls to a library. To be asked last.
 */
class MissingDescriptorResolver : DescriptorResolver() {
    override fun tryResolveDescriptor(sig: ClassTypeSignature): ClassTypeDescriptor? =
        if (sig == ClassTypeSignature.OBJECT) null else MissingClassDescriptor(sig)

    override fun tryResolveDescriptor(sig: QualifiedMethodSignature): MethodDescriptor? = null
}

class MissingClassDescriptor(override val signature: ClassTypeSignature) : ClassTypeDescriptor() {
    override val superclass: ClassTypeSignature get() = ClassTypeSignature.OBJECT
    override val interfaces: List<ClassTypeSignature> get() = emptyList()
    override val outerclass: ClassTypeSignature? get() = null
    override val innerclasses: List<ClassTypeSignature> get() = emptyList()
    override val enclosingMethod: QualifiedMethodSignature? get() = null
    override val fields: Map<String, FieldDescriptor> get() = emptyMap()
    override val methods: Map<String, MethodDescriptor> get() = emptyMap()
}
