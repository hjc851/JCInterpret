package jcinterpret.comparison.iterative

import jcinterpret.core.memory.stack.ConcreteValue
import jcinterpret.core.memory.stack.StackValue
import jcinterpret.core.memory.stack.SymbolicValue
import jcinterpret.graph.execution.EdgeType
import jcinterpret.graph.execution.GraphData
import jcinterpret.graph.execution.NodeType
import jcinterpret.signature.ClassTypeSignature
import jcinterpret.signature.MethodSignature
import jcinterpret.signature.MethodTypeSignature
import jcinterpret.signature.PrimitiveTypeSignature
import jcinterpret.signature.QualifiedMethodSignature
import jcinterpret.signature.TypeSignature

/**
 * How a program reads its input and writes its output says little about what it does, but there are many
 * ways to do either, some of which take far more calls than others. So reading is reduced to the values that
 * are read, each supplied by a call of the same kind, and writing to calls of the same kind with what is
 * written.
 *
 * What is dropped is the readers and writers, the calls that only pass something on to another of them,
 * whether there is more to read, the system properties asked for, which say where to read from, and what is
 * worked out only from those.
 */
object InputOutput {
    private val INPUT = setOf(
        "java/util/Scanner", "java/util/StringTokenizer", "java/io/StreamTokenizer", "java/io/Console",
        "java/io/BufferedReader", "java/io/InputStreamReader", "java/io/Reader", "java/io/FileReader", "java/io/LineNumberReader", "java/io/PushbackReader",
        "java/io/InputStream", "java/io/FilterInputStream", "java/io/BufferedInputStream", "java/io/DataInputStream", "java/io/FileInputStream", "java/io/PushbackInputStream"
    )
    private val OUTPUT = setOf(
        "java/io/PrintStream", "java/io/PrintWriter", "java/io/Writer", "java/io/BufferedWriter", "java/io/OutputStreamWriter", "java/io/FileWriter",
        "java/io/OutputStream", "java/io/FilterOutputStream", "java/io/BufferedOutputStream", "java/io/DataOutputStream", "java/io/FileOutputStream"
    )
    private val WRITES = setOf("print", "println", "printf", "format", "write", "append")
    private val NUMBERS = setOf("java/lang/Integer", "java/lang/Long", "java/lang/Double", "java/lang/Float", "java/lang/Short", "java/lang/Byte", "java/lang/Boolean",
        "java/math/BigInteger", "java/math/BigDecimal")
    private val PARSES = setOf("parseInt", "parseLong", "parseDouble", "parseFloat", "parseShort", "parseByte", "parseBoolean", "valueOf", "decode", "<init>")

    private val READ = QualifiedMethodSignature(ClassTypeSignature("<input>"), MethodSignature("read", MethodTypeSignature(emptyArray(), PrimitiveTypeSignature.VOID)))
    private val WRITE = QualifiedMethodSignature(ClassTypeSignature("<output>"), MethodSignature("write", MethodTypeSignature(arrayOf<TypeSignature>(PrimitiveTypeSignature.VOID), PrimitiveTypeSignature.VOID)))

    private fun className(content: Any?): String? = when (content) {
        is QualifiedMethodSignature -> content.declaringClassSignature.className
        is ClassTypeSignature -> content.className
        else -> null
    }

    fun normalise(graph: GraphData): GraphData {
        val nodes = graph.nodes
        val size = nodes.size
        val outgoing = Array(size) { mutableListOf<Int>() }
        val incoming = Array(size) { mutableListOf<Int>() }
        for (e in 0 until graph.edgeCount) {
            outgoing[graph.source(e)].add(e)
            incoming[graph.target(e)].add(e)
        }

        fun isCall(i: Int) = nodes[i].type == NodeType.METHODCALL
        fun of(i: Int, classes: Set<String>) = className(nodes[i].content) in classes
        fun signature(i: Int) = nodes[i].content as QualifiedMethodSignature
        val reads = BooleanArray(size) { isCall(it) && of(it, INPUT) }
        val writes = BooleanArray(size) { isCall(it) && of(it, OUTPUT) }
        if (reads.none { it } && writes.none { it }) return graph

        fun supplied(call: Int) = outgoing[call].filter { graph.type(it) == EdgeType.SUPPLIES }.map { graph.target(it) }
        fun consumers(value: Int) = outgoing[value].filter { graph.type(it) != EdgeType.SUPPLIES }.map { graph.target(it) }
        fun producers(value: Int) = incoming[value].filter { graph.type(it) == EdgeType.SUPPLIES || graph.type(it) == EdgeType.TRANSFORMATION }.map { graph.source(it) }
        fun parameters(call: Int) = incoming[call].filter { graph.type(it) == EdgeType.PARAMETER }.map { graph.source(it) }

        val dropped = BooleanArray(size) { nodes[it].type == NodeType.OBJECT && (of(it, INPUT) || of(it, OUTPUT)) }
        for (i in 0 until size) {
            if (isCall(i) && signature(i).let { it.declaringClassSignature.className == "java/lang/System" && it.methodSignature.name == "getProperty" }) {
                dropped[i] = true
                supplied(i).forEach { dropped[it] = true }
            }
            // Writing other than of what is written, such as flushing and closing
            if (writes[i] && signature(i).methodSignature.name !in WRITES) dropped[i] = true
            // Filling a buffer, which is then read a byte at a time. How much was read is of the buffer, and the buffer is of the stream
            if (reads[i] && signature(i).methodSignature.typeSignature.argumentTypes.isNotEmpty() && parameters(i).any { nodes[it].type == NodeType.OBJECT }) {
                dropped[i] = true
                for (p in parameters(i)) if (nodes[p].type == NodeType.OBJECT) dropped[p] = true
                supplied(i).forEach { dropped[it] = true }
            }
        }

        // Bytes that were read, and what is worked out from them alone. A value straight from another is read from an array at it
        val lookups = HashMap<SymbolicValue, StackValue>()
        for (e in 0 until graph.edgeCount) if (graph.type(e) == EdgeType.TRANSFORMATION) {
            val looked = nodes[graph.target(e)].content as? SymbolicValue ?: continue
            val index = nodes[graph.source(e)].takeIf { it.type == NodeType.VALUE }?.content as? StackValue ?: continue
            lookups[looked] = index
        }
        val bytes = Bytes(lookups)
        val raw = BooleanArray(size)
        for (i in 0 until size) if (nodes[i].type == NodeType.VALUE && bytes.isRaw(nodes[i].content)) raw[i] = true
        // An operation is reading if what it works out is
        for (i in 0 until size) if (nodes[i].type == NodeType.OPERATOR) {
            val to = outgoing[i].map { graph.target(it) }
            if (to.isNotEmpty() && to.all { raw[it] }) raw[i] = true
        }
        // Of those, the numbers and characters that the program goes on to use are read
        val readValues = BooleanArray(size)

        var changed = true
        while (changed) {
            changed = false
            fun drop(i: Int) { if (!dropped[i]) { dropped[i] = true; changed = true } }
            for (i in 0 until size) {
                if (dropped[i]) continue
                val node = nodes[i]
                when {
                    raw[i] -> {
                        val used = consumers(i).any { !dropped[it] && !raw[it] }
                        if (node.type == NodeType.VALUE && used && bytes.read(node.content) != null) { if (!readValues[i]) { readValues[i] = true; changed = true } }
                        else drop(i)
                    }
                    // A number parsed from what was read is read
                    isCall(i) && !reads[i] && of(i, NUMBERS) && signature(i).methodSignature.name in PARSES &&
                        parameters(i).any { p -> producers(p).any { reads[it] } } -> { reads[i] = true; changed = true }
                    // Whether there is more, or a call whose result only goes on to be read again
                    reads[i] -> {
                        val results = supplied(i)
                        val returnsBoolean = signature(i).methodSignature.typeSignature.returnType == PrimitiveTypeSignature.BOOLEAN
                        if (returnsBoolean || results.isEmpty() || results.all { v -> consumers(v).all { c -> dropped[c] || reads[c] } }) drop(i)
                    }
                    // What is worked out only from what is dropped, or only goes to it
                    node.type == NodeType.VALUE || node.type == NodeType.OPERATOR -> {
                        val to = if (node.type == NodeType.VALUE) consumers(i) else outgoing[i].map { graph.target(it) }
                        // Without cycles, as `a || false` is `a`
                        val from = producers(i).filter { it !in to }
                        if (from.isNotEmpty() && from.all { dropped[it] || isConstant(it, graph) } && from.any { dropped[it] }) drop(i)
                        else if (to.isNotEmpty() && to.all { dropped[it] }) drop(i)
                        // Arithmetic of constants that nothing uses, such as counting how much was read
                        else if (node.type == NodeType.VALUE && isConstant(i, graph) && to.isEmpty() && from.isNotEmpty() &&
                            from.all { op -> nodes[op].type == NodeType.OPERATOR && producers(op).all { dropped[it] || isConstant(it, graph) } }) drop(i)
                    }
                }
            }
        }

        val result = GraphData(graph.title)
        val index = IntArray(size) { -1 }
        for (i in 0 until size) {
            if (dropped[i]) continue
            val node = nodes[i]
            val content = when {
                reads[i] -> READ
                writes[i] -> WRITE
                else -> node.content
            }
            index[i] = result.add(node.id, node.type, content) {
                concrete = node.concrete; symbolic = node.symbolic || readValues[i]; literal = node.literal; static = node.static || reads[i] || writes[i]
                staticField = node.staticField; synthetic = node.synthetic; entryParameter = node.entryParameter
                castType = node.castType; representing = node.representing
            }
        }
        for (e in 0 until graph.edgeCount) {
            val from = index[graph.source(e)]
            val to = index[graph.target(e)]
            if (from == -1 || to == -1) continue
            // What is read is what matters, not what it is read with
            if (reads[graph.target(e)] && graph.type(e) != EdgeType.SUPPLIES) continue
            if (readValues[graph.target(e)]) continue
            result.connect(from, to, graph.type(e))
        }
        for (i in 0 until size) if (readValues[i] && index[i] != -1) {
            val call = result.add(null, NodeType.METHODCALL, READ) { static = true }
            result.connect(call, index[i], EdgeType.SUPPLIES)
        }
        return result
    }

    private fun isConstant(i: Int, graph: GraphData): Boolean {
        val node = graph.nodes[i]
        return node.type == NodeType.VALUE && (node.content == null || node.content is ConcreteValue<*> || node.literal)
    }
}
