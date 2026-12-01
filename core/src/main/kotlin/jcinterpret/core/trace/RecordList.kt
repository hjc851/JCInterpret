package jcinterpret.core.trace

import jcinterpret.core.memory.stack.ReferenceValue

/**
 * What a path has done so far. Paths that fork share what they did before, as that can be most of it.
 */
class RecordList private constructor(
    private var shared: Segment?,
    // The elements are never changed, but replaced by longer lists
    private val calls: HashMap<ReferenceValue, Calls>
) {
    constructor(): this(null, HashMap())

    private class Calls(val before: Calls?, val call: TraceRecord.InstanceLibraryMethodCall)

    /** Records that no longer change, following those before them. */
    private class Segment(val before: Segment?, val content: RecordSegment, val size: Int)

    private var own = ArrayList<TraceRecord>()

    val size get() = (shared?.size ?: 0) + own.size

    fun add(record: TraceRecord) {
        own.add(record)
        if (record is TraceRecord.InstanceLibraryMethodCall) calls[record.scope] = Calls(calls[record.scope], record)
    }

    /** The library methods called on an object, in order. */
    fun callsOn(ref: ReferenceValue): List<TraceRecord.InstanceLibraryMethodCall> =
        generateSequence(calls[ref]) { it.before }.map { it.call }.toList().asReversed()

    fun fork(): RecordList {
        share()
        return RecordList(shared, HashMap(calls))
    }

    private fun share() {
        if (own.isEmpty()) return
        shared = Segment(shared, RecordSegment(own.toTypedArray()), size)
        own = ArrayList()
    }

    /** All of the records, once there will be no more. */
    fun seal(): Array<RecordSegment> {
        share()
        val all = generateSequence(shared) { it.before }.map { it.content }.toList().asReversed().toTypedArray()
        shared = null
        calls.clear()
        return all
    }
}
