package jcinterpret.core

import jcinterpret.core.memory.stack.ConcreteValue
import jcinterpret.core.trace.TraceRecord
import jcinterpret.testkit.InterpreterHarness
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** System properties that are set are known, and others are not. */
class SystemPropertiesTest {
    private val judged = ExecutionConfig(systemProperties = mapOf("ONLINE_JUDGE" to "true"))

    private fun reached(body: String, config: ExecutionConfig) =
        InterpreterHarness.run("T", "public class T { static int r; public static void main(String[] a) { $body } }", config = config)
            .flatMap { t -> t.records.filterIsInstance<TraceRecord.StaticFieldPut>().filter { it.field == "r" }.map { (it.newValue as? ConcreteValue<*>)?.value } }
            .toSet()

    private val asking = "if (System.getProperty(\"ONLINE_JUDGE\") == null) r = 1; else r = 2;"

    @Test
    fun `a property that is set is known`() {
        assertEquals(setOf(2), reached(asking, judged))
        assertEquals(setOf(4), reached("r = System.getProperty(\"ONLINE_JUDGE\").length();", judged))
    }

    @Test
    fun `one that is not can be set or not`() {
        assertEquals(setOf(1, 2), reached(asking, ExecutionConfig()))
        assertEquals(setOf(1, 2), reached("if (System.getProperty(\"LOCAL\") == null) r = 1; else r = 2;", judged))
    }
}
