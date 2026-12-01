package jcinterpret.comparison

import jcinterpret.comparison.iterative.ElementMatcher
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

    /** What is mapped has to match as `ElementMatcher` defines it, other than operations, which are paired by what they do. */
    @Test
    fun `nodes are matched as their attributes are`() = repeat(300) { seed ->
        val result = IterativeGraphComparator.compare(random(seed), random(seed + 1000))
        for ((l, r) in result.nodeMappings) assertEquals(1, ElementMatcher.match(l, r), "$seed: ${l.id} ${r.id}")
        assertEquals(result.nodeMappings.size, result.nodeMappings.map { it.first }.distinct().size)
        assertEquals(result.nodeMappings.size, result.nodeMappings.map { it.second }.distinct().size)
    }

    /** Of two nodes by themselves, any that match are mapped, and no others. */
    @Test
    fun `every kind of node matches the same as by attributes`() {
        for (a in contents.indices) for (b in contents.indices) {
            val l = MultiGraph("l").also { it.addNode<Node>("a").(contents[a])() }
            val r = MultiGraph("r").also { it.addNode<Node>("b").(contents[b])() }
            val expected = ElementMatcher.match(l.getNode<Node>("a"), r.getNode("b"))
            assertEquals(expected, IterativeGraphComparator.compare(l, r).nodeMappings.size, "$a $b")
        }
    }

    /** Objects that differ in type match if what the right is made of is of types that the left has too. */
    @Test
    fun `what objects are made of is compared`() {
        fun owner(type: ClassTypeSignature, parts: List<ClassTypeSignature>) = MultiGraph("g").apply {
            val o = addNode<Node>("o").apply { setAttribute(NODETYPE, NodeType.OBJECT); setAttribute(TYPE, type); setAttribute(CONCRETE, true) }
            parts.forEachIndexed { i, part ->
                addNode<Node>("$i").apply { setAttribute(NODETYPE, NodeType.OBJECT); setAttribute(TYPE, part); setAttribute(CONCRETE, true) }
                addEdge<Edge>("e$i", "$i", o.id, true).setAttribute(EDGETYPE, EdgeType.AGGREGATION)
            }
        }
        val (a, b, c) = types
        for (left in listOf(listOf(a, c), listOf(c, c), listOf(a), emptyList())) for (right in listOf(listOf(a, c), listOf(c, c), listOf(a), emptyList())) {
            val l = owner(a, left)
            val r = owner(b, right)
            val expected = ElementMatcher.match(l.getNode<Node>("o"), r.getNode("o")) > 0
            assertEquals(left.isNotEmpty() && left.size == right.size && left.containsAll(right), expected, "$left $right")
            val mapped = IterativeGraphComparator.compare(l, r).nodeMappings.any { it.first.id == "o" && it.second.id == "o" }
            if (!expected) assertEquals(false, mapped, "$left $right")
        }
        val subset = IterativeGraphComparator.compare(owner(a, listOf(b, c)), owner(b, listOf(c, c)))
        assertEquals(true, subset.nodeMappings.any { it.first.id == "o" && it.second.id == "o" })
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

    /** Operations that all use one value, of which some differ between graphs. */
    private fun operations(alike: Int, different: Int, other: Operator) = MultiGraph("g").apply {
        addNode<Node>("v").apply { setAttribute(NODETYPE, NodeType.VALUE); setAttribute(VALUE, StackInt(7)) }
        for (i in 0 until alike + different) {
            addNode<Node>("o$i").apply { setAttribute(NODETYPE, NodeType.OPERATOR); setAttribute(OPERATOR, if (i < alike) BinaryOperator.ADD else other) }
            addEdge<Edge>("e$i", "v", "o$i", true).setAttribute(EDGETYPE, EdgeType.TRANSFORMATION)
        }
    }

    /** Where much is the same, but not enough. */
    @Test
    fun `what is found first does not decide by itself`() {
        for (alike in 0..9) {
            val l = operations(alike, 9 - alike, BinaryOperator.SUB)
            val r = operations(alike, 9 - alike, BinaryOperator.MUL)
            assertEquals((alike + 1) / 10.0, IterativeGraphComparator.compare(l, r).unionSim, 1e-9)
            for (threshold in 1..10) {
                val kinds = Kinds()
                assertEquals(alike + 1 >= threshold, IterativeGraphComparator.isSimilar(PreparedGraph(l, kinds), PreparedGraph(r, kinds), threshold / 10.0), "$alike $threshold")
            }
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
