package jcinterpret.comparison.iterative

import jcinterpret.core.memory.heap.*
import jcinterpret.core.memory.stack.*
import jcinterpret.graph.*
import jcinterpret.graph.execution.EdgeType
import jcinterpret.graph.execution.NodeAttributeKeys.EDGETYPE
import jcinterpret.graph.execution.NodeAttributeKeys.METHODSIGNATURE
import jcinterpret.graph.execution.NodeAttributeKeys.OPERATOR
import jcinterpret.graph.execution.NodeAttributeKeys.STRING
import jcinterpret.graph.execution.NodeAttributeKeys.TYPE
import jcinterpret.graph.execution.NodeAttributeKeys.VALUE
import jcinterpret.comparison.iterative.Kind.Category
import jcinterpret.signature.QualifiedMethodSignature
import jcinterpret.signature.TypeSignature
import org.graphstream.graph.Edge
import org.graphstream.graph.Graph
import org.graphstream.graph.Node
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** What a node is like, as far as others can match it. */
@Suppress("UNCHECKED_CAST")
internal class Kind(val category: Category, val content: Any?) {
    enum class Category { ENTRY, OPERATOR, CALL, CONCRETE_OBJECT, SYMBOLIC_OBJECT, STRING, VALUE, COMPOSITION, OTHER }

    fun matches(other: Kind): Boolean = if (category != other.category) isTextAndNull(this, other) || isTextAndNull(other, this) else when (category) {
        Category.ENTRY -> true
        Category.OPERATOR -> content == other.content
        Category.CALL -> ElementMatcher.matchCalls(content as QualifiedMethodSignature, other.content as QualifiedMethodSignature)
        Category.CONCRETE_OBJECT, Category.SYMBOLIC_OBJECT -> ElementMatcher.compareTypes(content as TypeSignature, other.content as TypeSignature)
        Category.STRING -> ValueComparator.compare(content as StringValue, other.content as StringValue)
        Category.VALUE -> ValueComparator.compare(content as StackValue, other.content as StackValue)
        Category.COMPOSITION -> ElementMatcher.compareComposition(content as Pair<Int, Set<TypeSignature?>>, other.content as Pair<Int, Set<TypeSignature?>>)
        Category.OTHER -> false
    }

    // As `ElementMatcher` does, for which text has no value other than null
    private fun isTextAndNull(text: Kind, other: Kind) = text.category == Category.STRING && other.category == Category.VALUE && other.content is StackNil

    val isObject get() = category == Category.CONCRETE_OBJECT || category == Category.SYMBOLIC_OBJECT
}

/** Numbers the kinds of node there are, so that nodes of the same kind always match. Can be shared by many graphs. */
class Kinds {
    private val ids = ConcurrentHashMap<Any, Int>()
    private val next = AtomicInteger()
    private val kinds = ConcurrentHashMap<Int, Kind>()

    fun of(key: Any): Int = ids.computeIfAbsent(key) { next.getAndIncrement() }

    internal fun of(key: Any, kind: Kind): Int = of(key).also { kinds.putIfAbsent(it, kind) }
    internal operator fun get(id: Int): Kind = kinds.getValue(id)

    /** Kinds of values by identity, as values share operands. Not shared, so needs no locking. */
    inner class Values {
        private val known = IdentityHashMap<Any, Int>()

        // Operands come first, without recursion as values can be very deep
        fun of(value: Any): Int {
            known[value]?.let { return it }
            val pending = ArrayDeque<Any>()
            pending.push(value)
            while (pending.isNotEmpty()) {
                val current = pending.peek()
                val missing = operands(current).filter { it !in known }
                if (missing.isEmpty()) { known[current] = this@Kinds.of(key(current)); pending.pop() }
                else missing.forEach { pending.push(it) }
            }
            return known.getValue(value)
        }

        private fun operands(value: Any): List<Any> = when (value) {
            is BinaryOperationValue -> listOf(value.lhs, value.rhs)
            is NotValue -> listOf(value.value)
            is CastValue -> listOf(value.value)
            is CompositeStringValue -> listOf(value.lhs, value.rhs)
            is StackValueStringValue -> listOf(value.value)
            else -> emptyList()
        }

        private fun key(value: Any): Any {
            val operands = operands(value).map { known.getValue(it) }
            return when (value) {
                // The comparison of values has operands match either way around
                is BinaryOperationValue -> listOf(value.operator, operands.sorted())
                is NotValue -> listOf("not", operands)
                is CastValue -> listOf("cast", operands)
                is CompositeStringValue -> listOf("concat", operands)
                is StackValueStringValue -> listOf("text", operands)
                is SymbolicValue -> listOf("symbol", value.type)
                is SymbolicStringValue -> "symbolic string"
                is ConcreteStringValue -> listOf("string", value.value)
                is StackReference -> listOf("reference", value.id)
                is ConcreteValue<*> -> listOf(value.type, value.value)
                else -> value.javaClass
            }
        }
    }
}

/** A graph in a form that is small and quick to compare, with as many others as there are. Does not refer to the graph. */
class PreparedGraph(graph: Graph, internal val kinds: Kinds) {
    val size = graph.nodeCount

    /** Nodes of the same kind match. Those of different kinds may as well. */
    val kind = IntArray(size)
    /** What an operation does, by which those that can correspond are found, or -1 for data. */
    val operation = IntArray(size) { -1 }

    // The edges of a node are those from its start, up to the start of the next node
    val start = IntArray(size + 1)
    val opposite: IntArray
    /** The type and direction of an edge. Those that match are the same, and -1 matches nothing. */
    val edge: IntArray

    /** What an object is made of, or -1 if nothing. Objects of different types can match by this. */
    val composition = IntArray(size) { -1 }

    /** The kinds of edges and neighbours of an operation, by which operations in the same situation are found. */
    val situation = IntArray(size) { -1 }

    init {
        val nodes = graph.getNodeSet<Node>().toTypedArray()
        val index = HashMap<String, Int>(size * 2)
        nodes.forEachIndexed { i, node -> index[node.id] = i }

        val values = kinds.Values()
        for (i in nodes.indices) {
            kind[i] = kindOf(nodes[i], values)
            if (kinds[kind[i]].isObject) ElementMatcher.composition(nodes[i])?.let { composition[i] = kinds.of(it, Kind(Category.COMPOSITION, it)) }
            if (nodes[i].isOperator()) operation[i] = kinds.of(listOf("operation", nodes[i].getAttribute<Any>(OPERATOR)))
            else if (nodes[i].isMethodCall()) operation[i] = kinds.of(listOf("call", nodes[i].getAttribute<Any>(METHODSIGNATURE).toString()))
        }

        for (i in nodes.indices) start[i + 1] = start[i] + nodes[i].degree
        // A loop counts twice towards the degree of a node, and is one edge
        val to = IntArray(start[size])
        val code = IntArray(start[size])
        var at = 0
        for (i in nodes.indices) {
            start[i] = at
            for (e in nodes[i].getEdgeSet<Edge>()) {
                to[at] = index.getValue(e.getOpposite<Node>(nodes[i]).id)
                code[at++] = edgeCode(e, nodes[i])
            }
        }
        start[size] = at
        opposite = if (at == to.size) to else to.copyOf(at)
        edge = if (at == code.size) code else code.copyOf(at)

        for (i in nodes.indices) if (operation[i] != -1) {
            val around = LongArray(start[i + 1] - start[i]) { k ->
                (edge[start[i] + k].toLong() shl 32) or (kind[opposite[start[i] + k]].toLong() and 0xffffffffL)
            }
            around.sort()
            situation[i] = kinds.of(Situation(operation[i], around))
        }
    }

    private class Situation(val operation: Int, val around: LongArray) {
        private val hash = operation * 31 + around.contentHashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is Situation && operation == other.operation && around.contentEquals(other.around)
    }

    private fun edgeCode(e: Edge, node: Node): Int {
        val type = e.getAttribute<EdgeType?>(EDGETYPE) ?: return -1
        // The scope of a call can be a parameter of another
        val group = if (type == EdgeType.PARAMETER) EdgeType.SCOPE else type
        return group.ordinal * 2 + if (e.getSourceNode<Node>() === node) 1 else 0
    }

    private fun kindOf(node: Node, values: Kinds.Values): Int = when {
        node.isOperator() -> node.getAttribute<Any>(OPERATOR).let { kinds.of(listOf("operator", it), Kind(Category.OPERATOR, it)) }
        node.isMethodCall() -> node.getAttribute<QualifiedMethodSignature>(METHODSIGNATURE).let { kinds.of(listOf("method", it.toString()), Kind(Category.CALL, it)) }
        node.isEntryPoint() -> kinds.of("entry", Kind(Category.ENTRY, null))
        node.isObject() && (node.isConcrete() || node.isSymbolic()) -> node.getAttribute<TypeSignature>(TYPE).let {
            kinds.of(listOf("object", node.isConcrete(), it.toString()), Kind(if (node.isConcrete()) Category.CONCRETE_OBJECT else Category.SYMBOLIC_OBJECT, it))
        }
        node.isValue() -> {
            val text = node.getAttribute<Any?>(STRING)
            val value = text ?: node.getAttribute<Any?>(VALUE) ?: StackNil
            kinds.of(listOf("value", values.of(value)), Kind(if (text != null) Category.STRING else Category.VALUE, value))
        }
        // Matches nothing, so is only like itself
        else -> kinds.of(Any(), Kind(Category.OTHER, null))
    }
}
