package jcinterpret.testkit

import jcinterpret.core.ExecutionConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest

/**
 * Checks the interpreter against the real JVM.
 *
 * Programs declare a class `T`. Results go in static fields of `T`, each of which the program must
 * assign explicitly: one the interpreter never writes is compared as missing.
 */
object Programs {
    private const val CLASS = "T"

    /** A program without symbolic branching: one path, ending in the same state as the JVM. */
    fun concrete(name: String, source: String, fixedBy: Phase? = null): DynamicTest = dynamicTest(name, fixedBy) {
        JvmOracle(CLASS, source).use { jvm ->
            val arguments = listOf(emptyArray<String>())
            val expected = jvm.run("main", listOf(Array<String>::class.java), arguments)

            val traces = InterpreterHarness.run(CLASS, source)
            assertEquals(1, traces.size, "number of paths")
            assertEquals(expected, PathEvaluator(traces.single(), arguments, concreteOnly = true).outcome(CLASS))
        }
    }

    /**
     * A program `static void main(<types>)` run symbolically. For each of [inputs], exactly one
     * path may be satisfied, and it must end in the state the JVM reaches.
     */
    fun symbolic(
        name: String,
        source: String,
        types: List<Class<*>>,
        inputs: List<List<Any?>>,
        fixedBy: Phase? = null,
        config: ExecutionConfig = ExecutionConfig(),
        paths: Int? = null
    ): DynamicTest = dynamicTest(name, fixedBy) {
        JvmOracle(CLASS, source).use { jvm ->
            val expected = inputs.map { jvm.run("main", types, it) }
            val traces = InterpreterHarness.run(CLASS, source, config = config)
            if (paths != null) assertEquals(paths, traces.size, "number of paths")

            inputs.zip(expected).forEach { (input, outcome) ->
                val matching = traces.map { PathEvaluator(it, input) }.filter { it.matches() }
                assertEquals(1, matching.size, "paths satisfied by $input, of ${traces.size}")
                assertEquals(outcome, matching.single().outcome(CLASS), "outcome for $input")
            }
        }
    }


}
