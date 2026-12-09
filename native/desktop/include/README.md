# native/desktop/include

anlabwc's public headers land here (P0: `anlabwc-embed.h` and what it includes), copied from a
pinned anlabwc commit. The build script adds this directory to the include path, so the shim
compiles against the same declarations the Android host will link.
