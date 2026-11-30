package jcinterpret.core.descriptors

import jcinterpret.core.memory.stack.*
import jcinterpret.signature.*

//
//  Descriptors
//

interface Descriptor

interface TypeDescriptor: Descriptor {
    val signature: TypeSignature
    val defaultValue: StackValue
    val stackType: StackType
}

abstract class ReferenceTypeDescriptor: TypeDescriptor {
    abstract override val signature: ReferenceTypeSignature

    override val defaultValue: StackValue
        get() = StackNil

    override val stackType: StackType
        get() = StackType.REFERENCE

    override fun toString(): String {
        return signature.toString()
    }
}

abstract class ClassTypeDescriptor: ReferenceTypeDescriptor() {
    abstract override val signature: ClassTypeSignature

    abstract val superclass: ClassTypeSignature?
    abstract val interfaces: List<ClassTypeSignature>

    open val isInterface: Boolean get() = false

    abstract val outerclass: ClassTypeSignature?
    abstract val innerclasses: List<ClassTypeSignature>
    abstract val enclosingMethod: QualifiedMethodSignature?

    abstract val fields: Map<String, FieldDescriptor>
    abstract val methods: Map<String, MethodDescriptor>
}

class ArrayTypeDescriptor (
    override val signature: ArrayTypeSignature,
    val componentType: TypeDescriptor
): ReferenceTypeDescriptor()

enum class PrimitiveTypeDescriptor (
    override val signature: PrimitiveTypeSignature,
    override val defaultValue: StackValue,
    override val stackType: StackType,
    val boxedType: ClassTypeSignature
): TypeDescriptor {
    BOOLEAN(PrimitiveTypeSignature.BOOLEAN, StackBoolean(false), StackType.BOOLEAN, BoxedTypeSignature.BOOLEAN),
    BYTE(PrimitiveTypeSignature.BYTE, StackByte(0), StackType.BYTE, BoxedTypeSignature.BYTE),
    CHAR(PrimitiveTypeSignature.CHAR, StackChar('\u0000'), StackType.CHAR, BoxedTypeSignature.CHARACTER),
    SHORT(PrimitiveTypeSignature.SHORT, StackShort(0), StackType.SHORT, BoxedTypeSignature.SHORT),
    INT(PrimitiveTypeSignature.INT, StackInt(0), StackType.INT, BoxedTypeSignature.INTEGER),
    LONG(PrimitiveTypeSignature.LONG, StackLong(0), StackType.LONG, BoxedTypeSignature.LONG),
    FLOAT(PrimitiveTypeSignature.FLOAT, StackFloat(0.0f), StackType.FLOAT, BoxedTypeSignature.FLOAT),
    DOUBLE(PrimitiveTypeSignature.DOUBLE, StackDouble(0.0), StackType.DOUBLE, BoxedTypeSignature.DOUBLE),
    VOID (PrimitiveTypeSignature.VOID, StackNil, StackType.VOID, BoxedTypeSignature.VOID)
}

abstract class MethodDescriptor: Descriptor {
    abstract val qualifiedSignature: QualifiedMethodSignature
    val signature: MethodSignature
        get() = qualifiedSignature.methodSignature

    val parameters: List<TypeSignature>
        get() = qualifiedSignature.methodSignature.typeSignature.argumentTypes.toList()

    abstract val exceptions: List<ClassTypeSignature>

    abstract val isStatic: Boolean
    abstract val isAbstract: Boolean
    abstract val isVararg: Boolean
    open val isPrivate: Boolean get() = false

    override fun toString(): String {
        return qualifiedSignature.toString()
    }
}

abstract class FieldDescriptor: Descriptor {
    abstract val name: String
    abstract val type: TypeSignature

    abstract val isStatic: Boolean

    /** The value of a compile-time constant, which a field has even before its class is initialised. */
    open val constant: Any? get() = null

    override fun toString(): String {
        return "$name: $type"
    }
}