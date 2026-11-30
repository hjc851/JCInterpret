package jcinterpret.algorithm

import jcinterpret.algorithm.optimalassignment.OptimalAssignmentAlgorithmFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.random.Random

class OptimalAssignmentTest {

    private fun bestCost(costs: Array<DoubleArray>): Double {
        val transposed = costs.size > costs[0].size
        val matrix = if (!transposed) costs else Array(costs[0].size) { c -> DoubleArray(costs.size) { r -> costs[r][c] } }

        fun search(row: Int, used: Int): Double =
            if (row == matrix.size) 0.0
            else matrix[row].indices.filter { used and (1 shl it) == 0 }
                .minOf { matrix[row][it] + search(row + 1, used or (1 shl it)) }

        return search(0, 0)
    }

    @Test
    fun `matches exhaustive search`() {
        val random = Random(1)
        repeat(300) {
            val costs = Array(random.nextInt(1, 6)) { DoubleArray(0) }
            val columns = random.nextInt(1, 6)
            for (row in costs.indices) costs[row] = DoubleArray(columns) { random.nextDouble() }

            val assignment = OptimalAssignmentAlgorithmFactory.execute(Array(costs.size) { costs[it].copyOf() })
            val chosen = assignment.withIndex().filter { it.value != -1 }

            assertEquals(minOf(costs.size, columns), chosen.size)
            assertEquals(chosen.size, chosen.map { it.value }.toSet().size)
            assertEquals(bestCost(costs), chosen.sumOf { costs[it.index][it.value] }, 1e-9)
        }
    }
}
