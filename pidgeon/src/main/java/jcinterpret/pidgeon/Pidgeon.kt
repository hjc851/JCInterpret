package jcinterpret.pidgeon

import jcinterpret.core.ExecutionConfig
import jcinterpret.core.JavaConcolicInterpreterFactory
import jcinterpret.core.TooManyContextsException
import jcinterpret.core.bytecode.BytecodeLibrary
import jcinterpret.core.control.UnsupportedLanguageFeature
import jcinterpret.core.descriptors.DescriptorLibraryFactory
import jcinterpret.core.descriptors.UnresolvableDescriptorException
import jcinterpret.core.descriptors.qualifiedSignature
import jcinterpret.core.source.SourceLibraryFactory
import jcinterpret.core.trace.EntryPointExecutionTraces
import jcinterpret.document.ConfigDocument
import jcinterpret.document.DocumentUtils
import jcinterpret.entry.EntryPointFinder
import jcinterpret.graph.serialization.toSerializable
import jcinterpret.parser.Jdk
import jcinterpret.parser.Parser
import jcinterpret.pidgeon.utils.FileUtils
import jcinterpret.pidgeon.utils.GraphManifest
import jcinterpret.pidgeon.utils.Project
import jcinterpret.pidgeon.utils.TraceModelBuilder
import jcinterpret.pidgeon.utils.condenser
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration
import java.time.Instant
import java.util.Date
import kotlin.collections.component1
import kotlin.collections.component2
import kotlin.collections.iterator
import kotlin.collections.plus
import kotlin.collections.toList

object Pidgeon {

    @JvmStatic
    fun main(args: Array<String>) {

        if (args.count() != 1)
            error("One argument is expected listing the path to a valid config document.")

        val docPath = Paths.get(args[0])

        if (!Files.exists(docPath) || !Files.isRegularFile(docPath))
            error("The passed argument is not a path to a file")

        val traceRoot = generateTraces(docPath)
        generateGraphs(traceRoot, traceRoot.parent.resolve("graphs"))
    }

    private fun generateTraces(docPath: Path): Path {

        val start = Instant.now()

        val document = DocumentUtils.readJson(docPath, ConfigDocument::class)
        val config = ExecutionConfig(
            loggingEnabled = document.loggingEnabled,
            maxLoopExecutions = document.maxLoopExecutions,
            maxRecursiveCalls = document.maxRecursiveCalls
        )

        val root = docPath.parent
        val projectsRoot = root.resolve(document.projectsRoot)
        val output = root.resolve(document.output)

        if (!Files.exists(output))
            Files.createDirectories(output)

        if (!Files.exists(projectsRoot))
            throw IllegalArgumentException("Unknown projects root $projectsRoot")

        val jdk = document.jdkHome?.let { Jdk.of(root.resolve(it)) } ?: Jdk.running
        val globalLibraries = document.globalLibraries.map { root.resolve(it) }
        val projectLibraries = document.projectLibraries?.map { it.key to it.value.map { root.resolve(it) } }?.toMap()
            ?: emptyMap()

        val projectPaths = Files.list(projectsRoot)
            .filter { Files.isDirectory(it) }
            .toList()
            .sorted()

        val dir = output

        //  Pre-Processing: Parse the projects
        println("Starting ${Date()}")
        println("Pre-Processing: Parsing the projects")
        val projects = projectPaths.parallelStream()
            .map { path ->
                val id = path.fileName.toString()

                val projDir = dir.resolve(id)
                if (Files.exists(projDir))
                    return@map null

                val sources = FileUtils.listFiles(path, ".java")
                val directories = FileUtils.listDirectories(path)
                val eps = document.entryPoints?.get(id)?.toList() ?: emptyList()
                val libraries = if (projectLibraries.containsKey(id)) {
                    globalLibraries + projectLibraries[id]!!
                } else {
                    globalLibraries
                }

                val compilationUnits = Parser.parse(sources, libraries, directories, jdk)
                val msg = compilationUnits.flatMap { it.messages.toList() }
                    .filter { it.message.contains("Syntax error") || it.message.contains("cannot be resolved") }

                if (msg.isNotEmpty()) {
                    System.err.println("Ignoring $id")
                    msg.forEach { println("\t${it.startPosition}:${it.length} ${it.message}") }
                    return@map null
                }

                val descriptorLibrary = DescriptorLibraryFactory.build(compilationUnits, libraries, jdk)
                val sourceLibrary = SourceLibraryFactory.build(compilationUnits)
                val entries = EntryPointFinder.find(compilationUnits, eps)

                return@map Project(
                    id,
                    path,
                    compilationUnits,
                    descriptorLibrary,
                    sourceLibrary,
                    BytecodeLibrary(emptyMap(), emptyMap(), emptyMap()),
                    entries
                )
            }.toList()
            .filterNotNull()

        println("Executing ${projects.size} projects")

        println("Generating Execution Traces")
        projects
            .parallelStream()
            .forEach { project ->
                try {
                    val projDir = dir.resolve(project.id)
                    if (Files.exists(projDir))
                        return@forEach

                    println("Executing ${project.id}")
                    val result = project.entries.parallelStream()
                        .map { entry ->
                            val sig = entry.binding.qualifiedSignature()
                            val interpreter = JavaConcolicInterpreterFactory.build(
                                JavaConcolicInterpreterFactory.ExecutionMode.SOURCECODE,
                                sig,
                                project.descriptorLibrary,
                                project.sourceLibrary,
                                project.bytecodeLibrary, config
                            )
                            val traces = interpreter.execute()
                            return@map entry to traces
                        }.toList()
                        .toMap()

                    Files.createDirectory(projDir)

                    val traceCount = result.values.sumOf { it.size }
                    if (traceCount == 0) System.err.println("WARNING: NO TRACES FOR ${project.id}")

                    for ((entry, traces) in result) {
                        val msig = entry.binding.qualifiedSignature()
                        val fout = projDir.resolve(msig.toString().replace("/", ".") + ".ser")
                        Files.createFile(fout)

                        val document = EntryPointExecutionTraces (
                            msig,
                            traces.toTypedArray()
                        )

                        DocumentUtils.writeObject(fout, document)
                    }

                } catch (e: UnsupportedLanguageFeature) {
                    System.err.println("Removing ${project.id} due to: ${e.msg}")
                } catch (e: TooManyContextsException) {
                    System.err.println("Too many contexts in ${project.id}")
                } catch (e: UnresolvableDescriptorException) {
                    System.err.println("${project.id}: Cannot resolve descriptor for type ${e.sig}")
                    e.printStackTrace()
                }
            }

        val finish = Instant.now()
        val elapsed = Duration.between(start, finish)

        println("Finished trace generation in ${elapsed.seconds}s")

        return output
    }

    private fun generateGraphs(root: Path, out: Path) {

        val start = Instant.now()

        //  List all the projects in the root directory
        val projects = Files.list(root)
            .filter { Files.isDirectory(it) && !Files.isHidden(it) }
            .use { it.toList() }
            .sortedBy { it.fileName.toString() }

        //  Iterate through the projects and process one by one (parallel uses too much memory)
        for (project in projects) {
            processProject(project, out.resolve(project.fileName.toString()))

            // Force clear the models from the heap
//            System.gc()
        }

        val finish = Instant.now()
        val elapsed = Duration.between(start, finish)

        println("Elapsed: ${elapsed.seconds}s")

        println("Finished generating graphs")
    }

    fun processProject(project: Path, out: Path) {
        val id = project.fileName.toString()

        //  The output directory will be ${root}/${id}
        val pout = out
        if (Files.notExists(pout)) Files.createDirectories(pout)

        //  List all of the execution traces for the project
        println("Loading $id")
        val entryPointTraceFiles = Files.list(project)
            .filter { !Files.isDirectory(it) && !Files.isHidden(it) && it.fileName.toString().endsWith(".ser")}
            .use { it.toList() }

        if (entryPointTraceFiles.isEmpty()) return

        for (entryPointFile in entryPointTraceFiles) {
            //  Load the trace
            val eptraces = DocumentUtils.readObject(entryPointFile, EntryPointExecutionTraces::class)
            val epsig = eptraces.entryPoint.toString().replace("/", ".")
                .replace("\"", ".")

            // No traces means no graph
            if (eptraces.executionTraces.isEmpty()) continue

            // This trace will be stored in ${root}/${id}/${ep}
            val epout = pout.resolve(epsig)
            if (Files.exists(epout)) continue
            if (Files.notExists(epout)) Files.createDirectory(epout)

            //  Build the entry point traces (i.e. construct the graphs + process)
            println("\tBuilding trace models for $epsig (${eptraces.executionTraces.size} traces)")
            val traceModels = (0 until eptraces.executionTraces.size).toList()
                .parallelStream()
                .map { index ->
                    TraceModelBuilder.build(id, index, eptraces.executionTraces[index])
                }
                .use { it.toList() }

            // Condense the traces by similarity
            println("\t\tCondensing models")
            val models = traceModels.let { condenser.condenseTraces(it) }

            //  Exit if we have no models
            if (models.isEmpty()) continue

            // Save the manifest of graph weightings
            DocumentUtils.writeJson(
                epout.resolve("manifest.json"),
                GraphManifest (
                    id,
                    eptraces.entryPoint.toString(),
                    models.mapIndexed { index, model -> index.toString() to model.weight }.toMap()
                )
            )

            // Write the traces to disk
            println("\tWriting graphs & data")
            (0 until models.size).toList()
                .parallelStream()
                .forEach { index ->
                    println("\t\t${index+1} of ${models.size}")
                    val weightedModel = models[index]
                    val traceModel = weightedModel.model

                    val executionGraph = traceModel.ex.graph
                    val egadapter = executionGraph.toSerializable()

                    DocumentUtils.writeJson(epout.resolve("$index-pidg.json"), egadapter)
                }

            println("\t\tFinished writing data")
        }
    }
}