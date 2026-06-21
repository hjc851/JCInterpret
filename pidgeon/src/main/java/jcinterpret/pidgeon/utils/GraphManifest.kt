package jcinterpret.pidgeon.utils

import java.io.Serializable

val condenser = ExecutionGraphCondenser(0.9)

data class GraphManifest (
    val projectId: String,
    val entryPoint: String,
    val graphWeights: Map<String, Int>
): Serializable