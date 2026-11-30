package jcinterpret.core

import jcinterpret.core.descriptors.*
import jcinterpret.core.trace.TraceRecord
import jcinterpret.parser.Jdk
import jcinterpret.parser.Parser
import jcinterpret.signature.*
import jcinterpret.testkit.InterpreterHarness
import jcinterpret.testkit.JvmOracle
import jcinterpret.testkit.Programs
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ResolutionTest {

    /** JDKs of each major version among those the developer has installed. */
    private val installed: Map<Int, Path> = Path.of(System.getProperty("user.home"), ".jdks").toFile().listFiles().orEmpty()
        .mapNotNull { home ->
            val version = Regex("-(?:1\\.)?(\\d+)").find(home.name)?.groupValues?.get(1)?.toInt()
            version?.let { it to home.toPath() }
        }.toMap()

    private fun has(library: DescriptorLibrary, type: String, method: String) =
        library.getDescriptor(ClassTypeSignature(type)).methods.keys.any { it.startsWith("$method(") }

    @TestFactory
    fun `classes come from the chosen JDK`() = listOf(8, 17, 21, 25).map { version ->
        dynamicTest("JDK $version") {
            assumeTrue(version in installed, "JDK $version is not installed")
            val jdk = Jdk.of(installed.getValue(version))
            val library = DescriptorLibraryFactory.build(emptyList(), emptyList(), jdk)

            assertTrue(has(library, "java/lang/String", "length"))
            assertEquals(version >= 11, has(library, "java/lang/String", "strip"))
            assertEquals(version >= 21, has(library, "java/util/List", "reversed"))
            assertTrue(has(library, "java/sql/Connection", "commit"), "classes outside java.base")
        }
    }

    @TestFactory
    fun `sources are bound against the chosen JDK`() = listOf(8, 17, 21, 25).map { version ->
        dynamicTest("JDK $version") {
            assumeTrue(version in installed, "JDK $version is not installed")
            val jdk = Jdk.of(installed.getValue(version))

            val records = InterpreterHarness.run(
                "T", "public class T { public static void main(String[] a) { new java.util.Scanner(System.in).nextInt(); } }", jdk = jdk
            ).single().records.filterIsInstance<TraceRecord.InstanceLibraryMethodCall>().map { it.method.toString() }

            assertEquals(listOf("Ljava/util/Scanner;<init>(Ljava/io/InputStream;)V", "Ljava/util/Scanner;nextInt()I"), records)
        }
    }

    @Test
    fun `a class library archive can stand in for a JDK`() {
        assumeTrue(8 in installed)
        val archive = installed.getValue(8).resolve("jre/lib/rt.jar")
        val library = DescriptorLibraryFactory.build(emptyList(), emptyList(), Jdk.of(archive))
        assertFalse(has(library, "java/lang/String", "strip"))
    }

    @Test
    fun `other directories are rejected`(@TempDir directory: Path) {
        assertThrows(IllegalArgumentException::class.java) { Jdk.of(directory) }
    }

    @Test
    fun `missing classes are reported`() {
        assertThrows(UnresolvableDescriptorException::class.java) {
            DescriptorLibraryFactory.build(emptyList(), emptyList()).getDescriptor(ClassTypeSignature("missing/Type"))
        }
    }

    @Test
    fun `class directories can be libraries`() {
        JvmOracle("Lib", "public class Lib { int f; static class N { } void m(int... x) throws java.io.IOException { } }").use { compiled ->
            val library = DescriptorLibraryFactory.build(emptyList(), listOf(compiled.directory))
            val type = library.getDescriptor(ClassTypeSignature("Lib"))
            val method = type.methods.getValue("m([I)V")

            assertEquals(ClassTypeSignature.OBJECT, type.superclass)
            assertEquals(listOf(ClassTypeSignature("Lib\$N")), type.innerclasses)
            assertEquals(PrimitiveTypeSignature.INT, type.fields.getValue("f").type)
            assertTrue(method.isVararg)
            assertEquals(listOf(ClassTypeSignature("java/io/IOException")), method.exceptions)
            assertEquals(type.signature, library.getDescriptor(ClassTypeSignature("Lib\$N")).outerclass)
        }
    }

    @TestFactory
    fun assignability(): List<org.junit.jupiter.api.DynamicTest> {
        val library = DescriptorLibraryFactory.build(emptyList(), emptyList())
        fun type(text: String) = SignatureParser(text).parseTypeSignature()

        return listOf(
            Triple("Ljava/lang/String;", "Ljava/lang/Object;", true),
            Triple("Ljava/lang/String;", "Ljava/lang/CharSequence;", true),
            Triple("Ljava/lang/Object;", "Ljava/lang/String;", false),
            Triple("Ljava/util/ArrayList;", "Ljava/util/Collection;", true),
            Triple("Ljava/util/List;", "Ljava/lang/Object;", true),
            Triple("[I", "Ljava/lang/Object;", true),
            Triple("[I", "Ljava/lang/Cloneable;", true),
            Triple("[I", "[Ljava/lang/Object;", false),
            Triple("[[I", "[Ljava/lang/Object;", true),
            Triple("[Ljava/lang/String;", "[Ljava/lang/Object;", true),
            Triple("[Ljava/lang/Object;", "[Ljava/lang/String;", false),
            Triple("[I", "[J", false),
            Triple("Ljava/lang/Object;", "[I", false)
        ).map { (from, to, expected) ->
            dynamicTest("$from to $to") { assertEquals(expected, library.isAssignable(type(from), type(to))) }
        }
    }

    @TestFactory
    fun `classes are loaded when first needed`() = listOf(
        Programs.concrete("receiver class differs from the declared one", "public class T { static int r; public static void main(String[] a) { Object o = \"a\"; o.hashCode(); r = 1; } }"),
        Programs.concrete("superclass is initialised first", "class B { static int x = 4; } class C extends B { static int y = x + 1; } public class T { static int r; public static void main(String[] a) { r = C.y; } }"),
        Programs.concrete("static initialiser calls an inherited method", "class B { int m() { return 4; } } class C extends B { static int y = new C().m(); } public class T { static int r; public static void main(String[] a) { r = C.y; } }")
    )

    @TestFactory
    fun `unusual types have signatures`() = listOf(
        "wildcard" to "java.util.List<? extends Number> l = new java.util.ArrayList<Integer>(); Number n = l.get(0);",
        "super wildcard" to "java.util.List<? super Integer> l = new java.util.ArrayList<Number>(); Object n = l.get(0);",
        "unbounded wildcard" to "java.util.List<?> l = new java.util.ArrayList<Integer>(); Object n = l.get(0);",
        "intersection" to "Object o = true ? 1 : \"a\";",
        "bounded method" to "Integer i = java.util.Collections.max(new java.util.ArrayList<Integer>());",
        "raw type" to "java.util.List l = new java.util.ArrayList(); l.add(1);",
        "null argument" to "new java.util.ArrayList<String>().add(null);"
    ).map { (name, body) ->
        dynamicTest(name) {
            InterpreterHarness.run("T", "public class T { public static void main(String[] a) { $body } }")
        }
    }
}
