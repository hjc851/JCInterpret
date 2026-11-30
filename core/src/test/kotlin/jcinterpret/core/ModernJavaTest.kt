package jcinterpret.core

import jcinterpret.testkit.Programs
import org.junit.jupiter.api.TestFactory

/** What has been added to the language since Java 8, up to Java 25. */
class ModernJavaTest {

    private fun program(name: String, body: String, types: String = "", members: String = "", fields: String = "int r") =
        Programs.concrete(name, "import java.util.*; import java.util.function.*;\n$types\npublic class T { static $fields; $members public static void main(String[] a) { $body } }", release = 25)

    private val int = Int::class.javaPrimitiveType!!

    private fun symbolic(name: String, body: String, types: String = "", members: String = "", paths: Int? = null) =
        Programs.symbolic(name, "$types public class T { static int r; $members public static void main(int n) { $body } }", listOf(int),
            listOf(-5, 0, 1, 2, 3, 7).map { listOf<Any?>(it) }, paths = paths, release = 25)

    @TestFactory
    fun `small additions`() = listOf(
        program("var", "var x = 5; var s = \"a\"; r = x;"),
        program("var in for", "int n = 0; for (var i = 0; i < 3; i++) n += i; for (var v : new int[] {1, 2}) n += v; r = n;"),
        program("var in lambda", "IntBinaryOperator f = (var x, var y) -> x * 10 + y; r = f.applyAsInt(3, 4);"),
        program("private interface methods", "r = new C().m() * 10 + I.s();", "interface I { private int p() { return 4; } private static int q() { return 5; } default int m() { return p(); } static int s() { return q(); } } class C implements I { }"),
        program("anonymous diamond", "B<Integer> b = new B<>(4) { int m() { return v + 1; } }; r = b.m();", "abstract class B<X> { X v; B(X v) { this.v = v; } abstract int m(); }"),
        program("resource declared beforehand", "C c = new C(); try (c) { r = 1; }", "class C implements AutoCloseable { public void close() { T.r = T.r * 10 + 2; } }"),
        program("two resources declared beforehand", "C c = new C(1), d = new C(2); try (c; d; C e = new C(3)) { r = 9; }", "class C implements AutoCloseable { int v; C(int v) { this.v = v; } public void close() { T.r = T.r * 10 + v; } }"),
        program("resource beforehand and exception", "C c = new C(); try (c) { throw new RuntimeException(); } catch (RuntimeException e) { r = r * 10 + 2; }", "class C implements AutoCloseable { public void close() { T.r = 1; } }"),
        program("text block", "r = \"\"\"\n  a\n    \"b\" \\\n  c\\td\n  \"\"\";", fields = "String r"),
        program("text block concatenated", "r = \"x\" + \"\"\"\n  a\n  \"\"\" + 1;", fields = "String r"),
        program("static members of inner classes", "r = new T().new N().v();", members = "class N { static int k = 4; static int f() { return k; } int v() { return f() + 1; } }"),
        program("local interface and enum", "interface I { int m(); } enum E { A, B } I i = () -> E.B.ordinal(); r = i.m();"),
        program("unnamed variables", "int n = 0; for (int _ : new int[] {1, 2}) n++; try { throw new RuntimeException(); } catch (RuntimeException _) { n += 10; } IntBinaryOperator f = (_, y) -> y; int _ = n++; r = n + f.applyAsInt(1, 100);"),
        program("unnamed lambda parameters", "IntBinaryOperator f = (_, _) -> 7; r = f.applyAsInt(1, 2);"),
        program("statements before super", "r = new C(3).v;", "class B { int v; B(int v) { this.v = v; } } class C extends B { C(int x) { int y = x * 2; if (y > 100) throw new RuntimeException(); super(y + 1); } }"),
        program("fields assigned before super", "r = new C(4).seen;", "class B { int seen; B() { seen = m(); } int m() { return 1; } } class C extends B { int f; C(int x) { f = x; super(); } int m() { return f; } }"),
        program("initialisers run after super", "new C();", "class B { B() { T.r = T.r * 10 + 2; } } class C extends B { int f = g(); static int g() { return T.r = T.r * 10 + 3; } C() { T.r = 1; super(); T.r = T.r * 10 + 4; } }"),
        program("statements before this", "r = new C(3).v;", "class C { int v; C(int a, int b) { v = a * 10 + b; } C(int x) { int y = x + 1; this(x, y); } }")
    )

    @TestFactory
    fun `switch expressions`() = listOf(
        program("arrows", "int k = 2; r = switch (k) { case 1 -> 10; case 2 -> 20; default -> 30; };"),
        program("several labels", "int k = 3; r = switch (k) { case 1, 2 -> 10; case 3, 4 -> 20; default -> 30; };"),
        program("default", "int k = 9; r = switch (k) { case 1 -> 10; default -> 30; };"),
        program("yield", "int k = 2; r = switch (k) { case 2 -> { int z = 5; yield z * 4; } default -> 0; };"),
        program("colons and fallthrough", "int k = 1; r = switch (k) { case 1: case 2: int z = 4; yield z; default: yield 0; };"),
        program("colons fall into code", "int n = 0, k = 1; r = switch (k) { case 1: n += 1; case 2: n += 10; yield n; default: yield 0; };"),
        program("arrow statement does not fall through", "int k = 1; switch (k) { case 1 -> r = 10; case 2 -> r = 20; default -> r = 30; }"),
        program("arrow statement block", "int k = 1; switch (k) { case 1 -> { r = 10; if (k == 1) break; r = 11; } default -> r = 30; }"),
        program("arrow throws", "int k = 1; try { r = switch (k) { case 1 -> throw new IllegalStateException(); default -> 1; }; } catch (IllegalStateException e) { r = 2; }"),
        program("strings", "String s = \"b\"; r = switch (s) { case \"a\" -> 1; case \"b\" -> 2; default -> 3; };"),
        program("enum without default", "E e = E.B; r = switch (e) { case A -> 1; case B -> 2; };", "enum E { A, B }"),
        program("qualified enum constant", "E e = E.B; r = switch (e) { case E.A -> 1; case E.B -> 2; };", "enum E { A, B }"),
        program("as an operand", "int k = 1; r = 100 + switch (k) { case 1 -> 10; default -> 0; } + k;"),
        program("as an argument", "r = f(1, switch (2) { case 2 -> 5; default -> 0; });", members = "static int f(int a, int b) { return a * 10 + b; }"),
        program("nested", "int k = 1; r = switch (k) { case 1 -> switch (k + 1) { case 2 -> 7; default -> 8; }; default -> 9; };"),
        program("result is converted", "int k = 1; r = switch (k) { case 1 -> 1; default -> 2.5; };", fields = "double r"),
        program("result is boxed", "int k = 1; Object o = switch (k) { case 1 -> 5; default -> \"a\"; }; r = o instanceof Integer i ? i : -1;"),
        program("yield from a loop", "r = switch (1) { case 1 -> { for (int i = 0; ; i++) if (i == 3) yield i; } default -> 0; };"),
        program("yield through finally", "r = 0; int k = switch (1) { case 1 -> { try { yield 5; } finally { r = r + 1; } } default -> 0; }; r = r * 10 + k;"),
        program("yield keeps operands", "int x = 3; r = x * 100 + switch (x) { case 3 -> { int y = 1; while (true) { if (y++ > 2) yield y; } } default -> 0; } * 2;"),
        program("in a lambda", "IntUnaryOperator f = x -> switch (x) { case 1 -> 10; default -> x; }; r = f.applyAsInt(1) + f.applyAsInt(5);"),
        program("lambda inside", "IntUnaryOperator f = switch (1) { case 1 -> x -> x + 1; default -> x -> x; }; r = f.applyAsInt(4);"),
        program("return in lambda inside", "r = switch (1) { case 1 -> { Supplier<Integer> s = () -> { return 5; }; yield s.get(); } default -> 0; };"),
        program("as a condition", "if (switch (1) { case 1 -> true; default -> false; }) r = 1; else r = 2;"),
        program("returned", "r = f(2);", members = "static int f(int k) { return switch (k) { case 2 -> { if (k > 1) yield 4; yield 5; } default -> 0; }; }")
    )

    @TestFactory
    fun patterns() = listOf(
        program("instanceof", "Object o = 5; if (o instanceof Integer i) r = i + 1; else r = -1;"),
        program("instanceof fails", "Object o = \"a\"; if (o instanceof Integer i) r = i; else r = -1;"),
        program("instanceof null", "Object o = null; r = o instanceof String s ? 1 : 2;"),
        program("with a condition", "Object o = 5; if (o instanceof Integer i && i > 3) r = i; else r = -1;"),
        program("negated, in scope afterwards", "r = f(5) * 10 + f(\"a\");", members = "static int f(Object o) { if (!(o instanceof Integer i)) return 1; return i + 1; }"),
        program("or of a negation", "Object o = 5; if (!(o instanceof Integer i) || i < 3) r = -1; else r = i;"),
        program("in scope after a loop", "Object o = \"a\"; int n = 0; while (!(o instanceof Integer i)) { n++; o = n; } r = i * 10 + n;"),
        program("in a loop condition", "Object o = 3; int n = 0; while (o instanceof Integer i && i > 0) { n += i; o = i - 1; } r = n;"),
        program("in a for", "int n = 0; for (Object o = 3; o instanceof Integer i && i > 0; o = i - 1) n = n * 10 + i; r = n;"),
        program("same name twice", "Object o = 5, p = \"a\"; if (o instanceof Integer x) r = x; if (p instanceof String x) r = r * 10 + 1;"),
        program("a local of the same name later", "Object o = 5; if (o instanceof Integer x) { r = x; } { int x = 7; r = r * 10 + x; }"),
        program("a field of the same name", "r = new T().go(5);", members = "int x = 3; int go(Object o) { int n = 0; if (o instanceof Integer x) n = x; return n * 10 + x; }"),
        program("pattern variable is assigned", "Object o = 5; if (o instanceof Integer i) { i = i + 1; r = i; }"),
        program("captured by a lambda", "Object o = 5; if (o instanceof Integer i) { Supplier<Integer> s = () -> i + 1; r = s.get(); }"),
        program("captured by a class", "Object o = 5; if (o instanceof Integer i) { r = new Object() { int m() { return i + 1; } }.m(); }"),
        program("in recursion", "r = f(4);", members = "static int f(Object o) { if (o instanceof Integer i && i > 0) { int below = f(i - 1); return below * 10 + i; } return 0; }"),
        program("ternary", "Object o = \"a\"; r = o instanceof Integer i ? i : o instanceof String s ? 2 : 3;"),
        program("final", "Object o = 5; if (o instanceof final Integer i) r = i;"),
        program("generic", "List<Object> l = new ArrayList<>(); Object o = new B<>(4); if (o instanceof B<?> b) r = b.v instanceof Integer i ? i : 0;", "class B<X> { X v; B(X v) { this.v = v; } }"),
        program("array", "Object o = new int[] {4, 5}; if (o instanceof int[] x) r = x[1] * 10 + x.length;")
    )

    @TestFactory
    fun `pattern switches`() = listOf(
        program("types", "r = f(5) * 100 + f(\"a\") * 10 + f(2L);", members = "static int f(Object o) { return switch (o) { case Integer i -> i; case String s -> 2; default -> 3; }; }"),
        program("guard", "r = f(5) * 10 + f(2);", members = "static int f(Object o) { return switch (o) { case Integer i when i > 3 -> 1; case Integer i -> i; default -> 3; }; }"),
        program("guard with effects", "r = f(5);", members = "static int n; static boolean g(int d) { n = n * 10 + d; return d == 2; } static int f(Object o) { return switch (o) { case Integer i when g(1) -> 0; case Integer i when g(2) -> n; default -> -1; }; }"),
        program("more guards than loop iterations", "r = f(13);", members = "static int f(Object o) { return switch (o) { ${(0..14).joinToString(" ") { "case Integer i when i == $it -> ${it * 10};" }} default -> -1; }; }"),
        program("null", "r = f(null) * 10 + f(1);", members = "static int f(Object o) { return switch (o) { case null -> 4; case Integer i -> 5; default -> 6; }; }"),
        program("null with default", "r = f(null) * 10 + f(\"a\");", members = "static int f(Object o) { return switch (o) { case Integer i -> 5; case null, default -> 6; }; }"),
        program("null without a case", "try { r = f(null); } catch (NullPointerException e) { r = 9; }", members = "static int f(Object o) { return switch (o) { case Integer i -> 5; default -> 6; }; }"),
        program("total pattern does not match null", "try { r = f(null); } catch (NullPointerException e) { r = 9; }", members = "static int f(Object o) { return switch (o) { case Integer i -> 5; case Object x -> 6; }; }"),
        program("sealed", "r = f(new A(3)) * 10 + f(new B());", "sealed interface S permits A, B { } final class A implements S { int v; A(int v) { this.v = v; } } final class B implements S { }", "static int f(S s) { return switch (s) { case A a -> a.v; case B b -> 4; }; }"),
        program("statement", "Object o = \"a\"; switch (o) { case Integer i -> r = i; case String s -> r = 2; default -> r = 3; }"),
        program("statement with colons", "Object o = \"a\"; switch (o) { case Integer i: r = i; break; case String s: r = 2; break; default: r = 3; }"),
        program("constants and patterns", "r = f(1) * 100 + f(50) * 10 + f(5);", members = "static int f(Integer x) { return switch (x) { case 1 -> 7; case Integer i when i > 10 -> 8; case Integer i -> 9; }; }"),
        program("strings and patterns", "r = f(\"a\") * 10 + f(\"b\");", members = "static int f(String x) { return switch (x) { case \"a\" -> 7; case String s when s.equals(\"b\") -> 8; case String s -> 9; }; }"),
        program("enum and patterns", "r = f(E.A) * 10 + f(E.B);", "enum E { A, B }", "static int f(E x) { return switch (x) { case A -> 7; case E e when e.ordinal() == 1 -> 8; case E e -> 9; }; }"),
        program("enums of a sealed interface", "r = f(E.B) * 10 + f(new C());", "sealed interface S permits E, C { } enum E implements S { A, B } final class C implements S { }", "static int f(S s) { return switch (s) { case E.A -> 1; case E.B -> 2; case C c -> 3; }; }"),
        program("enum null", "r = f(null);", "enum E { A, B }", "static int f(E x) { return switch (x) { case A -> 7; case null -> 4; default -> 5; }; }"),
        program("string null", "r = f(null) * 10 + f(\"a\");", members = "static int f(String x) { return switch (x) { case null -> 4; case \"a\" -> 5; default -> 6; }; }"),
        program("unnamed alternatives", "r = f(1) * 100 + f(\"a\") * 10 + f(2.0);", members = "static int f(Object o) { return switch (o) { case Integer _, String _ -> 5; default -> 6; }; }"),
        program("variables do not leak between cases", "r = f(\"a\");", members = "static int x = 4; static int f(Object o) { return switch (o) { case Integer x -> x; case String s -> x; default -> 0; }; }"),
        program("record equality in switch", "Object o = new P(1, 2); r = switch (o) { case P p when p.equals(new P(1, 2)) -> 1; default -> 2; };", "record P(int x, int y) { }")
    )

    @TestFactory
    fun records() = listOf(
        program("accessors", "P p = new P(3, 4); r = p.x() * 10 + p.y();", "record P(int x, int y) { }"),
        program("fields", "r = new P(3).m();", "record P(int x) { int m() { return x + this.x; } }"),
        program("compact constructor", "r = new P(-3).x();", "record P(int x) { P { if (x < 0) x = 0; } }"),
        program("compact constructor returns early", "r = f();", "record P(int x) { P { if (x > 2) throw new IllegalArgumentException(); x = x + 1; } }", "static int f() { int n = new P(1).x(); try { new P(5); } catch (IllegalArgumentException e) { n += 10; } return n; }"),
        program("canonical constructor", "r = new P(3).x();", "record P(int x) { P(int x) { this.x = x * 2; } }"),
        program("other constructor", "r = new P().x();", "record P(int x) { P() { this(7); } }"),
        program("accessor overridden", "r = new P(3).x();", "record P(int x) { public int x() { return x * 10; } }"),
        program("static members", "r = P.of(4).x() + P.K;", "record P(int x) { static final int K = 5; static int n = 1; static P of(int v) { return new P(v * n); } }"),
        program("implements an interface", "I i = new P(4); r = i.x();", "interface I { int x(); } record P(int x) implements I { }"),
        program("generic", "P<Integer> p = new P<>(4); r = p.v() + 1;", "record P<X>(X v) { }"),
        program("varargs", "r = new P(1, 2, 3).v().length;", "record P(int... v) { }"),
        program("local", "int k = 2; record P(int x) { int m() { return x + 1; } } r = new P(k).m();"),
        program("nested", "r = new L(new P(1), new P(2)).b().x();", "record P(int x) { } record L(P a, P b) { }"),
        program("components are converted", "r = new P(3, 4).x() + \"\";", "record P(long x, Integer y) { }", fields = "String r"),
        program("equals", "r = (new P(3, \"a\").equals(new P(3, \"a\")) ? 1 : 0) + (new P(3, \"a\").equals(new P(4, \"a\")) ? 10 : 0) + (new P(3, \"a\").equals(null) ? 100 : 0);", "record P(int x, String y) { }"),
        program("equals of nested", "r = (new L(new P(1), E.A).equals(new L(new P(1), E.A)) ? 1 : 0) + (new L(new P(1), E.A).equals(new L(new P(1), E.B)) ? 10 : 0) + (new L(new P(1), E.A).equals(new L(new P(2), E.A)) ? 100 : 0);", "enum E { A, B } record P(int x) { } record L(P a, E e) { }"),
        program("equals of boxed and NaN", "r = (new P(5, 0.0 / 0.0).equals(new P(5, 0.0 / 0.0)) ? 1 : 2);", "record P(Integer x, double d) { }"),
        program("toString", "r = new P(3, \"a\").toString();", "record P(int x, String y) { }", fields = "String r"),
        program("in a string", "r = \"p=\" + new P(3, null);", "record P(int x, String y) { }", fields = "String r"),
        program("toString of nested", "r = \"\" + new L(new P(1), E.A);", "enum E { A } record P(int x) { } record L(P a, E e) { }", fields = "String r"),
        program("toString of no components", "r = \"\" + new P();", "record P() { }", fields = "String r"),
        program("toString overridden", "r = \"\" + new P(1);", "record P(int x) { public String toString() { return \"P!\"; } }", fields = "String r"),
        program("constructor reference", "IntFunction<P> f = P::new; r = f.apply(4).x();", "record P(int x) { }"),
        program("accessor reference", "ToIntFunction<P> f = P::x; r = f.applyAsInt(new P(4));", "record P(int x) { }"),
        program("captured by lambda in compact constructor", "r = new P(3).x();", "record P(int x) { P { int y = x; Supplier<Integer> s = () -> y * 2; x = s.get(); } }")
    )

    @TestFactory
    fun `record patterns`() = listOf(
        program("instanceof", "Object o = new P(3, 4); if (o instanceof P(int x, int y)) r = x * 10 + y;", "record P(int x, int y) { }"),
        program("instanceof fails", "Object o = \"a\"; r = o instanceof P(int x, int y) ? x : -1;", "record P(int x, int y) { }"),
        program("null", "P p = null; r = p instanceof P(int x, int y) ? x : -1;", "record P(int x, int y) { }"),
        program("var", "Object o = new P(3, 4); if (o instanceof P(var x, var y)) r = x * 10 + y;", "record P(int x, int y) { }"),
        program("nested", "Object o = new L(new P(1, 2), new P(3, 4)); if (o instanceof L(P(int w, int x), P(var y, var z))) r = w * 1000 + x * 100 + y * 10 + z;", "record P(int x, int y) { } record L(P a, P b) { }"),
        program("nested fails", "Object o = new L(\"a\"); r = o instanceof L(Integer i) ? i : -1;", "record L(Object v) { }"),
        program("component null matches total", "Object o = new L(null); r = o instanceof L(Object v) ? (v == null ? 1 : 2) : 3;", "record L(Object v) { }"),
        program("component null does not match type", "Object o = new L(null); r = o instanceof L(String v) ? 1 : 3;", "record L(Object v) { }"),
        program("nested record null", "Object o = new L(null); r = o instanceof L(P(int x)) ? x : 3;", "record P(int x) { } record L(P p) { }"),
        program("unnamed components", "Object o = new P(3, 4); if (o instanceof P(_, int y)) r = y;", "record P(int x, int y) { }"),
        program("unnamed type", "Object o = new P(3, 4); if (o instanceof P(int _, var y)) r = y;", "record P(int x, int y) { }"),
        program("generic", "Object o = new B<>(5); if (o instanceof B<?>(Integer i)) r = i;", "record B<X>(X v) { }"),
        program("generic inferred", "B<Integer> b = new B<>(5); if (b instanceof B<Integer>(var i)) r = i + 1;", "record B<X>(X v) { }"),
        program("switch", "r = f(new C(2)) * 100 + f(new S(3)) * 10 + f(new D(1, 4));", "sealed interface H { } record C(int r) implements H { } record S(int s) implements H { } record D(int w, int h) implements H { }", "static int f(H h) { return switch (h) { case C(int r) -> r; case S(var s) -> s; case D(int w, int q) -> w + q; }; }"),
        program("switch with guard", "r = f(new P(3, 3)) * 10 + f(new P(3, 4));", "record P(int x, int y) { }", "static int f(Object o) { return switch (o) { case P(int x, int y) when x == y -> 1; case P(int x, int y) -> x + y; default -> 0; }; }"),
        program("guards on primitive components", "r = f(new P(5, 2L)) * 10 + f(new P(1, 3L));", "record P(int x, long y) { }", "static int f(P p) { return switch (p) { case P(int x, long y) when x > 4 -> 1; case P(int x, long y) when y == 3 -> 2; case P(var x, var y) -> 3; }; }"),
        program("switch over nested types", "r = f(new L(1)) * 100 + f(new L(\"a\")) * 10 + f(new L(2.0));", "record L(Object v) { }", "static int f(L l) { return switch (l) { case L(Integer i) -> i; case L(String s) -> 2; case L(var o) -> 3; }; }"),
        program("accessor is used", "Object o = new P(3); if (o instanceof P(int x)) r = x;", "record P(int x) { public int x() { return x * 10; } }"),
        program("accessor throws", "Object o = new P(3); try { if (o instanceof P(int x)) r = x; } catch (MatchException e) { r = 9; }", "record P(int x) { public int x() { throw new IllegalStateException(); } }"),
        program("expression tree", "r = eval(new Add(new Num(2), new Mul(new Num(3), new Num(4))));", "sealed interface X { } record Num(int v) implements X { } record Add(X l, X r) implements X { } record Mul(X l, X r) implements X { }", "static int eval(X x) { return switch (x) { case Num(int v) -> v; case Add(X l, X r) -> eval(l) + eval(r); case Mul(X l, X r) -> eval(l) * eval(r); }; }")
    )

    @TestFactory
    fun symbolic() = listOf(
        symbolic("switch expression", "r = switch (n) { case 1 -> 10; case 2, 3 -> 20; default -> 30; };"),
        symbolic("switch expression yields", "r = switch (n) { case 1: case 2: yield n * 2; default: if (n > 5) yield 1; yield 2; };"),
        symbolic("switch as an operand", "r = 100 + switch (n) { case 1 -> n; default -> 5; } * 2;"),
        symbolic("arrow statement", "r = 0; switch (n) { case 1 -> r = 1; case 2 -> { r = 2; } default -> r = 3; }"),
        symbolic("branch in an arm", "r = switch (n & 1) { case 0 -> n > 2 ? 1 : 2; default -> n > 2 ? 3 : 4; };"),
        symbolic("pattern with a symbolic guard", "Object o = n; r = switch (o) { case Integer i when i > 2 -> 1; case Integer i -> 2; default -> 3; };"),
        symbolic("pattern with a condition", "Object o = n; if (o instanceof Integer i && i > 2) r = i; else r = 2;"),
        symbolic("record", "P p = new P(n, 2); r = p instanceof P(int x, int y) && x > y ? x : 2;", "record P(int x, int y) { }"),
        symbolic("record equality", "r = new P(n, 2).equals(new P(3, 2)) ? 1 : 2;", "record P(int x, int y) { }"),
        symbolic("compact constructor", "r = new P(n).x();", "record P(int x) { P { if (x < 0) x = 0; } }"),
        symbolic("early return of object", "Object o = n > 2 ? new A(n) : new B(); r = switch (o) { case A(int v) -> v; case B b -> 4; default -> 5; };", "record A(int v) { } record B() { }"),
        symbolic("statements before super", "r = new C(n).v;", "class B { int v; B(int v) { this.v = v; } } class C extends B { C(int x) { int y = x > 2 ? x : 2; super(y); } }")
    )
}
