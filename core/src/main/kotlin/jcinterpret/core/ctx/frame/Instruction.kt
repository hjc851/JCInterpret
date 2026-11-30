package jcinterpret.core.ctx.frame

import jcinterpret.core.control.ClassAreaFault
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.memory.stack.ReferenceValue
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.signature.*

abstract class Instruction {
    fun validateSignatures(ctx: ExecutionContext, vararg signatures: Signature) {
        val unloaded = mutableSetOf<ClassTypeSignature>()

        fun validate(sig: Signature) {
            when (sig) {
                is ClassTypeSignature -> if (!ctx.classArea.isClassLoaded(sig))
                    unloaded.add(sig)

                is ArrayTypeSignature -> validate(sig.componentType)

                is QualifiedMethodSignature -> {
                    validate(sig.declaringClassSignature)
                    validate(sig.methodSignature)
                }

                is MethodSignature -> validate(sig.typeSignature)

                is MethodTypeSignature -> {
                    validate(sig.returnType)
                    for (arg in sig.argumentTypes)
                        validate(arg)
                }
            }
        }

        for (sig in signatures)
            validate(sig)

        if (unloaded.isNotEmpty())
            throw ClassAreaFault(unloaded)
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
