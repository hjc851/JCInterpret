package jcinterpret.core.descriptors

import jcinterpret.signature.*
import org.eclipse.jdt.core.dom.IMethodBinding
import org.eclipse.jdt.core.dom.ITypeBinding
import java.util.WeakHashMap

/**
 * The signatures of bindings, which are asked for with almost every instruction. Bindings belong to a
 * parse, so are not kept from being collected, and each thread has its own so as not to wait for others.
 */
private class SignatureCache {
    val types = WeakHashMap<ITypeBinding, TypeSignature>()
    val methods = WeakHashMap<IMethodBinding, QualifiedMethodSignature>()
}

private val caches = ThreadLocal.withInitial { SignatureCache() }

fun ITypeBinding.signature(): TypeSignature {
    val cache = caches.get().types
    return cache[this] ?: makeSignature().also { cache[this] = it }
}

private fun ITypeBinding.makeSignature(): TypeSignature {
    when {
        this.isNullType -> return ClassTypeSignature.OBJECT

        // A type that is not there, as for a fragment of a larger program, is known by its name
        this.isRecovered && !this.isPrimitive -> return missingSignature()

        this.isPrimitive -> {
            return when (this.name) {
                "byte" -> PrimitiveTypeSignature.BYTE
                "char" -> PrimitiveTypeSignature.CHAR
                "double" -> PrimitiveTypeSignature.DOUBLE
                "float" -> PrimitiveTypeSignature.FLOAT
                "int" -> PrimitiveTypeSignature.INT
                "long" -> PrimitiveTypeSignature.LONG
                "short" -> PrimitiveTypeSignature.SHORT
                "void" -> PrimitiveTypeSignature.VOID
                "boolean" -> PrimitiveTypeSignature.BOOLEAN

                else -> throw IllegalArgumentException("Unknown primitive type $this")
            }
        }

        this.isAnonymous -> {
            return ClassTypeSignature(binaryName.replace(".", "/"))
        }

        this.isCapture -> {
            return this.erasure.signature()
        }

        this.isGenericType -> {
            val qname = this.qualifiedName
            val bname = this.binaryName
            val sig = "L${bname.replace(".", "/")};"
            return SignatureParser(sig).parseClassTypeSignature()
        }

        this.isIntersectionType -> {
            return this.erasure.signature()
        }

        this.isParameterizedType -> {
            val erasure = this.erasure
            val sig = erasure.signature()
            return sig
        }

        this.isUpperbound -> {
            return this.erasure.signature()
        }

        this.isWildcardType -> {
            return this.erasure.signature()
        }

        this.isTypeVariable -> {
            return this.erasure.signature()
        }

        this.isClass || this.isInterface || this.isEnum || this.isRecord -> {
            if (this.binaryName == null) return missingSignature()
            val sig = "L${this.binaryName.replace(".", "/")};"
            return SignatureParser(sig).parseClassTypeSignature()
        }

        this.isArray -> {
            return ArrayTypeSignature(this.componentType.signature())
        }

        else -> throw IllegalArgumentException("Unknown type binding classification")
    }
}

/** The name of a type that is not there, as it was written, without its type arguments. */
private fun ITypeBinding.missingSignature(): TypeSignature {
    if (isArray) return ArrayTypeSignature(componentType.signature())
    val name = (erasure ?: this).qualifiedName.ifEmpty { this.name }.substringBefore('<').substringBefore('[')
    return ClassTypeSignature(name.ifEmpty { "java.lang.Object" }.replace('.', '/'))
}

fun IMethodBinding.qualifiedSignature(): QualifiedMethodSignature {
    val cache = caches.get().methods
    return cache[this] ?: makeQualifiedSignature().also { cache[this] = it }
}

private fun IMethodBinding.makeQualifiedSignature(): QualifiedMethodSignature {
    val decClass = this.declaringClass.signature() as ClassTypeSignature
    val sig = this.signature()

    return QualifiedMethodSignature(decClass, sig)
}

fun IMethodBinding.signature(): MethodSignature {
    if (this.methodDeclaration != this) {
        val declaration = this.methodDeclaration
        val dsig = declaration.signature()
        return dsig
    }

    val name = if (this.isConstructor) "<init>" else this.name
    val params = this.parameterTypes.map { it.signature() }.toTypedArray()
    val retn = this.returnType.signature()

    return MethodSignature(
        name,
        MethodTypeSignature(params, retn)
    )
}

object BindingUtils {
    fun qualifiedSignature(binding: IMethodBinding): QualifiedMethodSignature {
        return binding.qualifiedSignature()
    }
}