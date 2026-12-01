package jcinterpret.pipeline

import jcinterpret.comparison.iterative.IterativeGraphComparator
import jcinterpret.comparison.iterative.Kinds
import jcinterpret.comparison.iterative.PreparedGraph
import jcinterpret.graph.execution.NodeAttributeKeys
import jcinterpret.graph.isMethodCall
import jcinterpret.graph.isOperator
import org.graphstream.graph.Edge
import org.graphstream.graph.Graph
import org.graphstream.graph.Node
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
    private class Group(val index: Int, val size: Int, val graph: PreparedGraph, var weight: Int)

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
                    val graph = build(i).ex.graph
                    // Whichever comes first stands for the rest, so that the result does not depend on timing
                    val fingerprint = fingerprint(graph)
                    val known = groups[fingerprint]
                    if (known != null && known.index < i) groups.computeIfPresent(fingerprint) { _, group -> Group(group.index, group.size, group.graph, group.weight + 1) }
                    else groups.merge(fingerprint, Group(i, graph.getNodeSet<Node>().count { it.degree > 0 }, PreparedGraph(graph, kinds), 1)) { l, r ->
                        val first = if (l.index <= r.index) l else r
                        Group(first.index, l.size, first.graph, l.weight + r.weight)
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
        // Graphs that differ too much in size cannot be
        if (lhs.size != rhs.size && min(lhs.size, rhs.size) / max(lhs.size, rhs.size).toDouble() < threshold) return false
        return IterativeGraphComparator.isSimilar(lhs.graph, rhs.graph, threshold)
    }

    /** The same for graphs that only differ in identifiers, by refining labels with those of neighbours. */
    private fun fingerprint(graph: Graph): Fingerprint {
        val nodes = graph.getNodeSet<Node>().toList()
        val index = HashMap<String, Int>(nodes.size * 2)
        nodes.forEachIndexed { i, node -> index[node.id] = i }

        val around = nodes.map { node ->
            val edges = node.getEdgeSet<Edge>()
            val result = IntArray(edges.size * 2)
            edges.forEachIndexed { i, edge ->
                result[i * 2] = listOf(edge.getAttribute<Any?>(NodeAttributeKeys.EDGETYPE).toString(), edge.getTargetNode<Node>() === node).hashCode()
                result[i * 2 + 1] = index.getValue(edge.getOpposite<Node>(node).id)
            }
            result
        }

        var labels = IntArray(nodes.size) { label(nodes[it]) }
        repeat(3) {
            val previous = labels
            labels = IntArray(nodes.size) { i ->
                val links = IntArray(around[i].size / 2) { k -> around[i][k * 2] * 31 + previous[around[i][k * 2 + 1]] }
                links.sort()
                previous[i] * 31 + links.contentHashCode()
            }
        }
        labels.sort()
        return Fingerprint(labels + nodes.size + graph.edgeCount)
    }

    private fun label(node: Node): Int {
        val detail = when {
            node.isOperator() -> node.getAttribute<Any?>(NodeAttributeKeys.OPERATOR).let { (it as? Enum<*>)?.name ?: it?.javaClass?.name }
            node.isMethodCall() -> node.getAttribute<Any?>(NodeAttributeKeys.METHODSIGNATURE).toString()
            // Symbols are numbered in order of creation, which says nothing about them
            node.getAttribute<Any?>(NodeAttributeKeys.SYMBOLIC) == true -> "symbolic"
            else -> node.getAttribute<Any?>(NodeAttributeKeys.UILABEL).toString().takeIf { '@' !in it }
        }
        return listOf(node.getAttribute<Any?>(NodeAttributeKeys.NODETYPE).toString(), node.getAttribute<Any?>(NodeAttributeKeys.TYPE).toString(), detail).hashCode()
    }
}
