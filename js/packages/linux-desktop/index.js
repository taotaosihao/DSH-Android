/**
 * The `linux.*` tool namespace (docs/ARLINUX.md P3).
 *
 * These tools are **capability tools**, not dsh tools: the Android app owns them through
 * `CapabilityHub` (Kotlin), because the desktop they act on is an Android Surface in the app's own
 * process. This package exists so the engine's tool catalog, prompts and settings can name the
 * namespace without the app having to special-case it, and so a future in-engine implementation has
 * a home.
 *
 * The half that actually works is on the phone: `linux.desktop.start` needs an Android Surface, so
 * it opens the desktop activity and the rest of the namespace operates on that session.
 */
export const TOOL_NAMESPACE = 'desktop'

/** The tool names this namespace contributes (must match core/capability/tools/DesktopTools.kt). */
export const TOOL_NAMES = Object.freeze([
  'linux.desktop.start',
  'linux.desktop.stop',
  'linux.window.list',
  'linux.input.click',
  'linux.input.type',
  'linux.screen.capture',
  'linux.accessibility.tree',
])

export default { TOOL_NAMESPACE, TOOL_NAMES }
