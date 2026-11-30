package jcinterpret.core.descriptors

import jcinterpret.parser.Jdk
import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.QualifiedMethodSignature
import java.nio.file.Path

class ClassFileDescriptorResolver (
    private val classpaths: List<ClassPath>
): DescriptorResolver() {

    /** Resolves as a JVM would: classes of the JDK cannot be replaced by a library. */
    constructor(libraries: List<Path>, jdk: Jdk = Jdk.running): this(listOf(ClassPath.of(jdk), ClassPath.of(libraries)))

    override fun tryResolveDescriptor(sig: ClassTypeSignature): ClassTypeDescriptor? =
        classpaths.firstNotNullOfOrNull { it.tryResolve(sig.className) }

    override fun tryResolveDescriptor(sig: QualifiedMethodSignature): MethodDescriptor? =
        tryResolveDescriptor(sig.declaringClassSignature)?.methods?.get(sig.methodSignature.toString())
}
