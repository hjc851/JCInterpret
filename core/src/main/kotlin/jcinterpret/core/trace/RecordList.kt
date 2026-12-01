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
    private class Segment(val before: Segment?, val records: Array<TraceRecord>, val size: Int)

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
        if (own.isNotEmpty()) {
            shared = Segment(shared, own.toTypedArray(), size)
            own = ArrayList()
        }
        return RecordList(shared, HashMap(calls))
    }

    /** All of the records, once there will be no more. */
    fun seal(): MutableList<TraceRecord> {
        val all = arrayOfNulls<TraceRecord>(size)
        var end = size
        fun put(records: Array<out Any?>, count: Int) {
            end -= count
            System.arraycopy(records, 0, all, end, count)
        }
        put(own.toTypedArray(), own.size)
        var segment = shared
        while (segment != null) {
            put(segment.records, segment.records.size)
            segment = segment.before
        }

        own = ArrayList()
        shared = null
        calls.clear()
        @Suppress("UNCHECKED_CAST")
        return ArrayList<TraceRecord>(all.asList() as List<TraceRecord>)
    }
}
