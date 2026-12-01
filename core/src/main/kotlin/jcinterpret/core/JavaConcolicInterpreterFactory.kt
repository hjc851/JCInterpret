package jcinterpret.core

import jcinterpret.core.bytecode.BytecodeLibrary
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.frame.ExecutionFrame
import jcinterpret.core.ctx.frame.synthetic.*
import jcinterpret.core.ctx.meta.ClassArea
import jcinterpret.core.ctx.meta.HeapArea
import jcinterpret.core.ctx.meta.NativeArea
import jcinterpret.core.descriptors.DescriptorLibrary
import jcinterpret.core.memory.stack.StackReference
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.core.source.SourceLibrary
import jcinterpret.core.trace.RecordList
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.MethodSignature
import jcinterpret.signature.MethodTypeSignature
import jcinterpret.signature.PrimitiveTypeSignature
import jcinterpret.signature.QualifiedMethodSignature
import java.util.*

object JavaConcolicInterpreterFactory {

    enum class ExecutionMode {
        SOURCECODE, PROJECT_BYTECODE
    }

    fun build (
        mode: ExecutionMode,
        entryPoint: QualifiedMethodSignature,
        descLibrary: DescriptorLibrary,
        srcLibrary: SourceLibrary,
        bcLibrary: BytecodeLibrary,
        config: ExecutionConfig = ExecutionConfig()
    ): JavaConcolicInterpreter {

        val interpreter = JavaConcolicInterpreter()

        val ctx = buildSourceCodeExecutionContext(mode, entryPoint, descLibrary, srcLibrary, bcLibrary, interpreter, config)
        interpreter.addContext(ctx)

        return interpreter
    }

    private fun buildSourceCodeExecutionContext (
        mode: ExecutionMode,
        entryPoint: QualifiedMethodSignature,
        descLibrary: DescriptorLibrary,
        srcLibrary: SourceLibrary,
        bcLibrary: BytecodeLibrary,
        interpreter: JavaConcolicInterpreter,
        config: ExecutionConfig
    ): ExecutionContext {
        val methodDescriptor = descLibrary.getDescriptor(entryPoint)

        val instructions = Stack<SyntheticInstruction>()
        val operands = Stack<StackValue>()

        if (methodDescriptor.isStatic) {
            instructions.push(InvokeStatic(entryPoint))

            for (ptype in methodDescriptor.parameters.reversed()) {
                instructions.push(Tracehook { TraceRecord.EntryParameter(it.currentFrame.peek()) })
                instructions.push(AllocateSymbolic(ptype))
            }

        } else {
            instructions.push(InvokeVirtual(entryPoint.methodSignature))

            for (ptype in methodDescriptor.parameters.reversed()) {
                instructions.push(Tracehook { TraceRecord.EntryParameter(it.currentFrame.peek()) })
                instructions.push(AllocateSymbolic(ptype))
            }

            instructions.push(Tracehook { TraceRecord.EntryScope((it.currentFrame.peek()) as StackReference) })

            // An instance main method is called on an object that the launcher creates. Any other's could be anything
            val type = entryPoint.declaringClassSignature
            val constructor = MethodSignature("<init>", MethodTypeSignature(emptyArray(), PrimitiveTypeSignature.VOID))
            val isLaunched = methodDescriptor.signature.name == "main" && constructor.toString() in descLibrary.getDescriptor(type).methods
            if (isLaunched) {
                instructions.push(InvokeSpecial(QualifiedMethodSignature(type, constructor)))
                instructions.push(AllocateObject(type))
            } else {
                instructions.push(AllocateSymbolic(type, mayBeNull = false))
            }
        }

        instructions.push(Tracehook { TraceRecord.EntryMethod(methodDescriptor.qualifiedSignature) })

        val frame = SyntheticExecutionFrame("BOOTSTRAP $entryPoint", instructions, operands)
        val frames = Stack<ExecutionFrame>()
        frames.push(frame)

        return ExecutionContext (
            mode,
            interpreter,
            RecordList(),
            descLibrary,
            srcLibrary,
            bcLibrary,
            HeapArea((1), mutableMapOf(), mutableMapOf()),
            ClassArea(mode, mutableMapOf()),
            NativeArea(),
            frames,
            config
        )
    }
}