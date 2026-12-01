package jcinterpret.core.ctx

import jcinterpret.core.ctx.frame.ExecutionFrame
import jcinterpret.core.ctx.frame.bytecode.BytecodeExecutionFrame
import jcinterpret.core.ctx.frame.interpreted.*
import jcinterpret.core.ctx.frame.synthetic.SyntheticExecutionFrame
import jcinterpret.core.ctx.frame.synthetic.SyntheticInstruction
import jcinterpret.core.ctx.meta.ClassArea
import jcinterpret.core.ctx.meta.ClassType
import jcinterpret.core.ctx.meta.HeapArea
import jcinterpret.core.memory.heap.*
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.signature.ArrayTypeSignature
import jcinterpret.signature.ClassTypeSignature
import java.util.*

object ExecutionContextCloner {
    fun clone(oldCtx: ExecutionContext): ExecutionContext {
        val records = oldCtx.records.fork()
        val descriptorLibrary = oldCtx.descriptorLibrary
        val sourceList = oldCtx.sourceLibrary
        val heapArea = clone(oldCtx.heapArea)
        val classArea = clone(oldCtx.classArea)
        val nativeArea = oldCtx.nativeArea
        val frames = clone(oldCtx.frames)

        return ExecutionContext (
            oldCtx.executionMode,
            oldCtx.interpreter,
            records,
            descriptorLibrary,
            sourceList,
            oldCtx.bytecodeLibrary,
            heapArea,
            classArea,
            nativeArea,
            frames,
            oldCtx.config,
            oldCtx.conditions.copy(),
            oldCtx.instructionCount
        )
    }

    fun clone(oldHeap: HeapArea): HeapArea {
        return oldHeap.copy(oldHeap.storage.mapValuesTo(mutableMapOf()) { clone(it.value) })
    }

    fun clone(value: HeapValue): HeapValue {

        val obj = when (value.javaClass) {
            ConcreteObject::class.java -> {
                (value as ConcreteObject)
                ConcreteObject (
                    value.id,
                    value.type as ClassTypeSignature,
                    value.fields.mapValuesTo(LinkedHashMap()) { it.value.copy() }
                )
            }

            FunctionObject::class.java -> {
                (value as FunctionObject)
                FunctionObject (
                    value.id,
                    value.type as ClassTypeSignature,
                    value.fields.mapValuesTo(mutableMapOf()) { it.value.copy() },
                    value.implementation,
                    value.captures
                )
            }

            SymbolicObject::class.java -> {
                (value as SymbolicObject)
                SymbolicObject (
                    value.id,
                    value.type as ClassTypeSignature,
                    value.fields.mapValuesTo(LinkedHashMap()) { it.value.copy() }
                )
            }

            SymbolicArray::class.java -> {
                (value as SymbolicArray)
                SymbolicArray (
                    value.id,
                    value.type as ArrayTypeSignature,
                    value.storage.toMutableMap(),
                    value.size,
                    value.zeroed,
                    value.elementSizes
                )
            }

            // These never change. What is found out about one replaces it
            BoxedStackValueObject::class.java, BoxedStringObject::class.java, ClassObject::class.java -> value

            else -> throw IllegalArgumentException("Unknown heap value tyoe ${value.javaClass}")
        }

        return obj
    }

    fun clone(oldClassArea: ClassArea): ClassArea {
        val classes = mutableMapOf<String, ClassType>()
        val ca = ClassArea(oldClassArea.mode, classes)
        oldClassArea.classes.map { it.key to clone(it.value, ca) }.toMap(classes)

        return ca
    }

    fun clone(ct: ClassType, ca: ClassArea): ClassType {
        val staticFields = ct.staticFields.mapValuesTo(LinkedHashMap()) { it.value.copy() }
        return ClassType(ca, ct.descriptor, staticFields, ct.methods, ct.initialised)
    }

    fun clone(oldFrames: Stack<ExecutionFrame>): Stack<ExecutionFrame> {
        val newStack = Stack<ExecutionFrame>()

        for (frame in oldFrames)
            newStack.push(clone(frame))

        return newStack
    }

    fun clone(oldFrame: ExecutionFrame): ExecutionFrame {
        val frame = when (oldFrame) {
            is SyntheticExecutionFrame -> {
                SyntheticExecutionFrame (
                    oldFrame.label,
                    oldFrame.instructions.clone() as Stack<SyntheticInstruction>,
                    oldFrame.operands.clone() as Stack<StackValue>
                )
            }

            is InterpretedExecutionFrame -> {
                InterpretedExecutionFrame (
                    oldFrame.method,
                    oldFrame.instructions.clone() as Stack<InterpretedInstruction>,
                    oldFrame.operands.clone() as Stack<StackValue>,
                    clone(oldFrame.locals),
                    oldFrame.control.clone() as Stack<ControlScope>
                )
            }

            is BytecodeExecutionFrame -> oldFrame.copy()

            else -> throw IllegalArgumentException("Unknown oldFrame ${oldFrame.javaClass}")
        }

        return frame
    }

    fun clone(locals: Locals): Locals {
        val newScopes = Stack<Locals.Scope>()

        var previousScope: Locals.Scope? = null
        for (scope in locals.scopes) {
            val newScope = clone(scope, previousScope)
            newScopes.push(newScope)
            previousScope = newScope
        }

        return Locals(newScopes)
    }

    fun clone(oldScope: Locals.Scope, parent: Locals.Scope?): Locals.Scope {
        val scope = Locals.Scope(
                parent,
                oldScope.storage.mapValuesTo(HashMap()) { it.value.copy() }
        )
        return scope
    }
}