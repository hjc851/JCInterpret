package jcinterpret.pidgeon.utils

import jcinterpret.core.memory.heap.CompositeStringValue
import jcinterpret.core.memory.heap.StackValueStringValue
import jcinterpret.core.memory.heap.StringValue
import jcinterpret.core.memory.heap.SymbolicStringValue
import jcinterpret.core.memory.stack.BinaryOperationValue
import jcinterpret.core.memory.stack.CastValue
import jcinterpret.core.memory.stack.NotValue
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.core.memory.stack.SymbolicValue
import jcinterpret.graph.serialization.GraphSerializationAdapter
import jcinterpret.graph.serialization.KeyValuePair
import jcinterpret.graph.serialization.NodeSerializationAdapter
import java.io.Serializable

/**
 * Values share their operands, which JSON has no way to express, so that writing one out in full can
 * take exponential space. How they were computed is in the graph, so little is lost by cutting them off.
 */
object GraphExport {
    private const val DEPTH = 6

    fun limitDepth(graph: GraphSerializationAdapter) = GraphSerializationAdapter(
        graph.id,
        graph.nodes.map { node ->
            NodeSerializationAdapter(node.id, node.attributes.map { KeyValuePair(it.key, limit(it.value)) }.toTypedArray())
        }.toTypedArray(),
        graph.edges,
        graph.attributes
    )

    private fun limit(value: Serializable): Serializable = when (value) {
        is StackValue -> limit(value, DEPTH)
        is StringValue -> limit(value, DEPTH)
        else -> value
    }

    private fun limit(value: StackValue, depth: Int): StackValue = when (value) {
        is BinaryOperationValue ->
            if (depth == 0) SymbolicValue(0, value.type)
            else value.copy(lhs = limit(value.lhs, depth - 1), rhs = limit(value.rhs, depth - 1))
        is NotValue -> if (depth == 0) SymbolicValue(0, value.type) else NotValue(limit(value.value, depth - 1))
        is CastValue -> if (depth == 0) SymbolicValue(0, value.type) else value.copy(value = limit(value.value, depth - 1))
        else -> value
    }

    private fun limit(value: StringValue, depth: Int): StringValue = when (value) {
        is CompositeStringValue ->
            if (depth == 0) SymbolicStringValue(0)
            else CompositeStringValue(limit(value.lhs, depth - 1), limit(value.rhs, depth - 1))
        is StackValueStringValue -> StackValueStringValue(limit(value.value, depth))
        else -> value
    }
}
