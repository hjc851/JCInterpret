package jcinterpret.core.descriptors

import jcinterpret.parser.Jdk
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import java.net.URI
import java.nio.file.*
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import java.util.jar.JarFile
import java.util.zip.ZipFile

/** A place class files are read from. Implementations are safe for use by several threads. */
abstract class ClassSource {
    /** The class file of the class with internal name [className]. */
    abstract fun find(className: String): ByteArray?

    /** Every class file. */
    abstract fun all(): Sequence<ByteArray>
}

class DirectoryClassSource(private val root: Path): ClassSource() {
    override fun find(className: String): ByteArray? {
        val file = root.resolve("$className.class")
        return if (Files.isRegularFile(file)) Files.readAllBytes(file) else null
    }

    override fun all(): Sequence<ByteArray> {
        val files = Files.walk(root).use { paths ->
            paths.filter { it.toString().endsWith(".class") && Files.isRegularFile(it) }.sorted().toList()
        }
        return files.asSequence().map { Files.readAllBytes(it) }
    }
}

class ArchiveClassSource(path: Path): ClassSource() {
    private val archive = JarFile(path.toFile(), false, ZipFile.OPEN_READ, Runtime.version())

    override fun find(className: String): ByteArray? =
        archive.getJarEntry("$className.class")?.let { entry -> archive.getInputStream(entry).use { it.readBytes() } }

    override fun all(): Sequence<ByteArray> = archive.versionedStream()
        .filter { it.name.endsWith(".class") }
        .toList().asSequence()
        .map { entry -> archive.getInputStream(entry).use { it.readBytes() } }
}

/** The class library of a modular JDK. */
class RuntimeImageClassSource(home: Path): ClassSource() {
    private val files: FileSystem =
        if (home.toRealPath() == Path.of(System.getProperty("java.home")).toRealPath()) FileSystems.getFileSystem(URI.create("jrt:/"))
        else FileSystems.newFileSystem(URI.create("jrt:/"), mapOf("java.home" to home.toString()))

    private val modulesByPackage = ConcurrentHashMap<String, List<String>>()

    private fun modulesOf(packageName: String): List<String> = modulesByPackage.computeIfAbsent(packageName) {
        val directory = files.getPath("/packages", it.replace('/', '.'))
        if (!Files.isDirectory(directory)) emptyList()
        else Files.list(directory).use { modules -> modules.map { m -> m.fileName.toString() }.toList() }
    }

    override fun find(className: String): ByteArray? = modulesOf(className.substringBeforeLast('/', ""))
        .map { files.getPath("/modules", it, "$className.class") }
        .firstOrNull { Files.isRegularFile(it) }
        ?.let { Files.readAllBytes(it) }

    override fun all(): Sequence<ByteArray> = throw UnsupportedOperationException("Listing a whole JDK")
}

/** Finds classes in a list of [sources], the first of which takes precedence. */
class ClassPath(val sources: List<ClassSource>) {

    private val cache = ConcurrentHashMap<String, Optional<ClassFileClassTypeDescriptor>>()

    fun tryResolve(className: String): ClassFileClassTypeDescriptor? = cache.computeIfAbsent(className) { name ->
        val bytes = sources.firstNotNullOfOrNull { it.find(name) }
        // A class file whose name disagrees with its location does not define the class sought
        Optional.ofNullable(bytes?.let { ClassFileClassTypeDescriptor.parse(it) }?.takeIf { it.signature.className == name })
    }.orElse(null)

    companion object {
        private val jdks = ConcurrentHashMap<Pair<Path?, List<Path>>, ClassPath>()

        fun of(entries: List<Path>) = ClassPath(entries.map {
            if (Files.isDirectory(it)) DirectoryClassSource(it) else ArchiveClassSource(it)
        })

        /** The class library of [jdk]. Shared, as reading it is expensive and it does not change. */
        fun of(jdk: Jdk): ClassPath = jdks.computeIfAbsent(jdk.modularHome to jdk.archives) {
            jdk.modularHome?.let { ClassPath(listOf(RuntimeImageClassSource(it))) } ?: of(jdk.archives)
        }
    }
}

/** Reads the declarations in a class file and, if [withCode], the method bodies. */
internal fun readClass(bytes: ByteArray, withCode: Boolean): ClassNode {
    val node = ClassNode()
    val options = ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES
    ClassReader(bytes).accept(node, if (withCode) options else options or ClassReader.SKIP_CODE)
    return node
}
