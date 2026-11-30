package jcinterpret.core.source

import jcinterpret.core.descriptors.qualifiedSignature
import jcinterpret.core.descriptors.signature
import jcinterpret.signature.QualifiedMethodSignature
import jcinterpret.signature.TypeSignature
import org.eclipse.jdt.core.dom.*

object SourceLibraryFactory {
    fun build(compilationUnits: List<CompilationUnit>): SourceLibrary {
        val visitor = Visitor()
        compilationUnits.forEach { it.accept(visitor) }
        return SourceLibrary(visitor.types, visitor.methods, visitor.functions)
    }

    private class Visitor: ASTVisitor() {
        val types = mutableMapOf<TypeSignature, ClassBody>()
        val methods = mutableMapOf<QualifiedMethodSignature, MethodDeclaration>()
        val functions = mutableMapOf<String, Expression>()

        override fun preVisit(node: ASTNode) {
            when (node) {
                is AbstractTypeDeclaration -> node.resolveBinding()?.let { types[it.signature()] = ClassBody(it, node) }
                is AnonymousClassDeclaration -> node.resolveBinding()?.let { types[it.signature()] = ClassBody(it, node) }
                is MethodDeclaration -> node.resolveBinding()?.let { methods[it.qualifiedSignature()] = node }
                is LambdaExpression, is MethodReference -> functions[SourceLibrary.functionId(node as Expression)] = node
            }
        }
    }
}
