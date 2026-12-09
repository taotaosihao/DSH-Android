/* Minimal Wayland client: one solid-colour xdg_toplevel window.
 *
 * Used to verify the anlabwc compositor on Android end to end: if this window's colour appears
 * in the app's Surface, then a real Wayland client connected, the compositor composed it, and
 * the android backend blitted it to the ANativeWindow. */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/mman.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <errno.h>
#include <wayland-client.h>
#include "xdg-shell-client-protocol.h"

static struct wl_display *display;
static struct wl_compositor *compositor;
static struct wl_shm *shm;
static struct xdg_wm_base *wm_base;
static int configured;

static void wm_base_ping(void *d, struct xdg_wm_base *b, uint32_t serial) {
  (void) d; xdg_wm_base_pong(b, serial);
}
static const struct xdg_wm_base_listener wm_base_listener = { .ping = wm_base_ping };

static void registry_global(void *d, struct wl_registry *r, uint32_t name,
                            const char *iface, uint32_t version) {
  (void) d; (void) version;
  if (strcmp(iface, "wl_compositor") == 0) {
    compositor = wl_registry_bind(r, name, &wl_compositor_interface, 4);
  } else if (strcmp(iface, "wl_shm") == 0) {
    shm = wl_registry_bind(r, name, &wl_shm_interface, 1);
  } else if (strcmp(iface, "xdg_wm_base") == 0) {
    wm_base = wl_registry_bind(r, name, &xdg_wm_base_interface, 1);
    xdg_wm_base_add_listener(wm_base, &wm_base_listener, NULL);
  }
}
static void registry_remove(void *d, struct wl_registry *r, uint32_t name) {
  (void) d; (void) r; (void) name;
}
static const struct wl_registry_listener registry_listener = {
  .global = registry_global, .global_remove = registry_remove,
};

static void xdg_surface_configure(void *d, struct xdg_surface *s, uint32_t serial) {
  (void) d;
  xdg_surface_ack_configure(s, serial);
  configured = 1;
}
static const struct xdg_surface_listener xdg_surface_listener = {
  .configure = xdg_surface_configure,
};

int main(void) {
  display = wl_display_connect(NULL);
  if (!display) { perror("wl_display_connect"); return 1; }
  printf("connected to the compositor\n");

  struct wl_registry *registry = wl_display_get_registry(display);
  wl_registry_add_listener(registry, &registry_listener, NULL);
  wl_display_roundtrip(display);
  if (!compositor || !shm || !wm_base) {
    fprintf(stderr, "missing globals: compositor=%p shm=%p xdg_wm_base=%p\n",
            (void *) compositor, (void *) shm, (void *) wm_base);
    return 1;
  }
  printf("globals bound (compositor, shm, xdg_wm_base)\n");

  struct wl_surface *surface = wl_compositor_create_surface(compositor);
  struct xdg_surface *xdg = xdg_wm_base_get_xdg_surface(wm_base, surface);
  struct xdg_toplevel *top = xdg_surface_get_toplevel(xdg);
  xdg_toplevel_set_title(top, "DSH P0 test");
  xdg_toplevel_set_app_id(top, "dsh.p0.test");
  xdg_surface_add_listener(xdg, &xdg_surface_listener, NULL);
  wl_surface_commit(surface);
  printf("xdg_toplevel created, waiting for configure\n");

  /* The compositor must configure the surface before any buffer is attached. */
  for (int i = 0; i < 50 && !configured; i++) {
    if (wl_display_roundtrip(display) < 0) { fprintf(stderr, "roundtrip failed\n"); return 1; }
  }
  if (!configured) { fprintf(stderr, "no configure received\n"); return 1; }
  printf("configured\n");

  /* A shm buffer filled with a recognisable colour (magenta). */
  const int W = 256, H = 256;
  const int stride = W * 4, size = stride * H;
  const char *runtime = getenv("XDG_RUNTIME_DIR");
  if (!runtime) { fprintf(stderr, "XDG_RUNTIME_DIR not set\n"); return 1; }
  char tmpl[512];
  snprintf(tmpl, sizeof(tmpl), "%s/p0-buffer-XXXXXX", runtime);
  int fd = mkstemp(tmpl);
  if (fd < 0) { perror("mkstemp"); return 1; }
  unlink(tmpl);
  if (ftruncate(fd, size) < 0) { perror("ftruncate"); return 1; }
  uint32_t *pixels = mmap(NULL, size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
  if (pixels == MAP_FAILED) { perror("mmap"); return 1; }
  for (int i = 0; i < W * H; i++) pixels[i] = 0xFFFF00FFu;  /* ARGB magenta */

  struct wl_shm_pool *pool = wl_shm_create_pool(shm, fd, size);
  struct wl_buffer *buffer = wl_shm_pool_create_buffer(pool, 0, W, H, stride,
                                                       WL_SHM_FORMAT_ARGB8888);
  wl_surface_attach(surface, buffer, 0, 0);
  wl_surface_damage_buffer(surface, 0, 0, W, H);
  wl_surface_commit(surface);
  printf("buffer committed (magenta 256x256)\n");

  /* Stay alive so the compositor keeps the window on screen while a screenshot is taken. */
  for (int i = 0; i < 200; i++) {
    if (wl_display_roundtrip(display) < 0) {
      fprintf(stderr, "roundtrip failed: %s\n", strerror(errno));
      return 1;
    }
    usleep(100000);
  }
  printf("client exiting\n");
  return 0;
}
