package jcinterpret.parser

import org.eclipse.jdt.core.JavaCore
import org.eclipse.jdt.core.dom.AST
import org.eclipse.jdt.core.dom.ASTParser
import org.eclipse.jdt.core.dom.CompilationUnit
import org.eclipse.jdt.core.dom.FileASTRequestor
import java.nio.file.Path

object Parser {
    val fileEncoding = "UTF-8"

    /**
     * One call at a time, as JDT keeps caches of JDK class libraries that are not safe to fill from
     * several threads. Doing so makes it, occasionally, unable to find even `java.lang.Object`.
     */
    @Synchronized
    fun parse(sources: List<Path>, libraries: List<Path>, sourceDirectories: List<Path>, jdk: Jdk = Jdk.running, level: String = jdk.languageLevel): List<CompilationUnit> {
        val parser = ASTParser.newParser(AST.getJLSLatest())
        parser.setCompilerOptions(mutableMapOf(
            JavaCore.COMPILER_SOURCE to level,
            JavaCore.COMPILER_COMPLIANCE to level,
            JavaCore.COMPILER_CODEGEN_TARGET_PLATFORM to level
        ))
        parser.setKind(ASTParser.K_COMPILATION_UNIT)
        parser.setResolveBindings(true)
        parser.setBindingsRecovery(true)
        parser.setEnvironment(
                (jdk.parserClasspath + libraries).map { it.toAbsolutePath().toString() }.toTypedArray(),
                sourceDirectories.map { it.toAbsolutePath().toString() }.toTypedArray(),
                Array(sourceDirectories.size) { fileEncoding },
                false
        )

        val requestor = AstRequestor()
        parser.createASTs(sources.map { it.toAbsolutePath().toString() }.toTypedArray(), Array(sources.size) { fileEncoding }, arrayOf(), requestor, null)

        return requestor.compilationUnits
    }

    /** Whether a problem is only that something the code uses is not there, as in a fragment of a larger program. */
    fun isMissing(message: String): Boolean = MISSING.any { it.containsMatchIn(message) }

    private val MISSING = listOf(
        Regex("cannot be resolved"), Regex("is undefined for the type"), Regex("^The method .* is undefined"),
        Regex("^The constructor .* is undefined"), Regex("is not applicable for the arguments"),
        Regex("must override or implement a supertype method")
    )

    private class AstRequestor : FileASTRequestor() {
        private val _compilationUnits = mutableListOf<CompilationUnit>()
        val compilationUnits get() = _compilationUnits

        override fun acceptAST(sourceFilePath: String, ast: CompilationUnit) {
            _compilationUnits.add(ast)
        }
    }
}