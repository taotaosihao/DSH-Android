package io.github.jackwener.dsh.core.desktop

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One installed Linux bundle (docs/ARLINUX.md P1: "ZIP bundle 导入、格式与哈希验证").
 *
 * A bundle is a read-only rootfs plus a manifest: the Arlinux build system owns the format, so this
 * record only carries what the app must remember about it — where it is, which one is active, and
 * what to check before launching it. The instance's writable HOME is a sibling directory, never the
 * bundle itself, so a broken instance cannot corrupt an installed distribution.
 */
@Serializable
data class LinuxBundle(
    /** Stable id (the instance name, e.g. `debian`). */
    val id: String,
    /** Display name in the UI. */
    val name: String,
    /** Where the rootfs lives: `<filesDir>/linux/<id>/rootfs`. */
    val rootfs: String,
    /** Where this instance's HOME lives: `<filesDir>/linux/<id>/home`. */
    val home: String,
    /** The bundle's own version string (from its manifest), for the UI. */
    val version: String? = null,
    /** Whether this is the bundle a start launches (one active desktop at a time). */
    val active: Boolean = false,
)

/**
 * The installed Linux bundles (设置 → Linux 桌面).
 *
 * Stored as one JSON document in the app's private files dir, like the remote hosts: a handful of
 * rows rewritten only when the user imports or removes one. An unreadable file yields an empty list
 * rather than an exception, so a bad write cannot lock the settings page.
 */
@Singleton
class BundleStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val file = File(context.filesDir, "linux-bundles.json")

    private val _bundles = MutableStateFlow(load())
    val bundles: StateFlow<List<LinuxBundle>> = _bundles.asStateFlow()

    fun current(): List<LinuxBundle> = _bundles.value

    /** The bundle to launch, or null when none is installed. */
    fun active(): LinuxBundle? = _bundles.value.firstOrNull { it.active }
        ?: _bundles.value.firstOrNull()

    /** Adds or replaces a bundle (by [LinuxBundle.id]). */
    fun save(bundle: LinuxBundle) = write(_bundles.value.filterNot { it.id == bundle.id } + bundle)

    /** Marks one bundle active and the rest not. */
    fun setActive(id: String) = write(_bundles.value.map { it.copy(active = it.id == id) })

    /** Removes a bundle record; false when it was not installed. */
    fun remove(id: String): Boolean {
        val current = _bundles.value
        val next = current.filterNot { it.id == id }
        if (next.size == current.size) return false
        write(next)
        return true
    }

    /** The rootfs/home directories of one bundle, created on demand. */
    fun directories(bundle: LinuxBundle): Pair<File, File> =
        File(bundle.rootfs) to File(bundle.home)

    private fun write(bundles: List<LinuxBundle>) {
        runCatching {
            file.writeText(json.encodeToString(ListSerializer(LinuxBundle.serializer()), bundles))
        }.onFailure { android.util.Log.w("BundleStore", "could not save bundles", it) }
        _bundles.value = bundles
    }

    private fun load(): List<LinuxBundle> {
        val serializer = ListSerializer(LinuxBundle.serializer())
        return runCatching {
            if (!file.exists()) return@runCatching emptyList()
            json.decodeFromString(serializer, file.readText())
        }.getOrElse {
            android.util.Log.w("BundleStore", "could not read bundles; starting empty", it)
            emptyList()
        }
    }
}
