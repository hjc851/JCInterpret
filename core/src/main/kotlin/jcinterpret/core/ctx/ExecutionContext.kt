package jcinterpret.core.ctx

import jcinterpret.core.ExecutionConfig
import jcinterpret.core.JavaConcolicInterpreter
import jcinterpret.core.JavaConcolicInterpreterFactory
import jcinterpret.core.bytecode.BytecodeLibrary
import jcinterpret.core.control.*
import jcinterpret.core.ctx.frame.ExecutionFrame
import jcinterpret.core.ctx.frame.MethodBoundExecutionFrame
import jcinterpret.core.ctx.frame.interpreted.Construction
import jcinterpret.core.ctx.meta.ClassArea
import jcinterpret.core.ctx.meta.HeapArea
import jcinterpret.core.memory.heap.InputShape
import jcinterpret.core.ctx.meta.NativeArea
import jcinterpret.core.descriptors.DescriptorLibrary
import jcinterpret.core.memory.stack.ReferenceValue
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.core.source.SourceLibrary
import jcinterpret.core.trace.ExecutionTrace
import jcinterpret.core.trace.RecordList
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.QualifiedMethodSignature
import java.util.*

class ExecutionContext (
    val executionMode: JavaConcolicInterpreterFactory.ExecutionMode,
    val interpreter: JavaConcolicInterpreter,
    val records: RecordList,
    val descriptorLibrary: DescriptorLibrary,
    val sourceLibrary: SourceLibrary,
    val bytecodeLibrary: BytecodeLibrary,
    val heapArea: HeapArea,
    val classArea: ClassArea,
    val nativeArea: NativeArea,
    val frames: Stack<ExecutionFrame>,
    val config: ExecutionConfig,
    val conditions: PathConditions = PathConditions(),
    var instructionCount: Int = 0
) {
    /** What ended this path, if that was something that is not supported. */
    var unsupported: UnsupportedLanguageFeature? = null
        private set

    val currentFrame: ExecutionFrame
        get() = frames.peek()

    //
    //  Execution Loop
    //

    fun execute(): ExecutionTrace {
        var lastFrame: ExecutionFrame? = null

        execution@ while (frames.isNotEmpty()) {
            val currentFrame = this.currentFrame

            if (lastFrame !== currentFrame) {
                if (config.loggingEnabled) println("Frame: $currentFrame")
                lastFrame = currentFrame
            }

            if (instructionCount++ >= config.maxInstructions) {
                records.add(TraceRecord.Truncated("Instruction limit"))
                break@execution
            }

            try {
                currentFrame.executeNextInstruction(this)

            } catch (e: ReturnException) {
                if (config.loggingEnabled) println("Returning from $currentFrame")
                frames.pop()
                if (e.value != null && frames.isNotEmpty())
                    frames.peek().push(e.value)

            } catch (e: ThrowException) {
                raise(e.ref)

            } catch (e: JavaFault) {
                raise(heapArea.allocateObject(this, ClassTypeSignature(e.type)).ref())

            } catch (e: UnsupportedLanguageFeature) {
                // Other paths may not get to it
                unsupported = e
                records.add(TraceRecord.Truncated("Unsupported: ${e.msg}"))
                break@execution

            } catch (e: HaltException) {
                records.add(TraceRecord.Halt(e.msg))
                break@execution

            } catch (e: ClassAreaFault) {
                if (config.loggingEnabled) println("Class area fault ${e.sigs}")
                frames.push(classArea.buildClassLoaderFrame(e.sigs))

            } catch (e: InitialisationFault) {
                for (type in e.types)
                    Construction.initialiserFrame(this, type)?.let { frames.push(it) }
            }
        }

        if (config.loggingEnabled) println("TERMINATE")
        return ExecutionTrace(records.seal(), heapArea.seal())
    }

    /** Leaves frames until one of them handles the exception. */
    private fun raise(exception: ReferenceValue) {
        val type = heapArea.peek(exception).type as ClassTypeSignature

        while (frames.isNotEmpty()) {
            if (frames.peek().handle(this, exception)) return
            frames.pop()
        }

        records.add(TraceRecord.UncaughtException(type))
    }

    //
    //  Branching
    //

    /**
     * Continues with [then] or [otherwise], or with both on separate paths if [condition] could go
     * either way. Must be the last thing an instruction does, as a path resumes after it.
     */
    fun branch(condition: StackValue, then: (ExecutionContext) -> Unit, otherwise: (ExecutionContext) -> Unit) {
        when (conditions.known(condition)) {
            true -> then(this)
            false -> otherwise(this)
            null -> {
                // Of input, as it usually is
                val typical = if (config.typicalInput) InputShape.decide(condition, heapArea) else null
                if (typical != null) {
                    assume(condition, typical)
                    if (typical) then(this) else otherwise(this)
                    return
                }

                val site = JavaConcolicInterpreter.Site(frames)
                val truth = interpreter.choose(site)
                val other = interpreter.fork(this, site, !truth)
                if (config.loggingEnabled) println("FORK")

                if (other != null) {
                    other.assume(condition, !truth)
                    if (truth) otherwise(other) else then(other)
                }

                assume(condition, truth)
                if (truth) then(this) else otherwise(this)
            }
        }
    }

    private fun assume(condition: StackValue, truth: Boolean) {
        records.add(TraceRecord.Assertion(condition, truth))
        conditions.learn(condition, truth, this)
    }

    //
    //  Introspection
    //

    fun methodIsInCallStack(method: QualifiedMethodSignature): Boolean = countMethodOccurenceInCallStack(method) > 0

    fun countMethodOccurenceInCallStack(method: QualifiedMethodSignature): Int =
        frames.count { it is MethodBoundExecutionFrame && it.method == method }
}
