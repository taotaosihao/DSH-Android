// A stand-in for libanlabwc.so: exports the embed ABI the shim resolves, so the dlopen path
// can be tested without the real compositor.
//
// anlabwc_run writes a marker and returns immediately (a real compositor blocks until it stops), so
// a test can tell "the shim loaded and called it" from "the shim refused".
#include <stdio.h>
#include <string.h>

static char g_state[64] = "idle";

__attribute__((visibility("default"))) int
anlabwc_run(void *window, int width, int height, const char *runtime_dir) {
  (void) window; (void) width; (void) height;
  snprintf(g_state, sizeof(g_state), "ran:%s", runtime_dir ? runtime_dir : "");
  return 0;
}

__attribute__((visibility("default"))) void
anlabwc_request_stop(void) { strcpy(g_state, "stopped"); }

__attribute__((visibility("default"))) int
anlabwc_pointer(float x, float y, int button, int pressed) {
  (void) x; (void) y; (void) button; (void) pressed;
  return 0;
}

__attribute__((visibility("default"))) int
anlabwc_key(int evdev, int pressed) { (void) evdev; (void) pressed; return 0; }

__attribute__((visibility("default"))) const char *
anlabwc_wayland_socket(void) { return "wayland-0"; }

__attribute__((visibility("default"))) const char *
anlabwc_state_for_test(void) { return g_state; }
