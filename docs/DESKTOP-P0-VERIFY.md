# P0 验证记录（instabox Android）

2026-11-17 · 在 instabox 的 `android` 盒子（Android 14 / x86_64 redroid + ARM 翻译层）上验证。

## 结论：P0 三个硬问题全部解决并实测通过

| P0 问题 | 结果 | 证据 |
| --- | --- | --- |
| 编译 anlabwc 嵌入库 | ✅ 19 个依赖交叉编译，`libanlabwc.so` 1.9 MB（strip 后） | `lib/arm64-v8a/libanlabwc.so` 在 APK 内 |
| Surface 显示 Linux 窗口 | ✅ 真窗口出现在屏幕上 | [p0-linux-window.png](verify/p0-linux-window.png) |
| 触摸输入回传 | ✅ 光标被点中窗口并聚焦 | [p0-touch-input.png](verify/p0-touch-input.png) |

## 实测日志

### 1. 合成器库加载

```
dsh-desktop: libanlabwc.so loaded
dsh-desktop: probe: run=0x... stop=0x... pointer=0x... key=0x... socket=0x...
dsh-desktop: probe: 0 of 5 embed symbols missing
LinuxDesktop: compositor probe: OK
```

### 2. Surface 与合成器启动

```
dsh-desktop: anlabwc started on 720x1136 runtime_dir=.../files/linux-p0
anlabwc: [backend/android/backend.c:83] Creating Android ANativeWindow backend
anlabwc: [render/pixman/renderer.c:328] Creating pixman renderer
anlabwc: [src/android_wlegl.c:513] android_wlegl global advertised (client-side AHB)
```

Wayland socket 发布：`files/linux-p0/wayland-0`

### 3. 真实 Wayland 客户端连入并显示

自建的测试客户端（`native/desktop/test/p0-client.c`）握手全过：

```
connected to the compositor
globals bound (compositor, shm, xdg_wm_base)
xdg_toplevel created, waiting for configure
configured
buffer committed (magenta 256x256)
```

截图里出现标题为 "DSH P0 test" 的窗口（带 labwc 服务端装饰：标题栏 + 最小化/最大化/关闭）。

### 4. 触摸输入

`adb shell input tap 360 600` 后，日志：

```
cursor.c: abs pointer norm=0.5000,0.4859 layout=360.0,552.0
cursor.c: view#1 mapped=1 fs=0 box=232,453 256x256
cursor.c: button press ctx type=20 views=1 surf=0x...
cursor.c: button notify=1 focused=0x...
embed.c:  embed input type=2 xy=360.0,552.0 btn=1 press=0
```

光标从左上角移动到窗口中心 —— 输入被完整送达并驱动了窗口焦点。

## 验证中发现并修复的 4 个真实 bug

| bug | 症状 | 修复 |
| --- | --- | --- |
| **JNI 未加载库** | `UnsatisfiedLinkError: No implementation found ... is the library loaded` | Activity 调用任何 `external fun` 前先 `DesktopNative.ensure()` |
| **宽高传 0** | `anlabwc_run returned -1`（embed.c 拒绝 width<=0） | 把 Surface 真实宽高存进全局再传入 |
| **selfTest 抢占 Surface** | `eglCreateWindowSurface failed 0x300d` | selfTest 改成仅在合成器启动失败时执行（诊断用） |
| **xkb 数据缺失** | 合成器 SIGSEGV（libxkbcommon 空指针） | 把 xkb 树放进 runtime dir（`XKB_CONFIG_ROOT` 指向它） |

第 4 个是崩溃级问题：`anlabwc_run` 设置 `XKB_CONFIG_ROOT=runtime_dir/xkb`，目录不存在时
keymap 编译失败并导致后续空指针。

## 复现步骤

```bash
# 1. 构建（盒子内）
bash ~/build-anlabwc.sh          # libanlabwc.so
bash ~/build-jni.sh              # libdesktop-jni.so (arm64 + x86_64)
bash ~/build-p0client.sh         # 验证用 Wayland 客户端

# 2. 安装
adb install -r -t dsh-debug.apk
adb shell am start -n io.github.jackwener.dsh/.feature.desktop.LinuxDesktopActivity

# 3. xkb 数据（一次即可）
adb push /usr/share/X11/xkb/. /data/local/tmp/xkb-push/ && adb shell "cp -r ..."

# 4. 客户端 + 输入
adb shell "run-as io.github.jackwener.dsh env XDG_RUNTIME_DIR=<runtime> /data/local/tmp/p0/p0-client"
adb shell input tap 360 600
```

## 已知限制

- **模拟器是 x86_64**，我们的库是 arm64，走 NDK 翻译层运行。真机（arm64）无需翻译。
- **EGL 走 ANGLE + SwiftShader**（软件 Vulkan）：能出图，但不是真 GPU 路径。P2 的 Turnip/Zink 未涉及。
- **xkb 数据未打包进 APK**：目前手工推入 runtime dir。P1 应随发行版 bundle 提供。
- 桌面启动用的是一个临时 runtime 目录（`files/linux-p0`），还不是真正的 Debian bundle。
