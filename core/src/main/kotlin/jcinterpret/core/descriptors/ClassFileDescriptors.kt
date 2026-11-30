package jcinterpret.core.descriptors

import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.QualifiedMethodSignature
import jcinterpret.signature.SignatureParser
import jcinterpret.signature.TypeSignature
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldNode
import org.objectweb.asm.tree.MethodNode

/** Describes a class from its class file: of a library, the JDK, or the program itself. */
class ClassFileClassTypeDescriptor (
    val node: ClassNode
): ClassTypeDescriptor() {
    override val signature = ClassTypeSignature(node.name)

    override val superclass = node.superName?.let { ClassTypeSignature(it) }
    override val interfaces = node.interfaces.map { ClassTypeSignature(it) }

    override val innerclasses = node.innerClasses
        .filter { it.outerName == node.name }
        .map { ClassTypeSignature(it.name) }

    override val outerclass = node.innerClasses
        .firstOrNull { it.name == node.name }?.outerName
        ?.let { ClassTypeSignature(it) }

    override val enclosingMethod = node.outerMethod?.let {
        SignatureParser("L${node.outerClass};$it${node.outerMethodDesc}").parseQualifiedMethodSignature()
    }

    override val fields: Map<String, FieldDescriptor> = node.fields
        .map { ClassFileFieldDescriptor(it) }
        .associateBy { it.name }

    override val methods: Map<String, MethodDescriptor> = node.methods
        .map { ClassFileMethodDescriptor(node, it) }
        .associateBy { it.signature.toString() }

    override val isInterface get() = node.access and Opcodes.ACC_INTERFACE != 0

    companion object {
        fun parse(bytes: ByteArray, withCode: Boolean = false) = ClassFileClassTypeDescriptor(readClass(bytes, withCode))
    }
}

class ClassFileMethodDescriptor (
    val owner: ClassNode,
    val node: MethodNode
): MethodDescriptor() {
    override val qualifiedSignature: QualifiedMethodSignature =
        SignatureParser("L${owner.name};${node.name}${node.desc}").parseQualifiedMethodSignature()

    override val exceptions = node.exceptions.map { ClassTypeSignature(it) }

    override val isStatic get() = node.access and Opcodes.ACC_STATIC != 0
    override val isAbstract get() = node.access and Opcodes.ACC_ABSTRACT != 0
    override val isVararg get() = node.access and Opcodes.ACC_VARARGS != 0

    override val isPrivate get() = node.access and Opcodes.ACC_PRIVATE != 0

    /** False for abstract and native methods, and those of classes read without code. */
    val hasCode get() = node.instructions.size() > 0
}

class ClassFileFieldDescriptor (
    val node: FieldNode
): FieldDescriptor() {
    override val name: String = node.name
    override val type: TypeSignature = SignatureParser(node.desc).parseTypeSignature()
    override val constant: Any? get() = node.value

    override val isStatic get() = node.access and Opcodes.ACC_STATIC != 0
}
