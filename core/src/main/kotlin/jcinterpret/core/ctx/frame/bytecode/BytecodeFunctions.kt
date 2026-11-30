package jcinterpret.core.ctx.frame.bytecode

import jcinterpret.core.control.UnsupportedLanguageFeature
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.Operators
import jcinterpret.core.ctx.frame.Instruction
import jcinterpret.core.ctx.frame.synthetic.SyntheticExecutionFrame
import jcinterpret.core.ctx.frame.synthetic.SyntheticInstruction
import jcinterpret.core.ctx.frame.synthetic.ReturnValue
import jcinterpret.core.ctx.frame.synthetic.ReturnVoid
import jcinterpret.core.ctx.meta.Intrinsics
import jcinterpret.core.memory.heap.*
import jcinterpret.core.memory.stack.*
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.*
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import java.util.*

/** The uses that Java compilers make of `invokedynamic`. */
object BytecodeFunctions: Instruction() {
    private val TO_STRING = SignatureParser("toString()Ljava/lang/String;").parseMethodSignature()

    fun link(ctx: ExecutionContext, frame: BytecodeExecutionFrame, node: InvokeDynamicInsnNode) {
        when ("${node.bsm.owner}.${node.bsm.name}") {
            "java/lang/invoke/LambdaMetafactory.metafactory",
            "java/lang/invoke/LambdaMetafactory.altMetafactory" -> createFunction(ctx, frame, node)

            "java/lang/invoke/StringConcatFactory.makeConcatWithConstants" -> {
                val recipe = node.bsmArgs[0] as String
                concat(ctx, frame, node, recipe, node.bsmArgs.drop(1))
            }
            "java/lang/invoke/StringConcatFactory.makeConcat" ->
                concat(ctx, frame, node, "\u0001".repeat(Type.getArgumentTypes(node.desc).size), emptyList())

            // The equals, hashCode and toString of a record
            "java/lang/runtime/ObjectMethods.bootstrap" -> recordMethod(ctx, frame, node)

            else -> throw UnsupportedLanguageFeature("The bootstrap method ${node.bsm.owner}.${node.bsm.name} is not supported (${frame.method})")
        }
    }

    //
    //  Lambda expressions and method references
    //

    private fun createFunction(ctx: ExecutionContext, frame: BytecodeExecutionFrame, node: InvokeDynamicInsnNode) {
        val type = ClassTypeSignature(Type.getReturnType(node.desc).internalName)
        validateSignatures(ctx, type)

        val handle = node.bsmArgs[1] as Handle
        val captured = Type.getArgumentTypes(node.desc)
        val values = frame.pop(captured.size).reversed()

        // A method reference checks its receiver when it is created
        if (handle.tag != Opcodes.H_INVOKESTATIC && handle.tag != Opcodes.H_NEWINVOKESPECIAL && !handle.name.startsWith("lambda$"))
            (values.firstOrNull() as? ReferenceValue)?.let { ctx.heapArea.dereference(it) }

        val implementation = listOf(handle.tag, handle.owner, handle.name, handle.desc, (node.bsmArgs[2] as Type).descriptor).joinToString(" ")
        val function = ctx.heapArea.allocateFunction(type, implementation, values)

        values.forEachIndexed { i, value ->
            val parameter = SignatureParser(captured[i].descriptor).parseTypeSignature()
            // As in the source, capturing `this` says nothing of the data that a function uses
            val isThis = i == 0 && handle.tag != Opcodes.H_INVOKESTATIC && handle.name.startsWith("lambda$")
            if (!isThis) {
                val default = ctx.descriptorLibrary.getDescriptor(parameter).defaultValue
                ctx.records.add(TraceRecord.ObjectFieldPut(function.ref(), "val\$$i", parameter, default, value))
            }
        }
        frame.push(function.ref())
    }

    /** Calls the method implementing a function, when that of its interface is called. */
    fun invoke(ctx: ExecutionContext, function: FunctionObject, sig: QualifiedMethodSignature, params: Array<StackValue>) {
        val (tag, owner, name, descriptor, instantiated) = function.implementation.split(" ")
        val target = BytecodeExecutor.signature(owner, name, descriptor)
        // The type of the interface method with type arguments, by which to convert
        val method = SignatureParser(instantiated).parseMethodTypeSignature()

        val instructions = Stack<SyntheticInstruction>()
        instructions.push(object: SyntheticInstruction() {
            override fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame) {
                if (sig.methodSignature.typeSignature.returnType == PrimitiveTypeSignature.VOID) ReturnVoid.execute(ctx, frame)
                frame.push(Operators.convert(ctx, frame.pop(), method.returnType))
                ReturnValue.execute(ctx, frame)
            }
        })
        instructions.push(object: SyntheticInstruction() {
            override fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame) =
                call(ctx, frame, tag.toInt(), target, function.captures, method.argumentTypes, params)
        })
        ctx.frames.push(SyntheticExecutionFrame("FUNCTION $target", instructions, Stack()))
    }

    private fun call(
        ctx: ExecutionContext, frame: SyntheticExecutionFrame, tag: Int, target: QualifiedMethodSignature,
        captures: List<StackValue>, types: Array<TypeSignature>, params: Array<StackValue>
    ) {
        validateSignatures(ctx, target)
        val declaring = ctx.classArea.getClass(target.declaringClassSignature)
        if (tag == Opcodes.H_INVOKESTATIC || tag == Opcodes.H_NEWINVOKESPECIAL) ctx.classArea.requireInitialised(target.declaringClassSignature)

        val arguments = (captures + params.mapIndexed { i, value ->
            if (value is ReferenceValue && types[i] is ReferenceTypeSignature) Operators.cast(ctx, value, types[i])
            value
        }).toMutableList()

        val self: ReferenceValue? = when (tag) {
            Opcodes.H_INVOKESTATIC -> null
            Opcodes.H_NEWINVOKESPECIAL -> ctx.heapArea.allocateObject(ctx, target.declaringClassSignature).ref().also { frame.push(it) }
            else -> arguments.removeAt(0).let { it as? ReferenceValue ?: ctx.heapArea.getOrBox(it).ref() }
        }

        val expected = target.methodSignature.typeSignature.argumentTypes
        val converted = Array(arguments.size) { Operators.convert(ctx, arguments[it], expected[it]) }

        if (self == null) {
            declaring.resolveStaticMethod(target.methodSignature).invoke(ctx, null, converted)
            return
        }

        ctx.heapArea.dereference(self)
        val type = ctx.heapArea.peek(self).lookupType
        validateSignatures(ctx, type)

        val declared = declaring.tryResolveVirtualMethod(target.methodSignature)
        val method = if (tag == Opcodes.H_INVOKESPECIAL || tag == Opcodes.H_NEWINVOKESPECIAL || declared?.desc?.isPrivate == true) declared
        else ctx.classArea.getClass(type).tryResolveVirtualMethod(target.methodSignature) ?: declared
        (method ?: throw NoSuchMethodException(target.toString())).invoke(ctx, self, converted)
    }

    //
    //  Strings
    //

    private fun concat(ctx: ExecutionContext, frame: BytecodeExecutionFrame, node: InvokeDynamicInsnNode, recipe: String, constants: List<Any>) {
        val types = Type.getArgumentTypes(node.desc)
        if (stringifyOperands(ctx, frame, node, types.size)) return

        val values = frame.pop(types.size).reversed().mapIndexed { i, value ->
            val type = SignatureParser(types[i].descriptor).parseTypeSignature()
            if (type is PrimitiveTypeSignature) Operators.convert(ctx, value, type) else value
        }

        val nextValue = values.iterator()
        val nextConstant = constants.iterator()
        val parts = mutableListOf<StringValue>()
        val text = StringBuilder()

        for (c in recipe) when (c) {
            '\u0001' -> {
                if (text.isNotEmpty()) parts.add(ConcreteStringValue(text.toString()))
                text.clear()
                parts.add(Operators.stringValue(ctx, nextValue.next()))
            }
            '\u0002' -> text.append(nextConstant.next())
            else -> text.append(c)
        }
        if (text.isNotEmpty()) parts.add(ConcreteStringValue(text.toString()))

        val result = parts.reduceOrNull { l, r -> Operators.concat(ctx, l, r) } ?: ConcreteStringValue("")
        frame.push(ctx.heapArea.allocateSymbolicString(ctx, result).ref())
    }

    /**
     * Replaces the first operand whose class defines `toString` by what that returns, after which the
     * instruction is executed again. Returns false once there are none.
     */
    private fun stringifyOperands(ctx: ExecutionContext, frame: BytecodeExecutionFrame, node: InvokeDynamicInsnNode, count: Int): Boolean {
        val base = frame.operands.size - count

        for (i in base until frame.operands.size) {
            val ref = frame.operands[i] as? ReferenceValue ?: continue
            if (ctx.heapArea.isNull(ref) || ctx.heapArea.mayBeNull(ref)) continue

            val obj = ctx.heapArea.peek(ref)
            if (obj is SymbolicArray || obj is BoxedStringObject) continue
            validateSignatures(ctx, obj.lookupType)

            val enumName = Intrinsics.enumName(ctx, ref)
            val method = ctx.classArea.getClass(obj.lookupType).tryResolveVirtualMethod(TO_STRING)
            if (method?.isProvided == true) {
                frame.pc = node
                val instructions = Stack<SyntheticInstruction>()
                instructions.push(object: SyntheticInstruction() {
                    override fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame) {
                        val text = frame.pop()
                        (ctx.frames[ctx.frames.size - 2] as BytecodeExecutionFrame).operands[i] = text
                        ReturnVoid.execute(ctx, frame)
                    }
                })
                instructions.push(object: SyntheticInstruction() {
                    override fun execute(ctx: ExecutionContext, frame: SyntheticExecutionFrame) = method.invoke(ctx, ref, emptyArray())
                })
                ctx.frames.push(SyntheticExecutionFrame("STRING $ref", instructions, Stack()))
                return true
            }
            if (enumName != null) frame.operands[i] = enumName
        }
        return false
    }

    //
    //  Records
    //

    private fun recordMethod(ctx: ExecutionContext, frame: BytecodeExecutionFrame, node: InvokeDynamicInsnNode) {
        val fields = node.bsmArgs.drop(2).map { it as Handle }
        val owner = ClassTypeSignature((node.bsmArgs[0] as Type).internalName)
        fun values(obj: ObjectType) = fields.map { obj.load(owner, it.name, SignatureParser(it.desc).parseTypeSignature(), ctx) }

        val other = if (node.name == "equals") frame.pop() as ReferenceValue else null
        val self = ctx.heapArea.dereference(frame.pop() as ReferenceValue) as ObjectType

        frame.push(when (node.name) {
            "equals" -> equal(ctx, self, other!!, ::values)

            "toString" -> {
                val names = (node.bsmArgs[1] as String).split(";").filter { it.isNotEmpty() }
                val simpleName = owner.className.substringAfterLast('/').substringAfterLast('$')
                val parts = values(self).flatMapIndexed { i, value ->
                    listOf(ConcreteStringValue((if (i == 0) "" else ", ") + names[i] + "="), Operators.stringValue(ctx, value))
                }
                val all = listOf(ConcreteStringValue("$simpleName[")) + parts + ConcreteStringValue("]")
                ctx.heapArea.allocateSymbolicString(ctx, all.reduce { l, r -> Operators.concat(ctx, l, r) }).ref()
            }

            // How the hashes of fields are combined is not specified
            else -> ctx.heapArea.allocateSymbolic(ctx, PrimitiveTypeSignature.INT)
        })
    }

    private fun equal(ctx: ExecutionContext, self: ObjectType, ref: ReferenceValue, values: (ObjectType) -> List<StackValue>): StackValue {
        if (ctx.heapArea.isNull(ref)) return StackBoolean(false)
        val other = ctx.heapArea.peek(ref)
        if (other.id == self.id) return StackBoolean(true)
        if (other.type != self.type) return if (other is SymbolicObject) ctx.heapArea.allocateSymbolic(ctx, PrimitiveTypeSignature.BOOLEAN) else StackBoolean(false)

        val results = values(self).zip(values(other as ObjectType)).map { (l, r) ->
            when {
                l !is ReferenceValue || r !is ReferenceValue -> Operators.binary(ctx, BinaryOperator.EQUALS, Operators.promote(l.type, r.type), l, r)
                l.id == r.id -> StackBoolean(true)
                ctx.heapArea.isNull(l) || ctx.heapArea.isNull(r) -> StackBoolean(ctx.heapArea.isNull(l) && ctx.heapArea.isNull(r))
                else -> {
                    val a = ctx.heapArea.peek(l)
                    val b = ctx.heapArea.peek(r)
                    if (a is BoxedStringObject && b is BoxedStringObject && a.value is ConcreteStringValue && b.value is ConcreteStringValue) StackBoolean(a.value == b.value)
                    else ctx.heapArea.allocateSymbolic(ctx, PrimitiveTypeSignature.BOOLEAN)
                }
            }
        }
        if (results.any { it is StackBoolean && !it.value }) return StackBoolean(false)
        return results.filter { it !is StackBoolean }
            .reduceOrNull { l, r -> Operators.binary(ctx, BinaryOperator.AND, StackType.BOOLEAN, l, r) } ?: StackBoolean(true)
    }
}
