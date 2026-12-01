package jcinterpret.graph.execution

import jcinterpret.core.memory.heap.StringValue
import jcinterpret.core.memory.stack.*
import jcinterpret.graph.execution.NodeAttributeKeys.CASTTYPE
import jcinterpret.graph.execution.NodeAttributeKeys.CLASS_AGGREGATION
import jcinterpret.graph.execution.NodeAttributeKeys.CLASS_ENTRYPOINT
import jcinterpret.graph.execution.NodeAttributeKeys.CLASS_METHODCALL
import jcinterpret.graph.execution.NodeAttributeKeys.CLASS_OBJECT
import jcinterpret.graph.execution.NodeAttributeKeys.CLASS_OPERATOR
import jcinterpret.graph.execution.NodeAttributeKeys.CLASS_PARAMETER
import jcinterpret.graph.execution.NodeAttributeKeys.CLASS_SCOPE
import jcinterpret.graph.execution.NodeAttributeKeys.CLASS_SUPPLIES
import jcinterpret.graph.execution.NodeAttributeKeys.CLASS_TRANSFORMATION
import jcinterpret.graph.execution.NodeAttributeKeys.CLASS_VALUE
import jcinterpret.graph.execution.NodeAttributeKeys.CONCRETE
import jcinterpret.graph.execution.NodeAttributeKeys.EDGETYPE
import jcinterpret.graph.execution.NodeAttributeKeys.ENTRYPARAMETER
import jcinterpret.graph.execution.NodeAttributeKeys.ENTRYPOINT
import jcinterpret.graph.execution.NodeAttributeKeys.LITERAL
import jcinterpret.graph.execution.NodeAttributeKeys.METHODSIGNATURE
import jcinterpret.graph.execution.NodeAttributeKeys.NODETYPE
import jcinterpret.graph.execution.NodeAttributeKeys.OPERATOR
import jcinterpret.graph.execution.NodeAttributeKeys.REPRESENTING
import jcinterpret.graph.execution.NodeAttributeKeys.STATIC
import jcinterpret.graph.execution.NodeAttributeKeys.STATICFIELD
import jcinterpret.graph.execution.NodeAttributeKeys.STRING
import jcinterpret.graph.execution.NodeAttributeKeys.SYMBOLIC
import jcinterpret.graph.execution.NodeAttributeKeys.SYNTHETIC
import jcinterpret.graph.execution.NodeAttributeKeys.TYPE
import jcinterpret.graph.execution.NodeAttributeKeys.UICLASS
import jcinterpret.graph.execution.NodeAttributeKeys.UILABEL
import jcinterpret.graph.execution.NodeAttributeKeys.VALUE
import jcinterpret.signature.QualifiedMethodSignature
import jcinterpret.signature.TypeSignature
import org.graphstream.graph.Edge
import org.graphstream.graph.Graph
import org.graphstream.graph.Node
import org.graphstream.graph.implementations.MultiGraph

/**
 * A graph as plain arrays. One of GraphStream has several maps for every node, so is only made of those
 * that are written out or analysed further.
 */
class GraphData(val title: String) {

    /** [content] is the operator, signature, type, value or string that the type of node calls for. */
    class NodeData(val id: String?, val number: Int, val type: NodeType?, val content: Any?) {
        var concrete = false
        var symbolic = false
        var literal = false
        var static = false
        var staticField = false
        var synthetic = false
        var entryParameter = false
        var castType: StackType? = null
        var representing: TypeSignature? = null

        val name get() = id ?: number.toString()
    }

    val nodes = ArrayList<NodeData>()

    private var ends = IntArray(64)
    private var numbers = IntArray(32)
    private val types = ArrayList<EdgeType?>()
    private val labels = ArrayList<Any?>()

    val edgeCount get() = types.size
    fun source(edge: Int) = ends[edge * 2]
    fun target(edge: Int) = ends[edge * 2 + 1]
    fun type(edge: Int) = types[edge]

    /** Nodes and edges that nothing else identifies are numbered as they are added. */
    private var next = 0

    fun add(id: String?, type: NodeType?, content: Any?, set: NodeData.() -> Unit = {}): Int {
        nodes.add(NodeData(id, if (id == null) next++ else -1, type, content).apply(set))
        return nodes.size - 1
    }

    /** The label is text, or what makes it once it is needed. */
    fun connect(source: Int, target: Int, type: EdgeType?, label: Any? = null) {
        val edge = types.size
        if (edge == numbers.size) {
            numbers = numbers.copyOf(edge * 2)
            ends = ends.copyOf(edge * 4)
        }
        ends[edge * 2] = source
        ends[edge * 2 + 1] = target
        numbers[edge] = next++
        types.add(type)
        labels.add(label)
    }

    fun toGraph(): Graph {
        val graph = MultiGraph(title)
        val made = nodes.map { data -> graph.addNode<Node>(data.name).also { describe(it, data) } }

        for (e in 0 until edgeCount) {
            val edge = graph.addEdge<Edge>(numbers[e].toString(), made[source(e)], made[target(e)], true)
            val type = types[e] ?: continue
            val label = labels[e]
            val text = if (label is StackValue) "$" + label.label() else label
            edge.setAttribute(UICLASS, when (type) {
                EdgeType.SCOPE -> CLASS_SCOPE
                EdgeType.SUPPLIES -> CLASS_SUPPLIES
                EdgeType.PARAMETER -> CLASS_PARAMETER
                EdgeType.AGGREGATION -> if (label == LENGTH) CLASS_SCOPE else CLASS_AGGREGATION
                EdgeType.TRANSFORMATION -> CLASS_TRANSFORMATION
            })
            if (text != null) edge.setAttribute(UILABEL, if (label is Int) "$$label" else text.toString())
            edge.setAttribute(EDGETYPE, type)
        }
        return graph
    }

    private fun describe(node: Node, data: NodeData) {
        val content = data.content
        when (data.type) {
            NodeType.ENTRYPOINT -> {
                node.setAttribute(ENTRYPOINT, true)
                node.setAttribute(METHODSIGNATURE, content)
                node.setAttribute(UICLASS, CLASS_ENTRYPOINT)
                node.setAttribute(UILABEL, "ENTRY $content")
            }
            NodeType.OBJECT -> {
                node.setAttribute(UICLASS, CLASS_OBJECT)
                node.setAttribute(UILABEL, "${data.name}$content")
                node.setAttribute(TYPE, content)
                data.representing?.let { node.setAttribute(REPRESENTING, it) }
            }
            NodeType.METHODCALL -> {
                node.setAttribute(UICLASS, CLASS_METHODCALL)
                node.setAttribute(UILABEL, (content as QualifiedMethodSignature).methodSignature)
                node.setAttribute(METHODSIGNATURE, content)
            }
            NodeType.OPERATOR -> {
                node.setAttribute(UICLASS, CLASS_OPERATOR)
                node.setAttribute(UILABEL, when (content) {
                    is BinaryOperator -> content.op
                    NotOperator -> "!"
                    ConcatOperator -> "CONCAT"
                    StringifyOperator -> "toString"
                    else -> "(${data.castType?.name})"
                })
                node.setAttribute(OPERATOR, content)
                data.castType?.let { node.setAttribute(CASTTYPE, it) }
            }
            NodeType.VALUE -> {
                node.setAttribute(UICLASS, CLASS_VALUE)
                node.setAttribute(UILABEL, when (content) {
                    is StackValue -> content.label()
                    is StringValue -> content.label()
                    else -> "null"
                })
                if (content is StackValue) node.setAttribute(VALUE, content)
                if (content is StringValue) node.setAttribute(STRING, content)
            }
            null -> {}
        }
        data.type?.let { node.setAttribute(NODETYPE, it) }
        if (data.literal) node.setAttribute(LITERAL, true)
        if (data.concrete) node.setAttribute(CONCRETE, true)
        if (data.symbolic) node.setAttribute(SYMBOLIC, true)
        if (data.static) node.setAttribute(STATIC, true)
        if (data.staticField) node.setAttribute(STATICFIELD, true)
        if (data.synthetic) node.setAttribute(SYNTHETIC, true)
        if (data.entryParameter) node.setAttribute(ENTRYPARAMETER, true)
    }

    companion object {
        const val LENGTH = "length"

        /** What there is to compare about a graph of GraphStream, with nodes in the same order. */
        fun of(graph: Graph): GraphData {
            val data = GraphData(graph.id)
            val index = HashMap<String, Int>()
            for (node in graph.getNodeSet<Node>()) {
                val type = node.getAttribute<NodeType?>(NODETYPE)
                val content: Any? = when (type) {
                    NodeType.OBJECT -> node.getAttribute<Any?>(TYPE)
                    NodeType.OPERATOR -> node.getAttribute<Any?>(OPERATOR)
                    NodeType.ENTRYPOINT, NodeType.METHODCALL -> node.getAttribute<Any?>(METHODSIGNATURE)
                    NodeType.VALUE -> node.getAttribute<Any?>(STRING) ?: node.getAttribute<Any?>(VALUE)
                    null -> null
                }
                index[node.id] = data.add(node.id, type, content) {
                    concrete = node.getAttribute<Boolean?>(CONCRETE) == true
                    symbolic = node.getAttribute<Boolean?>(SYMBOLIC) == true
                    castType = node.getAttribute<StackType?>(CASTTYPE)
                }
            }
            for (edge in graph.getEdgeSet<Edge>())
                data.connect(index.getValue(edge.getSourceNode<Node>().id), index.getValue(edge.getTargetNode<Node>().id), edge.getAttribute<EdgeType?>(EDGETYPE))
            return data
        }
    }
}
