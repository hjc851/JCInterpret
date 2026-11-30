package jcinterpret.core.source

import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.QualifiedMethodSignature
import jcinterpret.signature.TypeSignature
import org.eclipse.jdt.core.dom.*

/** The body of a class, be it declared or anonymous. */
class ClassBody(val binding: ITypeBinding, val node: ASTNode) {
    val members: List<BodyDeclaration> = when (node) {
        is AbstractTypeDeclaration -> node.bodyDeclarations()
        is AnonymousClassDeclaration -> node.bodyDeclarations()
        else -> throw IllegalArgumentException("${node.javaClass} is not a class")
    }.map { it as BodyDeclaration }

    val enumConstants: List<EnumConstantDeclaration> =
        (node as? EnumDeclaration)?.enumConstants().orEmpty().map { it as EnumConstantDeclaration }
}

class SourceLibrary (
    private val types: Map<TypeSignature, ClassBody>,
    private val methods: Map<QualifiedMethodSignature, MethodDeclaration>,
    private val functions: Map<String, Expression>
) {
    fun isDeclared(type: ClassTypeSignature) = types.containsKey(type)

    fun getDeclaration(type: ClassTypeSignature): ClassBody? = types[type]

    fun getDeclaration(method: QualifiedMethodSignature): MethodDeclaration? = methods[method]

    /** The lambda expression or method reference that [functionId] gave an identifier to. */
    fun getFunction(id: String): Expression? = functions[id]

    companion object {
        fun functionId(node: Expression): String {
            val unit = node.root as CompilationUnit
            val type = unit.types().firstOrNull() as? AbstractTypeDeclaration
            return "${unit.`package`?.name ?: ""}.${type?.name}:${node.startPosition}"
        }
    }
}
