package io.github.jackwener.dsh.core.desktop

/**
 * The JNI boundary to the native desktop host (`native/desktop/launcher`).
 *
 * Everything the compositor needs is an Android `Surface`: anlabwc's `anlabwc_run` renders into
 * an `ANativeWindow` the app hands it (docs/ARLINUX.md §二). Kotlin owns the Surface and the
 * lifecycle; this object only carries the calls across, so a missing native library fails as a
 * readable [DesktopException] instead of an `UnsatisfiedLinkError` deep in a frame callback.
 *
 * Every call here is deliberately coarse: a frame is not a JNI call, and input arrives through
 * [deliverInput] rather than one per event.
 */
internal object DesktopNative {
    /** Set by the native library once it is loaded; a load failure is reported once. */
    @Volatile
    private var loaded = false

    /** Loads `libdesktop-jni.so`; throws [DesktopException] when it is not packaged. */
    fun ensure() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            loaded = try {
                System.loadLibrary("desktop-jni")
                true
            } catch (e: Throwable) {
                throw DesktopException(
                    "the Linux desktop native library is not in this build (libdesktop-jni.so)",
                    e,
                )
            }
        }
    }

    /**
     * Starts the compositor on [surface] and returns once it has drawn its first frame.
     *
     * @param surface a valid Android Surface (the activity's, already created).
     * @param width the surface's current width in pixels.
     * @param height the surface's current height in pixels.
     * @param bundleDir the installed bundle's rootfs, already verified by [BundleStore].
     * @return the Wayland display name anlabwc published (`wayland-0`).
     * @throws DesktopException when the compositor cannot start.
     */
    external fun start(surface: android.view.Surface, width: Int, height: Int, bundleDir: String): String

    /** Stops the compositor and releases everything it holds. Safe to call twice. */
    external fun stop()

    /**
     * Forwards one input event to the compositor.
     *
     * [kind] is one of `touch`, `key`, `pointer`, `scroll`, `resize`; the payload is the raw
     * text of that event (coordinates are in surface pixels). Kept as one call so a gesture costs
     * one JNI hop, not one per sample.
     */
    external fun deliverInput(kind: String, payload: String)

    /** Whether a compositor is running (the native side answers; no process check). */
    external fun isRunning(): Boolean

    /**
     * The Wayland socket anlabwc published (e.g. `wayland-0`), or "" when it is not running.
     *
     * The socket lives under the runtime dir passed to [start], so a Linux client inside the bundle
     * needs this name plus `XDG_RUNTIME_DIR` (see [io.github.jackwener.dsh.core.desktop.DesktopSession]).
     */
    external fun waylandSocket(): String

    /**
     * Whether the compositor library is loadable and its embed symbols resolve.
     *
     * Logs one line per finding. Needs no Surface, so it answers P0's first question (does
     * `libanlabwc.so` load at all) before any window exists.
     */
    external fun probe(): Boolean

    /**
     * Draws one frame straight onto [surface] and reports every step to logcat.
     *
     * This is P0's Surface check (docs/ARLINUX.md §二): it walks `ANativeWindow_fromSurface` →
     * `setBuffersGeometry` → `lock` → write → `unlockAndPost` and logs which step failed, so a
     * black window has a named cause instead of no diagnostic. The frame is a gradient, so "nothing
     * is on screen" is distinguishable from "the frame is black".
     */
    external fun selfTest(surface: android.view.Surface)

    /**
     * Captures the current frame as a PNG (ARGB_8888, already encoded).
     *
     * @return the PNG bytes, or null when nothing can be captured.
     */
    external fun captureFrame(): ByteArray?
}
