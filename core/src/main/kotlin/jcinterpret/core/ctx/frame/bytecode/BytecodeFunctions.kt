package jcinterpret.core.ctx.frame.bytecode

import jcinterpret.core.control.UnsupportedLanguageFeature
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.memory.heap.FunctionObject
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.signature.QualifiedMethodSignature

object BytecodeFunctions {
    fun invoke(ctx: ExecutionContext, function: FunctionObject, sig: QualifiedMethodSignature, params: Array<StackValue>) {
        throw UnsupportedLanguageFeature("Bytecode is not interpreted: $sig")
    }
}
