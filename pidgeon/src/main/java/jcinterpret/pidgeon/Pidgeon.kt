package jcinterpret.pidgeon

import jcinterpret.core.ExecutionConfig
import com.opencsv.CSVWriter
import jcinterpret.comparison.iterative.Kinds
import jcinterpret.core.JavaConcolicInterpreterFactory
import jcinterpret.core.JavaConcolicInterpreterFactory.ExecutionMode
import jcinterpret.core.bytecode.BytecodeLibrary
import jcinterpret.core.bytecode.BytecodeLibraryFactory
import jcinterpret.core.descriptors.DescriptorLibraryFactory
import jcinterpret.core.descriptors.qualifiedSignature
import jcinterpret.core.source.SourceLibraryFactory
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
import jcinterpret.pipeline.PairResult
import jcinterpret.pipeline.Project
import jcinterpret.pipeline.Submission
import jcinterpret.pipeline.SubmissionComparison
import jcinterpret.pipeline.TraceModelBuilder
import jcinterpret.pipeline.TraceStore
import jcinterpret.signature.QualifiedMethodSignature
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
        if (run.compares) timed("Comparison") { run.compare() }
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
        maxPaths = document.maxPaths,
        endlessInput = document.endlessInput,
        systemProperties = document.systemProperties,
        typicalInput = document.typicalInput
    )

    private val jdk = document.jdkHome?.let { Jdk.of(root.resolve(it)) } ?: Jdk.running
    private val level = document.languageLevel ?: jdk.languageLevel
    val compares = document.compare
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
    private fun writeDirectory(target: Path, isComplete: () -> Boolean = { true }, write: (Path) -> Unit) {
        Files.createDirectories(target.parent)
        val partial = Files.createTempDirectory(target.parent, ".partial")
        try {
            write(partial)
            if (isComplete()) Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE)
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

        // The paths of a project that have yet to be explored take memory
        val pool = ForkJoinPool(minOf(Runtime.getRuntime().availableProcessors().toLong(), Runtime.getRuntime().maxMemory() / MEMORY_PER_PROJECT).coerceAtLeast(1).toInt())
        try {
            pool.submit {
                pending.parallelStream().forEach { path ->
                    val id = path.fileName.toString()
                    attempt(id, null) { load(id, path)?.let { trace(it) } }
                }
            }.get()
        } finally {
            pool.shutdown()
        }
    }

    private fun load(id: String, path: Path): Project? {
        val sources = FileUtils.listFiles(path, ".java")
        val libraries = document.globalLibraries.map { root.resolve(it) } +
            document.projectLibraries?.get(id).orEmpty().map { root.resolve(it) }

        val units = Parser.parse(sources, libraries, FileUtils.listDirectories(path), jdk, level)
        val errors = units.flatMap { it.messages.toList() }
            .filter { it.message.contains("Syntax error") || (it.message.contains("cannot be resolved") && !document.fragments) }

        if (errors.isNotEmpty()) {
            failures.add(Failure(id, null, "does not compile: ${errors.first().message}" + if (errors.size > 1) " and ${errors.size - 1} more" else ""))
            return null
        }

        val bytecode = if (isBytecode) BytecodeLibraryFactory.build(path) else BytecodeLibrary(emptyMap(), emptyMap(), emptyMap())
        return Project(
            id,
            path,
            units,
            DescriptorLibraryFactory.build(units, libraries, jdk, bytecode.takeIf { isBytecode }, document.fragments),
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

        val succeeded = AtomicBoolean()
        val finished = attempt(project.id, null) {
            writeDirectory(traceRoot.resolve(project.id), { succeeded.get() }) { directory ->
                project.entries.parallelStream().forEach { entry ->
                    val signature = entry.binding.qualifiedSignature()
                    val file = directory.resolve(fileName(signature.toString()) + TraceStore.EXTENSION)
                    val done = attempt(project.id, signature.toString()) { trace(project, signature, file) }
                    if (done == null) Files.deleteIfExists(file) else succeeded.set(true)
                }
            }
        }
        if (finished != null && succeeded.get()) traced.add(project.id)
    }

    private fun trace(project: Project, sig: QualifiedMethodSignature, file: Path) {
        val interpreter = JavaConcolicInterpreterFactory.build(
            if (isBytecode) ExecutionMode.PROJECT_BYTECODE else ExecutionMode.SOURCECODE,
            sig,
            project.descriptorLibrary,
            project.sourceLibrary,
            project.bytecodeLibrary,
            config
        )

        var paths = 0
        var truncated = 0
        TraceStore.Writer(file, sig).use { store ->
            // Written by another thread, which the next path is only ever a little ahead of
            val writer = Executors.newSingleThreadExecutor()
            try {
                val ahead = ArrayDeque<Future<*>>()
                interpreter.execute { trace ->
                    paths++
                    if (trace.records.any { it is TraceRecord.Truncated }) truncated++
                    ahead.addLast(writer.submit { store.add(trace) })
                    if (ahead.size > 2) ahead.removeFirst().get()
                }
                ahead.forEach { it.get() }
            } finally {
                writer.shutdownNow()
                writer.awaitTermination(1, TimeUnit.MINUTES)
            }
        }
        if (interpreter.budgetExhausted) println("${project.id} $sig: has more paths than the ${config.maxPaths} explored")
        interpreter.unsupported?.let { println("${project.id} $sig: some paths were cut short: ${it.msg}") }
        if (truncated > 0) println("${project.id} $sig: $truncated of $paths paths were cut short by a limit")
    }

    private fun fileName(signature: String) = signature.replace(Regex("[/\\\\:*?\"<>|]"), ".")

    //
    //  Graphs
    //

    // One at a time, as they take a lot of memory
    fun generateGraphs() {
        for (project in directories(traceRoot)) {
            val id = project.fileName.toString()
            val files = Files.list(project).use { files -> files.filter { it.toString().endsWith(TraceStore.EXTENSION) }.sorted().toList() }

            for (file in files) {
                val entryPoint = file.fileName.toString().removeSuffix(TraceStore.EXTENSION)
                val target = graphRoot.resolve(id).resolve(entryPoint)
                if (Files.notExists(target)) attempt(id, entryPoint) { generateGraphs(id, file, target) }
            }
        }
    }

    private fun generateGraphs(id: String, file: Path, target: Path) = TraceStore.open(file).use { store ->
        if (store.size > 0) generateGraphs(id, store, target)
    }

    private fun generateGraphs(id: String, store: TraceStore, target: Path) {
        println("Building graphs of $id ${store.entryPoint} (${store.size} traces)")
        val build = { i: Int -> TraceModelBuilder.build(id, i, store[i]) }

        // How many traces there is room for at a time depends on how large they are
        val largest = store.sizes.max().toLong()
        val condensed = ExecutionGraphCondenser(0.9, room(largest * BYTES_PER_RECORD)).condenseIndices(store.size, build)
        println("\tCondensed to ${condensed.size}")

        writeDirectory(target) { directory ->
            DocumentUtils.writeJson(
                directory.resolve("manifest.json"),
                GraphManifest(id, store.entryPoint.toString(), condensed.mapIndexed { i, (_, weight) -> i.toString() to weight }.toMap())
            )

            val pool = ForkJoinPool(room(largest * EXPORTED_BYTES_PER_RECORD))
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

    /** Compares every project that there are traces of with the others, the most unusual pairs first. */
    fun compare() {
        val kinds = Kinds()
        val submissions = directories(traceRoot).mapNotNull { project ->
            val id = project.fileName.toString()
            attempt(id, null) {
                val stores = Files.list(project).use { files -> files.filter { TraceStore.isStore(it) }.sorted().toList() }
                val largest = stores.maxOfOrNull { path -> TraceStore.open(path).use { it.sizes.maxOrNull() ?: 0 } } ?: 0
                Submission.load(id, stores, kinds, room(largest.toLong() * BYTES_PER_RECORD))
            }
        }

        val results = SubmissionComparison.compare(submissions)
            .sortedWith(compareByDescending<PairResult> { it.standOut ?: 0.0 }.thenByDescending { it.similarity })
        CSVWriter(Files.newBufferedWriter(traceRoot.resolveSibling("similarity.csv"))).use { out ->
            out.writeNext(arrayOf("first", "second", "similarity", "standOut", "unusual"))
            for (it in results) out.writeNext(arrayOf(it.first, it.second, "%.4f".format(Locale.ROOT, it.similarity), it.standOut?.let { s -> "%.2f".format(Locale.ROOT, s) } ?: "", it.isUnusual.toString()))
        }

        val others = SubmissionComparison.MIN_OTHERS
        if (results.any { it.standOut == null }) println("There are too few projects to say what is unusual, which takes ${others + 2}")
        else println("${results.count { it.isUnusual }} of ${results.size} pairs are unusually similar")
    }

    private fun room(bytes: Long): Int =
        (Runtime.getRuntime().maxMemory() / 2 / bytes.coerceAtLeast(1)).coerceIn(1, Runtime.getRuntime().availableProcessors().toLong()).toInt()

    private companion object {
        const val MEMORY_PER_PROJECT = 1L shl 29

        /** About what a trace and its graph take, and what they do along with what is needed to write one out. */
        const val BYTES_PER_RECORD = 3000
        const val EXPORTED_BYTES_PER_RECORD = 5000
    }
}
