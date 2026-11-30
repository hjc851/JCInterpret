package jcinterpret.core

import jcinterpret.testkit.Phase
import jcinterpret.testkit.Phase.*
import jcinterpret.testkit.Programs
import org.junit.jupiter.api.TestFactory

/** Programs without symbolic branching, compared with the real JVM. */
class ConcreteProgramTest {

    /** A program whose body is [body] and whose result fields are declared by [fields]. */
    private fun program(name: String, fields: String, body: String, fixedBy: Phase? = null, types: String = "", imports: String = "", members: String = "") =
        Programs.concrete(name, "$imports\n$types\npublic class T { static $fields; $members public static void main(String[] a) { $body } }", fixedBy)

    @TestFactory
    fun literals() = listOf(
        program("int", "int r", "r = 42;"),
        program("negative int", "int r", "r = -42;"),
        program("long", "long r", "r = 42L;"),
        program("double", "double r", "r = 1.5;"),
        program("float", "float r", "r = 1.5f;"),
        program("boolean", "boolean r", "r = true;"),
        program("null", "String r", "r = null;"),
        program("char", "char r", "r = 'x';", ENGINE),
        program("char in arithmetic", "int r", "char c = 'x'; r = c + 0;", ENGINE),
        program("escaped char", "char r", "r = '\\n';", ENGINE),
        program("string", "String r", "r = \"a\";", ENGINE),
        program("escaped string", "String r", "r = \"a\\tb\";", ENGINE),
        program("concatenation", "String r", "r = \"a\" + \"b\" + 1;", ENGINE),
        program("concatenation with null", "String r", "String s = null; r = \"a\" + s;", ENGINE),
        program("hex", "int r", "r = 0xFF;", ENGINE),
        program("octal", "int r", "r = 017;", ENGINE),
        program("binary", "int r", "r = 0b101;", ENGINE),
        program("underscores", "int r", "r = 1_000;", ENGINE),
        program("lower case long suffix", "long r", "r = 10l;", ENGINE),
        program("smallest int", "int r", "r = -2147483648;")
    )

    @TestFactory
    fun operators() = listOf(
        program("arithmetic", "int r", "int x = 7; r = (x + 3) * 2 - x / 2 % 3;"),
        program("extended operands", "int r", "int x = 1; r = x + 2 + 3 + 4;"),
        program("extended subtraction", "int r", "int x = 10; r = x - 1 - 2 - 3;"),
        program("long arithmetic", "long r", "long x = 4000000000L; r = x + 1;"),
        program("division by zero", "int r", "int x = 0; r = 1; r = 5 / x;", ENGINE),
        program("byte promotion", "int r", "byte x = 100, y = 100; r = x + y;"),
        program("int overflow", "int r", "int x = 2147483647; r = x + 1;"),
        program("comparison of large longs", "boolean r", "long x = 9007199254740993L, y = 9007199254740992L; r = x > y;", ENGINE),
        program("equality across types", "boolean r", "long x = 1L; r = x == 1;", ENGINE),
        program("widening assignment", "long r", "int i = 2147483647; long x = i; r = x + 1;", ENGINE),
        program("integer division stored as double", "double r", "r = 7 / 2;"),
        program("or", "boolean r", "boolean x = true, y = false; r = x || y;"),
        program("short-circuit and", "int r", "T s = null; if (s != null && s.f > 0) r = 1; else r = 2;", ENGINE, members = "int f;"),
        program("short-circuit or", "int r", "T s = null; if (s == null || s.f > 0) r = 1; else r = 2;", ENGINE, members = "int f;"),
        program("short-circuit side effect", "int r", "int i = 0; boolean b = false && i++ > 0; r = i;", ENGINE),
        program("bitwise or", "int r", "int x = 5; r = x | 2;", ENGINE),
        program("bitwise and", "int r", "int x = 6; r = x & 3;", ENGINE),
        program("bitwise xor", "int r", "int x = 6; r = x ^ 3;", ENGINE),
        program("complement", "int r", "int x = 6; r = ~x;", ENGINE),
        program("boolean xor", "boolean r", "boolean x = true; r = x ^ false;"),
        program("shift left", "int r", "int x = 1; r = x << 3;", ENGINE),
        program("shift right", "int r", "int x = -16; r = x >> 2;", ENGINE),
        program("unsigned shift", "int r", "int x = -16; r = x >>> 28;", ENGINE),
        program("unary plus", "int r", "int x = 6; r = +x;", ENGINE),
        program("unary minus", "int r", "int x = 6; r = -x;"),
        program("narrowing cast", "int r", "r = (int) 3.7;", ENGINE),
        program("cast changes division", "double r", "int x = 7; r = (double) x / 2;", ENGINE),
        program("byte cast", "int r", "int x = 200; r = (byte) x;", ENGINE),
        program("char cast", "char r", "int x = 97; r = (char) x;"),
        program("ternary", "int r", "int x = 3; r = x > 2 ? 1 : 2;"),
        program("post-increment", "int r, q", "int i = 1; q = i++; r = i;"),
        program("pre-increment", "int r, q", "int i = 1; q = ++i; r = i;"),
        program("compound assignment", "int r", "int i = 8; i += 4; i -= 2; i *= 3; i /= 4; i %= 4; r = i;"),
        program("compound bitwise", "int r", "int i = 8; i |= 3; i &= 10; i ^= 1; i <<= 2; i >>= 1; i >>>= 1; r = i;", ENGINE),
        program("compound assignment narrows", "int r", "int i = 5; i *= 1.5; r = i;", ENGINE),
        program("chained assignment", "int r, q", "r = q = 3;"),
        program("index evaluated once", "int r", "int[] x = new int[5]; int i = 0; x[i++] = 7; r = i;", ENGINE),
        program("compound index evaluated once", "int r", "int[] x = {1, 2, 3}; int i = 0; x[i++] += 7; r = i;", ENGINE),
        program("increment through array", "int r", "int[] x = {1, 2}; x[0]++; r = x[0];"),
        program("instanceof null", "boolean r", "Object o = null; r = o instanceof String;", ENGINE),
        program("instanceof", "boolean r", "Object o = \"a\"; r = o instanceof String;"),
        program("unboxing arithmetic", "int r", "Integer x = 4; Integer y = 5; r = x * y;"),
        program("reference equality", "boolean r", "Object o = new Object(); Object p = o; r = o == p;")
    )

    @TestFactory
    fun controlFlow() = listOf(
        program("if else", "int r", "int x = 3; if (x > 5) r = 1; else if (x > 2) r = 2; else r = 3;"),
        program("for", "int r", "int n = 0; for (int i = 0; i < 3; i++) n += i; r = n;"),
        program("for without update", "int r", "int n = 0; for (int i = 0; i < 3; ) { i++; n += i; } r = n;"),
        program("while", "int r", "int n = 0; while (n < 4) n++; r = n;"),
        program("do while", "int r", "int n = 9; do { n++; } while (n < 4); r = n;"),
        program("nested for", "int r", "int n = 0; for (int i = 0; i < 3; i++) for (int j = 0; j < 2; j++) n++; r = n;"),
        program("break", "int r", "int n = 0; for (int i = 0; i < 5; i++) { if (i == 2) break; n++; } r = n;"),
        program("continue in for", "int r", "int n = 0; for (int i = 0; i < 3; i++) { if (i == 1) continue; n++; } r = n;", ENGINE),
        program("continue in while", "int r", "int i = 0, n = 0; while (i < 3) { i++; if (i == 3) continue; n++; } r = n + 10 * i;", ENGINE),
        program("continue in do", "int r", "int i = 0; do { i++; if (i == 3) continue; } while (i < 3); r = i;", ENGINE),
        program("continue in foreach", "int r", "int n = 0; for (int v : new int[] {1, 2, 3}) { if (v == 2) continue; n += v; } r = n;"),
        program("inner break then outer continue", "int r", "int n = 0; for (int i = 0; i < 2; i++) { for (int j = 0; j < 5; j++) { break; } n++; if (n > 0) continue; n += 1000; } r = n;", ENGINE),
        program("labelled break", "int r", "int n = 0; o: for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) { if (j == 1) break o; n++; } r = n;"),
        program("labelled continue", "int r", "int n = 0; o: for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) { if (j == 1) continue o; n++; } r = n;", ENGINE),
        program("continue inside switch", "int r", "int n = 0; for (int i = 0; i < 3; i++) { switch (i) { case 1: continue; default: n++; } n += 10; } r = n;", ENGINE),
        program("switch", "int r", "int k = 1; switch (k) { case 1: r = 10; break; case 2: r = 20; break; default: r = 99; break; }", ENGINE),
        program("switch default", "int r", "int k = 7; switch (k) { case 1: r = 10; break; default: r = 99; break; }"),
        program("switch fallthrough", "int r", "int n = 0, k = 1; switch (k) { case 1: n += 1; case 2: n += 10; break; case 3: n += 100; } r = n;"),
        program("switch on negative", "int r", "int k = -1; switch (k) { case -1: r = 1; break; case 1: r = 2; break; }", ENGINE),
        program("switch on constant", "int r", "int k = 2; switch (k) { case K: r = 1; break; default: r = 2; }", ENGINE, members = "static final int K = 2;"),
        program("switch on string", "int r", "String s = \"b\"; switch (s) { case \"a\": r = 1; break; case \"b\": r = 2; break; }", ENGINE),
        program("switch on char", "int r", "char c = 'b'; switch (c) { case 'a': r = 1; break; case 'b': r = 2; break; }", ENGINE),
        program("switch on enum", "int r", "E e = E.B; switch (e) { case A: r = 1; break; case B: r = 2; break; }", ENGINE, types = "enum E { A, B }"),
        program("foreach array", "int r", "int n = 0; for (int v : new int[] {1, 2, 3}) n += v; r = n;"),
        program("synchronized", "int r", "synchronized (T.class) { r = 1; }", ENGINE),
        program("recursion", "int r", "r = f(4);", members = "static int f(int n) { return n == 0 ? 1 : n * f(n - 1); }"),
        program("return from loop", "int r", "r = f();", members = "static int f() { for (int i = 0; i < 5; i++) if (i == 3) return i; return -1; }")
    )

    @TestFactory
    fun exceptions() = listOf(
        program("catch", "int r", "try { throw new RuntimeException(); } catch (IllegalStateException e) { r = 1; } catch (RuntimeException e) { r = 2; }"),
        program("catch from callee", "int r", "try { f(); r = 1; } catch (RuntimeException e) { r = 2; }", members = "static void f() { throw new RuntimeException(); }"),
        program("uncaught", "int r", "r = 1; throw new IllegalStateException();"),
        program("unloaded handler type", "int r", "r = 1; try { throw new IllegalArgumentException(); } catch (java.nio.BufferOverflowException e) { r = 2; }", ENGINE),
        program("finally", "int r", "int n = 0; try { n += 1; } finally { n += 10; } r = n;"),
        program("finally after catch", "int r", "int n = 0; try { throw new RuntimeException(); } catch (RuntimeException e) { n += 1; } finally { n += 10; } r = n;"),
        program("finally on return", "int r", "f();", ENGINE, members = "static int f() { try { return 1; } finally { r = 42; } }"),
        program("finally overrides return", "int r", "r = f();", ENGINE, members = "static int f() { try { return 1; } finally { return 2; } }"),
        program("finally on throw", "int r", "try { f(); } catch (RuntimeException e) { }", ENGINE, members = "static void f() { try { throw new RuntimeException(); } finally { r = 42; } }"),
        program("finally on break", "int r", "int n = 0; for (int i = 0; i < 3; i++) { try { break; } finally { n++; } } r = n;", ENGINE),
        program("multi-catch", "int r", "try { throw new IllegalStateException(); } catch (IllegalArgumentException | IllegalStateException e) { r = 1; }"),
        program("try with resources", "int r", "try (C c = new C()) { r = 1; }", ENGINE, types = "class C implements AutoCloseable { public void close() { T.r = T.r + 10; } }"),
        program("null pointer caught", "int r", "T t = null; try { r = t.f; } catch (NullPointerException e) { r = 2; }", ENGINE, members = "int f;"),
        program("arithmetic caught", "int r", "int z = 0; try { r = 1 / z; } catch (ArithmeticException e) { r = 2; }", ENGINE),
        program("bounds caught", "int r", "int[] x = new int[2]; try { r = x[2]; } catch (ArrayIndexOutOfBoundsException e) { r = 2; }", ENGINE),
        program("bad cast caught", "int r", "Object o = \"a\"; try { Integer i = (Integer) o; r = 1; } catch (ClassCastException e) { r = 2; }", ENGINE),
        program("scope is left by break", "int r", "r = 0; for (int i = 0; i < 1; i++) { try { break; } catch (RuntimeException e) { r = 1; } } throw new RuntimeException();", ENGINE)
    )

    @TestFactory
    fun arrays() = listOf(
        program("initialiser", "int r", "int[] x = {1, 2, 3}; r = x[1];"),
        program("declared length", "int r", "int[] x = new int[10]; r = x.length;", ENGINE),
        program("length after store", "int r", "int[] x = new int[10]; x[0] = 1; r = x.length;", ENGINE),
        program("initialiser length", "int r", "int[] x = {1, 2, 3}; r = x.length;"),
        program("default elements", "int r", "int[] x = new int[2]; r = x[1];", ENGINE),
        program("default references", "boolean r", "String[] x = new String[2]; r = x[1] == null;", ENGINE),
        program("two dimensions", "int r", "int[][] x = new int[2][3]; x[1][2] = 5; r = x[1][2] + x[1].length + x.length;", ENGINE),
        program("nested initialiser", "int r", "int[][] x = {{1, 2}, {3, 4}}; r = x[1][0];"),
        program("varargs", "int r", "r = f(1, 2, 3);", members = "static int f(int... v) { int n = 0; for (int x : v) n += x; return n; }"),
        program("varargs after a parameter", "int r", "r = f(9, 2, 3);", ENGINE, members = "static int f(int k, int... v) { return v[0]; }"),
        program("varargs given an array", "int r", "r = f(new int[] {4, 5});", ENGINE, members = "static int f(int... v) { return v[1]; }"),
        program("varargs empty", "int r", "r = f();", ENGINE, members = "static int f(int... v) { return v.length; }"),
        program("loop fills array", "int r", "int[] x = new int[3]; for (int i = 0; i < x.length; i++) x[i] = i; r = x[2];", ENGINE)
    )

    @TestFactory
    fun classes() = listOf(
        program("constructor", "int r", "r = new P(3).v;", types = "class P { int v; P(int v) { this.v = v; } }"),
        program("field initialiser", "int r", "r = new P().v;", types = "class P { int v = 5; }"),
        program("default field", "int r", "r = new P().v;", ENGINE, types = "class P { int v; }"),
        program("instance initialiser", "int r", "r = new P().v;", types = "class P { int v; { v = 5; } }"),
        program("this constructor", "int r", "r = new P().v;", types = "class P { int v; P() { this(4); } P(int v) { this.v = v; } }"),
        program("initialisers run once", "int r", "new P(); r = P.n;", types = "class P { static int n = 0; int v = ++n; P() { this(4); } P(int x) { } }"),
        program("inherited initialiser", "int r", "r = new C().f;", ENGINE, types = "class B { int f = 5; } class C extends B { }"),
        program("implicit super constructor", "int r", "r = new C().f;", ENGINE, types = "class B { int f; B() { f = 5; } } class C extends B { }"),
        program("explicit super constructor", "int r", "r = new C().f;", types = "class B { int f; B(int x) { f = x; } } class C extends B { C() { super(6); } }"),
        program("initialisers follow super", "int r", "r = new C().v;", ENGINE, types = "class B { int f; B() { f = 5; } } class C extends B { int v = f + 1; }"),
        program("override", "int r", "B b = new C(); r = b.m();", types = "class B { int m() { return 1; } } class C extends B { int m() { return 2; } }"),
        program("inherited method", "int r", "r = new C().m();", types = "class B { int m() { return 1; } } class C extends B { }"),
        program("interface met by superclass", "int r", "r = new C().m();", ENGINE, types = "interface I { int m(); } class B { public int m() { return 5; } } class C extends B implements I { }"),
        program("interface call", "int r", "I i = new C(); r = i.m();", types = "interface I { int m(); } class C implements I { public int m() { return 5; } }"),
        program("default method", "int r", "r = new C().m();", types = "interface I { default int m() { return 5; } } class C implements I { }"),
        program("static interface method", "int r", "r = I.m();", types = "interface I { static int m() { return 5; } }"),
        program("super call", "int r", "r = new C().m();", types = "class B { int m() { return 1; } } class C extends B { int m() { return super.m() + 1; } }"),
        program("super void call", "int r", "new C().m(); r = 1;", ENGINE, types = "class B { void m() { } } class C extends B { void m() { super.m(); } }"),
        program("super call across three levels", "int r", "r = new D().m();", ENGINE, types = "class B { int m() { return 1; } } class C extends B { int m() { return super.m() + 10; } } class D extends C { int m() { return super.m() + 100; } }"),
        program("abstract method", "int r", "B b = new C(); r = b.n();", types = "abstract class B { abstract int m(); int n() { return m() + 1; } } class C extends B { int m() { return 1; } }"),
        program("generic method bridge", "int r", "B<Integer> b = new C(); r = b.m(3);", ENGINE, types = "abstract class B<X> { abstract int m(X x); } class C extends B<Integer> { int m(Integer x) { return x + 1; } }"),
        program("private field shadowing", "int r", "r = new C().g();", ENGINE, types = "class B { private int f = 1; int g() { return f; } } class C extends B { private int f = 2; }"),
        program("overload", "int r", "r = f(1L);", members = "static int f(int x) { return 1; } static int f(long x) { return 2; }"),
        program("static block", "int r", "r = k;", ENGINE, members = "static final int k; static { k = 4; }"),
        program("static initialiser order", "int r", "r = P.b;", types = "class P { static int a = 3; static int b = a + 1; }"),
        program("default static", "int r", "r = P.a;", ENGINE, types = "class P { static int a; }"),
        program("static nested class", "int r", "r = new N().v;", members = "static class N { int v = 5; }"),
        program("enum identity", "int r", "E e = E.A; if (e == E.A) r = 1; else r = 2;", types = "enum E { A, B }"),
        program("enum distinct", "boolean r", "r = E.A == E.B;", types = "enum E { A, B }"),
        program("enum ordinal", "int r", "r = E.B.ordinal();", ENGINE, types = "enum E { A, B }"),
        program("enum field", "int r", "r = E.B.v;", ENGINE, types = "enum E { A(1), B(2); final int v; E(int v) { this.v = v; } }"),
        program("enum values", "int r", "r = E.values().length;", ENGINE, types = "enum E { A, B }")
    )

    @TestFactory
    fun innerClassesAndLambdas() = listOf(
        program("inner class", "int r", "r = new T().go();", LANGUAGE, members = "int f = 3; class N { int v() { return f; } } int go() { return new N().v(); }"),
        program("scoped new", "int r", "T t = new T(); r = t.new N().v();", LANGUAGE, members = "int f = 3; class N { int v() { return f; } }"),
        program("qualified this", "int r", "r = new T().new N().v();", LANGUAGE, members = "int f = 3; class N { int f = 4; int v() { return T.this.f; } }"),
        program("local class captures", "int r", "int x = 3; class L { int v() { return x; } } r = new L().v();", LANGUAGE),
        program("anonymous class", "int r", "int x = 3; I i = new I() { public int m() { return x; } }; r = i.m();", LANGUAGE, types = "interface I { int m(); }"),
        program("anonymous subclass with arguments", "int r", "r = new B(4) { int m() { return v + 1; } }.m();", LANGUAGE, types = "abstract class B { int v; B(int v) { this.v = v; } abstract int m(); }"),
        program("lambda", "int r", "I i = x -> x + 1; r = i.m(3);", LANGUAGE, types = "interface I { int m(int x); }"),
        program("block lambda captures", "int r", "int y = 2; I i = x -> { int z = x + y; return z; }; r = i.m(3);", LANGUAGE, types = "interface I { int m(int x); }"),
        program("lambda captures this", "int r", "r = new T().go();", LANGUAGE, types = "interface I { int m(); }", members = "int f = 3; int go() { I i = () -> f; return i.m(); }"),
        program("static method reference", "int r", "I i = T::f; r = i.m(3);", LANGUAGE, types = "interface I { int m(int x); }", members = "static int f(int x) { return x + 1; }"),
        program("bound method reference", "int r", "T t = new T(); I i = t::f; r = i.m(3);", LANGUAGE, types = "interface I { int m(int x); }", members = "int f(int x) { return x + 1; }"),
        program("unbound method reference", "int r", "I i = T::f; r = i.m(new T());", LANGUAGE, types = "interface I { int m(T x); }", members = "int f() { return 4; }"),
        program("constructor reference", "int r", "I i = T::new; r = i.m().f();", LANGUAGE, types = "interface I { T m(); }", members = "int f() { return 4; }")
    )
}
