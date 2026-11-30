package jcinterpret.core

import jcinterpret.core.memory.stack.BinaryOperator
import jcinterpret.core.trace.TraceRecord
import jcinterpret.testkit.InterpreterHarness
import jcinterpret.testkit.Phase
import jcinterpret.testkit.Phase.*
import jcinterpret.testkit.dynamicTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.TestFactory

/** What is recorded where a program meets code that is not provided. */
class LibraryInteractionTest {

    private fun run(body: String, imports: String = "", members: String = "", types: String = "", config: ExecutionConfig = ExecutionConfig()) =
        InterpreterHarness.run("T", "$imports\n$types\npublic class T { static int r; $members public static void main(String[] a) throws Exception { $body } }", config = config)

    private fun calls(records: List<TraceRecord>) = records.mapNotNull {
        when (it) {
            is TraceRecord.InstanceLibraryMethodCall -> it.method.toString()
            is TraceRecord.StaticLibraryMethodCall -> it.method.toString()
            else -> null
        }
    }

    private fun records(name: String, body: String, vararg expected: String, fixedBy: Phase? = null, imports: String = "", types: String = "") =
        dynamicTest(name, fixedBy) {
            assertEquals(expected.toList(), calls(run(body, imports, types = types).single().records))
        }

    @TestFactory
    fun calls() = listOf(
        records("instance", "System.out.println(\"hi\");", "Ljava/io/PrintStream;println(Ljava/lang/String;)V"),
        records("static", "r = Math.abs(-1);", "Ljava/lang/Math;abs(I)I"),
        records("default constructor", "new java.util.ArrayList<String>();", "Ljava/util/ArrayList;<init>()V"),
        records("collection", "java.util.List<String> l = new java.util.ArrayList<>(); l.add(\"x\"); r = l.size();",
            "Ljava/util/ArrayList;<init>()V", "Ljava/util/ArrayList;add(Ljava/lang/Object;)Z", "Ljava/util/ArrayList;size()I"),
        records("constructor with an argument", "new java.util.Scanner(System.in);",
            "Ljava/util/Scanner;<init>(Ljava/io/InputStream;)V"),
        records("constructor with a primitive argument", "new StringBuilder(5);",
            "Ljava/lang/StringBuilder;<init>(I)V"),
        records("inherited method", "new java.util.ArrayList<String>().containsAll(null);",
            "Ljava/util/ArrayList;<init>()V", "Ljava/util/AbstractCollection;containsAll(Ljava/util/Collection;)Z"),
        records("protected constructor", "new T2();", "Ljava/util/AbstractList;<init>()V",
            types = "class T2 extends java.util.AbstractList<String> { T2() { super(); } public String get(int i) { return null; } public int size() { return 0; } }"),
        records("library class initialisers are not run", "Object o = java.time.Month.MAY;"),
        records("project constructors are not library calls", "new P();", types = "class P { }")
    )

    @TestFactory
    fun resolution() = listOf(
        dynamicTest("the interpreter's own classes are not visible to programs") {
            val resolved = jcinterpret.core.descriptors.DescriptorLibraryFactory.build(emptyList(), emptyList())
                .runCatching { getDescriptor(jcinterpret.signature.ClassTypeSignature("jcinterpret/core/ExecutionConfig")) }
            assertTrue(resolved.isFailure)
        },
        dynamicTest("private members are described") {
            val fields = jcinterpret.core.descriptors.DescriptorLibraryFactory.build(emptyList(), emptyList())
                .getDescriptor(jcinterpret.signature.ClassTypeSignature("java/lang/String")).fields
            assertTrue("value" in fields)
        },
        dynamicTest("library methods resolve by signature") {
            val signature = jcinterpret.signature.SignatureParser("Ljava/lang/Math;abs(I)I").parseQualifiedMethodSignature()
            val method = jcinterpret.core.descriptors.DescriptorLibraryFactory.build(emptyList(), emptyList()).getDescriptor(signature)
            assertTrue(method.isStatic)
        },
        dynamicTest("library archives can be opened") {
            val jar = java.nio.file.Path.of(org.junit.jupiter.api.Test::class.java.protectionDomain.codeSource.location.toURI())
            val type = jcinterpret.core.descriptors.DescriptorLibraryFactory.build(emptyList(), listOf(jar))
                .getDescriptor(jcinterpret.signature.ClassTypeSignature("org/junit/jupiter/api/Test"))
            assertEquals("Lorg/junit/jupiter/api/Test;", type.signature.toString())
        },
        dynamicTest("class loading does not consume the heap") {
            assertTrue(run("r = 1;").single().heapArea.storage.size < 100)
        }
    )

    private fun operators(name: String, body: String, expected: BinaryOperator, fixedBy: Phase? = null) = dynamicTest(name, fixedBy) {
        val recorded = run(body).single().records.filterIsInstance<TraceRecord.StackTransformation>().map { it.operator }
        assertEquals(listOf(expected), recorded)
    }

    @TestFactory
    fun recordedOperators() = listOf(
        operators("add", "int x = 1; r = x + 2;", BinaryOperator.ADD),
        operators("and", "int x = 1; r = x & 2;", BinaryOperator.AND),
        operators("or", "int x = 1; r = x | 2;", BinaryOperator.OR),
        operators("xor", "int x = 1; r = x ^ 2;", BinaryOperator.XOR),
        operators("shift", "int x = 1; r = x << 2;", BinaryOperator.LSHIFT)
    )

    @TestFactory
    fun symbolicResults() = listOf(
        dynamicTest("null comparison of a library result forks") {
            assertEquals(2, run("String s = System.getProperty(\"x\"); if (s == null) r = 1; else r = 2;").size)
        },
        dynamicTest("null comparison of a parameter forks") {
            assertEquals(2, run("if (a == null) r = 1; else r = 2;").size)
        },
        dynamicTest("null comparison of a new object does not fork") {
            assertEquals(1, run("Object o = new Object(); if (o == null) r = 1; else r = 2;").size)
        },
        dynamicTest("array reads are recorded") {
            val records = run("int[] x = {1, 2}; r = x[1];").single().records
            assertEquals(1, records.filterIsInstance<TraceRecord.ArrayMemberGet>().size)
        }
    )

    @TestFactory
    fun configuration() = listOf(
        dynamicTest("all-methods mode runs the entry point") {
            val records = run("r = f();", members = "static int f() { return 1; }", config = ExecutionConfig(allMethodCoverage = true)).single().records
            assertEquals(listOf("LT;f()I"), calls(records))
        },
        dynamicTest("recursion is bounded") {
            val config = ExecutionConfig(maxRecursiveCalls = 2)
            assertTrue(calls(run("r = f(1);", members = "static int f(int x) { return f(x); }", config = config).single().records).contains("LT;f(I)I"))
        },
        dynamicTest("loops are bounded") {
            val records = run("while (true) { r = r + 1; }", config = ExecutionConfig(maxLoopExecutions = 3)).single().records
            assertEquals(3, records.filterIsInstance<TraceRecord.StaticFieldPut>().size)
        },
        dynamicTest("concurrent runs keep their own settings") {
            val counts = (1..16).toList().parallelStream().map { bound ->
                val records = run("while (true) { r = r + 1; }", config = ExecutionConfig(maxLoopExecutions = bound)).single().records
                bound to records.filterIsInstance<TraceRecord.StaticFieldPut>().size
            }.toList()
            assertTrue(counts.all { (bound, count) -> bound == count }, counts.toString())
        }
    )

    private fun truncated(records: List<TraceRecord>) = records.any { it is TraceRecord.Truncated }

    @TestFactory
    fun limits() = listOf(
        dynamicTest("paths") {
            val ifs = (0..9).joinToString(" ") { "if (a.length == $it) r = $it;" }
            assertEquals(20, run(ifs, config = ExecutionConfig(maxPaths = 20)).size)
        },
        dynamicTest("instructions") {
            val config = ExecutionConfig(maxInstructions = 500, maxLoopExecutions = 1000)
            assertTrue(truncated(run("while (true) { r = r + 1; }", config = config).single().records))
        },
        dynamicTest("concrete loop") {
            assertTrue(truncated(run("for (int i = 0; i < 5; i++) r = i;", config = ExecutionConfig(maxLoopExecutions = 3)).single().records))
        },
        dynamicTest("loop that ends at the limit") {
            assertFalse(truncated(run("for (int i = 0; i < 3; i++) r = i;", config = ExecutionConfig(maxLoopExecutions = 3)).single().records))
        },
        dynamicTest("symbolic loop leaves after each iteration") {
            val traces = run("for (int i = 0; i < a.length; i++) r = i;", config = ExecutionConfig(maxLoopExecutions = 3))
            assertEquals(5, traces.size)
            assertEquals(1, traces.count { truncated(it.records) })
        },
        dynamicTest("recursion") {
            assertTrue(truncated(run("r = f(1);", members = "static int f(int x) { return f(x); }").single().records))
        }
    )

    @TestFactory
    fun unknownObjects() = listOf(
        dynamicTest("iteration over a library collection forks") {
            val traces = run("for (String s : java.util.Collections.singleton(System.getProperty(\"x\"))) r = 1;", config = ExecutionConfig(maxLoopExecutions = 2))
            assertEquals(4, traces.size)
        },
        dynamicTest("reading lines until null ends") {
            val traces = run("java.io.BufferedReader b = new java.io.BufferedReader(null); String s; while ((s = b.readLine()) != null) r = r + 1;", config = ExecutionConfig(maxLoopExecutions = 2))
            assertEquals(4, traces.size)
        },
        dynamicTest("instanceof of an unknown object forks") {
            assertEquals(2, run("Object o = System.getProperties().get(\"x\"); if (o instanceof String) r = 1; else r = 2;").size)
        },
        dynamicTest("a decided instanceof is remembered") {
            assertEquals(2, run("Object o = System.getProperties().get(\"x\"); if (o instanceof String) r = 1; if (o instanceof String) r = 2;").size)
        },
        dynamicTest("using a reference settles that it is not null") {
            assertEquals(1, run("String s = System.getProperty(\"x\"); s.length(); if (s == null) r = 1; else r = 2;").size)
        },
        dynamicTest("a null path fails where the reference is used") {
            val traces = run("String s = System.getProperty(\"x\"); if (s == null) r = 1; s.length();")
            assertEquals(1, traces.count { t -> t.records.any { it is TraceRecord.UncaughtException } })
        },
        dynamicTest("functions passed to a library are linked to what they capture") {
            val records = run("int x = a.length; new Thread(() -> { r = x; }).start();").single().records
            assertEquals(listOf("val\$x"), records.filterIsInstance<TraceRecord.ObjectFieldPut>().map { it.field })
        }
    )

    @TestFactory
    fun unsupported() = listOf(
        dynamicTest("is reported with its location") {
            val e = assertThrows(jcinterpret.core.control.UnsupportedLanguageFeature::class.java) {
                run("new T().new N() { };", members = "class N { }")
            }
            assertTrue(e.msg.contains("T:"), e.msg)
        }
    )
}
