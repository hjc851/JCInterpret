package jcinterpret.testkit

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.opentest4j.AssertionFailedError
import org.opentest4j.TestAbortedException

/** The safety net needs to be able to fail. */
class TestkitTest {

    @Test
    fun `an expected failure is skipped`() {
        assertThrows(TestAbortedException::class.java) { knownFailure(Phase.ENGINE) { fail<Unit>("bug") } }
    }

    @Test
    fun `an unexpected pass fails`() {
        assertThrows(AssertionFailedError::class.java) { knownFailure(Phase.ENGINE) { } }
    }

    @Test
    fun `an untagged failure fails`() {
        assertThrows(AssertionFailedError::class.java) { knownFailure(null) { fail<Unit>("bug") } }
    }

    @Test
    fun `a broken program is not a known failure`() {
        assertThrows(InvalidTestProgram::class.java) {
            knownFailure(Phase.ENGINE) { JvmOracle("T", "class T { int x = ; }").close() }
        }
    }

    @Test
    fun `the oracle reports state and exceptions from fresh classes`() {
        val source = "public class T { static int r; public static void main(int n) { r += n; if (n > 1) throw new IllegalStateException(); } }"
        JvmOracle("T", source).use {
            val types = listOf<Class<*>>(Int::class.javaPrimitiveType!!)
            assertEquals(Outcome(mapOf("r" to 1), null), it.run("main", types, listOf(1)))
            assertEquals(Outcome(mapOf("r" to 2), "java.lang.IllegalStateException"), it.run("main", types, listOf(2)))
        }
    }
}
