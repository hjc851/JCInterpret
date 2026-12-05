package jcinterpret.comparison.iterative

import jcinterpret.graph.execution.EdgeType
import jcinterpret.graph.execution.GraphData
import jcinterpret.graph.execution.NodeType
import org.graphstream.graph.Graph

/** A graph in a form that is small and quick to compare, with as many others as there are. Does not refer to the graph. */
class PreparedGraph(source: GraphData, numbering: Kinds) {
    constructor(graph: Graph, numbering: Kinds): this(GraphData.of(graph), numbering)

    private val graph = InputOutput.normalise(source)

    val size = graph.nodes.size
    val edgeCount = graph.edgeCount

    /** Nodes match if they are of the same kind. */
    val kind = IntArray(size)
    /** What an operation does, or -1 for data. */
    val operation = IntArray(size)

    // The edges of a node are those from its start, up to the start of the next node
    val start = IntArray(size + 1)
    val opposite: IntArray
    /** The type and direction of an edge. Those that match are the same. */
    val edge: IntArray

    /** The edges of a node, each along with the kind of node that it leads to, in order. */
    val around: LongArray
    /** Operations with the same edges to the same kinds of node are in the same situation. -1 for data. */
    val situation = IntArray(size) { -1 }

    /** The kinds of all nodes, in order. */
    val kinds: IntArray
    /** The same along with the kinds of their neighbours. How many there are of a kind makes no difference. */
    val neighbourhoods: IntArray

    /** How many nodes are connected to another. */
    val connected: Int

    init {
        for (e in 0 until edgeCount) {
            start[graph.source(e) + 1]++
            if (graph.source(e) != graph.target(e)) start[graph.target(e) + 1]++
        }
        connected = (1..size).count { start[it] > 0 }
        for (i in 0 until size) start[i + 1] += start[i]

        opposite = IntArray(start[size])
        edge = IntArray(start[size])
        val at = start.copyOf()
        for (e in 0 until edgeCount) {
            val from = graph.source(e)
            val to = graph.target(e)
            val type = code(graph.type(e))
            opposite[at[from]] = to
            edge[at[from]++] = if (type == -1) -1 - numbering.unique() else type
            if (from != to) {
                opposite[at[to]] = from
                edge[at[to]++] = if (type == -1) -1 - numbering.unique() else type + 1
            }
        }

        val owned = HashMap<Int, MutableList<GraphData.NodeData>>()
        for (e in 0 until edgeCount) if (graph.type(e) == EdgeType.AGGREGATION && graph.nodes[graph.target(e)].type == NodeType.OBJECT)
            owned.getOrPut(graph.target(e)) { mutableListOf() }.add(graph.nodes[graph.source(e)])

        val values = numbering.Values()
        for (i in 0 until size) {
            kind[i] = numbering.of(graph.nodes[i], owned[i], values)
            operation[i] = numbering.operation(graph.nodes[i])
        }

        around = LongArray(edge.size) { (edge[it].toLong() shl 32) or kind[opposite[it]].toLong() }
        val neighbourhood = IntArray(size)
        for (i in 0 until size) {
            around.sort(start[i], start[i + 1])
            if (operation[i] != -1) situation[i] = numbering.of(Situation(operation[i], around.copyOfRange(start[i], start[i + 1])))

            var distinct = 0
            val neighbours = LongArray(start[i + 1] - start[i])
            for (k in start[i] until start[i + 1]) if (k == start[i] || around[k] != around[k - 1]) neighbours[distinct++] = around[k]
            neighbourhood[i] = numbering.of(Neighbourhood(kind[i], neighbours.copyOf(distinct)))
        }

        kinds = kind.copyOf().apply { sort() }
        neighbourhoods = neighbourhood.apply { sort() }
    }

    /** The scope of a call can be a parameter of another. */
    private fun code(type: EdgeType?): Int = when (type) {
        null -> -1
        EdgeType.PARAMETER -> EdgeType.SCOPE.ordinal * 2
        else -> type.ordinal * 2
    }

    private class Situation(val operation: Int, val around: LongArray) {
        private val hash = operation * 31 + around.contentHashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is Situation && operation == other.operation && around.contentEquals(other.around)
    }

    private class Neighbourhood(val kind: Int, val around: LongArray) {
        private val hash = kind * 31 + around.contentHashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is Neighbourhood && kind == other.kind && around.contentEquals(other.around)
    }

    /** The same for graphs that only differ in the order of what they have, by refining kinds with those of neighbours. */
    fun fingerprint(): IntArray {
        var labels = kind
        repeat(3) {
            val previous = labels
            labels = IntArray(size) { i ->
                val links = IntArray(start[i + 1] - start[i]) { k -> edge[start[i] + k] * 31 + scatter(previous[opposite[start[i] + k]]) }
                links.sort()
                scatter(previous[i]) * 31 + links.contentHashCode()
            }
        }
        if (labels === kind) labels = kind.copyOf()
        labels.sort()
        return labels + size + edgeCount
    }

    private fun scatter(x: Int): Int {
        val h = x * -0x61c88647
        return h xor (h ushr 15)
    }
}
