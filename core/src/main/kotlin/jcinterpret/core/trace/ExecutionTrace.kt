package jcinterpret.core.trace

import jcinterpret.core.ctx.meta.HeapArea
import java.io.Serializable

/** Records that paths may have in common, as they are made before a fork. */
class RecordSegment(val records: Array<TraceRecord>): Serializable

/** What a path did. The segments that it shares with others are only stored once, along with those. */
class ExecutionTrace (
    val segments: Array<RecordSegment>,
    val heapArea: HeapArea
): Serializable {
    val records: List<TraceRecord> get() = Records(segments)

    private class Records(private val segments: Array<RecordSegment>): AbstractList<TraceRecord>() {
        private val ends = IntArray(segments.size).also { ends ->
            var end = 0
            for (i in segments.indices) { end += segments[i].records.size; ends[i] = end }
        }

        override val size get() = if (ends.isEmpty()) 0 else ends.last()

        override fun get(index: Int): TraceRecord {
            if (index !in 0 until size) throw IndexOutOfBoundsException("$index of $size")
            val found = ends.binarySearch(index + 1)
            val segment = if (found >= 0) found else -1 - found
            return segments[segment].records[index - (if (segment == 0) 0 else ends[segment - 1])]
        }

        override fun iterator(): Iterator<TraceRecord> = segments.asSequence().flatMap { it.records.asSequence() }.iterator()
    }
}
