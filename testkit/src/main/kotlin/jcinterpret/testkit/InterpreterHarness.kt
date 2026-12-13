package jcinterpret.testkit

import jcinterpret.core.ExecutionConfig
import jcinterpret.core.JavaConcolicInterpreterFactory
import jcinterpret.core.JavaConcolicInterpreterFactory.ExecutionMode
import jcinterpret.core.bytecode.BytecodeLibrary
import jcinterpret.core.bytecode.BytecodeLibraryFactory
import jcinterpret.core.descriptors.DescriptorLibraryFactory
import jcinterpret.core.descriptors.qualifiedSignature
import jcinterpret.core.source.SourceLibraryFactory
import jcinterpret.core.trace.ExecutionTrace
import jcinterpret.parser.Jdk
import jcinterpret.parser.Parser
import jcinterpret.signature.ClassTypeSignature
import org.eclipse.jdt.core.dom.ASTVisitor
import org.eclipse.jdt.core.dom.CompilationUnit
import org.eclipse.jdt.core.dom.MethodDeclaration
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration
import java.nio.file.Files
import java.nio.file.Path

/**
 * Interprets a single-file program. The entry point is the static method [entryName] of the class
 * [className].
 */
object InterpreterHarness {

    fun run(
        className: String,
        source: String,
        entryName: String = "main",
        config: ExecutionConfig = ExecutionConfig(),
        mode: ExecutionMode = ExecutionMode.SOURCECODE,
        jdk: Jdk = Jdk.running,
        /** Whether a program may use types, fields and methods that it does not have, as a fragment does. */
        fragment: Boolean = false
    ): List<ExecutionTrace> {
        val directory = Files.createTempDirectory("jcinterpret-test")
        try {
            val file = directory.resolve("$className.java")
            Files.writeString(file, source)

            val units = Parser.parse(listOf(file), emptyList(), emptyList(), jdk)
            val problems = units.flatMap { it.problems.toList() }.filter { it.isError && !(fragment && Parser.isMissing(it.message)) }
            if (problems.isNotEmpty())
                throw InvalidTestProgram("Program does not parse: ${problems.map { it.message }}")

            return JavaConcolicInterpreterFactory.build(
                mode,
                findEntry(units, className, entryName).resolveBinding().qualifiedSignature(),
                DescriptorLibraryFactory.build(units, emptyList(), jdk, fragments = fragment),
                SourceLibraryFactory.build(units),
                BytecodeLibrary(emptyMap(), emptyMap(), emptyMap()),
                config
            ).execute()
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    private fun findEntry(units: List<CompilationUnit>, className: String, entryName: String): MethodDeclaration {
        val found = mutableListOf<MethodDeclaration>()
        for (unit in units) unit.accept(object : ASTVisitor() {
            override fun visit(node: MethodDeclaration): Boolean {
                val owner = node.parent as? AbstractTypeDeclaration
                if (owner?.resolveBinding()?.name == className && node.name.identifier == entryName) found.add(node)
                return true
            }
        })
        return found.singleOrNull()
            ?: throw InvalidTestProgram("Expected one method $className.$entryName, found ${found.size}")
    }

    /** Interprets the class files in a directory. */
    fun runBytecode(
        className: String,
        directory: Path,
        entryName: String = "main",
        config: ExecutionConfig = ExecutionConfig()
    ): List<ExecutionTrace> {
        val bytecode = BytecodeLibraryFactory.build(directory)
        val entry = bytecode.getDeclaration(ClassTypeSignature(className))!!.methods.values
            .singleOrNull { it.signature.name == entryName }
            ?: throw InvalidTestProgram("Expected one method $className.$entryName")

        return JavaConcolicInterpreterFactory.build(
            ExecutionMode.PROJECT_BYTECODE,
            entry.qualifiedSignature,
            DescriptorLibraryFactory.build(emptyList(), emptyList(), bytecode = bytecode),
            SourceLibraryFactory.build(emptyList()),
            bytecode,
            config
        ).execute()
    }
}
