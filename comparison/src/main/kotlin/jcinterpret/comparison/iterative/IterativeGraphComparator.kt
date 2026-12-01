package jcinterpret.comparison.iterative

import jcinterpret.algorithm.optimalassignment.SparseAssignment
import org.graphstream.graph.Graph
import org.graphstream.graph.Node
import java.util.BitSet
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.ForkJoinPool
import java.util.function.Supplier
import kotlin.math.max

object IterativeGraphComparator {
    fun compareAsync(lhs: Graph, rhs: Graph, pool: Executor = ForkJoinPool.commonPool()): CompletableFuture<Result> = CompletableFuture.supplyAsync(Supplier<Result> { compare(lhs, rhs) }, pool)

    fun compare(lhs: Graph, rhs: Graph): Result {
        val kinds = Kinds()
        return Comparator(PreparedGraph(lhs, kinds), PreparedGraph(rhs, kinds)).compare(lhs.getNodeSet<Node>().toList(), rhs.getNodeSet<Node>().toList())
    }

    /** Whether the similarity is at least [threshold], which can often be told without all of the comparison. */
    fun isSimilar(lhs: PreparedGraph, rhs: PreparedGraph, threshold: Double): Boolean = Comparator(lhs, rhs).isSimilar(threshold)

    class Result (
        val unionSim: Double,
        val nodeMappings: List<Pair<Node, Node>>,
        val lrSim: Double,
        val rlSim: Double,
        val lDisjoint: Double,
        val rDisjoint: Double
    )

    private class Comparator(private val l: PreparedGraph, private val r: PreparedGraph) {
        private val lMapped = BitSet(l.size)
        private val rMapped = BitSet(r.size)
        private val mappings = mutableListOf<Long>()
        private var lastMapped = mutableListOf<Long>()

        private val similarity get() = 2 * mappings.size / (0.0 + l.size + r.size).coerceAtLeast(1.0)

        fun compare(lnodes: List<Node>, rnodes: List<Node>): Result {
            mapBySurroundings()
            mapTheRest()

            val lcount = l.size.toDouble().coerceAtLeast(1.0)
            val rcount = r.size.toDouble().coerceAtLeast(1.0)
            val mapped = mappings.size

            return Result (
                similarity,
                mappings.map { lnodes[left(it)] to rnodes[right(it)] },
                mapped / lcount, mapped / rcount,
                (l.size - mapped) / lcount, (r.size - mapped) / rcount
            )
        }

        fun isSimilar(threshold: Double): Boolean {
            if (2 * minOf(l.size, r.size) / (0.0 + l.size + r.size).coerceAtLeast(1.0) < threshold) return false
            // What is mapped stays so, such that the similarity only ever increases
            mapIdentical()
            if (similarity >= threshold) return true
            mapOperations()
            if (similarity >= threshold) return true
            spread()
            if (similarity >= threshold) return true
            mapTheRest()
            return similarity >= threshold
        }

        /** Starts from operations, by how much of what surrounds them is alike. */
        private fun mapBySurroundings() {
            mapIdentical()
            mapOperations()
            spread()
        }

        /** Pairs up what is left without regard to its surroundings, and continues from there. */
        private fun mapTheRest() {
            mapRemaining()
            spread()
        }

        private fun pair(a: Int, b: Int) = (a.toLong() shl 32) or b.toLong()
        private fun left(pair: Long) = (pair shr 32).toInt()
        private fun right(pair: Long) = pair.toInt()

        private fun map(a: Int, b: Int) {
            lMapped.set(a)
            rMapped.set(b)
            mappings.add(pair(a, b))
            lastMapped.add(pair(a, b))
        }

        /** Nodes of the same kind match, but also some of others. */
        private fun matches(a: Int, b: Int): Boolean {
            val lkind = l.kind[a]
            val rkind = r.kind[b]
            if (lkind == rkind) return true
            if (kindsMatch(lkind, rkind)) return true
            return l.composition[a] != -1 && r.composition[b] != -1 && l.kinds[lkind].category == r.kinds[rkind].category &&
                kindsMatch(l.composition[a], r.composition[b])
        }

        private fun kindsMatch(a: Int, b: Int) = a == b || matching.getOrPut(pair(a, b)) { l.kinds[a].matches(r.kinds[b]) }

        private val matching = HashMap<Long, Boolean>()

        /**
         * Pairs operations whose surroundings are the same. It costs nothing to do this before looking at
         * the others: if an optimal assignment did otherwise, exchanging partners would not make it worse,
         * as the cost of assigning operations is a distance between their surroundings.
         */
        private fun mapIdentical() {
            val others = HashMap<Int, kotlin.collections.ArrayDeque<Int>>()
            for (b in 0 until r.size) if (r.situation[b] != -1) others.getOrPut(r.situation[b]) { kotlin.collections.ArrayDeque() }.addLast(b)
            for (a in 0 until l.size) if (l.situation[a] != -1) others[l.situation[a]]?.removeFirstOrNull()?.let { map(a, it) }
        }

        private fun mapOperations() {
            val others = (0 until r.size).filter { r.operation[it] != -1 && !rMapped[it] }.groupBy { r.operation[it] }
            val lefts = (0 until l.size).filter { l.operation[it] != -1 && !lMapped[it] }.groupBy { l.operation[it] }

            for ((operation, group) in lefts) {
                val candidates = others[operation] ?: continue
                SparseAssignment.minimise(group.toIntArray(), candidates.toIntArray()) { a, b -> 1.0 - similarity(a, b) }.forEach { map(it.left, it.right) }
            }
        }

        /** The proportion of the edges of two nodes that lead, in the same direction, to nodes that match. */
        private fun similarity(a: Int, b: Int): Double {
            val edges = l.start[a + 1] - l.start[a]
            val others = r.start[b + 1] - r.start[b]
            if (edges == 0 && others == 0) return 1.0
            if (edges == 0 || others == 0) return 0.0

            val found = IntArray(others)
            var any = false
            val neighbours = List(edges) { i ->
                val e = l.start[a] + i
                var count = 0
                for (k in 0 until others) {
                    val o = r.start[b] + k
                    if (l.edge[e] != -1 && l.edge[e] == r.edge[o] && matches(l.opposite[e], r.opposite[o])) found[count++] = k
                }
                if (count > 0) any = true
                found.copyOf(count)
            }
            if (!any) return 0.0

            val matched = SparseAssignment.maximise(neighbours, others).count { it != -1 }
            return matched.toDouble() / max(edges, others)
        }

        /** Maps the neighbours of mapped nodes to each other, until there are none. */
        private fun spread() {
            while (lastMapped.isNotEmpty()) {
                val pairs = lastMapped
                lastMapped = mutableListOf()

                val found = LinkedHashSet<Long>()
                for (pair in pairs) {
                    val a = left(pair)
                    val b = right(pair)
                    // Of neighbours that were reached through a different edge, none can be mapped
                    for (e in l.start[a] until l.start[a + 1]) {
                        if (lMapped[l.opposite[e]] || l.edge[e] == -1) continue
                        for (o in r.start[b] until r.start[b + 1])
                            if (l.edge[e] == r.edge[o] && !rMapped[r.opposite[o]] && matches(l.opposite[e], r.opposite[o]))
                                found.add(pair(l.opposite[e], r.opposite[o]))
                    }
                }
                mapMost(found.groupBy({ left(it) }, { right(it) }).mapValues { it.value.toIntArray() })
            }
        }

        private fun mapRemaining() {
            val remaining = (0 until r.size).filter { !rMapped[it] }
            val matching = IntArray(remaining.size)
            // Nodes of a kind have the same candidates, unless what they are made of is compared as well
            val known = HashMap<Int, IntArray>()

            mapMost((0 until l.size).filter { !lMapped[it] }.associateWith { a ->
                fun find(): IntArray {
                    var count = 0
                    for (b in remaining) if (matches(a, b)) matching[count++] = b
                    return matching.copyOf(count)
                }
                if (!l.kinds[l.kind[a]].isObject) known.getOrPut(l.kind[a]) { find() } else find()
            })
        }

        /** Maps as many nodes as possible, given what each can be mapped to. */
        private fun mapMost(candidates: Map<Int, IntArray>) {
            val lefts = candidates.keys.toIntArray()
            val position = IntArray(r.size) { -1 }
            val rights = IntArray(r.size)
            var count = 0
            // Candidates that are shared are only translated once
            val translated = java.util.IdentityHashMap<IntArray, IntArray>()
            val neighbours = lefts.map { a ->
                val others = candidates.getValue(a)
                translated.getOrPut(others) { IntArray(others.size) { i ->
                    val b = others[i]
                    if (position[b] == -1) { position[b] = count; rights[count++] = b }
                    position[b]
                } }
            }

            SparseAssignment.maximise(neighbours, count).forEachIndexed { i, b ->
                if (b != -1) map(lefts[i], rights[b])
            }
        }
    }
}
