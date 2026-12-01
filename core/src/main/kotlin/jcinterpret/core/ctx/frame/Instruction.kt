package jcinterpret.core.ctx.frame

import jcinterpret.core.control.ClassAreaFault
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.memory.stack.ReferenceValue
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.signature.*

abstract class Instruction {
    fun validateSignatures(ctx: ExecutionContext, vararg signatures: Signature) {
        // Nearly always, everything is loaded
        if (signatures.all { isLoaded(ctx, it) }) return

        val unloaded = mutableSetOf<ClassTypeSignature>()
        for (sig in signatures) collect(ctx, sig, unloaded)
        throw ClassAreaFault(unloaded)
    }

    private fun isLoaded(ctx: ExecutionContext, sig: Signature): Boolean = when (sig) {
        is ClassTypeSignature -> ctx.classArea.isClassLoaded(sig)
        is ArrayTypeSignature -> isLoaded(ctx, sig.componentType)
        is QualifiedMethodSignature -> isLoaded(ctx, sig.declaringClassSignature) && isLoaded(ctx, sig.methodSignature)
        is MethodSignature -> isLoaded(ctx, sig.typeSignature)
        is MethodTypeSignature -> isLoaded(ctx, sig.returnType) && sig.argumentTypes.all { isLoaded(ctx, it) }
        else -> true
    }

    private fun collect(ctx: ExecutionContext, sig: Signature, unloaded: MutableSet<ClassTypeSignature>) {
        when (sig) {
            is ClassTypeSignature -> if (!ctx.classArea.isClassLoaded(sig)) unloaded.add(sig)
            is ArrayTypeSignature -> collect(ctx, sig.componentType, unloaded)
            is QualifiedMethodSignature -> {
                collect(ctx, sig.declaringClassSignature, unloaded)
                collect(ctx, sig.methodSignature, unloaded)
            }
            is MethodSignature -> collect(ctx, sig.typeSignature, unloaded)
            is MethodTypeSignature -> {
                collect(ctx, sig.returnType, unloaded)
                for (arg in sig.argumentTypes) collect(ctx, arg, unloaded)
            }
        }
    }

    /**
     * Loads the class of the object being called, which may differ from the one named by the call.
     * Must follow the operands being popped, and restores them if the call is to be retried.
     */
    protected fun validateReceiver(ctx: ExecutionContext, frame: ExecutionFrame, self: ReferenceValue, parameters: Array<StackValue>) {
        val type = ctx.heapArea.dereference(self).lookupType
        if (ctx.classArea.isClassLoaded(type)) return

        frame.push(self)
        parameters.forEach { frame.push(it) }
        throw ClassAreaFault(setOf(type))
    }
}
