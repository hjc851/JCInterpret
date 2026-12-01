package jcinterpret.core

import jcinterpret.core.memory.stack.ConcreteValue
import jcinterpret.core.trace.ExecutionTrace
import jcinterpret.core.trace.TraceRecord
import jcinterpret.testkit.InterpreterHarness
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.nio.file.Files
import javax.tools.ToolProvider

/** Which paths are explored, if there are more than can be. */
class PathBudgetTest {
    private fun both(source: String, config: ExecutionConfig): List<Pair<String, List<ExecutionTrace>>> {
        val directory = Files.createTempDirectory("budget")
        try {
            val file = Files.writeString(directory.resolve("T.java"), source)
            assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-nowarn", "-d", directory.toString(), file.toString()))
            return listOf("source" to InterpreterHarness.run("T", source, config = config), "bytecode" to InterpreterHarness.runBytecode("T", directory, config = config))
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    private fun reached(trace: ExecutionTrace) =
        trace.records.filterIsInstance<TraceRecord.StaticFieldPut>().filter { it.field == "r" }.mapNotNull { (it.newValue as? ConcreteValue<*>)?.value as? Int }

    private val config = ExecutionConfig(maxLoopExecutions = 3, maxRecursiveCalls = 2, maxPaths = 50)

    /** A reader as submissions to contests have, in front of what they are about. */
    private val reader = """
        static byte[] buf = new byte[64]; static int at, count;
        static int read() throws Exception { if (count == -1) throw new java.util.InputMismatchException(); if (at >= count) { at = 0; count = System.in.read(buf); if (count <= 0) return -1; } return buf[at++]; }
        static int readInt() throws Exception {
            int c = read(); while (c == ' ' || c == '\n' || c == -1) c = read();
            int sign = 1; if (c == '-') { sign = -1; c = read(); }
            int n = 0; do { if (c < '0' || c > '9') throw new java.util.InputMismatchException(); n = n * 10 + c - '0'; c = read(); } while (c != ' ' && c != '\n' && c != -1);
            return sign * n; }
    """

    private val programs = mapOf(
        "one number" to "int n = readInt(); if (n > 5) r = 1; else r = 2;",
        "two numbers" to "int n = readInt(), m = readInt(); if (n > m) r = 1; else r = 2;",
        "three numbers" to "int n = readInt(), m = readInt(), k = readInt(); if (n > m) r = 1; else if (k > m) r = 2; else r = 3;"
    )

    @TestFactory
    fun `what follows the reading of input is reached`() = programs.map { (name, body) ->
        dynamicTest(name) {
            val source = "public class T { static int r; $reader public static void main(String[] a) throws Exception { $body } }"
            for ((engine, traces) in both(source, config)) {
                val expected = if (name == "three numbers") setOf(1, 2, 3) else setOf(1, 2)
                assertEquals(expected, traces.flatMap { reached(it) }.toSet(), engine)
            }
        }
    }

    /** Each call takes the same branches, so is only worth exploring for being another call. */
    @Test
    fun `a call is not taken for another of the same method`() {
        val calls = (1..6).joinToString(" ") { "check(a, $it);" }
        val source = "public class T { static int r; static void check(String[] a, int i) { if (a[i].length() > 4) { if (a[i].length() > 8) r = i; } } public static void main(String[] a) { $calls } }"
        for ((engine, traces) in both(source, ExecutionConfig(maxPaths = 8)))
            assertEquals((1..6).toSet(), traces.flatMap { reached(it) }.toSet(), engine)
    }

    /** A path may go on with either way of a branch, and the other is for the fork. */
    @Test
    fun `a path does what it assumed`() {
        val source = "public class T { static int r; public static void main(String[] a) { int n = 0; for (int i = 0; i < 4; i++) { if (a[i].length() > 4) n += 1 << i; } r = n; } }"
        for ((engine, traces) in both(source, ExecutionConfig())) {
            assertEquals(16, traces.size, engine)
            for (trace in traces) {
                // Compiled code branches on the opposite
                val decided = trace.records.filterIsInstance<TraceRecord.Assertion>().map { it.truth == (engine == "source") }
                val n = reached(trace).last()
                assertEquals(decided, (0 until 4).map { n shr it and 1 == 1 }, engine)
            }
        }
    }

    /** What was already started with counts as taken, so that others get their turn. */
    @Test
    fun `paths start at different branches`() {
        val source = "public class T { static int r; static void at(String[] a, int i) { if (a[i].length() > 4) r = i; } public static void main(String[] a) { for (int i = 0; i < 9; i++) at(a, 0); ${(1..5).joinToString(" ") { "at(a, $it);" }} } }"
        for ((engine, traces) in both(source, ExecutionConfig(maxPaths = 3))) {
            val ways = traces.map { t -> t.records.filterIsInstance<TraceRecord.Assertion>().map { it.truth } }
            assertEquals(3, ways.toSet().size, engine)
            assertEquals((1..5).toSet(), traces.flatMap { reached(it) }.toSet() - 0, engine)
        }
    }

    @Test
    fun `a copy of a frame is in the same place`() {
        val frame = jcinterpret.core.ctx.frame.interpreted.InterpretedExecutionFrame(jcinterpret.signature.SignatureParser("LT;m()V").parseQualifiedMethodSignature())
        frame.site = "here"
        assertSame(frame.site, jcinterpret.core.ctx.ExecutionContextCloner.clone(frame).site)
    }

    @Test
    fun `a fork knows where it was called from`() {
        val source = "public class T { static int r; static void check(String[] a, int i) { if (a[i].length() > 4) { if (a[i].length() > 8) { if (a[i].length() > 16) r = i; } } } static void twice(String[] a, int i) { check(a, i); check(a, i + 1); } public static void main(String[] a) { twice(a, 1); twice(a, 3); twice(a, 5); } }"
        for ((engine, traces) in both(source, ExecutionConfig(maxPaths = 10)))
            assertEquals((1..6).toSet(), traces.flatMap { reached(it) }.toSet(), engine)
    }

    @Test
    fun `a branch is not lost because others came before it`() {
        val source = "public class T { static int r; public static void main(String[] a) { int n = 0; for (int i = 0; i < a.length; i++) for (int j = 0; j < a[i].length(); j++) if (a[i].charAt(j) > 'm') n++; if (a.length > 70) r = 1; else r = 2; } }"
        for ((engine, traces) in both(source, ExecutionConfig(maxLoopExecutions = 3, maxPaths = 10))) {
            assertEquals(10, traces.size, engine)
            assertEquals(setOf(1, 2), traces.flatMap { reached(it) }.toSet(), engine)
        }
    }

    @Test
    fun `all paths are explored if there are few enough, and each once`() {
        val ifs = (0 until 5).joinToString(" ") { "if (a.length > ${it * 3 + 1}) r += ${1 shl it};" }
        val source = "public class T { static int r; public static void main(String[] a) { $ifs } }"
        for (limit in listOf(32, 33, 1000)) for ((engine, traces) in both(source, ExecutionConfig(maxPaths = limit))) {
            assertEquals(32, traces.size, "$engine $limit")
            assertEquals(32, traces.map { t -> t.records.filterIsInstance<TraceRecord.Assertion>() }.toSet().size, "$engine $limit")
        }
        for (limit in listOf(1, 2, 31)) for ((engine, traces) in both(source, ExecutionConfig(maxPaths = limit))) {
            assertEquals(limit, traces.size, "$engine $limit")
            assertEquals(limit, traces.map { t -> t.records.filterIsInstance<TraceRecord.Assertion>() }.toSet().size, "$engine $limit")
        }
    }

    @Test
    fun `the same paths are explored each time`() {
        val source = "public class T { static int r; $reader public static void main(String[] a) throws Exception { ${programs.getValue("two numbers")} } }"
        fun run() = InterpreterHarness.run("T", source, config = config).map { t -> t.records.filterIsInstance<TraceRecord.Assertion>().map { it.condition.label() to it.truth } }
        assertEquals(run(), run())
    }
}
