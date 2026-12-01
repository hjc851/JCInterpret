package jcinterpret.core.ctx.frame.bytecode

import jcinterpret.core.control.*
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.Operators
import jcinterpret.core.ctx.frame.Instruction
import jcinterpret.core.ctx.frame.interpreted.Construction
import jcinterpret.core.ctx.meta.Intrinsics
import jcinterpret.core.ctx.meta.Method
import jcinterpret.core.memory.heap.BoxedStackValueObject
import jcinterpret.core.memory.heap.ObjectType
import jcinterpret.core.memory.stack.*
import jcinterpret.core.memory.stack.BinaryOperator.*
import jcinterpret.core.memory.stack.StackType.BOOLEAN
import jcinterpret.core.memory.stack.StackType.BYTE
import jcinterpret.core.memory.stack.StackType.CHAR
import jcinterpret.core.memory.stack.StackType.SHORT
import jcinterpret.core.memory.stack.StackType.INT
import jcinterpret.core.memory.stack.StackType.LONG
import jcinterpret.core.memory.stack.StackType.FLOAT
import jcinterpret.core.memory.stack.StackType.DOUBLE
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.*
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes.*
import org.objectweb.asm.Type
import org.objectweb.asm.tree.*

/**
 * Executes the instructions of the JVM. Those that may need a class to be loaded or initialised
 * check that before taking operands, as they will be executed again.
 */
object BytecodeExecutor: Instruction() {

    private val PRIMITIVES = arrayOf(
        PrimitiveTypeSignature.BOOLEAN, PrimitiveTypeSignature.CHAR, PrimitiveTypeSignature.FLOAT, PrimitiveTypeSignature.DOUBLE,
        PrimitiveTypeSignature.BYTE, PrimitiveTypeSignature.SHORT, PrimitiveTypeSignature.INT, PrimitiveTypeSignature.LONG
    )

    private val ARITHMETIC = arrayOf(ADD, SUB, MUL, DIV, MOD)
    private val ARITHMETIC_TYPES = arrayOf(INT, LONG, FLOAT, DOUBLE)
    private val BITWISE = arrayOf(LSHIFT, RSHIFT, RSHIFT_UNSIGNED, AND, OR, XOR)
    private val COMPARISONS = arrayOf(EQUALS, NOTEQUALS, LESS, GREATEREQUALS, GREATER, LESSEQUALS)

    private fun type(descriptor: String) = SignatureParser(descriptor).parseTypeSignature()

    /** The type a class constant refers to, which is an array if it is written as a descriptor. */
    private fun classType(name: String): ReferenceTypeSignature =
        if (name.startsWith("[")) type(name) as ArrayTypeSignature else ClassTypeSignature(name)

    fun isConditional(opcode: Int) = opcode in IFEQ..IF_ACMPNE || opcode == IFNULL || opcode == IFNONNULL

    fun targets(instruction: AbstractInsnNode): List<LabelNode> = when (instruction) {
        is JumpInsnNode -> listOf(instruction.label)
        is TableSwitchInsnNode -> instruction.labels + instruction.dflt
        is LookupSwitchInsnNode -> instruction.labels + instruction.dflt
        else -> emptyList()
    }

    private val ExecutionContext.frame get() = currentFrame as BytecodeExecutionFrame

    fun execute(ctx: ExecutionContext, frame: BytecodeExecutionFrame, node: AbstractInsnNode) {
        when (val opcode = node.opcode) {
            NOP -> {}

            // Constants
            ACONST_NULL -> frame.push(StackNil)
            in ICONST_M1..ICONST_5 -> frame.push(StackInt(opcode - ICONST_0))
            LCONST_0, LCONST_1 -> frame.push(StackLong((opcode - LCONST_0).toLong()))
            FCONST_0, FCONST_1, FCONST_2 -> frame.push(StackFloat((opcode - FCONST_0).toFloat()))
            DCONST_0, DCONST_1 -> frame.push(StackDouble((opcode - DCONST_0).toDouble()))
            BIPUSH, SIPUSH -> frame.push(StackInt((node as IntInsnNode).operand))
            LDC -> constant(ctx, frame, (node as LdcInsnNode).cst)

            // Variables. ASM has replaced the forms with an index of their own, and wide ones
            in ILOAD..ALOAD -> {
                val index = (node as VarInsnNode).`var`
                frame.push(frame.locals[index] ?: throw IllegalStateException("Variable $index of ${frame.method} is not assigned"))
            }
            in ISTORE..ASTORE -> frame.locals[(node as VarInsnNode).`var`] = frame.pop()
            IINC -> {
                node as IincInsnNode
                val value = Operators.convert(ctx, frame.locals[node.`var`]!!, INT)
                frame.locals[node.`var`] = Operators.binary(ctx, ADD, INT, value, StackInt(node.incr))
            }

            // Arrays
            in IALOAD..SALOAD -> {
                val index = frame.pop()
                frame.push(Operators.load(ctx, frame.pop() as ReferenceValue, index))
            }
            in IASTORE..SASTORE -> {
                val value = frame.pop()
                val index = frame.pop()
                Operators.store(ctx, frame.pop() as ReferenceValue, index, value)
            }
            ARRAYLENGTH -> frame.push(Operators.arrayOf(ctx, frame.pop() as ReferenceValue).length())
            NEWARRAY -> {
                val component = PRIMITIVES[(node as IntInsnNode).operand - T_BOOLEAN]
                frame.push(Operators.newArray(ctx, component.boxToArray(1), listOf(frame.pop())))
            }
            ANEWARRAY -> {
                val component = classType((node as TypeInsnNode).desc)
                validateSignatures(ctx, component)
                frame.push(Operators.newArray(ctx, component.boxToArray(1), listOf(frame.pop())))
            }
            MULTIANEWARRAY -> {
                node as MultiANewArrayInsnNode
                val type = type(node.desc) as ArrayTypeSignature
                validateSignatures(ctx, type)
                frame.push(Operators.newArray(ctx, type, frame.pop(node.dims).reversed()))
            }

            // Operands
            POP -> frame.pop()
            POP2 -> if (!isWide(frame.pop())) frame.pop()
            DUP -> frame.push(frame.peek())
            DUP_X1 -> duplicate(frame, 1, 1)
            DUP_X2 -> duplicate(frame, 1, 2)
            DUP2 -> duplicate(frame, 2, 0)
            DUP2_X1 -> duplicate(frame, 2, 1)
            DUP2_X2 -> duplicate(frame, 2, 2)
            SWAP -> {
                val top = frame.pop()
                val below = frame.pop()
                frame.push(top)
                frame.push(below)
            }

            // Arithmetic
            in IADD..DREM -> {
                val op = ARITHMETIC[(opcode - IADD) / 4]
                binary(ctx, frame, op, ARITHMETIC_TYPES[(opcode - IADD) % 4])
            }
            in INEG..DNEG -> {
                val type = ARITHMETIC_TYPES[opcode - INEG]
                val value = Operators.convert(ctx, frame.pop(), type)
                frame.push(Operators.binary(ctx, MUL, type, value, Operators.convert(StackInt(-1), type)))
            }
            in ISHL..LUSHR -> {
                val type = if ((opcode - ISHL) % 2 == 0) INT else LONG
                val distance = Operators.convert(ctx, frame.pop(), INT)
                val value = Operators.convert(ctx, frame.pop(), type)
                frame.push(Operators.binary(ctx, BITWISE[(opcode - ISHL) / 2], type, value, distance))
            }
            in IAND..LXOR -> bitwise(ctx, frame, BITWISE[(opcode - ISHL) / 2], if ((opcode - IAND) % 2 == 0) INT else LONG)

            // Conversions
            I2L, F2L, D2L -> frame.push(Operators.convert(ctx, frame.pop(), LONG))
            I2F, L2F, D2F -> frame.push(Operators.convert(ctx, frame.pop(), FLOAT))
            I2D, L2D, F2D -> frame.push(Operators.convert(ctx, frame.pop(), DOUBLE))
            L2I, F2I, D2I -> frame.push(Operators.convert(ctx, frame.pop(), INT))
            I2B -> frame.push(Operators.convert(ctx, frame.pop(), BYTE))
            I2C -> frame.push(Operators.convert(ctx, frame.pop(), CHAR))
            I2S -> frame.push(Operators.convert(ctx, frame.pop(), SHORT))

            // Comparisons
            LCMP -> binary(ctx, frame, COMPARE, LONG)
            FCMPL -> binary(ctx, frame, COMPARE_LESS, FLOAT)
            FCMPG -> binary(ctx, frame, COMPARE_GREATER, FLOAT)
            DCMPL -> binary(ctx, frame, COMPARE_LESS, DOUBLE)
            DCMPG -> binary(ctx, frame, COMPARE_GREATER, DOUBLE)

            // Branches
            in IFEQ..IFLE -> {
                val condition = compareWithZero(ctx, COMPARISONS[opcode - IFEQ], frame.pop())
                branch(ctx, node as JumpInsnNode, condition)
            }
            in IF_ICMPEQ..IF_ICMPLE -> {
                val rhs = frame.pop()
                val lhs = frame.pop()
                branch(ctx, node as JumpInsnNode, compare(ctx, COMPARISONS[opcode - IF_ICMPEQ], lhs, rhs))
            }
            IF_ACMPEQ, IF_ACMPNE -> {
                val rhs = frame.pop() as ReferenceValue
                val lhs = frame.pop() as ReferenceValue
                val same = Operators.same(ctx, lhs, rhs)
                branch(ctx, node as JumpInsnNode, if (opcode == IF_ACMPEQ) same else Operators.not(ctx, same))
            }
            IFNULL, IFNONNULL -> {
                val isNull = Operators.same(ctx, frame.pop() as ReferenceValue, StackNil)
                branch(ctx, node as JumpInsnNode, if (opcode == IFNULL) isNull else Operators.not(ctx, isNull))
            }
            GOTO -> frame.jump(ctx, node, (node as JumpInsnNode).label)
            TABLESWITCH -> {
                node as TableSwitchInsnNode
                val cases = node.labels.mapIndexed { i, label -> node.min + i to label }.filter { it.second != node.dflt }
                switch(ctx, node, frame.pop(), cases, node.dflt)
            }
            LOOKUPSWITCH -> {
                node as LookupSwitchInsnNode
                switch(ctx, node, frame.pop(), node.keys.zip(node.labels), node.dflt)
            }

            // Subroutines, that finally blocks used to be compiled to. The address is kept as a position
            JSR -> {
                frame.push(StackInt(frame.desc.node.instructions.indexOf(node) + 1))
                frame.pc = (node as JumpInsnNode).label
            }
            RET -> frame.pc = frame.desc.node.instructions[(frame.locals[(node as VarInsnNode).`var`] as StackInt).value]

            // Returns
            in IRETURN..ARETURN -> {
                val type = frame.method.methodSignature.typeSignature.returnType
                throw ReturnException(Operators.convert(ctx, frame.pop(), type), frame.method)
            }
            RETURN -> throw ReturnException(null, frame.method)

            // Fields
            GETSTATIC, PUTSTATIC -> static(ctx, frame, node as FieldInsnNode)
            GETFIELD, PUTFIELD -> member(ctx, frame, node as FieldInsnNode)

            // Calls
            INVOKEVIRTUAL, INVOKEINTERFACE, INVOKESPECIAL, INVOKESTATIC -> call(ctx, frame, node as MethodInsnNode)
            INVOKEDYNAMIC -> BytecodeFunctions.link(ctx, frame, node as InvokeDynamicInsnNode)

            // Objects
            NEW -> {
                val type = ClassTypeSignature((node as TypeInsnNode).desc)
                validateSignatures(ctx, type)
                ctx.classArea.requireInitialised(type)
                frame.push(ctx.heapArea.allocateObject(ctx, type).ref())
            }
            CHECKCAST -> {
                val type = classType((node as TypeInsnNode).desc)
                validateSignatures(ctx, type)
                Operators.cast(ctx, frame.peek() as ReferenceValue, type)
            }
            org.objectweb.asm.Opcodes.INSTANCEOF -> frame.push(Operators.instanceOf(ctx, frame.pop() as ReferenceValue, classType((node as TypeInsnNode).desc)))
            ATHROW -> {
                val exception = frame.pop() as ReferenceValue
                ctx.heapArea.dereference(exception)
                throw ThrowException(exception)
            }

            // Threads are not modelled, so there is nothing to wait for
            MONITORENTER, MONITOREXIT -> ctx.heapArea.dereference(frame.pop() as ReferenceValue)

            else -> throw UnsupportedLanguageFeature("Opcode $opcode is not supported (${frame.method})")
        }
    }

    //
    //  Operands
    //

    private fun isWide(value: StackValue) = value.type == LONG || value.type == DOUBLE

    /** How many operands make up [slots], where those of type long and double take two. */
    private fun count(frame: BytecodeExecutionFrame, slots: Int, below: Int): Int {
        var taken = 0
        var count = 0
        while (taken < slots) {
            taken += if (isWide(frame.operands[frame.operands.size - 1 - below - count])) 2 else 1
            count++
        }
        return count
    }

    /** Copies the top [slots], to beneath the [under] that follow. */
    private fun duplicate(frame: BytecodeExecutionFrame, slots: Int, under: Int) {
        val copied = count(frame, slots, 0)
        val passed = count(frame, under, copied)
        val values = frame.operands.takeLast(copied)
        frame.operands.addAll(frame.operands.size - copied - passed, values)
    }

    private fun constant(ctx: ExecutionContext, frame: BytecodeExecutionFrame, value: Any) {
        when (value) {
            is Type -> {
                if (value.sort == Type.METHOD) frame.push(opaque(ctx, frame, value, METHOD_TYPE))
                else frame.push(ctx.heapArea.getOrAllocateClassObject(type(value.descriptor)).ref())
            }
            is Handle -> frame.push(opaque(ctx, frame, value, METHOD_HANDLE))
            is ConstantDynamic -> dynamic(ctx, frame, value)
            else -> frame.push(Construction.constant(ctx, value, if (value is String) STRING else type(Type.getDescriptor(value::class.javaPrimitiveType))))
        }
    }

    private val STRING = ClassTypeSignature("java/lang/String")
    private val METHOD_TYPE = ClassTypeSignature("java/lang/invoke/MethodType")
    private val METHOD_HANDLE = ClassTypeSignature("java/lang/invoke/MethodHandle")

    /** A constant that is only known to be the same each time. One of a class is resolved by that class. */
    private fun opaque(ctx: ExecutionContext, frame: BytecodeExecutionFrame, constant: Any, type: TypeSignature): StackValue {
        validateSignatures(ctx, type)
        val key = listOf(frame.method.declaringClassSignature.className, constant.toString())
        val heap = ctx.heapArea
        if (type is PrimitiveTypeSignature) {
            // Kept in a box, as only objects have references
            val box = heap.literalRefs[key]?.let { heap.storage.getValue(it) }
                ?: heap.allocateSymbolicBoxedObject(ctx, ctx.descriptorLibrary.getDescriptor(type).boxedType as ClassTypeSignature, type).also { heap.literalRefs[key] = it.id }
            return (box as BoxedStackValueObject).value
        }
        heap.literalRefs[key]?.let { return heap.storage.getValue(it).ref() }
        return (ctx.heapArea.allocateSymbolic(ctx, type, mayBeNull = false) as ReferenceValue).also { ctx.heapArea.literalRefs[key] = it.id }
    }

    /** A constant computed by a method when it is first used, of which those of the JDK are known. */
    private fun dynamic(ctx: ExecutionContext, frame: BytecodeExecutionFrame, constant: ConstantDynamic) {
        val type = type(constant.descriptor)
        val bootstrap = constant.bootstrapMethod
        val known = if (bootstrap.owner == "java/lang/invoke/ConstantBootstraps") bootstrap.name else null

        when {
            known == "nullConstant" -> frame.push(StackNil)
            known == "primitiveClass" -> frame.push(ctx.heapArea.getOrAllocateClassObject(type(constant.name)).ref())
            known == "enumConstant" && type is ClassTypeSignature -> {
                validateSignatures(ctx, type)
                ctx.classArea.requireInitialised(type)
                frame.push(ctx.classArea.getClass(type).getStaticField(ctx, constant.name, type).value)
            }
            // Running code of the program to make a constant is not something compilers of Java do
            ctx.bytecodeLibrary.isDeclared(ClassTypeSignature(bootstrap.owner)) ->
                throw UnsupportedLanguageFeature("The constant $constant is not supported (${frame.method})")
            else -> frame.push(opaque(ctx, frame, constant, type))
        }
    }

    //
    //  Operators
    //

    private fun binary(ctx: ExecutionContext, frame: BytecodeExecutionFrame, op: BinaryOperator, type: StackType) {
        val rhs = Operators.convert(ctx, frame.pop(), type)
        val lhs = Operators.convert(ctx, frame.pop(), type)
        frame.push(Operators.binary(ctx, op, type, lhs, rhs))
    }

    private fun isBit(value: StackValue) = value.type == BOOLEAN || (value is StackInt && value.value in 0..1)

    /** The JVM has no booleans, so operators on those are found by what the operands are. */
    private fun bitwise(ctx: ExecutionContext, frame: BytecodeExecutionFrame, op: BinaryOperator, type: StackType) {
        val rhs = frame.pop()
        val lhs = frame.pop()
        val logical = isBit(lhs) && isBit(rhs) && (lhs.type == BOOLEAN || rhs.type == BOOLEAN)
        val operands = if (logical) BOOLEAN else type
        frame.push(Operators.binary(ctx, op, operands, Operators.convert(ctx, lhs, operands), Operators.convert(ctx, rhs, operands)))
    }

    private fun compare(ctx: ExecutionContext, op: BinaryOperator, lhs: StackValue, rhs: StackValue): StackValue {
        // Booleans are compared for equality, and only with each other
        if (lhs.type == BOOLEAN && isBit(rhs) || rhs.type == BOOLEAN && isBit(lhs)) if (op == EQUALS || op == NOTEQUALS)
            return Operators.binary(ctx, op, BOOLEAN, Operators.convert(ctx, lhs, BOOLEAN), Operators.convert(ctx, rhs, BOOLEAN))

        return Operators.binary(ctx, op, INT, Operators.convert(ctx, lhs, INT), Operators.convert(ctx, rhs, INT))
    }

    private fun compareWithZero(ctx: ExecutionContext, op: BinaryOperator, value: StackValue): StackValue {
        // A condition
        if (value.type == BOOLEAN) return when (op) {
            NOTEQUALS, GREATER -> value
            EQUALS, LESSEQUALS -> Operators.not(ctx, value)
            else -> StackBoolean(op == GREATEREQUALS)
        }

        // The first half of comparing longs or floating point numbers
        if (value is BinaryOperationValue && value.operator in THREE_WAY) {
            val type = value.lhs.type
            // Where NaN leads to the branch being taken, the branch is on the negation of what was written
            val takenIfNaN = when (value.operator) {
                COMPARE_LESS -> op == LESS || op == LESSEQUALS
                COMPARE_GREATER -> op == GREATER || op == GREATEREQUALS
                else -> false
            }
            return if (takenIfNaN) Operators.not(ctx, Operators.binary(ctx, NEGATION.getValue(op), type, value.lhs, value.rhs))
            else Operators.binary(ctx, op, type, value.lhs, value.rhs)
        }

        return compare(ctx, op, value, StackInt(0))
    }

    private val THREE_WAY = setOf(COMPARE, COMPARE_LESS, COMPARE_GREATER)
    private val NEGATION = mapOf(LESS to GREATEREQUALS, LESSEQUALS to GREATER, GREATER to LESSEQUALS, GREATEREQUALS to LESS)

    //
    //  Branches
    //

    private fun branch(ctx: ExecutionContext, node: JumpInsnNode, condition: StackValue) =
        ctx.branch(condition, { it.frame.jump(it, node, node.label) }, { })

    private fun switch(ctx: ExecutionContext, node: AbstractInsnNode, value: StackValue, cases: List<Pair<Int, LabelNode>>, default: LabelNode) {
        val case = cases.firstOrNull()
        if (case == null) {
            ctx.frame.jump(ctx, node, default)
            return
        }

        val condition = Operators.binary(ctx, EQUALS, INT, Operators.convert(ctx, value, INT), StackInt(case.first))
        ctx.branch(condition, { it.frame.jump(it, node, case.second) }, { switch(it, node, value, cases.drop(1), default) })
    }

    //
    //  Fields
    //

    /** The class or interface that declares a field, which an instruction may name a subclass of. */
    private fun owner(ctx: ExecutionContext, type: ClassTypeSignature, name: String): ClassTypeSignature {
        fun find(sig: ClassTypeSignature): ClassTypeSignature? {
            val descriptor = ctx.descriptorLibrary.getDescriptor(sig)
            if (name in descriptor.fields) return sig
            return descriptor.interfaces.firstNotNullOfOrNull { find(it) } ?: descriptor.superclass?.let { find(it) }
        }
        return find(type) ?: type
    }

    private fun static(ctx: ExecutionContext, frame: BytecodeExecutionFrame, node: FieldInsnNode) {
        val owner = owner(ctx, ClassTypeSignature(node.owner), node.name)
        val type = type(node.desc)
        validateSignatures(ctx, owner, type)
        ctx.classArea.requireInitialised(owner)

        val field = ctx.classArea.getClass(owner).getStaticField(ctx, node.name, type)
        if (node.opcode == GETSTATIC) {
            frame.push(field.value)
            return
        }

        val old = field.value
        field.value = Operators.convert(ctx, frame.pop(), type)
        ctx.records.add(TraceRecord.StaticFieldPut(owner, node.name, type, old, field.value))
    }

    private fun member(ctx: ExecutionContext, frame: BytecodeExecutionFrame, node: FieldInsnNode) {
        val type = type(node.desc)
        val owner = owner(ctx, ClassTypeSignature(node.owner), node.name)
        validateSignatures(ctx, type)

        if (node.opcode == GETFIELD) {
            val obj = ctx.heapArea.dereference(frame.pop() as ReferenceValue) as ObjectType
            frame.push(obj.load(owner, node.name, type, ctx))
            return
        }

        val value = Operators.convert(ctx, frame.pop(), type)
        val ref = frame.pop() as ReferenceValue
        val obj = ctx.heapArea.dereference(ref) as ObjectType
        val old = obj.load(owner, node.name, type, ctx)
        obj.store(owner, node.name, type, value, ctx)
        ctx.records.add(TraceRecord.ObjectFieldPut(ref, node.name, type, old, value))
    }

    //
    //  Calls
    //

    fun signature(owner: String, name: String, descriptor: String): QualifiedMethodSignature {
        val method = SignatureParser("$name$descriptor").parseMethodSignature()
        // Arrays have the methods of Object
        val type = if (owner.startsWith("[")) ClassTypeSignature.OBJECT else ClassTypeSignature(owner)
        return QualifiedMethodSignature(type, method)
    }

    private fun call(ctx: ExecutionContext, frame: BytecodeExecutionFrame, node: MethodInsnNode) =
        call(ctx, frame, node.opcode, signature(node.owner, node.name, node.desc))

    fun call(ctx: ExecutionContext, frame: BytecodeExecutionFrame, opcode: Int, sig: QualifiedMethodSignature) {
        validateSignatures(ctx, sig)
        if (opcode == INVOKESTATIC) ctx.classArea.requireInitialised(sig.declaringClassSignature)

        val types = sig.methodSignature.typeSignature.argumentTypes
        val values = frame.pop(types.size).reversedArray()
        val parameters = Array(values.size) { Operators.convert(ctx, values[it], types[it]) }
        val declaring = ctx.classArea.getClass(sig.declaringClassSignature)

        if (opcode == INVOKESTATIC) {
            declaring.resolveStaticMethod(sig.methodSignature).invoke(ctx, null, parameters)
            return
        }

        val self = frame.pop() as ReferenceValue
        ctx.heapArea.dereference(self)
        val declared = declaring.tryResolveVirtualMethod(sig.methodSignature)

        // Private methods can be called with any instruction, but only ever mean the one declared
        val method: Method = if (opcode == INVOKESPECIAL || declared?.desc?.isPrivate == true) declaring.resolveSpecialMethod(sig.methodSignature)
        else {
            validateReceiver(ctx, frame, self, values)
            ctx.classArea.getClass(ctx.heapArea.peek(self).lookupType).tryResolveVirtualMethod(sig.methodSignature)
                ?: declared ?: throw NoSuchMethodException(sig.toString())
        }
        method.invoke(ctx, self, parameters)
    }
}
