package jcinterpret.pidgeon

import jcinterpret.core.memory.stack.BinaryOperationValue
import jcinterpret.core.memory.stack.BinaryOperator
import jcinterpret.core.memory.stack.StackType
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.core.memory.stack.SymbolicValue
import jcinterpret.document.DocumentUtils
import jcinterpret.graph.serialization.GraphSerializationAdapter
import jcinterpret.graph.serialization.KeyValuePair
import jcinterpret.graph.serialization.NodeSerializationAdapter
import jcinterpret.pidgeon.utils.GraphExport
import jcinterpret.pipeline.TraceStore
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider

class PidgeonTest {
    @TempDir lateinit var root: Path

    private fun project(name: String, body: String, types: String = "") {
        val directory = Files.createDirectories(root.resolve("sources/$name"))
        Files.writeString(directory.resolve("Main.java"), "$types public class Main { static int r; public static void main(String[] a) { $body } }")
    }

    private fun run(options: String = ""): Summary {
        val config = root.resolve("config.json")
        Files.writeString(config, "{\"projectsRoot\": \"sources\", \"output\": \"traces\" $options}")
        return Pidgeon.run(config)
    }

    private fun compile(project: String) {
        val file = root.resolve("sources/$project/Main.java").toString()
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "--release", "21", file))
    }

    /** Replaces the code of a class with a constant that the class computes itself, which is not supported. */
    private fun makeUnsupported(project: String, name: String) {
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "main", "([Ljava/lang/String;)V", null, null).apply {
            visitCode()
            visitLdcInsn(ConstantDynamic("k", "I", Handle(Opcodes.H_INVOKESTATIC, name, "make", "()I", false)))
            visitInsn(Opcodes.POP); visitInsn(Opcodes.RETURN); visitMaxs(0, 0); visitEnd()
        }
        Files.write(root.resolve("sources/$project/$name.class"), writer.toByteArray())
    }

    private val bytecode = ", \"mode\": \"bytecode\""

    private fun exists(path: String) = Files.exists(root.resolve(path))
    private val main = "LMain;main([Ljava.lang.String;)V"

    private val compare = ", \"compare\": true"
    private fun comparison() = Files.readAllLines(root.resolve("similarity.csv")).map { it.replace("\"", "").split(",") }

    @Test
    fun `an unusually similar pair stands out`() {
        val bodies = listOf(
            "r = a.length;", "System.out.println(a[0]);", "r = a[0].length() * 3;", "String s = \"x\" + a.length; System.out.print(s);",
            "int[] x = new int[a.length + 1]; x[0] = 4; r = x[0];", "r = Integer.parseInt(a[0]) % 7;", "System.err.println(System.getProperties());"
        )
        bodies.forEachIndexed { i, body -> project("p$i", body) }
        val copied = "int n = 3; for (String s : a) { n = n * 31 + s.indexOf('q'); System.out.println(s.trim()); } r = n;"
        project("x", copied)
        project("y", copied.replace("n ", "other ").replace("r = n", "r = other").replace("(String s", "(String t").replace("s.", "t."))

        assertEquals(emptyList<Failure>(), run(compare).failures)
        val rows = comparison()
        assertEquals(listOf("first", "second", "similarity", "standOut", "unusual"), rows.first())
        assertEquals(36, rows.size - 1)
        assertEquals(listOf("x", "y", "1.0000"), rows[1].take(3))
        assertEquals("true", rows[1].last())
    }

    @Test
    fun `few projects are compared without a verdict`() {
        project("one", "r = a.length;")
        project("two", "r = a.length;")
        run(compare)
        assertEquals(listOf("one", "two", "1.0000", "", "false"), comparison().last())
    }

    @Test
    fun `projects are only compared if asked to`() {
        project("one", "r = 1;")
        run()
        assertFalse(exists("similarity.csv"))
    }

    @Test
    fun `traces and graphs are written`() {
        project("one", "if (a.length > 2) r = 1; else System.out.println(a.length);")
        val summary = run()

        assertEquals(listOf("one"), summary.traced)
        assertEquals(emptyList<Failure>(), summary.failures)

        TraceStore.open(root.resolve("traces/one/$main.traces")).use { assertEquals(2, it.size) }
        assertTrue(exists("graphs/one/$main/manifest.json"))

        val manifest = DocumentUtils.jsonMapper.readTree(root.resolve("graphs/one/$main/manifest.json").toFile())
        assertEquals(2, manifest["graphWeights"].sumOf { it.asInt() })
        val graph = DocumentUtils.jsonMapper.readTree(root.resolve("graphs/one/$main/0-pidg.json").toFile())
        assertTrue(graph["nodes"].size() > 0 && graph["edges"].size() > 0)
    }

    @Test
    fun `a failing project does not affect the others`() {
        project("good", "r = 1;")
        project("unparsable", "r = ;")
        project("unresolved", "new Missing();")
        project("unsupported", "r = 1;")
        compile("good")
        makeUnsupported("unsupported", "Main")
        Files.createDirectories(root.resolve("sources/empty"))

        val summary = run(bytecode)
        assertEquals(listOf("good"), summary.traced)
        assertEquals(setOf("unparsable", "unresolved", "unsupported", "empty"), summary.failures.map { it.project }.toSet())
        assertTrue(summary.failures.single { it.project == "unsupported" }.reason.contains("not supported"))
        assertTrue(exists("graphs/good/$main/0-pidg.json"))
        assertFalse(exists("traces/unsupported"))
    }

    @Test
    fun `one failing entry point does not affect the others`() {
        project("p", "r = 1;", "class Other { public static void main(String[] a) { } }")
        compile("p")
        makeUnsupported("p", "Other")
        val summary = run(bytecode)
        assertEquals(listOf("p"), summary.traced)
        assertEquals("LOther;main([Ljava/lang/String;)V", summary.failures.single().entryPoint)
        assertTrue(exists("traces/p/$main.traces"))
        // Nor does it leave anything that could be taken for its traces
        assertEquals(1, Files.list(root.resolve("traces/p")).use { it.count() })
    }

    @Test
    fun `a failed project is tried again and a finished one is not`() {
        project("p", "r = ;")
        project("q", "r = 1;")
        assertEquals(listOf("q"), run().traced)

        project("p", "r = 1;")
        assertEquals(listOf("p"), run().traced)
        assertTrue(Files.list(root.resolve("traces")).use { files -> files.noneMatch { it.fileName.toString().startsWith(".") } })
    }

    @Test
    fun `bytecode can be executed instead of source`() {
        project("p", "Runnable k = () -> { r = a.length; }; k.run(); String s = \"a\" + a.length; System.out.println(s);")
        val file = root.resolve("sources/p/Main.java").toString()
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "--release", "21", file))

        val summary = run(", \"mode\": \"bytecode\"")
        assertEquals(emptyList<Failure>(), summary.failures)
        assertTrue(exists("graphs/p/$main/0-pidg.json"))
    }

    @Test
    fun `libraries are used`() {
        val library = Files.createDirectories(root.resolve("lib"))
        val source = Files.writeString(library.resolve("Lib.java"), "public class Lib { public static int f(int x) { return x; } }")
        ToolProvider.getSystemJavaCompiler().run(null, null, null, "--release", "8", "-Xlint:none", source.toString())
        project("p", "r = Lib.f(a.length);")

        assertEquals(listOf("p"), run(", \"globalLibraries\": [\"lib\"]").traced)
    }

    @Test
    fun `configuration is checked`() {
        project("p", "r = 1;")
        for (options in listOf(", \"mode\": \"other\"", ", \"maxPaths\": 0", ", \"jdkHome\": \"missing\"", ", \"globalLibraries\": [\"missing.jar\"]"))
            assertThrows(Exception::class.java, { run(options) }, options)
    }

    @Test
    fun `deep values are exported in bounded space`() {
        val deep = (1..60).fold<Int, StackValue>(SymbolicValue(1, StackType.INT)) { v, _ -> BinaryOperationValue(v, v, StackType.INT, BinaryOperator.ADD) }
        val node = NodeSerializationAdapter("n", arrayOf(KeyValuePair("value", deep)))
        val file = root.resolve("graph.json")
        DocumentUtils.writeJson(file, GraphExport.limitDepth(GraphSerializationAdapter("g", arrayOf(node), emptyArray(), emptyArray())))
        assertTrue(Files.size(file) < 200_000)
    }

    @Test
    fun `projects can be run together in a new JVM`() {
        for (i in 1..8) project("p$i", "java.util.List<String> l = new java.util.ArrayList<>(); r = l.size();")
        val config = Files.writeString(root.resolve("config.json"), "{\"projectsRoot\": \"sources\", \"output\": \"traces\"}")
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()

        val process = ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), "jcinterpret.pidgeon.Pidgeon", config.toString())
            .redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor(), output)
    }

    @Test
    fun `modern projects`() {
        project("p", "Object o = a.length; r = switch (o) { case Integer i when i > 2 -> i; default -> new P(4).x(); };", "record P(int x) { }")
        Files.writeString(Files.createDirectories(root.resolve("sources/compact")).resolve("App.java"), "void main() { IO.println(\"hi\"); }")
        val summary = run()
        assertEquals(emptyList<Failure>(), summary.failures)
        assertEquals(listOf("compact", "p"), summary.traced)
        assertTrue(exists("traces/compact/LApp;main()V.traces"))
    }

    @Test
    fun `projects with a module declaration`() {
        project("p", "r = 1;")
        Files.writeString(root.resolve("sources/p/module-info.java"), "module p { requires java.sql; }")
        assertEquals(emptyList<Failure>(), run().failures)
    }

    @Test
    fun `the language level can be lowered`() {
        // Words that have since been taken
        project("p", "int _ = 1; int yield = 2, record = 3; r = _ + yield + record;", "class var { }")
        assertEquals(listOf("p"), run(", \"languageLevel\": \"1.8\"").traced)
    }
}
