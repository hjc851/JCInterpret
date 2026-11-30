package jcinterpret.core.ctx.meta

import jcinterpret.core.JavaConcolicInterpreterFactory
import jcinterpret.core.ctx.ExecutionContext
import jcinterpret.core.ctx.frame.interpreted.*
import jcinterpret.core.ctx.frame.synthetic.AllocateClassType
import jcinterpret.core.ctx.frame.synthetic.SyntheticExecutionFrame
import jcinterpret.core.ctx.frame.synthetic.SyntheticInstruction
import jcinterpret.core.descriptors.ClassTypeDescriptor
import jcinterpret.core.memory.heap.Field
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.*
import org.eclipse.jdt.core.dom.TypeDeclaration
import org.eclipse.jdt.core.dom.VariableDeclaration
import java.lang.reflect.Modifier
import java.util.*

class ClassArea (
    val mode: JavaConcolicInterpreterFactory.ExecutionMode,
    val classes: MutableMap<String, ClassType>
) {
    fun isClassLoaded(sig: ClassTypeSignature): Boolean = isClassLoaded(sig.toString())
    fun isClassLoaded(sig: String): Boolean = classes.containsKey(sig)

    fun getClass(sig: ClassTypeSignature): ClassType = getClass(sig.toString())
    fun getClass(lookupType: String): ClassType = try {
        classes[lookupType]!!
    } catch (e: Exception) {
        throw e
    }

    fun buildClassLoaderFrame(sigs: Set<ClassTypeSignature>): SyntheticExecutionFrame {
        val instructions = Stack<SyntheticInstruction>()

        for (sig in sigs)
            instructions.push(AllocateClassType(sig))

        val frame = SyntheticExecutionFrame("LOADER ${sigs.joinToString(",")}", instructions, Stack())
        return frame
    }

    fun allocateClassType(ctx: ExecutionContext, cls: ClassTypeDescriptor) {
        if (isClassLoaded(cls.signature))
            return

        val decl = ctx.sourceLibrary.getDeclaration(cls.signature) as? TypeDeclaration?

        val staticFieldInitializers = decl?.fields
            ?.filter { Modifier.isStatic(it.modifiers) }
            ?.flatMap { it.fragments() }
            ?.map { (it as VariableDeclaration).name.identifier to it.initializer }
            ?.toMap()
            ?: emptyMap()

        // Static fields of other classes are created when first used
        val staticFieldDescriptors = if (decl == null) emptyList() else cls.fields.values.filter { it.isStatic }

        val staticFields = staticFieldDescriptors
            .map {
                val field = Field(it.name, it.type, ctx.descriptorLibrary.getDescriptor(it.type).defaultValue)
                return@map it.name to field
            }.toMap().toMutableMap()

        val instructions = Stack<InterpretedInstruction>()

        staticFieldDescriptors.reversed()
            .forEach {

            val initialiser = staticFieldInitializers[it.name]

            if (initialiser != null) {

                instructions.push(stat_put(cls.signature, it.name, it.type))
                instructions.push(decode_expr(initialiser))

            } else {
                val field = staticFields[it.name]!!
                field.value = ctx.heapArea.allocateSymbolic(ctx, it.type)
                ctx.records.add(TraceRecord.DefaultStaticFieldValue(cls.signature, field.name, field.value))
            }
        }

        if (instructions.isNotEmpty()) {
            val frame = InterpretedExecutionFrame (
                instructions,
                Stack(),
                Locals(),
                Stack(),
                Stack(),
                Stack(),
                QualifiedMethodSignature(
                    cls.signature,
                    MethodSignature(
                        "<clinit>",
                        MethodTypeSignature(
                            emptyArray(),
                            PrimitiveTypeSignature.VOID
                        )
                    )
                )
            )

            ctx.frames.push(frame)
        }

        val staticMethods = cls.methods.values
            .filter { it.isStatic }
            .map { it.signature.toString() to MethodFactory.build(ctx, it) }
            .toMap().toMutableMap()

        val instanceMethods = cls.methods.values
            .filter { !it.isStatic }
            .map { it.signature.toString() to MethodFactory.build(ctx, it) }
            .toMap().toMutableMap()

        val classType = ClassType(this, cls, staticFields, staticMethods, instanceMethods)
        classes[cls.signature.toString()] = classType
    }
}
