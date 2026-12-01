package jcinterpret.pipeline

import jcinterpret.core.trace.EntryPointExecutionTraces
import jcinterpret.core.trace.TraceRecord
import jcinterpret.document.DocumentUtils
import jcinterpret.graph.execution.NodeAttributeKeys
import jcinterpret.graph.isEntryPoint
import jcinterpret.graph.isOperator
import jcinterpret.graph.serialization.GraphSerializationAdapter
import jcinterpret.graph.serialization.toGraph
import jcinterpret.graph.serialization.toSerializable
import jcinterpret.signature.SignatureParser
import jcinterpret.testkit.InterpreterHarness
import org.graphstream.graph.Edge
import org.graphstream.graph.Graph
import org.graphstream.graph.Node
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class PipelineTest {
    @TempDir lateinit var directory: Path

    private fun traces(body: String, members: String = "") =
        InterpreterHarness.run("T", "public class T { static int r; $members public static void main(String[] a) { $body } }")

    private fun model(body: String) = TraceModelBuilder.build("p", 0, traces(body).first())

    private val programs = mapOf(
        "arithmetic" to "r = a.length * 2 + 1;",
        "strings" to "String s = \"a\" + a.length; System.out.println(s + a[0] + null);",
        "objects" to "T t = new T(); t.f = a.length; r = t.f; Object o = t; String s = \"\" + o;",
        "arrays" to "int[][] x = new int[2][3]; x[1][a.length] = 4; r = x[1][2];",
        "branches" to "if (a == null) r = 1; else if (a.length > 2 && a[0] == null) r = 2;",
        "loops" to "for (String s : a) r += s.length();",
        "functions" to "int x = a.length; Runnable k = () -> { r = x; }; k.run(); new Thread(k).start();",
        "exceptions" to "try { r = a[3].length(); } catch (NullPointerException e) { System.out.println(e); }",
        "casts" to "Object o = System.getProperties().get(\"x\"); if (o instanceof String) r = (byte) ((String) o).length();",
        "classes" to "System.out.println(String.class);"
    )

    private fun shape(graph: Graph) = graph.getNodeSet<Node>().map { it.id }.toSet() to
        graph.getEdgeSet<Edge>().map { Triple(it.getSourceNode<Node>().id, it.getTargetNode<Node>().id, it.getAttribute<Any>(NodeAttributeKeys.EDGETYPE).toString()) }.toSet()

    @TestFactory
    fun `traces can be stored and give the same graph`() = programs.map { (name, body) ->
        dynamicTest(name) {
            val signature = SignatureParser("LT;main()V").parseQualifiedMethodSignature()
            val file = directory.resolve("$name.ser")
            val original = traces(body, "int f;")
            DocumentUtils.writeObject(file, EntryPointExecutionTraces(signature, original.toTypedArray()))
            val stored = DocumentUtils.readObject(file, EntryPointExecutionTraces::class)

            assertEquals(original.size, stored.executionTraces.size)
            original.zip(stored.executionTraces).forEach { (before, after) ->
                assertEquals(before.records.map { it.javaClass }, after.records.map { it.javaClass })
                val l = TraceModelBuilder.build("p", 0, before).ex.graph
                val r = TraceModelBuilder.build("p", 0, after).ex.graph
                assertEquals(shape(l), shape(r))
            }
        }
    }

    @TestFactory
    fun `graphs can be stored and analysed`() = programs.map { (name, body) ->
        dynamicTest(name) {
            val model = TraceModelBuilder.build("p", 0, traces(body, "int f;").first())
            val file = directory.resolve("$name-graph.ser")
            DocumentUtils.writeObject(file, model.ex.graph.toSerializable())
            assertEquals(shape(model.ex.graph), shape(DocumentUtils.readObject(file, GraphSerializationAdapter::class).toGraph()))

            val edges = model.ex.graph.getEdgeSet<Edge>().associate { it.id to (it.getSourceNode<Node>().id to it.getTargetNode<Node>().id) }
            for (edge in model.taint.graph.getEdgeSet<Edge>())
                assertEquals(edges[edge.id], edge.getSourceNode<Node>().id to edge.getTargetNode<Node>().id, "direction of a tainted edge")

            val concerned = model.secondaryConcerns.flatMap { it.graph.getNodeSet<Node>() }
            assertTrue(concerned.none { it.id !in shape(model.ex.graph).first })
        }
    }

    @Test
    fun `an operator is linked to its operands and result`() {
        val graph = model("int x = a.length; r = x + 1;").ex.graph
        val operator = graph.getNodeSet<Node>().single { it.isOperator() }
        assertEquals(2, operator.getEnteringEdgeSet<Edge>().size)
        assertEquals(1, operator.getLeavingEdgeSet<Edge>().size)
        assertEquals(1, graph.getNodeSet<Node>().count { it.isEntryPoint() })
    }

    @Test
    fun `the text of a value is not the value`() {
        val graph = model("int x = a.length + 1; r = x * 2; System.out.println(\"n\" + x);").ex.graph
        val toString = graph.getNodeSet<Node>().single { it.getAttribute<Any?>(NodeAttributeKeys.UILABEL) == "toString" }
        val value = toString.getEnteringEdgeSet<Edge>().single().getSourceNode<Node>()
        val text = toString.getLeavingEdgeSet<Edge>().single().getTargetNode<Node>()
        assertNotEquals(value.id, text.id)
        assertNotNull(value.getAttribute<Any?>(NodeAttributeKeys.VALUE))
        assertNotNull(text.getAttribute<Any?>(NodeAttributeKeys.STRING))
    }

    @Test
    fun `labels do not vary between runs`() {
        fun labels() = model("r = a.length * 2 + 1; String s = \"a\" + a.length;").ex.graph.getNodeSet<Node>()
            .map { it.getAttribute<Any>(NodeAttributeKeys.UILABEL).toString() }
        assertEquals(labels(), labels())
    }

    @Test
    fun `traces that are alike are condensed`() {
        val models = (1..5).map { TraceModelBuilder.build("p", it, traces("r = a.length + 1;").first()) } +
            TraceModelBuilder.build("p", 6, traces("System.out.println(\"hello\"); System.exit(1); Math.abs(5);").first())
        val condensed = ExecutionGraphCondenser(0.9).condenseTraces(models)
        assertEquals(listOf(5, 1), condensed.map { it.weight })
    }

    @Test
    fun `no traces are lost`() {
        val models = traces("for (int i = 0; i < a.length; i++) { if (a[i] == null) r += i; else System.out.println(i); }")
            .mapIndexed { i, trace -> TraceModelBuilder.build("p", i, trace) }
        assertEquals(models.size, ExecutionGraphCondenser(0.9).condenseTraces(models).sumOf { it.weight })
        assertEquals(emptyList<WeightedTraceModel>(), ExecutionGraphCondenser(0.9).condenseTraces(emptyList()))
    }

    @Test
    fun `every record can be drawn`() {
        val seen = programs.values.flatMap { traces(it, "int f;") }.flatMap { it.records }.map { it.javaClass.simpleName }.toSet()
        val expected = TraceRecord::class.java.declaredClasses.filter { TraceRecord::class.java.isAssignableFrom(it) }.map { it.simpleName }.toSet()
        // An instance entry point, the end of a path other than by returning, and limits
        assertEquals(setOf("EntryScope", "Halt", "DefaultInstanceFieldValue"), expected - seen - "UncaughtException" - "Truncated" - "NotValueTransformation" - "DefaultStaticFieldValue" - "StaticLibraryMethodCall")
    }
}
