# P0 原生构建进度（libanlabwc.so / libdesktop-jni.so）

> **验证结果见 [DESKTOP-P0-VERIFY.md](DESKTOP-P0-VERIFY.md)**：P0 三个硬问题已在 instabox Android 上全部实测通过。

更新时间：2026-11-17 · 构建机：instabox `android`（Debian 13, 4 核, NDK r29）

## 已完成

| 组件 | 产物 | 验证 |
| --- | --- | --- |
| `libdesktop-jni.so` | `arm64-v8a` 12968 B | ✅ AArch64、16K 对齐、Android ident note、无 PT_INTERP；7 个 JNI 符号（含 selfTest） |
| libffi | `libffi.a` + `.pc` | ✅ 交叉编译（autotools + NDK） |
| expat | `expat.pc` | ✅ CMake + NDK toolchain |
| wayland | 6 个 `.pc`（server/client/egl/cursor/scanner） | ✅ meson cross；host `wayland-scanner` 已装到 `/usr/local/bin` |
| pixman | `pixman-1.pc` | ✅ meson cross |
| libdrm | `libdrm.pc` | ✅ meson cross |
| libxml2 | `libxml-2.0.pc` | ✅ meson cross |
| xkbcommon | `xkbcommon.pc` | ✅ meson cross（需要 bison） |
| **wlroots** | `wlroots-0.20.pc` | ✅ **Android 后端已启用**（`backend/meson.build` 检测到 `android/native_window.h`） |
| wayland-protocols | `wayland-protocols.pc` | ✅ meson（装到 `share/pkgconfig`） |
| zlib / libpng | `zlib.pc` / `libpng.pc` | ✅ CMake + NDK toolchain |
| **glib** | `glib-2.0.pc` 等 10 个 `.pc` | ✅ meson cross（2.91.0）—— 最难的一关，见下方"踩过的坑" |
| freetype | `freetype2.pc` | ✅ meson cross |
| fontconfig | `fontconfig.pc` | ✅ meson cross（需要 host gperf） |
| cairo | `cairo.pc` 等 10 个 `.pc` | ✅ meson cross（1.18.7，image + ft/fc 后端） |
| fribidi | `fribidi.pc` | ✅ meson cross |

## 踩过的坑（glib 那关的教训）

**`[host_machine] system` 必须是 `android`，不能是 `linux`。**

glib 在交叉编译时用 `meson.can_run_host_binaries()` 决定是否运行测试程序。
`system = 'linux'` 会让 meson 认为 host 与 build 同为 linux x86_64 → 返回 `true` →
glib 真的去**运行** Android 二进制（返回码 999）→ 所有 `cc.run()` 失败 →
gnulib 得出"frexpl() 缺失且无法修复"→ 报错。

症状很有误导性：`Checking if "C99 vsnprintf" runs: DID NOT COMPILE`（不是 "NO"），
且 glib 的 `get_external_property` 分支根本没走到。

**另一个关键点**：glib 的 `meson.build:1422` 在无法运行时读
`meson.get_external_property('have_c99_vsnprintf')`。这是官方的交叉编译钩子，
可以在 cross 文件的 `[properties]` 里钉死，但**只有当 host_machine 正确识别为交叉时才有用**。

## 关键经验

1. **meson `[binaries]` 不接受带空格的命令**：`--sysroot` 必须写进 wrapper 脚本，路径不能含空格。
2. **交叉编译需要 build machine 上的代码生成器**：wayland 需要 `wayland-scanner`（host 版），
   且要手写 `wayland-scanner.pc`（meson 只在同一次 setup 里构建 scanner 时才生成）。
3. **`<android/native_window.h>` 是启用 Android 后端的开关**：
   `backend/meson.build` 用 `cc.has_header('android/native_window.h')` 判定，NDK sysroot 满足它。
4. **选项名各不相同**：libxml2 全用 `feature` 类型（无 `tests`/`programs`/`regexp`），
   libdrm 的 `tests` 是布尔。逐个试比读源码快，但容易反复——直接读 `meson_options.txt`。
5. **Android 没有 `librt`**：`seatd` 的 `cc.find_library('rt')` 在 Android 上失败，
   `librt` 的功能在 bionic 里是内建的（后续用 `-Dlibseat-builtin` 或打补丁绕过）。

## 待完成

- libxml2（进行中）→ xkbcommon → wlroots → anlabwc
- `libanlabwc.so` 编出后放进 `jniLibs`，`DesktopNative` 的 `dlopen("libanlabwc.so")` 自动接管

## 复现

```bash
# 在 instabox android 机器上
bash ~/build-jni.sh        # libdesktop-jni.so
bash ~/build-xkb.sh        # libxml2 + xkbcommon（可断点续跑）
```

每个依赖脚本都在 `~/work/build/deps/<name>.done` 打标记，可重复执行。
