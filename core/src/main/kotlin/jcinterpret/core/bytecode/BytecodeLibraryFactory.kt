package jcinterpret.core.bytecode

import jcinterpret.core.descriptors.ClassFileClassTypeDescriptor
import jcinterpret.core.descriptors.ClassFileFieldDescriptor
import jcinterpret.core.descriptors.ClassFileMethodDescriptor
import jcinterpret.core.descriptors.ClassPath
import jcinterpret.signature.QualifiedMethodSignature
import jcinterpret.signature.TypeSignature
import java.nio.file.Path

object BytecodeLibraryFactory {
    fun build(root: Path): BytecodeLibrary {
        val types = mutableMapOf<TypeSignature, ClassFileClassTypeDescriptor>()
        val methods = mutableMapOf<QualifiedMethodSignature, ClassFileMethodDescriptor>()
        val fields = mutableMapOf<String, ClassFileFieldDescriptor>()

        for (source in ClassPath.of(listOf(root)).sources) {
            for (bytes in source.all()) {
                val type = ClassFileClassTypeDescriptor.parse(bytes, withCode = true)
                types[type.signature] = type

                for (method in type.methods.values)
                    methods[method.qualifiedSignature] = method as ClassFileMethodDescriptor

                for (field in type.fields.values)
                    fields["${type.signature}.${field.name}"] = field as ClassFileFieldDescriptor
            }
        }

        return BytecodeLibrary(types, methods, fields)
    }
}
