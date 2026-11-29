package com.framescope.monitor.core

/**
 * The line that says how a run was measured.
 *
 * The UID 2000 daemon and the privileged shell both read the hardware as the
 * device itself reads it; the app's own process only gets what the system lets
 * it read. The line says which one was used, so Shell Logs never claim a mode
 * that was not actually measuring.
 */
fun telemetryModeLine(
    shizukuActive: Boolean,
    daemonActive: Boolean = false,
    platform: String? = null,
    clusters: List<String> = emptyList()
): String = when {
    daemonActive -> "Mode: Shell Daemon (UID 2000)"
    shizukuActive -> "Mode: Shizuku (uid=2000)"
    else ->
        "Mode: Basic | Platform: ${platform?.takeIf { it.isNotBlank() } ?: "--"} | " +
            "Clusters: ${clusters.filter { it.isNotBlank() }.joinToString(", ").ifBlank { "--" }}"
}
