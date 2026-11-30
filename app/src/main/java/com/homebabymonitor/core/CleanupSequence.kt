package com.homebabymonitor.core

internal object CleanupSequence {
    fun run(steps: List<() -> Unit>): Int {
        var failures = 0
        for (step in steps) {
            try { step() } catch (_: Exception) { failures++ }
            catch (_: LinkageError) { failures++ }
        }
        return failures
    }
}
