package jcinterpret.core.ctx.frame.interpreted

import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.Operators
import jcinterpret.core.ctx.frame.ExecutionFrame
import jcinterpret.core.ctx.meta.Intrinsics
import jcinterpret.core.ctx.meta.ProjectBytecodeMethod
import jcinterpret.core.descriptors.qualifiedSignature
import jcinterpret.core.descriptors.signature
import jcinterpret.core.memory.heap.ConcreteObject
import jcinterpret.core.memory.heap.ObjectType
import jcinterpret.core.memory.heap.SymbolicObject
import jcinterpret.core.memory.stack.*
import jcinterpret.core.source.ClassBody
import jcinterpret.signature.*
import org.eclipse.jdt.core.dom.*

/** How classes are initialised and their instances made, and how those find what surrounds them. */
object Construction {

    fun signature(type: ITypeBinding) = type.erasure.signature() as ClassTypeSignature
    fun typeOf(type: ITypeBinding): TypeSignature = type.erasure.signature()

    private fun method(type: ClassTypeSignature, name: String) =
        QualifiedMethodSignature(type, MethodSignature(name, MethodTypeSignature(emptyArray(), PrimitiveTypeSignature.VOID)))

    /** The value of a compile-time constant of the type given. */
    fun constant(ctx: ExecutionContext, value: Any, type: TypeSignature): StackValue {
        val literal: StackValue = when (value) {
            is Boolean -> StackBoolean(value)
            is Char -> StackChar(value)
            is Byte -> StackByte(value)
            is Short -> StackShort(value)
            is Int -> StackInt(value)
            is Long -> StackLong(value)
            is Float -> StackFloat(value)
            is Double -> StackDouble(value)
            is String -> ctx.heapArea.getOrAllocateString(value).ref()
            else -> throw IllegalArgumentException("Unknown constant $value")
        }
        return if (type is PrimitiveTypeSignature) Operators.convert(ctx, literal, type) else literal
    }

    //
    //  Static initialisation
    //

    /** Runs the static initialisers of a class, if it has any. */
    fun initialiserFrame(ctx: ExecutionContext, type: ClassTypeSignature): ExecutionFrame? {
        val initialiser = ctx.classArea.getClass(type).staticMethods["<clinit>()V"]
        if (initialiser is ProjectBytecodeMethod) return initialiser.frame(ctx, null, emptyArray())

        val body = ctx.sourceLibrary.getDeclaration(type) ?: return null
        val isInterface = body.binding.isInterface
        val frame = InterpretedExecutionFrame(method(type, "<clinit>"))

        val constants = body.enumConstants.flatMapIndexed { ordinal, constant -> enumConstant(type, constant, ordinal) }
        val members = body.members.flatMap { member ->
            when {
                // Constant variables were given their value when the class was loaded
                member is FieldDeclaration && (isInterface || Modifier.isStatic(member.modifiers)) ->
                    fragments(member).filter { it.initializer != null && it.resolveBinding().constantValue == null }.flatMap {
                        val place = Place.Static(type, it.name.identifier, typeOf(it.resolveBinding().type))
                        listOf(decode_expr(it.initializer), put(place), pop)
                    }

                member is Initializer && Modifier.isStatic(member.modifiers) -> listOf(decode_stmt(member.body))

                else -> emptyList()
            }
        }

        frame.run(constants + members)
        return frame
    }

    private fun recordFields(type: ITypeBinding): List<IVariableBinding> =
        type.typeDeclaration.declaredFields.filter { !Modifier.isStatic(it.modifiers) }

    /** The types of the components of a record, with type arguments, and the methods to access them. */
    fun recordComponents(type: ITypeBinding): List<Pair<ITypeBinding, IMethodBinding>> =
        type.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.map { field ->
            field.type to type.declaredMethods.first { it.name == field.name && it.parameterTypes.isEmpty() }
        }

    private fun enumConstant(type: ClassTypeSignature, constant: EnumConstantDeclaration, ordinal: Int): List<InterpretedInstruction> {
        val binding = constant.resolveConstructorBinding()
        val body = constant.anonymousClassDeclaration?.resolveBinding()
        val arguments = constant.arguments().map { it as Expression }

        val name = constant.name.identifier
        val initialise = perform("name $name") { c, f ->
            val obj = c.heapArea.peek(f.peek() as ReferenceValue) as ConcreteObject
            Intrinsics.initialiseEnum(c, obj, c.heapArea.getOrAllocateString(name).ref(), StackInt(ordinal))
        }

        val construct = if (body != null) anonymous(body, binding, arguments)
        else ASTDecoder.arguments(binding, arguments) + invoke_special(binding.qualifiedSignature())

        return listOf(obj_allocate(body ?: constant.resolveVariable().declaringClass, constant, false), initialise, dup) +
            construct + listOf(put(Place.Static(type, name, type)), pop)
    }

    private fun fragments(field: FieldDeclaration) = field.fragments().map { it as VariableDeclarationFragment }

    //
    //  Instances
    //

    /**
     * A constructor runs that of the superclass, then the initialisers, and then its own body, except
     * that one starting with `this(...)` leaves the former to the other constructor.
     */
    fun constructorFrame(
        ctx: ExecutionContext, sig: QualifiedMethodSignature, type: ITypeBinding, decl: MethodDeclaration?,
        self: ReferenceValue, params: Array<StackValue>
    ): InterpretedExecutionFrame {
        val frame = InterpretedExecutionFrame(sig)
        frame.declare(ctx, "this", sig.declaringClassSignature, self)
        if (decl != null) frame.declareParameters(ctx, decl.parameters(), params)

        // The components of a record are parameters of its canonical constructor, even if those are not written
        val components = if (type.isRecord && (decl == null || decl.isCompactConstructor)) recordFields(type) else emptyList()
        components.forEachIndexed { i, field -> frame.declare(ctx, field.name, typeOf(field.type), Operators.convert(ctx, params[i], typeOf(field.type))) }
        val assign = components.flatMap {
            listOf(get(Place.Local("this", sig.declaringClassSignature)), get(Place.Local(it.name, typeOf(it.type))), put(Place.Member(sig.declaringClassSignature, it.name, typeOf(it.type))), pop)
        }

        val statements: List<Statement> = decl?.body?.statements()?.map { it as Statement } ?: emptyList()
        val body = statements.map { decode_stmt(it) }
        // Other statements may come first, as long as they do not use the object
        val call = statements.indexOfFirst { it is ConstructorInvocation || it is SuperConstructorInvocation }

        // A compact constructor may return early, after which the components are still assigned
        val whole = if (assign.isEmpty() || decl == null) body + assign
        else listOf(perform("compact constructor") { _, f ->
            f.control.push(FinallyScope(f, perform("assign components") { _, g -> g.run(assign) }))
            f.run(body + scope_pop + assign)
        })

        frame.run(when (statements.getOrNull(call)) {
            is ConstructorInvocation -> body
            is SuperConstructorInvocation -> body.take(call + 1) + initialise(type) + body.drop(call + 1)
            else -> superConstructor(type) + initialise(type) + whole
        })
        return frame
    }

    /** Runs the initialisers of an object, where the variables of a constructor are not in scope. */
    private fun initialise(type: ITypeBinding) = perform("initialise ${type.name}") { ctx, outer ->
        val signature = signature(type)
        val body = ctx.sourceLibrary.getDeclaration(signature)
        val instructions = body?.let { initialisers(it, signature) }.orEmpty()

        if (instructions.isNotEmpty()) {
            val frame = InterpretedExecutionFrame(method(signature, "<scinit>"))
            frame.declare(ctx, "this", signature, outer.self!!)
            frame.run(instructions)
            ctx.frames.push(frame)
        }
    }

    private fun initialisers(body: ClassBody, owner: ClassTypeSignature): List<InterpretedInstruction> = body.members.flatMap { member ->
        when {
            member is Initializer && !Modifier.isStatic(member.modifiers) -> listOf(decode_stmt(member.body))

            member is FieldDeclaration && !Modifier.isStatic(member.modifiers) ->
                fragments(member).filter { it.initializer != null }.flatMap {
                    val place = Place.Member(owner, it.name.identifier, typeOf(it.resolveBinding().type))
                    listOf(get(Place.Local("this", owner)), decode_expr(it.initializer), put(place), pop)
                }

            else -> emptyList()
        }
    }

    /** The superclass constructor that is called if a constructor does not say. */
    private fun superConstructor(type: ITypeBinding): List<InterpretedInstruction> {
        val superclass = type.superclass ?: return emptyList()
        if (type.isEnum || type.isRecord || superclass.qualifiedName == "java.lang.Object") return emptyList()
        // That of an enum constant with a body, whose superclass is the enum
        if (superclass.isEnum && type.isAnonymous) return emptyList()

        val constructors = superclass.typeDeclaration.declaredMethods.filter { it.isConstructor }
        val constructor: IMethodBinding = constructors.firstOrNull { it.parameterTypes.isEmpty() }
            ?: constructors.firstOrNull { it.isVarargs && it.parameterTypes.size == 1 }
            ?: return emptyList()

        return listOf(get(Place.Local("this", signature(type)))) +
            ASTDecoder.arguments(constructor, emptyList<Expression>()) +
            invoke_special(constructor.qualifiedSignature())
    }

    /** Constructs an anonymous class, the arguments to which are for the constructor of its superclass. */
    fun anonymous(type: ITypeBinding, constructor: IMethodBinding?, arguments: List<Expression>): List<InterpretedInstruction> {
        val superclass = type.superclass
        val candidates = superclass.typeDeclaration.declaredMethods.filter { it.isConstructor }
        // Without one, as for a fragment of a larger program, it is chosen by the number of arguments
        val types = constructor?.parameterTypes?.map { it.erasure.key }

        val target = candidates.firstOrNull { c -> c.parameterTypes.map { it.erasure.key } == types }
            ?: candidates.firstOrNull { c -> constructor != null && c.isVarargs == constructor.isVarargs && c.parameterTypes.size == types!!.size }
            ?: candidates.firstOrNull { it.parameterTypes.size == arguments.size }

        val call = if (target == null) listOf(pop)
        else ASTDecoder.arguments(target, arguments) + invoke_special(target.qualifiedSignature())

        val initialise = perform("initialise ${signature(type)}") { ctx, frame ->
            val signature = signature(type)
            val instructions = initialisers(ctx.sourceLibrary.getDeclaration(signature)!!, signature)
            if (instructions.isNotEmpty()) {
                val inner = InterpretedExecutionFrame(method(signature, "<scinit>"))
                inner.declare(ctx, "this", signature, frame.peek() as ReferenceValue)
                inner.run(instructions)
                ctx.frames.push(inner)
            }
        }

        return call + initialise
    }

    //
    //  Surroundings
    //

    private const val OUTER = "\$outer"

    fun enclosingType(node: ASTNode): ITypeBinding = generateSequence(node) { it.parent }.firstNotNullOf {
        when (it) {
            is AbstractTypeDeclaration -> it.resolveBinding()
            is AnonymousClassDeclaration -> it.resolveBinding()
            else -> null
        }
    }

    private fun isInner(type: ITypeBinding) =
        (type.isMember && !Modifier.isStatic(type.modifiers) && !type.isEnum && !type.isInterface && !type.isRecord) ||
            (type.isLocal && !type.isEnum && !type.isInterface && !type.isRecord) || type.isAnonymous

    private fun isSubtype(type: ITypeBinding, of: ITypeBinding) =
        type.erasure.key == of.erasure.key || type.erasure.isSubTypeCompatible(of.erasure)

    private fun outerOf(ctx: ExecutionContext, ref: ReferenceValue, type: ITypeBinding): ReferenceValue? {
        val declaring = type.declaringClass ?: return null
        val obj = ctx.heapArea.peek(ref) as? ObjectType ?: return null
        val owner = signature(type)
        if (obj !is SymbolicObject && !obj.has(owner, OUTER)) return null
        return obj.load(owner, OUTER, signature(declaring), ctx) as? ReferenceValue
    }

    /** The innermost instance, of those surrounding code in [context], that is a [target]. */
    fun enclosing(ctx: ExecutionContext, frame: InterpretedExecutionFrame, context: ITypeBinding, target: ITypeBinding): ReferenceValue? =
        frame.self?.let { enclosing(ctx, it, context, target) }

    private fun enclosing(ctx: ExecutionContext, from: ReferenceValue, context: ITypeBinding, target: ITypeBinding): ReferenceValue? {
        var type: ITypeBinding = context
        var ref: ReferenceValue = from

        while (!isSubtype(type, target)) {
            ref = outerOf(ctx, ref, type) ?: return null
            type = type.declaringClass
        }
        return ref
    }

    /** Gives a new object its outer instance and the variables it captures, as for its superclasses. */
    fun bindContext(ctx: ExecutionContext, frame: InterpretedExecutionFrame, obj: ConcreteObject, type: ITypeBinding, site: ASTNode, outer: ReferenceValue?) {
        val context = enclosingType(site)
        val created = type.erasure
        // What is given explicitly is for the superclass, if the class is anonymous
        val scoped = if (created.isAnonymous) created.superclass.erasure else created

        if (isInner(created)) {
            val scope = if (outer != null && scoped === created) outer else enclosing(ctx, frame, context, created.declaringClass)
            if (scope != null) bindOuter(ctx, obj, created, scope)
        }
        if (outer != null && scoped !== created) bindOuter(ctx, obj, scoped, outer)
        bindSuperOuters(ctx, obj, created, if (scoped !== created && outer != null) scoped else null)

        for (cls in generateSequence(created) { it.superclass?.erasure }) {
            // A member of a local class finds variables through its outer instance
            if (!cls.isLocal && !cls.isAnonymous) continue
            val owner = signature(cls)
            val body = ctx.sourceLibrary.getDeclaration(owner) ?: continue
            for (variable in captures(body.node)) {
                val value = find(ctx, frame, variable, site) ?: continue
                obj.store(owner, captureName(variable, body.node), typeOf(variable.type), value, ctx)
            }
        }
    }

    /**
     * A superclass that is inner has, unless told otherwise, the outer instance that is found from that of
     * its subclass. Where the object is created does not matter.
     */
    fun bindSuperOuters(ctx: ExecutionContext, obj: ObjectType, type: ITypeBinding, bound: ITypeBinding? = null) {
        var cls = type.erasure
        while (true) {
            val parent = cls.superclass?.erasure ?: return
            if (isInner(parent) && parent !== bound) {
                val scope = outerOf(ctx, obj.ref(), cls)?.let { enclosing(ctx, it, cls.declaringClass, parent.declaringClass) }
                if (scope != null) bindOuter(ctx, obj, parent, scope)
            }
            cls = parent
        }
    }

    fun bindOuter(ctx: ExecutionContext, obj: ObjectType, type: ITypeBinding, outer: ReferenceValue) =
        obj.store(signature(type), OUTER, signature(type.declaringClass), outer, ctx)

    private fun isWithin(node: ASTNode, ancestor: ASTNode) = generateSequence(node) { it.parent }.any { it === ancestor }

    private fun declaration(variable: IVariableBinding, node: ASTNode): ASTNode? =
        (node.root as CompilationUnit).findDeclaringNode(variable.variableDeclaration)

    /** Whether the code at [site] is in the same class as a variable, rather than one within its scope. */
    fun declaresVariable(variable: IVariableBinding, site: ASTNode): Boolean {
        val declaration = declaration(variable, site) ?: return true
        return enclosingType(declaration).erasure.key == enclosingType(site).erasure.key
    }

    /** Variables of the same name can both be captured, if they are declared at different depths. */
    private fun captureName(variable: IVariableBinding, node: ASTNode): String {
        val depth = declaration(variable, node)
            ?.let { d -> generateSequence(d) { it.parent }.count { it is AbstractTypeDeclaration || it is AnonymousClassDeclaration } } ?: 1
        return if (depth <= 1) "val\$${variable.name}" else "val\$${variable.name}\$$depth"
    }

    /** The variables used within a class or lambda that were declared outside of it. */
    fun captures(node: ASTNode): List<IVariableBinding> {
        val unit = node.root as CompilationUnit
        val used = linkedMapOf<String, IVariableBinding>()
        val followed = mutableSetOf(node)

        fun visit(part: ASTNode) {
            part.accept(object: ASTVisitor() {
                override fun visit(name: SimpleName): Boolean {
                    val variable = name.resolveBinding() as? IVariableBinding ?: return true
                    if (!variable.isField && !name.isDeclaration)
                        used.putIfAbsent(variable.variableDeclaration.key, variable.variableDeclaration)
                    return true
                }

                // A class captures variables on behalf of those it instantiates, and of its superclasses
                override fun endVisit(creation: ClassInstanceCreation) = follow(creation.resolveTypeBinding())
                override fun endVisit(creation: CreationReference) = follow(creation.type.resolveBinding())
                override fun endVisit(type: TypeDeclaration) = follow(type.resolveBinding()?.superclass)
                override fun endVisit(type: AnonymousClassDeclaration) = follow(type.resolveBinding()?.superclass)

                private fun follow(type: ITypeBinding?) {
                    if (type == null || !type.erasure.isLocal) return
                    val body = unit.findDeclaringNode(type.erasure.typeDeclaration) ?: return
                    if (!isWithin(part, body) && !isWithin(body, part) && followed.add(body)) visit(body)
                }
            })
        }
        visit(node)

        return used.values.filter { v ->
            val declaration = unit.findDeclaringNode(v) ?: return@filter false
            followed.none { isWithin(declaration, it) } && isVisible(declaration, node)
        }
    }

    /** Whether a variable is of code surrounding [node], and not only of a class that it uses. */
    private fun isVisible(declaration: ASTNode, node: ASTNode): Boolean {
        val body = generateSequence(declaration) { it.parent }.firstOrNull { it is BodyDeclaration || it is AnonymousClassDeclaration }
        return body != null && isWithin(node, body)
    }

    fun find(ctx: ExecutionContext, frame: InterpretedExecutionFrame, variable: IVariableBinding, site: ASTNode): StackValue? {
        val context = enclosingType(site)
        // Going by name is only right if no other variable can hide it
        return if (declaresVariable(variable, site)) frame.locals.find(variable.name) ?: captured(ctx, frame, variable, context)
        else captured(ctx, frame, variable, context) ?: frame.locals.find(variable.name)
    }

    /** What a lambda captures. Those hidden from it are found through the object instead. */
    fun functionCaptures(node: ASTNode): List<IVariableBinding> =
        captures(node).groupBy { it.name }.values.map { same -> same.firstOrNull { declaresVariable(it, node) } ?: same.last() }

    /** The value of a variable captured by the class of this object, or one enclosing it. */
    fun captured(ctx: ExecutionContext, frame: InterpretedExecutionFrame, variable: IVariableBinding, context: ITypeBinding): StackValue? {
        var type: ITypeBinding? = context.erasure
        var ref = frame.self ?: return null

        while (type != null) {
            val obj = ctx.heapArea.peek(ref) as? ObjectType ?: return null
            val owner = signature(type)
            val name = captureName(variable, ctx.sourceLibrary.getDeclaration(owner)?.node ?: return null)
            if (obj.has(owner, name)) return obj.load(owner, name, typeOf(variable.type), ctx)

            val outer = outerOf(ctx, ref, type)
            if (outer == null) return if (obj is SymbolicObject) obj.load(owner, name, typeOf(variable.type), ctx) else null
            ref = outer
            type = type.declaringClass?.erasure
        }
        return null
    }
}
