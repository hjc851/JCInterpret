package jcinterpret.core

import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.ExecutionContextCloner
import jcinterpret.core.ctx.meta.MethodTable
import jcinterpret.core.trace.ExecutionTrace
import jcinterpret.core.ctx.frame.interpreted.InterpretedInstruction
import jcinterpret.signature.ClassTypeSignature
import org.eclipse.jdt.core.dom.Expression
import java.util.IdentityHashMap

class JavaConcolicInterpreter internal constructor () {
    private val pending = ArrayDeque<ExecutionContext>()
    private var paths = 0

    internal val decoded = IdentityHashMap<Expression, Array<InterpretedInstruction>>()
    internal val methodTables = HashMap<ClassTypeSignature, MethodTable>()

    /** Whether there were more paths than [ExecutionConfig.maxPaths], so that some are missing. */
    var budgetExhausted = false
        private set

    internal fun addContext(ctx: ExecutionContext) {
        pending.addLast(ctx)
        paths++
    }

    /** A copy of a path to explore separately, or null if there are too many already. */
    internal fun fork(ctx: ExecutionContext): ExecutionContext? {
        if (paths >= ctx.config.maxPaths) {
            budgetExhausted = true
            return null
        }

        return ExecutionContextCloner.clone(ctx).also { addContext(it) }
    }

    fun execute(): List<ExecutionTrace> = mutableListOf<ExecutionTrace>().also { traces -> execute { traces.add(it) } }

    /** Gives each trace to [consumer] as soon as the path has ended, without keeping it. */
    fun execute(consumer: (ExecutionTrace) -> Unit) {
        while (pending.isNotEmpty()) consumer(pending.removeFirst().execute())
    }
}

class TooManyContextsException(msg: String): Exception(msg)
