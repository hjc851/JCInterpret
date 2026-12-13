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

    private val reader = "static byte[] buf = new byte[64]; static int at, count; " +
        "static int read() throws IOException { if (at == count) { at = 0; count = System.in.read(buf); if (count <= 0) return -1; } return buf[at++]; } " +
        "static int readInt() throws IOException { int c = read(); while (c == ' ' || c == '\\n') c = read(); boolean neg = c == '-'; if (neg) c = read(); " +
        "int n = 0; while (c >= '0' && c <= '9') { n = n * 10 + (c - '0'); c = read(); } return neg ? -n : n; }"

    private fun reading(config: ExecutionConfig) = InterpreterHarness.run("T",
        "import java.io.*; public class T { static int r; $reader public static void main(String[] a) throws Exception { int x = readInt(), y = readInt(); r = x * y + 1; } }", config = config)

    @Test
    fun `input as it usually is is read a number at a time`() {
        val typical = reading(endless.copy(typicalInput = true))
        assertEquals(1, typical.size)
        // What is read is not known, so neither is what is worked out from it
        assertTrue(reached(typical.single()).single() == null)
        assertTrue(reading(endless).size > 20)
    }

    @Test
    fun `what a program does with what it read is not decided`() {
        val typical = endless.copy(typicalInput = true)
        // A number of several digits, and a letter, rather than how a byte is classified
        val number = InterpreterHarness.run("T", "import java.io.*; public class T { static int r; $reader public static void main(String[] a) throws Exception { int x = readInt(); if (x > 5) r = 1; else r = 2; } }", config = typical)
        assertEquals(setOf(1, 2), number.flatMap { reached(it) }.toSet())
        val letter = InterpreterHarness.run("T", "public class T { static int r; public static void main(String[] a) throws Exception { byte[] b = new byte[8]; System.in.read(b); if (b[0] == 'a') r = 1; else r = 2; } }", config = typical)
        assertEquals(setOf(1, 2), letter.flatMap { reached(it) }.toSet())
    }

    @Test
    fun `what else is not known still forks`() {
        val traces = InterpreterHarness.run("T", "import java.io.*; public class T { static int r; $reader public static void main(String[] a) throws Exception { int x = readInt(); if (x > a.length) r = 1; else r = 2; } }",
            config = endless.copy(typicalInput = true))
        assertEquals(setOf(1, 2), traces.flatMap { reached(it) }.toSet())
    }

    @Test
    fun `input read a byte at a time is as usual too`() {
        val single = "static int readInt() throws IOException { int c = System.in.read(); while (c == ' ' || c == '\\n') c = System.in.read(); " +
            "int n = 0; while (c >= '0' && c <= '9') { n = n * 10 + (c - '0'); c = System.in.read(); } return n; }"
        val traces = InterpreterHarness.run("T", "import java.io.*; public class T { static int r; $single public static void main(String[] a) throws Exception { r = readInt() * readInt(); } }",
            config = endless.copy(typicalInput = true))
        assertEquals(1, traces.size)
        assertTrue(reached(traces.single()).single() == null)
    }

    @Test
    fun `a line of input is never null`() {
        val body = "BufferedReader b = new BufferedReader(new InputStreamReader(System.in)); String s; int n = 0; while ((s = b.readLine()) != null && n < 2) n++; r = n;"
        assertEquals(setOf(2), run(body, endless).flatMap { reached(it) }.toSet())
        assertEquals(setOf(0, 1, 2), run(body, usual).flatMap { reached(it) }.toSet())
    }
}
