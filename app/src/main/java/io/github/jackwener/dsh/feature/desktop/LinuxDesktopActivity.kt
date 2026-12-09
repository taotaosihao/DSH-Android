package io.github.jackwener.dsh.feature.desktop

import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.core.desktop.DesktopManager
import io.github.jackwener.dsh.core.desktop.DesktopNative
import io.github.jackwener.dsh.core.desktop.DesktopState
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The Linux desktop's window: an `anlabwc` compositor drawn into a `SurfaceView`.
 *
 * This activity owns the Surface and nothing else (docs/ARLINUX.md §二: "anlabwc 公开了
 * include/anlabwc-embed.h，可通过 anlabwc_run 在 Android Activity 的 ANativeWindow 上运行嵌入式
 * 合成器"). Kotlin handles the Android lifecycle — surface created/destroyed, rotation, pause —
 * and [DesktopManager] handles the compositor; the two meet only at [SurfaceHolder.getSurface].
 *
 * The compositor runs in the app's own process: a crash is [DesktopState.Failed], never a dead
 * conversation (ARLINUX §七).
 */
@AndroidEntryPoint
class LinuxDesktopActivity : ComponentActivity() {
    @Inject lateinit var desktop: DesktopManager
    @Inject lateinit var bundles: io.github.jackwener.dsh.core.desktop.BundleStore

    private lateinit var surfaceView: SurfaceView
    private var callback: SurfaceHolder.Callback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // P0 check 1, before any window: is the compositor library there and complete?
        // ensure() first: an external fun is a direct JNI binding, so calling one without
        // System.loadLibrary fails with UnsatisfiedLinkError instead of a readable message.
        runCatching {
            DesktopNative.ensure()
            val ok = DesktopNative.probe()
            android.util.Log.i("LinuxDesktop", "compositor probe: " + if (ok) "OK" else "INCOMPLETE")
        }.onFailure { android.util.Log.w("LinuxDesktop", "compositor probe failed", it) }

        surfaceView = SurfaceView(this)
        setContentView(FrameLayout(this).apply { addView(surfaceView, FrameLayout.LayoutParams(-1, -1)) })

        callback = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                // The compositor owns this Surface: creating an EGL window surface and locking the
                // buffer queue for a self-test at the same time makes one of them fail, so the
                // self-test runs only as a diagnostic when the compositor cannot start.
                // A Surface is required: the compositor cannot start without one, so a start attempt
                // before this point fails with a readable message rather than a native crash.
                lifecycleScope.launch {
                    runCatching {
                        val bundle = bundles.active() ?: debugBundle()
                        desktop.start(holder.surface, surfaceView.width, surfaceView.height, bundle)
                    }.onFailure {
                        // Diagnostic only: the Surface can take pixels (each step is logged).
                        runCatching {
                            DesktopNative.ensure()
                            DesktopNative.selfTest(holder.surface)
                        }.onFailure { android.util.Log.w("LinuxDesktop", "surface self-test failed", it) }
                        android.util.Log.w("LinuxDesktop", "compositor start failed", it)
                        desktop.fail(it.message ?: it.javaClass.simpleName)
                    }
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                // Rotation and window resize: the compositor is told, the session remembers.
                desktop.resize(width, height)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                // Leaving the screen stops the desktop: keeping a compositor alive without a Surface
                // would leave it drawing to nothing (and holding its memory).
                desktop.stop()
            }
        }
        // P0 input path: Android touch → anlabwc_pointer, in surface pixels (the view is 1:1).
        // pressed < 0 selects motion; button 1 is the left button.
        surfaceView.setOnTouchListener { _, event ->
            val x = event.x.toInt()
            val y = event.y.toInt()
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> desktop.input("pointer", "$x,$y,1,1")
                android.view.MotionEvent.ACTION_MOVE -> desktop.input("pointer", "$x,$y,0,-1")
                android.view.MotionEvent.ACTION_UP -> desktop.input("pointer", "$x,$y,1,0")
                android.view.MotionEvent.ACTION_CANCEL -> desktop.input("pointer", "$x,$y,1,0")
            }
            true
        }
        surfaceView.holder.addCallback(callback)
    }

    /**
     * A runtime directory for starting the compositor with no installed distribution.
     *
     * P0 only needs the compositor to run on a Surface: anlabwc uses the directory it is given as
     * XDG_RUNTIME_DIR and HOME, creating its cache and fonts trees inside it. Linux applications
     * need a real bundle; the compositor does not.
     */
    private fun debugBundle(): io.github.jackwener.dsh.core.desktop.LinuxBundle {
        val dir = java.io.File(filesDir, "linux-p0").apply { mkdirs() }
        return io.github.jackwener.dsh.core.desktop.LinuxBundle(
            id = "p0", name = "P0 runtime", rootfs = dir.absolutePath, home = dir.absolutePath,
        )
    }

    override fun onDestroy() {
        callback?.let { surfaceView.holder.removeCallback(it) }
        super.onDestroy()
    }
}
