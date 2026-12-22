<div align="center">

# ⚡ APIBlock

**让普通玩家在生存模式里合成一块“连接现实世界与 Minecraft 红石”的优雅方块**

[![Minecraft](https://img.shields.io/badge/Minecraft-1.16.5%20~%2026.x%2B-22c55e?style=flat-square&logo=minecraft)](https://github.com/jiangmuran/APIBlock)
[![Java](https://img.shields.io/badge/Java-8%20~%2025%2B-f59e0b?style=flat-square&logo=openjdk)](https://github.com/jiangmuran/APIBlock)
[![Cloudflare Workers](https://img.shields.io/badge/Cloudflare%20Worker-Reverse%20Tunnel-f38020?style=flat-square&logo=cloudflare)](https://github.com/jiangmuran/APIBlock/tree/main/worker)
[![CI](https://img.shields.io/github/actions/workflow/status/jiangmuran/APIBlock/ci.yml?style=flat-square&label=CI)](https://github.com/jiangmuran/APIBlock/actions)
[![License: MIT](https://img.shields.io/badge/License-MIT-6366f1?style=flat-square)](LICENSE)

**简体中文** · [English](README.en.md)

</div>

---

## ✨ 什么是 APIBlock？

**APIBlock** 是一款面向 Spigot / Paper / Purpur 服务器的生存可合成插件。它将游戏内方块的 **6 个面（东/西/南/北/上/下）** 与现实世界的 **HTTP / SSE API** 以及**开箱即用的 Web 控制台**相连：

- **⚡ Output 输出端**：放置后立即获得一个专属直达链接。点开网页或调用 API，即可独立控制 6 个面的红石开关、**0–15 精确模拟强度**与定时脉冲 (`durationMs`)。
- **📡 Input 读取端**：实时采集 6 个面收到的 **0–15** 红石强度，支持 JSON、`?format=raw` 纯数字直出，以及毫秒级 **SSE 实时推送**。
- **🔗 链接即面板与文档**：玩家点击游戏内聊天链接，直接打开该方块的 **3D 六面交互立方体、耐久状态、环境传感/体素摄像头，以及已预填真实 URL 与密钥的 cURL / JS / Python / SSE / LLM 文档与在线调试台**。
- **🛡 管理员总控台**：执行 `/apiblock admin` 生成限时管理员链接，全局监控 TPS、请求/限流与全服所有方块，支持一键熔断、归零、修满耐久、换钥与移除。

---

## 🧠 工作原理与系统架构

APIBlock 同时支持 **Cloudflare Worker 反向隧道模式（MC 服务器免开公网端口）** 与 **直连端口模式**，二者可独立开启也可同时并行。

```mermaid
flowchart LR
    User["🌐 浏览器 Web UI / Python / IoT / LLM"]

    subgraph Edge["方式一：Cloudflare Worker（免公网端口）"]
        CFW["Cloudflare Worker<br/>静态 Web UI 边缘分发"]
        DO["Durable Object (BridgeHub)<br/>边缘限流 · SSE 多人扇出 · 请求多路复用"]
        CFW --> DO
    end

    subgraph MC["Minecraft 服务端（Spigot / Paper / Purpur）"]
        WTC["WorkerTunnelClient<br/>主动向外拨号 WSS 反向隧道"]
        DHS["DirectHttpServer<br/>方式二：内置单端口 HTTP + SSE"]
        Router["ApiRouter + 三级 TPS 自适应限流 + 耐久校验"]
        Engine["RedstoneEngine（主线程 Tick 合并 + O(1) 区块索引）"]
        World["WorldSensor / VoxelCamera / ChunkLease / 3D Display"]
        WTC --> Router
        DHS --> Router
        Router --> Engine
        Router --> World
    end

    User -- "HTTPS / SSE" --> CFW
    User -. "HTTP / SSE（直连模式）" .-> DHS
    WTC == "MC 服务器反向 WSS 长连接" ==> DO
```

### 核心红石与性能实现原理
1. **六面独立 0–15 模拟信号输出（零 NMS）**：
   - Output 端在目标面紧贴 **红石粉 (`REDSTONE_WIRE`)** 时，写入 `AnaloguePowerable` 精确强度（0–15），并在 `BlockRedstoneEvent` 中进行 O(1) 邻接拦截锁定，防止原版物理计算将其重置；同时原生兼容紧贴的红石灯、门、活板门与音符盒。
   - 同一 Tick 内对同一面的高频 API 写入自动合并（Last-Write-Wins），并受 `max-redstone-updates-per-tick` 主线程预算保护。
2. **极低开销 Input 感知**：
   - 通过 `(world, chunkX, chunkZ)` 哈希空间索引，99.99% 无 APIBlock 的区块在 `BlockPhysicsEvent` / `BlockRedstoneEvent` 中零分配直接跳过；变化方块每 Tick 仅扫描一次，且仅在数值真实变化时推送事件。
3. **边缘 SSE 扇出减负**：
   - 使用 Cloudflare Worker 模式时，Web UI 静态页直接从边缘节点返回；MC 端每次状态变化只发 1 帧事件到 Durable Object，由边缘向数十/数百个在线浏览者广播，极大减轻游戏服压力。
4. **非持久化 3D 外观（零实体泄漏）**：
   - 在 MC `1.19.4+`（含 `1.20.x`、`1.21.x`、`26.x / 27.x+`）通过反射自动渲染 `persistent=false` 的 3D `BlockDisplay` 六面发光 LED 指示垫与悬浮 `TextDisplay` 耐久标签；区块卸载、拆除或关服自动彻底清理。

---

## 🎯 你能用它做什么？（创意玩法与 Use Cases）

| 玩法场景 | 推荐配置 | 实现方式与爽点 |
|---|---|---|
| **🧮 外部算力红石计算器 / ALU** | 石制 / 铁制 Input + Output | 单个方块 6 个面每面可承载 4-bit (`0–15`)，**1 个方块 = 24-bit 并行总线**！把复杂浮点运算、排序、加密或小游戏逻辑放在 Python/Node，游戏内红石只负责 I/O 交互与显示。 |
| **🪤 智能防盗陷阱与入侵抓拍告警** | 钻石 Input + Output | 门后隐藏 Input 接绊线/幽匿感测体，触发 SSE 后脚本调用 `/sensors` 判断实体雷达，再用 `/snapshot?format=svg` 抓拍现场发往 Discord/Telegram/飞书，并可手机一键触发 Output 机关！ |
| **🏭 大型生电设施 / 世吞盾构机管控** | 铁制 / 钻石 / 下界合金 | 贴箱子读取 `container.fillRatio` 实现**满箱自动停机防卡服**；用 `POST /chunk` **按需临时唤醒远端农场**；将方块装在**盾构机/飞行器**上随活塞移动，SSE 实时追踪 `(x,y,z)` 并用体素相机巡检前方岩浆海。 |
| **🤖 LLM / AI 智能体（MC 里的眼与手）** | 钻石 / 星辰合金 | 将 `/sensors`（光照/天气/箱子/生物）、`/snapshot?format=svg`（视野画面）和 `/faces`（红石控制）封装为 MCP / Function Calling 工具，让大模型真正“看见”基地并替你开关大门、灯光与农场。 |
| **📊 农场数据分析与现实智能家居联动** | 铁制 / 钻石 | 将 SSE 流接入 Grafana / Home Assistant / 手机快捷指令：统计刷怪塔每小时产率；游戏里下雨让现实桌面灯变蓝，或现实按按钮在游戏里放烟花！ |

---

## 🏆 六阶生存成长体系直观对照表

从**生存第一天就能用木头手搓**，到**中后期工厂批量量产（每轮合成 ×2）**，再到**下界之星赋能的无限耐久终极毕业方块**：

| 等级 | 中文名 | 每次产量 | 耐久度（操作次数） | 频率上限 (RPS / Burst) | 红石精度与批量 | 感知 / 物理 / 高级特性解锁 | 外观底座（输出 / 读取） | 潜行右键修复材料 (+25%) |
|---|---|---|---|---|---|---|---|---|
| `WOOD` | **木制** | **×2** | `1,500` | `2/s` (`4`) | 仅开关 (`0` / `15`) | 坐标 + 6 面开关 | 去皮深色橡木 / 去皮橡木 | 任意木板 |
| `STONE` | **石制** | **×2** | `8,000` | `5/s` (`10`) | **0–15 模拟强度 + 脉冲** | + 基础传感（光照 / 天气 / 昼夜 / 群系） | 平滑石 / 雕纹石砖 | 圆石 / 石头 |
| `IRON` | **铁制** | **×2** | `30,000` | `12/s` (`24`) | + 批量设置 `/faces` | + **6 面邻接方块 & 容器填充率** + **活塞推动** | 铁块 / 雕纹磨制黑石 | 铁锭 |
| `DIAMOND` | **钻石** | **×2** | `150,000` | `20/s` (`40`) | 全红石能力 | + **3D 扫描 (`r≤2`)** + **实体雷达** + **体素相机 (`32×22`)** + **按需区块加载 (`30s`)** | 钻石块 / 海晶石砖 | 钻石 |
| `NETHERITE` | **下界合金** | **×2** | `1,000,000` | `30/s` (`60`) | 全红石能力 | + **3D 扫描 (`r≤3`)** + **体素相机 (`40×28`)** + **区块加载 (`120s`)** | 磁石 / 下界合金块 | 下界合金锭 |
| `ETERNAL` | **星辰合金** | **×2** | **✦ ♾️ 无限耐久** | `45/s` (`90`) | 全红石能力 | 全部特性满配 + **体素相机 (`48×32`)** + **区块加载 (`300s`)** + 永不磨损 | 镶金黑石 / 海晶灯 | 无需修复 |

> **如何快速查看与维护耐久？**
> 1. **准星直视 ActionBar HUD**：在 6 格内准星瞄准任意 APIBlock，快捷栏上方立即显示等级、彩色耐久条与当前最大信号值。
> 2. **3D 悬浮标签 & Web UI**：1.19.4+ 方块上方实时显示耐久百分比（或 `♾`），Web 面板与管理员后台同步展示。
> 3. **不爆破、不丢链接**：耐久归零后自动进入停机保护，**不破坏线路也不作废链接**；手持对应修复材料**潜行右键**即可恢复 +25%，拆除回收后剩余耐久会保留在物品里。

---

## 🛠 核心合成配方对照表

> 所有配方均可在 `config.yml` 中开关；任意同等级方块支持无序互转：**`Output + 侦测器 ↔ Input + 红石火把`**。

| 等级 | Output 输出端配方（3×3，产出 ×2） | Input 读取端配方（3×3，产出 ×2） |
|---|---|---|
| **木制 `WOOD`**<br>*(约 12 原木等效)* | `原木` `木板` `原木`<br>`圆石` `红石` `圆石`<br>`木板` `红石火把` `木板` | `原木` `木板` `原木`<br>`圆石` `红石` `圆石`<br>`木板` `拉杆` `木板` |
| **石制 `STONE`** | `圆石/石` `红石` `圆石/石`<br>`中继器` `铁粒` `中继器`<br>`圆石/石` `红石火把` `圆石/石` | `圆石/石` `红石` `圆石/石`<br>`中继器` `铁粒` `中继器`<br>`圆石/石` `石压力板` `圆石/石` |
| **铁制 `IRON`** | `铁锭` `红石火把` `铁锭`<br>`比较器` `末影珍珠` `比较器`<br>`铁锭` `红石块` `铁锭` | `铁锭` `阳光探测器` `铁锭`<br>`比较器` `末影珍珠` `比较器`<br>`铁锭` `侦测器` `铁锭` |
| **钻石 `DIAMOND`** | `钻石` `侦测器` `钻石`<br>`比较器` `末影之眼` `比较器`<br>`钻石` `红石块` `钻石` | `钻石` `阳光探测器` `钻石`<br>`比较器` `末影之眼` `比较器`<br>`钻石` `侦测器` `钻石` |
| **下界合金 `NETHERITE`** | `哭泣黑曜石` `钻石` `哭泣黑曜石`<br>`比较器` `下界合金锭` `比较器`<br>`哭泣黑曜石` `红石块` `哭泣黑曜石` | `哭泣黑曜石` `钻石` `哭泣黑曜石`<br>`比较器` `下界合金锭` `比较器`<br>`哭泣黑曜石` `侦测器` `哭泣黑曜石` |
| **星辰合金 `ETERNAL`**<br>*(无限耐久)* | `下界合金锭` `末影之眼` `下界合金锭`<br>`哭泣黑曜石` **`下界之星`** `哭泣黑曜石`<br>`红石块` `末影之眼` `红石块` | `下界合金锭` `末影之眼` `下界合金锭`<br>`哭泣黑曜石` **`下界之星`** `哭泣黑曜石`<br>`侦测器` `末影之眼` `侦测器` |

---

## ⚖️ 版本兼容性与游戏公平性说明

### 1. 广泛的 Minecraft 与 Java 兼容性
| 维度 | 兼容范围与策略 |
|---|---|
| **Minecraft 版本** | **1.16.5 – 1.21.x – 26.x / 27.x+**（完整兼容传统 `1.x` 与 Mojang 年份版本号，零 NMS 依赖） |
| **服务端核心** | Spigot / Paper / Purpur 及主流衍生端 |
| **Java 运行时** | 插件以 **Java 8 字节码**编译并重定位依赖（含 `slf4j-nop`），一套 JAR 通吃 Java 8 ~ Java 25+ |
| **视觉自适应** | MC `1.19.4+`（含 `26.x+`）自动开启 3D `BlockDisplay` 发光 LED 与 `TextDisplay` 标签；`1.16.5–1.19.3` 自动平滑降级为彩色粒子 + ActionBar HUD |

### 2. 游戏公平性、防作弊与服务器算力保护
| 风险点 | APIBlock 的防护设计 |
|---|---|
| **防止 X-Ray 矿透作弊** | `/scan` 最大半径硬限制（`≤3`）且默认开启 `hide-buried-ores: true`，所有未暴露的深埋矿物（钻石/远古残骸/刷怪笼等）均脱敏为 `MASKED_STONE`；体素摄像头 `/snapshot` 仅追踪视线首个不透明表面，绝不穿透墙体。 |
| **防止玩家定位追踪作弊** | 附近实体雷达半径默认 `≤8` 格，严格忽略**观察者模式**与**隐身药水**玩家，且默认隐藏玩家名 (`expose-player-names: false`)；邻接箱子仅返回等同于原版比较器的填充率，不泄露隐私 NBT。 |
| **防止区块强加载拖垮服务器** | 仅钻石及以上解锁按需区块加载；内置全局上限 (`max-global-chunks: 16`)、单玩家上限 (`2`)、TTL 自动释放，且 **TPS 低于阈值时自动停止新加载并紧急释放临时租约**。 |
| **防止高频 API 攻击与红石卡服** | Cloudflare 边缘限流 + 等级单方块 / 单玩家 / 全服三级令牌桶 + **TPS 自适应平滑降频**（TPS < 18.5 线性降额，TPS < 16.0 自动紧急降至 15%）+ 每 Tick 写入上限 + 管理员一键远程熔断。 |

---

## 🚀 快速部署指南

### 方式 A：直连端口模式（最简单，开箱即用）
1. 从 [Releases](https://github.com/jiangmuran/APIBlock/releases) 下载 `APIBlock-1.0.0.jar` 放入服务端 `plugins/` 目录并启动。
2. 编辑 `plugins/APIBlock/config.yml` 中的 `transport.direct.public-url` 为你的服务器公网地址（如 `http://play.example.com:8765`）。
3. 执行 `/apiblock reload`，在游戏中合成并放置 APIBlock 即可点击链接使用！

### 方式 B：Cloudflare Worker 反向连接模式（MC 服务器免开公网端口）
```bash
cd worker
npm install
npx wrangler secret put TUNNEL_SECRET   # 设置自定义长随机密钥
npx wrangler deploy                     # 部署并记录生成的 *.workers.dev 域名
```
然后在 MC 服务器的 `plugins/APIBlock/config.yml` 中启用 Worker 通道并执行 `/apiblock reload`：
```yaml
primary-link-mode: "worker"
transport:
  direct:
    enabled: false      # 也可保持 true，双通道并行
  worker:
    enabled: true
    public-url: "https://apiblock-bridge.your-subdomain.workers.dev"
    secret: "与 TUNNEL_SECRET 一致的密钥"
```

---

## 🔌 REST & SSE API 一览

鉴权支持 `Authorization: Bearer <token>`、`X-API-Token: <token>` 或 `?token=<token>`。

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/api/v1/health` | 健康检查、通道类型、版本与服务器 TPS |
| `GET` | `/api/v1/blocks/{id}` | 方块信息、等级能力、耐久度、区块状态及 6 面强度 |
| `GET` | `/api/v1/blocks/{id}/faces/{face}` | 读取单面强度（加 `?format=raw` 返回纯数字） |
| `POST` | `/api/v1/blocks/{id}/faces/{face}` | Output 控制单面：`{"power":15}` / `{"on":true}` / `{"power":15,"durationMs":500}` |
| `POST` | `/api/v1/blocks/{id}/faces` | Output 批量更新（铁制+）：`{"faces":{"north":15,"up":4}}` |
| `GET` | `/api/v1/blocks/{id}/sensors` | 环境传感：光照、天气、邻接方块/容器（铁制+）、实体雷达（钻石+） |
| `GET` | `/api/v1/blocks/{id}/scan?radius=2` | 有限半径防矿透 3D 方块扫描（钻石+） |
| `GET` | `/api/v1/blocks/{id}/snapshot?face=north` | 防透视体素射线抓拍（钻石+，加 `&format=svg` 直接返回图像） |
| `POST` | `/api/v1/blocks/{id}/chunk` | 临时唤醒/续租区块加载（钻石+）：`{"keepLoadedSeconds":30}` |
| `GET` | `/api/v1/blocks/{id}/stream` | SSE 实时事件流（红石与活塞移动实时推送） |
| `GET` | `/api/v1/admin/blocks` | 管理员全局监控与方块列表（`/apiblock admin` 获取令牌） |

## 🎮 游戏内指令与权限

| 指令 | 权限 | 说明 |
|---|---|---|
| `/apiblock list` | `apiblock.use`（默认全员） | 列出自己放置的 APIBlock 及一键直达链接 |
| `/apiblock rename <ID> <名称>` | `apiblock.use` | 自定义方块显示名称 |
| `/apiblock regen <ID>` | `apiblock.use` | 重置方块密钥（立即作废旧链接） |
| `/apiblock status` | `apiblock.use` | 查看版本、TPS、动态限流系数与双通道状态 |
| `/apiblock admin` | `apiblock.admin`（默认 OP） | 生成限时管理员 Web 总控登录链接 |
| `/apiblock give <玩家> <output\|input> [等级] [数量]` | `apiblock.admin` | 发放指定等级的 APIBlock |
| `/apiblock reload` | `apiblock.admin` | 热重载配置、配方与通信通道 |

## 🔨 从源码自行构建

```bash
# 1. 构建单文件 Web UI 并自动嵌入 plugin 与 worker
cd web && npm install && npm run build

# 2. 编译打包 Spigot 插件（产物：plugin/target/APIBlock-1.0.0.jar）
cd ../plugin && mvn clean package

# 3. 校验或部署 Cloudflare Worker
cd ../worker && npm install && npm run typecheck
```

## 📄 开源协议

本项目基于 [MIT License](LICENSE) 开源，欢迎 Star、Fork 与 PR！
