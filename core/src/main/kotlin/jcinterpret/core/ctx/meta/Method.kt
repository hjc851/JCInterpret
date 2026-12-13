package jcinterpret.core.ctx.meta

import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.frame.ExecutionFrame
import jcinterpret.core.ctx.frame.MethodBoundExecutionFrame
import jcinterpret.core.ctx.frame.bytecode.BytecodeExecutionFrame
import jcinterpret.core.ctx.frame.interpreted.Construction
import jcinterpret.core.ctx.frame.interpreted.Functions
import jcinterpret.core.ctx.frame.interpreted.InterpretedExecutionFrame
import jcinterpret.core.ctx.frame.interpreted.decode_stmt
import jcinterpret.core.descriptors.ClassFileMethodDescriptor
import jcinterpret.core.descriptors.MethodBindingMethodDescriptor
import jcinterpret.core.descriptors.MethodDescriptor
import jcinterpret.core.memory.heap.FunctionObject
import jcinterpret.core.memory.stack.ReferenceValue
import jcinterpret.core.memory.stack.StackType
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.PrimitiveTypeSignature
import jcinterpret.signature.QualifiedMethodSignature
import org.eclipse.jdt.core.dom.MethodDeclaration

abstract class Method(val desc: MethodDescriptor) {

    val sig: QualifiedMethodSignature
        get() = desc.qualifiedSignature

    /** Whether calling this runs code of the program, rather than being recorded as a library call. */
    abstract val isProvided: Boolean

    abstract fun invoke(ctx: ExecutionContext, selfRef: ReferenceValue?, params: Array<StackValue>)

    /** Calls a lambda expression or method reference if that is what the object is, or else does so opaquely. */
    protected fun invokeFunction(ctx: ExecutionContext, selfRef: ReferenceValue?, params: Array<StackValue>) {
        val self = selfRef?.let { ctx.heapArea.peek(it) }
        if (self is FunctionObject && desc.isAbstract) Functions.invoke(ctx, self, sig, params)
        else invokeOpaquely(ctx, selfRef, params)
    }

    /** Records a call without following it, making up a result of the right type. */
    protected fun invokeOpaquely(ctx: ExecutionContext, selfRef: ReferenceValue?, params: Array<StackValue>) {
        val returnType = sig.methodSignature.typeSignature.returnType

        val result: StackValue? = when {
            returnType == PrimitiveTypeSignature.VOID -> null
            // Assume a fluent interface
            selfRef != null && sig.declaringClassSignature == returnType -> selfRef
            else -> ctx.heapArea.allocateSymbolic(ctx, returnType, mayBeNull = !Library.neverNull(ctx, sig))
        }

        if (result != null) {
            ctx.currentFrame.push(result)
            ctx.records.add(TraceRecord.SynthesisedReturnValue(sig, result))
        }

        if (!isProvided) Library.forgetArrays(ctx, sig, params)

        // The constructor of Object does nothing, and would be recorded for every object
        if ((sig.declaringClassSignature == ClassTypeSignature.OBJECT || sig.declaringClassSignature == Records.RECORD) && sig.methodSignature.name == "<init>") return

        if (desc.isStatic) ctx.records.add(TraceRecord.StaticLibraryMethodCall(sig, params, result))
        else ctx.records.add(TraceRecord.InstanceLibraryMethodCall(sig, selfRef!!, params, result))
    }
}

/** A method whose code belongs to the program. */
abstract class ProvidedMethod(desc: MethodDescriptor): Method(desc) {
    override val isProvided get() = true

    override fun invoke(ctx: ExecutionContext, selfRef: ReferenceValue?, params: Array<StackValue>) {
        val tooDeep = ctx.countMethodOccurenceInCallStack(sig) > ctx.config.maxRecursiveCalls
        val notEntry = ctx.config.allMethodCoverage && ctx.frames.any { it is MethodBoundExecutionFrame && !it.isInitialiser }

        if (tooDeep) ctx.records.add(TraceRecord.Truncated("Recursion of $sig"))

        if (tooDeep || notEntry) invokeOpaquely(ctx, selfRef, params)
        else enter(ctx, selfRef, params)
    }

    protected abstract fun enter(ctx: ExecutionContext, selfRef: ReferenceValue?, params: Array<StackValue>)
}

class ProjectBytecodeMethod(desc: ClassFileMethodDescriptor): ProvidedMethod(desc) {
    override fun enter(ctx: ExecutionContext, selfRef: ReferenceValue?, params: Array<StackValue>) {
        ctx.frames.push(frame(ctx, selfRef, params))
    }

    fun frame(ctx: ExecutionContext, selfRef: ReferenceValue?, params: Array<StackValue>): ExecutionFrame {
        val desc = desc as ClassFileMethodDescriptor
        val locals = arrayOfNulls<StackValue>(desc.node.maxLocals)

        var index = 0
        if (selfRef != null) locals[index++] = selfRef

        for (param in params) {
            locals[index] = param
            index += if (param.type == StackType.LONG || param.type == StackType.DOUBLE) 2 else 1
        }

        return BytecodeExecutionFrame(sig, desc, locals)
    }
}

class InterpretedMethod(desc: MethodDescriptor, val decl: MethodDeclaration): ProvidedMethod(desc) {
    override fun enter(ctx: ExecutionContext, selfRef: ReferenceValue?, params: Array<StackValue>) {
        val frame = InterpretedExecutionFrame(sig)
        if (selfRef != null) frame.declare(ctx, "this", sig.declaringClassSignature, selfRef)
        frame.declareParameters(ctx, decl.parameters(), params)
        frame.instructions.push(decode_stmt(decl.body))
        ctx.frames.push(frame)
    }
}

/** A constructor, which need not have been written out. */
class InterpretedConstructor(desc: MethodBindingMethodDescriptor, val decl: MethodDeclaration?): ProvidedMethod(desc) {
    override fun enter(ctx: ExecutionContext, selfRef: ReferenceValue?, params: Array<StackValue>) {
        val type = (desc as MethodBindingMethodDescriptor).binding.declaringClass.typeDeclaration
        ctx.frames.push(Construction.constructorFrame(ctx, sig, type, decl, selfRef!!, params))
    }
}

class OpaqueMethod(desc: MethodDescriptor): Method(desc) {
    override val isProvided get() = false

    override fun invoke(ctx: ExecutionContext, selfRef: ReferenceValue?, params: Array<StackValue>) = invokeFunction(ctx, selfRef, params)
}

/** A method whose behaviour is built into the interpreter. Falls back to being opaque. */
class IntrinsicMethod(desc: MethodDescriptor, val body: Intrinsic, override val isProvided: Boolean = false): Method(desc) {

    override fun invoke(ctx: ExecutionContext, selfRef: ReferenceValue?, params: Array<StackValue>) {
        if (!body(ctx, selfRef, params)) invokeFunction(ctx, selfRef, params)
    }
}

/** Pushes the result, if the method has one. Returns false if it cannot say what the result is. */
typealias Intrinsic = (ctx: ExecutionContext, self: ReferenceValue?, params: Array<StackValue>) -> Boolean
