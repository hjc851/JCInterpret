package jcinterpret.pipeline

import com.caucho.hessian.io.Hessian2Input
import com.caucho.hessian.io.Hessian2Output
import jcinterpret.core.memory.stack.*
import jcinterpret.document.DocumentUtils
import jcinterpret.graph.execution.GraphData
import jcinterpret.signature.SignatureParser
import jcinterpret.testkit.InterpreterHarness
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Serializable
import java.nio.file.Path

class TraceStoreTest {
    @TempDir lateinit var directory: Path
    private val method = SignatureParser("LT;main([Ljava/lang/String;)V").parseQualifiedMethodSignature()

    private fun traces() = InterpreterHarness.run("T", "public class T { static int r; int f; public static void main(String[] a) { T t = new T(); for (int i = 0; i < a.length; i++) { t.f += i; if (a[i] == null) r += t.f; else System.out.println(\"x\" + i + -i); } } }")

    private fun shape(graph: GraphData) = graph.nodes.map { Triple(it.name, it.type, it.content.toString().replace(Regex("@[0-9a-f]+"), "")) } to
        (0 until graph.edgeCount).map { Triple(graph.source(it), graph.target(it), graph.type(it)) }

    @Test
    fun `traces are read as they were written, in any order and by many threads`() {
        val traces = traces()
        val file = directory.resolve("t${TraceStore.EXTENSION}")
        TraceStore.Writer(file, method).use { store -> traces.forEach { store.add(it) } }

        TraceStore.open(file).use { store ->
            assertEquals(method, store.entryPoint)
            assertEquals(traces.map { it.records.size }, store.sizes)
            traces.indices.reversed().toList().parallelStream().forEach { i ->
                assertEquals(traces[i].records.map { it.javaClass }, store[i].records.map { it.javaClass })
                // Which values are the same one shows in the graph
                assertEquals(shape(TraceModelBuilder.build("p", i, traces[i]).ex.data), shape(TraceModelBuilder.build("p", i, store[i]).ex.data))
            }
        }
    }

    @Test
    fun `there is only one of null and of each operator, also once read`() {
        for (value in listOf(StackNil, NotOperator, ConcatOperator, CastOperator, StringifyOperator)) {
            val bytes = ByteArrayOutputStream()
            Hessian2Output(bytes).apply { writeObject(value); flush() }
            assertSame(value, Hessian2Input(ByteArrayInputStream(bytes.toByteArray())).readObject())

            val file = directory.resolve("value.ser")
            DocumentUtils.writeObject(file, value as Serializable)
            assertSame(value, DocumentUtils.readObject(file, Serializable::class))
        }
    }

    @Test
    fun `an empty store can be read`() {
        val file = directory.resolve("empty")
        TraceStore.Writer(file, method).close()
        TraceStore.open(file).use { assertEquals(0, it.size) }
    }

    @Test
    fun `records can be looked up`() {
        for (trace in traces()) {
            val records = trace.records
            assertEquals(records.toList(), List(records.size) { records[it] })
            assertThrows(IndexOutOfBoundsException::class.java) { records[records.size] }
            assertThrows(IndexOutOfBoundsException::class.java) { records[-1] }
        }
    }
}
