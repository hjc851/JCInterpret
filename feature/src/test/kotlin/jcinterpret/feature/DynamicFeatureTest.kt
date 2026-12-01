package jcinterpret.feature

import jcinterpret.core.trace.TraceRecord
import jcinterpret.feature.extractor.DynamicFeatureExtractor
import jcinterpret.feature.featureset.FeatureSetWriter
import jcinterpret.pipeline.TraceStore
import jcinterpret.signature.SignatureParser
import jcinterpret.testconsole.features.featureset.FeatureSet
import jcinterpret.testkit.InterpreterHarness
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import weka.core.converters.ArffLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors

class DynamicFeatureTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `features of stored traces, some cut short, are written so that they can be read`() {
        val method = SignatureParser("LT;main([Ljava/lang/String;)V").parseQualifiedMethodSignature()
        val traces = InterpreterHarness.run("T", "public class T { static int r; public static void main(String[] a) { for (int i = 0; i < a.length; i++) if (a[i] == null) r++; } }")
        assertTrue(traces.any { trace -> trace.records.any { it is TraceRecord.Truncated } })

        val projects = Files.createDirectory(directory.resolve("traces"))
        for (project in listOf("some one-1", "some two-1")) {
            val file = Files.createDirectory(projects.resolve(project)).resolve("main${TraceStore.EXTENSION}")
            TraceStore.Writer(file, method).use { store -> traces.forEach { store.add(it) } }
        }

        val out = directory.resolve("features.arff")
        val work = Executors.newFixedThreadPool(2)
        val wait = Executors.newFixedThreadPool(2)
        try {
            FeatureSet().use { fs ->
                DynamicFeatureExtractor(work, wait).extract(projects, projects, fs, true, true, false)
                assertTrue(fs.getFeatureNames().none { "Truncated" in it })
                for (id in fs.getFeatureSetIds())
                    assertEquals(traces.size.toDouble(), fs.getFeatureSet(id).features().getValue("CONDITION_GRAPH_TREE_TERMINAL_COUNT").value.toString().toDouble())
                Files.newBufferedWriter(out).use { FeatureSetWriter.write(it, fs) { id -> id.split("-")[0] } }
            }
        } finally {
            work.shutdownNow()
            wait.shutdownNow()
        }

        val data = ArffLoader().apply { setFile(out.toFile()) }.dataSet
        assertEquals(2, data.numInstances())
        assertEquals(setOf("some one", "some two"), (0 until 2).map { data.instance(it).stringValue(data.numAttributes() - 1) }.toSet())
    }
}
