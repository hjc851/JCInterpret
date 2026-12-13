package jcinterpret.document

data class ConfigDocument (
    val title: String = "",

    /** Holds a directory for each project. Paths are relative to the configuration file. */
    val projectsRoot: String,

    /** Where traces are written. Graphs are written to a `graphs` directory next to it. */
    val output: String,

    val globalLibraries: List<String> = emptyList(),
    val projectLibraries: Map<String, Array<String>>? = null,

    /** JDT keys of methods, by project, to use as entry points besides those that are found. */
    val entryPoints: Map<String, Array<String>>? = null,

    val loggingEnabled: Boolean = false,
    val maxRecursiveCalls: Int = 5,
    val maxLoopExecutions: Int = 10,

    /** How many paths are explored from an entry point. */
    val maxPaths: Int = 200,

    /** The JDK to resolve library classes against, or an `rt.jar`. Defaults to the running JDK. */
    val jdkHome: String? = null,

    /** The version of Java that projects are written in, such as `1.8` or `21`. Defaults to that of the JDK. */
    val languageLevel: String? = null,

    /** Whether to execute the `source` of projects, or the `bytecode` of class files found with it. */
    val mode: String = "source",

    /**
     * Whether to compare the projects with each other, as submissions for the same task. The result is
     * written to `similarity.csv` next to the output.
     */
    val compare: Boolean = false,

    /** Whether input is taken to never run out, as described in `ExecutionConfig`. */
    val endlessInput: Boolean = true,

    /** System properties that are set, as described in `ExecutionConfig`. By default those that judges set. */
    val systemProperties: Map<String, String> = mapOf("ONLINE_JUDGE" to "true"),

    /**
     * Whether projects may be fragments of larger programs, which use types, fields and methods that are not
     * there. Those are taken to be of a library, and what is done with them recorded as calls to it.
     */
    val fragments: Boolean = false,

    /** Whether input is taken to be as it usually is, as described in `ExecutionConfig`. */
    val typicalInput: Boolean = true
) {
    init {
        require(maxRecursiveCalls >= 0) { "maxRecursiveCalls must not be negative" }
        require(maxLoopExecutions >= 0) { "maxLoopExecutions must not be negative" }
        require(maxPaths > 0) { "maxPaths must be positive" }
        require(mode == "source" || mode == "bytecode") { "mode must be source or bytecode, not $mode" }
    }
}
