package jcinterpret.pipeline

import com.caucho.hessian.io.Hessian2Input
import com.caucho.hessian.io.Hessian2Output
import jcinterpret.core.trace.ExecutionTrace
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.QualifiedMethodSignature
import jcinterpret.signature.SignatureParser
import java.io.BufferedOutputStream
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * The traces of an entry point in a file. They are written as they are made and read as they are needed,
 * as together they can be much larger than there is memory for.
 */
class TraceStore private constructor(private val file: ZipFile): Closeable {
    private val summary = file.getInputStream(file.getEntry(SUMMARY)).bufferedReader().use { it.readLines() }

    val entryPoint: QualifiedMethodSignature = SignatureParser(summary[0]).parseQualifiedMethodSignature()

    /** How many records each trace has. */
    val sizes: List<Int> = summary.drop(1).map { it.toInt() }
    val size get() = sizes.size

    /** Can be called by many threads at a time. */
    operator fun get(index: Int): ExecutionTrace =
        file.getInputStream(file.getEntry(index.toString())).buffered().use { Hessian2Input(it).readObject(ExecutionTrace::class.java) as ExecutionTrace }

    /** What each path decided and how it ended, which is little enough to have of all of them at once. */
    fun decisions(): List<List<TraceRecord>> = (0 until size).map { i ->
        val records = this[i].records
        records.filterIndexed { k, record -> record is TraceRecord.Assertion || k == records.size - 1 }
    }

    override fun close() = file.close()

    class Writer(path: Path, private val entryPoint: QualifiedMethodSignature): Closeable {
        private val file = ZipOutputStream(BufferedOutputStream(Files.newOutputStream(path), 1 shl 16)).apply { setLevel(1) }
        private val sizes = mutableListOf<Int>()

        fun add(trace: ExecutionTrace) {
            file.putNextEntry(ZipEntry(sizes.size.toString()))
            val out = Hessian2Output(file)
            out.writeObject(trace)
            out.flush()
            file.closeEntry()
            sizes.add(trace.records.size)
        }

        override fun close() {
            file.putNextEntry(ZipEntry(SUMMARY))
            file.write((listOf(entryPoint.toString()) + sizes).joinToString("\n").toByteArray())
            file.closeEntry()
            file.close()
        }
    }

    companion object {
        const val EXTENSION = ".traces"
        private const val SUMMARY = "summary"

        fun isStore(path: Path) = Files.isRegularFile(path) && !Files.isHidden(path) && path.toString().endsWith(EXTENSION)

        fun open(path: Path) = TraceStore(ZipFile(path.toFile()))
    }
}
