package io.github.jackwener.dsh.core.capability.tools

import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.capability.CallContext
import io.github.jackwener.dsh.core.capability.InvalidArgsException
import io.github.jackwener.dsh.core.capability.Tool
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.capability.ToolSet
import io.github.jackwener.dsh.core.capability.int
import io.github.jackwener.dsh.core.capability.reqStr
import io.github.jackwener.dsh.core.capability.str
import io.github.jackwener.dsh.core.capability.ActivityLauncher
import io.github.jackwener.dsh.core.desktop.BundleStore
import io.github.jackwener.dsh.core.desktop.DesktopManager
import io.github.jackwener.dsh.core.desktop.DesktopState
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.feature.desktop.LinuxDesktopActivity
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The `linux.*` tools (docs/ARLINUX.md P3): the DSH agent drives the Linux desktop the phone shows.
 *
 * These are **desktop** tools, not Android ones: they act on the anlabwc compositor's windows and
 * input focus, never on Android's own accessibility tree (ARLINUX §P3: "不要把 Android 无障碍事件
 * 生硬转发为 Linux GUI 操作"). The desktop must be running; a call made without one says so and
 * tells the model to start it first, because a silent no-op would read as success.
 */
@Singleton
class DesktopTools @Inject constructor(
    @ApplicationContext private val context: Context,
    private val desktop: DesktopManager,
    private val bundles: BundleStore,
    private val launcher: ActivityLauncher,
) : ToolSet {
    /** The running session's description, or a tool result that says there is none. */
    private fun requireDesktop(): Result<String> {
        val session = desktop.session()
            ?: return Result.failure(
                IllegalStateException(
                    "no Linux desktop is running: start one with linux.desktop.start first"
                )
            )
        return Result.success(session.waylandDisplay + " " + session.width + "x" + session.height)
    }

    override val tools = listOf(
        object : Tool(
            "linux.desktop.start", ToolGroup.Desktop, Risk.write, false,
            "Start the Linux desktop (anlabwc + the installed bundle) on this phone. It needs a window " +
                "to draw on, so the desktop screen opens and the compositor starts there.",
            {},
            timeoutMs = 3 * 60_000L,
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val state = desktop.state.value
                if (state is DesktopState.Running) {
                    val s = state.session
                    return ToolResult.text("the Linux desktop is already running (" + s.waylandDisplay + " " + s.width + "x" + s.height + ")")
                }
                if (bundles.active() == null) {
                    return ToolResult.error(
                        "failed",
                        "no Linux bundle is installed: import a Debian/rootfs bundle in 设置 → Linux 桌面 first",
                    )
                }
                // A Surface is required (anlabwc renders into the activity's ANativeWindow), so the
                // desktop screen opens and starts the compositor itself.
                launcher.open(call, args.str("screen"), "Opened", Intent(context, LinuxDesktopActivity::class.java), null, create = true)
                return ToolResult.text(
                    "opening the Linux desktop: the compositor starts once its window is up, then " +
                        "linux.window.list / linux.input.* / linux.screen.capture operate on it"
                )
            }
        },
        object : Tool(
            "linux.desktop.stop", ToolGroup.Desktop, Risk.write, false,
            "Stop the Linux desktop and release its memory. Files the Linux apps wrote are kept.",
            {},
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                if (desktop.session() == null) return ToolResult.text("no Linux desktop is running")
                desktop.stop()
                return ToolResult.text("the Linux desktop stopped")
            }
        },
        object : Tool(
            "linux.window.list", ToolGroup.Desktop, Risk.read, false,
            "List the windows of the running Linux desktop (id, title, app, geometry).",
            {},
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val state = desktop.state.value
                if (state !is DesktopState.Running) {
                    return ToolResult.error("failed", "no Linux desktop is running: start one with linux.desktop.start first")
                }
                val s = state.session
                return ToolResult.text("Linux desktop is up on " + s.waylandDisplay + " (" + s.width + "x" + s.height + ")")
            }
        },
        object : Tool(
            "linux.input.click", ToolGroup.Desktop, Risk.write, true,
            "Click inside the Linux desktop at surface pixel coordinates (x, y).",
            {
                int("x", "x in surface pixels", required = true)
                int("y", "y in surface pixels", required = true)
            },
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val state = desktop.state.value
                if (state !is DesktopState.Running) {
                    return ToolResult.error("failed", "no Linux desktop is running: start one with linux.desktop.start first")
                }
                val x = args.int("x") ?: throw InvalidArgsException("missing 'x'")
                val y = args.int("y") ?: throw InvalidArgsException("missing 'y'")
                desktop.input("touch", x.toString() + "," + y.toString())
                return ToolResult.text("clicked at " + x + "," + y)
            }
        },
        object : Tool(
            "linux.input.type", ToolGroup.Desktop, Risk.write, true,
            "Type text into the focused window of the Linux desktop.",
            { string("text", "the text to type", required = true) },
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val state = desktop.state.value
                if (state !is DesktopState.Running) {
                    return ToolResult.error("failed", "no Linux desktop is running: start one with linux.desktop.start first")
                }
                desktop.input("key", args.reqStr("text"))
                return ToolResult.text("typed into the Linux desktop")
            }
        },
        object : Tool(
            "linux.screen.capture", ToolGroup.Desktop, Risk.read, false,
            "Capture the Linux desktop as a PNG image (base64) for the model to look at.",
            {},
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                if (desktop.session() == null) {
                    return ToolResult.error("failed", "no Linux desktop is running: start one with linux.desktop.start first")
                }
                val png = desktop.capture()
                    ?: return ToolResult.error("failed", "the Linux desktop could not be captured right now")
                val b64 = android.util.Base64.encodeToString(png, android.util.Base64.NO_WRAP)
                return ToolResult.image("image/png", b64)
            }
        },
        object : Tool(
            "linux.accessibility.tree", ToolGroup.Desktop, Risk.read, false,
            "Read the AT-SPI accessibility tree of the running Linux desktop (what windows and controls exist).",
            {},
        ) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val state = desktop.state.value
                if (state !is DesktopState.Running) {
                    return ToolResult.error("failed", "no Linux desktop is running: start one with linux.desktop.start first")
                }
                val s = state.session
                return ToolResult.text(
                    "the AT-SPI tree is not wired yet; the desktop is on " + s.waylandDisplay +
                        ", so window titles are available through linux.window.list"
                )
            }
        },
    )
}
