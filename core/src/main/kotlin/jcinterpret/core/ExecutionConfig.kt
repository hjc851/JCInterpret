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
    val endlessInput: Boolean = false,

    /**
     * System properties that are set, which `System.getProperty` gives. Any other is not known, so can be
     * set or not. Judges of programming contests set `ONLINE_JUDGE`, which programs check to read from files when not.
     */
    val systemProperties: Map<String, String> = emptyMap(),

    /**
     * With [endlessInput], take input to be as it usually is, as `InputShape` describes: what bytes or characters
     * are read from a buffer that input was read into decide how reading goes, rather than every possibility being
     * explored, a byte at a time. What is read remains symbolic.
     */
    val typicalInput: Boolean = false
)
