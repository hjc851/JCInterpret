package jcinterpret.comparison.iterative

import jcinterpret.algorithm.optimalassignment.SparseAssignment
import jcinterpret.core.memory.stack.Operator
import jcinterpret.graph.execution.NodeAttributeKeys.METHODSIGNATURE
import jcinterpret.graph.execution.NodeAttributeKeys.OPERATOR
import jcinterpret.graph.isMethodCall
import jcinterpret.graph.isOperator
import jcinterpret.signature.QualifiedMethodSignature
import org.graphstream.graph.Edge
import org.graphstream.graph.Graph
import org.graphstream.graph.Node
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.ForkJoinPool
import java.util.function.Supplier
import kotlin.math.max

object IterativeGraphComparator {
    fun compareAsync(lhs: Graph, rhs: Graph, pool: Executor = ForkJoinPool.commonPool()): CompletableFuture<Result> = CompletableFuture.supplyAsync(Supplier<Result> { compare(lhs, rhs) }, pool)
    fun compare(lhs: Graph, rhs: Graph): Result {
        val comparator = Comparator(lhs, rhs)
        return comparator.compare()
    }

    class Result (
        val unionSim: Double,
        val nodeMappings: List<Pair<Node, Node>>,
        val lrSim: Double,
        val rlSim: Double,
        val lDisjoint: Double,
        val rDisjoint: Double
    )

    private class Comparator(lhs: Graph, rhs: Graph) {
        private val lnodes = lhs.getNodeSet<Node>().toList()
        private val rnodes = rhs.getNodeSet<Node>().toList()

        private val lindex = lnodes.withIndex().associate { it.value.id to it.index }
        private val rindex = rnodes.withIndex().associate { it.value.id to it.index }

        private val lMapped = mutableSetOf<Int>()
        private val rMapped = mutableSetOf<Int>()
        private val nodeMappings = mutableListOf<Pair<Node, Node>>()
        private var lastMapped = mutableListOf<Pair<Node, Node>>()

        fun compare(): Result {
            // Start from operations, by how much of what surrounds them is alike
            mapOperations()
            spread()

            // Pair up what is left without regard to its surroundings, and continue from there
            mapRemaining()
            spread()

            val sim = (lMapped.size + rMapped.size) / (0.0 + lnodes.size + rnodes.size).coerceAtLeast(1.0)

            val lcount = lnodes.size.toDouble().coerceAtLeast(1.0)
            val rcount = rnodes.size.toDouble().coerceAtLeast(1.0)

            return Result (
                sim,
                nodeMappings,
                lMapped.size / lcount, rMapped.size / rcount,
                (lnodes.size - lMapped.size) / lcount, (rnodes.size - rMapped.size) / rcount
            )
        }

        private fun map(l: Int, r: Int) {
            lMapped.add(l)
            rMapped.add(r)
            nodeMappings.add(lnodes[l] to rnodes[r])
            lastMapped.add(lnodes[l] to rnodes[r])
        }

        private fun map(candidates: List<SparseAssignment.Candidate>) =
            SparseAssignment.minimise(candidates).forEach { map(it.left, it.right) }

        /** What an operation does, by which those that can correspond are found. */
        private fun operationKey(node: Node): Any? = when {
            node.isOperator() -> node.getAttribute<Operator>(OPERATOR)
            node.isMethodCall() -> node.getAttribute<QualifiedMethodSignature>(METHODSIGNATURE).toString()
            else -> null
        }

        private fun mapOperations() {
            val others = rnodes.indices.filter { operationKey(rnodes[it]) != null }.groupBy { operationKey(rnodes[it]) }

            map(lnodes.indices.flatMap { l ->
                val key = operationKey(lnodes[l])
                val edges = lnodes[l].getEdgeSet<Edge>().toList()

                others[key].takeIf { key != null }.orEmpty().mapNotNull { r ->
                    val similarity = similarity(lnodes[l], edges, rnodes[r])
                    if (similarity > 0.0) SparseAssignment.Candidate(l, r, 1.0 - similarity) else null
                }
            })
        }

        /** The proportion of the edges of two nodes that lead, in the same direction, to nodes that match. */
        private fun similarity(node: Node, edges: List<Edge>, candidate: Node): Double {
            val others = candidate.getEdgeSet<Edge>().toList()
            if (edges.isEmpty() && others.isEmpty()) return 1.0
            if (edges.isEmpty() || others.isEmpty()) return 0.0

            val neighbours = edges.map { edge ->
                val opposite = edge.getOpposite<Node>(node)
                others.indices.filter { i ->
                    sameDirection(edge, node, others[i], candidate) &&
                        ElementMatcher.match(edge, others[i]) * ElementMatcher.match(opposite, others[i].getOpposite(candidate)) > 0
                }.toIntArray()
            }

            val matched = SparseAssignment.maximise(neighbours, others.size).count { it != -1 }
            return matched.toDouble() / max(edges.size, others.size)
        }

        private fun sameDirection(ledge: Edge, lnode: Node, redge: Edge, rnode: Node) =
            (ledge.getSourceNode<Node>().id == lnode.id) == (redge.getSourceNode<Node>().id == rnode.id)

        /** Maps the neighbours of mapped nodes to each other, until there are none. */
        private fun spread() {
            while (lastMapped.isNotEmpty()) {
                val pairs = lastMapped
                lastMapped = mutableListOf()

                val found = LinkedHashSet<Pair<Int, Int>>()
                for ((lnode, rnode) in pairs) {
                    // Of neighbours that were reached through a different edge, none can be mapped
                    val ledges = lnode.getEdgeSet<Edge>().filter { lindex.getValue(it.getOpposite<Node>(lnode).id) !in lMapped }
                    if (ledges.isEmpty()) continue
                    val redges = rnode.getEdgeSet<Edge>().filter { rindex.getValue(it.getOpposite<Node>(rnode).id) !in rMapped }

                    for (ledge in ledges) for (redge in redges) {
                        if (!sameDirection(ledge, lnode, redge, rnode) || ElementMatcher.match(ledge, redge) == 0) continue

                        val lop = ledge.getOpposite<Node>(lnode)
                        val rop = redge.getOpposite<Node>(rnode)
                        if (ElementMatcher.match(lop, rop) > 0) found.add(lindex.getValue(lop.id) to rindex.getValue(rop.id))
                    }
                }
                mapMost(found.groupBy({ it.first }, { it.second }))
            }
        }

        private fun mapRemaining() {
            val remaining = rnodes.indices.filter { it !in rMapped }
            mapMost(lnodes.indices.filter { it !in lMapped }.associateWith { l ->
                remaining.filter { ElementMatcher.match(lnodes[l], rnodes[it]) > 0 }
            })
        }

        /** Maps as many nodes as possible, given what each can be mapped to. */
        private fun mapMost(candidates: Map<Int, List<Int>>) {
            val lefts = candidates.keys.toList()
            val rights = candidates.values.flatten().distinct()
            val position = rights.withIndex().associate { it.value to it.index }
            val neighbours = lefts.map { l -> candidates.getValue(l).map { position.getValue(it) }.toIntArray() }

            SparseAssignment.maximise(neighbours, rights.size).forEachIndexed { l, r ->
                if (r != -1) map(lefts[l], rights[r])
            }
        }
    }
}
