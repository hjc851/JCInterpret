package jcinterpret.core

import jcinterpret.core.control.UnsupportedLanguageFeature
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.ExecutionContextCloner
import jcinterpret.core.ctx.frame.ExecutionFrame
import jcinterpret.core.ctx.meta.MethodTable
import jcinterpret.core.trace.ExecutionTrace
import jcinterpret.core.ctx.frame.interpreted.InterpretedInstruction
import jcinterpret.signature.ClassTypeSignature
import org.eclipse.jdt.core.dom.Expression
import java.util.IdentityHashMap

class JavaConcolicInterpreter internal constructor () {
    /**
     * Where in the program a path is, along with where it was called from. Otherwise, what is called more
     * than once would look as if it had been explored already.
     */
    internal class Site(frames: List<ExecutionFrame>) {
        private val places = frames.map { it.site }
        private val hash = places.fold(0) { hash, place -> hash * 31 + System.identityHashCode(place) }

        override fun hashCode() = hash
        override fun equals(other: Any?) = other is Site && hash == other.hash && places.size == other.places.size && places.indices.all { places[it] === other.places[it] }
    }

    /** A path that has yet to be run, and the branch it starts with. */
    private class Pending(val ctx: ExecutionContext, val site: Site?, val truth: Boolean)

    private val pending = ArrayDeque<Pending>()
    private var started = 0

    /** How often each way of a branch was taken, by where in the program it is. */
    private val taken = HashMap<Site, IntArray>()

    internal val decoded = IdentityHashMap<Expression, Array<InterpretedInstruction>>()
    internal val methodTables = HashMap<ClassTypeSignature, MethodTable>()

    /** Whether there were more paths than [ExecutionConfig.maxPaths], so that some are missing. */
    var budgetExhausted = false
        private set

    internal fun addContext(ctx: ExecutionContext) {
        pending.addLast(Pending(ctx, null, true))
    }

    private fun count(site: Site?, truth: Boolean): Int = site?.let { taken[it] }?.get(if (truth) 1 else 0) ?: 0

    private fun take(site: Site?, truth: Boolean) {
        if (site != null) taken.getOrPut(site) { IntArray(2) }[if (truth) 1 else 0]++
    }

    /** Which way to go on with, when both are possible. That which was taken less, so that paths get on. */
    internal fun choose(site: Site?): Boolean =
        (count(site, true) <= count(site, false)).also { take(site, it) }

    /**
     * A copy of a path, to explore the other way of a branch with later. There is none if there are enough
     * paths already that start with one that was taken less.
     */
    internal fun fork(ctx: ExecutionContext, site: Site?, truth: Boolean): ExecutionContext? {
        val room = ctx.config.maxPaths - started
        if (pending.size >= room) {
            budgetExhausted = true
            val worst = pending.indices.maxByOrNull { count(pending[it].site, pending[it].truth) } ?: return null
            if (count(pending[worst].site, pending[worst].truth) <= count(site, truth)) return null
            pending.removeAt(worst)
        }
        return ExecutionContextCloner.clone(ctx).also { pending.addLast(Pending(it, site, truth)) }
    }

    fun execute(): List<ExecutionTrace> = mutableListOf<ExecutionTrace>().also { traces -> execute { traces.add(it) } }

    /** What ended some of the paths, if anything that they got to is not supported. */
    var unsupported: UnsupportedLanguageFeature? = null
        private set

    /** Gives each trace to [consumer] as soon as the path has ended, without keeping it. Fails if none could be followed to its end. */
    fun execute(consumer: (ExecutionTrace) -> Unit) {
        var followed = false
        while (pending.isNotEmpty()) {
            // The oldest of those that start with what was taken the least
            val next = pending.removeAt(pending.indices.minBy { count(pending[it].site, pending[it].truth) })
            take(next.site, next.truth)
            started++
            while (pending.size > next.ctx.config.maxPaths - started) {
                budgetExhausted = true
                pending.removeAt(pending.indices.maxBy { count(pending[it].site, pending[it].truth) })
            }
            consumer(next.ctx.execute())
            next.ctx.unsupported.let { if (it == null) followed = true else unsupported = unsupported ?: it }
        }
        if (!followed) unsupported?.let { throw it }
    }
}

class TooManyContextsException(msg: String): Exception(msg)
