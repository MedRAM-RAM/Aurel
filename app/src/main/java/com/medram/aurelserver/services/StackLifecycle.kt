package com.medram.aurelserver.services

/** A specific persisted selection takes precedence over the pre-selection "stack active" flag. */
internal fun recoveryTargets(active: Set<String>, legacyActive: Boolean, companions: Set<String>): Set<String> {
    if (active.isEmpty()) return if (legacyActive) setOf("jellyfin") else emptySet()
    return active.filterTo(linkedSetOf()) { it == "jellyfin" || it in companions }
}

/**
 * Main-thread restart barrier. A new request supersedes the previous one. A stopped state alone is
 * insufficient for Jellyfin: its controller still has to finish the database backup and release the port.
 */
internal class StackRestart {
    private var request: Any? = null
    private var coreReady = false
    val pending get() = request != null

    fun begin(): Any = Any().also {
        request = it
        coreReady = false
    }

    fun cancel() {
        request = null
    }

    fun coreStopped(token: Any) {
        if (request === token) coreReady = true
    }

    fun takeIfReady(companionsStopped: Boolean): Boolean {
        if (!pending || !coreReady || !companionsStopped) return false
        cancel()
        return true
    }
}
