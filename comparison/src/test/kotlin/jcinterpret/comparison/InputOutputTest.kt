package jcinterpret.comparison

import jcinterpret.comparison.iterative.InputOutput
import jcinterpret.comparison.iterative.IterativeGraphComparator
import jcinterpret.comparison.iterative.Kinds
import jcinterpret.comparison.iterative.PreparedGraph
import jcinterpret.core.ExecutionConfig
import jcinterpret.graph.execution.ExecutionGraphBuilder
import jcinterpret.signature.QualifiedMethodSignature
import jcinterpret.testkit.InterpreterHarness
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** How a program reads and writes makes little difference to how similar it is, and what it computes does. */
class InputOutputTest {
    private val config = ExecutionConfig(maxLoopExecutions = 3, maxRecursiveCalls = 2, maxPaths = 50, endlessInput = true, systemProperties = mapOf("ONLINE_JUDGE" to "true"), typicalInput = true)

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
        ),
        // Reads from a file unless judged, and multiplies by ten with shifts
        "a reader of bytes, when judged" to Pair(
            "if (System.getProperty(\"ONLINE_JUDGE\") == null) in = new FileInputStream(\"input.txt\"); int a = readInt(), b = readInt();",
            "static InputStream in = System.in; static byte[] buf = new byte[64]; static int at, count; " +
                "static int readInt() throws IOException { while (true) { if (at == count) { at = 0; count = in.read(buf); if (count == -1) return -1; } if (buf[at] > ' ') break; at++; } " +
                "int n = 0; while (true) { while (at < count) { if (buf[at] > ' ') { n = (n << 3) + (n << 1); n += buf[at++] - '0'; } else { at++; return n; } } " +
                "count = in.read(buf); if (count == -1) return n; at = 0; } }"
        ),
        // Reads a byte at a time from the stream
        "a reader of single bytes" to Pair(
            "int a = readInt(), b = readInt();",
            "static int readInt() throws IOException { int c = System.in.read(); while (c <= ' ') c = System.in.read(); boolean neg = c == '-'; if (neg) c = System.in.read(); " +
                "int n = 0; while (c >= '0' && c <= '9') { n = n * 10 + c - '0'; c = System.in.read(); } return neg ? -n : n; }"
        ),
        // Looks up the digits in a table
        "a reader of bytes, by a table" to Pair(
            "int a = readInt(), b = readInt();",
            "static byte[] buf = new byte[64]; static int at, count; static int[] digits = new int[58]; " +
                "static { for (int i = 48; i < 58; i++) digits[i] = i - 48; } " +
                "static int read() throws IOException { if (at == count) { at = 0; count = System.in.read(buf); if (count <= 0) return -1; } return buf[at++]; } " +
                "static int readInt() throws IOException { int c = read(); while (c <= ' ') c = read(); int n = 0; while (c >= '0') { n = n * 10 + digits[c]; c = read(); } return n; }"
        )
    )

    /** Those that do not also work out something else, as filling a table does, which makes them less alike. */
    private val alike = readers.keys - "a reader of bytes, by a table"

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
    fun `reading in another way is almost the same`() = alike.filter { it != "Scanner" }.map { reader ->
        dynamicTest(reader) {
            val scanner = program("Scanner", "System.out", "a * b + 1")
            val same = similarity(scanner, program(reader, "System.out", "a * b + 1"))
            val other = similarity(scanner, program("Scanner", "System.out", "a + b * 2"))
            assertTrue(same >= 0.9, "$same")
            assertTrue(same > other, "$same is not more than $other")
        }
    }

    @Test
    fun `what a table gives for a byte is read`() {
        val (read, members) = readers.getValue("a reader of bytes, by a table")
        val source = "import java.io.*; public class T { $members public static void main(String[] args) throws IOException { $read System.out.println(a * b + 1); } }"
        val reads = InterpreterHarness.run("T", source, config = config).map { trace ->
            InputOutput.normalise(ExecutionGraphBuilder.build("g", trace).data).nodes.count { (it.content as? QualifiedMethodSignature)?.declaringClassSignature?.className == "<input>" }
        }
        // Where no digit is found the number is 0, which is not read
        assertEquals(2, reads.max(), "$reads")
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
