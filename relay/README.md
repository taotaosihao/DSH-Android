# relay/ — 中继服务与电脑侧登记方

手机和电脑不在同一局域网时，手机经这台公网中继连过去。**已部署**在
`dsh-tunnel.gewulogic.top`（private / shclaw）。

| 文件 | 跑在哪 | 作用 |
| --- | --- | --- |
| `server.mjs` | 公网机器（Docker） | 控制通道 + 反向隧道 + 手机 hop |
| `agent.mjs` | **电脑** | 主动连中继并保持长连接（NAT 后面也能用） |
| `Dockerfile` / `docker-compose.yml` | 公网机器 | 部署 |
| `.env.example` | 公网机器 | 配置模板 |

## 端口（三个都要在安全组放行）

| 端口 | 用途 |
| --- | --- |
| `8080` | 控制 API（JSON 行协议，**不是 HTTP**） |
| `9443` | 电脑主动连入（反向隧道） |
| `8443` | 手机拨入（hop） |

> 被安全组拦住的端口**仍然接受 TCP 握手**，然后静默丢包——看起来就像中继挂住了。排查时先看
> `nc -z` 是 open 不代表通，要发真实数据看有没有回应。

## 启动

**公网机器**

```bash
cp .env.example .env          # 填 RELAY_TOKEN 与 RELAY_PUBLIC_HOST
docker compose up -d --build
```

**电脑**

```bash
RELAY_TOKEN=… node agent.mjs --host <RemoteHost.id> \\
  --relay dsh-tunnel.gewulogic.top --relay-port 9443 --dsh-port 3080
```

`--host` 必须与手机端那台主机的 `RemoteHost.id` 一致——手机是拿这个 id 去换 lease 的。

## 手机端配置

设置 → 远程主机 → **中继**：填名称、地址（`dsh-tunnel.gewulogic.top`）、控制端口（`8080`）、
共享密钥（与 `RELAY_TOKEN` 一致）。然后在主机编辑里把"中继"选成它。

## 协议与安全

见 [../docs/RELAY.md](../docs/RELAY.md)。要点：票据一次性 15 秒过期、token 定长时间比较、
中继只搬字节（看不到 dsh token / cookie）。
