package jcinterpret.core

/** Settings for one interpreter run. Immutable, so concurrent runs cannot affect each other. */
data class ExecutionConfig (
    val loggingEnabled: Boolean = false,
    val maxRecursiveCalls: Int = 5,
    val maxLoopExecutions: Int = 10,

    /** Treat calls made by the entry point as library calls, for when every method is an entry point. */
    val allMethodCoverage: Boolean = false,

    /** How many paths are explored from an entry point before forks stop being followed. */
    val maxPaths: Int = 1000,

    /** How many instructions one path may execute. */
    val maxInstructions: Int = 1_000_000,

    /**
     * Take input to never run out: there is always more to read, and a buffer that is read into is filled.
     * Otherwise much of what is explored is of what happens when it does, at each place that it could.
     */
    val endlessInput: Boolean = false
)
