package jcinterpret.pipeline

import jcinterpret.comparison.iterative.IterativeGraphComparator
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
    private class Group(val model: TraceModel, val size: Int, var weight: Int)

    fun condenseTraces(traces: List<TraceModel>): List<WeightedTraceModel> = condense(traces.size) { traces[it] }

    /** Makes [count] traces with [build] as they are needed, not keeping those that are the same as another. */
    fun condense(count: Int, build: (Int) -> TraceModel): List<WeightedTraceModel> {
        val pool = ForkJoinPool(parallelism)
        try {
            // Most paths only differ in what they assumed, so need not be compared to see that they are alike
            val groups = ConcurrentHashMap<List<Int>, Group>()
            pool.submit(Callable {
                (0 until count).toList().parallelStream().forEach { i ->
                    val model = build(i)
                    val graph = model.ex.graph
                    groups.merge(fingerprint(graph), Group(model, graph.getNodeSet<Node>().count { it.degree > 0 }, 1)) { l, r ->
                        // Whichever came first, so that the result does not depend on timing
                        Group(if (l.model.idx <= r.model.idx) l.model else r.model, l.size, l.weight + r.weight)
                    }
                }
            }).get()

            val remaining = groups.values.sortedBy { it.model.idx }.toMutableList()
            val condensed = mutableListOf<WeightedTraceModel>()
            while (remaining.isNotEmpty()) {
                val group = remaining.removeFirst()

                val alike = pool.submit(Callable {
                    remaining.parallelStream().filter { isAlike(group, it) }.toList()
                }).get().toSet()

                group.weight += alike.sumOf { it.weight }
                remaining.removeAll(alike)
                condensed.add(WeightedTraceModel(group.model, group.weight))
            }
            return condensed
        } finally {
            pool.shutdown()
        }
    }

    private fun isAlike(lhs: Group, rhs: Group): Boolean {
        // Graphs that differ too much in size cannot be
        if (lhs.size != rhs.size && min(lhs.size, rhs.size) / max(lhs.size, rhs.size).toDouble() < threshold) return false
        return IterativeGraphComparator.compare(lhs.model.ex.graph, rhs.model.ex.graph).unionSim >= threshold
    }

    /** The same for graphs that only differ in identifiers, by refining labels with those of neighbours. */
    private fun fingerprint(graph: Graph): List<Int> {
        val nodes = graph.getNodeSet<Node>().toList()
        var labels = nodes.associate { it.id to label(it) }

        repeat(3) {
            val previous = labels
            labels = nodes.associate { node ->
                val around = node.getEdgeSet<Edge>().map { edge ->
                    val entering = edge.getTargetNode<Node>().id == node.id
                    val type = edge.getAttribute<Any?>(NodeAttributeKeys.EDGETYPE).toString()
                    listOf(type, entering, previous.getValue(edge.getOpposite<Node>(node).id)).hashCode()
                }.sorted()
                node.id to listOf(previous.getValue(node.id), around).hashCode()
            }
        }
        return labels.values.sorted() + nodes.size + graph.edgeCount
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
