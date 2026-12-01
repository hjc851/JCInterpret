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
        val l = PreparedGraph(lhs, kinds)
        val r = PreparedGraph(rhs, kinds)
        return Result(similarity(l, r), overlap(l, r) / l.size.coerceAtLeast(1), overlap(l, r) / r.size.coerceAtLeast(1)) {
            val lnodes = lhs.getNodeSet<Node>().toList()
            val rnodes = rhs.getNodeSet<Node>().toList()
            Mapper(l, r).map().map { (a, b) -> lnodes[a] to rnodes[b] }
        }
    }

    /**
     * The similarity of graphs that were prepared with the same [Kinds], from 0 to 1. It is how much there is
     * in both of them: of nodes, and of nodes along with their neighbours. The latter is where the structure
     * of a graph comes in, and the former gives credit to what is the same in different surroundings.
     */
    fun similarity(lhs: PreparedGraph, rhs: PreparedGraph): Double =
        if (lhs.size + rhs.size == 0) 1.0 else 2 * overlap(lhs, rhs) / (lhs.size + rhs.size)

    fun isSimilar(lhs: PreparedGraph, rhs: PreparedGraph, threshold: Double): Boolean {
        // As much as there can be, if all of the smaller is in the larger
        if (2.0 * minOf(lhs.size, rhs.size) < threshold * (lhs.size + rhs.size)) return false
        return similarity(lhs, rhs) >= threshold
    }

    private fun overlap(lhs: PreparedGraph, rhs: PreparedGraph): Double =
        (common(lhs.kinds, rhs.kinds) + common(lhs.neighbourhoods, rhs.neighbourhoods)) / 2.0

    /** How many elements lists that are in order have in common. */
    private fun common(l: IntArray, r: IntArray): Int {
        var i = 0
        var k = 0
        var count = 0
        while (i < l.size && k < r.size) {
            if (l[i] == r[k]) { count++; i++; k++ }
            else if (l[i] < r[k]) i++
            else k++
        }
        return count
    }

    /** [lrSim] is how much of the left is in the right, and [rlSim] the other way around. */
    class Result (val unionSim: Double, val lrSim: Double, val rlSim: Double, mapping: () -> List<Pair<Node, Node>>) {
        val lDisjoint get() = 1 - lrSim
        val rDisjoint get() = 1 - rlSim

        /** Which nodes correspond. Takes longer than everything else, so is only found if asked for. */
        val nodeMappings: List<Pair<Node, Node>> by lazy(mapping)
    }

    /** How many pairs of operations there can be for them to be assigned optimally, the time for which grows with the cube of it. */
    internal var exactLimit = 250_000L

    private const val MAX_SHARED = 6

    private class Mapper(private val l: PreparedGraph, private val r: PreparedGraph) {
        private val lMapped = BitSet(l.size)
        private val rMapped = BitSet(r.size)
        private val mappings = mutableListOf<Long>()
        private var lastMapped = mutableListOf<Long>()

        fun map(): List<Pair<Int, Int>> {
            // Start from operations, by how much of what surrounds them is alike
            mapIdentical()
            mapOperations()
            spread()
            // Pair up what is left without regard to its surroundings, and continue from there
            mapRemaining()
            spread()
            return mappings.map { left(it) to right(it) }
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

        private fun matches(a: Int, b: Int) = l.kind[a] == r.kind[b]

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
                if (group.size.toLong() * candidates.size <= exactLimit)
                    SparseAssignment.minimise(group.toIntArray(), candidates.toIntArray()) { a, b -> 1.0 - similarity(a, b) }.forEach { map(it.left, it.right) }
                else mapBySharedEdges(group, candidates)
            }
        }

        /**
         * Pairs operations that have the most edges in common first, which is nearly as good as an optimal
         * assignment, but for which there need not be time and space for every pair of them.
         */
        private fun mapBySharedEdges(lefts: List<Int>, rights: List<Int>) {
            val most = lefts.maxOf { l.start[it + 1] - l.start[it] }.coerceAtMost(MAX_SHARED)
            for (shared in most downTo 1) {
                val waiting = HashMap<Key, kotlin.collections.ArrayDeque<Int>>()
                for (b in rights) if (!rMapped[b]) subsets(r, b, shared) { key -> waiting.getOrPut(key) { kotlin.collections.ArrayDeque() }.addLast(b); true }

                for (a in lefts) if (!lMapped[a]) subsets(l, a, shared) { key ->
                    val queue = waiting[key]
                    // An operation waits for all of the edges that it could share
                    while (queue != null && queue.isNotEmpty() && rMapped[queue.first()]) queue.removeFirst()
                    val b = queue?.removeFirstOrNull()
                    if (b != null) map(a, b)
                    b == null
                }
            }
        }

        private class Key(private val edges: LongArray) {
            private val hash = edges.contentHashCode()
            override fun hashCode() = hash
            override fun equals(other: Any?) = other is Key && edges.contentEquals(other.edges)
        }

        /** The ways to choose [count] edges of an operation, until [action] says to stop. Of many edges, only neighbouring ones are chosen. */
        private fun subsets(graph: PreparedGraph, node: Int, count: Int, action: (Key) -> Boolean) {
            val start = graph.start[node]
            val size = graph.start[node + 1] - start
            if (size < count) return
            if (size > MAX_SHARED) {
                for (i in 0..size - count) if (!action(Key(LongArray(count) { graph.around[start + i + it] }))) return
                return
            }
            for (set in 0 until (1 shl size)) if (Integer.bitCount(set) == count) {
                val chosen = LongArray(count)
                var k = 0
                for (i in 0 until size) if (set shr i and 1 == 1) chosen[k++] = graph.around[start + i]
                if (!action(Key(chosen))) return
            }
        }

        /** The proportion of the edges of two nodes that lead, in the same direction, to nodes that match. */
        private fun similarity(a: Int, b: Int): Double {
            val most = max(l.start[a + 1] - l.start[a], r.start[b + 1] - r.start[b])
            if (most == 0) return 1.0

            var i = l.start[a]
            var k = r.start[b]
            var matched = 0
            while (i < l.start[a + 1] && k < r.start[b + 1]) {
                val order = l.around[i].compareTo(r.around[k])
                if (order == 0) matched++
                if (order <= 0) i++
                if (order >= 0) k++
            }
            return matched.toDouble() / most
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
                        if (lMapped[l.opposite[e]]) continue
                        for (o in r.start[b] until r.start[b + 1])
                            if (l.edge[e] == r.edge[o] && !rMapped[r.opposite[o]] && matches(l.opposite[e], r.opposite[o]))
                                found.add(pair(l.opposite[e], r.opposite[o]))
                    }
                }
                mapMost(found.groupBy({ left(it) }, { right(it) }).mapValues { it.value.toIntArray() })
            }
        }

        private fun mapRemaining() {
            val remaining = HashMap<Int, kotlin.collections.ArrayDeque<Int>>()
            for (b in 0 until r.size) if (!rMapped[b]) remaining.getOrPut(r.kind[b]) { kotlin.collections.ArrayDeque() }.addLast(b)
            for (a in 0 until l.size) if (!lMapped[a]) remaining[l.kind[a]]?.removeFirstOrNull()?.let { map(a, it) }
        }

        /** Maps as many nodes as possible, given what each can be mapped to. */
        private fun mapMost(candidates: Map<Int, IntArray>) {
            val lefts = candidates.keys.toIntArray()
            val position = IntArray(r.size) { -1 }
            val rights = IntArray(r.size)
            var count = 0
            val neighbours = lefts.map { a ->
                val others = candidates.getValue(a)
                IntArray(others.size) { i ->
                    val b = others[i]
                    if (position[b] == -1) { position[b] = count; rights[count++] = b }
                    position[b]
                }
            }

            SparseAssignment.maximise(neighbours, count).forEachIndexed { i, b ->
                if (b != -1) map(lefts[i], rights[b])
            }
        }
    }
}
