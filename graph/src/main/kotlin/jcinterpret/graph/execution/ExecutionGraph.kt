package jcinterpret.graph.execution

import jcinterpret.core.ctx.meta.HeapArea
import jcinterpret.core.trace.TraceRecord
import org.graphstream.graph.Graph

class ExecutionGraph (
    val data: GraphData,
    val heap: HeapArea,
    val assertions: List<TraceRecord.Assertion>
) {
    /** Large, so is only made if it is asked for. */
    val graph: Graph by lazy { data.toGraph() }
}
