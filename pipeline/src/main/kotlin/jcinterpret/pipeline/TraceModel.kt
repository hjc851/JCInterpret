package jcinterpret.pipeline

import jcinterpret.core.trace.ExecutionTrace
import jcinterpret.graph.analysis.concern.SecondaryConcern
import jcinterpret.graph.analysis.concern.SecondaryConcernFinder
import jcinterpret.graph.analysis.taint.TaintedSubgraph
import jcinterpret.graph.analysis.taint.TaintedSubgraphFinder
import jcinterpret.graph.execution.ExecutionGraph
import jcinterpret.graph.execution.ExecutionGraphBuilder
import jcinterpret.graph.optimisation.LiteralChainGraphPruner
import org.graphstream.graph.Graph

/** The graphs of a trace. Those derived from its execution graph are large, so made when asked for. */
class TraceModel (
    val projId: String,
    val idx: Int,
    val ex: ExecutionGraph,
    private val prune: Boolean = false
) {
    private val analysed: Graph by lazy { if (prune) LiteralChainGraphPruner.prune(ex.graph) else ex.graph }
    val taint: TaintedSubgraph by lazy { TaintedSubgraphFinder.find(analysed) }
    val secondaryConcerns: List<SecondaryConcern> by lazy { SecondaryConcernFinder.find(analysed, taint) }
}

object TraceModelBuilder {
    fun buildPruned(id: String, idx: Int, trace: ExecutionTrace): TraceModel {
        val egraph = ExecutionGraphBuilder.build("$id-$idx", trace)
        return TraceModel(id, idx, egraph, prune = true)
    }

    fun build(id: String, idx: Int, trace: ExecutionTrace): TraceModel =
        TraceModel(id, idx, ExecutionGraphBuilder.build("$id-$idx", trace))
}
