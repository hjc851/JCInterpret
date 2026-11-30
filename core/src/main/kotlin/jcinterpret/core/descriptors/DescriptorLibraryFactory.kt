package jcinterpret.core.descriptors

import jcinterpret.parser.Jdk
import org.eclipse.jdt.core.dom.CompilationUnit
import java.nio.file.Path

object DescriptorLibraryFactory {
    fun build (
        compilationUnits: List<CompilationUnit>,
        libs: List<Path>,
        jdk: Jdk = Jdk.running
    ): DescriptorLibrary = DescriptorLibrary (
        listOf(
            BindingDescriptorResolver(compilationUnits),
            ClassFileDescriptorResolver(libs, jdk)
        )
    )
}
