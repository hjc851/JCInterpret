package jcinterpret.pidgeon.utils

import java.io.Serializable

data class GraphManifest (
    val projectId: String,
    val entryPoint: String,
    val graphWeights: Map<String, Int>
): Serializable
