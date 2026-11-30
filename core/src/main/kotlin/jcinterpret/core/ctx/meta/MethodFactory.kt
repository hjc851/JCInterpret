package jcinterpret.core.ctx.meta

import jcinterpret.core.JavaConcolicInterpreterFactory.ExecutionMode.PROJECT_BYTECODE
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.descriptors.ClassFileMethodDescriptor
import jcinterpret.core.descriptors.MethodBindingMethodDescriptor
import jcinterpret.core.descriptors.MethodDescriptor

object MethodFactory {
    fun build(ctx: ExecutionContext, descriptor: MethodDescriptor): Method {
        Intrinsics.find(ctx, descriptor)?.let { return IntrinsicMethod(descriptor, it) }

        if (descriptor is ClassFileMethodDescriptor && ctx.executionMode == PROJECT_BYTECODE && descriptor.hasCode
            && ctx.bytecodeLibrary.isDeclared(descriptor.qualifiedSignature.declaringClassSignature))
            return ProjectBytecodeMethod(descriptor)

        if (descriptor is MethodBindingMethodDescriptor && ctx.sourceLibrary.isDeclared(descriptor.qualifiedSignature.declaringClassSignature)) {
            val declaration = ctx.sourceLibrary.getDeclaration(descriptor.qualifiedSignature)
            if (descriptor.binding.isConstructor) return InterpretedConstructor(descriptor, declaration)
            if (declaration?.body != null) return InterpretedMethod(descriptor, declaration)
        }

        return OpaqueMethod(descriptor)
    }
}
