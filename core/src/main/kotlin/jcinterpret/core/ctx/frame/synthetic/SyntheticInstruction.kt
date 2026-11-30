package jcinterpret.core.ctx.frame.synthetic

import jcinterpret.core.control.HaltException
import jcinterpret.core.control.ReturnException
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.frame.Instruction
import jcinterpret.core.memory.heap.ObjectType
import jcinterpret.core.memory.stack.StackReference
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.*

abstract class SyntheticInstruction: Instruction() {
    abstract fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame)
}

//
//  Linkage
//

object ReturnVoid: SyntheticInstruction() {
    override fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame) {
        throw ReturnException(null, null)
    }
}

object ReturnValue: SyntheticInstruction() {
    override fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame) {
        val value = frame.pop()
        throw ReturnException(value, null)
    }
}

object Halt : SyntheticInstruction() {
    override fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame) {
        throw HaltException("HALT")
    }
}

//
//  Invoke
//


class InvokeStatic(val sig: QualifiedMethodSignature): SyntheticInstruction() {
    override fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame) {
        validateSignatures(ctx, sig)
        ctx.classArea.requireInitialised(sig.declaringClassSignature)

        // Get parameters + self from current frame
        val paramCount = sig.methodSignature.typeSignature.argumentTypes.size
        val parameters = frame.pop(paramCount).reversedArray()

        // Get declaring class
        val deccls = ctx.classArea.getClass(sig.declaringClassSignature)

        // Get the special method
        val method = deccls.resolveStaticMethod(sig.methodSignature)
        method.invoke(ctx, null, parameters)
    }
}

class InvokeVirtual(val sig: MethodSignature): SyntheticInstruction() {
    override fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame) {
        validateSignatures(ctx, sig)

        // Get parameters + self from current frame
        val paramCount = sig.typeSignature.argumentTypes.size
        val parameters = frame.pop(paramCount).reversedArray()
        val selfref = frame.pop() as StackReference
        validateReceiver(ctx, frame, selfref, parameters)

        // Get self + invoke lookup cls
        val self = ctx.heapArea.dereference(selfref) as ObjectType
        val deccls = ctx.classArea.getClass(self.lookupType)

        // Get the special method
        val method = deccls.resolveVirtualMethod(sig)
        method.invoke(ctx, selfref, parameters)
    }
}

//
//  Allocation
//

class AllocateSymbolic(val type: TypeSignature, val mayBeNull: Boolean = true): SyntheticInstruction() {
    override fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame) {
        validateSignatures(ctx, type)
        // Running an instance method implies that its class has been initialised
        if (!mayBeNull && type is ClassTypeSignature) ctx.classArea.requireInitialised(type)

        val symb = ctx.heapArea.allocateSymbolic(ctx, type, mayBeNull)
        frame.push(symb)
    }
}

/** Creates an object, leaving a reference to call its constructor with and one to keep. */
class AllocateObject(val type: ClassTypeSignature): SyntheticInstruction() {
    override fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame) {
        validateSignatures(ctx, type)
        ctx.classArea.requireInitialised(type)

        val ref = ctx.heapArea.allocateObject(ctx, type).ref()
        frame.push(ref)
        frame.push(ref)
    }
}

class InvokeSpecial(val sig: QualifiedMethodSignature): SyntheticInstruction() {
    override fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame) {
        validateSignatures(ctx, sig)
        val method = ctx.classArea.getClass(sig.declaringClassSignature).resolveSpecialMethod(sig.methodSignature)
        val parameters = frame.pop(sig.methodSignature.typeSignature.argumentTypes.size).reversedArray()
        method.invoke(ctx, frame.pop() as StackReference, parameters)
    }
}

class AllocateClassType(val sig: ClassTypeSignature) : SyntheticInstruction() {
    override fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame) {
        val desc = ctx.descriptorLibrary.getDescriptor(sig)

        // Loaded first, so that they are initialised before this class
        val supertypes = listOfNotNull(desc.superclass) + desc.interfaces
        validateSignatures(ctx, *supertypes.toTypedArray())

        ctx.classArea.allocateClassType(ctx, desc)
    }
}

//
//  Tracing
//

class Tracehook(val handle: (ExecutionContext) -> TraceRecord): SyntheticInstruction() {
    override fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame) {
        val record = handle(ctx)
        ctx.records.add(record)
    }
}