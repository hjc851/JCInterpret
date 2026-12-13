package jcinterpret.core.ctx.frame.interpreted

import org.eclipse.jdt.core.dom.*

/**
 * What can be made of code that uses types, fields and methods that are not there, as a fragment of a larger
 * program does. Such values are of the type that where they are used asks for, and such calls are made to a
 * library.
 */
object Fragments {

    /** The type of an expression, or if it is not known, that which where it is used asks for. */
    fun bindingOf(node: Expression): ITypeBinding = node.resolveTypeBinding() ?: expected(node) ?: node.ast.resolveWellKnownType("java.lang.Object")

    /** Whether a name is of a variable that is not there, rather than of a type or package. */
    fun isMissingVariable(node: Name): Boolean = node.resolveBinding() == null && !looksLikeType(node)

    /** Whether a method is one that is not there, or that JDT only made up, which can only be called opaquely. */
    fun isMissing(method: IMethodBinding?): Boolean = method == null || method.isRecovered || method.declaringClass?.isRecovered == true

    /** Or one that JDT took for the nearest, which is not of the arguments given. */
    fun isMissing(method: IMethodBinding?, arguments: List<*>): Boolean {
        if (isMissing(method)) return true
        val types = method!!.parameterTypes
        if (if (method.isVarargs) arguments.size < types.size - 1 else arguments.size != types.size) return true
        // Such as an overload that is not there, of which JDT took the one that is
        return arguments.withIndex().any { (i, argument) ->
            val type = (argument as Expression).resolveTypeBinding()
            val parameter = types.getOrNull(i)
            type != null && parameter != null && !(method.isVarargs && i >= types.size - 1) && !type.isRecovered && !parameter.isRecovered &&
                !type.isAssignmentCompatible(parameter) && !type.erasure.isAssignmentCompatible(parameter.erasure)
        }
    }

    /** A qualifier such as `Constants` in `Constants.MAX`, which by convention is a type. */
    fun looksLikeType(node: Name): Boolean = when (val binding = node.resolveBinding()) {
        is ITypeBinding -> true
        is IPackageBinding -> true
        null -> {
            val name = if (node is QualifiedName) node.name.identifier else (node as SimpleName).identifier
            // A variable that is not there is followed by a field or call; a type is named in upper case
            val parent = node.parent
            val qualifies = (parent is QualifiedName && parent.qualifier == node) || (parent is MethodInvocation && parent.expression == node)
            qualifies && name.first().isUpperCase() && name.any { it.isLowerCase() }
        }
        else -> false
    }

    private fun known(ast: AST, name: String): ITypeBinding? = ast.resolveWellKnownType(name)

    /** What the place where an expression is used asks for: a declared type, the other operand, a parameter. */
    fun expected(node: Expression): ITypeBinding? {
        var child: ASTNode = node
        var parent = node.parent
        while (parent is ParenthesizedExpression) { child = parent; parent = parent.parent }
        val ast = node.ast
        val obj = known(ast, "java.lang.Object")

        return when {
            // Something whose length is taken is an array
            parent is QualifiedName && child == parent.qualifier && parent.name.identifier == "length" ||
                parent is FieldAccess && child == parent.expression && parent.name.identifier == "length" -> obj?.createArrayType(1)
            else -> null
        } ?: when (parent) {
            is VariableDeclarationFragment -> parent.resolveBinding()?.type ?: obj
            is Assignment -> (if (child == parent.rightHandSide) parent.leftHandSide.resolveTypeBinding() else parent.rightHandSide.resolveTypeBinding()) ?: obj
            is ReturnStatement -> {
                var scope: ASTNode? = parent
                while (scope != null && scope !is MethodDeclaration && scope !is LambdaExpression) scope = scope.parent
                (scope as? MethodDeclaration)?.resolveBinding()?.returnType ?: obj
            }
            is InfixExpression -> {
                val op = parent.operator
                if (op == InfixExpression.Operator.CONDITIONAL_AND || op == InfixExpression.Operator.CONDITIONAL_OR) known(ast, "boolean")
                else {
                    val others = (listOf(parent.leftOperand, parent.rightOperand) + parent.extendedOperands()).map { it as Expression }.filter { it != child }
                    val other = others.firstNotNullOfOrNull { it.resolveTypeBinding() }
                    when {
                        other != null && (other.isPrimitive || other.qualifiedName == "java.lang.String") -> other
                        op == InfixExpression.Operator.PLUS && other != null -> known(ast, "java.lang.String")
                        op == InfixExpression.Operator.EQUALS || op == InfixExpression.Operator.NOT_EQUALS -> other ?: obj
                        else -> known(ast, "int")
                    }
                }
            }
            is PrefixExpression -> if (parent.operator == PrefixExpression.Operator.NOT) known(ast, "boolean") else known(ast, "int")
            is PostfixExpression -> known(ast, "int")
            is IfStatement, is WhileStatement, is DoStatement, is ForStatement -> known(ast, "boolean")
            is ConditionalExpression -> when (child) {
                parent.expression -> known(ast, "boolean")
                parent.thenExpression -> parent.elseExpression.resolveTypeBinding() ?: expected(parent)
                else -> parent.thenExpression.resolveTypeBinding() ?: expected(parent)
            }
            is MethodInvocation -> if (child == parent.expression) obj else parameter(parent.resolveMethodBinding(), parent.arguments(), child) ?: obj
            is ClassInstanceCreation -> if (child == parent.expression) obj else parameter(parent.resolveConstructorBinding(), parent.arguments(), child) ?: obj
            is SuperMethodInvocation -> parameter(parent.resolveMethodBinding(), parent.arguments(), child) ?: obj
            is ArrayAccess -> if (child == parent.index) known(ast, "int") else (bindingOf(parent) ?: obj)?.createArrayType(1)
            is ArrayCreation, is ArrayInitializer, is SwitchStatement, is SwitchExpression -> known(ast, "int")
            is CastExpression -> parent.type.resolveBinding() ?: obj
            // A collection that is not known is gone through by its iterator
            is EnhancedForStatement -> obj
            is ThrowStatement -> known(ast, "java.lang.RuntimeException")
            is ExpressionStatement -> known(ast, "void")
            else -> obj
        }
    }

    private fun parameter(method: IMethodBinding?, arguments: List<*>, child: ASTNode): ITypeBinding? {
        if (method == null || isMissing(method)) return null
        val index = arguments.indexOf(child)
        val types = method.parameterTypes
        if (index < 0 || types.isEmpty()) return null
        return if (method.isVarargs && index >= types.size - 1) types.last().componentType else types.getOrNull(index)
    }
}
