#include <dlfcn.h>
#include <stdio.h>
#include <string.h>

/* The embed ABI, resolved the same way desktop-jni.cc resolves it. */
typedef int (*run_fn)(void *, int, int, const char *);
typedef void (*stop_fn)(void);
typedef const char *(*socket_fn)(void);

int main(int argc, char **argv) {
  const char *path = argc > 1 ? argv[1] : "libanlabwc.so";
  void *lib = dlopen(path, RTLD_NOW | RTLD_LOCAL);
  if (lib == NULL) {
    printf("FAIL dlopen: %s\n", dlerror());
    return 1;
  }
  printf("ok   dlopen %s\n", path);

  run_fn run = (run_fn) dlsym(lib, "anlabwc_run");
  stop_fn stop = (stop_fn) dlsym(lib, "anlabwc_request_stop");
  socket_fn socket_name = (socket_fn) dlsym(lib, "anlabwc_wayland_socket");
  if (run == NULL || stop == NULL) {
    printf("FAIL symbols: run=%p stop=%p\n", (void *) run, (void *) stop);
    return 1;
  }
  printf("ok   symbols resolved\n");

  /* An ANativeWindow is not needed here: the fake records the runtime_dir it was given, which is
     the part of the contract the shim must get right. */
  int rc = run(NULL, 1080, 2400, "/tmp/run");
  printf("ok   anlabwc_run returned %d\n", rc);

  stop();
  printf("ok   anlabwc_request_stop called\n");
  if (socket_name != NULL) printf("ok   wayland socket: %s\n", socket_name());

  /* The negative case: a missing library must fail, not crash. */
  void *missing = dlopen("libanlabwc-does-not-exist.so", RTLD_NOW);
  if (missing == NULL) printf("ok   missing library fails cleanly\n");
  else { printf("FAIL missing library loaded?\n"); return 1; }

  dlclose(lib);
  return 0;
}
