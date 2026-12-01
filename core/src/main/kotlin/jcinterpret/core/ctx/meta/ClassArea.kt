package jcinterpret.core.ctx.meta

import jcinterpret.core.JavaConcolicInterpreterFactory
import jcinterpret.core.control.InitialisationFault
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.frame.interpreted.Construction
import jcinterpret.core.ctx.frame.synthetic.AllocateClassType
import jcinterpret.core.ctx.frame.synthetic.SyntheticExecutionFrame
import jcinterpret.core.ctx.frame.synthetic.SyntheticInstruction
import jcinterpret.core.descriptors.*
import jcinterpret.core.memory.heap.Field
import jcinterpret.signature.ClassTypeSignature
import java.util.*

class ClassArea (
    val mode: JavaConcolicInterpreterFactory.ExecutionMode,
    val classes: MutableMap<String, ClassType>
) {
    fun isClassLoaded(sig: ClassTypeSignature): Boolean = classes.containsKey(sig.toString())

    fun getClass(sig: ClassTypeSignature): ClassType = classes[sig.toString()]
        ?: throw IllegalStateException("Class $sig is not loaded")

    fun buildClassLoaderFrame(sigs: Set<ClassTypeSignature>): SyntheticExecutionFrame {
        val instructions = Stack<SyntheticInstruction>()

        for (sig in sigs)
            instructions.push(AllocateClassType(sig))

        return SyntheticExecutionFrame("LOADER ${sigs.joinToString(",")}", instructions, Stack())
    }

    private fun isProject(ctx: ExecutionContext, type: ClassTypeSignature) =
        ctx.sourceLibrary.isDeclared(type) || ctx.bytecodeLibrary.isDeclared(type)

    fun allocateClassType(ctx: ExecutionContext, cls: ClassTypeDescriptor) {
        if (isClassLoaded(cls.signature))
            return

        val project = isProject(ctx, cls.signature)
        val staticFields = mutableMapOf<String, Field>()

        if (project) for (field in cls.fields.values.filter { it.isStatic }) {
            val constant = field.constant?.let { Construction.constant(ctx, it, field.type) }
            staticFields[field.name] = Field(field.name, field.type, constant ?: ctx.descriptorLibrary.getDescriptor(field.type).defaultValue)
        }

        val methods = ctx.interpreter.methodTables.getOrPut(cls.signature) { methodTable(ctx, cls) }
        classes[cls.signature.toString()] = ClassType(this, cls, staticFields, methods, !project)
    }

    private fun methodTable(ctx: ExecutionContext, cls: ClassTypeDescriptor): MethodTable {
        val (static, virtual) = cls.methods.values.map { MethodFactory.build(ctx, it) }.partition { it.desc.isStatic }

        val virtualMethods = virtual.associateBy { it.desc.signature.toString() }.toMutableMap()
        for (method in virtual)
            for (overridden in (method.desc as? MethodBindingMethodDescriptor)?.overridden.orEmpty())
                virtualMethods.putIfAbsent(overridden, method)

        return MethodTable(static.associateBy { it.desc.signature.toString() }, virtualMethods)
    }

    /** Arranges for static initialisers to be run, before the current instruction is retried. */
    fun requireInitialised(type: ClassTypeSignature) {
        val uninitialised = mutableListOf<ClassTypeSignature>()
        var current: ClassTypeSignature? = type

        while (current != null) {
            val cls = getClass(current)
            if (!cls.initialised) {
                cls.initialised = true
                uninitialised.add(current)
            }
            // Initialising an interface does not initialise those it extends
            current = if (cls.descriptor.isInterface) null else cls.descriptor.superclass
        }

        if (uninitialised.isNotEmpty()) throw InitialisationFault(uninitialised)
    }
}
