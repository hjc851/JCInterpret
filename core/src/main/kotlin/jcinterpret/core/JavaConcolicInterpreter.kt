package jcinterpret.core

import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.ExecutionContextCloner
import jcinterpret.core.ctx.meta.MethodTable
import jcinterpret.core.trace.ExecutionTrace
import jcinterpret.signature.ClassTypeSignature

class JavaConcolicInterpreter internal constructor () {
    private val pending = ArrayDeque<ExecutionContext>()
    private var paths = 0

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

    fun execute(): List<ExecutionTrace> {
        val traces = mutableListOf<ExecutionTrace>()
        while (pending.isNotEmpty()) traces.add(pending.removeFirst().execute())
        return traces
    }
}

class TooManyContextsException(msg: String): Exception(msg)
