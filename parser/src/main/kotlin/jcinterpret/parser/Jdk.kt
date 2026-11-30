package jcinterpret.parser

import java.nio.file.Files
import java.nio.file.Path

/**
 * The Java class library that programs are analysed against. Sources and descriptors must be
 * resolved against the same one, and it need not be the one running the interpreter.
 */
class Jdk private constructor(
    /** The root of a modular JDK (9 and later), or null if classes come from [archives]. */
    val modularHome: Path?,
    /** Archives holding the class library of a JDK up to 8. */
    val archives: List<Path>
) {
    /** Class path entries giving JDT the whole class library. */
    val parserClasspath: List<Path>
        get() = modularHome?.let { listOf(it.resolve("lib/jrt-fs.jar")) } ?: archives

    override fun toString() = "Jdk(${modularHome ?: archives})"

    companion object {
        /** The JDK running the interpreter. */
        val running: Jdk by lazy { of(Path.of(System.getProperty("java.home"))) }

        /** A JDK or JRE directory of any version, or a class library archive such as `rt.jar`. */
        fun of(path: Path): Jdk {
            if (Files.isRegularFile(path)) return Jdk(null, listOf(path))

            if (Files.isRegularFile(path.resolve("lib/jrt-fs.jar"))) return Jdk(path, emptyList())

            for (lib in listOf(path.resolve("jre/lib"), path.resolve("lib"))) {
                if (Files.isRegularFile(lib.resolve("rt.jar"))) {
                    val jars = listOf("rt.jar", "jsse.jar", "jce.jar", "charsets.jar").map { lib.resolve(it) }
                    return Jdk(null, jars.filter { Files.isRegularFile(it) })
                }
            }

            throw IllegalArgumentException("$path is not a JDK, JRE or class library archive")
        }
    }
}
