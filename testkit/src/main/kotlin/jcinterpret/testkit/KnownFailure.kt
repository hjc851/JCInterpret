package jcinterpret.testkit

import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assumptions.abort
import org.junit.jupiter.api.DynamicTest

/** Marks a test that documents a bug, naming the plan phase that removes it. */
enum class Phase { RESOLUTION, ENGINE, LANGUAGE, BYTECODE, GRAPHS }

/**
 * Runs [body], expecting it to fail when [fixedBy] is given. Such a test is reported as skipped,
 * and fails as soon as [body] passes, so that a tag cannot outlive its bug.
 */
fun knownFailure(fixedBy: Phase?, body: () -> Unit) {
    if (fixedBy == null) return body()

    try {
        body()
    } catch (e: OutOfMemoryError) {
        throw e
    } catch (e: Throwable) {
        // A timeout or a broken test is not evidence of the documented bug
        if (e is InterruptedException || e is InvalidTestProgram) throw e
        abort<Unit>("Known failure, fixed by $fixedBy: ${e.toString().take(300)}")
    }

    fail<Unit>("Passes, but is tagged as a known failure for $fixedBy. Remove the tag.")
}

fun dynamicTest(name: String, fixedBy: Phase? = null, body: () -> Unit): DynamicTest =
    DynamicTest.dynamicTest(name) { knownFailure(fixedBy, body) }

/** The test itself is at fault, for example because its program does not compile. */
class InvalidTestProgram(message: String, cause: Throwable? = null): Exception(message, cause)
