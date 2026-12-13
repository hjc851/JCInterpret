package jcinterpret.core

import jcinterpret.core.memory.stack.BinaryOperationValue
import jcinterpret.core.memory.stack.SymbolicValue
import jcinterpret.core.trace.ExecutionTrace
import jcinterpret.core.trace.TraceRecord
import jcinterpret.testkit.InterpreterHarness
import jcinterpret.testkit.InvalidTestProgram
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Fragments of larger programs, which use types, fields and methods that are not there. */
class FragmentTest {
    private fun run(body: String, fragment: Boolean = true): List<ExecutionTrace> =
        InterpreterHarness.run("T", "import java.util.*; public class T { $body }", entryName = "f", fragment = fragment)

    private fun calls(traces: List<ExecutionTrace>) = traces.flatMap { it.records }.mapNotNull {
        when (it) {
            is TraceRecord.StaticLibraryMethodCall -> "static " + it.method
            is TraceRecord.InstanceLibraryMethodCall -> it.method.toString()
            else -> null
        }
    }

    @Test
    fun `only fragments may use what is not there`() {
        assertThrows<InvalidTestProgram> { run("static String f(String s) { return prefix + s; }", fragment = false) }
        assertThrows<InvalidTestProgram> { run("static String f(String s) { return s +; }") }
    }

    @Test
    fun `a field that is not there has a value that is not known, the same each time`() {
        val traces = run("static int f(int x) { return limit + x - limit; }")
        assertEquals(1, traces.size)
        val read = traces.single().records.filterIsInstance<TraceRecord.DefaultStaticFieldValue>()
        assertEquals(listOf("LT;" to "limit"), read.map { it.type.toString() to it.field })
        assertTrue(read.single().value is SymbolicValue)
    }

    @Test
    fun `a field that is not there can be set`() {
        val traces = run("static int f(int x) { count = x + 1; return count * 2; }")
        assertEquals(listOf("count"), traces.single().records.filterIsInstance<TraceRecord.StaticFieldPut>().map { it.field })
    }

    @Test
    fun `a method of the class that is not there is called as of a library, of the types where it is used`() {
        assertEquals(listOf("static LT;convertToHex([B)Ljava/lang/String;"), calls(run("static String f(String s) { return convertToHex(s.getBytes()); }")).filter { "convertToHex" in it })
        assertEquals(listOf("LT;log(Ljava/lang/String;)V"), calls(run("void f(String s) { log(s); }")))
    }

    @Test
    fun `types that are not there are of a library`() {
        val made = calls(run("static int f(String s) throws Exception { HttpClient c = new HttpClient(); GetMethod m = new GetMethod(s); return c.executeMethod(m) + 1; }"))
        assertEquals(listOf("LHttpClient;<init>()V", "LGetMethod;<init>(Ljava/lang/String;)V", "LHttpClient;executeMethod(LGetMethod;)I"), made)
        assertEquals(listOf("static LLogger;getLogger(Ljava/lang/String;)LLogger;", "LLogger;info(Ljava/lang/String;)V"),
            calls(run("static void f(String s) { Logger log = Logger.getLogger(\"a\"); log.info(s); }")))
    }

    @Test
    fun `what is not there can be used as what it is used as`() {
        // A constant of a class that is not there is added as a number
        val sum = run("static int f(int x) { return x + Constants.MAX; }").single().records.filterIsInstance<TraceRecord.StaticFieldPut>()
        assertTrue(sum.isEmpty())
        // As a condition, and gone through as a collection, by its iterator
        val traces = run("static int f(Foo foo) { int n = 0; if (foo.ready()) for (Bar b : foo.items()) n += b.weight(); return n; }")
        assertTrue(traces.size > 2)
        assertTrue(calls(traces).containsAll(listOf("LFoo;ready()Z", "LFoo;items()Ljava/lang/Object;", "Ljava/util/Iterator;next()Ljava/lang/Object;", "LBar;weight()I")))
    }

    @Test
    fun `values of types that are not there are passed to those that are`() {
        val traces = run("static int f(Foo foo) { List<Foo> l = new ArrayList<>(); l.add(foo); return l.size() + foo.size; }")
        assertEquals(1, traces.size)
        val result = traces.single().records.filterIsInstance<TraceRecord.StaticFieldPut>()
        assertTrue(result.isEmpty())
        assertTrue(traces.single().records.any { it is TraceRecord.DefaultInstanceFieldValue && it.field == "size" })
    }

    @Test
    fun `a method of a superclass that is not there is called as of a library`() {
        val traces = InterpreterHarness.run("T", "public class T extends Base { int f(int x) { return super.size(x) + 1; } }", entryName = "f", fragment = true)
        assertEquals(listOf("LBase;size(I)I"), calls(traces))
    }

    @Test
    fun `a value of a type that is not known is gone through as an array if its length is taken`() {
        val traces = run("static int f() { int n = 0; for (int i = 0; i < Config.names.length; i++) n++; return n; }")
        assertTrue(traces.size > 1)
    }

    @Test
    fun `an overload that is not there is not taken for the one that is`() {
        assertEquals(listOf("LT;g(Ljava/lang/String;)I"), calls(run("int f(String s) { return g(s) + 1; } void g(int x) { }")))
    }
}
