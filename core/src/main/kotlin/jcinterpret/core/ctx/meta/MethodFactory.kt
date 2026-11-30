package jcinterpret.core.ctx.meta

import jcinterpret.core.JavaConcolicInterpreterFactory.ExecutionMode.PROJECT_BYTECODE
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.descriptors.ClassFileMethodDescriptor
import jcinterpret.core.descriptors.MethodBindingMethodDescriptor
import jcinterpret.core.descriptors.MethodDescriptor
import jcinterpret.core.descriptors.signature
import jcinterpret.core.memory.heap.ObjectType
import jcinterpret.core.memory.stack.ReferenceValue
import jcinterpret.core.memory.stack.StackValue
import org.eclipse.jdt.core.dom.Modifier

object MethodFactory {
    fun build(ctx: ExecutionContext, descriptor: MethodDescriptor): Method {
        Intrinsics.find(ctx, descriptor)?.let { return IntrinsicMethod(descriptor, it) }

        if (descriptor is ClassFileMethodDescriptor && ctx.executionMode == PROJECT_BYTECODE && descriptor.hasCode
            && ctx.bytecodeLibrary.isDeclared(descriptor.qualifiedSignature.declaringClassSignature))
            return ProjectBytecodeMethod(descriptor)

        if (descriptor is MethodBindingMethodDescriptor && ctx.sourceLibrary.isDeclared(descriptor.qualifiedSignature.declaringClassSignature)) {
            val declaration = ctx.sourceLibrary.getDeclaration(descriptor.qualifiedSignature)
            if (descriptor.binding.isConstructor) return InterpretedConstructor(descriptor, declaration)
            if (declaration == null && descriptor.binding.declaringClass.isRecord)
                recordMethod(descriptor)?.let { return IntrinsicMethod(descriptor, it, isProvided = true) }
            if (declaration?.body != null) return InterpretedMethod(descriptor, declaration)
        }

        return OpaqueMethod(descriptor)
    }

    /** A method that a record has without declaring it. */
    private fun recordMethod(descriptor: MethodBindingMethodDescriptor): Intrinsic? {
        val owner = descriptor.qualifiedSignature.declaringClassSignature
        val components = descriptor.binding.declaringClass.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) }
            .map { it.name to it.type.erasure.signature() }
        val record = Records(owner, components)

        fun result(value: (ExecutionContext, ReferenceValue, Array<StackValue>) -> StackValue): Intrinsic = { ctx, self, params ->
            ctx.currentFrame.push(value(ctx, self!!, params))
            true
        }

        return when (descriptor.signature.toString()) {
            "toString()Ljava/lang/String;" -> result { ctx, self, _ -> record.toString(ctx, self) }
            "equals(Ljava/lang/Object;)Z" -> result { ctx, self, params -> record.equals(ctx, self, params[0] as ReferenceValue) }
            "hashCode()I" -> result { ctx, _, _ -> record.hashCode(ctx) }
            else -> components.firstOrNull { it.first == descriptor.signature.name && descriptor.parameters.isEmpty() }?.let { (name, type) ->
                result { ctx, self, _ -> (ctx.heapArea.dereference(self) as ObjectType).load(owner, name, type, ctx) }
            }
        }
    }
}
