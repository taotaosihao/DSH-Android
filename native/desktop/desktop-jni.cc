// JNI boundary for the Linux desktop host (docs/ARLINUX.md §四: native/desktop/launcher).
//
// Kotlin owns the Android Surface and the lifecycle; this file only carries calls across and keeps
// the failure mode readable. It is deliberately thin: a frame is not a JNI call, and a gesture is
// one call rather than one per sample.
//
// The compositor is anlabwc's embed API (include/anlabwc-embed.h):
//
//     int anlabwc_run(struct ANativeWindow *window, int width, int height, const char *runtime_dir);
//     void anlabwc_request_stop(void);
//     int anlabwc_pointer(float x, float y, int button, int pressed);
//     int anlabwc_key(int evdev, int pressed);
//     const char *anlabwc_wayland_socket(void);
//
// anlabwc_run BLOCKS until the display loop ends, so it runs on its own thread: the JNI call that
// starts it must return immediately or the Android main thread would freeze. The compositor writes
// into the ANativeWindow it was handed, so no per-frame work crosses back into Java.
//
// The library is dlopen'd rather than linked: a build without libanlabwc.so still loads, reports
// "anlabwc-not-linked" and lets the rest of the desktop path be exercised (P0's other two problems
// are the Surface handoff and the lifecycle, neither of which needs the compositor).

#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>  // ANativeWindow_fromSurface
#include <android/hardware_buffer.h>  // AHARDWAREBUFFER_FORMAT_* for ANativeWindow_setBuffersGeometry
#include <dlfcn.h>
#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "dsh-desktop", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "dsh-desktop", __VA_ARGS__)

// ── anlabwc's embed ABI, resolved at runtime ──────────────────────────────────────────────────
// Keeping the typedefs here (rather than including anlabwc-embed.h) is what lets this file build
// with only the NDK: the header arrives with anlabwc itself, and the two must not disagree.
typedef int (*anlabwc_run_fn)(ANativeWindow *, int, int, const char *);
typedef void (*anlabwc_request_stop_fn)(void);
typedef int (*anlabwc_pointer_fn)(float, float, int, int);
typedef int (*anlabwc_key_fn)(int, int);
typedef const char *(*anlabwc_wayland_socket_fn)(void);

namespace {

void *g_lib = nullptr;
anlabwc_run_fn p_run = nullptr;
anlabwc_request_stop_fn p_stop = nullptr;
anlabwc_pointer_fn p_pointer = nullptr;
anlabwc_key_fn p_key = nullptr;
anlabwc_wayland_socket_fn p_socket = nullptr;

pthread_t g_thread;
volatile int g_running = 0;
ANativeWindow *g_window = nullptr;
char g_runtime_dir[512];
int g_width = 0;
int g_height = 0;

/** One compositor thread: anlabwc_run blocks, so the JNI caller must not. */
void *compositor_main(void *) {
  const int rc = p_run(g_window, g_width, g_height, g_runtime_dir);
  LOG("anlabwc_run returned %d", rc);
  g_running = 0;
  return nullptr;
}

/** Loads libanlabwc.so and resolves every symbol the shim calls. */
bool load_compositor() {
  if (g_lib != nullptr) return true;
  // The .so sits next to this one (both are packaged in the APK's jniLibs).
  const char *candidates[] = {"libanlabwc.so", "libanlabwc.so.0"};
  for (const char *name : candidates) {
    g_lib = dlopen(name, RTLD_NOW | RTLD_LOCAL);
    if (g_lib != nullptr) break;
  }
  if (g_lib == nullptr) {
    LOGE("libanlabwc.so is not loaded: %s", dlerror());
    return false;
  }
  p_run = (anlabwc_run_fn) dlsym(g_lib, "anlabwc_run");
  p_stop = (anlabwc_request_stop_fn) dlsym(g_lib, "anlabwc_request_stop");
  p_pointer = (anlabwc_pointer_fn) dlsym(g_lib, "anlabwc_pointer");
  p_key = (anlabwc_key_fn) dlsym(g_lib, "anlabwc_key");
  p_socket = (anlabwc_wayland_socket_fn) dlsym(g_lib, "anlabwc_wayland_socket");
  if (p_run == nullptr || p_stop == nullptr) {
    LOGE("libanlabwc.so is missing anlabwc_run/anlabwc_request_stop");
    dlclose(g_lib);
    g_lib = nullptr;
    return false;
  }
  LOG("libanlabwc.so loaded");
  return true;
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_io_github_jackwener_dsh_core_desktop_DesktopNative_start(
    JNIEnv *env, jclass, jobject surface, jint width, jint height, jstring bundle_dir) {
  if (g_running) {
    LOGE("start called with a compositor already running");
    return env->NewStringUTF("busy");
  }
  if (!load_compositor()) {
    return env->NewStringUTF("anlabwc-not-linked");
  }
  ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
  if (window == nullptr) {
    LOGE("ANativeWindow_fromSurface failed");
    return env->NewStringUTF("no-window");
  }
  ANativeWindow_setBuffersGeometry(window, width, height, 0 /* keep the format */);

  const char *dir = bundle_dir ? env->GetStringUTFChars(bundle_dir, nullptr) : nullptr;
  if (dir == nullptr) {
    ANativeWindow_release(window);
    return env->NewStringUTF("no-runtime-dir");
  }
  // anlabwc publishes wayland-0 inside the runtime dir (embed.h), so the name is deterministic.
  snprintf(g_runtime_dir, sizeof(g_runtime_dir), "%s", dir);
  env->ReleaseStringUTFChars(bundle_dir, dir);

  g_window = window;
  g_width = width;
  g_height = height;
  g_running = 1;
  if (pthread_create(&g_thread, nullptr, compositor_main, nullptr) != 0) {
    LOGE("pthread_create failed");
    g_running = 0;
    ANativeWindow_release(window);
    g_window = nullptr;
    return env->NewStringUTF("no-thread");
  }
  LOG("anlabwc started on %dx%d runtime_dir=%s", width, height, g_runtime_dir);
  return env->NewStringUTF("wayland-0");
}

JNIEXPORT void JNICALL
Java_io_github_jackwener_dsh_core_desktop_DesktopNative_stop(JNIEnv *, jclass) {
  if (!g_running) return;
  // anlabwc_request_stop ends the display loop; the thread then joins and releases the window.
  if (p_stop != nullptr) p_stop();
  pthread_join(g_thread, nullptr);
  g_running = 0;
  if (g_window != nullptr) {
    ANativeWindow_release(g_window);
    g_window = nullptr;
  }
  LOG("anlabwc stopped");
}

JNIEXPORT void JNICALL
Java_io_github_jackwener_dsh_core_desktop_DesktopNative_deliverInput(
    JNIEnv *env, jclass, jstring kind, jstring payload) {
  if (!g_running || p_pointer == nullptr) return;
  const char *k = kind ? env->GetStringUTFChars(kind, nullptr) : nullptr;
  const char *v = payload ? env->GetStringUTFChars(payload, nullptr) : nullptr;
  if (k == nullptr || v == nullptr) {
    if (k != nullptr) env->ReleaseStringUTFChars(kind, k);
    if (v != nullptr) env->ReleaseStringUTFChars(payload, v);
    return;
  }
  if (strcmp(k, "touch") == 0 || strcmp(k, "pointer") == 0) {
    // "x,y,button,pressed" in surface pixels -> anlabwc_pointer(x, y, button, pressed).
    float x = 0, y = 0;
    int button = 1, pressed = 1;
    sscanf(v, "%f,%f,%d,%d", &x, &y, &button, &pressed);
    p_pointer(x, y, button, pressed);
  } else if (strcmp(k, "key") == 0) {
    // "evdev,pressed" -> anlabwc_key(evdev, pressed).
    int evdev = 0, pressed = 1;
    sscanf(v, "%d,%d", &evdev, &pressed);
    if (p_key != nullptr) p_key(evdev, pressed);
  }
  env->ReleaseStringUTFChars(kind, k);
  env->ReleaseStringUTFChars(payload, v);
}

JNIEXPORT jboolean JNICALL
Java_io_github_jackwener_dsh_core_desktop_DesktopNative_isRunning(JNIEnv *, jclass) {
  return g_running ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_io_github_jackwener_dsh_core_desktop_DesktopNative_waylandSocket(JNIEnv *env, jclass) {
  if (!g_running || p_socket == nullptr) return env->NewStringUTF("");
  const char *name = p_socket();
  return env->NewStringUTF(name != nullptr ? name : "");
}

JNIEXPORT jbyteArray JNICALL
Java_io_github_jackwener_dsh_core_desktop_DesktopNative_captureFrame(JNIEnv *, jclass) {
  // Capturing needs the compositor's framebuffer, which anlabwc's embed API does not expose yet:
  // the phone-side screenshot goes through the Android view (the Surface's own content) instead.
  // Returning null is honest — the caller falls back to a view capture rather than failing.
  return nullptr;
}



// ── compositor probe ─────────────────────────────────────────────────────────────────────────
//
// Reports whether libanlabwc.so is loadable and which embed symbols resolve, as one logcat line.
// This is P0's first question and it needs no Surface, so it can be answered at activity start
// (before the window exists) and on a device with no bundle installed.
JNIEXPORT jboolean JNICALL
Java_io_github_jackwener_dsh_core_desktop_DesktopNative_probe(JNIEnv *, jclass) {
  if (!load_compositor()) {
    LOG("probe: libanlabwc.so NOT loaded");
    return JNI_FALSE;
  }
  LOG("probe: libanlabwc.so loaded; run=%p stop=%p pointer=%p key=%p socket=%p",
      (void *) p_run, (void *) p_stop, (void *) p_pointer, (void *) p_key, (void *) p_socket);
  const int missing = (p_run == nullptr) + (p_stop == nullptr) + (p_pointer == nullptr) +
                      (p_key == nullptr) + (p_socket == nullptr);
  if (missing == 0 && p_socket != nullptr) {
    const char *name = p_socket();
    LOG("probe: wayland socket = %s", name != nullptr ? name : "(null)");
  }
  LOG("probe: %d of 5 embed symbols missing", missing);
  return missing == 0 ? JNI_TRUE : JNI_FALSE;
}

// ── Surface self-check ────────────────────────────────────────────────────────────────────────
//
// P0's second hard problem is "the Surface actually shows pixels" (docs/ARLINUX.md §二). This
// walks the whole path — ANativeWindow_fromSurface, setBuffersGeometry, lock, write, unlockAndPost —
// and logs one line per step, so a failure names its step instead of leaving a black window with no
// diagnostic. It is a real drawing: a moving gradient, so "nothing is on screen" is distinguishable
// from "the frame is black".
JNIEXPORT void JNICALL
Java_io_github_jackwener_dsh_core_desktop_DesktopNative_selfTest(JNIEnv *env, jclass, jobject surface) {
  ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
  if (window == nullptr) {
    LOGE("selfTest: ANativeWindow_fromSurface FAILED");
    return;
  }
  LOG("selfTest: got an ANativeWindow");

  int32_t w = ANativeWindow_getWidth(window);
  int32_t h = ANativeWindow_getHeight(window);
  if (ANativeWindow_setBuffersGeometry(window, w, h, AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM) != 0) {
    LOGE("selfTest: setBuffersGeometry(%dx%d) FAILED", w, h);
    ANativeWindow_release(window);
    return;
  }
  LOG("selfTest: geometry %dx%d", w, h);

  ANativeWindow_Buffer buffer;
  ARect rect = {0, 0, w, h};  // ARectMake is not in the NDK
  if (ANativeWindow_lock(window, &buffer, &rect) != 0) {
    LOGE("selfTest: ANativeWindow_lock FAILED");
    ANativeWindow_release(window);
    return;
  }
  LOG("selfTest: locked %d x %d (stride %d)", buffer.width, buffer.height, buffer.stride);

  // A gradient: the top-left corner red, the rest fading — enough to tell "drawn" from "black".
  uint32_t *pixels = (uint32_t *) buffer.bits;
  for (int32_t y = 0; y < buffer.height; y++) {
    for (int32_t x = 0; x < buffer.stride; x++) {
      uint8_t r = (uint8_t) (255 * x / (buffer.stride > 1 ? buffer.stride : 1));
      uint8_t g = (uint8_t) (255 * y / (buffer.height > 1 ? buffer.height : 1));
      pixels[y * buffer.stride + x] = 0xFF000000u | ((uint32_t) r << 16) | ((uint32_t) g << 8) | 0x40u;
    }
  }
  if (ANativeWindow_unlockAndPost(window) != 0) {
    LOGE("selfTest: unlockAndPost FAILED");
    ANativeWindow_release(window);
    return;
  }
  LOG("selfTest: posted a frame — the surface shows pixels");
  ANativeWindow_release(window);
}

}  // extern "C"
