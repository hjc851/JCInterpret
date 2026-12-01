package jcinterpret.algorithm

import jcinterpret.algorithm.optimalassignment.SparseAssignment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.random.Random

/** Compared with trying every assignment, which is only possible for few items. */
class SparseAssignmentTest {

    private fun best(costs: Array<DoubleArray>, l: Int = 0, used: Int = 0): Double {
        if (l == costs.size) return 0.0
        var best = 1.0 + best(costs, l + 1, used)
        for (r in costs[l].indices) if (used shr r and 1 == 0 && costs[l][r] < 1.0) best = minOf(best, costs[l][r] + best(costs, l + 1, used or (1 shl r)))
        return best
    }

    @Test
    fun `the cost is the least there is`() = repeat(2000) { seed ->
        val random = Random(seed)
        val rights = random.nextInt(1, 7)
        val costs = Array(random.nextInt(1, 7)) { DoubleArray(rights) { if (random.nextInt(3) == 0) random.nextInt(0, 8) / 8.0 else 1.0 } }

        // Items are not numbered from zero
        val found = SparseAssignment.minimise(IntArray(costs.size) { it + 10 }, IntArray(rights) { it + 5 }) { l, r -> costs[l - 10][r - 5] }
        assertEquals(found.size, found.map { it.left }.distinct().size)
        assertEquals(found.size, found.map { it.right }.distinct().size)
        for (c in found) assertEquals(costs[c.left - 10][c.right - 5], c.cost)
        assertEquals(best(costs), found.sumOf { it.cost } + (costs.size - found.size), 1e-9, "seed $seed")
    }

    @Test
    fun `as many as possible are assigned`() = repeat(2000) { seed ->
        val random = Random(seed)
        val rights = random.nextInt(1, 7)
        val neighbours = List(random.nextInt(1, 7)) { (0 until rights).filter { random.nextInt(3) == 0 }.toIntArray() }
        val costs = Array(neighbours.size) { l -> DoubleArray(rights) { if (it in neighbours[l]) 0.0 else 1.0 } }

        val result = SparseAssignment.maximise(neighbours, rights)
        val assigned = result.withIndex().filter { it.value != -1 }
        assertEquals(assigned.size, assigned.map { it.value }.distinct().size)
        assertEquals(true, assigned.all { (l, r) -> r in neighbours[l] })
        assertEquals(neighbours.size - best(costs), assigned.size.toDouble(), "seed $seed")
    }
}
