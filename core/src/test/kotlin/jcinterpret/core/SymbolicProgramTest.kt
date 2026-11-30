package jcinterpret.core

import jcinterpret.testkit.Phase
import jcinterpret.testkit.Phase.*
import jcinterpret.testkit.Programs
import org.junit.jupiter.api.TestFactory

/** Every input must satisfy exactly one explored path, which must agree with the real JVM. */
class SymbolicProgramTest {

    private val ints = listOf(-5, -1, 0, 1, 2, 3, 4, 7).map { listOf<Any?>(it) }
    private val pairs = listOf(-1, 0, 1, 5).flatMap { x -> listOf(-1, 0, 1, 5).map { y -> listOf<Any?>(x, y) } }
    private val flags = listOf(true, false).flatMap { x -> listOf(true, false).map { y -> listOf<Any?>(x, y) } }
    private val int = Int::class.javaPrimitiveType!!
    private val bool = Boolean::class.javaPrimitiveType!!

    private fun one(name: String, body: String, fixedBy: Phase? = null, paths: Int? = null, inputs: List<List<Any?>> = ints, members: String = "") =
        Programs.symbolic(name, "public class T { static int r; $members public static void main(int n) { $body } }", listOf(int), inputs, fixedBy, paths = paths)

    private fun two(name: String, body: String, fixedBy: Phase? = null, paths: Int? = null) =
        Programs.symbolic(name, "public class T { static int r; public static void main(int x, int y) { $body } }", listOf(int, int), pairs, fixedBy, paths = paths)

    private fun logic(name: String, body: String, fixedBy: Phase? = null) =
        Programs.symbolic(name, "public class T { static int r; public static void main(boolean x, boolean y) { $body } }", listOf(bool, bool), flags, fixedBy)

    @TestFactory
    fun branches() = listOf(
        one("if", "r = 0; if (n > 2) r = 1;", paths = 2),
        one("if else", "if (n > 2) r = 1; else r = 2;", paths = 2),
        one("ternary", "r = n > 2 ? 1 : 2;", paths = 2),
        one("independent ifs", "r = 0; if (n > 0) r += 1; if (n > 2) r += 10;"),
        one("repeated condition", "r = 0; if (n > 0) r += 1; if (n > 0) r += 10;", paths = 2),
        one("negated condition", "r = 0; if (n > 0) r += 1; if (!(n > 0)) r += 10;", paths = 2),
        one("equality", "if (n == 2) r = 1; else r = 2;"),
        one("inequality", "if (n != 2) r = 1; else r = 2;"),
        one("no branch", "r = n + 1;", paths = 1),
        one("symbolic arithmetic", "r = (n + 3) * 2 - n;", paths = 1),
        one("branch in callee", "r = f(n);", members = "static int f(int x) { if (x > 2) return 1; return 2; }"),
        one("fork keeps heap separate", "int[] a = {1}; if (n > 2) a[0] = 5; r = a[0];"),
        one("fork keeps fields separate", "T t = new T(); if (n > 2) t.f = 5; r = t.f;", members = "int f = 1;"),
        one("fork keeps statics separate", "r = 0; if (n > 2) r = 5; r = r + 1;")
    )

    @TestFactory
    fun connectives() = listOf(
        two("and", "if (x > 0 && y > 0) r = 1; else r = 2;"),
        two("or", "if (x > 0 || y > 0) r = 1; else r = 2;"),
        two("mixed", "if (x > 0 || y > 0 && x < y) r = 1; else r = 2;"),
        logic("boolean and", "if (x && y) r = 1; else r = 2;"),
        logic("boolean or", "if (x || y) r = 1; else r = 2;"),
        logic("boolean xor", "if (x ^ y) r = 1; else r = 2;"),
        logic("not", "if (!x) r = 1; else r = 2;"),
        two("short-circuit side effect", "int i = 0; if (x > 0 && i++ == 0 && y > 0) r = i; else r = 10 + i;"),
        two("division guarded", "if (y != 0 && x / y > 0) r = 1; else r = 2;")
    )

    @TestFactory
    fun switches() = listOf(
        one("switch", "switch (n) { case 1: r = 10; break; case 2: r = 20; break; default: r = 99; break; }"),
        one("without default", "r = 0; switch (n) { case 1: r = 10; break; case 2: r = 20; break; }"),
        one("fallthrough", "int k = 0; switch (n) { case 1: k += 1; case 2: k += 10; break; default: k += 100; } r = k;"),
        one("default first", "switch (n) { default: r = 99; break; case 1: r = 10; break; }")
    )

    // Inputs stay below the default bound of 10 iterations, past which a path is truncated
    @TestFactory
    fun loops() = listOf(
        one("for", "int k = 0; for (int i = 0; i < n; i++) k += 2; r = k;"),
        one("while", "int k = 0; while (k < n) k++; r = k;"),
        one("do while", "int k = 0; do { k++; } while (k < n); r = k;"),
        one("branch inside concrete for", "int k = 0; for (int i = 0; i < 3; i++) { if (n > i) k += 100; k++; } r = k;"),
        one("branch inside foreach", "int k = 0; for (int v : new int[] {1, 2, 3}) { if (n > v) k += 100; k++; } r = k;"),
        one("branch inside long for", "int k = 0; for (int i = 0; i < 9; i++) { if (i == 5 && n > 2) k += 100; k++; } r = k;"),
        one("break on symbolic", "int k = 0; for (int i = 0; i < 5; i++) { if (i == n) break; k++; } r = k;"),
        one("continue on symbolic", "int k = 0; for (int i = 0; i < 5; i++) { if (i == n) continue; k++; } r = k;"),
        Programs.symbolic(
            "array length bound",
            "public class T { static int r; public static void main(String[] a) { int k = 0; for (int i = 0; i < a.length; i++) k++; r = k; } }",
            listOf(Array<String>::class.java),
            listOf(0, 1, 2, 3).map { listOf<Any?>(Array(it) { "x" }) }
        )
    )

    @TestFactory
    fun exceptions() = listOf(
        one("conditional throw", "try { if (n > 2) throw new RuntimeException(); r = 1; } catch (RuntimeException e) { r = 2; }"),
        one("uncaught on one path", "r = 1; if (n > 2) throw new IllegalStateException();"),
        one("finally after fork", "int k = 0; try { if (n > 2) k = 1; } finally { k += 10; } r = k;"),
        one("return in try", "r = f(n);", members = "static int g; static int f(int x) { try { if (x > 2) return 1; } finally { g = 5; } return 2; }")
    )

    private val doubles = listOf(-1.5, 0.0, 1.0, 2.5, Double.NaN, Double.POSITIVE_INFINITY).map { listOf<Any?>(it) }
    private val floats = listOf(-1.5f, 0f, 1f, 2.5f, Float.NaN).map { listOf<Any?>(it) }
    private val longs = listOf(-1L, 0L, 1L, Long.MAX_VALUE, Long.MIN_VALUE).map { listOf<Any?>(it) }

    private fun number(name: String, type: String, body: String) = when (type) {
        "double" -> Programs.symbolic("$name, $type", source(type, body), listOf(Double::class.javaPrimitiveType!!), doubles)
        "float" -> Programs.symbolic("$name, $type", source(type, body), listOf(Float::class.javaPrimitiveType!!), floats)
        else -> Programs.symbolic("$name, $type", source(type, body), listOf(Long::class.javaPrimitiveType!!), longs)
    }

    private fun source(type: String, body: String) = "public class T { static int r; public static void main($type x) { $body } }"

    // A comparison and its opposite are both false of NaN
    @TestFactory
    fun comparisons() = listOf("double", "float", "long").flatMap { type ->
        listOf("<", "<=", ">", ">=", "==", "!=").flatMap { op ->
            listOf(
                number("if $op", type, "if (x $op 1) r = 1; else r = 2;"),
                number("not $op", type, "if (!(x $op 1)) r = 1; else r = 2;"),
                number("while $op", type, "int n = 0; while (x $op 1 && n < 2) n++; r = n;")
            )
        } + listOf(
            number("less then at least", type, "if (x < 1) r = 1; else if (x >= 1) r = 2; else r = 3;"),
            number("greater then at most", type, "if (x > 1) r = 1; else if (x <= 1) r = 2; else r = 3;"),
            number("converted", type, "if ((int) x > 1) r = 1; else r = 2;")
        )
    }
}
