package jcinterpret.core.ctx.meta

import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.Operators
import jcinterpret.core.memory.heap.*
import jcinterpret.core.memory.stack.*
import jcinterpret.signature.*

/** The methods that a record has without declaring them. */
class Records(val owner: ClassTypeSignature, val components: List<Pair<String, TypeSignature>>) {

    private fun values(ctx: ExecutionContext, obj: ObjectType) = components.map { (name, type) -> obj.load(owner, name, type, ctx) }

    fun toString(ctx: ExecutionContext, self: ReferenceValue): StackValue {
        val obj = ctx.heapArea.dereference(self) as ObjectType
        val parts = values(ctx, obj).flatMapIndexed { i, value ->
            listOf(ConcreteStringValue((if (i == 0) "" else ", ") + components[i].first + "="), text(ctx, value))
        }
        val simpleName = owner.className.substringAfterLast('/').substringAfterLast('$').trimStart { it.isDigit() }
        val all = listOf(ConcreteStringValue("$simpleName[")) + parts + ConcreteStringValue("]")
        return ctx.heapArea.allocateSymbolicString(ctx, all.reduce { l, r -> Operators.concat(ctx, l, r) }).ref()
    }

    private fun text(ctx: ExecutionContext, value: StackValue): StringValue {
        if (value is ReferenceValue && !ctx.heapArea.isNull(value)) {
            Intrinsics.enumName(ctx, value)?.let { return Operators.stringValue(ctx, it) }
            of(ctx, value)?.let { return Operators.stringValue(ctx, it.toString(ctx, value)) }
        }
        return Operators.stringValue(ctx, value)
    }

    fun equals(ctx: ExecutionContext, self: ReferenceValue, ref: ReferenceValue): StackValue {
        val obj = ctx.heapArea.dereference(self) as ObjectType
        if (ctx.heapArea.isNull(ref)) return StackBoolean(false)

        val other = ctx.heapArea.peek(ref)
        if (other.id == obj.id) return StackBoolean(true)
        if (other.type != obj.type) return if (other is SymbolicObject) unknown(ctx, PrimitiveTypeSignature.BOOLEAN) else StackBoolean(false)

        val results = values(ctx, obj).zip(values(ctx, other as ObjectType)).map { (l, r) -> equal(ctx, l, r) }
        if (results.any { it is StackBoolean && !it.value }) return StackBoolean(false)
        return results.filter { it !is StackBoolean }
            .reduceOrNull { l, r -> Operators.binary(ctx, BinaryOperator.AND, StackType.BOOLEAN, l, r) } ?: StackBoolean(true)
    }

    private fun equal(ctx: ExecutionContext, l: StackValue, r: StackValue): StackValue {
        if (l !is ReferenceValue || r !is ReferenceValue) {
            // As by the compare method of its class, NaN is equal to itself
            if (l is ConcreteValue<*> && r is ConcreteValue<*>) return StackBoolean(l.value == r.value)
            return Operators.binary(ctx, BinaryOperator.EQUALS, Operators.promote(l.type, r.type), l, r)
        }

        if (l.id == r.id) return StackBoolean(true)
        val heap = ctx.heapArea
        if (heap.isNull(l) || heap.isNull(r)) return StackBoolean(heap.isNull(l) && heap.isNull(r))

        val a = heap.peek(l)
        val b = heap.peek(r)
        if (a is BoxedStringObject && b is BoxedStringObject && a.value is ConcreteStringValue && b.value is ConcreteStringValue)
            return StackBoolean(a.value == b.value)
        if (a is BoxedStackValueObject && b is BoxedStackValueObject && a.type == b.type) return equal(ctx, a.value, b.value)
        if (Intrinsics.enumName(ctx, l) != null && Intrinsics.enumName(ctx, r) != null) return StackBoolean(false)
        of(ctx, l)?.let { return it.equals(ctx, l, r) }
        return unknown(ctx, PrimitiveTypeSignature.BOOLEAN)
    }

    /** How the hashes of components are combined is not specified. */
    fun hashCode(ctx: ExecutionContext): StackValue = unknown(ctx, PrimitiveTypeSignature.INT)

    private fun unknown(ctx: ExecutionContext, type: TypeSignature) = ctx.heapArea.allocateSymbolic(ctx, type)

    companion object {
        val RECORD = ClassTypeSignature("java/lang/Record")

        /** Those of the class of an object, if it is a record of the program that leaves them as they are. */
        private fun of(ctx: ExecutionContext, ref: ReferenceValue): Records? {
            val obj = ctx.heapArea.peek(ref) as? ConcreteObject ?: return null
            val descriptor = ctx.descriptorLibrary.getDescriptor(obj.lookupType)
            if (descriptor.superclass != RECORD) return null

            val declared = ctx.classArea.classes[obj.lookupType.toString()]?.virtualMethods.orEmpty()
            val overridden = listOf("toString()Ljava/lang/String;", "equals(Ljava/lang/Object;)Z").any { (declared[it] as? InterpretedMethod) != null }
            if (overridden) return null
            return Records(obj.lookupType, descriptor.fields.values.filter { !it.isStatic }.map { it.name to it.type })
        }
    }
}
