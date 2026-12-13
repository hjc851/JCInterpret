package jcinterpret.pipeline

import jcinterpret.comparison.iterative.Kinds
import jcinterpret.signature.SignatureParser
import jcinterpret.testkit.InterpreterHarness
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class SubmissionComparisonTest {
    @TempDir lateinit var directory: Path

    /** A class in which everyone is [usual] alike, other than the pairs given. */
    private fun scores(size: Int, usual: (Int) -> Double, vararg pairs: Triple<Int, Int, Double>): Array<DoubleArray> {
        val scores = Array(size) { i -> DoubleArray(size) { j -> usual(i + j) } }
        for ((i, j, score) in pairs) { scores[i][j] = score; scores[j][i] = score }
        return scores
    }

    private fun standOut(scores: Array<DoubleArray>, i: Int = 0, j: Int = 1) = SubmissionComparison.standOut(scores, i, j)

    /** What it is divided by for few others. */
    private fun few(others: Int) = 1 + 12.0 / (others * others)

    @Test
    fun `the same similarity can be unusual for one task and usual for another`() {
        val varied = { k: Int -> (k % 5) * 0.02 }
        assertTrue(standOut(scores(12, { 0.3 + varied(it) }, Triple(0, 1, 0.8)))!! > SubmissionComparison.UNUSUAL)
        assertTrue(standOut(scores(12, { 0.75 + varied(it) }, Triple(0, 1, 0.8)))!! < SubmissionComparison.UNUSUAL)
    }

    @Test
    fun `it is measured in deviations from the median`() {
        // Those of both with the others: 0.2, 0.4 and 0.6, so 0.4 with a deviation of 0.2
        val scores = scores(8, { 0.0 })
        for (k in 2..7) for (i in 0..1) { scores[i][k] = 0.2 + 0.2 * (k % 3); scores[k][i] = scores[i][k] }
        scores[0][1] = 1.0
        assertEquals(0.6745 * 0.6 / 0.2 / few(6), standOut(scores)!!, 1e-9)
    }

    @Test
    fun `both of a pair count, and scores among the others do not`() {
        val scores = scores(10, { 0.99 }, Triple(0, 1, 0.9))
        for (k in 2..9) { scores[0][k] = 0.3; scores[1][k] = 0.3 }
        val alike = standOut(scores)!!
        for (k in 2..9) scores[1][k] = 0.7
        assertTrue(standOut(scores)!! < alike)
        for (k in 2..9) { scores[0][k] = 0.7; scores[1][k] = 0.3 }
        assertTrue(standOut(scores)!! < alike)
        assertTrue(alike > SubmissionComparison.UNUSUAL)
    }

    @Test
    fun `a few copies of the same submission do not hide each other`() {
        val scores = scores(14, { 0.3 + (it % 4) * 0.02 }, Triple(0, 1, 0.9), Triple(0, 2, 0.9), Triple(1, 2, 0.9))
        for ((i, j) in listOf(0 to 1, 0 to 2, 1 to 2)) assertTrue(standOut(scores, i, j)!! > SubmissionComparison.UNUSUAL)
    }

    @Test
    fun `no deviation at all does not make everything unusual`() {
        assertEquals(0.6745 * 0.01 / 0.02 / few(8), standOut(scores(10, { 0.5 }, Triple(0, 1, 0.51)))!!, 1e-9)
    }

    @Test
    fun `the median is between the middle two`() {
        val scores = scores(7, { 0.0 }, Triple(0, 1, 1.0))
        (2..6).forEach { k -> scores[0][k] = k * 0.1 - 0.15; scores[1][k] = k * 0.1 - 0.05 + 0.04 }
        // 0.05 0.15 0.19 0.25 0.29 | 0.35 0.39 0.45 0.49 0.59, from the middle of which half are within 0.13
        assertEquals(0.6745 * (1.0 - 0.32) / 0.13 / few(5), standOut(scores)!!, 1e-9)
    }

    @Test
    fun `it does not matter in which order submissions are`() {
        val bodies = listOf("r = a.length;", "System.out.println(a[0]);", "r = a.length * 3 / 2;", "r = a[0].length();", "String s = \"x\" + a.length; System.out.print(s);", "int[] x = new int[4]; x[1] = 2; r = x[1];", "r = a.length + 1;", "System.out.println(\"x\");")
        val all = bodies.mapIndexed { i, body -> submission("s$i", body) }
        fun results(of: List<Submission>) = SubmissionComparison.compare(of).associate { setOf(it.first, it.second) to it.standOut!! }
        val forwards = results(all)
        val backwards = results(all.reversed())
        assertEquals(28, forwards.size)
        for ((pair, value) in forwards) assertEquals(value, backwards.getValue(pair), 1e-9)
        assertTrue(forwards.values.distinct().size > 3)
    }

    @Test
    fun `with fewer others it takes more to stand out`() {
        // Those of both with the others are 0.26 to 0.34 alike, so 0.3 with a deviation of 0.02, however many there are
        fun of(others: Int): Double {
            val scores = scores(others + 2, { 0.0 }, Triple(0, 1, 0.5))
            for (k in 2 until others + 2) for (i in 0..1) { scores[i][k] = 0.26 + 0.02 * (k % 5); scores[k][i] = scores[i][k] }
            return standOut(scores)!!
        }
        for (others in listOf(5, 10, 50)) assertEquals(0.6745 * 0.2 / 0.02 / few(others), of(others), 1e-9)
    }

    @Test
    fun `few submissions say nothing`() {
        assertNull(standOut(scores(6, { 0.3 }, Triple(0, 1, 1.0))))
        assertNotNull(standOut(scores(7, { 0.3 }, Triple(0, 1, 1.0))))
        assertFalse(PairResult("a", "b", 1.0, null).isUnusual)
        assertTrue(PairResult("a", "b", 1.0, 3.5).isUnusual)
        assertFalse(PairResult("a", "b", 1.0, 3.49).isUnusual)
    }

    private val kinds = Kinds()

    private fun submission(id: String, body: String): Submission {
        val method = SignatureParser("LT;main([Ljava/lang/String;)V").parseQualifiedMethodSignature()
        val file = directory.resolve("$id.traces")
        val traces = InterpreterHarness.run("T", "public class T { static int r; public static void main(String[] a) { $body } }")
        TraceStore.Writer(file, method).use { store -> traces.forEach { store.add(it) } }
        return Submission.load(id, listOf(file), kinds, 2)
    }

    @Test
    fun `submissions are compared by what they do`() {
        val original = submission("a", "int n = 0; for (String s : a) n += s.length(); r = n;")
        val renamed = submission("b", "int total = 0; for (String each : a) total += each.length(); r = total;")
        val other = submission("c", "System.out.println(System.getProperties()); r = a.length * 31 / 7;")

        assertEquals(1.0, SubmissionComparison.similarity(original, renamed), 1e-9)
        assertTrue(SubmissionComparison.similarity(original, other) < 0.7)
        assertEquals(SubmissionComparison.similarity(other, original), SubmissionComparison.similarity(original, other), 1e-9)

        val results = SubmissionComparison.compare(listOf(original, renamed, Submission("empty", emptyList()), other))
        assertEquals(listOf("a" to "b", "a" to "c", "b" to "c"), results.map { it.first to it.second })
        assertEquals(1.0, results[0].similarity, 1e-9)
        assertTrue(results.all { it.standOut == null })
    }

    @Test
    fun `graphs count for as many paths as they stand for`() {
        val l = submission("a", "r = a.length;").graphs.single().first
        val r = submission("b", "System.out.println(System.getProperties());").graphs.single().first
        val single = Submission("s", listOf(l to 1))
        val sim = jcinterpret.comparison.iterative.IterativeGraphComparator.similarity(l, r)
        assertEquals(((3 + sim) / 4 + 1) / 2, SubmissionComparison.similarity(Submission("m", listOf(l to 3, r to 1)), single), 1e-9)
    }
}
