package io.github.jackwener.dsh.core.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The relays the user configured (设置 → 中继).
 *
 * A relay is infrastructure, not a credential store: it holds a host, a control port and the shared
 * token the computer registers with. That token is a capability, so it lives in the app's private
 * files dir (never in the host list, which is exported to no one) and is never logged.
 *
 * The file is one JSON document rewritten only when the user edits it; an unreadable file yields an
 * empty list rather than an exception, so a bad write can never lock the settings page.
 */
@Singleton
class RelayStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val file = File(context.filesDir, "relays.json")

    private val _relays = MutableStateFlow(load())
    val relays: StateFlow<List<RelayConfig>> = _relays.asStateFlow()

    fun current(): List<RelayConfig> = _relays.value

    /** The relay with [id], or null. */
    fun get(id: String): RelayConfig? = _relays.value.firstOrNull { it.id == id }

    /** Adds or replaces a relay (by [RelayConfig.id]); returns the stored list. */
    fun save(relay: RelayConfig): List<RelayConfig> {
        val next = _relays.value.filterNot { it.id == relay.id } + relay
        write(next)
        return next
    }

    /** Removes a relay; false when it was not configured. */
    fun remove(id: String): Boolean {
        val current = _relays.value
        val next = current.filterNot { it.id == id }
        if (next.size == current.size) return false
        write(next)
        return true
    }

    private fun write(relays: List<RelayConfig>) {
        val serializer = ListSerializer(RelayConfig.serializer())
        runCatching { file.writeText(json.encodeToString(serializer, relays)) }
            .onFailure { android.util.Log.w("RelayStore", "could not save relays", it) }
        _relays.value = relays
    }

    private fun load(): List<RelayConfig> {
        val serializer = ListSerializer(RelayConfig.serializer())
        return runCatching {
            if (!file.exists()) return@runCatching emptyList()
            json.decodeFromString(serializer, file.readText())
        }.getOrElse {
            android.util.Log.w("RelayStore", "could not read relays; starting empty", it)
            emptyList()
        }
    }
}
