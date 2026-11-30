package jcinterpret.testkit

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider

/** What a program did: the final value of each static field, or the exception that escaped it. */
data class Outcome(val fields: Map<String, Any?>, val uncaught: String?)

/** Compiles a program once and runs it on the real JVM, each time from freshly loaded classes. */
class JvmOracle(val className: String, source: String, release: Int = 8): AutoCloseable {

    val directory: Path = Files.createTempDirectory("jcinterpret-oracle")

    init {
        val file = directory.resolve("$className.java")
        Files.writeString(file, source)

        val errors = java.io.ByteArrayOutputStream()
        val status = ToolProvider.getSystemJavaCompiler()
            .run(null, errors, errors, "--release", "$release", "-Xlint:none", "-proc:none", "-d", directory.toString(), file.toString())
        if (status != 0) {
            close()
            throw InvalidTestProgram("Program does not compile:\n$errors")
        }
    }

    fun run(method: String, parameterTypes: List<Class<*>>, arguments: List<Any?>): Outcome {
        URLClassLoader(arrayOf(directory.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use { loader ->
            val cls = loader.loadClass(className)
            val entry = cls.getDeclaredMethod(method, *parameterTypes.toTypedArray())
            entry.isAccessible = true

            val uncaught = try {
                entry.invoke(null, *arguments.toTypedArray())
                null
            } catch (e: InvocationTargetException) {
                e.targetException.javaClass.name
            }

            val fields = cls.declaredFields
                .filter { Modifier.isStatic(it.modifiers) && !Modifier.isFinal(it.modifiers) && !it.isSynthetic }
                .associate { it.isAccessible = true; it.name to it.get(null) }

            return Outcome(fields, uncaught)
        }
    }

    override fun close() {
        directory.toFile().deleteRecursively()
    }
}
