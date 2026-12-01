package jcinterpret.core.ctx.frame

import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.memory.stack.ReferenceValue
import jcinterpret.core.memory.stack.StackNil
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.signature.QualifiedMethodSignature

abstract class ExecutionFrame {
    abstract val isFinished: Boolean

    /** Where in the program execution is, by the identity of something that all paths share. */
    open val site: Any? get() = null

    abstract fun executeNextInstruction(ctx: ExecutionContext)

    /** Continues with a handler for [exception], if this frame has one. */
    open fun handle(ctx: ExecutionContext, exception: ReferenceValue): Boolean = false

    abstract fun push(value: StackValue)
    abstract fun pop(): StackValue
    abstract fun peek(): StackValue

    fun pop(n: Int): Array<StackValue> {
        val arr = Array<StackValue>(n) { StackNil }
        for (i in 0 until n)
            arr[i] = pop()
        return arr
    }
}

abstract class MethodBoundExecutionFrame: ExecutionFrame() {
    abstract val method: QualifiedMethodSignature

    /** Whether this runs the static initialisers of a class. */
    val isInitialiser get() = method.methodSignature.name == "<clinit>"
}