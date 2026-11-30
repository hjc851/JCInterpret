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
import jcinterpret.core.ctx.meta.Records
import jcinterpret.core.memory.heap.*
import jcinterpret.core.memory.stack.*
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.*
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.VarInsnNode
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

            "java/lang/runtime/SwitchBootstraps.typeSwitch", "java/lang/runtime/SwitchBootstraps.enumSwitch" -> switch(ctx, frame, node)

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
        val components = node.bsmArgs.drop(2).map { it as Handle }.map { it.name to SignatureParser(it.desc).parseTypeSignature() }
        val record = Records(ClassTypeSignature((node.bsmArgs[0] as Type).internalName), components)

        val other = if (node.name == "equals") frame.pop() as ReferenceValue else null
        val self = frame.pop() as ReferenceValue

        frame.push(when (node.name) {
            "equals" -> record.equals(ctx, self, other!!)
            "toString" -> record.toString(ctx, self)
            else -> record.hashCode(ctx)
        })
    }

    //
    //  Switches
    //

    /** Finds the first label, not before one given, that a value matches. Null is numbered -1. */
    private fun switch(ctx: ExecutionContext, frame: BytecodeExecutionFrame, node: InvokeDynamicInsnNode) {
        val labels = node.bsmArgs.toList()
        val owner = Type.getArgumentTypes(node.desc)[0]
        val types = labels.filterIsInstance<Type>().map { SignatureParser(it.descriptor).parseTypeSignature() }
        val enums = labels.filterIsInstance<ConstantDynamic>().filter { !isPrimitive(it) }.map { enumConstant(it).first }
        validateSignatures(ctx, *(types + enums).toTypedArray())
        enums.forEach { ctx.classArea.requireInitialised(it) }
        val isEnum = node.bsm.name == "enumSwitch"
        if (isEnum) {
            val type = ClassTypeSignature(owner.internalName)
            validateSignatures(ctx, type)
            ctx.classArea.requireInitialised(type)
        }

        val start = (frame.pop() as StackInt).value
        val top = frame.pop()
        // A component of a record can be a primitive, which only ever matches its own type
        val value = top as? ReferenceValue ?: ctx.heapArea.getOrBox(Operators.convert(ctx, top, SignatureParser(owner.descriptor).parseTypeSignature())).ref()

        fun result(index: Int): (ExecutionContext) -> Unit = { it.currentFrame.push(StackInt(index)) }

        fun test(c: ExecutionContext, index: Int) {
            if (index >= labels.size) return result(index)(c)
            val condition = when (val label = labels[index]) {
                is Type -> Operators.instanceOf(c, value, SignatureParser(label.descriptor).parseTypeSignature())
                is Int -> integer(c, value, label)
                is String -> if (isEnum) constant(c, value, ClassTypeSignature(owner.internalName), label) else string(c, value, label)
                is ConstantDynamic -> if (isPrimitive(label)) StackBoolean(top !is ReferenceValue && label.name == owner.descriptor) else enumConstant(label).let { (type, name) -> constant(c, value, type, name) }
                else -> throw UnsupportedLanguageFeature("The case $label is not supported (${frame.method})")
            }
            c.branch(condition, result(index)) { test(it, index + 1) }
        }

        ctx.branch(Operators.same(ctx, value, StackNil), result(-1)) { test(it, start) }
    }

    private fun isPrimitive(label: ConstantDynamic) = label.bootstrapMethod.name == "primitiveClass"

    /** Whether [instruction] begins a switch, to which it goes back if what a label asks for besides is not met. */
    fun isSwitch(instruction: AbstractInsnNode): Boolean {
        val following = generateSequence(instruction) { it.next }.filter { it.opcode >= 0 }.take(3).toList()
        val node = following.lastOrNull() as? InvokeDynamicInsnNode ?: return false
        return following[0] is VarInsnNode && following[1] is VarInsnNode && node.bsm.owner == "java/lang/runtime/SwitchBootstraps"
    }

    private fun integer(ctx: ExecutionContext, value: ReferenceValue, label: Int): StackValue {
        val box = ctx.heapArea.peek(value) as? BoxedStackValueObject ?: return StackBoolean(false)
        if (box.value.type != StackType.INT && Operators.promote(box.value.type) != StackType.INT) return StackBoolean(false)
        return Operators.binary(ctx, BinaryOperator.EQUALS, StackType.INT, Operators.convert(ctx, box.value, StackType.INT), StackInt(label))
    }

    private fun string(ctx: ExecutionContext, value: ReferenceValue, label: String): StackValue {
        val text = (ctx.heapArea.peek(value) as? BoxedStringObject)?.value ?: return StackBoolean(false)
        val other = ctx.heapArea.getOrAllocateString(label).ref()
        val result = if (text is ConcreteStringValue) StackBoolean(text.value == label)
        else BinaryOperationValue(value, other, StackType.BOOLEAN, BinaryOperator.EQUALS)
        ctx.records.add(TraceRecord.StackTransformation(value, other, result, BinaryOperator.EQUALS))
        return result
    }

    private fun constant(ctx: ExecutionContext, value: ReferenceValue, type: ClassTypeSignature, name: String): StackValue {
        val other = ctx.classArea.getClass(type).getStaticField(ctx, name, type).value as ReferenceValue
        val result = if (value == other || ctx.heapArea.peek(value) is ConcreteObject) StackBoolean(value == other)
        else BinaryOperationValue(value, other, StackType.BOOLEAN, BinaryOperator.EQUALS)
        ctx.records.add(TraceRecord.StackTransformation(value, other, result, BinaryOperator.EQUALS))
        return result
    }

    /** The class and name in a constant, which is written as `EnumDesc.of(ClassDesc.of(class), name)`. */
    private fun enumConstant(label: ConstantDynamic): Pair<ClassTypeSignature, String> {
        val type = label.getBootstrapMethodArgument(1) as ConstantDynamic
        return ClassTypeSignature((type.getBootstrapMethodArgument(1) as String).replace('.', '/')) to label.getBootstrapMethodArgument(2) as String
    }
}
