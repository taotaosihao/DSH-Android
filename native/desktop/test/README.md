# native/desktop/test

Host-buildable checks for the desktop JNI shim. They need only a C compiler — no device, no
emulator, no NDK — because what they verify is the shim's own logic, not Android.

## `dlopen-contract.c`

Proves the shim's load path: `dlopen` succeeds, the five embed symbols resolve,
`anlabwc_run` can be called, and a **missing** library fails cleanly instead of crashing.

```bash
# a stand-in for the compositor (any host cc will do)
cc -shared -fPIC -O2 fake-anlabwc.c -o libanlabwc-test.so
cc dlopen-contract.c -o dlopen-test -ldl
./dlopen-test /tmp/libanlabwc-test.so
```

Expected: six `ok` lines, exit 0.

## What is *not* covered here

The Surface path (`ANativeWindow_fromSurface` → `setBuffersGeometry` → `lock` → write →
`unlockAndPost`) needs a real Android `Surface`. It is checked on-device by
`DesktopNative.selfTest`, which logs one line per step (docs/DESKTOP-BUILD.md).
