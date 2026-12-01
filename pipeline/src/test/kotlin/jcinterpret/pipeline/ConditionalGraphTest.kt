package jcinterpret.pipeline

import jcinterpret.core.trace.ExecutionTrace
import jcinterpret.core.trace.TraceRecord
import jcinterpret.graph.condition.*
import jcinterpret.signature.SignatureParser
import jcinterpret.testkit.InterpreterHarness
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ConditionalGraphTest {
    @TempDir lateinit var directory: Path

    private fun traces(body: String) =
        InterpreterHarness.run("T", "public class T { static int r; public static void main(String[] a) { $body } }")

    private fun build(traces: List<ExecutionTrace>) = ConditionalGraphBuilder.build(traces.map { it.records })

    private fun decisions(trace: ExecutionTrace) =
        trace.records.filterIsInstance<TraceRecord.Assertion>().map { it.condition to it.truth }

    private val programs = mapOf(
        "none" to "r = 1;",
        "one" to "if (a == null) r = 1;",
        "nested" to "if (a == null) r = 1; else if (a.length > 2 && a[0] == null) r = 2;",
        "adjacent" to "boolean p = a.length > 1, q = a.length < 5; if (p) if (q) r = 1;",
        "loop" to "for (String s : a) r += s.length();",
        "nested loops" to "for (int i = 0; i < a.length; i++) for (int j = 0; j < i; j++) if (a[i] == a[j]) r++;",
        "switch" to "switch (a.length) { case 1: r = 1; break; case 2: r = 2; break; default: r = 3; }",
        "cast" to "Object o = System.getProperties().get(\"x\"); if (o instanceof String) r = ((String) o).length();"
    )

    @TestFactory
    fun `each path is a terminal, reached by what it decided`() = programs.map { (name, body) ->
        dynamicTest(name) {
            val traces = traces(body)
            val root = build(traces)
            assertEquals(traces.size, root.terminals().size)
            assertEquals(traces.map { decisions(it) }.toSet(), root.conditions().toSet())
            assertEquals(traces.maxOf { decisions(it).size } + 2, root.height())
            assertEquals(root.collect().size, root.size())
        }
    }

    @TestFactory
    fun `decisions that were stored give the same tree`() = programs.map { (name, body) ->
        dynamicTest(name) {
            val traces = traces(body)
            val file = directory.resolve("t${TraceStore.EXTENSION}")
            val method = SignatureParser("LT;main([Ljava/lang/String;)V").parseQualifiedMethodSignature()
            TraceStore.Writer(file, method).use { store -> traces.forEach { store.add(it) } }

            val expected = build(traces)
            val actual = TraceStore.open(file).use { ConditionalGraphBuilder.build(it.decisions()) }
            assertEquals(expected.collect().map { it.javaClass }, actual.collect().map { it.javaClass })
            assertEquals(expected.conditions(), actual.conditions())
            assertEquals(expected.uniqueConditions(), actual.uniqueConditions())
        }
    }

    @Test
    fun `records are with the node they lead to`() {
        val trace = traces(programs.getValue("nested")).maxBy { it.records.size }
        val root = build(listOf(trace))
        val kept = root.collect().flatMap {
            when (it) {
                is ConditionalBranchGraphNode -> it.precedingRecords
                is RegularTerminateNode -> it.precedingRecords
                else -> emptyList()
            }
        }
        assertEquals(trace.records.filter { it !is TraceRecord.Assertion }, kept)
    }

    @Test
    fun `how a path ended is still known once stored`() {
        val file = directory.resolve("t${TraceStore.EXTENSION}")
        val method = SignatureParser("LT;main([Ljava/lang/String;)V").parseQualifiedMethodSignature()
        TraceStore.Writer(file, method).use { store -> traces("throw new IllegalStateException();").forEach { store.add(it) } }
        val root = TraceStore.open(file).use { ConditionalGraphBuilder.build(it.decisions()) }
        assertTrue(root.terminals().single() is UncaughtExceptionTerminalNode)
    }

    @Test
    fun `how a path ended shows in its terminal`() {
        val root = build(traces("throw new IllegalStateException();"))
        assertEquals("java/lang/IllegalStateException", (root.terminals().single() as UncaughtExceptionTerminalNode).type.className)
        assertEquals("stop", (ConditionalGraphBuilder.build(listOf(listOf(TraceRecord.Halt("stop")))).terminals().single() as HaltTerminalNode).msg)
    }

    @Test
    fun `paths that part without a condition are kept apart`() {
        val end = TraceRecord.Halt("x")
        val root = ConditionalGraphBuilder.build(listOf(listOf(end), listOf(end)))
        assertEquals(2, root.terminals().size)
        assertTrue(root.next is ForkBranchGraphNode)
        assertTrue(root.uniqueConditions().isEmpty())
    }

    @Test
    fun `no paths are no tree`() {
        assertEquals(1, ConditionalGraphBuilder.build(emptyList()).size())
    }
}
