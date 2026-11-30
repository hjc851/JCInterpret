package jcinterpret.core

/** Settings for one interpreter run. Immutable, so concurrent runs cannot affect each other. */
data class ExecutionConfig (
    val loggingEnabled: Boolean = false,
    val maxRecursiveCalls: Int = 5,
    val maxLoopExecutions: Int = 10,
    val allMethodCoverage: Boolean = false
)
