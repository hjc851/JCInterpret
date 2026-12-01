package jcinterpret.core

import jcinterpret.testkit.Programs
import org.eclipse.jdt.core.JavaCore
import org.eclipse.jdt.core.dom.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicNode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** Every kind of statement and expression, and every operator on every type, compared with the JVM. */
class SourceCoverageTest {

    private val primitives = mapOf(
        "byte" to listOf("(byte) 0", "(byte) 7", "(byte) -128", "(byte) 127"),
        "short" to listOf("(short) 0", "(short) -3", "(short) 32767"),
        "char" to listOf("'\\0'", "'a'", "'\\uffff'"),
        "int" to listOf("0", "-7", "33", "2147483647", "-2147483648"),
        "long" to listOf("0L", "-7L", "65L", "9223372036854775807L", "-9223372036854775808L"),
        "float" to listOf("0f", "-0f", "1.5f", "-300.7f", "(0f / 0f)", "(1f / 0f)", "1e20f"),
        "double" to listOf("0.0", "-0.0", "1.5", "-300.7", "(0.0 / 0.0)", "(-1 / 0.0)", "1e20")
    )
    private val boxes = mapOf("byte" to "Byte", "short" to "Short", "char" to "Character", "int" to "Integer", "long" to "Long", "float" to "Float", "double" to "Double", "boolean" to "Boolean")
    private val integral = setOf("byte", "short", "char", "int", "long")
    private fun promote(a: String, b: String) = listOf("double", "float", "long").firstOrNull { it == a || it == b } ?: "int"

    private val fields = StringBuilder()
    private val methods = StringBuilder()
    private var count = 0

    /** A result, kept apart from others in a field of its own, as is whether it failed. */
    private fun result(type: String, declarations: String, expression: String) {
        val n = count++
        fields.append("static $type r$n; static int e$n; ")
        methods.append("static void m$n() { e$n = 0; try { $declarations r$n = $expression; } catch (ArithmeticException x) { e$n = 1; } catch (ClassCastException x) { e$n = 2; } catch (NullPointerException x) { e$n = 3; } }\n")
    }

    private fun program(name: String, build: () -> Unit): DynamicNode {
        fields.clear(); methods.clear(); count = 0
        build()
        val calls = (0 until count).joinToString(" ") { "m$it();" }
        // Fields that are never reached are not compared
        val initial = (0 until count).joinToString(" ") { n -> "r$n = r$n;" }
        return Programs.concrete(name, "public class T { $fields\n$methods\npublic static void main(String[] a) { $initial $calls } }")
    }

    @TestFactory
    fun `binary operators`() = primitives.keys.flatMap { a -> primitives.keys.map { b ->
        program("$a and $b") {
            for (x in primitives.getValue(a)) for (y in primitives.getValue(b)) {
                val declare = "$a x = $x; $b y = $y;"
                for (op in listOf("+", "-", "*", "/", "%")) result(promote(a, b), declare, "x $op y")
                for (op in listOf("<", "<=", ">", ">=", "==", "!=")) result("boolean", declare, "x $op y")
                if (a in integral && b in integral) {
                    for (op in listOf("&", "|", "^")) result(promote(a, b), declare, "x $op y")
                    for (op in listOf("<<", ">>", ">>>")) result(promote(a, "int"), declare, "x $op y")
                }
            }
        }
    } }

    @TestFactory
    fun `compound assignments`() = primitives.keys.flatMap { a -> primitives.keys.map { b ->
        program("$a and $b") {
            for (x in primitives.getValue(a)) for (y in primitives.getValue(b).take(4)) {
                val declare = "$a x = $x; $b y = $y;"
                for (op in listOf("+", "-", "*", "/", "%")) result(a, declare, "(x $op= y)")
                if (a in integral && b in integral) for (op in listOf("&", "|", "^", "<<", ">>", ">>>")) result(a, declare, "(x $op= y)")
            }
        }
    } }

    @TestFactory
    fun `unary operators`() = primitives.keys.map { a ->
        program(a) {
            for (x in primitives.getValue(a)) {
                for (op in listOf("+", "-") + if (a in integral) listOf("~") else emptyList()) result(promote(a, "int"), "$a x = $x;", "$op x")
                for (e in listOf("x++", "++x", "x--", "--x")) {
                    result(a, "$a x = $x;", e)
                    result(a, "$a x = $x; $e;", "x")
                    result(a, "$a[] v = { $x }; $a x = $x; ${e.replace("x", "v[0]")};", "v[0]")
                    result(a, "${boxes[a]} x = $x;", e)
                    result(a, "${boxes[a]} x = $x; $e;", "x")
                }
            }
        }
    }

    @TestFactory
    fun casts() = primitives.keys.map { a ->
        program(a) {
            for (x in primitives.getValue(a)) for (b in primitives.keys) {
                result(b, "$a x = $x;", "($b) x")
                result(b, "$a x = $x;", "($b) ($a) x")
                if (a == b || b in widening.getValue(a)) {
                    result(b, "$a x = $x;", "x")
                    result(b, "${boxes[a]} x = $x;", "x")
                    result(b, "$b[] v = new $b[1]; $a x = $x; v[0] = x;", "v[0]")
                }
            }
        }
    }

    private val widening = mapOf(
        "byte" to setOf("short", "int", "long", "float", "double"), "short" to setOf("int", "long", "float", "double"), "char" to setOf("int", "long", "float", "double"),
        "int" to setOf("long", "float", "double"), "long" to setOf("float", "double"), "float" to setOf("double"), "double" to emptySet()
    )

    @TestFactory
    fun boxed() = primitives.keys.flatMap { a -> listOf("int", a).distinct().map { b ->
        program("${boxes[a]} and ${boxes[b]}") {
            for (x in primitives.getValue(a)) for (y in primitives.getValue(b)) {
                for (op in listOf("+", "-", "*", "/")) result(promote(a, b), "${boxes[a]} x = $x; ${boxes[b]} y = $y;", "x $op y")
                for (op in listOf("<", "<=", ">", ">=")) result("boolean", "${boxes[a]} x = $x; ${boxes[b]} y = $y;", "x $op y")
                result("boolean", "${boxes[a]} x = $x; $b y = $y;", "x == y")
            }
            result(promote(a, "int"), "${boxes[a]} x = null;", "x + 1")
            result(a, "${boxes[a]} x = null;", "x")
            result(promote(a, b), "boolean c = $count > 0; ${boxes[a]} x = ${primitives.getValue(a)[1]}; $b y = ${primitives.getValue(b)[1]};", "c ? x : y")
            result("boolean", "Object x = ${primitives.getValue(a)[1]};", "x instanceof ${boxes[a]}")
            result(a, "Object x = ${primitives.getValue(a)[1]};", "($a) (${boxes[a]}) x")
            result(a, "Object x = \"\";", "(${boxes[a]}) x")
        }
    } }

    @TestFactory
    fun booleans() = listOf(program("boolean") {
        for (x in listOf("true", "false")) for (y in listOf("true", "false")) {
            for (op in listOf("&", "|", "^", "&&", "||", "==", "!=")) result("boolean", "boolean x = $x, y = $y;", "x $op y")
            for (op in listOf("&", "|", "^")) result("boolean", "boolean x = $x, y = $y;", "(x $op= y)")
            for (op in listOf("&", "|", "^", "&&", "||")) result("boolean", "Boolean x = $x, y = $y;", "x $op y")
            result("boolean", "boolean x = $x;", "!x")
            result("int", "boolean x = $x, y = $y; int n = 0; if (x && (n++ == 0) | y) n += 10; if (y || n++ > 5) n += 100;", "n")
        }
    })

    /** Strings in concatenation, where each type has a way of being written. */
    @TestFactory
    fun strings() = primitives.keys.map { a ->
        program(a) { for (x in primitives.getValue(a)) {
            result("String", "$a x = $x;", "\"<\" + x + '>' + null + 1 + true")
            result("String", "${boxes[a]} x = $x; String s = \"s\"; s += x;", "s")
            result("String", "$a x = $x;", "x + \"\" + x")
        } }
    }

    // Each kind of node, with code that has one
    private val nodes: Map<Class<out ASTNode>, String> = mapOf(
        // Statements
        AssertStatement::class.java to "assert n > 2 : n; r = 1;",
        Block::class.java to "{ int k = 2; r = k; }",
        BreakStatement::class.java to "for (;;) { r = 4; break; }",
        ConstructorInvocation::class.java to "class C { int v; C() { this(5); } C(int v) { this.v = v; } } r = new C().v;",
        ContinueStatement::class.java to "r = 0; for (int i = 0; i < 4; i++) { if (i == 2) continue; r = r * 10 + i; }",
        DoStatement::class.java to "r = 0; do { r++; } while (r < 3);",
        EmptyStatement::class.java to ";;; r = 1;",
        EnhancedForStatement::class.java to "r = 0; for (int x : new int[] { 1, 2, 3 }) r = r * 10 + x;",
        ExpressionStatement::class.java to "n++; r = n;",
        ForStatement::class.java to "r = 0; for (int i = 0, j = 5; i < j; i++, j--) r = r * 10 + j;",
        IfStatement::class.java to "if (n > 2) r = 1; else r = 2;",
        LabeledStatement::class.java to "r = 0; o: for (;;) { while (true) { r++; if (r > 2) break o; continue o; } } l: { if (n == 3) break l; r = 9; }",
        ReturnStatement::class.java to "r = 1; if (n == 3) return; r = 2;",
        SuperConstructorInvocation::class.java to "class A { int v; A(int v) { this.v = v; } } class B extends A { B() { super(7); } } r = new B().v;",
        SwitchCase::class.java to "switch (n) { case 1: r = 1; case 3: r = 3; default: r += 4; }",
        SwitchStatement::class.java to "switch (\"a\") { case \"b\": r = 1; break; case \"a\": r = 2; }",
        SynchronizedStatement::class.java to "synchronized (T.class) { r = 1; }",
        ThrowStatement::class.java to "r = 0; throw new IllegalStateException();",
        TryStatement::class.java to "r = 0; try { r += 1; int z = 1 / (n - 3); } catch (ArithmeticException | NullPointerException e) { r += 10; } finally { r += 100; }",
        TypeDeclarationStatement::class.java to "class L { int v = 3; } r = new L().v;",
        VariableDeclarationStatement::class.java to "int i = 1, j[] = { 2, 3 }; r = i + j[1];",
        WhileStatement::class.java to "r = 0; while (r < 5) r += 2;",
        YieldStatement::class.java to "r = switch (n) { case 3: yield 8; default: yield 9; };",

        // Expressions
        ArrayAccess::class.java to "int[] x = { 1, 2 }; r = x[n - 2];",
        ArrayCreation::class.java to "int[][][] x = new int[2][3][]; r = x.length * 10 + x[1].length + (x[1][2] == null ? 100 : 0);",
        ArrayInitializer::class.java to "int[][] x = { { 1 }, { 2, 3 } }; r = x[1][0];",
        Assignment::class.java to "int x, y; x = y = 4; r = x + y;",
        BooleanLiteral::class.java to "r = true ? 1 : 2;",
        CaseDefaultExpression::class.java to "Object o = n; r = switch (o) { case Integer i -> i; case null, default -> 2; };",
        CastExpression::class.java to "r = (byte) 300;",
        CharacterLiteral::class.java to "r = 'a' + '\\n';",
        ClassInstanceCreation::class.java to "class L { int v = 3; } r = new L() { int w = 4; }.w;",
        ConditionalExpression::class.java to "r = n > 2 ? n < 2 ? 1 : 2 : 3;",
        CreationReference::class.java to "java.util.function.IntFunction<int[]> f = int[]::new; r = f.apply(4).length;",
        ExpressionMethodReference::class.java to "java.util.function.IntUnaryOperator f = T::twice; r = f.applyAsInt(4);",
        FieldAccess::class.java to "class L { int v; L(int v) { this.v = v; } } r = new L(4).v;",
        InfixExpression::class.java to "r = 1 + 2 * n - 4 + 5;",
        InstanceofExpression::class.java to "Object o = n; r = o instanceof Integer ? 1 : 2;",
        LambdaExpression::class.java to "java.util.function.IntBinaryOperator f = (x, y) -> x * 10 + y; r = f.applyAsInt(n, 4);",
        MethodInvocation::class.java to "r = twice(twice(n));",
        NullLiteral::class.java to "Object o = null; r = o == null ? 1 : 2;",
        NumberLiteral::class.java to "r = 0x1F + 0b101 + 017 + 1_000 + (int) 0x1p3 + (int) 2e2f;",
        ParenthesizedExpression::class.java to "r = (1 + 2) * (n);",
        PatternInstanceofExpression::class.java to "Object o = n; r = o instanceof Integer i && i > 2 ? i : 1;",
        PostfixExpression::class.java to "r = n++ * 10 + n--;",
        PrefixExpression::class.java to "r = -n + ~n + (!(n > 5) ? 10 : 20) + ++n - --n;",
        QualifiedName::class.java to "class L { L l; int v = 3; } L x = new L(); x.l = x; r = x.l.l.v;",
        SimpleName::class.java to "int k = n; r = k;",
        StringLiteral::class.java to "String s = \"a\\tb\"; r = s == \"a\\tb\" ? 1 : 2;",
        SuperFieldAccess::class.java to "class A { int v = 3; } class B extends A { int v = 4; int m() { return super.v; } } r = new B().m();",
        SuperMethodInvocation::class.java to "class A { int m() { return 3; } } class B extends A { int m() { return super.m() + 1; } } r = new B().m();",
        SuperMethodReference::class.java to "class A { int m() { return 3; } } class B extends A { int m() { java.util.function.IntSupplier s = super::m; return s.getAsInt() + 1; } } r = new B().m();",
        SwitchExpression::class.java to "r = switch (n) { case 1, 3 -> 4; default -> { yield 5; } };",
        TextBlock::class.java to "String s = \"\"\"\n  a\n  \"\"\"; r = s.equals(\"a\\n\") ? 1 : 2;",
        ThisExpression::class.java to "class L { int v = 2; L self() { return this; } } r = new L().self().v;",
        TypeLiteral::class.java to "r = T.class == T.class ? 1 : 2;",
        TypeMethodReference::class.java to "java.util.function.Function<java.util.List<Integer>, G<Integer>> f = G<Integer>::new; G<Integer> g = new G<>(null); java.util.function.ToIntFunction<G<Integer>> h = G<Integer>::m; r = h.applyAsInt(g);",
        VariableDeclarationExpression::class.java to "r = 0; for (int i = 0; i < 2; i++) r += 5;",

        // Patterns
        TypePattern::class.java to "Object o = n; r = switch (o) { case String s -> 1; case Integer i -> i; default -> 2; };",
        RecordPattern::class.java to "record P(int x, int y) { } Object o = new P(1, 2); r = o instanceof P(int x, var y) ? x * 10 + y : 0;",
        GuardedPattern::class.java to "Object o = n; r = switch (o) { case Integer i when i > 5 -> 1; case Integer i when i > 2 -> 2; default -> 3; };"
    )

    // What is never executed as an expression: parts of declarations, or of other nodes
    private val notExecuted = setOf(
        MarkerAnnotation::class.java, NormalAnnotation::class.java, SingleMemberAnnotation::class.java,
        ModuleQualifiedName::class.java, NullPattern::class.java, EitherOrMultiPattern::class.java
    )

    private fun source(code: String) = "class G<X> { java.util.List<X> l; G(java.util.List<X> l) { this.l = l; } int m() { return 6; } } " +
        "public class T { static int r; static int twice(int x) { return x * 2; } public static void main(String[] a) { int n = 3; $code } }"

    @TestFactory
    fun nodes() = nodes.map { (type, code) -> Programs.concrete(type.simpleName, source(code), release = 25) }

    private fun contains(code: String, type: Class<out ASTNode>): Boolean {
        val parser = ASTParser.newParser(AST.getJLSLatest())
        parser.setCompilerOptions(JavaCore.getOptions().also { JavaCore.setComplianceOptions("25", it) })
        parser.setSource(source(code).toCharArray())
        var found = false
        parser.createAST(null).accept(object: ASTVisitor() { override fun preVisit(node: ASTNode) { if (type.isInstance(node)) found = true } })
        return found
    }

    /** So that no kind of node, including any that a newer JDT adds, is without a test. */
    @Test
    fun `nothing is left out`() {
        val all = generateSequence(1) { it + 1 }.map { try { ASTNode.nodeClassForType(it) } catch (e: IllegalArgumentException) { null } }.takeWhile { it != null }.filterNotNull()
        val executable = all.filter { Statement::class.java.isAssignableFrom(it) || Expression::class.java.isAssignableFrom(it) }.toList()
        assertEquals(emptyList<String>(), executable.filter { it !in nodes && it !in notExecuted }.map { it.simpleName })
        assertEquals(emptyList<String>(), nodes.filter { (type, code) -> !contains(code, type) }.map { it.key.simpleName })
    }
}
