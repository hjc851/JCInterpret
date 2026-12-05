package jcinterpret.comparison

import jcinterpret.comparison.iterative.IterativeGraphComparator
import jcinterpret.comparison.iterative.Kinds
import jcinterpret.comparison.iterative.PreparedGraph
import jcinterpret.core.ExecutionConfig
import jcinterpret.graph.execution.ExecutionGraphBuilder
import jcinterpret.testkit.InterpreterHarness
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory

/** How a program reads and writes makes little difference to how similar it is, and what it computes does. */
class InputOutputTest {
    private val config = ExecutionConfig(maxLoopExecutions = 3, maxRecursiveCalls = 2, maxPaths = 50, endlessInput = true)

    private val readers = mapOf(
        "Scanner" to Pair(
            "Scanner s = new Scanner(System.in); int a = s.nextInt(), b = s.nextInt();",
            ""
        ),
        "StringTokenizer" to Pair(
            "BufferedReader br = new BufferedReader(new InputStreamReader(System.in)); StringTokenizer t = new StringTokenizer(br.readLine()); " +
                "int a = Integer.parseInt(t.nextToken()); int b = Integer.parseInt(t.nextToken());",
            ""
        ),
        "a reader of tokens" to Pair(
            "R in = new R(); int a = in.nextInt(), b = in.nextInt();",
            "static class R { BufferedReader br = new BufferedReader(new InputStreamReader(System.in)); StringTokenizer t; " +
                "String next() throws IOException { while (t == null || !t.hasMoreTokens()) t = new StringTokenizer(br.readLine()); return t.nextToken(); } " +
                "int nextInt() throws IOException { return Integer.parseInt(next()); } }"
        ),
        "a reader of bytes" to Pair(
            "int a = readInt(), b = readInt();",
            "static byte[] buf = new byte[64]; static int at, count; " +
                "static int read() throws IOException { if (at == count) { at = 0; count = System.in.read(buf); if (count <= 0) return -1; } return buf[at++]; } " +
                "static int readInt() throws IOException { int c = read(); while (c == ' ' || c == '\\n') c = read(); boolean neg = c == '-'; if (neg) c = read(); " +
                "int n = 0; while (c >= '0' && c <= '9') { n = n * 10 + (c - '0'); c = read(); } return neg ? -n : n; }"
        )
    )

    private val writers = mapOf(
        "System.out" to Pair("", "System.out.println(%s);"),
        "PrintWriter" to Pair("PrintWriter out = new PrintWriter(System.out);", "out.println(%s); out.flush();")
    )

    private fun program(reader: String, writer: String, computation: String): List<PreparedGraph> {
        val (read, members) = readers.getValue(reader)
        val (open, write) = writers.getValue(writer)
        val source = "import java.io.*; import java.util.*; public class T { $members public static void main(String[] args) throws IOException { " +
            "$read $open int r = $computation; if (r > 10) r = r - 10; ${write.format("r")} } }"
        return InterpreterHarness.run("T", source, config = config).map { PreparedGraph(ExecutionGraphBuilder.build("g", it).data, kinds) }
    }

    private val kinds = Kinds()

    /** How much of what each does the other does as well, as submissions are compared. */
    private fun similarity(l: List<PreparedGraph>, r: List<PreparedGraph>): Double {
        val lb = DoubleArray(l.size)
        val rb = DoubleArray(r.size)
        for (i in l.indices) for (j in r.indices) {
            val s = IterativeGraphComparator.similarity(l[i], r[j])
            lb[i] = maxOf(lb[i], s); rb[j] = maxOf(rb[j], s)
        }
        return (lb.average() + rb.average()) / 2
    }

    @TestFactory
    fun `reading in another way is almost the same`() = readers.keys.filter { it != "Scanner" }.map { reader ->
        dynamicTest(reader) {
            val scanner = program("Scanner", "System.out", "a * b + 1")
            val same = similarity(scanner, program(reader, "System.out", "a * b + 1"))
            val other = similarity(scanner, program("Scanner", "System.out", "a + b * 2"))
            assertTrue(same >= 0.9, "$same")
            assertTrue(same > other, "$same is not more than $other")
        }
    }

    @TestFactory
    fun `computing something else is not the same`() = readers.keys.map { reader ->
        dynamicTest(reader) {
            val l = program(reader, "System.out", "a * b + 1")
            val r = program(reader, "System.out", "a - b * 3")
            assertTrue(similarity(l, r) < 0.95)
        }
    }

    @TestFactory
    fun `writing in another way is the same`() = readers.keys.map { reader ->
        dynamicTest(reader) {
            assertEquals(1.0, similarity(program(reader, "System.out", "a * b + 1"), program(reader, "PrintWriter", "a * b + 1")), 1e-9)
        }
    }
}
