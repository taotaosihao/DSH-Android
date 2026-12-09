package io.github.jackwener.dsh.core.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The remote computers the user paired (设置 → 远程主机): id, display name and SSH destination.
 *
 * This is app configuration, not a credential: no key, password or token is stored here. A Host's
 * private key and its `known_hosts` stay in the user's own OpenSSH setup, which is the only trust
 * root for host keys, so nothing secret ever reaches the phone's storage.
 *
 * The list lives in the app's private files dir as one JSON document (a handful of rows, rewritten
 * only when the user edits it). Reads tolerate a missing or corrupt file by returning an empty list,
 * so a bad write can never lock the user out of the settings page.
 */
@Singleton
class RemoteHostRepository @Inject constructor(@ApplicationContext private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val file = java.io.File(context.filesDir, "remote-hosts.json")

    private val _hosts = MutableStateFlow(load())
    val hosts: StateFlow<List<RemoteHost>> = _hosts.asStateFlow()

    fun current(): List<RemoteHost> = _hosts.value

    /** The Host with [id], or null. */
    fun host(id: String): RemoteHost? = _hosts.value.firstOrNull { it.id == id }

    /** Adds or replaces a Host (by [RemoteHost.id]); returns the stored list. */
    fun save(host: RemoteHost): List<RemoteHost> {
        val next = _hosts.value.filterNot { it.id == host.id } + host
        write(next)
        return next
    }

    /** Removes a Host; false when it was not configured. */
    fun remove(id: String): Boolean {
        val next = _hosts.value.filterNot { it.id == id }
        if (next.size == _hosts.value.size) return false
        write(next)
        return true
    }

    private fun write(hosts: List<RemoteHost>) {
        val serializer = ListSerializer(RemoteHost.serializer())
        runCatching { file.writeText(json.encodeToString(serializer, hosts)) }
            .onFailure { android.util.Log.w("RemoteHostRepository", "could not save remote hosts", it) }
        _hosts.value = hosts
    }

    private fun load(): List<RemoteHost> {
        val serializer = ListSerializer(RemoteHost.serializer())
        return runCatching {
            if (!file.exists()) return@runCatching emptyList()
            json.decodeFromString(serializer, file.readText())
        }.getOrElse {
            android.util.Log.w("RemoteHostRepository", "could not read remote hosts; starting empty", it)
            emptyList()
        }
    }
}
