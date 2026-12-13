package jcinterpret.core.ctx.frame.interpreted

import jcinterpret.core.control.HaltException
import jcinterpret.core.control.UnsupportedLanguageFeature
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.Operators
import jcinterpret.core.ctx.frame.interpreted.Construction.enclosingType
import jcinterpret.core.ctx.frame.interpreted.Construction.signature
import jcinterpret.core.ctx.frame.interpreted.Construction.typeOf
import jcinterpret.core.ctx.frame.interpreted.Fragments.bindingOf
import jcinterpret.core.descriptors.PrimitiveTypeDescriptor
import jcinterpret.core.descriptors.qualifiedSignature
import jcinterpret.core.memory.heap.ObjectType
import jcinterpret.core.memory.stack.*
import jcinterpret.signature.*
import org.eclipse.jdt.core.dom.*

/**
 * Turns a statement or expression, at the time that it is reached, into instructions. Nested
 * statements, and the operands of expressions, are left to be decoded in turn.
 */
object ASTDecoder {

    private fun unsupported(node: ASTNode, what: String = node.javaClass.simpleName): Nothing {
        val unit = node.root as? CompilationUnit
        val type = (unit?.types()?.firstOrNull() as? AbstractTypeDeclaration)?.resolveBinding()?.name
        throw UnsupportedLanguageFeature("$what is not supported ($type:${unit?.getLineNumber(node.startPosition)})")
    }

    //
    //  Statements
    //

    fun decode(ctx: ExecutionContext, frame: InterpretedExecutionFrame, node: Statement) {
        when (node) {
            is Block -> {
                frame.locals.push()
                frame.run(node.statements().map { decode_stmt(it as Statement) } + block_pop)
            }

            is ExpressionStatement -> {
                frame.run(listOf(decode_expr(node.expression)) + if (hasValue(node.expression)) listOf(pop) else emptyList())
            }

            is VariableDeclarationStatement -> frame.run(declarations(node.fragments()))
            is EmptyStatement, is TypeDeclarationStatement, is SwitchCase -> {}

            // Assertions are disabled unless a JVM is told otherwise
            is AssertStatement -> {}

            is IfStatement -> frame.run(
                condition(node.expression) +
                conditional(listOf(decode_stmt(node.thenStatement)), listOfNotNull(node.elseStatement?.let { decode_stmt(it) }))
            )

            is WhileStatement -> loop(ctx, frame, node, emptyList(), condition(node.expression), emptyList(), node.body, false)
            is DoStatement -> loop(ctx, frame, node, emptyList(), condition(node.expression), emptyList(), node.body, true)

            is ForStatement -> {
                val initialisers = node.initializers().flatMap { effect(it as Expression) }
                val updaters = node.updaters().flatMap { effect(it as Expression) }
                val test = node.expression?.let { condition(it) } ?: listOf(push(StackBoolean(true)))
                loop(ctx, frame, node, initialisers, test, updaters, node.body, false)
            }

            is EnhancedForStatement -> {
                frame.control.push(BreakScope(frame, labels(node), true))
                frame.run(decode_expr(node.expression), foreach_start(node, labels(node)), scope_pop)
            }

            is SwitchStatement -> {
                frame.control.push(BreakScope(frame, labels(node), true))
                frame.locals.push()
                frame.run(decode_expr(node.expression), switch_start(Switch(node, node.expression, node.statements())), block_pop, scope_pop)
            }

            // JDT writes the expression after an arrow as yielding it, even where that has no use
            is YieldStatement -> if (node.isImplicit && node.parent is SwitchStatement) frame.run(effect(node.expression)) else {
                val switch = generateSequence(node.parent) { it.parent }.first { it is SwitchExpression } as SwitchExpression
                val type = bindingOf(switch)?.takeIf { !it.isNullType }
                frame.run(listOf(decode_expr(node.expression)) + listOfNotNull(type?.let { convert(typeOf(it)) }) +
                    perform("yield") { c, f -> f.complete(c, Yield(f.pop())) })
            }

            is LabeledStatement -> when (node.body) {
                // Those take care of their labels themselves
                is WhileStatement, is DoStatement, is ForStatement, is EnhancedForStatement, is LabeledStatement, is SwitchStatement ->
                    frame.run(decode_stmt(node.body))
                else -> {
                    frame.control.push(BreakScope(frame, labels(node.body), false))
                    frame.run(decode_stmt(node.body), scope_pop)
                }
            }

            is BreakStatement -> frame.complete(ctx, Break(node.label?.identifier))
            is ContinueStatement -> frame.complete(ctx, Continue(node.label?.identifier))

            is ReturnStatement ->
                if (node.expression == null) frame.complete(ctx, Return(null))
                else frame.run(decode_expr(node.expression), convert(returnType(frame, node)), return_value)

            is ThrowStatement -> frame.run(decode_expr(node.expression), throw_exception)

            is TryStatement -> attempt(frame, node)

            // Threads are not modelled, so there is nothing to wait for
            is SynchronizedStatement -> frame.run(decode_expr(node.expression), perform("lock") { c, f ->
                c.heapArea.dereference(f.pop() as ReferenceValue)
            }, decode_stmt(node.body))

            is ConstructorInvocation -> {
                val constructor = node.resolveConstructorBinding()
                frame.run(listOf(self(node)) + arguments(constructor, node.arguments()) + invoke_special(constructor.qualifiedSignature()))
            }

            is SuperConstructorInvocation -> {
                val constructor = node.resolveConstructorBinding()
                val outer = node.expression?.let { expression ->
                    val type = constructor.declaringClass.erasure
                    listOf(decode_expr(expression), perform("outer instance") { c, f ->
                        val scope = f.pop() as ReferenceValue
                        c.heapArea.dereference(scope)
                        (c.heapArea.peek(f.self!!) as? ObjectType)?.let {
                            Construction.bindOuter(c, it, type, scope)
                            Construction.bindSuperOuters(c, it, type)
                        }
                    })
                }.orEmpty()
                frame.run(outer + self(node) + arguments(constructor, node.arguments()) + invoke_special(constructor.qualifiedSignature()))
            }

            else -> unsupported(node)
        }
    }

    private fun self(node: ASTNode) = get(Place.Local("this", signature(enclosingType(node))))

    private fun labels(node: Statement): Set<String> =
        generateSequence(node.parent) { it.parent }.takeWhile { it is LabeledStatement }.map { (it as LabeledStatement).label.identifier }.toSet()

    /** A lambda returns what its interface says with type arguments, where those may need boxing. */
    private fun returnType(frame: InterpretedExecutionFrame, node: ReturnStatement): TypeSignature {
        val owner = generateSequence(node.parent) { it.parent }.first { it is LambdaExpression || it is MethodDeclaration || it is Initializer }
        if (owner is LambdaExpression) return typeOf(owner.resolveTypeBinding().functionalInterfaceMethod.returnType)
        return frame.method.methodSignature.typeSignature.returnType
    }

    private fun declarations(fragments: List<*>): List<InterpretedInstruction> = fragments.flatMap {
        val fragment = it as VariableDeclarationFragment
        val name = fragment.name.identifier
        // Unnamed variables need not have a binding, unlike those named _ before that had a meaning, nor need those of types that are not there
        val variable = fragment.resolveBinding()
        val declared = when (val parent = fragment.parent) {
            is VariableDeclarationStatement -> parent.type.resolveBinding()
            is VariableDeclarationExpression -> parent.type.resolveBinding()
            else -> null
        }
        if (variable == null && name == "_") return@flatMap effect(fragment.initializer)
        val type = typeOf(variable?.type ?: declared ?: fragment.ast.resolveWellKnownType("java.lang.Object"))

        val allocate = allocate(name, type)
        if (fragment.initializer == null) listOf(allocate)
        else listOf(allocate, decode_expr(fragment.initializer), store(name, type))
    }

    fun hasValue(node: Expression): Boolean = bindingOf(node)?.name != "void"

    /** Evaluates an expression without keeping its value. */
    private fun effect(node: Expression): List<InterpretedInstruction> =
        if (node is VariableDeclarationExpression) declarations(node.fragments())
        else listOf(decode_expr(node)) + if (hasValue(node)) listOf(pop) else emptyList()

    private fun condition(node: Expression) = listOf(decode_expr(node), convert(PrimitiveTypeSignature.BOOLEAN))

    private fun loop(
        ctx: ExecutionContext, frame: InterpretedExecutionFrame, node: Statement, initialisers: List<InterpretedInstruction>,
        test: List<InterpretedInstruction>, updaters: List<InterpretedInstruction>, body: Statement, bodyFirst: Boolean
    ) {
        val labels = labels(node)
        val loop = loop_test.Loop(labels, listOf(decode_stmt(body)), updaters, test)

        frame.control.push(BreakScope(frame, labels, true))
        frame.locals.push()
        frame.run(block_pop, scope_pop)

        val start = if (bodyFirst) listOf(perform("loop") { c, f -> loop_test.iterate(c, f, loop, 0) })
        else test + loop_test(loop, 0)
        frame.run(initialisers + start)
    }

    private fun attempt(frame: InterpretedExecutionFrame, node: TryStatement) {
        val finalizer = node.finally
        if (finalizer == null) {
            attemptCatch(frame, node)
            return
        }

        frame.control.push(FinallyScope(frame, decode_stmt(finalizer)))
        frame.run(perform("try") { _, f -> attemptCatch(f, node) }, scope_pop, decode_stmt(finalizer))
    }

    private fun attemptCatch(frame: InterpretedExecutionFrame, node: TryStatement) {
        val body = perform("try") { _, f -> attemptWith(f, node, node.resources()) }
        if (node.catchClauses().isEmpty()) {
            frame.run(body)
            return
        }

        frame.control.push(CatchScope(frame, node.catchClauses().map { clause ->
            clause as CatchClause
            val declared = clause.exception.type
            val types = if (declared is UnionType) declared.types().map { it as Type } else listOf(declared)
            val variable: IVariableBinding? = clause.exception.resolveBinding()

            val name = variable?.name ?: "_"
            CatchScope.Handler(types.map { signature(it.resolveBinding()) }) { exception ->
                perform("catch") { c, f ->
                    if (variable != null) require(c, typeOf(variable.type))
                    f.locals.push()
                    if (variable != null) {
                        f.declare(c, name, typeOf(variable.type), exception)
                    }
                    f.run(decode_stmt(clause.body), block_pop)
                }
            }
        }))
        frame.run(body, scope_pop)
    }

    private val CLOSE = SignatureParser("Ljava/lang/AutoCloseable;close()V").parseQualifiedMethodSignature()

    private fun attemptWith(frame: InterpretedExecutionFrame, node: TryStatement, resources: List<*>) {
        val resource = resources.firstOrNull()
        if (resource == null) {
            frame.run(decode_stmt(node.body))
            return
        }

        // A variable declared beforehand
        if (resource is Expression && resource !is VariableDeclarationExpression) {
            frame.run(decode_expr(resource), perform("resource") { _, f ->
                val ref = f.pop() as ReferenceValue
                val close = perform("close $resource") { c, g -> if (!c.heapArea.isNull(ref)) g.run(push(ref), invoke_virtual(CLOSE)) }
                f.control.push(FinallyScope(f, close))
                f.run(perform("try") { _, g -> attemptWith(g, node, resources.drop(1)) }, scope_pop, close)
            })
            return
        }

        frame.locals.push()
        val declaration = resource as VariableDeclarationExpression
        val name = (declaration.fragments().single() as VariableDeclarationFragment).name.identifier

        val close = perform("close $name") { c, f ->
            val ref = f.locals.resolve(name) as ReferenceValue
            if (!c.heapArea.isNull(ref)) f.run(push(ref), invoke_virtual(CLOSE))
        }
        val body = perform("with $name") { _, f ->
            f.control.push(FinallyScope(f, close))
            f.run(perform("try") { _, g -> attemptWith(g, node, resources.drop(1)) }, scope_pop, close)
        }
        frame.run(declarations(declaration.fragments()) + body + block_pop)
    }

    //
    //  Expressions
    //

    fun decode(ctx: ExecutionContext, frame: InterpretedExecutionFrame, node: Expression) {
        when (node) {
            is ParenthesizedExpression -> frame.run(decode_expr(node.expression))

            // JDT merges adjacent string literals, after which it no longer has the value of each
            is TextBlock -> frame.run(constant(node.literalValue, ClassTypeSignature("java/lang/String")))
            is StringLiteral -> frame.run(constant(node.literalValue, ClassTypeSignature("java/lang/String")))
            is CharacterLiteral -> frame.push(StackChar(node.charValue()))
            is BooleanLiteral -> frame.push(StackBoolean(node.booleanValue()))
            is NumberLiteral -> frame.run(constant(node.resolveConstantExpressionValue() ?: unsupported(node), typeOf(node.resolveTypeBinding())))

            is NullLiteral -> frame.push(StackNil)
            is TypeLiteral -> frame.run(ldc_type(typeOf(node.type.resolveBinding())))

            is ThisExpression ->
                if (node.qualifier == null) frame.push(frame.self!!)
                else frame.run(load_enclosing(enclosingType(node), node.qualifier.resolveTypeBinding()))

            is SimpleName, is QualifiedName, is FieldAccess, is SuperFieldAccess, is ArrayAccess -> frame.run(read(frame, node))

            is Assignment -> assignment(frame, node)

            is PrefixExpression -> prefix(frame, node)
            is PostfixExpression -> {
                val op = if (node.operator == PostfixExpression.Operator.INCREMENT) BinaryOperator.ADD else BinaryOperator.SUB
                val (locate, place) = place(frame, node.operand)
                frame.run(locate + increment(place, primitive(node.operand), op, true))
            }

            is InfixExpression -> infix(frame, node)

            is ConditionalExpression -> {
                val type = convert(typeOf(bindingOf(node)))
                frame.run(condition(node.expression) + conditional(
                    listOf(decode_expr(node.thenExpression), type), listOf(decode_expr(node.elseExpression), type)
                ))
            }

            is CastExpression -> frame.run(decode_expr(node.expression), cast(typeOf(node.type.resolveBinding())))
            is PatternInstanceofExpression -> {
                // Unlike in a switch or a record, a pattern never matches null
                frame.run(decode_expr(node.leftOperand), match(node.pattern, null))
            }

            is SwitchExpression -> {
                frame.control.push(YieldScope(frame))
                frame.locals.push()
                frame.run(decode_expr(node.expression), switch_start(Switch(node, node.expression, node.statements())),
                    perform("no value") { _, _ -> throw HaltException("A switch expression has no value") })
            }

            is InstanceofExpression -> frame.run(decode_expr(node.leftOperand), instanceof(typeOf(node.rightOperand.resolveBinding())))

            is ArrayCreation ->
                if (node.initializer != null) frame.run(decode_expr(node.initializer))
                else frame.run(node.dimensions().map { decode_expr(it as Expression) } +
                    arr_allocate(typeOf(node.resolveTypeBinding()) as ArrayTypeSignature, node.dimensions().size))

            is ArrayInitializer -> frame.run(node.expressions().map { decode_expr(it as Expression) } +
                arr_initialise(typeOf(node.resolveTypeBinding()) as ArrayTypeSignature, node.expressions().size))

            is ClassInstanceCreation -> create(frame, node)
            is MethodInvocation -> call(frame, node)
            is SuperMethodInvocation -> superCall(frame, node)

            is VariableDeclarationExpression -> frame.run(declarations(node.fragments()))

            is LambdaExpression -> frame.run(Functions.create(node))
            is ExpressionMethodReference -> {
                val expression = node.expression
                val bound = !(expression is Name && expression.resolveBinding() is ITypeBinding)
                frame.run(listOfNotNull(decode_expr(expression).takeIf { bound }, Functions.create(node)))
            }
            is MethodReference -> frame.run(Functions.create(node))

            else -> unsupported(node)
        }
    }

    //  Types

    private fun primitiveOrNull(type: ITypeBinding?): StackType? = when (val sig = type?.let { typeOf(it) }) {
        null -> null
        is PrimitiveTypeSignature -> PrimitiveTypeDescriptor.entries.first { it.signature == sig }.stackType
        else -> Operators.primitiveOf(sig)?.stackType
    }

    private fun primitive(node: Expression): StackType = primitiveOrNull(bindingOf(node))
        ?: unsupported(node, "An operator on ${bindingOf(node)?.qualifiedName}")

    private fun isString(type: ITypeBinding?) = type?.qualifiedName == "java.lang.String"

    //  Variables

    private fun read(frame: InterpretedExecutionFrame, node: Expression): List<InterpretedInstruction> {
        val length = when {
            node is QualifiedName && node.name.identifier == "length" && bindingOf(node.qualifier)?.isArray == true -> node.qualifier
            node is FieldAccess && node.name.identifier == "length" && bindingOf(node.expression)?.isArray == true -> node.expression
            else -> null
        }
        if (length != null) return listOf(decode_expr(length), arr_length)

        if (node is SimpleName && !Fragments.isMissingVariable(node)) {
            val variable = node.resolveBinding() as? IVariableBinding ?: unsupported(node, "The name $node")
            if (!variable.isField && frame.locals.find(node.identifier) == null)
                return listOf(get_captured(variable.variableDeclaration, enclosingType(node)))
        }

        // A constant of a class is compiled as its value, without the class being used
        val constant = (node as? Name)?.let { variable(it) }?.variableDeclaration
            ?.takeIf { it.isField && Modifier.isStatic(it.modifiers) }?.let { field -> field.constantValue?.let { it to field } }
        if (constant != null) return listOf(constant(constant.first, typeOf(constant.second.type)))

        val (locate, place) = place(frame, node)
        val declared = variable(node)?.variableDeclaration?.type
        val actual = variable(node)?.type
        // A field whose type is a type variable holds something more specific
        val generic = declared != null && actual != null && !actual.isPrimitive && typeOf(declared) != typeOf(actual)
        return locate + get(place) + if (generic) listOf(cast(typeOf(actual!!))) else emptyList()
    }

    private fun variable(node: Expression): IVariableBinding? = when (node) {
        is Name -> node.resolveBinding() as? IVariableBinding
        is FieldAccess -> node.resolveFieldBinding()
        is SuperFieldAccess -> node.resolveFieldBinding()
        else -> null
    }

    /**
     * A field that is not there, as for a fragment of a larger program, of the class it is used in, of a type
     * named by a qualifier, or of an object. Its value is not known until it is set.
     */
    private fun missingPlace(frame: InterpretedExecutionFrame, node: Expression): Pair<List<InterpretedInstruction>, Place>? {
        val type = typeOf(bindingOf(node))
        return when {
            // A local of a type that is not there
            node is SimpleName && frame.locals.find(node.identifier) != null -> emptyList<InterpretedInstruction>() to Place.Local(node.identifier, type)
            node is SimpleName && Fragments.isMissingVariable(node) ->
                emptyList<InterpretedInstruction>() to Place.Static(signature(enclosingType(node)), node.identifier, type)
            node is QualifiedName && node.resolveBinding() == null && Fragments.looksLikeType(node.qualifier) -> {
                val owner = (node.qualifier.resolveBinding() as? ITypeBinding)?.let { signature(it) }
                    ?: ClassTypeSignature(node.qualifier.fullyQualifiedName.replace('.', '/'))
                emptyList<InterpretedInstruction>() to Place.Static(owner, node.name.identifier, type)
            }
            node is QualifiedName && node.resolveBinding() == null -> member(node.qualifier, node.name.identifier, type)
            node is FieldAccess && node.resolveFieldBinding() == null -> member(node.expression, node.name.identifier, type)
            else -> null
        }
    }

    private fun member(scope: Expression, name: String, type: TypeSignature): Pair<List<InterpretedInstruction>, Place>? {
        val owner = typeOf(bindingOf(scope)) as? ClassTypeSignature ?: return null
        return listOf(decode_expr(scope)) to Place.Member(owner, name, type)
    }

    /** Instructions that push what locates an assignable expression, and how to use that. */
    private fun place(frame: InterpretedExecutionFrame, node: Expression): Pair<List<InterpretedInstruction>, Place> {
        if (node is ParenthesizedExpression) return place(frame, node.expression)
        if (node is ArrayAccess)
            return listOf(decode_expr(node.array), decode_expr(node.index)) to Place.Element(typeOf(bindingOf(node)))

        if (variable(node) == null) missingPlace(frame, node)?.let { return it }
        val variable = variable(node)?.variableDeclaration ?: unsupported(node, "The expression $node")
        val type = typeOf(variable.type)
        if (!variable.isField) return emptyList<InterpretedInstruction>() to Place.Local(variable.name, type)

        val owner = signature(variable.declaringClass)
        val scope: Expression? = when (node) {
            is QualifiedName -> node.qualifier.takeIf { it.resolveBinding() !is ITypeBinding && it.resolveBinding() !is IPackageBinding }
            is FieldAccess -> node.expression
            else -> null
        }

        if (Modifier.isStatic(variable.modifiers) || variable.declaringClass.isInterface) {
            // The scope is evaluated, though nothing is made of it
            val effects = scope?.takeIf { it !is Name && it !is ThisExpression }?.let { listOf(decode_expr(it), pop) }.orEmpty()
            return effects to Place.Static(owner, variable.name, type)
        }

        val locate = when {
            scope != null -> decode_expr(scope)
            node is SuperFieldAccess && node.qualifier != null -> load_enclosing(enclosingType(node), node.qualifier.resolveTypeBinding())
            else -> load_enclosing(enclosingType(node), variable.declaringClass)
        }
        return listOf(locate) to Place.Member(owner, variable.name, type)
    }

    private val ASSIGNMENTS = mapOf(
        Assignment.Operator.PLUS_ASSIGN to BinaryOperator.ADD,
        Assignment.Operator.MINUS_ASSIGN to BinaryOperator.SUB,
        Assignment.Operator.TIMES_ASSIGN to BinaryOperator.MUL,
        Assignment.Operator.DIVIDE_ASSIGN to BinaryOperator.DIV,
        Assignment.Operator.REMAINDER_ASSIGN to BinaryOperator.MOD,
        Assignment.Operator.BIT_AND_ASSIGN to BinaryOperator.AND,
        Assignment.Operator.BIT_OR_ASSIGN to BinaryOperator.OR,
        Assignment.Operator.BIT_XOR_ASSIGN to BinaryOperator.XOR,
        Assignment.Operator.LEFT_SHIFT_ASSIGN to BinaryOperator.LSHIFT,
        Assignment.Operator.RIGHT_SHIFT_SIGNED_ASSIGN to BinaryOperator.RSHIFT,
        Assignment.Operator.RIGHT_SHIFT_UNSIGNED_ASSIGN to BinaryOperator.RSHIFT_UNSIGNED
    )

    private fun assignment(frame: InterpretedExecutionFrame, node: Assignment) {
        val (locate, place) = place(frame, node.leftHandSide)
        val value = decode_expr(node.rightHandSide)

        if (node.operator == Assignment.Operator.ASSIGN) {
            frame.run(locate + value + put(place))
            return
        }

        val old = locate + get_keep(place)
        val op = ASSIGNMENTS.getValue(node.operator)
        // A string may also be added to something declared as an Object or CharSequence
        val isText = op == BinaryOperator.ADD && primitiveOrNull(bindingOf(node.leftHandSide)) == null

        frame.run(
            if (isText) old + listOf(stringify, value, stringify, put_concat(place))
            else old + listOf(value, put_compound(place, op, primitive(node.leftHandSide), primitive(node.rightHandSide)))
        )
    }

    //  Operators

    private fun prefix(frame: InterpretedExecutionFrame, node: PrefixExpression) {
        // The most negative numbers can only be written as a whole
        val value = node.operand as? NumberLiteral
        if (value != null && node.operator == PrefixExpression.Operator.MINUS) {
            frame.run(constant(node.resolveConstantExpressionValue(), typeOf(node.resolveTypeBinding())))
            return
        }

        when (node.operator) {
            PrefixExpression.Operator.INCREMENT, PrefixExpression.Operator.DECREMENT -> {
                val op = if (node.operator == PrefixExpression.Operator.INCREMENT) BinaryOperator.ADD else BinaryOperator.SUB
                val (locate, place) = place(frame, node.operand)
                frame.run(locate + increment(place, primitive(node.operand), op, false))
            }

            PrefixExpression.Operator.NOT -> frame.run(condition(node.operand) + not)

            PrefixExpression.Operator.PLUS -> frame.run(decode_expr(node.operand), convert(typeOf(node.resolveTypeBinding())))

            PrefixExpression.Operator.MINUS ->
                frame.run(decode_expr(node.operand), constant(-1, PrimitiveTypeSignature.INT), binary(BinaryOperator.MUL, primitive(node.operand), StackType.INT))

            PrefixExpression.Operator.COMPLEMENT ->
                frame.run(decode_expr(node.operand), constant(-1, PrimitiveTypeSignature.INT), binary(BinaryOperator.XOR, primitive(node.operand), StackType.INT))

            else -> unsupported(node)
        }
    }

    private val OPERATORS = mapOf(
        InfixExpression.Operator.TIMES to BinaryOperator.MUL,
        InfixExpression.Operator.DIVIDE to BinaryOperator.DIV,
        InfixExpression.Operator.REMAINDER to BinaryOperator.MOD,
        InfixExpression.Operator.PLUS to BinaryOperator.ADD,
        InfixExpression.Operator.MINUS to BinaryOperator.SUB,
        InfixExpression.Operator.LEFT_SHIFT to BinaryOperator.LSHIFT,
        InfixExpression.Operator.RIGHT_SHIFT_SIGNED to BinaryOperator.RSHIFT,
        InfixExpression.Operator.RIGHT_SHIFT_UNSIGNED to BinaryOperator.RSHIFT_UNSIGNED,
        InfixExpression.Operator.LESS to BinaryOperator.LESS,
        InfixExpression.Operator.GREATER to BinaryOperator.GREATER,
        InfixExpression.Operator.LESS_EQUALS to BinaryOperator.LESSEQUALS,
        InfixExpression.Operator.GREATER_EQUALS to BinaryOperator.GREATEREQUALS,
        InfixExpression.Operator.EQUALS to BinaryOperator.EQUALS,
        InfixExpression.Operator.NOT_EQUALS to BinaryOperator.NOTEQUALS,
        InfixExpression.Operator.XOR to BinaryOperator.XOR,
        InfixExpression.Operator.OR to BinaryOperator.OR,
        InfixExpression.Operator.AND to BinaryOperator.AND,
        InfixExpression.Operator.CONDITIONAL_OR to BinaryOperator.OR,
        InfixExpression.Operator.CONDITIONAL_AND to BinaryOperator.AND
    )

    private fun infix(frame: InterpretedExecutionFrame, node: InfixExpression) {
        val op = OPERATORS.getValue(node.operator)
        val operands = (listOf(node.leftOperand, node.rightOperand) + node.extendedOperands()).map { it as Expression }

        if (node.operator == InfixExpression.Operator.CONDITIONAL_AND || node.operator == InfixExpression.Operator.CONDITIONAL_OR) {
            frame.run(condition(operands.first()) + operands.drop(1).map { short_circuit(op, condition(it), isPure(it)) })
            return
        }

        val sequence = mutableListOf<InterpretedInstruction>(decode_expr(operands.first()))
        var type: ITypeBinding? = bindingOf(operands.first())
        var primitive = primitiveOrNull(type)
        var text = isString(type)
        if (op == BinaryOperator.ADD && text) sequence.add(stringify)

        for (operand in operands.drop(1)) {
            val other = bindingOf(operand)

            if (op == BinaryOperator.ADD && (text || isString(other))) {
                if (!text) sequence.add(stringify)
                sequence.addAll(listOf(decode_expr(operand), stringify, concat))
                text = true
                primitive = null
                continue
            }

            val otherPrimitive = primitiveOrNull(other)
            val isEquality = op == BinaryOperator.EQUALS || op == BinaryOperator.NOTEQUALS
            val byReference = isEquality && (primitive == null || otherPrimitive == null || (type?.isPrimitive != true && other?.isPrimitive != true))
            sequence.add(decode_expr(operand))

            if (byReference && !(type?.isPrimitive == true && other?.isPrimitive == true)) {
                // Comparing a primitive with an Object boxes it, which the instruction sees to
                sequence.add(same(op == BinaryOperator.NOTEQUALS))
                primitive = StackType.BOOLEAN
            } else {
                val l = primitive ?: primitive(operands.first())
                val r = otherPrimitive ?: primitive(operand)
                sequence.add(binary(op, l, r))
                primitive = when {
                    op.isComparison -> StackType.BOOLEAN
                    op == BinaryOperator.LSHIFT || op == BinaryOperator.RSHIFT || op == BinaryOperator.RSHIFT_UNSIGNED -> Operators.promote(l)
                    else -> Operators.promote(l, r)
                }
            }
            if (isEquality) type = bindingOf(node)
        }

        frame.run(sequence)
    }

    /** Whether evaluating an expression can neither fail nor have an effect. */
    private fun isPure(node: Expression): Boolean = when (node) {
        is ParenthesizedExpression -> isPure(node.expression)
        is NumberLiteral, is CharacterLiteral, is BooleanLiteral, is NullLiteral, is StringLiteral -> true
        is SimpleName -> (node.resolveBinding() as? IVariableBinding)?.isField == false && node.resolveTypeBinding().isPrimitive
        is PrefixExpression -> node.operator != PrefixExpression.Operator.INCREMENT && node.operator != PrefixExpression.Operator.DECREMENT && isPure(node.operand)
        is InfixExpression -> node.operator != InfixExpression.Operator.DIVIDE && node.operator != InfixExpression.Operator.REMAINDER &&
            isPure(node.leftOperand) && isPure(node.rightOperand) && node.extendedOperands().all { isPure(it as Expression) }
        else -> false
    }

    //  Calls

    /** Pushes the arguments of a call, collecting those that are variable in number into an array. */
    fun arguments(method: IMethodBinding, arguments: List<*>): List<InterpretedInstruction> {
        val expressions = arguments.map { it as Expression }
        val types = method.parameterTypes

        fun argument(i: Int) = listOf(decode_expr(expressions[i]), convert(typeOf(types[i])))

        if (!method.isVarargs) return expressions.indices.flatMap { argument(it) }

        val last = expressions.lastOrNull()?.let { bindingOf(it) }
        val passesArray = expressions.size == types.size && last != null &&
            (last.isNullType || (last.isArray && last.isAssignmentCompatible(types.last().erasure)))
        if (passesArray) return expressions.indices.flatMap { argument(it) }

        val fixed = types.size - 1
        return (0 until fixed).flatMap { argument(it) } +
            expressions.drop(fixed).map { decode_expr(it) } +
            arr_initialise(typeOf(types.last()) as ArrayTypeSignature, expressions.size - fixed)
    }

    private fun create(frame: InterpretedExecutionFrame, node: ClassInstanceCreation) {
        val constructor = node.resolveConstructorBinding()
        val body = node.anonymousClassDeclaration?.resolveBinding()
        val scope = listOfNotNull(node.expression?.let { decode_expr(it) })

        if (body != null) {
            // Constructing leaves the object, whose initialisers run last, on the stack
            frame.run(scope + obj_allocate(body, node, node.expression != null) + dup +
                Construction.anonymous(body, constructor, node.arguments().map { it as Expression }))
            return
        }

        val type = node.resolveTypeBinding() ?: node.type.resolveBinding() ?: unsupported(node, "The type of $node")
        if (Fragments.isMissing(constructor, node.arguments())) {
            // Of a class that is not there: what it is made of is passed to a library
            val arguments = node.arguments().map { it as Expression }
            val parameters = arguments.map { typeOf(bindingOf(it)) }.toTypedArray()
            val sig = QualifiedMethodSignature(signature(type), MethodSignature("<init>", MethodTypeSignature(parameters, PrimitiveTypeSignature.VOID)))
            frame.run(scope + obj_allocate(type, node, node.expression != null) + dup + arguments.map { decode_expr(it) } + invoke_missing(sig, true))
            return
        }
        frame.run(scope + obj_allocate(type, node, node.expression != null) + dup +
            arguments(constructor, node.arguments()) + invoke_special(constructor!!.qualifiedSignature()))
    }

    /** What a generic method returns is, for its caller, of a more specific type. */
    private fun result(method: IMethodBinding): List<InterpretedInstruction> {
        val type = typeOf(method.returnType)
        if (type is PrimitiveTypeSignature || type == typeOf(method.methodDeclaration.returnType)) return emptyList()
        return listOf(cast(type))
    }

    private fun call(frame: InterpretedExecutionFrame, node: MethodInvocation) {
        val method = node.resolveMethodBinding()
        if (Fragments.isMissing(method, node.arguments())) {
            missingCall(frame, node)
            return
        }
        method!!
        val scope = node.expression

        if (scope?.let { bindingOf(it) }?.isArray == true && method.name == "clone") {
            frame.run(decode_expr(scope), arr_clone)
            return
        }

        val sig = method.qualifiedSignature()
        val arguments = arguments(method, node.arguments())

        if (Modifier.isStatic(method.modifiers)) {
            val effects = scope?.takeIf { it !is Name && it !is ThisExpression }?.let { listOf(decode_expr(it), pop) }.orEmpty()
            frame.run(effects + arguments + invoke_static(sig) + result(method))
            return
        }

        val receiver = if (scope != null) decode_expr(scope) else load_enclosing(enclosingType(node), method.declaringClass)
        val invoke = if (Modifier.isPrivate(method.modifiers)) invoke_special(sig) else invoke_virtual(sig)
        frame.run(listOf(receiver) + arguments + invoke + result(method))
    }

    /**
     * A call of a method that is not there, as for a fragment of a larger program. It is made to a library: to
     * the type that qualifies it, to the object it is made on, or to the class it is made in.
     */
    private fun missingCall(frame: InterpretedExecutionFrame, node: MethodInvocation) {
        val scope = node.expression
        val arguments = node.arguments().map { it as Expression }
        val returned = typeOf(bindingOf(node))
        val parameters = arguments.map { typeOf(bindingOf(it)) }.toTypedArray()

        val context = enclosingType(node)
        val isStatic = when {
            scope is Name && Fragments.looksLikeType(scope) -> true
            scope != null -> false
            else -> isStaticContext(node)
        }
        val owner = when {
            scope is Name && isStatic -> (scope.resolveBinding() as? ITypeBinding)?.let { signature(it) }
                ?: ClassTypeSignature(scope.fullyQualifiedName.replace('.', '/'))
            scope != null -> typeOf(bindingOf(scope)) as? ClassTypeSignature ?: ClassTypeSignature.OBJECT
            else -> signature(context)
        }
        val sig = QualifiedMethodSignature(owner, MethodSignature(node.name.identifier, MethodTypeSignature(parameters, returned)))

        val receiver = when {
            isStatic -> emptyList()
            scope != null -> listOf(decode_expr(scope))
            else -> listOf(load_enclosing(context, context))
        }
        frame.run(receiver + arguments.map { decode_expr(it) } + invoke_missing(sig, !isStatic))
    }

    /** Whether code is in a static method or initialiser, so has no object of its own. */
    private fun isStaticContext(node: ASTNode): Boolean {
        var scope: ASTNode? = node.parent
        while (scope != null && scope !is BodyDeclaration) scope = scope.parent
        return scope is BodyDeclaration && Modifier.isStatic(scope.modifiers)
    }

    private fun superCall(frame: InterpretedExecutionFrame, node: SuperMethodInvocation) {
        val method = node.resolveMethodBinding()
        val context = enclosingType(node)
        if (Fragments.isMissing(method, node.arguments()) && node.qualifier == null) {
            // Of a superclass that is not there
            val arguments = node.arguments().map { it as Expression }
            val owner = context.superclass?.let { signature(it) } ?: ClassTypeSignature.OBJECT
            val parameters = arguments.map { typeOf(bindingOf(it)) }.toTypedArray()
            val sig = QualifiedMethodSignature(owner, MethodSignature(node.name.identifier, MethodTypeSignature(parameters, typeOf(bindingOf(node)))))
            frame.run(listOf(self(node)) + arguments.map { decode_expr(it) } + invoke_missing(sig, true))
            return
        }
        method ?: unsupported(node, "The call $node")

        // Either Interface.super.method() or Outer.super.method()
        val qualifier = node.qualifier?.resolveTypeBinding()
        val receiver = if (qualifier == null || qualifier.isInterface) self(node) else load_enclosing(context, qualifier)

        val invoke = if (Modifier.isStatic(method.modifiers)) invoke_static(method.qualifiedSignature()) else invoke_special(method.qualifiedSignature())
        val arguments = arguments(method, node.arguments())
        frame.run((if (invoke is invoke_static) arguments else listOf(receiver) + arguments) + invoke + result(method))
    }
}
