package jcinterpret.algorithm.optimalassignment

/**
 * Assigns items to each other where most pairs cannot be, so that a matrix of all of them would be
 * mostly empty. Independent groups of items are solved separately.
 */
object SparseAssignment {

    class Candidate(val left: Int, val right: Int, val cost: Double)

    /** Minimises the cost, where an item that is not assigned costs 1. Costs are from 0 up to 1. */
    fun minimise(candidates: List<Candidate>): List<Candidate> {
        val lefts = candidates.map { it.left }.distinct().toIntArray()
        val rights = candidates.map { it.right }.distinct().toIntArray()
        val costs = candidates.associateBy { it.left to it.right }
        return minimise(lefts, rights) { l, r -> costs[l to r]?.cost ?: 1.0 }
    }

    /** The same, where any pair that costs less than 1 is a candidate. */
    fun minimise(lefts: IntArray, rights: IntArray, cost: (Int, Int) -> Double): List<Candidate> {
        // Costs are not kept while finding the groups, of which each takes less space than all of them
        val parents = IntArray(lefts.size + rights.size) { it }
        fun find(x: Int): Int {
            var node = x
            while (parents[node] != node) {
                parents[node] = parents[parents[node]]
                node = parents[node]
            }
            return node
        }
        for (l in lefts.indices) for (r in rights.indices)
            if (find(l) != find(lefts.size + r) && cost(lefts[l], rights[r]) < 1.0) parents[find(l)] = find(lefts.size + r)

        val columns = rights.indices.groupBy { find(lefts.size + it) }
        return lefts.indices.groupBy { find(it) }.flatMap { (group, rows) -> columns[group]?.let { solve(rows.map { lefts[it] }, it.map { rights[it] }, cost) }.orEmpty() }
    }

    private fun solve(lefts: List<Int>, rights: List<Int>, cost: (Int, Int) -> Double): List<Candidate> {
        val costs = Array(lefts.size) { l -> DoubleArray(rights.size) { r -> cost(lefts[l], rights[r]) } }

        return OptimalAssignmentAlgorithmFactory.execute(costs)
            .withIndex()
            .filter { (l, r) -> r in rights.indices && l in lefts.indices }
            .map { (l, r) -> Candidate(lefts[l], rights[r], cost(lefts[l], rights[r])) }
            .filter { it.cost < 1.0 }
    }

    /** Assigns as many items as possible (Hopcroft and Karp). Returns the right item of each left one, or -1. */
    fun maximise(neighbours: List<IntArray>, rights: Int): IntArray {
        val rightOf = IntArray(neighbours.size) { -1 }
        val leftOf = IntArray(rights) { -1 }
        val distance = IntArray(neighbours.size)

        // Most can be assigned straight away, which leaves less to search for
        for (l in neighbours.indices) for (r in neighbours[l]) if (leftOf[r] == -1) {
            leftOf[r] = l
            rightOf[l] = r
            break
        }

        fun layer(): Boolean {
            val queue = ArrayDeque<Int>()
            for (l in neighbours.indices) {
                distance[l] = if (rightOf[l] == -1) 0.also { queue.addLast(l) } else -1
            }
            var found = false
            while (queue.isNotEmpty()) {
                val l = queue.removeFirst()
                for (r in neighbours[l]) {
                    val next = leftOf[r]
                    if (next == -1) found = true
                    else if (distance[next] == -1) {
                        distance[next] = distance[l] + 1
                        queue.addLast(next)
                    }
                }
            }
            return found
        }

        val position = IntArray(neighbours.size)

        // Follows an alternating path without recursion, as it may be as long as there are items
        fun augment(start: Int): Boolean {
            val path = ArrayDeque<Int>()
            path.addLast(start)
            while (path.isNotEmpty()) {
                val l = path.last()
                if (position[l] >= neighbours[l].size) {
                    path.removeLast()
                    if (path.isNotEmpty()) position[path.last()]++
                    continue
                }
                val next = leftOf[neighbours[l][position[l]]]
                if (next == -1) {
                    for (node in path) {
                        val r = neighbours[node][position[node]]
                        leftOf[r] = node
                        rightOf[node] = r
                    }
                    return true
                }
                if (distance[next] == distance[l] + 1) path.addLast(next) else position[l]++
            }
            return false
        }

        while (layer()) {
            position.fill(0)
            for (l in neighbours.indices) if (rightOf[l] == -1) augment(l)
        }
        return rightOf
    }
}
