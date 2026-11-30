package jcinterpret.core.ctx.frame.interpreted

import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.Operators
import jcinterpret.core.ctx.frame.Instruction
import jcinterpret.core.ctx.meta.Intrinsics
import jcinterpret.core.descriptors.PrimitiveTypeDescriptor
import jcinterpret.core.memory.heap.ConcreteObject
import jcinterpret.core.memory.heap.ConcreteStringValue
import jcinterpret.core.memory.heap.BoxedStringObject
import jcinterpret.core.memory.heap.ObjectType
import jcinterpret.core.memory.heap.SymbolicArray
import jcinterpret.core.memory.stack.*
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.*
import org.eclipse.jdt.core.dom.*

/**
 * One step of a method. Instructions are shared by the paths that a fork makes, so must not change.
 * An instruction that may need a class to be loaded or initialised has to check that before it
 * takes operands, as it will be executed again.
 */
abstract class InterpretedInstruction: Instruction() {
    abstract fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame)

    override fun toString(): String = javaClass.simpleName
}

//
//  Decode
//

class decode_stmt(val stmt: Statement): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) = ASTDecoder.decode(ctx, frame, stmt)
    override fun toString() = "decode $stmt"
}

class decode_expr(val expr: Expression): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) = ASTDecoder.decode(ctx, frame, expr)
    override fun toString() = "decode $expr"
}

/** Does something that has no operands to lose, so can be executed again if need be. */
class perform(val label: String, val action: perform.(ExecutionContext, InterpretedExecutionFrame) -> Unit): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) = action(ctx, frame)
    fun require(ctx: ExecutionContext, type: TypeSignature) = validateSignatures(ctx, type)
    override fun toString() = label
}

//
//  Scoping
//

object block_pop: InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) = frame.locals.pop()
}

object scope_pop: InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        frame.control.pop()
    }
}

class complete(val completion: Completion): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) = frame.complete(ctx, completion)
}

object return_value: InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) = frame.complete(ctx, Return(frame.pop()))
}

object throw_exception: InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val exception = frame.pop() as ReferenceValue
        ctx.heapArea.dereference(exception)
        frame.complete(ctx, Throw(exception))
    }
}

//
//  Variables
//

class allocate(val name: String, val type: TypeSignature): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        validateSignatures(ctx, type)
        frame.locals.allocate(name, ctx.descriptorLibrary.getDescriptor(type))
    }
}

/** Takes a value from the stack for a variable that has been allocated. */
class store(val name: String, val type: TypeSignature): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) =
        frame.locals.assign(name, Operators.convert(ctx, frame.pop(), type))
}

/** Something that can be assigned to. What locates it is found on the stack, below any value. */
sealed class Place {
    /** How many operands locate the place. */
    abstract val size: Int
    abstract val type: TypeSignature

    open fun prepare(ctx: ExecutionContext, instruction: place_instruction) = instruction.require(ctx, type)

    abstract fun load(ctx: ExecutionContext, frame: InterpretedExecutionFrame, operands: List<StackValue>): StackValue
    abstract fun store(ctx: ExecutionContext, frame: InterpretedExecutionFrame, operands: List<StackValue>, value: StackValue)

    class Local(val name: String, override val type: TypeSignature): Place() {
        override val size get() = 0
        override fun load(ctx: ExecutionContext, frame: InterpretedExecutionFrame, operands: List<StackValue>) = frame.locals.resolve(name)
        override fun store(ctx: ExecutionContext, frame: InterpretedExecutionFrame, operands: List<StackValue>, value: StackValue) = frame.locals.assign(name, value)
    }

    class Static(val owner: ClassTypeSignature, val name: String, override val type: TypeSignature): Place() {
        override val size get() = 0

        override fun prepare(ctx: ExecutionContext, instruction: place_instruction) {
            instruction.require(ctx, owner, type)
            ctx.classArea.requireInitialised(owner)
        }

        override fun load(ctx: ExecutionContext, frame: InterpretedExecutionFrame, operands: List<StackValue>) =
            ctx.classArea.getClass(owner).getStaticField(ctx, name, type).value

        override fun store(ctx: ExecutionContext, frame: InterpretedExecutionFrame, operands: List<StackValue>, value: StackValue) {
            val field = ctx.classArea.getClass(owner).getStaticField(ctx, name, type)
            val old = field.value
            field.value = value
            ctx.records.add(TraceRecord.StaticFieldPut(owner, name, type, old, value))
        }
    }

    class Member(val owner: ClassTypeSignature, val name: String, override val type: TypeSignature): Place() {
        override val size get() = 1

        override fun load(ctx: ExecutionContext, frame: InterpretedExecutionFrame, operands: List<StackValue>) =
            (ctx.heapArea.dereference(operands[0] as ReferenceValue) as ObjectType).load(owner, name, type, ctx)

        override fun store(ctx: ExecutionContext, frame: InterpretedExecutionFrame, operands: List<StackValue>, value: StackValue) {
            val ref = operands[0] as ReferenceValue
            val obj = ctx.heapArea.dereference(ref) as ObjectType
            val old = obj.load(owner, name, type, ctx)
            obj.store(owner, name, type, value, ctx)
            ctx.records.add(TraceRecord.ObjectFieldPut(ref, name, type, old, value))
        }
    }

    class Element(override val type: TypeSignature): Place() {
        override val size get() = 2

        override fun load(ctx: ExecutionContext, frame: InterpretedExecutionFrame, operands: List<StackValue>) =
            Operators.load(ctx, operands[0] as ReferenceValue, Operators.unbox(ctx, operands[1], PrimitiveTypeDescriptor.INT))

        override fun store(ctx: ExecutionContext, frame: InterpretedExecutionFrame, operands: List<StackValue>, value: StackValue) =
            Operators.store(ctx, operands[0] as ReferenceValue, Operators.unbox(ctx, operands[1], PrimitiveTypeDescriptor.INT), value)
    }
}

abstract class place_instruction(val place: Place): InterpretedInstruction() {
    fun require(ctx: ExecutionContext, vararg types: Signature) = validateSignatures(ctx, *types)

    protected fun locate(frame: InterpretedExecutionFrame): List<StackValue> = frame.pop(place.size).reversed()
}

/** Replaces what locates a place by the value in it. */
class get(place: Place): place_instruction(place) {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        place.prepare(ctx, this)
        frame.push(place.load(ctx, frame, locate(frame)))
    }
}

/** Pushes the value in a place, leaving what locates it for a later assignment. */
class get_keep(place: Place): place_instruction(place) {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        place.prepare(ctx, this)
        frame.push(place.load(ctx, frame, frame.operands.takeLast(place.size)))
    }
}

/** Assigns the value on the stack to the place below it, and pushes the assigned value. */
class put(place: Place): place_instruction(place) {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        place.prepare(ctx, this)
        val value = Operators.convert(ctx, frame.pop(), place.type)
        place.store(ctx, frame, locate(frame), value)
        frame.push(value)
    }
}

/** Performs `place op= value` given the place, its old value, and the operand. */
class put_compound(place: Place, val op: BinaryOperator, val lhsType: StackType, val rhsType: StackType): place_instruction(place) {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val rhs = frame.pop()
        val lhs = frame.pop()
        val value = Operators.convert(ctx, operate(ctx, op, lhsType, rhsType, lhs, rhs), place.type)
        place.store(ctx, frame, locate(frame), value)
        frame.push(value)
    }
}

/** Performs `place++` and the like, pushing the value from before or after. */
class increment(place: Place, val type: StackType, val op: BinaryOperator, val pushOld: Boolean): place_instruction(place) {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        place.prepare(ctx, this)
        val operands = locate(frame)
        val old = place.load(ctx, frame, operands)
        val value = Operators.convert(ctx, operate(ctx, op, type, StackType.INT, old, StackInt(1)), place.type)
        place.store(ctx, frame, operands, value)
        frame.push(if (pushOld) old else value)
    }
}

/** A variable of an enclosing method, as seen by a class declared within it. */
class get_captured(val variable: IVariableBinding, val context: ITypeBinding): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) =
        frame.push(Construction.captured(ctx, frame, variable, context)
            ?: throw IllegalStateException("Variable ${variable.name} is neither declared nor captured"))
}

//
//  Objects
//

/** Creates an object, taking its outer instance from the stack if [scoped]. */
class obj_allocate(val type: ITypeBinding, val context: ASTNode, val scoped: Boolean): InterpretedInstruction() {
    private val signature = Construction.signature(type)

    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        validateSignatures(ctx, signature)
        ctx.classArea.requireInitialised(signature)

        val outer = if (scoped) frame.pop() as ReferenceValue else null
        outer?.let { ctx.heapArea.dereference(it) }

        val obj = ctx.heapArea.allocateObject(ctx, signature)
        if (obj is ConcreteObject) Construction.bindContext(ctx, frame, obj, type, context, outer)
        frame.push(obj.ref())
    }
}

/** Finds the instance of an enclosing class that is a [target], starting from a [context] class. */
class load_enclosing(val context: ITypeBinding, val target: ITypeBinding): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        frame.push(Construction.enclosing(ctx, frame, context, target)
            ?: throw IllegalStateException("No enclosing instance of ${target.qualifiedName}"))
    }
}

/** Creates an array from as many sizes on the stack as [dimensions]. */
class arr_allocate(val type: ArrayTypeSignature, val dimensions: Int): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        validateSignatures(ctx, type)
        val sizes = frame.pop(dimensions).reversed().map { Operators.unbox(ctx, it, PrimitiveTypeDescriptor.INT) }
        frame.push(Operators.newArray(ctx, type, sizes))
    }
}

/** Creates an array from the [size] elements on the stack. */
class arr_initialise(val type: ArrayTypeSignature, val size: Int): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        validateSignatures(ctx, type)
        val values = frame.pop(size).reversed()
        val ref = Operators.newArray(ctx, type, listOf(StackInt(size)))
        values.forEachIndexed { i, value -> Operators.store(ctx, ref, StackInt(i), value) }
        frame.push(ref)
    }
}

object arr_length: InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) =
        frame.push(Operators.arrayOf(ctx, frame.pop() as ReferenceValue).length())
}

object arr_clone: InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) =
        frame.push(Intrinsics.cloneArray(ctx, Operators.arrayOf(ctx, frame.pop() as ReferenceValue)))
}

//
//  Invoke
//

abstract class invoke(val sig: QualifiedMethodSignature): InterpretedInstruction() {
    private val argumentTypes = sig.methodSignature.typeSignature.argumentTypes

    protected fun arguments(ctx: ExecutionContext, frame: InterpretedExecutionFrame): Array<StackValue> {
        val values = frame.pop(argumentTypes.size).reversedArray()
        return Array(values.size) { Operators.convert(ctx, values[it], argumentTypes[it]) }
    }

    protected fun receiver(ctx: ExecutionContext, frame: InterpretedExecutionFrame): ReferenceValue {
        val value = frame.pop()
        return value as? ReferenceValue ?: ctx.heapArea.getOrBox(value).ref()
    }

    override fun toString() = "${javaClass.simpleName} $sig"
}

class invoke_static(sig: QualifiedMethodSignature): invoke(sig) {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        validateSignatures(ctx, sig)
        ctx.classArea.requireInitialised(sig.declaringClassSignature)

        val method = ctx.classArea.getClass(sig.declaringClassSignature).resolveStaticMethod(sig.methodSignature)
        method.invoke(ctx, null, arguments(ctx, frame))
    }
}

/** Calls the method that a class has, whatever the class of the object. */
class invoke_special(sig: QualifiedMethodSignature): invoke(sig) {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        validateSignatures(ctx, sig)

        val method = ctx.classArea.getClass(sig.declaringClassSignature).resolveSpecialMethod(sig.methodSignature)
        val parameters = arguments(ctx, frame)
        val self = receiver(ctx, frame)
        ctx.heapArea.dereference(self)
        method.invoke(ctx, self, parameters)
    }
}

/** Calls the method that the object has. */
class invoke_virtual(sig: QualifiedMethodSignature): invoke(sig) {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        validateSignatures(ctx, sig)

        val parameters = arguments(ctx, frame)
        val self = receiver(ctx, frame)
        validateReceiver(ctx, frame, self, parameters)

        // An object of unknown type, such as one known by an interface, may not be of a class that has the method
        val type = ctx.classArea.getClass(ctx.heapArea.peek(self).lookupType)
        val method = type.tryResolveVirtualMethod(sig.methodSignature)
            ?: ctx.classArea.getClass(sig.declaringClassSignature).resolveVirtualMethod(sig.methodSignature)
        method.invoke(ctx, self, parameters)
    }
}

//
//  Stack Management
//

class push(val value: StackValue): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) = frame.push(value)
    override fun toString() = "push $value"
}

object pop: InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        frame.pop()
    }
}

object dup: InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) = frame.push(frame.peek())
}

//
//  Operators
//

private val SHIFTS = setOf(BinaryOperator.LSHIFT, BinaryOperator.RSHIFT, BinaryOperator.RSHIFT_UNSIGNED)

private fun descriptor(type: StackType) = PrimitiveTypeDescriptor.entries.first { it.stackType == type }

/** Applies an operator to values of the types given, after unboxing and promoting them. */
internal fun operate(ctx: ExecutionContext, op: BinaryOperator, lhsType: StackType, rhsType: StackType, lhs: StackValue, rhs: StackValue): StackValue {
    val type = if (op in SHIFTS) Operators.promote(lhsType) else Operators.promote(lhsType, rhsType)
    val shiftType = if (op in SHIFTS) Operators.promote(rhsType) else type

    val l = Operators.convert(ctx, Operators.unbox(ctx, lhs, descriptor(lhsType)), type)
    val r = Operators.convert(ctx, Operators.unbox(ctx, rhs, descriptor(rhsType)), shiftType)
    return Operators.binary(ctx, op, type, l, r)
}

class binary(val op: BinaryOperator, val lhsType: StackType, val rhsType: StackType): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val rhs = frame.pop()
        val lhs = frame.pop()
        frame.push(operate(ctx, op, lhsType, rhsType, lhs, rhs))
    }

    override fun toString() = "binary $op"
}

class same(val negated: Boolean): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val rhs = frame.pop()
        val lhs = frame.pop()

        val lref = lhs as? ReferenceValue ?: ctx.heapArea.getOrBox(lhs).ref()
        val rref = rhs as? ReferenceValue ?: ctx.heapArea.getOrBox(rhs).ref()
        val result = Operators.same(ctx, lref, rref)
        frame.push(if (negated) Operators.not(ctx, result) else result)
    }
}

object not: InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) = frame.push(Operators.not(ctx, frame.pop()))
}

/** Decides whether the second operand of `&&` or `||` is evaluated, given the first. */
class short_circuit(val op: BinaryOperator, val rhs: List<InterpretedInstruction>, val isPure: Boolean): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val lhs = frame.pop()
        val deciding = op == BinaryOperator.OR
        val evaluate = rhs + short_circuit_result(op, lhs)

        when {
            lhs is StackBoolean -> if (lhs.value == deciding) frame.push(lhs) else frame.run(evaluate)

            // Evaluating both cannot be observed, so there is no need for a path of its own
            isPure -> frame.run(evaluate)

            else -> {
                val stop = { c: ExecutionContext -> c.currentFrame.push(StackBoolean(deciding)) }
                val go = { c: ExecutionContext ->
                    (c.currentFrame as InterpretedExecutionFrame).run(rhs + short_circuit_result(op, StackBoolean(!deciding)))
                }
                if (deciding) ctx.branch(lhs, stop, go) else ctx.branch(lhs, go, stop)
            }
        }
    }
}

class short_circuit_result(val op: BinaryOperator, val lhs: StackValue): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val rhs = frame.pop()

        // With the first operand not deciding, the result is the second
        if (lhs is StackBoolean) {
            ctx.records.add(TraceRecord.StackTransformation(lhs, rhs, rhs, op))
            frame.push(rhs)
        } else {
            frame.push(Operators.binary(ctx, op, StackType.BOOLEAN, lhs, rhs))
        }
    }
}

/** Calls the `toString` of an object that is about to be concatenated, if the program defines one. */
object stringify: InterpretedInstruction() {
    private val TO_STRING = SignatureParser("toString()Ljava/lang/String;").parseMethodSignature()

    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val ref = frame.peek() as? ReferenceValue ?: return
        if (ctx.heapArea.isNull(ref) || ctx.heapArea.mayBeNull(ref)) return

        val obj = ctx.heapArea.peek(ref)
        if (obj is SymbolicArray || obj is BoxedStringObject) return
        validateSignatures(ctx, obj.lookupType)

        val method = ctx.classArea.getClass(obj.lookupType).tryResolveVirtualMethod(TO_STRING) ?: return
        val enumName = Intrinsics.enumName(ctx, ref)
        if (method.isProvided) {
            frame.pop()
            method.invoke(ctx, ref, emptyArray())
        } else if (enumName != null) {
            frame.pop()
            frame.push(enumName)
        }
    }
}

object concat: InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val rhs = frame.pop()
        val lhs = frame.pop()
        val value = Operators.concat(ctx, Operators.stringValue(ctx, lhs), Operators.stringValue(ctx, rhs))
        frame.push(ctx.heapArea.allocateSymbolicString(ctx, value).ref())
    }
}

/** Compound assignment to a string, given the place, its old value, and the text to add. */
class put_concat(place: Place): place_instruction(place) {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        concat.execute(ctx, frame)
        val value = frame.pop()
        place.store(ctx, frame, locate(frame), value)
        frame.push(value)
    }
}

class constant(val value: Any, val type: TypeSignature): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) = frame.push(Construction.constant(ctx, value, type))
    override fun toString() = "constant $value"
}

class ldc_type(val type: TypeSignature): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) =
        frame.push(ctx.heapArea.getOrAllocateClassObject(type).ref())
}

class convert(val type: TypeSignature): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) = frame.push(Operators.convert(ctx, frame.pop(), type))
    override fun toString() = "convert $type"
}

/** A cast, be it written in the program or implied by its use of generics. */
class cast(val type: TypeSignature): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        validateSignatures(ctx, type)
        val value = Operators.convert(ctx, frame.pop(), type)
        if (value is ReferenceValue) Operators.cast(ctx, value, type)
        frame.push(value)
    }
}

class instanceof(val type: TypeSignature): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) =
        frame.push(Operators.instanceOf(ctx, frame.pop() as ReferenceValue, type))
}

//
//  Loops
//

/**
 * Decides, by a condition on the stack, whether to go around a loop again. When the limit has been
 * reached execution goes on after the loop, but the path is marked as it might not have.
 */
class loop_test(val loop: Loop, val count: Int): InterpretedInstruction() {
    class Loop(val labels: Set<String>, val body: List<InterpretedInstruction>, val update: List<InterpretedInstruction>, val test: List<InterpretedInstruction>)

    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        ctx.branch(frame.pop(), { iterate(it, it.currentFrame as InterpretedExecutionFrame, loop, count) }, { })
    }

    companion object {
        fun iterate(ctx: ExecutionContext, frame: InterpretedExecutionFrame, loop: Loop, count: Int) {
            if (count >= ctx.config.maxLoopExecutions) {
                ctx.records.add(TraceRecord.Truncated("Loop limit"))
                return
            }

            frame.run(loop.update + loop.test + loop_test(loop, count + 1))
            frame.control.push(ContinueScope(frame, loop.labels))
            frame.run(loop.body + scope_pop)
        }
    }
}

/** Iterates over what an expression on the stack evaluated to. */
class foreach_start(val node: EnhancedForStatement, val labels: Set<String>): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val ref = frame.peek() as ReferenceValue
        val obj = ctx.heapArea.dereference(ref)

        if (obj is SymbolicArray) {
            frame.pop()
            frame.run(foreach_array(node, labels, ref, 0))
            return
        }

        validateSignatures(ctx, obj.lookupType)
        val iterator = ctx.classArea.getClass(obj.lookupType).tryResolveVirtualMethod(ITERATOR.methodSignature)
        if (iterator?.isProvided == true) {
            frame.run(invoke_virtual(ITERATOR), foreach_iterator(node, labels))
            return
        }

        // A collection holds what the program is seen to add to it
        frame.pop()
        val added = ctx.records.filterIsInstance<TraceRecord.InstanceLibraryMethodCall>()
            .filter { it.scope == ref && it.method.methodSignature.name in ADDERS }
            .mapNotNull { it.params.lastOrNull() }

        frame.run(if (added.isEmpty()) foreach_unknown(node, labels, ref, 0) else foreach_known(node, labels, added))
    }

    companion object {
        val ITERATOR = SignatureParser("Ljava/lang/Iterable;iterator()Ljava/util/Iterator;").parseQualifiedMethodSignature()
        val HAS_NEXT = SignatureParser("Ljava/util/Iterator;hasNext()Z").parseQualifiedMethodSignature()
        val NEXT = SignatureParser("Ljava/util/Iterator;next()Ljava/lang/Object;").parseQualifiedMethodSignature()

        private val ADDERS = setOf("add", "addFirst", "addLast", "addElement", "offer", "offerFirst", "offerLast", "push", "put")
    }
}

abstract class foreach(val node: EnhancedForStatement, val labels: Set<String>): InterpretedInstruction() {
    /** Executes the body with the element that [element] leaves on the stack, and then [next]. */
    protected fun iterate(frame: InterpretedExecutionFrame, element: InterpretedInstruction, next: InterpretedInstruction) {
        frame.run(next)
        frame.control.push(ContinueScope(frame, labels))
        frame.locals.push()

        val variable = node.parameter.resolveBinding()
        val type = Construction.typeOf(variable.type)
        frame.run(allocate(variable.name, type), element, cast(type), store(variable.name, type), decode_stmt(node.body), block_pop, scope_pop)
    }

    protected fun limitReached(ctx: ExecutionContext, count: Int): Boolean {
        val reached = count >= ctx.config.maxLoopExecutions
        if (reached) ctx.records.add(TraceRecord.Truncated("Loop limit"))
        return reached
    }
}

class foreach_array(node: EnhancedForStatement, labels: Set<String>, val ref: ReferenceValue, val index: Int): foreach(node, labels) {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val size = Operators.arrayOf(ctx, ref).length()
        val more = if (size is StackInt) StackBoolean(index < size.value)
        else Operators.binary(ctx, BinaryOperator.LESS, StackType.INT, StackInt(index), size)

        ctx.branch(more, {
            if (!limitReached(it, index)) {
                val element = perform("element $index") { c, f -> f.push(Operators.load(c, ref, StackInt(index))) }
                iterate(it.currentFrame as InterpretedExecutionFrame, element, foreach_array(node, labels, ref, index + 1))
            }
        }, { })
    }
}

class foreach_known(node: EnhancedForStatement, labels: Set<String>, val values: List<StackValue>): foreach(node, labels) {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        if (values.isNotEmpty()) iterate(frame, push(values.first()), foreach_known(node, labels, values.drop(1)))
    }
}

/** Iterates over a collection whose elements are unknown, as is how many there are. */
class foreach_unknown(node: EnhancedForStatement, labels: Set<String>, val ref: ReferenceValue, val count: Int): foreach(node, labels) {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val type = Construction.typeOf(node.parameter.resolveBinding().type)
        validateSignatures(ctx, type)

        val more = ctx.heapArea.allocateSymbolic(ctx, PrimitiveTypeSignature.BOOLEAN)
        ctx.records.add(TraceRecord.InstanceLibraryMethodCall(foreach_start.HAS_NEXT, ref, emptyArray(), more))

        ctx.branch(more, {
            if (!limitReached(it, count)) {
                val element = perform("next element") { c, f ->
                    val value = c.heapArea.allocateSymbolic(c, type, mayBeNull = false)
                    c.records.add(TraceRecord.InstanceLibraryMethodCall(foreach_start.NEXT, ref, emptyArray(), value))
                    f.push(value)
                }
                iterate(it.currentFrame as InterpretedExecutionFrame, element, foreach_unknown(node, labels, ref, count + 1))
            }
        }, { })
    }
}

/** Iterates using an iterator on the stack that the program provides. */
class foreach_iterator(node: EnhancedForStatement, labels: Set<String>): foreach(node, labels) {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val iterator = frame.pop() as ReferenceValue
        frame.run(push(iterator), invoke_virtual(foreach_start.HAS_NEXT), step(iterator, 0))
    }

    private inner class step(val iterator: ReferenceValue, val count: Int): InterpretedInstruction() {
        override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
            ctx.branch(frame.pop(), {
                if (!limitReached(it, count)) {
                    val f = it.currentFrame as InterpretedExecutionFrame
                    val next = perform("has next") { _, g -> g.run(push(iterator), invoke_virtual(foreach_start.HAS_NEXT), step(iterator, count + 1)) }
                    val element = perform("next") { _, g -> g.run(push(iterator), invoke_virtual(foreach_start.NEXT)) }
                    iterate(f, element, next)
                }
            }, { })
        }
    }
}

//
//  Conditional
//

/** Continues with one of two sequences, by a condition on the stack. */
class conditional(val then: List<InterpretedInstruction>, val otherwise: List<InterpretedInstruction>): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) = ctx.branch(
        frame.pop(),
        { (it.currentFrame as InterpretedExecutionFrame).run(then) },
        { (it.currentFrame as InterpretedExecutionFrame).run(otherwise) }
    )
}

/** Compares a value on the stack with each case in turn. */
class switch_start(val statements: List<Statement>, val isEnum: Boolean): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val top = frame.pop()
        val value = if (top is ReferenceValue && !isEnum) {
            val obj = ctx.heapArea.dereference(top)
            if (obj is BoxedStringObject) top else Operators.unbox(ctx, top, PrimitiveTypeDescriptor.INT)
        } else {
            if (top is ReferenceValue) ctx.heapArea.dereference(top)
            top
        }

        val cases = statements.indices.filter { (statements[it] as? SwitchCase)?.isDefault == false }
        frame.run(switch_case(statements, cases, value))
    }
}

class switch_case(val statements: List<Statement>, val remaining: List<Int>, val value: StackValue): InterpretedInstruction() {
    override fun execute(ctx: ExecutionContext, frame: InterpretedExecutionFrame) {
        val index = remaining.firstOrNull()
        if (index == null) {
            val default = statements.indexOfFirst { (it as? SwitchCase)?.isDefault == true }
            if (default >= 0) enter(frame, default)
            return
        }

        val case = statements[index] as SwitchCase
        ctx.branch(
            matches(ctx, frame, case.expression),
            { enter(it.currentFrame as InterpretedExecutionFrame, index) },
            { (it.currentFrame as InterpretedExecutionFrame).run(switch_case(statements, remaining.drop(1), value)) }
        )
    }

    private fun enter(frame: InterpretedExecutionFrame, index: Int) =
        frame.run(statements.drop(index + 1).filter { it !is SwitchCase }.map { decode_stmt(it) })

    private fun matches(ctx: ExecutionContext, frame: InterpretedExecutionFrame, label: Expression): StackValue {
        val constant = label.resolveConstantExpressionValue()

        if (constant == null) {
            // The name of an enum constant
            val variable = (label as Name).resolveBinding() as IVariableBinding
            val type = Construction.signature(variable.declaringClass)
            validateSignatures(ctx, type)
            ctx.classArea.requireInitialised(type)

            val other = ctx.classArea.getClass(type).getStaticField(ctx, variable.name, type).value
            return equal(ctx, value as ReferenceValue, other as ReferenceValue, ctx.heapArea.peek(value) is ConcreteObject)
        }

        if (value is ReferenceValue) {
            val other = ctx.heapArea.getOrAllocateString(constant as String)
            val text = (ctx.heapArea.peek(value) as BoxedStringObject).value
            if (text is ConcreteStringValue) {
                val result = StackBoolean(text.value == constant)
                ctx.records.add(TraceRecord.StackTransformation(value, other.ref(), result, BinaryOperator.EQUALS))
                return result
            }
            return equal(ctx, value, other.ref(), false)
        }

        val number = if (constant is Char) constant.code else (constant as Number).toInt()
        return Operators.binary(ctx, BinaryOperator.EQUALS, StackType.INT, Operators.convert(ctx, value, StackType.INT), StackInt(number))
    }

    private fun equal(ctx: ExecutionContext, lhs: ReferenceValue, rhs: ReferenceValue, isCertain: Boolean): StackValue {
        val result = if (isCertain || lhs == rhs) StackBoolean(lhs == rhs)
        else BinaryOperationValue(lhs, rhs, StackType.BOOLEAN, BinaryOperator.EQUALS)

        ctx.records.add(TraceRecord.StackTransformation(lhs, rhs, result, BinaryOperator.EQUALS))
        return result
    }
}
