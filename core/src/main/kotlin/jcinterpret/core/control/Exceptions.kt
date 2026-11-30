package jcinterpret.core.control

import jcinterpret.core.memory.stack.ReferenceValue
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.QualifiedMethodSignature

// These are for control flow, so do not collect a stack trace

abstract class JCException(message: String? = null): Exception(message, null, false, false)

class ReturnException(val value: StackValue?, val method: QualifiedMethodSignature?): JCException()

class ThrowException(val ref: ReferenceValue): JCException()

/** An exception that the JVM would raise, which the program is able to catch. */
class JavaFault(val type: String): JCException(type)

class HaltException(val msg: String): JCException(msg)

/** The current instruction is to be executed again, once something has been done. */
abstract class RetryFault: JCException()

class ClassAreaFault(val sigs: Set<ClassTypeSignature>): RetryFault()

/** Static initialisers are to be run. Those of [types] are pushed in order, so the last runs first. */
class InitialisationFault(val types: List<ClassTypeSignature>): RetryFault()

class UnsupportedLanguageFeature(val msg: String): JCException(msg)
