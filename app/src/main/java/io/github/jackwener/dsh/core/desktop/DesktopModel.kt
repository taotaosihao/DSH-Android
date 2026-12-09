package io.github.jackwener.dsh.core.desktop

/**
 * One Linux desktop session: the state of the Arlinux runtime the phone is showing.
 *
 * A desktop is a **single-activity** resource (docs/ARLINUX.md P4: "一次只允许一个活动的图形会话"),
 * so [DesktopManager] holds at most one of these. The DSH agent keeps running while the desktop is
 * up — the two have separate lifecycles, which is why a desktop crash never takes the conversation
 * with it (ARLINUX §七).
 */
data class DesktopSession(
    /** Which installed bundle is running (an Arlinux rootfs id). */
    val bundleId: String,
    /** The Wayland display name anlabwc published, e.g. `wayland-0`. */
    val waylandDisplay: String,
    /** The X11 display XWayland published, e.g. `:0`. */
    val xDisplay: String,
    /** The size the compositor was started with (it changes on rotation). */
    val width: Int,
    val height: Int,
    /** Whether the compositor's process is still alive. */
    val running: Boolean,
) {
    /** The environment a Linux client needs to find the compositor (Arlinux RUNTIME-PROTOCOL). */
    fun environment(home: String): Map<String, String> = mapOf(
        "HOME" to home,
        "XDG_RUNTIME_DIR" to home + "/run",
        "WAYLAND_DISPLAY" to waylandDisplay,
        "DISPLAY" to xDisplay,
    )
}

/** Why a desktop could not be started or used. */
class DesktopException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** What the desktop is doing right now (the UI renders this). */
sealed interface DesktopState {
    /** Nothing is running; [detail] says why the last attempt ended, when it did. */
    data class Stopped(val detail: String? = null) : DesktopState
    /** The runtime is starting (bundle check, compositor launch, first frame). */
    data class Starting(val bundleId: String) : DesktopState
    /** A desktop is up and [session] describes it. */
    data class Running(val session: DesktopSession) : DesktopState
    /** The last start or run failed; [message] is shown as-is. */
    data class Failed(val message: String) : DesktopState
}
