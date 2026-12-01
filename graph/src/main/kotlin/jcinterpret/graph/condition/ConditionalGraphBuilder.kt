package jcinterpret.graph.condition

import jcinterpret.core.memory.stack.StackValue
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.ClassTypeSignature

/**
 * Merges paths into a tree of the conditions they decided, with a terminal for each path.
 * Branches that no path took are left out.
 */
object ConditionalGraphBuilder {

    private class Path(val records: List<TraceRecord>) {
        val decisions = records.indices.filter { records[it] is TraceRecord.Assertion }

        fun decision(depth: Int) = decisions.getOrNull(depth)?.let { records[it] as TraceRecord.Assertion }

        /** What was done between a decision and the one before it, or after the last. */
        fun preceding(depth: Int): List<TraceRecord> =
            records.subList(if (depth == 0) 0 else decisions[depth - 1] + 1, decisions.getOrElse(depth) { records.size })
    }

    fun build(records: List<List<TraceRecord>>): RootBranchGraphNode {
        val root = RootBranchGraphNode()
        if (records.isNotEmpty()) root.next = build(records.map { Path(it) }, 0).apply { parent = root }
        return root
    }

    private fun build(paths: List<Path>, depth: Int): BranchGraphNode {
        // Paths can also differ by what is not recorded as a condition
        val groups = paths.groupBy { it.decision(depth)?.condition }
        val nodes = groups.flatMap { (condition, group) ->
            if (condition == null) group.map { terminal(it, depth) } else listOf(branch(condition, group, depth))
        }
        return nodes.singleOrNull() ?: ForkBranchGraphNode(nodes).also { fork -> nodes.forEach { it.parent = fork } }
    }

    private fun branch(condition: StackValue, paths: List<Path>, depth: Int): BranchGraphNode {
        val node = ConditionalBranchGraphNode(condition, paths.first().preceding(depth))
        val (holds, fails) = paths.partition { it.decision(depth)!!.truth }
        if (holds.isNotEmpty()) node.trueBranch = build(holds, depth + 1).apply { parent = node }
        if (fails.isNotEmpty()) node.falseBranch = build(fails, depth + 1).apply { parent = node }
        return node
    }

    private fun terminal(path: Path, depth: Int): BranchGraphNode {
        val remaining = path.preceding(depth)
        return when (val last = remaining.lastOrNull()) {
            is TraceRecord.UncaughtException -> UncaughtExceptionTerminalNode(last.type, remaining)
            is TraceRecord.Halt -> HaltTerminalNode(last.msg, remaining)
            else -> RegularTerminateNode(remaining)
        }
    }
}

abstract class BranchGraphNode {
    abstract val children: List<BranchGraphNode>
    abstract var parent: BranchGraphNode

    fun height(): Int {
        return 1 + (children.maxOfOrNull { it.height() } ?: 0)
    }

    /** The conditions that lead to each terminal. */
    open fun conditions(): List<List<Pair<StackValue, Boolean>>> =
        if (children.isEmpty()) listOf(emptyList()) else children.flatMap { it.conditions() }

    fun size(): Int {
        return children.map { it.size() }.sum() + 1
    }

    fun terminals(): List<TerminalBranchNode> {
        return if (this is TerminalBranchNode) listOf(this)
        else children.flatMap { it.terminals() }
    }
}

class RootBranchGraphNode: BranchGraphNode() {
    override lateinit var parent: BranchGraphNode
    var next: BranchGraphNode? = null

    override val children: List<BranchGraphNode>
        get() = if (next != null) listOf(next!!)
        else emptyList()

//    fun width(): Int {
//        if (next == null) return 0
//
//        val nchildren = next!!.children
//        if (nchildren.isEmpty()) return 1
//        if (nchildren.size == 1) return height()
//
//        val heights = nchildren.map { it.height() }
//            .sortedDescending()
//
//        TODO()
//    }

    fun collect(): List<BranchGraphNode> {
        val toCheck = mutableListOf<BranchGraphNode>()
        toCheck.add(this)

        val nodes = mutableListOf<BranchGraphNode>()

        while (toCheck.isNotEmpty()) {
            val node = toCheck.removeAt(0)

            nodes.add(node)
            toCheck.addAll(node.children)
        }

        return nodes
    }

    fun internals(): List<ConditionalBranchGraphNode> {
        return collect().filterIsInstance<ConditionalBranchGraphNode>()
    }

    fun uniqueConditions(): Set<Set<Pair<StackValue, Boolean>>> {
        return next?.conditions().orEmpty().map { it.toSet() }.filter { it.isNotEmpty() }.toSet()
    }
}

class ConditionalBranchGraphNode(
    val condition: StackValue,
    val precedingRecords: List<TraceRecord>
): BranchGraphNode() {
    override lateinit var parent: BranchGraphNode

    var trueBranch: BranchGraphNode? = null
    var falseBranch: BranchGraphNode? = null

    override val children: List<BranchGraphNode>
        get() = listOfNotNull(trueBranch, falseBranch)

    override fun conditions(): List<List<Pair<StackValue, Boolean>>> =
        (trueBranch?.conditions().orEmpty().map { listOf(condition to true) + it }) +
        (falseBranch?.conditions().orEmpty().map { listOf(condition to false) + it })
}

/** Where paths part other than by a condition. */
class ForkBranchGraphNode(override val children: List<BranchGraphNode>): BranchGraphNode() {
    override lateinit var parent: BranchGraphNode
}

abstract class TerminalBranchNode: BranchGraphNode()

class UncaughtExceptionTerminalNode(
    val type: ClassTypeSignature,
    val precedingRecords: List<TraceRecord>
): TerminalBranchNode() {
    override lateinit var parent: BranchGraphNode

    override val children: List<BranchGraphNode>
        get() = emptyList()
}

class HaltTerminalNode(
    val msg: String,
    val precedingRecords: List<TraceRecord>
): TerminalBranchNode() {
    override lateinit var parent: BranchGraphNode

    override val children: List<BranchGraphNode>
        get() = emptyList()
}

class RegularTerminateNode(val precedingRecords: List<TraceRecord>): TerminalBranchNode() {
    override lateinit var parent: BranchGraphNode

    override val children: List<BranchGraphNode>
        get() = emptyList()
}