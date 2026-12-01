package jcinterpret.core.ctx.frame.interpreted

import jcinterpret.core.control.HaltException
import jcinterpret.core.control.ReturnException
import jcinterpret.core.control.RetryFault
import jcinterpret.core.control.ThrowException
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.Operators
import jcinterpret.core.ctx.frame.MethodBoundExecutionFrame
import jcinterpret.core.descriptors.signature
import jcinterpret.core.memory.stack.ReferenceValue
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.PrimitiveTypeSignature
import jcinterpret.signature.QualifiedMethodSignature
import jcinterpret.signature.TypeSignature
import org.eclipse.jdt.core.dom.VariableDeclaration
import java.util.*

/** Why a statement is being left before its end. */
sealed class Completion
class Break(val label: String?): Completion()
class Continue(val label: String?): Completion()
class Return(val value: StackValue?): Completion()
class Yield(val value: StackValue): Completion()
class Throw(val exception: ReferenceValue): Completion()

/** A statement that can be the target of an abrupt completion, and the state to restore on reaching it. */
sealed class ControlScope(frame: InterpretedExecutionFrame) {
    val instructionDepth = frame.instructions.size
    val operandDepth = frame.operands.size
    val localDepth = frame.locals.scopes.size
}

/** Left by breaking with one of [labels], or with no label if [unlabelled]. */
class BreakScope(frame: InterpretedExecutionFrame, val labels: Set<String>, val unlabelled: Boolean): ControlScope(frame)

/** A switch expression, the value of which yielding provides. */
class YieldScope(frame: InterpretedExecutionFrame): ControlScope(frame)

/** The body of a loop, which continuing leaves. */
class ContinueScope(frame: InterpretedExecutionFrame, val labels: Set<String>): ControlScope(frame)

class CatchScope(frame: InterpretedExecutionFrame, val handlers: List<Handler>): ControlScope(frame) {
    class Handler(val types: List<ClassTypeSignature>, val instruction: (ReferenceValue) -> InterpretedInstruction)
}

/** Code to be run however a statement is left. */
class FinallyScope(frame: InterpretedExecutionFrame, val finalizer: InterpretedInstruction): ControlScope(frame)

/**
 * The state of a method. Instructions must be immutable, as a fork shares them between paths.
 */
class InterpretedExecutionFrame (
    override val method: QualifiedMethodSignature,
    val instructions: Stack<InterpretedInstruction> = Stack(),
    val operands: Stack<StackValue> = Stack(),
    val locals: Locals = Locals(),
    val control: Stack<ControlScope> = Stack()
): MethodBoundExecutionFrame() {

    override val isFinished: Boolean
        get() = instructions.isEmpty()

    /** What was decoded last. */
    override var site: Any? = null

    private val returnType get() = method.methodSignature.typeSignature.returnType

    override fun executeNextInstruction(ctx: ExecutionContext) {
        if (isFinished) {
            if (returnType != PrimitiveTypeSignature.VOID)
                throw HaltException("Expecting return statement from non-void method $method")
            throw ReturnException(null, method)
        }

        val instruction = instructions.pop()
        if (ctx.config.loggingEnabled) println("\t$instruction")

        try {
            instruction.execute(ctx, this)
        } catch (e: RetryFault) {
            instructions.push(instruction)
            throw e
        }
    }

    /** Schedules instructions that are in the order of the stack, so of which the last is executed first. */
    fun schedule(sequence: Array<InterpretedInstruction>) { for (instruction in sequence) instructions.push(instruction) }

    /** Schedules instructions to be executed in the order given. */
    fun run(sequence: List<InterpretedInstruction>) { for (i in sequence.indices.reversed()) instructions.push(sequence[i]) }
    fun run(vararg sequence: InterpretedInstruction) { for (i in sequence.indices.reversed()) instructions.push(sequence[i]) }

    //
    //  Variables
    //

    fun declare(ctx: ExecutionContext, name: String, type: TypeSignature, value: StackValue) {
        locals.allocate(name, ctx.descriptorLibrary.getDescriptor(type))
        locals.assign(name, value)
    }

    /**
     * Declares a variable of a pattern. Those are in scope wherever the pattern must have matched, which
     * can be after the statement it is part of, so they outlive the blocks that they are declared in.
     */
    fun declareFlowing(ctx: ExecutionContext, name: String, type: TypeSignature, value: StackValue) {
        val scope = locals.scopes.first()
        scope.allocate(name, ctx.descriptorLibrary.getDescriptor(type))
        scope.find(name)!!.value = value
    }

    fun declareParameters(ctx: ExecutionContext, declarations: List<*>, values: Array<StackValue>) {
        declarations.forEachIndexed { i, declaration ->
            val variable = (declaration as VariableDeclaration).resolveBinding()
            val type = variable.type.erasure.signature()
            declare(ctx, variable.name, type, Operators.convert(ctx, values[i], type))
        }
    }

    val self: ReferenceValue?
        get() = locals.find("this") as ReferenceValue?

    //
    //  Control flow
    //

    private fun restore(scope: ControlScope) {
        while (instructions.size > scope.instructionDepth) instructions.pop()
        while (operands.size > scope.operandDepth) operands.pop()
        while (locals.scopes.size > scope.localDepth) locals.pop()
    }

    /** Leaves statements up to the one that [completion] is for, running finalizers along the way. */
    fun complete(ctx: ExecutionContext, completion: Completion) {
        while (control.isNotEmpty()) {
            val scope = control.pop()

            val handler: List<InterpretedInstruction>? = when (scope) {
                is BreakScope -> emptyList<InterpretedInstruction>().takeIf {
                    completion is Break && (completion.label?.let { it in scope.labels } ?: scope.unlabelled)
                }

                is ContinueScope -> emptyList<InterpretedInstruction>().takeIf {
                    completion is Continue && (completion.label == null || completion.label in scope.labels)
                }

                is YieldScope -> (completion as? Yield)?.let { listOf(perform("value") { _, f -> f.push(it.value) }) }

                is FinallyScope -> listOf(scope.finalizer, complete(completion))

                is CatchScope -> (completion as? Throw)?.let { thrown ->
                    val type = ctx.heapArea.peek(thrown.exception).type
                    scope.handlers
                        .firstOrNull { handler -> handler.types.any { ctx.descriptorLibrary.isAssignable(type, it) } }
                        ?.let { listOf(it.instruction(thrown.exception)) }
                }
            }

            if (handler != null) {
                restore(scope)
                run(handler)
                return
            }
        }

        when (completion) {
            is Return -> throw ReturnException(completion.value, method)
            is Throw -> throw ThrowException(completion.exception)
            else -> throw IllegalStateException("No target for a break or continue")
        }
    }

    override fun handle(ctx: ExecutionContext, exception: ReferenceValue): Boolean {
        try {
            complete(ctx, Throw(exception))
            return true
        } catch (e: ThrowException) {
            return false
        }
    }

    override fun pop(): StackValue = operands.pop()
    override fun peek(): StackValue = operands.peek()

    override fun push(value: StackValue) {
        operands.push(value)
    }

    override fun toString(): String {
        return "IEF ${System.identityHashCode(this)} $method"
    }
}
