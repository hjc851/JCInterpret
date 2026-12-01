package jcinterpret.comparison

import jcinterpret.comparison.iterative.IterativeGraphComparator
import jcinterpret.comparison.iterative.Kinds
import jcinterpret.comparison.iterative.PreparedGraph
import jcinterpret.core.memory.heap.*
import jcinterpret.core.memory.stack.*
import jcinterpret.graph.execution.EdgeType
import jcinterpret.graph.execution.NodeAttributeKeys.CONCRETE
import jcinterpret.graph.execution.NodeAttributeKeys.EDGETYPE
import jcinterpret.graph.execution.NodeAttributeKeys.METHODSIGNATURE
import jcinterpret.graph.execution.NodeAttributeKeys.NODETYPE
import jcinterpret.graph.execution.NodeAttributeKeys.OPERATOR
import jcinterpret.graph.execution.NodeAttributeKeys.STRING
import jcinterpret.graph.execution.NodeAttributeKeys.SYMBOLIC
import jcinterpret.graph.execution.NodeAttributeKeys.TYPE
import jcinterpret.graph.execution.NodeAttributeKeys.VALUE
import jcinterpret.graph.execution.NodeType
import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.SignatureParser
import org.graphstream.graph.Edge
import org.graphstream.graph.Node
import org.graphstream.graph.implementations.MultiGraph
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.random.Random

class PreparedGraphTest {

    private val types = listOf("A", "B", "C").map { ClassTypeSignature(it) }
    private val x = SymbolicValue(1, StackType.INT)
    private val y = SymbolicValue(2, StackType.LONG)
    private val contents: List<Node.() -> Unit> = listOf<Node.() -> Unit>(
        { setAttribute(NODETYPE, NodeType.ENTRYPOINT) },
        { setAttribute(NODETYPE, NodeType.VALUE); setAttribute(CONCRETE, true) }
    ) + types.flatMap { type -> listOf(CONCRETE, SYMBOLIC).map<String, Node.() -> Unit> { { setAttribute(NODETYPE, NodeType.OBJECT); setAttribute(TYPE, type); setAttribute(it, true) } } } +
        listOf(BinaryOperator.ADD, BinaryOperator.SUB, NotOperator, ConcatOperator).map<Any, Node.() -> Unit> { { setAttribute(NODETYPE, NodeType.OPERATOR); setAttribute(OPERATOR, it) } } +
        listOf("LA;get()I", "LA;getAll()V", "LB;set(I)V", "LB;get(I)I", "LC;put()J").map<String, Node.() -> Unit> { { setAttribute(NODETYPE, NodeType.METHODCALL); setAttribute(METHODSIGNATURE, SignatureParser(it).parseQualifiedMethodSignature()) } } +
        listOf(StackInt(5), StackInt(0), StackLong(5), StackDouble(5.5), StackDouble(Double.NaN), StackBoolean(true), StackInt(1), StackChar('a'), x, y, StackNil, NotValue(x), CastValue(x, StackType.LONG),
            BinaryOperationValue(x, y, StackType.INT, BinaryOperator.ADD), BinaryOperationValue(y, x, StackType.INT, BinaryOperator.ADD), BinaryOperationValue(x, StackInt(5), StackType.INT, BinaryOperator.ADD),
            BinaryOperationValue(x, x, StackType.INT, BinaryOperator.SUB)).map<StackValue, Node.() -> Unit> { { setAttribute(NODETYPE, NodeType.VALUE); setAttribute(VALUE, it) } } +
        listOf(ConcreteStringValue("a"), ConcreteStringValue("b"), SymbolicStringValue(1), SymbolicStringValue(2), StackValueStringValue(x), StackValueStringValue(StackInt(5)),
            CompositeStringValue(ConcreteStringValue("a"), SymbolicStringValue(3))).map<StringValue, Node.() -> Unit> { { setAttribute(NODETYPE, NodeType.VALUE); setAttribute(STRING, it) } }

    private fun random(seed: Int): MultiGraph {
        val random = Random(seed)
        val graph = MultiGraph("g$seed")
        val size = random.nextInt(4, 60)
        for (i in 0 until size) graph.addNode<Node>("$i").(contents[random.nextInt(contents.size)])()
        repeat(random.nextInt(size * 2)) { i ->
            graph.addEdge<Edge>("e$i", "${random.nextInt(size)}", "${random.nextInt(size)}", true).setAttribute(EDGETYPE, EdgeType.entries[random.nextInt(EdgeType.entries.size)])
        }
        return graph
    }

    private fun single(content: Node.() -> Unit) = MultiGraph("g").also { it.addNode<Node>("n").content() }
    private fun value(v: StackValue): Node.() -> Unit = { setAttribute(NODETYPE, NodeType.VALUE); setAttribute(VALUE, v) }
    private fun text(v: StringValue): Node.() -> Unit = { setAttribute(NODETYPE, NodeType.VALUE); setAttribute(STRING, v) }
    private fun call(sig: String): Node.() -> Unit = { setAttribute(NODETYPE, NodeType.METHODCALL); setAttribute(METHODSIGNATURE, SignatureParser(sig).parseQualifiedMethodSignature()) }
    private fun operator(op: Operator): Node.() -> Unit = { setAttribute(NODETYPE, NodeType.OPERATOR); setAttribute(OPERATOR, op) }
    private val nil: Node.() -> Unit = { setAttribute(NODETYPE, NodeType.VALUE); setAttribute(CONCRETE, true) }
    private fun op(l: StackValue, r: StackValue, o: BinaryOperator) = BinaryOperationValue(l, r, StackType.INT, o)
    private fun string(vararg parts: String) = parts.map<String, StringValue> { ConcreteStringValue(it) }.reduce { l, r -> CompositeStringValue(l, r) }

    private fun match(l: Node.() -> Unit, r: Node.() -> Unit) = IterativeGraphComparator.compare(single(l), single(r)).nodeMappings.size == 1

    @Test
    fun `nodes that match`() {
        val same = listOf(
            value(StackInt(5)) to value(StackLong(5)), value(StackInt(5)) to value(StackDouble(5.0)), value(StackChar('a')) to value(StackInt(97)),
            value(StackDouble(0.0)) to value(StackDouble(-0.0)), value(StackDouble(Double.NaN)) to value(StackDouble(Double.NaN)),
            value(StackLong(Long.MAX_VALUE)) to value(StackLong(Long.MAX_VALUE)), value(StackDouble(0.5)) to value(StackFloat(0.5f)),
            value(x) to value(SymbolicValue(9, StackType.INT)), nil to nil, nil to value(StackNil),
            value(op(x, StackInt(1), BinaryOperator.ADD)) to value(op(StackInt(1), x, BinaryOperator.ADD)),
            value(op(x, StackInt(1), BinaryOperator.LESS)) to value(op(StackInt(1), x, BinaryOperator.GREATER)),
            value(op(x, StackInt(1), BinaryOperator.LESSEQUALS)) to value(op(StackInt(1), x, BinaryOperator.GREATEREQUALS)),
            value(op(x, StackInt(2), BinaryOperator.SUB)) to value(op(x, StackInt(2), BinaryOperator.SUB)),
            text(string("a", "b", "c")) to text(CompositeStringValue(ConcreteStringValue("a"), string("b", "c"))),
            text(SymbolicStringValue(1)) to text(SymbolicStringValue(2)),
            call("Ljava/util/List;add(Ljava/lang/Object;)Z") to call("Ljava/util/ArrayList;add(Ljava/lang/Object;)Z"),
            call("LA;m(I)V") to call("LA;m(J)I"),
            operator(BinaryOperator.LESS) to operator(BinaryOperator.GREATER)
        )
        same.forEachIndexed { i, (l, r) ->
            assertEquals(true, match(l, r), "$i")
            assertEquals(true, match(r, l), "$i, the other way around")
        }
    }

    @Test
    fun `nodes that do not match`() {
        val different = listOf(
            value(StackDouble(5.2)) to value(StackDouble(5.9)), value(StackInt(5)) to value(StackDouble(5.5)), value(StackInt(1)) to value(StackBoolean(true)),
            value(StackLong(Long.MAX_VALUE)) to value(StackLong(Long.MAX_VALUE - 1)), value(StackInt(0)) to value(StackDouble(Double.NaN)),
            value(x) to value(y), value(x) to value(StackInt(1)), value(StackInt(0)) to nil,
            text(ConcreteStringValue("a")) to nil, text(SymbolicStringValue(1)) to value(StackNil), text(ConcreteStringValue("5")) to value(StackInt(5)),
            value(op(x, StackInt(1), BinaryOperator.SUB)) to value(op(StackInt(1), x, BinaryOperator.SUB)),
            value(op(x, StackInt(1), BinaryOperator.LESS)) to value(op(StackInt(1), x, BinaryOperator.LESS)),
            value(op(x, StackInt(1), BinaryOperator.LESS)) to value(op(x, StackInt(1), BinaryOperator.GREATER)),
            value(op(x, x, BinaryOperator.DIV)) to value(op(x, x, BinaryOperator.MOD)),
            value(CastValue(x, StackType.LONG)) to value(CastValue(x, StackType.BYTE)), value(NotValue(x)) to value(x),
            text(string("a", "b", "c")) to text(string("a", "c", "b")), text(string("a", "a")) to text(string("a", "a", "a")),
            text(StackValueStringValue(x)) to text(StackValueStringValue(y)),
            call("LA;get()I") to call("LA;getAll()I"), call("LA;one()I") to call("LB;two()I"), call("LA;m(I)V") to call("LA;m(II)V"),
            call("LA;<init>()V") to call("LB;<init>()V"),
            operator(BinaryOperator.ADD) to operator(BinaryOperator.SUB), operator(BinaryOperator.LESS) to operator(BinaryOperator.LESSEQUALS),
            operator(NotOperator) to operator(ConcatOperator)
        )
        different.forEachIndexed { i, (l, r) ->
            assertEquals(false, match(l, r), "$i")
            assertEquals(false, match(r, l), "$i, the other way around")
        }
    }

    /** Text that only differs in how often a part of it is repeated, which a weak hash would not tell apart. */
    @Test
    fun `long texts are told apart`() {
        fun doubled(seed: String, other: String, times: Int) = (1..times).fold<Int, Pair<StringValue, StringValue>>(ConcreteStringValue(seed) to ConcreteStringValue(other)) { (a, b), _ ->
            CompositeStringValue(a, b) to CompositeStringValue(b, a)
        }
        for (times in 1..40) assertEquals(false, doubled("a", "b", times).let { (l, r) -> match(text(l), text(r)) }, "$times")
    }

    @Test
    fun `matching is an equivalence`() {
        val matches = List(contents.size) { a -> BooleanArray(contents.size) { b -> match(contents[a], contents[b]) } }
        for (a in contents.indices) {
            assertEquals(true, matches[a][a], "$a")
            for (b in contents.indices) {
                assertEquals(matches[a][b], matches[b][a], "$a $b")
                for (c in contents.indices) if (matches[a][b] && matches[b][c]) assertEquals(true, matches[a][c], "$a $b $c")
            }
        }
    }

    @Test
    fun `it does not matter which graph comes first`() = repeat(300) { seed ->
        val kinds = Kinds()
        val l = PreparedGraph(random(seed), kinds)
        val r = PreparedGraph(random(seed + 1000), kinds)
        assertEquals(IterativeGraphComparator.similarity(l, r), IterativeGraphComparator.similarity(r, l), "$seed")
        assertEquals(1.0, IterativeGraphComparator.similarity(l, l), 1e-9)
    }

    @Test
    fun `nodes are only mapped to one other`() = repeat(300) { seed ->
        val result = IterativeGraphComparator.compare(random(seed), random(seed + 1000))
        for ((l, r) in result.nodeMappings) assertEquals(l.getAttribute<Any?>(NODETYPE), r.getAttribute<Any?>(NODETYPE))
        assertEquals(result.nodeMappings.size, result.nodeMappings.map { it.first }.distinct().size)
        assertEquals(result.nodeMappings.size, result.nodeMappings.map { it.second }.distinct().size)
    }

    private fun owner(type: String, vararg parts: Node.() -> Unit) = MultiGraph("g").apply {
        addNode<Node>("o").apply { setAttribute(NODETYPE, NodeType.OBJECT); setAttribute(TYPE, ClassTypeSignature(type)); setAttribute(CONCRETE, true) }
        parts.forEachIndexed { i, part ->
            addNode<Node>("$i").part()
            addEdge<Edge>("e$i", "$i", "o", true).setAttribute(EDGETYPE, EdgeType.AGGREGATION)
        }
    }

    private fun ownersMatch(l: MultiGraph, r: MultiGraph) =
        IterativeGraphComparator.compare(l, r).nodeMappings.any { it.first.id == "o" && it.second.id == "o" }

    /** Renaming a class does not disguise it, and classes are not the same for being called the same. */
    @Test
    fun `a class of the program is what its fields are`() {
        val int = value(StackInt(1))
        val other = value(StackInt(2))
        val string = text(ConcreteStringValue("a"))
        assertEquals(true, ownersMatch(owner("Student", int, string), owner("Pupil", string, other)))
        assertEquals(true, ownersMatch(owner("Student", int, int, string), owner("Pupil", int, string)))
        assertEquals(true, ownersMatch(owner("Student", int, nil), owner("Pupil", int)))
        assertEquals(false, ownersMatch(owner("Student", int, string), owner("Student", int)))
        assertEquals(false, ownersMatch(owner("Student", int), owner("Student", int, string)))
    }

    @Test
    fun `a class of the library is what it is called`() {
        assertEquals(true, ownersMatch(owner("java/util/ArrayList"), owner("java/util/ArrayList")))
        assertEquals(false, ownersMatch(owner("java/util/ArrayList"), owner("java/util/HashMap")))
        assertEquals(false, ownersMatch(owner("java/util/ArrayList"), owner("Main")))
    }

    @Test
    fun `graphs in another order have the same fingerprint`() = repeat(100) { seed ->
        val graph = random(seed)
        val shuffled = MultiGraph("s")
        val random = Random(seed)
        for (node in graph.getNodeSet<Node>().shuffled(random)) shuffled.addNode<Node>(node.id).apply { node.attributeKeySet.forEach { setAttribute(it, node.getAttribute<Any>(it)) } }
        for (edge in graph.getEdgeSet<Edge>().shuffled(random)) shuffled.addEdge<Edge>(edge.id, edge.getSourceNode<Node>().id, edge.getTargetNode<Node>().id, true)
            .setAttribute(EDGETYPE, edge.getAttribute<Any>(EDGETYPE))
        val kinds = Kinds()
        assertEquals(PreparedGraph(graph, kinds).fingerprint().toList(), PreparedGraph(shuffled, kinds).fingerprint().toList())
        val different = PreparedGraph(random(seed + 5000), kinds)
        assertEquals(false, PreparedGraph(graph, kinds).fingerprint().contentEquals(different.fingerprint()))
    }

    @Test
    fun `stopping early does not change the verdict`() = repeat(300) { seed ->
        val l = random(seed)
        val r = random(seed + 1000)
        val similarity = IterativeGraphComparator.compare(l, r).unionSim
        for (threshold in listOf(0.0, 0.1, 0.25, 0.5, 0.75, 0.9, 1.0)) {
            val kinds = Kinds()
            assertEquals(similarity >= threshold, IterativeGraphComparator.isSimilar(PreparedGraph(l, kinds), PreparedGraph(r, kinds), threshold), "$seed $threshold")
        }
    }

    private fun chain(vararg steps: Pair<Operator, StackValue>) = MultiGraph("g").apply {
        steps.forEachIndexed { i, (op, v) ->
            addNode<Node>("o$i").apply(operator(op))
            addNode<Node>("v$i").apply(value(v))
            addEdge<Edge>("e$i", "v$i", "o$i", true).setAttribute(EDGETYPE, EdgeType.TRANSFORMATION)
        }
    }

    /** Graphs of the same nodes that are connected differently. */
    @Test
    fun `how nodes are connected counts`() {
        val one = StackInt(1)
        val two = StackInt(2)
        val l = chain(BinaryOperator.ADD to one, BinaryOperator.MUL to two)
        val r = chain(BinaryOperator.ADD to two, BinaryOperator.MUL to one)
        assertEquals(1.0, IterativeGraphComparator.compare(l, l).unionSim)
        assertEquals(0.5, IterativeGraphComparator.compare(l, r).unionSim)
        // Half of the operations are connected to what they were
        val half = chain(BinaryOperator.ADD to one, BinaryOperator.MUL to one)
        assertEquals((3 / 4.0 + 2 / 4.0) / 2, IterativeGraphComparator.compare(l, half).unionSim)
    }

    @Test
    fun `the direction of edges counts`() {
        val l = chain(BinaryOperator.ADD to StackInt(1))
        val r = MultiGraph("g").apply {
            addNode<Node>("o").apply(operator(BinaryOperator.ADD))
            addNode<Node>("v").apply(value(StackInt(1)))
            addEdge<Edge>("e", "o", "v", true).setAttribute(EDGETYPE, EdgeType.TRANSFORMATION)
        }
        assertEquals(0.5, IterativeGraphComparator.compare(l, r).unionSim)
    }

    /** As a value that is used in a loop would otherwise differ by how often that went around. */
    @Test
    fun `how often a node has the same neighbours does not count`() {
        fun used(times: Int) = MultiGraph("g").apply {
            addNode<Node>("v").apply(value(StackInt(1)))
            addNode<Node>("o").apply(operator(BinaryOperator.ADD))
            repeat(times) { addEdge<Edge>("e$it", "v", "o", true).setAttribute(EDGETYPE, EdgeType.TRANSFORMATION) }
        }
        assertEquals(1.0, IterativeGraphComparator.compare(used(1), used(3)).unionSim)
    }

    @Test
    fun `a graph that contains another`() {
        val l = chain(BinaryOperator.ADD to StackInt(1))
        val r = chain(BinaryOperator.ADD to StackInt(1), BinaryOperator.MUL to StackInt(2), BinaryOperator.SUB to StackInt(3))
        val result = IterativeGraphComparator.compare(l, r)
        assertEquals(0.5, result.unionSim)
        assertEquals(1.0, result.lrSim)
        assertEquals(1 / 3.0, result.rlSim, 1e-9)
        assertEquals(2 / 3.0, result.rDisjoint, 1e-9)
    }

    /** Pairing what has the most in common instead of the best assignment, for which there can be too many. */
    @Test
    fun `nodes of large graphs are mapped by their surroundings`() {
        val limit = IterativeGraphComparator::class.java.methods.single { it.name.startsWith("setExactLimit") }
        fun shared(l: MultiGraph, r: MultiGraph): Int = IterativeGraphComparator.compare(l, r).nodeMappings.sumOf { (a, b) ->
            val edges = { n: Node -> n.getEdgeSet<Edge>().map { Triple(it.getAttribute<Any>(EDGETYPE), it.getSourceNode<Node>() === n, it.getOpposite<Node>(n).getAttribute<Any?>(VALUE)) }.toMutableList() }
            val other = edges(b)
            edges(a).count { other.remove(it) }
        }
        try {
            for (seed in 0 until 60) {
                val l = random(seed)
                val r = random(seed + 1000)
                limit.invoke(IterativeGraphComparator, Long.MAX_VALUE)
                val exact = shared(l, r)
                limit.invoke(IterativeGraphComparator, 0L)
                assertEquals(exact.toDouble(), shared(l, r).toDouble(), exact * 0.25 + 4, "$seed")
            }
        } finally {
            limit.invoke(IterativeGraphComparator, 250_000L)
        }
    }

    /** As the scope of a call in one program may be what is passed to it in another. */
    @Test
    fun `a scope matches a parameter`() {
        fun graph(vararg calls: Pair<Int, EdgeType>) = MultiGraph("g").apply {
            calls.forEachIndexed { i, (value, type) ->
                addNode<Node>("c$i").apply { setAttribute(NODETYPE, NodeType.METHODCALL); setAttribute(METHODSIGNATURE, SignatureParser("LA;m()V").parseQualifiedMethodSignature()) }
                addNode<Node>("v$i").apply { setAttribute(NODETYPE, NodeType.VALUE); setAttribute(VALUE, StackInt(value)) }
                addEdge<Edge>("e$i", "v$i", "c$i", true).setAttribute(EDGETYPE, type)
            }
        }
        val mapped = IterativeGraphComparator.compare(graph(5 to EdgeType.SCOPE), graph(7 to EdgeType.SCOPE, 5 to EdgeType.PARAMETER)).nodeMappings
        assertEquals("c1", mapped.single { it.first.id == "c0" }.second.id)
    }

    @Test
    fun `very deep values can be prepared`() {
        var deep: StackValue = x
        repeat(100_000) { deep = NotValue(deep) }
        val graph = MultiGraph("g").also { it.addNode<Node>("a").apply { setAttribute(NODETYPE, NodeType.VALUE); setAttribute(VALUE, deep) } }
        assertEquals(1.0, IterativeGraphComparator.compare(graph, graph).unionSim)
    }
}
