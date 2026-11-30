package jcinterpret.core.ctx.frame.interpreted

import jcinterpret.core.control.UnsupportedLanguageFeature
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.Operators
import jcinterpret.core.ctx.frame.interpreted.Construction.signature
import jcinterpret.core.ctx.frame.interpreted.Construction.typeOf
import jcinterpret.core.descriptors.qualifiedSignature
import jcinterpret.core.memory.heap.FunctionObject
import jcinterpret.core.memory.stack.ReferenceValue
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.core.source.SourceLibrary
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.*
import org.eclipse.jdt.core.dom.*

/** Lambda expressions and method references. */
object Functions {
    private fun fieldName(name: String) = "val\$$name"

    /** Creates the object, with what it captures as fields so that the flow of those can be seen. */
    class create(val node: Expression): InterpretedInstruction() {
        private val type = typeOf(node.resolveTypeBinding()) as ClassTypeSignature
        private val isBound = node is ExpressionMethodReference && !isType(node.expression)

        override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
            validateSignatures(ctx, type)

            val function = ctx.heapArea.allocateFunction(type, SourceLibrary.functionId(node), emptyList())
            fun capture(name: String, type: TypeSignature, value: StackValue) {
                function.store(this.type, name, type, value, ctx)
                val default = ctx.descriptorLibrary.getDescriptor(type).defaultValue
                ctx.records.add(TraceRecord.ObjectFieldPut(function.ref(), name, type, default, value))
            }

            if (isBound) {
                val receiver = frame.pop() as ReferenceValue
                ctx.heapArea.dereference(receiver)
                val expression = (node as ExpressionMethodReference).expression
                capture("\$receiver", typeOf(expression.resolveTypeBinding()), receiver)
            } else {
                val context = Construction.enclosingType(node)
                for (variable in Construction.captures(node)) {
                    val value = frame.locals.find(variable.name) ?: Construction.captured(ctx, frame, variable, context) ?: continue
                    capture(fieldName(variable.name), typeOf(variable.type), value)
                }
                // Not recorded, as every function in an instance method would be linked to the object
                frame.self?.let { function.store(type, "\$this", signature(context), it, ctx) }
            }

            frame.push(function.ref())
        }
    }

    private fun isType(expression: Expression) = expression is Name && expression.resolveBinding() is ITypeBinding

    /** Enters the body of a function, when the method of its interface is called. */
    fun invoke(ctx: ExecutionContext, function: FunctionObject, sig: QualifiedMethodSignature, params: Array<StackValue>) {
        val node = ctx.sourceLibrary.getFunction(function.implementation)
        if (node == null) {
            jcinterpret.core.ctx.frame.bytecode.BytecodeFunctions.invoke(ctx, function, sig, params)
            return
        }

        val context = Construction.enclosingType(node)
        val type = function.type as ClassTypeSignature
        val name = "lambda\$${node.startPosition}"
        val frame = InterpretedExecutionFrame(QualifiedMethodSignature(signature(context), MethodSignature(name, sig.methodSignature.typeSignature)))

        if (ctx.countMethodOccurenceInCallStack(frame.method) > ctx.config.maxRecursiveCalls) {
            ctx.records.add(TraceRecord.Truncated("Recursion of ${frame.method}"))
            val returned = sig.methodSignature.typeSignature.returnType
            if (returned != PrimitiveTypeSignature.VOID) ctx.currentFrame.push(ctx.heapArea.allocateSymbolic(ctx, returned))
            return
        }

        if (function.has(type, "\$this"))
            frame.declare(ctx, "this", signature(context), function.load(type, "\$this", signature(context), ctx))
        for (variable in Construction.captures(node)) {
            val field = fieldName(variable.name)
            if (function.has(type, field)) frame.declare(ctx, variable.name, typeOf(variable.type), function.load(type, field, typeOf(variable.type), ctx))
        }

        val isVoid = sig.methodSignature.typeSignature.returnType == PrimitiveTypeSignature.VOID
        // What the interface returns, with type arguments, to which a result has to be converted
        val returned = node.resolveTypeBinding().functionalInterfaceMethod.returnType
        fun finish(hasValue: Boolean): List<InterpretedInstruction> = when {
            isVoid -> if (hasValue) listOf(pop) else emptyList()
            else -> listOf(convert(typeOf(returned)), return_value)
        }

        frame.run(when (node) {
            is LambdaExpression -> {
                frame.locals.push()
                frame.declareParameters(ctx, node.parameters(), params)
                val body = node.body
                if (body is Expression) listOf(decode_expr(body)) + finish(ASTDecoder.hasValue(body))
                else listOf(decode_stmt(body as Block))
            }
            is MethodReference -> reference(node, params, function, type, ctx).let { (call, hasValue) -> call + finish(hasValue) }
            else -> throw UnsupportedLanguageFeature("${node.javaClass.simpleName} is not a function")
        })
        ctx.frames.push(frame)
    }

    /** The instructions calling what a method reference refers to, and whether they leave a value. */
    private fun reference(node: MethodReference, params: Array<StackValue>, function: FunctionObject, type: ClassTypeSignature, ctx: ExecutionContext): Pair<List<InterpretedInstruction>, Boolean> {
        val method: IMethodBinding? = node.resolveMethodBinding()
        val values = params.map { push(it) }

        if (node is CreationReference) {
            val created = node.type.resolveBinding()
            if (created.isArray) return values + arr_allocate(typeOf(created) as ArrayTypeSignature, 1) to true

            return listOf(obj_allocate(created, node, false), dup) + arguments(method!!, values, params, ctx) + invoke_special(method.qualifiedSignature()) to true
        }

        method ?: throw UnsupportedLanguageFeature("Method reference $node cannot be resolved")
        val sig = method.qualifiedSignature()
        val hasValue = method.returnType.name != "void"
        val result = if (hasValue) listOf(cast(typeOf(method.returnType))) else emptyList()

        if (Modifier.isStatic(method.modifiers)) return arguments(method, values, params, ctx) + invoke_static(sig) + result to hasValue

        if (node is SuperMethodReference) {
            val self = listOf(get(Place.Local("this", sig.declaringClassSignature)))
            return self + arguments(method, values, params, ctx) + invoke_special(sig) + result to hasValue
        }

        if (function.has(type, "\$receiver")) {
            val receiver = push(function.load(type, "\$receiver", ClassTypeSignature.OBJECT, ctx))
            return listOf(receiver) + arguments(method, values, params, ctx) + invoke_virtual(sig) + result to hasValue
        }

        // The first argument is the receiver, which the interface may only know as an Object
        val receiver = listOf(values.first(), cast(sig.declaringClassSignature))
        return receiver + arguments(method, values.drop(1), params.drop(1).toTypedArray(), ctx) + invoke_virtual(sig) + result to hasValue
    }

    private fun arguments(method: IMethodBinding, values: List<InterpretedInstruction>, params: Array<StackValue>, ctx: ExecutionContext): List<InterpretedInstruction> {
        val types = method.parameterTypes
        val converted = values.mapIndexed { i, value -> if (i < types.size) listOf(value, cast(typeOf(types[i]))) else listOf(value) }

        val passesArray = params.size == types.size && params.lastOrNull().let {
            it is ReferenceValue && !ctx.heapArea.isNull(it) && ctx.heapArea.peek(it).type is ArrayTypeSignature
        }
        if (!method.isVarargs || passesArray) return converted.flatten()

        val fixed = types.size - 1
        return converted.take(fixed).flatten() + values.drop(fixed) + arr_initialise(typeOf(types.last()) as ArrayTypeSignature, values.size - fixed)
    }
}
