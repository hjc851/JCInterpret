package jcinterpret.core.descriptors

import jcinterpret.core.bytecode.BytecodeLibrary
import jcinterpret.parser.Jdk
import org.eclipse.jdt.core.dom.CompilationUnit
import java.nio.file.Path

object DescriptorLibraryFactory {
    fun build (
        compilationUnits: List<CompilationUnit>,
        libs: List<Path>,
        jdk: Jdk = Jdk.running,
        /** Classes to be executed as bytecode, for which that has to describe them. */
        bytecode: BytecodeLibrary? = null,
        /** Whether classes that are not there are taken to be of a library, as for fragments of larger programs. */
        fragments: Boolean = false
    ): DescriptorLibrary = DescriptorLibrary (
        listOfNotNull(
            bytecode?.let { BytecodeLibraryDescriptorResolver(it) },
            BindingDescriptorResolver(compilationUnits),
            ClassFileDescriptorResolver(libs, jdk),
            MissingDescriptorResolver().takeIf { fragments }
        )
    )
}
