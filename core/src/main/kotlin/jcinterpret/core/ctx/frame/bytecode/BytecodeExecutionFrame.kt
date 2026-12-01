package jcinterpret.core.ctx.frame.bytecode

import jcinterpret.core.control.RetryFault
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.frame.MethodBoundExecutionFrame
import jcinterpret.core.descriptors.ClassFileMethodDescriptor
import jcinterpret.core.memory.stack.ReferenceValue
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.QualifiedMethodSignature
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.LabelNode
import java.util.*

/**
 * The state of a method. Values of type long and double take one operand, but, as instructions
 * number variables that way, two local variables.
 */
class BytecodeExecutionFrame(
    override val method: QualifiedMethodSignature,
    val desc: ClassFileMethodDescriptor,
    val locals: Array<StackValue?>,
    val operands: Stack<StackValue> = Stack(),
    /** The next instruction. */
    var pc: AbstractInsnNode? = desc.node.instructions.first,
    /** How often each backward branch has been taken. */
    private val loopCounter: MutableMap<AbstractInsnNode, Int> = mutableMapOf()
): MethodBoundExecutionFrame() {

    override val isFinished: Boolean
        get() = pc == null

    override val site get() = pc

    fun copy() = BytecodeExecutionFrame(
        method, desc, locals.clone(), Stack<StackValue>().also { it.addAll(operands) }, pc, loopCounter.toMutableMap()
    )

    override fun executeNextInstruction(ctx: ExecutionContext) {
        val instruction = pc ?: throw IllegalStateException("$method has run off its end")
        pc = instruction.next

        // Labels, line numbers and stack maps
        if (instruction.opcode < 0) {
            // Going around a loop skips its label, so arriving at one is entering the loop anew
            loopCounter.remove(instruction)
            return
        }
        if (ctx.config.loggingEnabled) println("\t${instruction.opcode}")

        try {
            BytecodeExecutor.execute(ctx, this, instruction)
        } catch (e: RetryFault) {
            pc = instruction
            throw e
        }
    }

    override fun push(value: StackValue) {
        operands.push(value)
    }

    override fun pop(): StackValue = operands.pop()
    override fun peek(): StackValue = operands.peek()

    private fun indexOf(instruction: AbstractInsnNode) = desc.node.instructions.indexOf(instruction)

    /** Whether branching from an instruction to [target] goes around a loop. */
    fun isBackward(from: AbstractInsnNode, target: LabelNode) = indexOf(target) <= indexOf(from)

    /**
     * Branches, unless that would exceed the loop limit. In that case the loop is left, if it has an
     * exit that can be found, and the path is marked as it might not have done so.
     */
    fun jump(ctx: ExecutionContext, from: AbstractInsnNode, target: LabelNode) {
        if (isBackward(from, target) && !BytecodeFunctions.isSwitch(target)) {
            val count = loopCounter.merge(target, 1, Int::plus)!!
            if (count > ctx.config.maxLoopExecutions) {
                ctx.records.add(TraceRecord.Truncated("Loop limit"))
                loopCounter.remove(target)
                pc = exitOf(from, target) ?: throw jcinterpret.core.control.HaltException("No way out of a loop in $method")
                return
            }
            pc = target.next
            return
        }
        pc = target
    }

    /** The first instruction after a loop that a branch within it leads to. */
    private fun exitOf(from: AbstractInsnNode, start: LabelNode): AbstractInsnNode? {
        val first = indexOf(start)
        val last = indexOf(from)
        val instructions = desc.node.instructions

        return (first..last).asSequence()
            .flatMap { targets(instructions[it]).asSequence() }
            .firstOrNull { indexOf(it) > last || indexOf(it) < first }
            ?: from.next?.takeIf { BytecodeExecutor.isConditional(from.opcode) }
    }

    private fun targets(instruction: AbstractInsnNode): List<LabelNode> = BytecodeExecutor.targets(instruction)

    override fun handle(ctx: ExecutionContext, exception: ReferenceValue): Boolean {
        val type = ctx.heapArea.peek(exception).type
        // The instruction that failed, or that made the call which did
        val position = pc?.let { indexOf(it) } ?: desc.node.instructions.size()
        val failed = (position - 1 downTo 0).first { desc.node.instructions[it].opcode >= 0 }

        val handler = desc.node.tryCatchBlocks.firstOrNull {
            failed >= indexOf(it.start) && failed < indexOf(it.end) &&
                (it.type == null || ctx.descriptorLibrary.isAssignable(type, ClassTypeSignature(it.type)))
        } ?: return false

        operands.clear()
        operands.push(exception)
        pc = handler.handler
        return true
    }

    override fun toString() = "BEF ${System.identityHashCode(this)} $method"
}
