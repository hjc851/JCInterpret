package jcinterpret.core

import jcinterpret.core.bytecode.BytecodeLibrary
import jcinterpret.core.descriptors.DescriptorLibraryFactory
import jcinterpret.core.descriptors.qualifiedSignature
import jcinterpret.core.source.SourceLibraryFactory
import jcinterpret.core.trace.TraceRecord
import jcinterpret.entry.EntryPointFinder
import jcinterpret.parser.Jdk
import jcinterpret.parser.Parser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** Which methods a program can be started by, and how. */
class LaunchTest {
    @TempDir lateinit var directory: Path

    private fun launch(name: String, source: String, vararg expected: String, level: String = "25") = dynamicTest(name) {
        val file = Files.writeString(Files.createTempDirectory(directory, "p").resolve("Main.java"), source)
        val units = Parser.parse(listOf(file), emptyList(), emptyList(), Jdk.running, level)
        assertEquals(emptyList<String>(), units.flatMap { it.problems.toList() }.filter { it.isError }.map { it.message })

        val results = EntryPointFinder.find(units, emptyList(), level).map { entry ->
            val sig = entry.binding.qualifiedSignature()
            val trace = JavaConcolicInterpreterFactory.build(
                JavaConcolicInterpreterFactory.ExecutionMode.SOURCECODE, sig, DescriptorLibraryFactory.build(units, emptyList()),
                SourceLibraryFactory.build(units), BytecodeLibrary(emptyMap(), emptyMap(), emptyMap())
            ).execute().single()
            "$sig " + trace.records.filterIsInstance<TraceRecord.ObjectFieldPut>().lastOrNull()?.newValue?.label()
        }
        assertEquals(expected.toList(), results)
    }

    @TestFactory
    fun launching() = listOf(
        launch("traditional", "public class Main { public static void main(String[] a) { } }", "LMain;main([Ljava/lang/String;)V null"),
        launch("instance", "class Main { int f = 3; int r; void main() { r = f + 1; } }", "LMain;main()V 4 INT"),
        launch("instance with arguments", "class Main { int r; void main(String[] a) { r = 1; } }", "LMain;main([Ljava/lang/String;)V 1 INT"),
        launch("static without arguments", "class Main { static void main() { } }", "LMain;main()V null"),
        launch("arguments are preferred", "class Main { int r; void main() { r = 1; } void main(String[] a) { r = 2; } }", "LMain;main([Ljava/lang/String;)V 2 INT"),
        launch("compact source file", "int f = 3; int r; void main() { r = f + g(); } int g() { return 4; }", "LMain;main()V 7 INT"),
        launch("compact source file with types", "record P(int x) { } int r; void main() { r = new P(5).x(); IO.println(r); }", "LMain;main()V 5 INT"),
        launch("compact source file with a lambda", "int r; void main() { Runnable k = () -> r = 6; k.run(); }", "LMain;main()V 6 INT"),
        launch("module import", "import module java.base; class Main { int r; void main() { List<Integer> l = new ArrayList<>(); l.add(7); for (int x : l) r = x; } }", "LMain;main()V 7 INT"),
        launch("no suitable constructor", "class Main { Main(int x) { } void main() { } }"),
        launch("private", "class Main { private void main() { } }"),
        launch("not before Java 25", "class Main { void main() { } }", level = "21"),
        launch("traditional before Java 25", "public class Main { public static void main(String[] a) { } }", "LMain;main([Ljava/lang/String;)V null", level = "21")
    )
}
