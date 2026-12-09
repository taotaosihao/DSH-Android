# 远程主机（手机 ↔ 电脑互控）

DSH-Android 可以把**另一台电脑上的 dsh 会话**当作手机里的普通会话使用：抽屉里选一台已配对的
电脑，打开它的会话，照常聊天、看轨迹、审批、停止。

设计取舍：

- **电脑上什么都不装**。手机只使用 dsh 自己的 Web 入口（`dsh --profile web`）和它的 `/api` 接口，
  不需要 `ds-harness-remote` 插件、账号、中继或 P2P。
- **手机侧只做三件事**：连上电脑的 sshd → 把电脑自己的回环端口接成手机上的回环端口 → 用 dsh
  自己签发的登录 cookie 调用它的 API。
- **没有系统 `ssh` 也能用**。Android 系统镜像不带 ssh 客户端（Termux 的那个在它的私有目录里，
  App 读不到），所以传输层用的是 **App 自带的 Node + `ssh2`**：和跑 dsh 的是同一个 Node、同一棵
  engine 树，没有新的 native 依赖。

## 前置条件（电脑侧）

1. 电脑装了 dsh（Node 24 环境，和桌面版一致）。
2. 电脑的 sshd 可达，手机能登录：一个普通用户即可（不需要 root）。
3. 首次连接会把 dsh 以 `--profile web --host 127.0.0.1 --port 0 --no-open` 启动在电脑上，
   日志和 pid 写在 `~/.dsh-remote/{web.log,web.pid}`；已经在跑的 dsh（用户自己启的）也会被复用
   —— App 只停自己写过 pid 的那个进程。

## 手机侧结构（core/remote/）

| 文件 | 作用 |
| --- | --- |
| `RemoteHost.kt`（core/data） | 持久化的一台主机：id、名称、ssh 目标、ssh 端口、`DSH_HOME`、dsh entry |
| `RemoteHostRepository.kt` | 主机列表（`filesDir/remote-hosts.json`，仅配置，无凭据） |
| `NodeSsh.kt` | 传输层：用 App 自带 Node 跑 `remote-ssh.cjs`（exec / forward） |
| `LoopbackPorts.kt` | 转发用的本机回环端口预留与回收 |
| `RemoteRuntimeProbe.kt` | 通过 ssh 的 `sh -c` 脚本探测 dsh / 启动 `dsh web` / 读取带 token 的 URL |
| `RemoteAuth.kt` | `GET /?token=…` 换 `dsh-auth-<sha256(authority)>` cookie（内存态，不落盘、不打印） |
| `RemoteGateway.kt` | 一元调用：`POST /api/<ns>/<method>`，payload 必须是 `{"args":{…}}` |
| `RemoteStream.kt` | `session/follow` 用的 `/api/remote.mux`（手写 WebSocket 帧编解码，无第三方依赖） |
| `RemoteClient.kt` | `session/list`、`session/follow`、`session/prompt`、`session/cancel`、`session/rename`、`session/create` |
| `RemoteRouter.kt` / `RemoteRoute.kt` | 局域网优先、中继回退的路由选择 |
| `RelayClient.kt` | 手机侧向中继换 lease（`GET /lease`） |
| `RemoteConnection.kt` / `RemoteHub.kt` | 每条链路（转发 + 客户端）的生命周期；界面只问 hub 要客户端或断开 |

## 传输层：Node + ssh2

`js/packages/bundle-android/remote-ssh.cjs` 是随 engine bundle 一起打包的脚本，两种模式：

```
node remote-ssh.cjs exec <timeoutSec> <command…>
    一条命令的 stdout/stderr，然后 __SSH2_EXIT__ <code>

node remote-ssh.cjs forward <remotePort> <readyMs>
    在手机上监听一个回环端口，通过 ssh 的 direct-tcpip 通道接到电脑自己的
    127.0.0.1:<remotePort>；就绪时打印 __SSH2_READY__ <port>，直到 stdin 关闭
```

转发用 **direct-tcpip**，不是 `ssh -L`：它不需要服务端开 TCP 转发（`AllowTcpForwarding=no`
的主机也能用），而手机的 `HttpURLConnection` 仍然对着一个真的 127.0.0.1 说话，所以 dsh 的
"只绑回环"和它的 `Host`-authority cookie 都不受影响。

**主机指纹是钉住的**：`files/home/largedroid/host-sha256` 存的是主机公钥 blob 的 SHA-256，
不匹配就是硬失败，绝不弹确认。私钥是 App 自己的（`files/home/largedroid/id`），两者都不落
到别处、不进日志。

## 会话如何变成"普通会话"

远程会话 id 形如 `remote:<hostId>:<sessionId>`，`ConversationController.live` 对本地 id 走
`SessionStore`，对远程 id 走 `RemoteFollow` 的 `session/follow` 流。流里每个 event 折进
`SessionLive.events`，所以 `Projector.conversation`、轨迹、todo dock、审批/问题卡片全部沿用同一套
视图；发送、停止、重命名分别走 `session/prompt` / `session/cancel` / `session/rename`。

远程会话没有本地 Room 行，所以：

- 抽屉里"电脑会话"分组只列该主机的会话（每次打开抽屉重新拉取，不是常驻订阅）。
- 上下文环与模型切换不显示：手机不知道也不该改电脑那侧的模型选择。

## 安全与边界

- 主机身份：靠 `host-sha256` 钉住的主机指纹（不是 `known_hosts`——手机侧没有 OpenSSH 的信任库）。
- 登录 cookie 只在内存里（连接生命周期），不进磁盘、不进日志、不进设置。
- 主机列表是纯配置（无 key、无密码），存 App 私有目录。
- 仅 POSIX 可用（手机上的 Node + 电脑上的 dsh）。
- 电脑上的 dsh 必须只监听回环（`--host 127.0.0.1`）：转发是 `127.0.0.1:<local>` →
  `127.0.0.1:<remote>`，dsh 的 `Host` 授权因此是回环地址，`isTrustedApiRequest` 才接受。

## 中继（公网回退）

手机和电脑不在同一局域网时，走**中继**：一个部署在公网机器上的 Docker 容器，只做 TCP 跳板。
**局域网优先**——先探测电脑的 sshd，通了就直连；不通才去问中继要一个公网端口。
协议、部署与安全见 [RELAY.md](RELAY.md)。

## 未接入 / 待验证

- **端到端验证**：代码路径与单测已就绪，真机 + 电脑的联调待进行。
