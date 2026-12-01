package jcinterpret.pidgeon

import jcinterpret.core.ExecutionConfig
import jcinterpret.core.JavaConcolicInterpreterFactory
import jcinterpret.core.JavaConcolicInterpreterFactory.ExecutionMode
import jcinterpret.core.bytecode.BytecodeLibrary
import jcinterpret.core.bytecode.BytecodeLibraryFactory
import jcinterpret.core.descriptors.DescriptorLibraryFactory
import jcinterpret.core.descriptors.qualifiedSignature
import jcinterpret.core.source.SourceLibraryFactory
import jcinterpret.core.trace.EntryPointExecutionTraces
import jcinterpret.core.trace.TraceRecord
import jcinterpret.document.ConfigDocument
import jcinterpret.document.DocumentUtils
import jcinterpret.entry.EntryPoint
import jcinterpret.entry.EntryPointFinder
import jcinterpret.graph.serialization.toSerializable
import jcinterpret.parser.Jdk
import jcinterpret.parser.Parser
import jcinterpret.pidgeon.utils.GraphExport
import jcinterpret.pidgeon.utils.GraphManifest
import jcinterpret.pipeline.ExecutionGraphCondenser
import jcinterpret.pipeline.FileUtils
import jcinterpret.pipeline.Project
import jcinterpret.pipeline.TraceModelBuilder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.util.Collections
import java.util.concurrent.ForkJoinPool
import kotlin.system.exitProcess

/** Something that could not be processed, leaving the rest to continue without it. */
data class Failure(val project: String, val entryPoint: String?, val reason: String) {
    override fun toString() = "$project${entryPoint?.let { " $it" } ?: ""}: $reason"
}

class Summary(val traced: List<String>, val failures: List<Failure>)

object Pidgeon {

    @JvmStatic
    fun main(args: Array<String>) {
        val path = args.singleOrNull()?.let { Paths.get(it) }
        if (path == null || !Files.isRegularFile(path)) {
            System.err.println("One argument is expected, the path to a config document.")
            exitProcess(2)
        }

        val summary = try {
            run(path)
        } catch (e: Exception) {
            System.err.println("Cannot run $path: ${e.message}")
            exitProcess(2)
        }

        println("Traced ${summary.traced.size} project(s), with ${summary.failures.size} failure(s)")
        summary.failures.forEach { System.err.println("\t$it") }
        exitProcess(if (summary.failures.isEmpty()) 0 else 1)
    }

    /** Generates the traces and graphs of each project that does not have them already. */
    fun run(configPath: Path): Summary {
        val path = configPath.toAbsolutePath()
        val run = Run(DocumentUtils.readJson(path, ConfigDocument::class), path.parent)

        timed("Trace generation") { run.generateTraces() }
        timed("Graph generation") { run.generateGraphs() }
        return Summary(run.traced.sorted(), run.failures.toList())
    }

    private fun timed(name: String, action: () -> Unit) {
        val start = Instant.now()
        action()
        println("$name took ${Duration.between(start, Instant.now()).seconds}s")
    }
}

private class Run(private val document: ConfigDocument, private val root: Path) {
    val traced: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val failures: MutableList<Failure> = Collections.synchronizedList(mutableListOf())

    private val config = ExecutionConfig(
        loggingEnabled = document.loggingEnabled,
        maxLoopExecutions = document.maxLoopExecutions,
        maxRecursiveCalls = document.maxRecursiveCalls,
        maxPaths = document.maxPaths
    )

    private val jdk = document.jdkHome?.let { Jdk.of(root.resolve(it)) } ?: Jdk.running
    private val level = document.languageLevel ?: jdk.languageLevel
    private val isBytecode = document.mode == "bytecode"

    private val projectsRoot = root.resolve(document.projectsRoot)
    private val traceRoot = root.resolve(document.output)
    private val graphRoot = traceRoot.resolveSibling("graphs")

    init {
        require(Files.isDirectory(projectsRoot)) { "Unknown projects root $projectsRoot" }
        for (library in document.globalLibraries) require(Files.exists(root.resolve(library))) { "Unknown library $library" }
        Files.createDirectories(traceRoot)
    }

    /** Runs [action], noting a failure of any kind other than running out of memory. */
    private fun <T> attempt(project: String, entryPoint: String?, action: () -> T): T? = try {
        action()
    } catch (e: Throwable) {
        // Which other threads report by way of other exceptions
        generateSequence(e) { it.cause }.firstOrNull { it is OutOfMemoryError }?.let { throw it }
        val origin = e.stackTrace.firstOrNull()?.let { " at $it" } ?: ""
        failures.add(Failure(project, entryPoint, "$e$origin"))
        null
    }

    private fun directories(path: Path): List<Path> = Files.list(path).use { files ->
        files.filter { Files.isDirectory(it) && !it.fileName.toString().startsWith(".") }.sorted().toList()
    }

    /** Fills a directory that only appears once it is complete, so that a failed run is not taken for a finished one. */
    private fun writeDirectory(target: Path, write: (Path) -> Unit) {
        Files.createDirectories(target.parent)
        val partial = Files.createTempDirectory(target.parent, ".partial")
        try {
            write(partial)
            Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            partial.toFile().deleteRecursively()
        }
    }

    //
    //  Traces
    //

    fun generateTraces() {
        val pending = directories(projectsRoot).filter { Files.notExists(traceRoot.resolve(it.fileName.toString())) }
        println("Generating traces of ${pending.size} project(s)")

        pending.parallelStream().forEach { path ->
            val id = path.fileName.toString()
            attempt(id, null) { load(id, path)?.let { trace(it) } }
        }
    }

    private fun load(id: String, path: Path): Project? {
        val sources = FileUtils.listFiles(path, ".java")
        val libraries = document.globalLibraries.map { root.resolve(it) } +
            document.projectLibraries?.get(id).orEmpty().map { root.resolve(it) }

        val units = Parser.parse(sources, libraries, FileUtils.listDirectories(path), jdk, level)
        val errors = units.flatMap { it.messages.toList() }
            .filter { it.message.contains("Syntax error") || it.message.contains("cannot be resolved") }

        if (errors.isNotEmpty()) {
            failures.add(Failure(id, null, "does not compile: ${errors.first().message}" + if (errors.size > 1) " and ${errors.size - 1} more" else ""))
            return null
        }

        val bytecode = if (isBytecode) BytecodeLibraryFactory.build(path) else BytecodeLibrary(emptyMap(), emptyMap(), emptyMap())
        return Project(
            id,
            path,
            units,
            DescriptorLibraryFactory.build(units, libraries, jdk, bytecode.takeIf { isBytecode }),
            SourceLibraryFactory.build(units),
            bytecode,
            EntryPointFinder.find(units, document.entryPoints?.get(id)?.toList() ?: emptyList(), level)
        )
    }

    private fun trace(project: Project) {
        println("Executing ${project.id}")
        if (project.entries.isEmpty()) {
            failures.add(Failure(project.id, null, "has no entry points"))
            return
        }

        val results = project.entries.parallelStream()
            .map { entry -> attempt(project.id, entry.binding.qualifiedSignature().toString()) { trace(project, entry) } }
            .toList()
            .filterNotNull()
        if (results.isEmpty()) return

        writeDirectory(traceRoot.resolve(project.id)) { directory ->
            for (traces in results)
                DocumentUtils.writeObject(directory.resolve(fileName(traces.entryPoint.toString()) + ".ser"), traces)
        }
        traced.add(project.id)
    }

    private fun trace(project: Project, entry: EntryPoint): EntryPointExecutionTraces {
        val sig = entry.binding.qualifiedSignature()
        val interpreter = JavaConcolicInterpreterFactory.build(
            if (isBytecode) ExecutionMode.PROJECT_BYTECODE else ExecutionMode.SOURCECODE,
            sig,
            project.descriptorLibrary,
            project.sourceLibrary,
            project.bytecodeLibrary,
            config
        )

        val traces = interpreter.execute()
        if (interpreter.budgetExhausted) println("${project.id} $sig: has more paths than the ${config.maxPaths} explored")

        val truncated = traces.count { trace -> trace.records.any { it is TraceRecord.Truncated } }
        if (truncated > 0) println("${project.id} $sig: $truncated of ${traces.size} paths were cut short by a limit")

        return EntryPointExecutionTraces(sig, traces.toTypedArray())
    }

    private fun fileName(signature: String) = signature.replace(Regex("[/\\\\:*?\"<>|]"), ".")

    //
    //  Graphs
    //

    // One at a time, as they take a lot of memory
    fun generateGraphs() {
        for (project in directories(traceRoot)) {
            val id = project.fileName.toString()
            val files = Files.list(project).use { files -> files.filter { it.toString().endsWith(".ser") }.sorted().toList() }

            for (file in files) {
                val entryPoint = file.fileName.toString().removeSuffix(".ser")
                val target = graphRoot.resolve(id).resolve(entryPoint)
                if (Files.notExists(target)) attempt(id, entryPoint) { generateGraphs(id, file, target) }
            }
        }
    }

    private fun generateGraphs(id: String, file: Path, target: Path) {
        val recorded = DocumentUtils.readObject(file, EntryPointExecutionTraces::class)
        if (recorded.executionTraces.isEmpty()) return

        println("Building graphs of $id ${recorded.entryPoint} (${recorded.executionTraces.size} traces)")
        val build = { i: Int -> TraceModelBuilder.build(id, i, recorded.executionTraces[i]) }

        // How many graphs there is room for at a time depends on how large they are
        val largest = recorded.executionTraces.maxOf { it.records.size }.toLong() * GRAPH_BYTES_PER_RECORD
        val room = (Runtime.getRuntime().maxMemory() / 2 / largest.coerceAtLeast(1)).coerceIn(1, Runtime.getRuntime().availableProcessors().toLong()).toInt()

        val condensed = ExecutionGraphCondenser(0.9, room).condenseIndices(recorded.executionTraces.size, build)
        println("\tCondensed to ${condensed.size}")

        writeDirectory(target) { directory ->
            DocumentUtils.writeJson(
                directory.resolve("manifest.json"),
                GraphManifest(id, recorded.entryPoint.toString(), condensed.mapIndexed { i, (_, weight) -> i.toString() to weight }.toMap())
            )

            val pool = ForkJoinPool(room)
            try {
                pool.submit {
                    condensed.indices.toList().parallelStream().forEach { i ->
                        val graph = GraphExport.limitDepth(build(condensed[i].first).ex.graph.toSerializable())
                        DocumentUtils.writeJson(directory.resolve("$i-pidg.json"), graph)
                    }
                }.get()
            } finally {
                pool.shutdown()
            }
        }
    }

    private companion object {
        /** About what the graph of a trace takes, along with what is needed to write it out. */
        const val GRAPH_BYTES_PER_RECORD = 4000
    }
}
