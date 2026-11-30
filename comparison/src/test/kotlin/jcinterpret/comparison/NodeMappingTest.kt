package jcinterpret.comparison

import jcinterpret.comparison.iterative.IterativeGraphComparator
import jcinterpret.comparison.iterative.ValueComparator
import jcinterpret.core.memory.heap.CompositeStringValue
import jcinterpret.core.memory.heap.ConcreteStringValue
import jcinterpret.core.memory.heap.SymbolicStringValue
import jcinterpret.core.memory.stack.*
import jcinterpret.graph.execution.EdgeType
import jcinterpret.graph.execution.NodeAttributeKeys.EDGETYPE
import jcinterpret.graph.execution.NodeAttributeKeys.NODETYPE
import jcinterpret.graph.execution.NodeAttributeKeys.OPERATOR
import jcinterpret.graph.execution.NodeAttributeKeys.VALUE
import jcinterpret.graph.execution.NodeType
import org.graphstream.graph.Edge
import org.graphstream.graph.Graph
import org.graphstream.graph.Node
import org.graphstream.graph.implementations.MultiGraph
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import java.time.Duration

/** Which nodes are taken to correspond, where there is more than one that could. */
class NodeMappingTest {

    private class Builder {
        val graph = MultiGraph("g")
        fun operator(id: String, op: Operator = BinaryOperator.ADD) = graph.addNode<Node>(id).apply {
            setAttribute(NODETYPE, NodeType.OPERATOR)
            setAttribute(OPERATOR, op)
        }
        fun value(id: String, value: StackValue) = graph.addNode<Node>(id).apply {
            setAttribute(NODETYPE, NodeType.VALUE)
            setAttribute(VALUE, value)
        }
        fun edge(from: String, to: String) = graph.addEdge<Edge>("$from$to", from, to, true).apply {
            setAttribute(EDGETYPE, EdgeType.TRANSFORMATION)
        }
    }

    private fun graph(build: Builder.() -> Unit): Graph = Builder().apply(build).graph

    private fun mapping(lhs: Graph, rhs: Graph) =
        IterativeGraphComparator.compare(lhs, rhs).nodeMappings.associate { (l, r) -> l.id to r.id }

    @Test
    fun `an edge in the other direction is not a match`() {
        val lhs = graph { operator("op"); value("a", StackInt(1)); edge("a", "op") }
        val rhs = graph {
            operator("leaving"); value("x", StackInt(1)); edge("leaving", "x")
            operator("entering"); value("y", StackInt(1)); edge("y", "entering")
        }
        assertEquals("entering", mapping(lhs, rhs)["op"])
    }

    @Test
    fun `neighbours that differ are not a match`() {
        val lhs = graph { operator("op"); value("a", StackInt(1)); value("b", StackInt(2)); edge("a", "op"); edge("b", "op") }
        val rhs = graph {
            operator("other"); value("x", StackInt(7)); value("y", StackInt(8)); edge("x", "other"); edge("y", "other")
            operator("same"); value("z", StackInt(1)); value("w", StackInt(2)); edge("z", "same"); edge("w", "same")
        }
        assertEquals("same", mapping(lhs, rhs)["op"])
    }

    @Test
    fun `graphs with nothing in common are not similar`() {
        val lhs = graph { operator("op"); value("a", StackInt(1)); edge("a", "op") }
        val rhs = graph { operator("op", BinaryOperator.MUL); value("a", StackInt(7)); edge("op", "a") }
        assertEquals(0.0, IterativeGraphComparator.compare(lhs, rhs).unionSim)
    }

    @Test
    fun `every part of a composite string counts`() {
        fun text(a: String, b: String) = CompositeStringValue(ConcreteStringValue(a), CompositeStringValue(SymbolicStringValue(1), ConcreteStringValue(b)))
        assertTrue(ValueComparator.compare(text("a", "b"), text("a", "b")))
        assertFalse(ValueComparator.compare(text("a", "b"), text("a", "c")))
    }

    @Test
    fun `deep values are compared in reasonable time`() {
        fun value(seed: Int) = (1..60).fold<Int, StackValue>(SymbolicValue(seed, StackType.INT)) { v, _ ->
            BinaryOperationValue(v, v, StackType.INT, BinaryOperator.MUL)
        }
        assertTimeoutPreemptively(Duration.ofSeconds(5)) { assertTrue(ValueComparator.compare(value(1), value(2))) }
    }

    @Test
    fun `large graphs fit in memory`() {
        fun large(n: Int) = graph {
            for (i in 0 until n) { operator("op$i"); value("v$i", StackInt(i)); edge("v$i", "op$i") }
        }
        assertTimeoutPreemptively(Duration.ofSeconds(50)) {
            assertEquals(1.0, IterativeGraphComparator.compare(large(4000), large(4000)).unionSim, 1e-9)
        }
    }

    @Test
    fun `empty graphs can be compared`() {
        IterativeGraphComparator.compare(graph { }, graph { operator("op") })
        IterativeGraphComparator.compare(graph { }, graph { })
    }
}
