package io.github.jackwener.dsh.core.remote

/**
 * A conversation that lives on a remote computer (an SSH Host), addressed by `remote:<hostId>:<sessionId>`.
 *
 * The app treats a remote session as a first-class conversation: its log comes from the Host's own
 * `session/follow` stream and is projected with the same projector as a local engine's
 * `session.event`s, so the chat, the trajectory, the todo dock and the composer cards are the same
 * views. Keeping the Host in the id means two computers' sessions never collide, and a local engine
 * session (a bare UUID from the phone's own store) can never be mistaken for a remote one.
 */
data class RemoteSessionId(val hostId: String, val sessionId: String) {
    override fun toString(): String = "$hostId:$sessionId"

    companion object {
        /** The prefix that marks a remote id (a local engine id is a bare UUID). */
        const val PREFIX = "remote:"

        /** Parses `remote:<hostId>:<sessionId>`, or null for a local session id. */
        fun parse(id: String): RemoteSessionId? {
            if (!id.startsWith(PREFIX)) return null
            val rest = id.removePrefix(PREFIX)
            val at = rest.indexOf(':')
            if (at <= 0 || at == rest.length - 1) return null
            return RemoteSessionId(rest.substring(0, at), rest.substring(at + 1))
        }

        /** Whether [id] names a remote session. */
        fun isRemote(id: String): Boolean = parse(id) != null

        /** The id the app stores and routes: `remote:<hostId>:<sessionId>`. */
        fun of(hostId: String, sessionId: String): String = PREFIX + hostId + ":" + sessionId
    }
}
