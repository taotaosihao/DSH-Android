# **DSH-Android × Arlinux 图形生态集成实施方案 V2**

2026 年 11 月 16 日 · 基于 jackwener/DSH-Android、taowen/Arlinux 和 wmww/TAWC 公开仓库

## **一、总体技术决策**

**以 DSH-Android 为主工程，以 taowen/Arlinux 为图形运行时生态，优先实现完整 Linux 图形桌面，再接入 DSH Agent 自动化，最后逐步扩展 LargeDroid 的其他能力。**

不再采用“先做完整 Linux CLI，再开发图形界面”的路线。

最终目标架构

**DSH-Android 主应用**

Compose UI / DSH Agent / Android 自动化 / 审批

**Desktop Host（新增）**

Surface / JNI / 图形输入 / 会话管理 / Agent GUI Bridge

Arlinux 图形与运行时生态

anlabwc / anhyprland

Wayland / XWayland

tawcroot / Debian

Turnip / Zink / libhybris

AT-SPI / 输入法 / 音频

Bionic Wine / FEX / DXVK

**Android 系统**

显示、触控、键鼠、GPU、文件、音频、系统权限

### **固定五条工程原则**

1. **一个 APK 管理全部能力。** Linux 发行版与大型运行时允许首次下载，不要求全部打包进安装包。
2. **DSH 引擎保持原生。** 不将现有 Node.js 24 Agent 迁移到 Linux。
3. **优先复用 taowen 的组件与协议。** 不自行重写 Wayland 合成器、发行版构建系统和图形协议。
4. **图形功能优先。** 首个里程碑必须能在 DSH-Android 中实际看到并操作 Linux 图形窗口。
5. **端到端验收。** 不以编译通过或某个 native library 成功加载作为阶段完成标准。

DSH-Android 目前通过 `:engine` 进程运行原生 Node.js，Android 设备能力由 Kotlin 的 CapabilityHub 提供。这套机制可以保留。

[image](https://www.google.com/s2/favicons?domain=https://github.com\&sz=32)

GitHub



## **二、复用边界与组件选择**

| 能力               | 首选来源                                                                              | 策略               |
| ---------------- | --------------------------------------------------------------------------------- | ---------------- |
| Android Agent    | [DSH-Android](https://github.com/jackwener/DSH-Android?utm_source=chatgpt.com)    | 保留               |
| Linux rootfs     | [arlinux-rootfs](https://github.com/taowen/arlinux-rootfs?utm_source=chatgpt.com) | 直接复用 bundle 格式   |
| Linux 运行适配       | [tawcroot](https://github.com/wmww/tawc?utm_source=chatgpt.com)                   | 按 Arlinux 依赖版本集成 |
| 初始图形桌面           | [anlabwc](https://github.com/taowen/anlabwc?utm_source=chatgpt.com)               | 首选               |
| 动态平铺桌面           | [anhyprland](https://github.com/taowen/anhyprland?utm_source=chatgpt.com)         | 第二选择             |
| GPU 图形协议         | Arlinux graphics-protocols                                                        | 复用               |
| Linux GUI 无障碍    | Arlinux AT-SPI 配置                                                                 | 复用               |
| Android 图形宿主     | 自行开发                                                                              | 必须实现             |
| Agent GUI Bridge | 基于 DSH CapabilityHub                                                              | 新增               |
| Windows 兼容       | Arlinux Bionic Wine 生态                                                            | 后期可选             |

**关键核实结果：** `anlabwc` 公开了 `include/anlabwc-embed.h`，可通过 `anlabwc_run` 在 Android Activity 的 `ANativeWindow` 上运行嵌入式合成器。这是现阶段最有价值的复用点。

[image](https://www.google.com/s2/favicons?domain=https://github.com\&sz=32)

GitHub



但是 Arlinux 的 Android Host 并未完整开源，Android 生命周期、输入桥、安装管理等仍需要自行实现。

[image](https://www.google.com/s2/favicons?domain=https://github.com\&sz=32)

GitHub



## **三、分阶段路线图**

阶段依赖关系

**P0**

图形链路验证

**P1**

完整 Linux 桌面

**P2**

硬件加速与交互完善

**P3**

DSH GUI Agent 自动化

**P4**

多桌面与发行版管理

**P5**

Windows 与 LargeDroid 扩展能力

严格依赖的是 P0 → P1 → P2 的基础图形能力；P3 可在软件渲染稳定后提前并行开展，不需要等待所有 GPU 优化完成。P4、P5 可独立决定是否实施。

### **P0：图形链路验证（最优先）**

首个必须完成的里程碑

**目标：在 DSH-Android 中直接显示并操作一个真实 Linux Wayland 应用。**

核心任务：

- 固定 DSH-Android、anlabwc、TAWC 和 rootfs 的兼容版本。
- 编译 `libanlabwc.so` 及对应原生依赖。
- 增加 `LinuxDesktopActivity`，获得 Android `Surface`。
- 通过 JNI 建立 Android Surface 与 anlabwc 的连接。
- 构建最小 tawcroot / Wayland 客户端启动链路。
- 传递触摸、鼠标、键盘与分辨率变化。
- 验证图形组件可以停止、重新启动，不影响 DSH 对话。

**验收条件**

- 在 DSH-Android 内打开真实 Linux GUI 窗口
- 可以点击按钮、输入文本
- 屏幕旋转和窗口尺寸改变不崩溃
- 退出后重新打开成功
- DSH 原有 Android 自动化功能正常

**交付物：** 单 APK 图形演示版本、原生构建脚本、依赖版本锁定清单、真机演示录屏及运行日志。

**主要风险：** anlabwc 的 Surface/EGL 与 Android 生命周期衔接；Linux 客户端和合成器的启动顺序；Wayland Socket 访问。

若 GPU 路径暂时不通，允许先使用 anlabwc 支持的 pixman 软件渲染完成显示链路验证，而不是改用另一套桌面架构。

### **P1：完整 Arlinux Linux 桌面**

**目标：从单个 Linux GUI 应用发展为可以长期使用的图形桌面。**

优先选择 Arlinux Debian 的预构建发行版 bundle，使用已有安装清单、启动配置和系统目录布局。

核心任务：

- 实现 ZIP bundle 导入、格式与哈希验证。
- 管理发行版实例、HOME、共享目录及运行时目录。
- 启动 anlabwc、XWayland、桌面面板和文件管理器。
- 提供 Linux 终端、文件管理器、GTK/Qt 测试软件。
- 打通 D-Bus、进程退出监测和桌面重启。
- DSH Agent 和 Linux 桌面采用独立的生命周期。

Arlinux 提供的运行协议已经明确规定 `XDG_RUNTIME_DIR`、`WAYLAND_DISPLAY`、`DISPLAY`、`HOME` 以及实例之间的共享目录。应直接遵守该协议。

[image](https://www.google.com/s2/favicons?domain=https://github.com\&sz=32)

GitHub



**验收条件：** Linux 桌面内同时打开文件管理器、终端和编辑器，可在窗口之间切换；关闭 DSH 聊天任务不会破坏 Linux 用户文件；重启 App 后可重新启动桌面。

**交付物：** 可安装 Debian 的 DSH-Android APK、发行版管理页面、启动/停止与恢复机制。

### **P2：图形性能与手机交互完善**

**目标：从“能显示桌面”达到“能实际使用桌面”。**

核心工作：

| 模块       | 实现目标                                 |
| -------- | ------------------------------------ |
| GPU      | 复用 Turnip/Zink 或 libhybris 的设备适配     |
| XWayland | 运行传统 X11 图形程序                        |
| 输入       | Android 中文输入法、触控、键盘、鼠标               |
| 剪贴板      | Android 与 Linux 文本双向交换               |
| 音频       | Linux PulseAudio 协议桥接 Android AAudio |
| 显示       | 高 DPI、旋转、横竖屏、窗口缩放                    |
| 资源       | 帧率、内存、GPU 使用和电量诊断                    |

Arlinux 已公开 AHB 图形呈现协议以及 Android 托管输入法的 IBus 协议，可以复用现有 Linux 侧实现，不需要从零设计这些接口。

[image](https://www.google.com/s2/favicons?domain=https://github.com\&sz=32)

GitHub



**验收条件：** 至少一种桌面浏览器及一种 GTK/Qt 应用能正常显示；中文输入、剪贴板、音频、外接键鼠可用；进行一轮连续使用、后台切换与恢复测试。

GPU 加速应依据真实设备验证，不能仅凭 Mali 或 Adreno 型号推断全部兼容。

### **P3：DSH Agent 深度操作 Linux GUI**

**目标：DSH 可以直接理解、操作并验证 Linux 图形界面。**

这是整个项目中对 Agent 最有价值的阶段。

新增工具建议：

| 工具                         | 职责               |
| -------------------------- | ---------------- |
| `linux.desktop.start`      | 启动图形会话           |
| `linux.window.list`        | 获取窗口列表           |
| `linux.window.focus`       | 聚焦目标窗口           |
| `linux.screen.capture`     | 截取桌面或窗口          |
| `linux.input.click`        | 鼠标点击             |
| `linux.input.type`         | 输入文本             |
| `linux.input.key`          | 键盘快捷键            |
| `linux.accessibility.tree` | 获取 AT-SPI 可访问性结构 |
| `linux.app.launch`         | 启动指定图形应用         |

优先复用 Arlinux 现有 AT-SPI、D-Bus、Wayland 和 X11 工具。官方运行协议已经允许 Android 侧通过同一图形会话运行 Python，并利用 `pyatspi` 进行自动化。

[image](https://www.google.com/s2/favicons?domain=https://github.com\&sz=32)

GitHub



不要将 Android 无障碍事件生硬转发为 Linux GUI 操作；Android 与 Linux 分别拥有自己的输入、窗口和无障碍系统。通过 DSH 的统一工具层协调两者。

**端到端验收示例**

用户发出任务：“打开 Linux 编辑器，新建 Python 程序，运行后保存结果，并给出截图。”

1. DSH 启动 Linux 桌面与编辑器
2. 通过 AT-SPI 或截图识别目标控件
3. 输入程序并保存文件
4. 实际执行程序，读取输出与退出码
5. 截图验证界面状态，向用户返回文件与执行结果

**验收要求：** 实际文件、进程退出码及截图相互一致；任何输入失败必须显式报错，不得仅凭工具调用成功宣称任务完成。

### **P4：多桌面与发行版管理**

**目标：将单一 Debian Classic 扩展成可选择的 Arlinux 桌面环境。**

核心任务：

- 加入 `anhyprland`，支持动态平铺桌面。
- 接入 Arlinux Arch、Omarchy、LXQt 等发行版 bundle。
- 提供桌面类型、发行版实例和资源配置选择。
- 支持 bundle 导入、升级、备份与删除。
- 建立不同桌面与不同运行时版本的兼容矩阵。

官方项目已提供 Debian、Arch、Omarchy、LXQt 的 bundle 构建体系；anhyprland 的 Android 移植也有单独开发分支。

[image](https://www.google.com/s2/favicons?domain=https://github.com\&sz=32)

GitHub+1



建议一次只允许一个活动的图形会话。多发行版不等于同时运行多个完整桌面。

**验收条件：** Debian 和另一发行版可以分别安装、启动及正常退出；切换时不丢失 HOME；更新发行版时不覆盖用户数据。

### **P5：Windows / FEX / LargeDroid 扩展能力**

**目标：尽可能覆盖 LargeDroid 的高级功能，但不影响 P0–P4 的稳定性。**

按以下顺序实施：

1. 接入 Arlinux 的 Bionic Wine 运行时。
2. 添加 FEX 对 x86/x64 Windows 应用的支持。
3. 接入 DXVK 等 Direct3D 图形转换组件。
4. 实现 Windows 应用的安装、启动与进程管理。
5. 评估 Android/Linux 混合窗口、外接显示器、游戏控制器和 Steam。

需要特别注意：Arlinux 目前的 Windows 方案并非只在 Linux rootfs 中运行一个 Wine 程序。其运行协议要求 Android Host 在 Linux 客体外启动 Bionic Wine，并处理对应运行时和图形驱动。这个 Host 端必须单独实现或复用可公开获得的实现。

[image](https://www.google.com/s2/favicons?domain=https://github.com\&sz=32)

GitHub



**验收条件：** 先选择一个明确的 Windows ARM64 或 x64 目标软件，完成安装、启动、基本操作、退出与重启恢复。不要以 Wine 进程启动作为整个 Windows 兼容阶段的验收结果。

## **四、推荐工程结构**

不建议把 taowen 的几个大型项目直接复制进 DSH-Android 的 `app/` 目录。应建立独立的 Linux Desktop 子系统，通过明确的接口与 DSH 通信。

```
DSH-Android/
├── app/
│   ├── core/
│   │   ├── engine/             # 保留原有 DSH 引擎
│   │   ├── capability/         # 扩展 Linux GUI 工具
│   │   └── desktop/            # 新增 DesktopHost
│   └── feature/
│       └── desktop/            # 桌面、发行版管理 UI
│
├── native/
│   ├── node/                   # 保留原有构建体系
│   └── desktop/
│       ├── launcher/           # Android JNI 启动层
│       ├── compositor/         # anlabwc 适配
│       ├── runtime/            # tawcroot
│       └── graphics/           # GPU 协议与驱动适配
│
├── linux/
│   ├── bundles/                # bundle 清单与安装器
│   ├── session/                # Arlinux 运行协议
│   └── automation/             # AT-SPI 等自动化
│
├── js/
│   └── packages/
│       └── linux-desktop/      # DSH 工具注册
│
└── third_party/
    └── manifests/              # 版本及许可证清单
```

这是建议的目标结构，实际提交前应与当前 Android Gradle module 和 Kotlin 包路径对齐。

源码集成采用固定 commit 的 Git submodule、独立构建脚本或版本固定的构建产物。不要在首版大量修改上游 anlabwc、tawcroot 和 rootfs。

## **五、兼容性风险与应对**

| 风险                          | 严重程度 | 处理方式                                   |
| --------------------------- | ---- | -------------------------------------- |
| Arlinux Android Host 未完整开源  | 高    | 自行实现最小 Host，严格遵守上游运行协议                 |
| anlabwc 与 tawcroot 生命周期冲突   | 高    | 独立执行协调服务，明确清理与恢复                       |
| GPU / EGL / AHB 设备差异        | 高    | 软件渲染回退，按 GPU 分类测试                      |
| Android 内存与后台进程回收           | 高    | 前台服务、会话状态记录、异常终止检测                     |
| Bionic Wine Android Host 依赖 | 高    | P5 单独实施，不阻塞 Linux GUI                  |
| 中文输入及剪贴板协议                  | 中    | 复用 Arlinux IBus 协议，验证焦点与输入顺序           |
| 开源许可证                       | 中    | 单独审查 GPL-2.0-only、GPL-3.0-or-later 等许可 |
| 多发行版版本兼容                    | 中    | 锁定 bundle/runtime/compositor 兼容矩阵      |

尤其要注意开源授权：`anlabwc` 标注 GPL-2.0-only，`arlinux-rootfs` 标注 GPL-3.0-or-later，DSH-Android 主仓库为 Apache-2.0。它们并非天然可以不加区分地链接和重新分发，需要在确定链接边界及 APK 分发方式后完成许可证审查。

[image](https://www.google.com/s2/favicons?domain=https://github.com\&sz=32)

GitHub+2



## **六、执行优先级**

可以按阶段勾选推进

# **0 / 6**

已完成阶段（手动记录）

P0

GUI 窗口显示、触摸与退出恢复

P1

Debian 完整桌面与持久化

P2

GPU、中文输入、音频、XWayland

P3

DSH GUI 操作与端到端验收

P4

anhyprland 和多发行版

P5

Bionic Wine、FEX、其他扩展

**正式开发的第一轮，只做 P0，不要同时引入 FEX、Wine、多个发行版和完整桌面配置。**

P0 需要先解决三个硬问题：编译 taowen 的 anlabwc Android 嵌入库、在 DSH-Android 的 Surface 上显示 Linux 客户端、让触控输入正确返回 Linux 应用。

这三个问题解决后，后续大部分 Linux 桌面能力才有稳定的承载基础。

## **七、阶段推进的硬性规则**

每一阶段都应提供可安装的 APK、真机运行录屏、关键日志以及可复现的构建命令。发生故障时按 Android Host、图形合成器、Linux Runtime、DSH Capability 四层定位，而不是在多个组件中同时修改代码。

建议始终保留两种运行模式：

- **Android Agent 模式**：原有 DSH-Android 功能，不依赖 Linux 图形系统。
- **Linux Desktop 模式**：按需加载 Arlinux 运行时，启动图形桌面，允许 DSH 访问桌面工具。

这样即使 Linux 图形栈在某些设备上发生崩溃，也不应使 DSH 的原有手机 Agent 功能不可用。

## **最终推荐**

第一轮正式交付范围：P0 + P1。

第一轮结束时，应当得到一个真正可用的功能：

**打开 DSH-Android → 进入 Linux 桌面 → 启动 Linux 图形应用 → 通过触摸操作 → 保存文件 → 退出并重新进入桌面。**

之后以 P2 完善使用体验，再通过 P3 让 DSH 自动操作 Linux GUI。P4 和 P5 是扩展能力，不应阻碍基础图形桌面与 Agent 集成发布。

相关源码入口：[anlabwc](https://github.com/taowen/anlabwc?utm_source=chatgpt.com)、[Arlinux Runtime Protocol](https://github.com/taowen/arlinux-rootfs/blob/main/docs/RUNTIME-PROTOCOL.md?utm_source=chatgpt.com)、[DSH-Android](https://github.com/jackwener/DSH-Android?utm_source=chatgpt.com)。

