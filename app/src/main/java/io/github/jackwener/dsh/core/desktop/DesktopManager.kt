package io.github.jackwener.dsh.core.desktop

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the one Linux desktop session (docs/ARLINUX.md P0/P1).
 *
 * The invariants this class exists to keep:
 *  - **one desktop at a time** — a second `start` replaces the first rather than racing it;
 *  - **the agent survives a desktop crash** — the compositor runs in-process but is torn down on
 *    its own; a failure becomes [DesktopState.Failed], never a process death (ARLINUX §七);
 *  - **a start is verified, not assumed** — the bundle directory must exist and the native library
 *    must load before the UI is told a desktop is running.
 *
 * The Surface arrives from the activity (see `feature/desktop`), so this class never holds an
 * Android `Surface` longer than one start/stop pair.
 */
@Singleton
class DesktopManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bundles: BundleStore,
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow<DesktopState>(DesktopState.Stopped())
    val state: StateFlow<DesktopState> = _state.asStateFlow()

    /** The running desktop, or null. */
    fun session(): DesktopSession? = (_state.value as? DesktopState.Running)?.session

    /**
     * Starts [bundle]'s desktop on [surface].
     *
     * Replaces whatever is running (the old compositor is stopped first) because two compositors
     * would fight over the same input focus — a state the phone cannot recover from.
     *
     * @throws DesktopException when the bundle is not installed or the compositor cannot start.
     */
    suspend fun start(
        surface: android.view.Surface,
        width: Int,
        height: Int,
        bundle: LinuxBundle = bundles.active() ?: throw DesktopException("no Linux bundle is installed"),
    ): DesktopSession = mutex.withLock {
        val rootfs = File(bundle.rootfs)
        if (!rootfs.isDirectory) {
            throw DesktopException("the bundle " + bundle.name + " is not installed on this device")
        }
        // A desktop replaces the previous one: one compositor, one input focus.
        runCatching { DesktopNative.stop() }
        DesktopNative.ensure()
        _state.value = DesktopState.Starting(bundle.id)
        withContext(Dispatchers.IO) {
            val wayland = DesktopNative.start(surface, width, height, rootfs.absolutePath)
            val session = DesktopSession(
                bundleId = bundle.id,
                waylandDisplay = wayland,
                xDisplay = ":0",
                width = width,
                height = height,
                running = true,
            )
            _state.value = DesktopState.Running(session)
            session
        }
    }

    /** Stops the desktop, keeping [DesktopState.Stopped]'s detail for the UI. */
    fun stop() {
        runCatching { DesktopNative.stop() }
        _state.value = DesktopState.Stopped()
    }

    /**
     * The surface changed (rotation, window resize, activity resume): tell the compositor and
     * remember the new size so the next start uses it.
     */
    fun resize(width: Int, height: Int) {
        val running = session() ?: return
        runCatching { DesktopNative.deliverInput("resize", width.toString() + "x" + height) }
        _state.value = DesktopState.Running(running.copy(width = width, height = height))
    }

    /** One input event from the activity (touch/key/pointer/scroll), forwarded as-is. */
    fun input(kind: String, payload: String) {
        if (session() == null) return
        runCatching { DesktopNative.deliverInput(kind, payload) }
    }

    /** The current frame as PNG bytes, or null when nothing can be captured. */
    fun capture(): ByteArray? = runCatching { DesktopNative.captureFrame() }.getOrNull()

    /** Records a failed start (the compositor threw): the UI shows [DesktopState.Failed]. */
    fun fail(message: String) {
        _state.value = DesktopState.Failed(message)
    }
}
