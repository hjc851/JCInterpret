package jcinterpret.pipeline

import jcinterpret.comparison.iterative.IterativeGraphComparator
import jcinterpret.comparison.iterative.Kinds
import jcinterpret.comparison.iterative.PreparedGraph
import java.nio.file.Path
import kotlin.math.abs
import kotlin.math.max

/** What a submission does: graphs that stand for all of its paths, and how many paths each one does. */
class Submission(val id: String, val graphs: List<Pair<PreparedGraph, Int>>) {
    companion object {
        /** Submissions can only be compared if they were loaded with the same [kinds]. */
        fun load(id: String, stores: List<Path>, kinds: Kinds, parallelism: Int): Submission {
            val graphs = stores.flatMap { path ->
                TraceStore.open(path).use { store ->
                    if (store.size == 0) emptyList()
                    else ExecutionGraphCondenser(0.9, parallelism).condenseIndices(store.size) { TraceModelBuilder.build(id, it, store[it]) }
                        .map { (index, weight) -> PreparedGraph(TraceModelBuilder.build(id, index, store[index]).ex.data, kinds) to weight }
                }
            }
            return Submission(id, graphs)
        }
    }
}

/** How a pair compares. Without a [standOut] there are too few other submissions to say whether it is unusual. */
class PairResult(val first: String, val second: String, val similarity: Double, val standOut: Double?) {
    val isUnusual get() = standOut != null && standOut >= SubmissionComparison.UNUSUAL
}

/**
 * Compares the submissions for a task with each other. How similar independent solutions are depends on the
 * task, and on how usual the approach taken is. So a pair is judged by how much more similar it is than either
 * of the two are to the other submissions, and not by its similarity alone.
 */
object SubmissionComparison {
    /** The usual bound for outliers by median absolute deviation (Iglewicz and Hoaglin). */
    const val UNUSUAL = 3.5

    /** How many other submissions there have to be. */
    const val MIN_OTHERS = 5

    // Solutions to a small task can agree so closely that any difference would be unusual
    private const val MIN_DEVIATION = 0.02

    // What makes the deviation comparable to the standard deviation of a normal distribution
    private const val NORMAL = 0.6745

    /**
     * The median and deviation of few others are uncertain, and a deviation that is too small makes independent
     * pairs stand out. So the result is divided by `1 + FEW / others²`: by 1.48 for 5 others, 1.24 for 7 and 1.12
     * for 10. Taking 3 to 14 others at random from IR-Plag and ConPlag, it needs about that much to flag no more
     * independent pairs than with 14, while as many copies stand out.
     */
    private const val FEW = 12.0

    fun compare(submissions: List<Submission>): List<PairResult> {
        val ran = submissions.filter { it.graphs.isNotEmpty() }
        val pairs = ran.indices.flatMap { i -> (i + 1 until ran.size).map { i to it } }
        val scores = Array(ran.size) { DoubleArray(ran.size) }
        pairs.parallelStream().forEach { (i, j) ->
            val score = similarity(ran[i], ran[j])
            scores[i][j] = score
            scores[j][i] = score
        }
        return pairs.map { (i, j) -> PairResult(ran[i].id, ran[j].id, scores[i][j], standOut(scores, i, j)) }
    }

    /** How well paths match the most similar ones of the other submission, on average and both ways around. */
    fun similarity(lhs: Submission, rhs: Submission): Double {
        val best = Array(2) { DoubleArray(if (it == 0) lhs.graphs.size else rhs.graphs.size) }
        for ((i, l) in lhs.graphs.withIndex()) for ((j, r) in rhs.graphs.withIndex()) {
            val score = IterativeGraphComparator.similarity(l.first, r.first)
            best[0][i] = max(best[0][i], score)
            best[1][j] = max(best[1][j], score)
        }
        fun mean(graphs: List<Pair<PreparedGraph, Int>>, scores: DoubleArray) =
            graphs.indices.sumOf { scores[it] * graphs[it].second } / graphs.sumOf { it.second }
        return (mean(lhs.graphs, best[0]) + mean(rhs.graphs, best[1])) / 2
    }

    /** How many deviations a score is above those that the two have with the others, or null if those are too few. */
    internal fun standOut(scores: Array<DoubleArray>, i: Int, j: Int): Double? {
        val others = scores.indices.filter { it != i && it != j }
        if (others.size < MIN_OTHERS) return null

        val usual = others.flatMap { listOf(scores[i][it], scores[j][it]) }
        val middle = median(usual)
        val deviation = median(usual.map { abs(it - middle) })
        return NORMAL * (scores[i][j] - middle) / max(deviation, MIN_DEVIATION) / (1 + FEW / (others.size * others.size))
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
    }
}
