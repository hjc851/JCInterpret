package jcinterpret.graph.execution

import jcinterpret.core.ctx.meta.HeapArea
import jcinterpret.core.memory.heap.*
import jcinterpret.core.memory.stack.*
import jcinterpret.core.trace.ExecutionTrace
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.QualifiedMethodSignature
import java.util.*
import kotlin.collections.HashMap

object ExecutionGraphBuilder {
    fun build(title: String, trace: ExecutionTrace): ExecutionGraph {
        val visitor = Visitor(title, trace.heapArea)
        for (record in trace.records) record.accept(visitor, Unit)
        return ExecutionGraph(visitor.graph, trace.heapArea, trace.records.filterIsInstance<TraceRecord.Assertion>())
    }

    internal class Visitor(title: String, private val heap: HeapArea): TraceRecord.Visitor<Unit>() {
        val graph = GraphData(title)

        //
        //  Nodes
        //

        // Values are told apart by identity, so that equal ones computed separately are separate
        private val values = IdentityHashMap<Any, Int>()
        private val texts = HashMap<String, Int>()
        private val symbols = HashMap<Int, Int>()
        private val objects = HashMap<Int, Int>()
        private var nil = -1
        private var entry = -1

        private fun nodeFor(value: StackValue): Int = when (value) {
            is ConcreteValue<*> -> values.getOrPut(value) { graph.add(null, NodeType.VALUE, value) { literal = true; concrete = true } }
            is SymbolicValue -> symbols.getOrPut(value.symbol) { graph.add("#${value.symbol}", NodeType.VALUE, value) { symbolic = true } }
            is ReferenceValue -> nodeFor(value)
            is ComputedValue -> values.getOrPut(value) { graph.add(null, NodeType.VALUE, value) }
            else -> throw IllegalArgumentException("Unknown StackValue ${value.javaClass}")
        }

        private fun nodeFor(text: StringValue): Int = when (text) {
            is ConcreteStringValue -> texts.getOrPut(text.value) { graph.add(null, NodeType.VALUE, text) { literal = true; concrete = true } }
            is SymbolicStringValue -> symbols.getOrPut(text.value) { graph.add("#${text.value}", NodeType.VALUE, text) { symbolic = true } }
            // Text of a value is not the value itself, which may have a node as well
            is StackValueStringValue -> stringified.getOrPut(text.value) { graph.add(null, NodeType.VALUE, text) { concrete = true } }
            is CompositeStringValue -> values.getOrPut(text) { graph.add(null, NodeType.VALUE, text) { concrete = true } }
            else -> throw IllegalArgumentException("Unknown StringValue ${text.javaClass}")
        }

        private val stringified = IdentityHashMap<StackValue, Int>()

        private fun nodeFor(ref: ReferenceValue): Int {
            if (ref.id == 0) {
                if (nil == -1) nil = graph.add("null", NodeType.VALUE, null) { concrete = true }
                return nil
            }

            return when (val obj = heap.peek(ref)) {
                is BoxedStringObject -> nodeFor(obj.value)
                is BoxedStackValueObject -> {
                    check(obj.value !is ReferenceValue)
                    nodeFor(obj.value)
                }
                is ObjectType -> objects[ref.id] ?: run {
                    val node = graph.add("${ref.id}@", NodeType.OBJECT, obj.type) {
                        if (obj is ConcreteObject || obj is ClassObject) concrete = true else symbolic = true
                        representing = (obj as? ClassObject)?.value
                    }
                    objects[ref.id] = node
                    if (obj is SymbolicArray) graph.connect(nodeFor(obj.length()), node, EdgeType.AGGREGATION, GraphData.LENGTH)
                    node
                }
                else -> throw IllegalArgumentException("Unknown HeapValue ${obj.javaClass}")
            }
        }

        private fun nodeFor(sig: QualifiedMethodSignature) = graph.add(null, NodeType.METHODCALL, sig)
        private fun operator(op: Operator) = graph.add(null, NodeType.OPERATOR, op)

        private fun transformation(from: Int, to: Int) = graph.connect(from, to, EdgeType.TRANSFORMATION)

        //
        //  Entry
        //

        override fun visit(record: TraceRecord.EntryMethod, arg: Unit) {
            entry = graph.add(NodeType.ENTRYPOINT.name, NodeType.ENTRYPOINT, record.sig)
        }

        override fun visit(record: TraceRecord.EntryScope, arg: Unit) = graph.connect(nodeFor(record.ref), entry, EdgeType.SCOPE)

        override fun visit(record: TraceRecord.EntryParameter, arg: Unit) {
            val node = nodeFor(record.ref)
            graph.nodes[node].entryParameter = true
            graph.connect(entry, node, EdgeType.SUPPLIES)
        }

        //
        //  Calls
        //

        override fun visit(record: TraceRecord.StaticLibraryMethodCall, arg: Unit) {
            val method = nodeFor(record.method)
            graph.nodes[method].static = true
            call(method, record.params, record.result)
        }

        override fun visit(record: TraceRecord.InstanceLibraryMethodCall, arg: Unit) {
            val method = nodeFor(record.method)
            graph.connect(nodeFor(record.scope), method, EdgeType.SCOPE)
            call(method, record.params, record.result)
        }

        private fun call(method: Int, params: Array<StackValue>, result: StackValue?) {
            params.forEachIndexed { index, param -> graph.connect(nodeFor(param), method, EdgeType.PARAMETER, index) }
            if (result != null) graph.connect(method, nodeFor(result), EdgeType.SUPPLIES)
        }

        override fun visit(record: TraceRecord.SynthesisedReturnValue, arg: Unit) {
            graph.nodes[nodeFor(record.result)].synthetic = true
        }

        //
        //  Members
        //

        override fun visit(record: TraceRecord.StaticFieldPut, arg: Unit) {
            graph.nodes[nodeFor(record.newValue)].staticField = true
        }

        override fun visit(record: TraceRecord.ObjectFieldPut, arg: Unit) {
            val self = nodeFor(record.ref)
            graph.connect(nodeFor(record.newValue), self, EdgeType.AGGREGATION, record.field)
        }

        override fun visit(record: TraceRecord.ArrayMemberPut, arg: Unit) {
            val self = nodeFor(record.ref)
            graph.connect(nodeFor(record.newValue), self, EdgeType.AGGREGATION, record.index)
        }

        override fun visit(record: TraceRecord.ArrayMemberGet, arg: Unit) {
            val index = nodeFor(record.index)
            transformation(index, nodeFor(record.value))
        }

        override fun visit(record: TraceRecord.DefaultInstanceFieldValue, arg: Unit) {
            val self = nodeFor(record.ref)
            val value = nodeFor(record.value)
            graph.nodes[value].synthetic = true
            graph.connect(value, self, EdgeType.AGGREGATION, record.field)
        }

        override fun visit(record: TraceRecord.DefaultStaticFieldValue, arg: Unit) { }

        //
        //  Transformations
        //

        override fun visit(record: TraceRecord.StackTransformation, arg: Unit) {
            val operator = operator(record.operator)
            val lhs = nodeFor(record.lhs)
            val rhs = nodeFor(record.rhs)
            val result = nodeFor(record.result)
            transformation(lhs, operator)
            transformation(rhs, operator)
            transformation(operator, result)
        }

        override fun visit(record: TraceRecord.NotValueTransformation, arg: Unit) {
            val operator = operator(NotOperator)
            val input = nodeFor(record.input)
            val output = nodeFor(record.output)
            transformation(input, operator)
            transformation(operator, output)
        }

        override fun visit(record: TraceRecord.StackCast, arg: Unit) {
            val lhs = nodeFor(record.lhs)
            val rhs = nodeFor(record.rhs)
            val operator = graph.add(null, NodeType.OPERATOR, CastOperator) { castType = record.rhs.type }
            transformation(lhs, operator)
            transformation(operator, rhs)
        }

        override fun visit(record: TraceRecord.StringConcat, arg: Unit) {
            val operator = operator(ConcatOperator)
            val lhs = nodeFor(record.lhs)
            val rhs = nodeFor(record.rhs)
            val result = nodeFor(record.result)
            transformation(lhs, operator)
            transformation(rhs, operator)
            transformation(operator, result)
        }

        override fun visit(record: TraceRecord.Stringification, arg: Unit) {
            val value = nodeFor(record.value)
            val text = nodeFor(record.result)
            val operator = operator(StringifyOperator)
            transformation(value, operator)
            transformation(operator, text)
        }

        //  What is assumed, and how paths end, is not part of the graph

        override fun visit(record: TraceRecord.Assertion, arg: Unit) { }
        override fun visit(record: TraceRecord.Halt, arg: Unit) { }
        override fun visit(record: TraceRecord.UncaughtException, arg: Unit) { }
    }
}
