package jcinterpret.comparison.iterative

import jcinterpret.core.memory.heap.*
import jcinterpret.core.memory.stack.*
import jcinterpret.graph.execution.EdgeType
import jcinterpret.graph.execution.GraphData
import jcinterpret.graph.execution.GraphData.NodeData
import jcinterpret.graph.execution.NodeType
import jcinterpret.signature.ArrayTypeSignature
import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.QualifiedMethodSignature
import jcinterpret.signature.TypeSignature
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Says which nodes match, by numbering the kinds of node there are: nodes match if they are of the same
 * kind. As that is an equivalence, it makes no difference which of two graphs is compared with the other.
 *
 * Names that a program chooses say nothing of what it does, so are disregarded.
 */
class Kinds {
    private val ids = ConcurrentHashMap<Any, Int>()
    private val next = AtomicInteger()

    fun of(key: Any): Int = ids[key] ?: ids.computeIfAbsent(key) { next.getAndIncrement() }

    /** A kind that nothing else is of. */
    fun unique(): Int = next.getAndIncrement()

    private data class Key(val name: String, val content: Any?, val detail: Any? = null)

    /** What the operator of a node is. Which operand is which is not in a graph, so `a < b` is the same as `b > a`. */
    private fun operator(node: NodeData): Any = when (val operator = node.content) {
        is BinaryOperator -> direction(operator)
        CastOperator -> Key("cast", node.castType)
        else -> operator?.javaClass?.name ?: "none"
    }

    private fun direction(operator: BinaryOperator) = when (operator) {
        BinaryOperator.GREATER -> BinaryOperator.LESS
        BinaryOperator.GREATEREQUALS -> BinaryOperator.LESSEQUALS
        else -> operator
    }

    /** Methods are the same if they are called the same, as for the collections. Constructors all are, so also need the class. */
    private fun call(sig: QualifiedMethodSignature): Key {
        val name = sig.methodSignature.name
        return Key("call", if (name == "<init>") sig.declaringClassSignature.className else name, sig.methodSignature.typeSignature.argumentTypes.size)
    }

    /** What an operation does, by which those that can correspond are found, or -1 for data. */
    fun operation(node: NodeData): Int = if (node.type == NodeType.OPERATOR || node.type == NodeType.METHODCALL) of(node, null, null) else -1

    /** The [owned] are the nodes that an object is made of. */
    internal fun of(node: NodeData, owned: List<NodeData>?, values: Values?): Int = when (node.type) {
        NodeType.ENTRYPOINT -> of("entry")
        NodeType.OPERATOR -> of(Key("operator", operator(node)))
        NodeType.METHODCALL -> of(call(node.content as QualifiedMethodSignature))
        NodeType.VALUE -> of(Key("value", values!!.of(node.content ?: StackNil)))
        NodeType.OBJECT -> {
            val type = typeName(node.content as TypeSignature)
            // A class of the program is what its fields are. How often they were assigned does not matter
            val parts = if (type == PROGRAM) owned.orEmpty().mapNotNull { partName(it) }.toSortedSet().toList() else null
            of(Key(if (node.concrete) "object" else "symbolic object", type, parts))
        }
        null -> unique()
    }

    private fun typeName(type: TypeSignature): String = when (type) {
        is ArrayTypeSignature -> "[" + typeName(type.componentType)
        is ClassTypeSignature -> if (LIBRARY.any { type.className.startsWith(it) }) type.className else PROGRAM
        else -> type.toString()
    }

    private fun partName(node: NodeData): String? = when (val content = node.content) {
        is TypeSignature -> typeName(content)
        is StringValue -> "java/lang/String"
        is StackValue -> content.type.name
        // Null is of any type
        else -> null
    }

    /** Kinds of values, by identity as values share operands. Not shared between threads. */
    inner class Values {
        private val known = IdentityHashMap<Any, Int>()
        private val texts = IdentityHashMap<StringValue, Text>()
        private val bytes = Bytes()

        // Operands come first, without recursion as values can be very deep
        fun of(value: Any): Int {
            known[value]?.let { return it }
            val pending = ArrayDeque<Any>()
            pending.push(value)
            while (pending.isNotEmpty()) {
                val current = pending.peek()
                val missing = operands(current).filter { it !in known }
                if (missing.isEmpty()) { known[current] = make(current); pending.pop() }
                else missing.forEach { pending.push(it) }
            }
            return known.getValue(value)
        }

        private fun operands(value: Any): List<Any> = when (value) {
            is BinaryOperationValue -> listOf(value.lhs, value.rhs)
            is NotValue -> listOf(value.value)
            is CastValue -> listOf(value.value)
            is CompositeStringValue -> listOf(value.lhs, value.rhs)
            is StackValueStringValue -> listOf(value.value)
            else -> emptyList()
        }

        private fun make(value: Any): Int {
            val kinds = this@Kinds
            // What a program works out from the bytes it read is what other programs read as it is
            bytes.read(value)?.let { return kinds.of(Key("symbol", it)) }
            return when (value) {
                is BinaryOperationValue -> {
                    val l = known.getValue(value.lhs)
                    val r = known.getValue(value.rhs)
                    val swap = if (value.operator in COMMUTATIVE) l > r else value.operator != direction(value.operator)
                    kinds.of(Key("binary", direction(value.operator), if (swap) r to l else l to r))
                }
                is NotValue -> kinds.of(Key("not", known.getValue(value.value)))
                is CastValue -> kinds.of(Key("cast", value.type, known.getValue(value.value)))
                is CompositeStringValue -> kinds.of(Key("text", text(value.lhs).then(text(value.rhs)).also { texts[value] = it }))
                is StringValue -> kinds.of(part(value))
                is SymbolicValue -> kinds.of(Key("symbol", value.type))
                // Objects are numbered as they are created, which says nothing about them
                is StackReference -> kinds.of("reference")
                is ConcreteValue<*> -> kinds.of(Key("constant", number(value)))
                else -> kinds.of(Key("other", value.javaClass.name))
            }
        }

        private fun part(value: StringValue): Any = when (value) {
            is ConcreteStringValue -> Key("string", value.value)
            is SymbolicStringValue -> "symbolic string"
            is StackValueStringValue -> Key("stringified", known.getValue(value.value))
            else -> Key("other", value.javaClass.name)
        }

        private fun text(value: StringValue): Text = texts.getOrPut(value) { Text(scatter(this@Kinds.of(part(value)).toLong()), BASE) }
    }

    /** Text in parts, hashed so that how the parts were put together makes no difference. */
    private data class Text(val hash: Long, val shift: Long) {
        fun then(other: Text) = Text((multiply(hash, other.shift) + other.hash).mod(PRIME), multiply(shift, other.shift))
    }

    private companion object {
        const val PROGRAM = "program"
        val LIBRARY = listOf("java/", "javax/", "jakarta/", "jdk/", "sun/", "com/sun/", "org/w3c/", "org/xml/")
        val COMMUTATIVE = setOf(BinaryOperator.ADD, BinaryOperator.MUL, BinaryOperator.AND, BinaryOperator.OR, BinaryOperator.XOR, BinaryOperator.EQUALS, BinaryOperator.NOTEQUALS)

        // A Mersenne prime, as the overflow of a long would make texts that repeat themselves collide
        const val PRIME = (1L shl 61) - 1
        const val BASE = 0x1234567_89ABCDEFL

        fun multiply(a: Long, b: Long): Long {
            val high = Math.multiplyHigh(a, b)
            val low = a * b
            // 2^61 is 1, so that the bits above it are added to those below
            return ((low and PRIME) + (low ushr 61 or (high shl 3))).mod(PRIME)
        }

        fun scatter(id: Long): Long = multiply((id + 1) * 0x1E3779B97F4A7C15L ushr 3, 0x0F58476D1CE4E5B9L).mod(PRIME)

        /** Numbers are the same if their values are, whatever their types. */
        fun number(value: ConcreteValue<*>): Any {
            if (value is StackBoolean) return value.value
            val number = value.number()
            if (number !is Double && number !is Float) return number.toLong()
            val real = number.toDouble()
            return if (real == Math.rint(real) && Math.abs(real) < 9.0e15) real.toLong() else real
        }
    }
}

/** Whether values are the same, other than in which symbols they are made of. */
object ValueComparator {
    fun compare(lvalue: Any, rvalue: Any): Boolean = Kinds().Values().let { it.of(lvalue) == it.of(rvalue) }
}
