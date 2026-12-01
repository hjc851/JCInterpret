package jcinterpret.pipeline

import jcinterpret.comparison.iterative.IterativeGraphComparator
import jcinterpret.comparison.iterative.Kinds
import jcinterpret.comparison.iterative.PreparedGraph
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ForkJoinPool
import kotlin.math.max
import kotlin.math.min

data class WeightedTraceModel(val model: TraceModel, val weight: Int)

/**
 * Replaces traces whose graphs are alike by one of them, weighted by how many it stands for. At most
 * [parallelism] comparisons are made at a time, as they need memory.
 */
class ExecutionGraphCondenser(
    val threshold: Double,
    private val parallelism: Int = min(Runtime.getRuntime().availableProcessors(), max(1, (Runtime.getRuntime().maxMemory() shr 28).toInt()))
) {
    private class Group(val index: Int, val graph: PreparedGraph, var weight: Int)

    private class Fingerprint(val content: IntArray) {
        private val hash = content.contentHashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is Fingerprint && content.contentEquals(other.content)
    }

    fun condenseTraces(traces: List<TraceModel>): List<WeightedTraceModel> = condense(traces.size) { traces[it] }

    /** Makes [count] traces with [build] as they are needed, keeping those that stand for others. */
    fun condense(count: Int, build: (Int) -> TraceModel): List<WeightedTraceModel> =
        condenseIndices(count, build).map { (index, weight) -> WeightedTraceModel(build(index), weight) }

    /** The indices of those that stand for others, and for how many. No graph is kept, as they are large. */
    fun condenseIndices(count: Int, build: (Int) -> TraceModel): List<Pair<Int, Int>> {
        val pool = ForkJoinPool(parallelism)
        try {
            // Most paths only differ in what they assumed, so need not be compared to see that they are alike
            val groups = ConcurrentHashMap<Fingerprint, Group>()
            val kinds = Kinds()
            pool.submit(Callable {
                (0 until count).toList().parallelStream().forEach { i ->
                    val graph = PreparedGraph(build(i).ex.data, kinds)
                    // Whichever comes first stands for the rest, so that the result does not depend on timing
                    val fingerprint = Fingerprint(graph.fingerprint())
                    val known = groups[fingerprint]
                    if (known != null && known.index < i) groups.computeIfPresent(fingerprint) { _, group -> Group(group.index, group.graph, group.weight + 1) }
                    else groups.merge(fingerprint, Group(i, graph, 1)) { l, r ->
                        val first = if (l.index <= r.index) l else r
                        Group(first.index, first.graph, l.weight + r.weight)
                    }
                }
            }).get()

            val remaining = groups.values.sortedBy { it.index }.toMutableList()
            val condensed = mutableListOf<Pair<Int, Int>>()
            while (remaining.isNotEmpty()) {
                val group = remaining.removeFirst()

                val alike = pool.submit(Callable {
                    remaining.parallelStream().filter { isAlike(group, it) }.toList()
                }).get().toSet()

                group.weight += alike.sumOf { it.weight }
                remaining.removeAll(alike)
                condensed.add(group.index to group.weight)
            }
            return condensed
        } finally {
            pool.shutdown()
        }
    }

    private fun isAlike(lhs: Group, rhs: Group): Boolean {
        return IterativeGraphComparator.isSimilar(lhs.graph, rhs.graph, threshold)
    }
}
