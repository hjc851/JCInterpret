package jcinterpret.core

import jcinterpret.core.trace.TraceRecord
import jcinterpret.testkit.InterpreterHarness
import jcinterpret.testkit.JvmOracle
import jcinterpret.testkit.Outcome
import jcinterpret.testkit.PathEvaluator
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes.*
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path

/** What a class file can hold, but Java source does not translate to, or only in newer versions. */
class BytecodeTest {

    @TempDir lateinit var directory: Path

    /** Compares a method `static int f()` made of the given instructions with the JVM. */
    private fun assembled(name: String, version: Int = V1_5, code: MethodVisitor.() -> Unit) = dynamicTest(name) {
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        writer.visit(version, ACC_PUBLIC, "T", null, "java/lang/Object", null)
        writer.visitField(ACC_PUBLIC or ACC_STATIC, "r", "I", null, null)
        writer.visitMethod(ACC_PUBLIC or ACC_STATIC, "f", "()I", null, null).apply { visitCode(); code(); visitMaxs(0, 0); visitEnd() }
        writer.visitMethod(ACC_PUBLIC or ACC_STATIC, "main", "([Ljava/lang/String;)V", null, null).apply {
            visitCode()
            visitMethodInsn(INVOKESTATIC, "T", "f", "()I", false)
            visitFieldInsn(PUTSTATIC, "T", "r", "I")
            visitInsn(RETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        val output = Files.createTempDirectory(directory, "t")
        Files.write(output.resolve("T.class"), writer.toByteArray())

        val expected = URLClassLoader(arrayOf(output.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use {
            val cls = it.loadClass("T")
            cls.getMethod("main", Array<String>::class.java).invoke(null, emptyArray<String>())
            Outcome(mapOf("r" to cls.getField("r").get(null)), null)
        }
        val trace = InterpreterHarness.runBytecode("T", output).single()
        assertEquals(expected, PathEvaluator(trace, listOf(emptyArray<String>()), concreteOnly = true).outcome("T"))
    }

    /** Folds the [count] operands on the stack, each an int, into one number. */
    private fun MethodVisitor.fold(count: Int) = repeat(count - 1) {
        visitInsn(SWAP); visitIntInsn(BIPUSH, 10); visitInsn(IMUL); visitInsn(IADD)
    }

    private fun MethodVisitor.ints(vararg values: Int) = values.forEach { visitIntInsn(BIPUSH, it) }

    @TestFactory
    fun operands() = listOf(
        assembled("dup_x1") { ints(1, 2); visitInsn(DUP_X1); fold(3); visitInsn(IRETURN) },
        assembled("dup_x2") { ints(1, 2, 3); visitInsn(DUP_X2); fold(4); visitInsn(IRETURN) },
        assembled("dup2") { ints(1, 2); visitInsn(DUP2); fold(4); visitInsn(IRETURN) },
        assembled("dup2_x1") { ints(1, 2, 3); visitInsn(DUP2_X1); fold(5); visitInsn(IRETURN) },
        assembled("dup2_x2") { ints(1, 2, 3, 4); visitInsn(DUP2_X2); fold(6); visitInsn(IRETURN) },
        assembled("swap") { ints(1, 2); visitInsn(SWAP); fold(2); visitInsn(IRETURN) },
        assembled("pop2 of two") { ints(1, 2, 3); visitInsn(POP2); visitInsn(IRETURN) },
        assembled("pop2 of a long") { ints(1); visitLdcInsn(5L); visitInsn(POP2); visitInsn(IRETURN) },
        assembled("dup2 of a long") { visitLdcInsn(5L); visitInsn(DUP2); visitInsn(LMUL); visitInsn(L2I); visitInsn(IRETURN) },
        assembled("dup2_x1 of a long") { ints(3); visitLdcInsn(5L); visitInsn(DUP2_X1); visitInsn(L2I); visitInsn(IADD); visitVarInsn(ISTORE, 0); visitInsn(L2I); visitVarInsn(ILOAD, 0); fold(2); visitInsn(IRETURN) },
        assembled("dup_x2 over a long") { visitLdcInsn(5L); ints(3); visitInsn(DUP_X2); visitVarInsn(ISTORE, 0); visitInsn(L2I); visitVarInsn(ILOAD, 0); fold(3); visitInsn(IRETURN) },
        assembled("dup2_x2 of longs") { visitLdcInsn(5L); visitLdcInsn(7L); visitInsn(DUP2_X2); visitInsn(L2I); visitVarInsn(ISTORE, 0); visitInsn(L2I); visitVarInsn(ISTORE, 1); visitInsn(L2I); visitVarInsn(ILOAD, 0); visitVarInsn(ILOAD, 1); fold(3); visitInsn(IRETURN) }
    )

    @TestFactory
    fun instructions() = listOf(
        assembled("wide variables") { ints(5); visitVarInsn(ISTORE, 300); visitIincInsn(300, 1000); visitVarInsn(ILOAD, 300); visitInsn(IRETURN) },
        assembled("long variables take two slots") { visitLdcInsn(5L); visitVarInsn(LSTORE, 0); ints(7); visitVarInsn(ISTORE, 2); visitVarInsn(LLOAD, 0); visitInsn(L2I); visitVarInsn(ILOAD, 2); fold(2); visitInsn(IRETURN) },
        assembled("fcmpl of NaN") { visitLdcInsn(Float.NaN); visitInsn(FCONST_0); visitInsn(FCMPL); visitInsn(IRETURN) },
        assembled("fcmpg of NaN") { visitLdcInsn(Float.NaN); visitInsn(FCONST_0); visitInsn(FCMPG); visitInsn(IRETURN) },
        assembled("lcmp") { visitLdcInsn(5L); visitLdcInsn(9L); visitInsn(LCMP); visitInsn(IRETURN) },
        assembled("negation") { visitLdcInsn(2.5); visitInsn(DNEG); visitInsn(D2I); visitInsn(IRETURN) },
        assembled("subroutine", V1_4) {
            val sub = Label()
            ints(1); visitVarInsn(ISTORE, 0)
            visitJumpInsn(JSR, sub); visitJumpInsn(JSR, sub)
            visitVarInsn(ILOAD, 0); visitInsn(IRETURN)
            visitLabel(sub); visitVarInsn(ASTORE, 1); visitIincInsn(0, 10); visitVarInsn(RET, 1)
        },
        assembled("lookup switch") {
            val a = Label(); val b = Label(); val d = Label()
            visitLdcInsn(1000); visitLookupSwitchInsn(d, intArrayOf(5, 1000), arrayOf(a, b))
            visitLabel(a); ints(1); visitInsn(IRETURN)
            visitLabel(b); ints(2); visitInsn(IRETURN)
            visitLabel(d); ints(3); visitInsn(IRETURN)
        },
        assembled("table switch default") {
            val a = Label(); val d = Label()
            ints(9); visitTableSwitchInsn(0, 1, d, a, a)
            visitLabel(a); ints(1); visitInsn(IRETURN)
            visitLabel(d); ints(3); visitInsn(IRETURN)
        },
        assembled("multianewarray") { ints(2, 3); visitMultiANewArrayInsn("[[I", 2); visitInsn(ICONST_0); visitInsn(AALOAD); visitInsn(ARRAYLENGTH); visitInsn(IRETURN) },
        assembled("byte array wraps") { ints(1); visitIntInsn(NEWARRAY, T_BYTE); visitInsn(DUP); visitInsn(ICONST_0); visitIntInsn(SIPUSH, 200); visitInsn(BASTORE); visitInsn(ICONST_0); visitInsn(BALOAD); visitInsn(IRETURN) },
        assembled("handlers are tried in order") {
            val start = Label(); val end = Label(); val first = Label(); val second = Label()
            visitTryCatchBlock(start, end, first, "java/lang/IllegalStateException")
            visitTryCatchBlock(start, end, second, "java/lang/RuntimeException")
            visitLabel(start); visitInsn(ICONST_1); visitInsn(ICONST_0); visitInsn(IDIV); visitInsn(IRETURN); visitLabel(end)
            visitLabel(first); visitInsn(POP); ints(1); visitInsn(IRETURN)
            visitLabel(second); visitInsn(POP); ints(2); visitInsn(IRETURN)
        }
    )

    private fun program(name: String, body: String, types: String = "", release: Int = 21) = dynamicTest(name) {
        val source = "$types public class T { static int r; public static void main(String[] a) { $body } }"
        JvmOracle("T", source, release).use { jvm ->
            val expected = jvm.run("main", listOf(Array<String>::class.java), listOf(emptyArray<String>()))
            val trace = InterpreterHarness.runBytecode("T", jvm.directory).single()
            assertEquals(expected, PathEvaluator(trace, listOf(emptyArray<String>()), concreteOnly = true).outcome("T"))
        }
    }

    @TestFactory
    fun `newer Java`() = listOf(
        program("record", "P p = new P(3, 4); r = p.x() * 10 + p.y();", "record P(int x, int y) { }"),
        program("record equals", "r = (new P(3, \"a\").equals(new P(3, \"a\")) ? 1 : 0) + (new P(3, \"a\").equals(new P(4, \"a\")) ? 10 : 0);", "record P(int x, String y) { }"),
        program("compact constructor", "r = new P(-3).x();", "record P(int x) { P { if (x < 0) x = 0; } }"),
        program("switch expression", "int k = 2; r = switch (k) { case 1 -> 10; case 2 -> { int z = 5; yield z * 4; } default -> 0; };"),
        program("instanceof pattern", "Object o = 5; if (o instanceof Integer i && i > 3) r = i; else r = -1;"),
        program("private interface method", "r = new C().m();", "interface I { private int p() { return 4; } default int m() { return p(); } } class C implements I { }"),
        program("nested private access", "r = N.make().v;", "class N { private int w = 4; int v = 4; static N make() { N n = new N(); n.v = n.w + 1; return n; } }"),
        program("text block", "String s = \"\"\"\n a\n \"\"\"; r = s.equals(\"a\\n\") ? 1 : 2;"),
        program("var", "var x = 5; r = x;"),
        program("sealed", "S s = new A(); r = s.m();", "sealed interface S permits A { int m(); } final class A implements S { public int m() { return 3; } }"),
        program("StringBuilder concatenation is opaque but harmless", "String s = \"a\" + a.length; r = 1;", release = 8)
    )

    @TestFactory
    fun `unsupported linkage is reported`() = listOf(
        dynamicTest("pattern switch") {
            val source = "public class T { static int r; public static void main(String[] a) { Object o = 5; r = switch (o) { case Integer i -> 1; default -> 2; }; } }"
            JvmOracle("T", source, 21).use { jvm ->
                val e = assertThrows(jcinterpret.core.control.UnsupportedLanguageFeature::class.java) { InterpreterHarness.runBytecode("T", jvm.directory) }
                assertTrue(e.msg.contains("typeSwitch"), e.msg)
            }
        }
    )

    private fun run(source: String, config: ExecutionConfig = ExecutionConfig()) =
        JvmOracle("T", source, 21).use { InterpreterHarness.runBytecode("T", it.directory, config = config) }

    @Test
    fun `loops are bounded`() {
        for (loop in listOf("while (true) { r = r + 1; }", "for (;;) { r = r + 1; if (r < 0) break; }", "do { r = r + 1; } while (r > 0);", "for (int i = 0; i >= 0; i++) r = r + 1;")) {
            val trace = run("public class T { static int r; public static void main(String[] a) { $loop } }").single()
            val puts = trace.records.count { it is TraceRecord.StaticFieldPut }
            assertTrue(puts in 10..11, "$loop ran $puts times")
            assertTrue(trace.records.any { it is TraceRecord.Truncated }, loop)
        }
    }

    @Test
    fun `inner loops start counting again`() {
        val trace = run("public class T { static int r; public static void main(String[] a) { for (int i = 0; i < 9; i++) for (int j = 0; j < 9; j++) r = r + 1; } }").single()
        assertEquals(81, trace.records.count { it is TraceRecord.StaticFieldPut })
        assertTrue(trace.records.none { it is TraceRecord.Truncated })
    }

    @Test
    fun `library calls are recorded as from source`() {
        val source = "public class T { public static void main(String[] a) { java.util.List<String> l = new java.util.ArrayList<>(); l.add(\"x\"); System.out.println(Math.abs(a.length)); } }"
        fun calls(traces: List<jcinterpret.core.trace.ExecutionTrace>) = traces.single().records.mapNotNull {
            when (it) {
                is TraceRecord.InstanceLibraryMethodCall -> it.method.toString()
                is TraceRecord.StaticLibraryMethodCall -> it.method.toString()
                else -> null
            }
        }
        assertEquals(calls(InterpreterHarness.run("T", source)), calls(run(source)))
    }
}
