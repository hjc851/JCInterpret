package jcinterpret.core.descriptors

import org.eclipse.jdt.core.dom.CompilationUnit
import java.nio.file.Path

object DescriptorLibraryFactory {
    fun build (
        compilationUnits: List<CompilationUnit>,
        libs: List<Path>,
        includeBootstrap: Boolean = false
    ): DescriptorLibrary {

        val resolvers = mutableListOf<DescriptorResolver>(
            BindingDescriptorResolver(compilationUnits),
            ClassFileDescriptorResolver(libs)
        )

        if (includeBootstrap) {
            resolvers.add(BootstrapDescriptorResolver())
        }

        return DescriptorLibrary (
            resolvers
        )
    }
}