package jcinterpret.comparison

import jcinterpret.comparison.iterative.IterativeGraphComparator
import jcinterpret.graph.execution.ExecutionGraphBuilder
import jcinterpret.testkit.InterpreterHarness
import jcinterpret.testkit.Phase
import jcinterpret.testkit.dynamicTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.TestFactory

class IterativeGraphComparatorTest {

    private fun graph(body: String) = ExecutionGraphBuilder.build(
        "g", InterpreterHarness.run("T", "public class T { static int r; public static void main(int n) { $body } }").first()
    ).graph

    private val programs = mapOf(
        "arithmetic" to "r = n * 2 + 1;",
        "library calls" to "System.out.println(n); System.out.println(n + 1);",
        "objects" to "java.util.List<Integer> l = new java.util.ArrayList<>(); l.add(n); r = l.size();",
        "arrays" to "int[] x = {1, 2, 3}; x[0] = n; r = x[0] - x[1];"
    )

    private fun similarity(lhs: String, rhs: String) = IterativeGraphComparator.compare(graph(lhs), graph(rhs)).unionSim

    @TestFactory
    fun `a graph is identical to itself`() = programs.map { (name, body) ->
        dynamicTest(name) { assertEquals(1.0, similarity(body, body), 1e-9) }
    }

    @TestFactory
    fun `similarity is symmetric`() = programs.keys.flatMap { l -> programs.keys.filter { it > l }.map { r ->
        dynamicTest("$l and $r") {
            assertEquals(similarity(programs[l]!!, programs[r]!!), similarity(programs[r]!!, programs[l]!!), 1e-9)
        }
    } }

    @TestFactory
    fun `similarity is bounded`() = programs.keys.flatMap { l -> programs.keys.map { r ->
        dynamicTest("$l and $r") { assertTrue(similarity(programs[l]!!, programs[r]!!) in 0.0..1.0) }
    } }
}
