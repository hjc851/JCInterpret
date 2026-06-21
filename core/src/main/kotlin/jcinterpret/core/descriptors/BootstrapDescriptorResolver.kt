package jcinterpret.core.descriptors

import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.MethodSignature
import jcinterpret.signature.MethodTypeSignature
import jcinterpret.signature.PrimitiveTypeSignature
import jcinterpret.signature.QualifiedMethodSignature
import jcinterpret.signature.SignatureParser
import jcinterpret.signature.TypeSignature
import org.objectweb.asm.Type
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

class BootstrapDescriptorResolver: DescriptorResolver() {

    // todo: cache descriptors

    private val cache = mutableMapOf<String, ClassTypeDescriptor>()

    override fun tryResolveDescriptor(sig: ClassTypeSignature): ClassTypeDescriptor? {

        val className = sig.className.replace('/', '.')

        if (cache.containsKey(className)) {
            return cache[className]
        }

        try {

            val cls = Class.forName(className)

            val bootstrapClassTypeDescriptor = BootstrapClassTypeDescriptor(cls)

            cache[className] = bootstrapClassTypeDescriptor

            return bootstrapClassTypeDescriptor

        } catch (e: ClassNotFoundException) {
            return null
        }
    }

    override fun tryResolveDescriptor(sig: QualifiedMethodSignature): MethodDescriptor? {

        val classDescriptor = tryResolveDescriptor(sig.declaringClassSignature) as BootstrapClassTypeDescriptor

        return classDescriptor.methods[sig.toString()]
    }

    internal class BootstrapClassTypeDescriptor(val cls: Class<*>): ClassTypeDescriptor() {

        override val signature: ClassTypeSignature

        override val superclass: ClassTypeSignature?
        override val interfaces: List<ClassTypeSignature>

        override val innerclasses: List<ClassTypeSignature>
        override val outerclass: ClassTypeSignature?
        override val enclosingMethod: QualifiedMethodSignature?

        override val fields: Map<String, FieldDescriptor>
        override val methods: Map<String, MethodDescriptor>

        init {
            this.signature = SignatureParser(Type.getDescriptor(cls)).parseClassTypeSignature()

            this.superclass = if (cls.superclass != null) getClassTypeSignature(cls.superclass) else null

            this.interfaces = cls.interfaces.map { getClassTypeSignature(it) }

            this.innerclasses = cls.declaredClasses.map { getClassTypeSignature(it) }
            this.outerclass = if (cls.declaringClass != null) getClassTypeSignature(cls.declaringClass) else null
            this.enclosingMethod = if (cls.isLocalClass) resolveDeclaringMethod() else null

            // todo: these may need to lookup the class hierarchy?
            this.fields = cls.fields.map { BootstrapFieldDescriptor(it) }.associateBy { it.name }
            this.methods =
                (cls.constructors.map { BootstrapConstructorMethodDescriptor(it) }.associateBy { it.qualifiedSignature.toString() }) +
                (cls.declaredMethods.map { BootstrapMethodDescriptor(it) }.associateBy { it.qualifiedSignature.toString() })
        }

        private fun resolveDeclaringMethod(): QualifiedMethodSignature {

            if (!this.cls.isLocalClass) {
                throw IllegalStateException("Not a local class")
            }

            val declaringMethod = this.cls.enclosingMethod
            val declaringClass = declaringMethod.declaringClass

            val declaringClassSignature = getClassTypeSignature(declaringClass)

            val argumentTypes = declaringMethod.parameters.map { getTypeSignature(it.type) }
                .toTypedArray()
            val returnType = getTypeSignature(declaringMethod.returnType)

            val declaringMethodTypeSignature = MethodTypeSignature(argumentTypes, returnType)
            val declaringMethodSignature = MethodSignature(declaringMethod.name, declaringMethodTypeSignature)

            return QualifiedMethodSignature(declaringClassSignature, declaringMethodSignature)
        }
    }

    class BootstrapFieldDescriptor(val field: Field): FieldDescriptor() {
        override val name: String
        override val type: TypeSignature
        override val isStatic: Boolean
            get() = Modifier.isStatic(this.field.modifiers)

        init {
            this.name = field.name
            this.type = getTypeSignature(field.type)
        }
    }

    class BootstrapConstructorMethodDescriptor(val constructor: Constructor<*>): MethodDescriptor() {

        override val qualifiedSignature: QualifiedMethodSignature
        override val exceptions: List<ClassTypeSignature>

        override val isStatic: Boolean
            get() = Modifier.isStatic(constructor.modifiers)
        override val isAbstract: Boolean
            get() = Modifier.isAbstract(constructor.modifiers)
        override val isVararg: Boolean
            get() = this.constructor.isVarArgs

        init {

            // drop the fist arg (added in for this)
            val argumentTypes = constructor.parameters.drop(1).map { getTypeSignature(it.type) }
                .toTypedArray()

            val methodTypeSignature = MethodTypeSignature(argumentTypes, PrimitiveTypeSignature.VOID)
            val methodSignature = MethodSignature("<init>", methodTypeSignature)

            this.qualifiedSignature = QualifiedMethodSignature(getClassTypeSignature(constructor.declaringClass), methodSignature)
            this.exceptions = constructor.exceptionTypes.map { getClassTypeSignature(it) }
        }
    }

    class BootstrapMethodDescriptor(val method: Method): MethodDescriptor() {

        override val qualifiedSignature: QualifiedMethodSignature
        override val exceptions: List<ClassTypeSignature>

        override val isStatic: Boolean
            get() = Modifier.isStatic(method.modifiers)
        override val isAbstract: Boolean
            get() = Modifier.isAbstract(method.modifiers)
        override val isVararg: Boolean
            get() = this.method.isVarArgs

        init {

            val argumentTypes = method.parameters.map { getTypeSignature(it.type) }
                .toTypedArray()
            val returnType = getTypeSignature(method.returnType)

            val methodTypeSignature = MethodTypeSignature(argumentTypes, returnType)
            val methodSignature = MethodSignature(method.name, methodTypeSignature)

            this.qualifiedSignature = QualifiedMethodSignature(getClassTypeSignature(method.declaringClass), methodSignature)
            this.exceptions = method.exceptionTypes.map { getClassTypeSignature(it) }
        }
    }
}

private fun getClassTypeSignature(cls: Class<*>): ClassTypeSignature {
    return SignatureParser(Type.getDescriptor(cls)).parseClassTypeSignature()
}

private fun getTypeSignature(cls: Class<*>): TypeSignature {
    return SignatureParser(Type.getDescriptor(cls)).parseTypeSignature()
}