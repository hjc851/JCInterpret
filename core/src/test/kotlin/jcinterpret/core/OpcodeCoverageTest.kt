package jcinterpret.core

import jcinterpret.core.trace.TraceRecord
import jcinterpret.testkit.InterpreterHarness
import jcinterpret.testkit.Outcome
import jcinterpret.testkit.PathEvaluator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.*
import org.objectweb.asm.Opcodes.*
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path

/** Every instruction of the JVM, at the edges of what its operands can be, compared with the JVM. */
class OpcodeCoverageTest {

    @TempDir lateinit var directory: Path

    /** Code that leaves a value of type [type] on the stack, or throws. */
    private class Case(val name: String, val type: String, val code: MethodVisitor.() -> Unit)

    private val faults = listOf(
        "java/lang/ArithmeticException", "java/lang/ArrayIndexOutOfBoundsException", "java/lang/NegativeArraySizeException",
        "java/lang/NullPointerException", "java/lang/ClassCastException", "java/lang/ArrayStoreException", "java/lang/Throwable"
    )

    private val types = mapOf("I" to IRETURN, "J" to LRETURN, "F" to FRETURN, "D" to DRETURN)

    /** Each case is a method, the result of which goes in a field, as does what it throws. */
    private fun assemble(cases: List<Case>, version: Int): Path {
        val output = Files.createTempDirectory(directory, "t")

        val api = ClassWriter(0)
        api.visit(version, ACC_PUBLIC or ACC_ABSTRACT or ACC_INTERFACE, "I", null, "java/lang/Object", null)
        api.visitMethod(ACC_PUBLIC or ACC_ABSTRACT, "m", "(I)I", null, null).visitEnd()
        Files.write(output.resolve("I.class"), api.toByteArray())

        val writer = object: ClassWriter(if (version > V1_5) COMPUTE_FRAMES else COMPUTE_MAXS) {
            override fun getCommonSuperClass(type1: String, type2: String) = "java/lang/Object"
        }
        writer.visit(version, ACC_PUBLIC, "T", null, "java/lang/Object", arrayOf("I"))
        writer.visitField(ACC_PUBLIC, "x", "I", null, null)
        writer.visitField(ACC_PUBLIC, "b", "B", null, null)
        writer.visitField(ACC_PUBLIC, "w", "J", null, null)
        writer.visitField(ACC_PUBLIC, "n", "LT;", null, null)
        writer.visitField(ACC_STATIC or ACC_FINAL, "s", "I", null, null)
        writer.visitField(ACC_STATIC or ACC_FINAL, "c", "C", null, null)
        fun method(access: Int, name: String, desc: String, code: MethodVisitor.() -> Unit) =
            writer.visitMethod(access, name, desc, null, null).apply { visitCode(); code(); visitMaxs(0, 0); visitEnd() }

        method(ACC_PUBLIC, "<init>", "()V") { visitVarInsn(ALOAD, 0); visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false); visitInsn(RETURN) }
        method(ACC_PUBLIC, "m", "(I)I") { visitVarInsn(ILOAD, 1); visitInsn(ICONST_2); visitInsn(IMUL); visitInsn(IRETURN) }
        method(ACC_PUBLIC or ACC_STATIC, "wide", "(JIDI)I") { visitVarInsn(ILOAD, 2); visitIntInsn(BIPUSH, 10); visitInsn(IMUL); visitVarInsn(ILOAD, 5); visitInsn(IADD); visitInsn(IRETURN) }
        method(ACC_PUBLIC or ACC_STATIC, "narrow", "(I)B") { visitVarInsn(ILOAD, 0); visitInsn(IRETURN) }
        method(ACC_PUBLIC or ACC_STATIC, "same", "(LT;)LT;") { visitVarInsn(ALOAD, 0); visitInsn(ARETURN) }

        cases.forEachIndexed { i, case ->
            writer.visitField(ACC_PUBLIC or ACC_STATIC, "r$i", case.type, null, null)
            writer.visitField(ACC_PUBLIC or ACC_STATIC, "e$i", "I", null, null)
            method(ACC_PUBLIC or ACC_STATIC, "f$i", "()${case.type}") { case.code(this); visitInsn(types.getValue(case.type)) }
            method(ACC_PUBLIC or ACC_STATIC, "g$i", "()V") {
                val start = Label(); val end = Label(); val handlers = faults.map { Label() }
                faults.forEachIndexed { k, fault -> visitTryCatchBlock(start, end, handlers[k], fault) }
                visitLabel(start)
                visitInsn(ICONST_0); visitFieldInsn(PUTSTATIC, "T", "e$i", "I")
                visitInsn(when (case.type) { "I" -> ICONST_0; "J" -> LCONST_0; "F" -> FCONST_0; else -> DCONST_0 })
                visitFieldInsn(PUTSTATIC, "T", "r$i", case.type)
                visitMethodInsn(INVOKESTATIC, "T", "f$i", "()${case.type}", false)
                visitFieldInsn(PUTSTATIC, "T", "r$i", case.type)
                visitInsn(RETURN)
                visitLabel(end)
                handlers.forEachIndexed { k, handler ->
                    visitLabel(handler); visitInsn(POP); visitIntInsn(BIPUSH, k + 1); visitFieldInsn(PUTSTATIC, "T", "e$i", "I"); visitInsn(RETURN)
                }
            }
        }
        method(ACC_PUBLIC or ACC_STATIC, "main", "([Ljava/lang/String;)V") {
            cases.indices.forEach { visitMethodInsn(INVOKESTATIC, "T", "g$it", "()V", false) }
            visitInsn(RETURN)
        }
        Files.write(output.resolve("T.class"), writer.toByteArray())
        return output
    }

    private fun check(name: String, cases: List<Case>, version: Int): DynamicTest = dynamicTest(name) {
        val output = assemble(cases, version)
        val expected = URLClassLoader(arrayOf(output.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use { loader ->
            val cls = loader.loadClass("T")
            cls.getMethod("main", Array<String>::class.java).invoke(null, emptyArray<String>())
            cases.flatMapIndexed { i, _ -> listOf("r$i", "e$i") }.associateWith { cls.getField(it).get(null) }
        }
        val trace = InterpreterHarness.runBytecode("T", output).single()
        assertEquals(emptyList<TraceRecord>(), trace.records.filter { it is TraceRecord.Truncated || it is TraceRecord.Halt })
        val actual = PathEvaluator(trace, listOf(emptyArray<String>()), concreteOnly = true).outcome("T")
        assertEquals(null, actual.uncaught)

        val wrong = cases.indices.filter { i -> listOf("r$i", "e$i").any { expected[it] != actual.fields[it] } }
            .map { i -> "${cases[i].name}: expected ${expected["r$i"]} (${expected["e$i"]}) but was ${actual.fields["r$i"]} (${actual.fields["e$i"]})" }
        assertEquals(emptyList<String>(), wrong)
    }

    private val groups = linkedMapOf<String, Pair<Int, MutableList<Case>>>()
    private fun case(group: String, type: String, name: String = group, version: Int = V1_5, code: MethodVisitor.() -> Unit) {
        groups.getOrPut(group) { version to mutableListOf() }.second.add(Case(name, type, code))
    }

    private val ints = listOf(0, 1, -1, 2, -7, 31, 33, 127, 128, 255, 65535, 65536, Int.MAX_VALUE, Int.MIN_VALUE)
    private val longs = listOf(0L, 1L, -1L, -7L, 63L, 65L, 255L, 1L shl 31, 1L shl 32, Long.MAX_VALUE, Long.MIN_VALUE)
    private val floats = listOf(0f, -0f, 1f, -1.5f, 300.7f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MAX_VALUE, Float.MIN_VALUE, 1e10f, -1e20f, 16777217f)
    private val doubles = listOf(0.0, -0.0, 1.0, -1.5, 300.7, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.MAX_VALUE, Double.MIN_VALUE, 1e10, -1e20, 9007199254740993.0)
    private val values = mapOf("I" to ints, "J" to longs, "F" to floats, "D" to doubles)

    private val names = Opcodes::class.java.fields.let { fields -> fields.dropWhile { it.name != "NOP" }.associate { it.getInt(null) to it.name } }

    private fun MethodVisitor.new() { visitTypeInsn(NEW, "T"); visitInsn(DUP); visitMethodInsn(INVOKESPECIAL, "T", "<init>", "()V", false) }
    private fun MethodVisitor.truth(jump: MethodVisitor.(Label) -> Unit) {
        val yes = Label(); val end = Label()
        jump(yes); visitInsn(ICONST_0); visitJumpInsn(GOTO, end); visitLabel(yes); visitInsn(ICONST_1); visitLabel(end)
    }

    private fun build() {
        // Constants
        for (op in ICONST_M1..ICONST_5) case("constants", "I", "$op") { visitInsn(op) }
        for (op in LCONST_0..LCONST_1) case("constants", "J", "$op") { visitInsn(op) }
        for (op in FCONST_0..FCONST_2) case("constants", "F", "$op") { visitInsn(op) }
        for (op in DCONST_0..DCONST_1) case("constants", "D", "$op") { visitInsn(op) }
        for (v in listOf(-128, 127)) case("constants", "I", "bipush") { visitIntInsn(BIPUSH, v) }
        for (v in listOf(-32768, 32767)) case("constants", "I", "sipush") { visitIntInsn(SIPUSH, v) }
        for ((type, all) in values) for (v in all) case("constants", type, "ldc $v") { visitLdcInsn(v) }
        case("constants", "I", "nop") { visitInsn(NOP); visitInsn(ICONST_1) }
        case("constants", "I", "ldc of a string") { visitLdcInsn("a"); visitLdcInsn("a"); truth { visitJumpInsn(IF_ACMPEQ, it) } }
        case("constants", "I", "ldc of a class") { visitLdcInsn(Type.getType("LT;")); visitLdcInsn(Type.getType("LT;")); truth { visitJumpInsn(IF_ACMPEQ, it) } }

        // Arithmetic
        val letters = listOf("I", "J", "F", "D")
        for (op in IADD..DREM) letters[(op - IADD) % 4].let { t ->
            for (l in values.getValue(t)) for (r in values.getValue(t)) case(names.getValue(op), t, "$l, $r") { visitLdcInsn(l); visitLdcInsn(r); visitInsn(op) }
        }
        for (op in INEG..DNEG) letters[op - INEG].let { t -> for (v in values.getValue(t)) case(names.getValue(op), t, "$v") { visitLdcInsn(v); visitInsn(op) } }
        for (op in ISHL..LUSHR) letters[(op - ISHL) % 2].let { t ->
            for (l in values.getValue(t)) for (r in ints) case(names.getValue(op), t, "$l, $r") { visitLdcInsn(l); visitLdcInsn(r); visitInsn(op) }
        }
        for (op in IAND..LXOR) letters[(op - IAND) % 2].let { t ->
            for (l in values.getValue(t)) for (r in values.getValue(t)) case(names.getValue(op), t, "$l, $r") { visitLdcInsn(l); visitLdcInsn(r); visitInsn(op) }
        }
        for (op in LCMP..DCMPG) listOf("J", "F", "F", "D", "D")[op - LCMP].let { t ->
            for (l in values.getValue(t)) for (r in values.getValue(t)) case(names.getValue(op), "I", "$l, $r") { visitLdcInsn(l); visitLdcInsn(r); visitInsn(op) }
        }

        // Conversions
        for (op in I2L..I2S) names.getValue(op).let { name ->
            val from = name.take(1).replace("L", "J")
            val to = name.takeLast(1).replace("L", "J").let { if (it in "BCS") "I" else it }
            for (v in values.getValue(from)) case(name, to, "$v") { visitLdcInsn(v); visitInsn(op) }
        }

        // Branches
        for (op in IFEQ..IFLE) for (v in ints) case(names.getValue(op), "I", "$v") { visitLdcInsn(v); truth { visitJumpInsn(op, it) } }
        for (op in IFEQ..IFLE) for (cmp in LCMP..DCMPG) listOf("J", "F", "F", "D", "D")[cmp - LCMP].let { t ->
            for (l in values.getValue(t).take(7)) for (r in values.getValue(t).take(7))
                case("${names.getValue(op)} of ${names.getValue(cmp)}", "I", "$l, $r") { visitLdcInsn(l); visitLdcInsn(r); visitInsn(cmp); truth { visitJumpInsn(op, it) } }
        }
        for (op in IF_ICMPEQ..IF_ICMPLE) for (l in ints) for (r in ints)
            case(names.getValue(op), "I", "$l, $r") { visitLdcInsn(l); visitLdcInsn(r); truth { visitJumpInsn(op, it) } }
        for (op in IF_ACMPEQ..IF_ACMPNE) {
            case("references", "I", "${names[op]} different") { new(); new(); truth { visitJumpInsn(op, it) } }
            case("references", "I", "${names[op]} same") { new(); visitInsn(DUP); truth { visitJumpInsn(op, it) } }
            case("references", "I", "${names[op]} null") { new(); visitInsn(ACONST_NULL); truth { visitJumpInsn(op, it) } }
            case("references", "I", "${names[op]} nulls") { visitInsn(ACONST_NULL); visitInsn(ACONST_NULL); truth { visitJumpInsn(op, it) } }
        }
        for (op in listOf(IFNULL, IFNONNULL)) {
            case("references", "I", "${names[op]} null") { visitInsn(ACONST_NULL); truth { visitJumpInsn(op, it) } }
            case("references", "I", "${names[op]} object") { new(); truth { visitJumpInsn(op, it) } }
        }
        for (v in listOf(-2, -1, 0, 1, 2, 3, Int.MAX_VALUE, Int.MIN_VALUE)) {
            fun MethodVisitor.arms(labels: List<Label>) = labels.forEachIndexed { i, l -> visitLabel(l); visitIntInsn(BIPUSH, 10 + i); visitInsn(IRETURN) }
            case("switches", "I", "tableswitch $v") { val l = List(4) { Label() }; visitLdcInsn(v); visitTableSwitchInsn(-1, 1, l[3], l[0], l[1], l[2]); arms(l); visitInsn(ICONST_0) }
            case("switches", "I", "tableswitch at the limit $v") { val l = List(3) { Label() }; visitLdcInsn(v); visitTableSwitchInsn(Int.MAX_VALUE - 1, Int.MAX_VALUE, l[2], l[0], l[1]); arms(l); visitInsn(ICONST_0) }
            case("switches", "I", "lookupswitch $v") { val l = List(4) { Label() }; visitLdcInsn(v); visitLookupSwitchInsn(l[3], intArrayOf(Int.MIN_VALUE, 0, 3), arrayOf(l[0], l[1], l[2])); arms(l); visitInsn(ICONST_0) }
            case("switches", "I", "lookupswitch empty $v") { val l = Label(); visitLdcInsn(v); visitLookupSwitchInsn(l, intArrayOf(), arrayOf()); visitLabel(l); visitInsn(ICONST_5) }
        }

        // Variables
        for ((i, t) in letters.withIndex()) for (index in listOf(0, 3, 4, 254, 300)) {
            val v = values.getValue(t)[3]
            case("variables", t, "$t$index") { visitLdcInsn(v); visitVarInsn(ISTORE + i, index); visitVarInsn(ILOAD + i, index) }
        }
        for (v in ints) for (d in listOf(1, -1, 127, -128, 32767, -32768)) case("IINC", "I", "$v, $d") { visitLdcInsn(v); visitVarInsn(ISTORE, 0); visitIincInsn(0, d); visitVarInsn(ILOAD, 0) }
        case("variables", "I", "aload") { new(); visitVarInsn(ASTORE, 5); visitVarInsn(ALOAD, 5); visitVarInsn(ALOAD, 5); truth { visitJumpInsn(IF_ACMPEQ, it) } }

        // Operands
        for (op in listOf(POP, DUP, SWAP, POP2, DUP_X1, DUP_X2, DUP2, DUP2_X1, DUP2_X2))  {
            val left = when (op) { POP -> 3; SWAP -> 4; POP2 -> 2; DUP, DUP_X1, DUP_X2 -> 5; else -> 6 }
            case("operands", "I", names.getValue(op)) {
                for (v in 1..4) visitIntInsn(BIPUSH, v)
                visitInsn(op)
                repeat(left - 1) { visitInsn(SWAP); visitIntInsn(BIPUSH, 10); visitInsn(IMUL); visitInsn(IADD) }
            }
        }
        // Those that treat two slots as one operand, checked by subtracting in an order that shows
        case("operands", "J", "pop2 wide") { visitLdcInsn(5L); visitLdcInsn(7L); visitInsn(POP2) }
        case("operands", "J", "dup2 wide") { visitLdcInsn(5L); visitLdcInsn(7L); visitInsn(DUP2); visitInsn(LMUL); visitInsn(LSUB) }
        case("operands", "J", "dup2_x1 wide") { visitInsn(ICONST_3); visitLdcInsn(7L); visitInsn(DUP2_X1); visitInsn(L2I); visitInsn(ISUB); visitInsn(I2L); visitInsn(LSUB) }
        case("operands", "J", "dup_x2 wide") { visitLdcInsn(7L); visitInsn(ICONST_3); visitInsn(DUP_X2); visitInsn(POP); visitInsn(L2I); visitInsn(ISUB); visitInsn(I2L) }
        case("operands", "J", "dup2_x2 wide") { visitLdcInsn(5L); visitLdcInsn(7L); visitInsn(DUP2_X2); visitInsn(LSUB); visitInsn(LSUB) }
        case("operands", "J", "dup2_x2 wide over narrow") { visitInsn(ICONST_1); visitInsn(ICONST_2); visitLdcInsn(7L); visitInsn(DUP2_X2); visitInsn(L2I); visitInsn(ISUB); visitInsn(ISUB); visitInsn(I2L); visitInsn(LSUB) }
        case("operands", "J", "dup2_x2 narrow over wide") { visitLdcInsn(7L); visitInsn(ICONST_1); visitInsn(ICONST_2); visitInsn(DUP2_X2); visitInsn(ISUB); visitInsn(I2L); visitInsn(LSUB); visitInsn(L2I); visitVarInsn(ISTORE, 8); visitInsn(ISUB); visitVarInsn(ILOAD, 8); visitInsn(ISUB); visitInsn(I2L) }

        // Arrays
        val arrays = listOf(T_INT to 0, T_LONG to 1, T_FLOAT to 2, T_DOUBLE to 3, T_BYTE to 5, T_BOOLEAN to 5, T_CHAR to 6, T_SHORT to 7)
        for ((kind, at) in arrays) {
            val t = letters[if (at < 4) at else 0]
            for (v in values.getValue(t)) case("arrays", t, "type $kind of $v") {
                visitInsn(ICONST_2); visitIntInsn(NEWARRAY, kind); visitInsn(DUP); visitInsn(ICONST_1); visitLdcInsn(v); visitInsn(IASTORE + at); visitInsn(ICONST_1); visitInsn(IALOAD + at)
            }
            case("arrays", t, "type $kind default") { visitInsn(ICONST_2); visitIntInsn(NEWARRAY, kind); visitInsn(ICONST_1); visitInsn(IALOAD + at) }
            for (index in listOf(-1, 2, Int.MAX_VALUE)) {
                case("arrays", t, "load $kind at $index") { visitInsn(ICONST_2); visitIntInsn(NEWARRAY, kind); visitLdcInsn(index); visitInsn(IALOAD + at) }
                case("arrays", t, "store $kind at $index") { visitInsn(ICONST_2); visitIntInsn(NEWARRAY, kind); visitLdcInsn(index); visitLdcInsn(values.getValue(t)[0]); visitInsn(IASTORE + at); visitLdcInsn(values.getValue(t)[2]) }
            }
            case("arrays", t, "load $kind of null") { visitInsn(ACONST_NULL); visitInsn(ICONST_0); visitInsn(IALOAD + at) }
            case("arrays", t, "store $kind of null") { visitInsn(ACONST_NULL); visitInsn(ICONST_0); visitLdcInsn(values.getValue(t)[0]); visitInsn(IASTORE + at); visitLdcInsn(values.getValue(t)[2]) }
            for (size in listOf(0, 5, -1, Int.MIN_VALUE)) case("arrays", "I", "length $kind $size") { visitLdcInsn(size); visitIntInsn(NEWARRAY, kind); visitInsn(ARRAYLENGTH) }
        }
        case("arrays", "I", "length of null") { visitInsn(ACONST_NULL); visitInsn(ARRAYLENGTH) }
        for (size in listOf(0, 3, -1)) case("arrays", "I", "anewarray $size") { visitLdcInsn(size); visitTypeInsn(ANEWARRAY, "T"); visitInsn(ARRAYLENGTH) }
        case("arrays", "I", "aastore") { visitInsn(ICONST_1); visitTypeInsn(ANEWARRAY, "T"); visitInsn(DUP); visitInsn(ICONST_0); new(); visitInsn(AASTORE); visitInsn(ICONST_0); visitInsn(AALOAD); truth { visitJumpInsn(IFNONNULL, it) } }
        case("arrays", "I", "aastore null") { visitInsn(ICONST_1); visitTypeInsn(ANEWARRAY, "T"); visitInsn(DUP); visitInsn(ICONST_0); visitInsn(ACONST_NULL); visitInsn(AASTORE); visitInsn(ICONST_0); visitInsn(AALOAD); truth { visitJumpInsn(IFNONNULL, it) } }
        case("arrays", "I", "aaload default") { visitInsn(ICONST_1); visitTypeInsn(ANEWARRAY, "T"); visitInsn(ICONST_0); visitInsn(AALOAD); truth { visitJumpInsn(IFNULL, it) } }
        case("arrays", "I", "aastore of another type") { visitInsn(ICONST_1); visitTypeInsn(ANEWARRAY, "java/lang/Integer"); visitInsn(ICONST_0); new(); visitInsn(AASTORE); visitInsn(ICONST_1) }
        case("arrays", "I", "aastore to an interface") { visitInsn(ICONST_1); visitTypeInsn(ANEWARRAY, "I"); visitInsn(ICONST_0); new(); visitInsn(AASTORE); visitInsn(ICONST_1) }
        case("arrays", "I", "aastore of an array") { visitInsn(ICONST_1); visitTypeInsn(ANEWARRAY, "[I"); visitInsn(ICONST_0); visitInsn(ICONST_1); visitIntInsn(NEWARRAY, T_LONG); visitInsn(AASTORE); visitInsn(ICONST_1) }
        for ((op, index) in listOf(AALOAD to 1, AALOAD to -1, AASTORE to 1, AASTORE to -1)) case("arrays", "I", "${names[op]} $index") {
            visitInsn(ICONST_1); visitTypeInsn(ANEWARRAY, "T"); visitLdcInsn(index); if (op == AASTORE) { visitInsn(ACONST_NULL); visitInsn(op); visitInsn(ICONST_1) } else { visitInsn(op); visitInsn(POP); visitInsn(ICONST_1) }
        }
        for (a in listOf(0, 2, 100, -1)) for (b in listOf(0, 3, -1)) {
            case("arrays", "I", "multianewarray $a $b") { visitLdcInsn(a); visitLdcInsn(b); visitMultiANewArrayInsn("[[I", 2); visitInsn(ARRAYLENGTH) }
            case("arrays", "I", "multianewarray element $a $b") { visitLdcInsn(a); visitLdcInsn(b); visitMultiANewArrayInsn("[[I", 2); visitInsn(ICONST_0); visitInsn(AALOAD); visitInsn(ARRAYLENGTH) }
            case("arrays", "I", "multianewarray partial $a $b") { visitLdcInsn(a); visitLdcInsn(b); visitMultiANewArrayInsn("[[[I", 2); visitInsn(ARRAYLENGTH) }
        }
        case("arrays", "I", "multianewarray of three") { visitInsn(ICONST_2); visitInsn(ICONST_3); visitInsn(ICONST_4); visitMultiANewArrayInsn("[[[I", 3); visitInsn(ICONST_1); visitInsn(AALOAD); visitInsn(ICONST_2); visitInsn(AALOAD); visitInsn(ARRAYLENGTH) }
        case("arrays", "I", "clone") { visitInsn(ICONST_3); visitIntInsn(NEWARRAY, T_INT); visitMethodInsn(INVOKEVIRTUAL, "[I", "clone", "()Ljava/lang/Object;", false); visitTypeInsn(CHECKCAST, "[I"); visitInsn(ARRAYLENGTH) }

        // Types
        fun MethodVisitor.array() { visitInsn(ICONST_1); visitIntInsn(NEWARRAY, T_INT) }
        fun MethodVisitor.arrayOfT() { visitInsn(ICONST_1); visitTypeInsn(ANEWARRAY, "T") }
        val objects = mapOf<String, MethodVisitor.() -> Unit>("null" to { visitInsn(ACONST_NULL) }, "T" to { new() }, "int[]" to { array() }, "T[]" to { arrayOfT() }, "string" to { visitLdcInsn("a") })
        for ((name, push) in objects) for (type in listOf("T", "I", "java/lang/Object", "java/lang/String", "[I", "[J", "[LT;", "[LI;", "[Ljava/lang/Object;", "java/lang/Cloneable", "java/io/Serializable", "java/lang/Integer", "java/lang/CharSequence")) {
            case("types", "I", "$name instanceof $type") { push(); visitTypeInsn(INSTANCEOF, type) }
            case("types", "I", "$name checkcast $type") { push(); visitTypeInsn(CHECKCAST, type); visitInsn(POP); visitInsn(ICONST_1) }
        }

        // Members
        case("members", "I", "getfield default") { new(); visitFieldInsn(GETFIELD, "T", "x", "I") }
        for (v in ints) case("members", "I", "putfield narrows $v") { new(); visitInsn(DUP); visitLdcInsn(v); visitFieldInsn(PUTFIELD, "T", "b", "B"); visitFieldInsn(GETFIELD, "T", "b", "B") }
        for (v in longs) case("members", "J", "putfield $v") { new(); visitInsn(DUP); visitLdcInsn(v); visitFieldInsn(PUTFIELD, "T", "w", "J"); visitFieldInsn(GETFIELD, "T", "w", "J") }
        case("members", "I", "getfield of null") { visitInsn(ACONST_NULL); visitFieldInsn(GETFIELD, "T", "x", "I") }
        case("members", "I", "putfield of null") { visitInsn(ACONST_NULL); visitInsn(ICONST_1); visitFieldInsn(PUTFIELD, "T", "x", "I"); visitInsn(ICONST_1) }
        case("members", "I", "getstatic default") { visitFieldInsn(GETSTATIC, "T", "s", "I") }
        case("members", "I", "invokevirtual") { new(); visitInsn(ICONST_4); visitMethodInsn(INVOKEVIRTUAL, "T", "m", "(I)I", false) }
        case("members", "I", "invokeinterface") { new(); visitInsn(ICONST_4); visitMethodInsn(INVOKEINTERFACE, "I", "m", "(I)I", true) }
        case("members", "I", "invokespecial") { new(); visitInsn(ICONST_4); visitMethodInsn(INVOKESPECIAL, "T", "m", "(I)I", false) }
        case("members", "I", "invokestatic wide") { visitLdcInsn(5L); visitInsn(ICONST_3); visitLdcInsn(1.0); visitInsn(ICONST_4); visitMethodInsn(INVOKESTATIC, "T", "wide", "(JIDI)I", false) }
        case("members", "I", "areturn") { visitInsn(ACONST_NULL); visitMethodInsn(INVOKESTATIC, "T", "same", "(LT;)LT;", false); truth { visitJumpInsn(IFNULL, it) } }
        for (v in ints) case("members", "I", "ireturn narrows $v") { visitLdcInsn(v); visitMethodInsn(INVOKESTATIC, "T", "narrow", "(I)B", false) }
        for (op in listOf(INVOKEVIRTUAL, INVOKEINTERFACE, INVOKESPECIAL)) case("members", "I", "${names[op]} of null") {
            visitInsn(ACONST_NULL); visitInsn(ICONST_4); visitMethodInsn(op, if (op == INVOKEINTERFACE) "I" else "T", "m", "(I)I", op == INVOKEINTERFACE)
        }
        case("members", "I", "athrow of null") { visitInsn(ACONST_NULL); visitTypeInsn(CHECKCAST, "java/lang/Throwable"); visitInsn(ATHROW) ; }
        case("members", "I", "athrow") { visitTypeInsn(NEW, "java/lang/ArithmeticException"); visitInsn(DUP); visitMethodInsn(INVOKESPECIAL, "java/lang/ArithmeticException", "<init>", "()V", false); visitInsn(ATHROW) }
        for (op in listOf(MONITORENTER, MONITOREXIT)) case("members", "I", "${names[op]} of null") { visitInsn(ACONST_NULL); visitInsn(op); visitInsn(ICONST_1) }
        case("members", "I", "monitor") { new(); visitInsn(DUP); visitInsn(MONITORENTER); visitInsn(MONITOREXIT); visitInsn(ICONST_1) }

        // Subroutines
        case("subroutines", "I", "nested", V1_4) {
            val outer = Label(); val inner = Label()
            visitInsn(ICONST_0); visitVarInsn(ISTORE, 0); visitJumpInsn(JSR, outer); visitJumpInsn(JSR, outer); visitVarInsn(ILOAD, 0); visitInsn(IRETURN)
            visitLabel(outer); visitVarInsn(ASTORE, 1); visitIincInsn(0, 1); visitJumpInsn(JSR, inner); visitVarInsn(RET, 1)
            visitLabel(inner); visitVarInsn(ASTORE, 2); visitIincInsn(0, 10); visitVarInsn(RET, 2)
            visitInsn(ICONST_0)
        }

        // Constants of the method handle kind
        val self = Handle(H_INVOKESTATIC, "T", "narrow", "(I)B", false)
        case("handles", "I", "method type", V11) { visitLdcInsn(Type.getMethodType("(I)B")); truth { visitJumpInsn(IFNONNULL, it) } }
        case("handles", "I", "method handle", V11) { visitLdcInsn(self); truth { visitJumpInsn(IFNONNULL, it) } }
        case("handles", "I", "method handle twice", V11) { visitLdcInsn(self); visitTypeInsn(INSTANCEOF, "java/lang/invoke/MethodHandle") }
        val bootstrap = "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Object;"
        fun dynamic(name: String, desc: String, descriptor: String = bootstrap, vararg args: Any) =
            ConstantDynamic(name, desc, Handle(H_INVOKESTATIC, "java/lang/invoke/ConstantBootstraps", name.takeIf { it.endsWith("Constant") || it == "primitiveClass" } ?: "explicitCast", descriptor, false), *args)
        case("handles", "I", "null constant", V11) { visitLdcInsn(dynamic("nullConstant", "Ljava/lang/Object;")); truth { visitJumpInsn(IFNULL, it) } }
        case("handles", "I", "primitive class", V11) {
            visitLdcInsn(ConstantDynamic("I", "Ljava/lang/Class;", Handle(H_INVOKESTATIC, "java/lang/invoke/ConstantBootstraps", "primitiveClass", "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Class;", false)))
            visitFieldInsn(GETSTATIC, "java/lang/Integer", "TYPE", "Ljava/lang/Class;"); visitInsn(POP); truth { visitJumpInsn(IFNONNULL, it) }
        }
        case("handles", "I", "constant of a library", V11) {
            visitLdcInsn(ConstantDynamic("SECONDS", "Ljava/util/concurrent/TimeUnit;", Handle(H_INVOKESTATIC, "java/lang/invoke/ConstantBootstraps", "enumConstant", "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Enum;", false)))
            visitInsn(DUP); visitInsn(POP); truth { visitJumpInsn(IFNONNULL, it) }
        }
    }

    @TestFactory
    fun instructions(): List<DynamicTest> {
        build()
        return groups.map { (name, group) -> check(name, group.second, group.first) }
    }

    /** The constant of a class whose own code computes it. */
    @Test
    fun `what is not supported is reported with its method`() {
        val bootstrap = Handle(H_INVOKESTATIC, "T", "narrow", "(I)B", false)
        val output = assemble(listOf(Case("", "I") { visitLdcInsn(ConstantDynamic("k", "I", bootstrap)) }), V11)
        val e = org.junit.jupiter.api.Assertions.assertThrows(jcinterpret.core.control.UnsupportedLanguageFeature::class.java) { InterpreterHarness.runBytecode("T", output) }
        assertEquals(true, "f0()I" in e.msg, e.msg)
    }

    @Test
    fun `a dynamic constant is the same each time`() {
        val constant = ConstantDynamic("k", "I", Handle(H_INVOKESTATIC, "java/lang/invoke/ConstantBootstraps", "invoke", "(I)I", false))
        val output = assemble(listOf(Case("", "I") { visitLdcInsn(constant) }, Case("", "I") { visitLdcInsn(constant) }), V11)
        val puts = InterpreterHarness.runBytecode("T", output).single().records.filterIsInstance<TraceRecord.StaticFieldPut>()
        assertEquals(puts.last { it.field == "r0" }.newValue, puts.last { it.field == "r1" }.newValue)
    }

    /** So that no instruction is without a test. */
    @Test
    fun `nothing is left out`() {
        build()
        val seen = mutableSetOf<Int>()
        for ((_, group) in groups) {
            val bytes = Files.readAllBytes(assemble(group.second, group.first).resolve("T.class"))
            val node = org.objectweb.asm.tree.ClassNode().also { ClassReader(bytes).accept(it, 0) }
            node.methods.forEach { method -> method.instructions.forEach { if (it.opcode >= 0) seen.add(it.opcode) } }
        }
        // Lambda expressions and the like, which the language tests are full of
        assertEquals(emptyList<String>(), names.filterKeys { it != INVOKEDYNAMIC && it !in seen }.values.toList())
    }
}
