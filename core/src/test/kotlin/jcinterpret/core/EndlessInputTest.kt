package jcinterpret.core

import jcinterpret.core.memory.stack.ConcreteValue
import jcinterpret.core.trace.ExecutionTrace
import jcinterpret.core.trace.TraceRecord
import jcinterpret.testkit.InterpreterHarness
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** Input that never runs out, which is only so if asked for. */
class EndlessInputTest {
    private val endless = ExecutionConfig(maxLoopExecutions = 3, endlessInput = true)
    private val usual = ExecutionConfig(maxLoopExecutions = 3)

    private fun run(body: String, config: ExecutionConfig) =
        InterpreterHarness.run("T", "import java.io.*; import java.util.*; public class T { static int r; public static void main(String[] a) throws Exception { $body } }", config = config)

    private fun reached(trace: ExecutionTrace) =
        trace.records.filterIsInstance<TraceRecord.StaticFieldPut>().filter { it.field == "r" }.map { (it.newValue as? ConcreteValue<*>)?.value }

    private val asking = mapOf(
        "Scanner.hasNextInt" to "Scanner s = new Scanner(System.in); if (s.hasNextInt()) r = 1; else r = 2;",
        "Scanner.hasNext" to "Scanner s = new Scanner(System.in); if (s.hasNext()) r = 1; else r = 2;",
        "StringTokenizer.hasMoreTokens" to "StringTokenizer t = new StringTokenizer(new BufferedReader(new InputStreamReader(System.in)).readLine()); if (t.hasMoreTokens()) r = 1; else r = 2;",
        "BufferedReader.ready" to "BufferedReader b = new BufferedReader(new InputStreamReader(System.in)); if (b.ready()) r = 1; else r = 2;"
    )

    @TestFactory
    fun `there is always more to read`() = asking.map { (name, body) ->
        dynamicTest(name) {
            assertEquals(listOf(1), run(body, endless).flatMap { reached(it) })
            assertEquals(setOf(1, 2), run(body, usual).flatMap { reached(it) }.toSet())
        }
    }

    @Test
    fun `a buffer that is read into is filled`() {
        val body = "byte[] buf = new byte[16]; int n = System.in.read(buf); if (n <= 0) r = -1; else r = n + buf[3] - buf[3];"
        val traces = run(body, endless)
        assertEquals(1, traces.size)
        // What is in it is not known, so the sum is not worked out
        assertTrue(reached(traces.single()).single() == null)
        assertTrue(traces.single().records.filterIsInstance<TraceRecord.InstanceLibraryMethodCall>().any { it.method.methodSignature.name == "read" && (it.result as? ConcreteValue<*>)?.value == 16 })
        assertTrue(run(body, usual).flatMap { reached(it) }.contains(-1))
    }

    @Test
    fun `as much as is asked for is read`() {
        val traces = run("byte[] buf = new byte[16]; r = System.in.read(buf, 2, 5);", endless)
        assertEquals(listOf(5), traces.flatMap { reached(it) })
    }
}
