# 中继服务（relay）

手机和电脑不在同一局域网时，手机经这台公网中继连过去。

**已部署**：`dsh-tunnel.gewulogic.top`（private / shclaw），Docker 容器 `dsh-tunnel-relay-1`，健康。

## 设计要点

**中继只是 TCP 中转，不懂 dsh、不懂 SSH。** 这是有意的：

- 手机永远对着 `127.0.0.1:<local>` 说话（`RemoteEndpoint.baseUrl`），`Host` authority 是回环地址。
- 因此 dsh 自己签发的 cookie（`dsh-auth-<sha256(authority)>`）和它的 `isTrustedApiRequest`
  在**直连**和**中继**两条路上完全一致，代码里没有任何分支需要区分。
- 中继看不到 token、cookie 或会话内容——它只搬字节。

**局域网优先。** `RemoteRouter` 先做一次到电脑 sshd 端口的 TCP 探测（`LAN_PROBE_MS = 1200`）：
通了就走直连 SSH（真链路，能跑命令、能开 forward），失败且这台电脑配了中继 id 才去换 lease。

**电脑主动连中继（反向隧道）。** 电脑通常在 NAT 后面，中继无法回拨，所以是电脑连出去并保持长连接：

```
电脑 ──连──> relay:9443   （首行 `AUTH <token> <host>`，之后是裸管道到本机 dsh）
手机 ──连──> relay:8443   （首行是一次性票据，之后中继把它 splice 到该电脑的连接）
```

## 协议

**控制通道**（8080，**JSON 行协议，不是 HTTP**）：

```
{"op":"healthz","token":"…"}                    → {"ok":true,"backends":1}
{"op":"lease","token":"…","host":"<id>"}        → {"ok":true,"host":"<publicHost>","port":8443}
{"op":"hop-ticket","token":"…","host":"<id>"}   → {"ok":true,"ticket":"<hex>","expiresInMs":15000}
{"op":"register","token":"…","host":"<id>"}     → {"ok":true,"online":true}
```

**为什么不是 HTTP**：在阿里云大陆区，明文 HTTP 端口会被替换成备案提示页（403），与应用自身响应无法
区分。同一端口承载非 HTTP 协议则不被检查。

**安全**：票据一次性、15 秒过期；token 定长时间比较；backend 每主机一条连接，新连接顶掉旧连接。

## 部署

```bash
cd relay
cp .env.example .env      # 填 RELAY_TOKEN 与 RELAY_PUBLIC_HOST
docker compose up -d --build
```

三个端口**都必须**在云厂商安全组放行：被拦的端口仍然接受 TCP 握手，然后静默丢弃每个数据包，
看起来完全像"中继挂住了"。本次部署就踩过这个坑（9443 未放行时表现为超时）。

## 电脑侧

```bash
RELAY_TOKEN=… node relay/agent.mjs --host <RemoteHost.id> \\
  --relay dsh-tunnel.gewulogic.top --relay-port 9443 --dsh-port 3080
```

放进 launchd / systemd 常驻。断线自动重连（`--retry`，默认 5s）。

## 已验证 / 待验证

- **已验证**（公网实跑）：控制通道（healthz / lease / ticket，含 401 与 404 分支）、反向隧道
  （agent 上线 → `backends:1`）、**完整链路**（lease → ticket → hop → agent → dsh → `ECHO:ping`）、
  容器健康检查。
- **待验证**：真机 App 经中继的完整会话（需真机 + 一台已登记的电脑）。

## 相关代码

| 位置 | 作用 |
| --- | --- |
| `relay/server.mjs` | 中继：控制通道 + 两个 TCP 监听（backend / hop） |
| `relay/agent.mjs` | 电脑侧：反向隧道 + 断线重连 |
| `relay/Dockerfile` / `docker-compose.yml` | 部署 |
| `app/.../core/data/RelayConfig.kt` | 中继配置（host / 控制端口 / token）与 `RelayLease` |
| `app/.../core/data/RelayStore.kt` | 中继列表（`filesDir/relays.json`） |
| `app/.../core/remote/RemoteRouter.kt` | 局域网优先、中继回退的路由选择 |
| `app/.../core/remote/RelayClient.kt` | 手机侧：`lease` / `hop-ticket`（JSON 行） |
| `app/.../core/remote/NodeSsh.kt` | 传输层：拿到票据后拨 hop 端口 |
