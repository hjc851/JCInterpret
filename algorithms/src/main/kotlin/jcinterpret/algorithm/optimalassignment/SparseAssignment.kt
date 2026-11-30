package jcinterpret.algorithm.optimalassignment

/**
 * Assigns items to each other where most pairs cannot be, so that a matrix of all of them would be
 * mostly empty. Independent groups of items are solved separately.
 */
object SparseAssignment {

    class Candidate(val left: Int, val right: Int, val cost: Double)

    /** Minimises the cost, where an item that is not assigned costs 1. Costs are from 0 up to 1. */
    fun minimise(candidates: List<Candidate>): List<Candidate> {
        val parents = HashMap<Int, Int>()
        fun find(x: Int): Int {
            var root = x
            while (parents.getOrPut(root) { root } != root) root = parents.getValue(root)
            var node = x
            while (node != root) node = parents.put(node, root)!!
            return root
        }

        // Right items are told apart from left ones by being negative
        for (candidate in candidates) parents[find(candidate.left)] = find(-1 - candidate.right)

        return candidates.groupBy { find(it.left) }.values.flatMap { solve(it) }
    }

    private fun solve(group: List<Candidate>): List<Candidate> {
        if (group.size == 1) return group

        val lefts = group.map { it.left }.distinct()
        val rights = group.map { it.right }.distinct()
        val row = lefts.withIndex().associate { it.value to it.index }
        val column = rights.withIndex().associate { it.value to it.index }

        val costs = Array(lefts.size) { DoubleArray(rights.size) { 1.0 } }
        val byPosition = HashMap<Pair<Int, Int>, Candidate>()
        for (candidate in group) {
            val position = row.getValue(candidate.left) to column.getValue(candidate.right)
            costs[position.first][position.second] = candidate.cost
            byPosition[position] = candidate
        }

        return OptimalAssignmentAlgorithmFactory.execute(costs)
            .withIndex()
            .mapNotNull { (l, r) -> byPosition[l to r] }
    }

    /** Assigns as many items as possible (Hopcroft and Karp). Returns the right item of each left one, or -1. */
    fun maximise(neighbours: List<IntArray>, rights: Int): IntArray {
        val rightOf = IntArray(neighbours.size) { -1 }
        val leftOf = IntArray(rights) { -1 }
        val distance = IntArray(neighbours.size)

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
