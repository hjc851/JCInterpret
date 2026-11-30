package jcinterpret.testkit

import jcinterpret.core.ExecutionConfig
import jcinterpret.core.trace.ExecutionTrace
import jcinterpret.core.trace.TraceRecord
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.DynamicNode
import org.junit.jupiter.api.DynamicContainer.dynamicContainer

/**
 * Checks the interpreter against the real JVM, executing both source and bytecode.
 *
 * Programs declare a class `T`. Results go in static fields of `T`, each of which the program must
 * assign explicitly: one the interpreter never writes is compared as missing.
 */
object Programs {
    private const val CLASS = "T"

    // Compiled to make the most use of invokedynamic, which an earlier one does without
    private const val RELEASE = 21

    /** Leaves out fields that are not results, such as final ones. */
    private fun results(expected: Outcome, actual: Outcome) = actual.copy(fields = actual.fields.filterKeys { it in expected.fields })

    private fun inBothEngines(name: String, source: String, fixedBy: Phase?, release: Int, check: (JvmOracle, () -> List<ExecutionTrace>) -> Unit, config: ExecutionConfig) =
        dynamicContainer(name, listOf(
            dynamicTest("$name, source", fixedBy) {
                JvmOracle(CLASS, source, release).use { jvm -> check(jvm) { InterpreterHarness.run(CLASS, source, config = config) } }
            },
            dynamicTest("$name, bytecode", fixedBy) {
                JvmOracle(CLASS, source, maxOf(release, RELEASE)).use { jvm -> check(jvm) { InterpreterHarness.runBytecode(CLASS, jvm.directory, config = config) } }
            }
        ))

    /** A program without symbolic branching: one path, ending in the same state as the JVM. */
    fun concrete(name: String, source: String, fixedBy: Phase? = null, release: Int = 8): DynamicNode = inBothEngines(name, source, fixedBy, release, { jvm, run ->
        val arguments = listOf(emptyArray<String>())
        val expected = jvm.run("main", listOf(Array<String>::class.java), arguments)

        val traces = run()
        assertEquals(1, traces.size, "number of paths")
        // Being cut short can go unnoticed, if what is left out makes no difference to the result
        assertEquals(emptyList<TraceRecord>(), traces.single().records.filter { it is TraceRecord.Truncated })
        assertEquals(expected, results(expected, PathEvaluator(traces.single(), arguments, concreteOnly = true).outcome(CLASS)))
    }, ExecutionConfig())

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
        paths: Int? = null,
        release: Int = 8
    ): DynamicNode = inBothEngines(name, source, fixedBy, release, { jvm, run ->
        val expected = inputs.map { jvm.run("main", types, it) }
        val traces = run()
        Assumptions.assumeTrue(traces.size < config.maxPaths, "too many paths to explore all of them")
        if (paths != null) assertEquals(paths, traces.size, "number of paths")

        inputs.zip(expected).forEach { (input, outcome) ->
            val matching = traces
                .filter { trace -> trace.records.none { it is TraceRecord.Truncated } }
                .map { PathEvaluator(it, input) }
                .filter { it.matches() }
            assertEquals(1, matching.size, "paths satisfied by $input, of ${traces.size}")
            assertEquals(outcome, results(outcome, matching.single().outcome(CLASS)), "outcome for $input")
        }
    }, config)
}
