package com.example.calltrackerpoc

/**
 * What a successful connect does with local state. Pure, so it can be unit tested;
 * ApiClient.connect() applies it.
 */
data class ConnectPlan(
    val kind: Kind,
    /**
     * Stored on every successful connect (new agent, same agent again, or after a
     * reinstall). WhatsApp missed-call notifications from before it are ignored.
     */
    val connectedAt: Long,
) {
    enum class Kind {
        /** A different agent: marker and WhatsApp data are cleared. */
        AGENT_CHANGED,
        /** Same agent with a sync marker: the marker is kept. */
        SAME_AGENT,
        /** No marker for this agent (fresh install, cleared data, new phone). */
        NO_MARKER,
    }

    companion object {
        fun of(lastAgent: String?, userId: String, hasMarker: Boolean, now: Long): ConnectPlan {
            val kind = when {
                lastAgent != null && lastAgent != userId -> Kind.AGENT_CHANGED
                lastAgent == userId && hasMarker -> Kind.SAME_AGENT
                else -> Kind.NO_MARKER
            }
            return ConnectPlan(kind, connectedAt = now)
        }
    }
}
