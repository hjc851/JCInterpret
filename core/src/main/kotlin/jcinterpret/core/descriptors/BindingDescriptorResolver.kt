package jcinterpret.core.descriptors

import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.QualifiedMethodSignature
import org.eclipse.jdt.core.dom.*


class BindingDescriptorResolver (
    compilationUnits: List<CompilationUnit>
): DescriptorResolver() {

    private val classes = mutableMapOf<ClassTypeSignature, TypeBindingClassTypeDescriptor>()

    init {
        val visitor = Visitor()
        for (cu in compilationUnits) {
            cu.accept(visitor)
        }
    }

    private inner class Visitor : ASTVisitor() {
        override fun preVisit(node: ASTNode) {
            val binding = when (node) {
                is AbstractTypeDeclaration -> node.resolveBinding()
                is AnonymousClassDeclaration -> node.resolveBinding()
                else -> null
            } ?: return

            val desc = TypeBindingClassTypeDescriptor(binding)
            classes[desc.signature] = desc
        }
    }

    override fun tryResolveDescriptor(sig: ClassTypeSignature): ClassTypeDescriptor? {
        return classes[sig]
    }

    override fun tryResolveDescriptor(sig: QualifiedMethodSignature): MethodDescriptor? {
        val cls = tryResolveDescriptor(sig.declaringClassSignature) ?: return null
        return cls.methods[sig.methodSignature.toString()]
    }
}