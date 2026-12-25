<div align="center">

![APIBlock Banner](docs/assets/hero-zh.svg)

[![Minecraft](https://img.shields.io/badge/Minecraft-1.16.5%20~%2026.x%2B-22c55e?style=flat-square&logo=minecraft)](https://github.com/jiangmuran/APIBlock)
[![Java](https://img.shields.io/badge/Java-8%20~%2025%2B-f59e0b?style=flat-square&logo=openjdk)](https://github.com/jiangmuran/APIBlock)
[![Cloudflare Workers](https://img.shields.io/badge/Cloudflare%20Worker-Reverse%20Tunnel-f38020?style=flat-square&logo=cloudflare)](https://github.com/jiangmuran/APIBlock/tree/main/worker)
[![CI](https://img.shields.io/github/actions/workflow/status/jiangmuran/APIBlock/ci.yml?style=flat-square&label=CI)](https://github.com/jiangmuran/APIBlock/actions)
[![License: MIT](https://img.shields.io/badge/License-MIT-6366f1?style=flat-square)](LICENSE)

**简体中文** | [English](README.en.md)

</div>

---

## 简介

**APIBlock** 是一款面向 Spigot / Paper / Purpur 服务器的生存可合成红石桥接插件。它将游戏内方块的 **6 个面（NORTH / SOUTH / EAST / WEST / UP / DOWN）** 与外部 **HTTP / SSE API** 及**内置 Web 控制台**相连：

- **Output 输出端**：放置后立即生成专属直达链接。通过网页滑块或 API 独立控制 6 个面的红石开关、**0–15 精确模拟强度**与定时脉冲 (`durationMs`)。
- **Input 读取端**：实时采集 6 个面收到的 **0–15** 红石强度，支持 JSON、`?format=raw` 纯数字直出以及毫秒级 **SSE 实时推送**。
- **链接即控制台与接口文档**：玩家点击游戏内聊天链接即可打开该方块的 3D 六面交互立方体、耐久状态、环境传感/体素相机，以及预填真实 URL 与密钥的 cURL / JS / Python / SSE / LLM 文档与在线调试台。
- **管理员总控台**：执行 `/apiblock admin` 生成限时登录链接，集中查看全服 TPS、请求/限流统计与全部方块状态，支持远程熔断、归零、修满耐久、重置密钥与移除。

---

## Web 控制台与游戏内 3D 外观参考

Web 控制台左侧是可拖拽旋转的 3D 方块，右侧六个面各有一条 15 格信号条，拖动即改强度；红色代表输出，蓝色代表读取。下方是最近一分钟的信号波形、周边环境、体素相机、分层扫描和可直接运行的示例代码。支持浅色、深色与跟随系统，手机可用，访问 `/?demo=1` 可离线体验。

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/webui-dark.png">
  <img alt="APIBlock Web 控制台" src="docs/assets/webui-light.png">
</picture>

游戏内在 MC `1.19.4+`（含 `26.x+`）无需任何材质包与客户端 Mod，自动通过非持久化 `BlockDisplay` 渲染三轴工业金属/黑石结构边框、随 0–15 强度动态缩放发亮的六面核心指示垫与近距悬浮耐久标签：

![APIBlock In-Game 3D Appearance](docs/assets/block-appearance.svg)

---

## 工作原理与双通道架构

APIBlock 同时内置 **Cloudflare Worker 反向隧道模式（MC 服务器免开公网端口）** 与 **直连端口模式**，二者既可单独启用，也可同时运行。

![APIBlock Architecture](docs/assets/architecture-zh.svg)

### 核心实现原理

1. **六面独立 0–15 模拟信号输出（零 NMS）**：
   - Output 端在目标面紧贴 **红石粉 (`REDSTONE_WIRE`)** 时，写入 `AnaloguePowerable` 精确强度（0–15），并在 `BlockRedstoneEvent` 中通过 O(1) 邻接查表锁定信号，防止原版物理计算重置；同时原生兼容直接贴靠的红石灯、门、活板门与音符盒。
   - 同一 Tick 内对同一面的高频 API 写入自动合并（Last-Write-Wins），并受 `max-redstone-updates-per-tick` 主线程预算限制。
2. **极低开销 Input 感知**：
   - 维护 `(world, chunkX, chunkZ)` 哈希空间索引，`BlockPhysicsEvent` 与 `BlockRedstoneEvent` 对 99.99% 无关区块实现零分配跳过；变化方块每 Tick 仅扫描一次，仅在数值真实变化时推送 SSE 事件。
3. **Cloudflare Edge SSE 扇出**：
   - 在 Cloudflare Worker 模式下，Web UI 静态页由边缘节点直接返回；MC 端每次状态变化仅需通过反向 WSS 隧道推送 1 帧事件至 Durable Object，由边缘向所有在线浏览者广播，极大降低游戏服带宽与 CPU 占用。
4. **非持久化 3D 外观（零实体泄漏）**：
   - 在 MC `1.19.4+`（含 `1.20.x`、`1.21.x`、`26.x / 27.x+`）通过反射渲染 `persistent=false` 的 3D `BlockDisplay` 六面发光指示垫与悬浮 `TextDisplay` 耐久标签；区块卸载、拆除或关服时彻底清理。

---

## 能做什么（应用场景与实战案例）

![APIBlock Use Cases](docs/assets/use-cases-zh.svg)

| 场景分类 | 推荐等级 | 实现方式与核心价值 |
|---|---|---|
| **外部算力红石计算器 / ALU** | 石制 / 铁制 | 单方块 6 面每面承载 4-bit (`0–15`)，**1 个方块即构成 24-bit 并行总线**。将复杂浮点运算、排序、加密或小游戏逻辑外包给 Python/Node，游戏内红石只负责 I/O 与显示。 |
| **智能防盗陷阱与抓拍告警** | 钻石 | 隐藏 Input 接入绊线钩或幽匿感测体；SSE 触发后通过 `/sensors` 读取实体雷达、用 `/snapshot?format=svg` 抓拍门口画面发至 Discord/Telegram/飞书，并远程触发 Output 机关。 |
| **大型生电设施与世吞盾构机管控** | 铁制 / 钻石 / 下界合金 | 贴靠箱子读取 `container.fillRatio` 实现**满箱自动停机**；通过 `POST /chunk` **按需临时唤醒远端农场区块**；装在**盾构机/飞行器**上随活塞移动，实时回传 `(x,y,z)` 坐标并巡检前方地形。 |
| **LLM / AI 智能体接入** | 钻石 / 星辰合金 | 将 `/sensors`（光照/天气/箱子/生物）、`/snapshot?format=svg`（视野图像）和 `/faces`（红石输出）封装为 MCP 或 Function Calling 工具，让大模型直接观察基地并操作红石设施。 |
| **数据分析大屏与智能家居联动** | 铁制 / 钻石 | 将 SSE 流接入 Grafana / Home Assistant / 手机快捷指令，统计刷怪塔与农场每小时产率，或将游戏内天气/红石信号与现实灯光设备双向联动。 |

---

## 六阶生存成长体系与核心合成配方

![APIBlock Tiers and Crafting Recipes](docs/assets/tiers-recipes-zh.svg)

### 等级能力与耐久度对照表

| 等级 | 每次产量 | 耐久度（操作次数） | 频率上限 (RPS / Burst) | 红石能力 | 解锁特性 | 外观底座（输出 / 读取） | 潜行右键修复材料 (+25%) |
|---|---|---|---|---|---|---|---|
| `WOOD`（木制） | **x2** | `1,500` | `2/s` (`4`) | 仅开关 (`0` / `15`) | 坐标 + 6 面开关 | 去皮深色橡木 / 去皮云杉木 | 任意木板 |
| `STONE`（石制） | **x2** | `8,000` | `5/s` (`10`) | **0–15 模拟强度 + 脉冲** | + 基础传感（光照 / 天气 / 昼夜 / 群系） | 磨制安山岩 / 雕纹石砖 | 圆石 / 石头 |
| `IRON`（铁制） | **x2** | `30,000` | `12/s` (`24`) | + 批量设置 `/faces` | + **6 面邻接方块与容器填充率** + **活塞推动** | 铁块 / 雕纹磨制黑石 | 铁锭 |
| `DIAMOND`（钻石） | **x2** | `150,000` | `20/s` (`40`) | 全红石能力 | + **3D 扫描 (`r<=2`)** + **实体雷达** + **体素相机 (`32x22`)** + **按需区块加载 (`30s`)** | 钻石块 / 暗海晶石 | 钻石 |
| `NETHERITE`（下界合金） | **x2** | `1,000,000` | `30/s` (`60`) | 全红石能力 | + **3D 扫描 (`r<=3`)** + **体素相机 (`40x28`)** + **区块加载 (`120s`)** | 远古残骸 / 下界合金块 | 下界合金锭 |
| `ETERNAL`（星辰合金） | **x2** | **无限耐久** | `45/s` (`90`) | 全红石能力 | 全部特性满配 + **体素相机 (`48x32`)** + **区块加载 (`300s`)** + 永不磨损 | 镶金黑石 / 海晶灯 | 无需修复 |

> 完整功能矩阵、活塞推拉机制与系统级安全特性清单见长期维护的 **[FEATURES.md](FEATURES.md)**。

> **快速查看与维护耐久**：
> 1. **准星直视 ActionBar HUD**：在 6 格内准星瞄准任意 APIBlock，快捷栏上方即时显示等级、彩色耐久条与当前最大信号值。
> 2. **3D 悬浮标签与 Web 面板**：MC 1.19.4+ 方块上方实时显示剩余耐久百分比（星辰合金显示无限标识），Web 端与管理员后台同步可见。
> 3. **零损毁维护**：耐久归零后方块仅进入停机保护，**不炸线也不作废链接**；手持对应修复材料**潜行右键**即恢复 25%，拆除回收完整保留剩余耐久。

### 核心 3x3 合成配方文字对照表

> 所有配方均可在 `config.yml` 中开关；满耐久的方块支持同级无序模式互转：**`Output + 侦测器 <-> Input + 红石火把`**；磨损过的方块需先修满。除互转外，APIBlock 不能作为原料参与原版合成、熔炼或充当燃料，避免被拆回高价值材料。

| 等级 | Output 输出端（3x3，产出 x2） | Input 读取端（3x3，产出 x2） |
|---|---|---|
| **木制 `WOOD`**（约 12 原木等效） | `原木` `木板` `原木`<br>`圆石` `红石` `圆石`<br>`木板` `红石火把` `木板` | `原木` `木板` `原木`<br>`圆石` `红石` `圆石`<br>`木板` `拉杆` `木板` |
| **石制 `STONE`** | `圆石/石` `红石` `圆石/石`<br>`中继器` `铁粒` `中继器`<br>`圆石/石` `红石火把` `圆石/石` | `圆石/石` `红石` `圆石/石`<br>`中继器` `铁粒` `中继器`<br>`圆石/石` `石压力板` `圆石/石` |
| **铁制 `IRON`** | `铁锭` `红石火把` `铁锭`<br>`比较器` `末影珍珠` `比较器`<br>`铁锭` `红石块` `铁锭` | `铁锭` `阳光探测器` `铁锭`<br>`比较器` `末影珍珠` `比较器`<br>`铁锭` `侦测器` `铁锭` |
| **钻石 `DIAMOND`** | `钻石` `侦测器` `钻石`<br>`比较器` `末影之眼` `比较器`<br>`钻石` `红石块` `钻石` | `钻石` `阳光探测器` `钻石`<br>`比较器` `末影之眼` `比较器`<br>`钻石` `侦测器` `钻石` |
| **下界合金 `NETHERITE`** | `哭泣黑曜石` `钻石` `哭泣黑曜石`<br>`比较器` `下界合金锭` `比较器`<br>`哭泣黑曜石` `红石块` `哭泣黑曜石` | `哭泣黑曜石` `钻石` `哭泣黑曜石`<br>`比较器` `下界合金锭` `比较器`<br>`哭泣黑曜石` `侦测器` `哭泣黑曜石` |
| **星辰合金 `ETERNAL`**（无限耐久） | `下界合金锭` `末影之眼` `下界合金锭`<br>`哭泣黑曜石` **`下界之星`** `哭泣黑曜石`<br>`红石块` `末影之眼` `红石块` | `下界合金锭` `末影之眼` `下界合金锭`<br>`哭泣黑曜石` **`下界之星`** `哭泣黑曜石`<br>`侦测器` `末影之眼` `侦测器` |

---

## 版本兼容性与游戏公平性说明

### 1. 广泛的跨版本兼容性

| 维度 | 兼容范围与技术策略 |
|---|---|
| **Minecraft 版本** | **1.16.5 – 1.21.x – 26.x / 27.x+**（完整兼容传统 `1.x` 与 Mojang 年份版本号，零 NMS 依赖） |
| **服务端核心** | Spigot / Paper / Purpur 及主流衍生端 |
| **Java 运行时** | 以 **Java 8 字节码**编译并重定位全部内嵌依赖（含 `Java-WebSocket` 与 `slf4j-nop`），单一 JAR 运行于 Java 8 至 Java 25+ |
| **视觉自适应** | MC `1.19.4+`（含 `26.x+`）自动启用 3D `BlockDisplay` 发光 LED 与 `TextDisplay` 标签；`1.16.5–1.19.3` 自动降级为彩色红石粒子与 ActionBar HUD |

### 2. 游戏公平性、防作弊与服务器算力保护

| 风险点 | 防护设计与算力约束 |
|---|---|
| **防止 X-Ray 矿透作弊** | `/scan` 半径硬限制 (`<=3`) 且默认开启 `hide-buried-ores: true`，所有未暴露于空气的深埋矿物与刷怪笼统一脱敏为 `MASKED_STONE`；体素摄像头 `/snapshot` 仅沿视线追踪到**首个不透明表面**即停止，绝不穿墙。 |
| **防止玩家追踪与容器泄密** | 实体雷达默认半径 `<=8` 格，严格忽略**观察者模式**与**隐身药水**目标，默认隐藏玩家名 (`expose-player-names: false`)；邻接容器仅返回等同原版比较器的填充率，不暴露物品隐私 NBT。 |
| **防止区块强加载拖垮服端** | 使用插件区块票据，不写入存档的强加载列表，崩溃后不残留；仅钻石及以上解锁按需区块加载；内置全局上限 (`max-global-chunks: 16`)、单玩家上限 (`2`)、TTL 到期自动释放，且 **TPS 低于阈值时立即停止新加载并紧急释放临时租约**。 |
| **杜绝廉价基岩破坏平衡** | 不设“仅所有者可破坏”或虚假防爆锁，完全遵循底座原版硬度与抗爆性（如木制可被正常挖毁/炸毁，下界合金天然抗爆），并自动尊重 WorldGuard / Residence / GriefPrevention 等领地插件；方块一旦被破坏，旧 API 链接立即失效。 |
| **防止高频接口滥用与红石卡服** | Cloudflare 边缘令牌桶 + 分级单方块 / 单玩家 / 全服三级限流 + **TPS 自适应降频**（TPS < 18.5 线性平滑降额，TPS < 16.0 自动紧急降至 15%）+ 每 Tick 红石写入预算上限 + 管理员一键远程熔断。 |

---

## 快速部署指南

### 方式 A：直连端口模式（开箱即用）

1. 从 [Releases](https://github.com/jiangmuran/APIBlock/releases) 下载 `APIBlock-1.0.0.jar` 放入服务端 `plugins/` 目录并启动。
2. 编辑 `plugins/APIBlock/config.yml`，将 `transport.direct.public-url` 改为你的公网地址（如 `http://play.example.com:8765`）。
3. 执行 `/apiblock reload`，在游戏中合成并放置 APIBlock 即可点击链接使用。

### 方式 B：Cloudflare Worker 反向连接模式（免开公网端口）

```bash
cd worker
npm install
npx wrangler secret put TUNNEL_SECRET   # 设置自定义长随机密钥
npx wrangler deploy                     # 部署并记录生成的 *.workers.dev 域名
```

在 MC 服务器的 `plugins/APIBlock/config.yml` 中开启 Worker 通道并执行 `/apiblock reload`：

```yaml
primary-link-mode: "worker"
transport:
  direct:
    enabled: false      # 也可保持 true，与 Worker 双通道并行
  worker:
    enabled: true
    public-url: "https://apiblock-bridge.your-subdomain.workers.dev"
    secret: "与 TUNNEL_SECRET 一致的密钥"
```

---

## REST 与 SSE API 速查

鉴权支持 `Authorization: Bearer <token>`、`X-API-Token: <token>` 或 `?token=<token>`。

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/api/v1/health` | 健康检查、通道类型、MC 版本与服务器 TPS |
| `GET` | `/api/v1/blocks/{id}` | 方块信息、等级能力、耐久度、区块状态及 6 面强度 |
| `GET` | `/api/v1/blocks/{id}/faces/{face}` | 读取单面强度（附加 `?format=raw` 返回纯数字） |
| `POST` | `/api/v1/blocks/{id}/faces/{face}` | Output 控制单面：`{"power":15}` / `{"on":true}` / `{"power":15,"durationMs":500}` |
| `POST` | `/api/v1/blocks/{id}/faces` | Output 批量更新（铁制+）：`{"faces":{"north":15,"up":4}}` |
| `GET` | `/api/v1/blocks/{id}/sensors` | 环境传感：光照/天气（石制+）、邻接方块与容器（铁制+）、实体雷达（钻石+） |
| `GET` | `/api/v1/blocks/{id}/scan?radius=2` | 有限半径防矿透 3D 方块扫描（钻石+） |
| `GET` | `/api/v1/blocks/{id}/snapshot?face=north` | 防透视体素射线抓拍（钻石+，附 `&format=svg` 直接返回图像） |
| `POST` | `/api/v1/blocks/{id}/chunk` | 临时唤醒/续租区块加载（钻石+）：`{"keepLoadedSeconds":30}` |
| `GET` | `/api/v1/blocks/{id}/stream` | SSE 实时事件流（红石与活塞移动坐标实时推送） |
| `GET` | `/api/v1/admin/blocks` | 管理员全局监控与方块列表（`/apiblock admin` 获取令牌） |

## 游戏内指令与权限

| 指令 | 权限 | 说明 |
|---|---|---|
| `/apiblock list` | `apiblock.use`（默认全员） | 列出自己放置的 APIBlock 及直达链接 |
| `/apiblock rename <ID> <名称>` | `apiblock.use` | 自定义方块显示名称 |
| `/apiblock regen <ID>` | `apiblock.use` | 重置方块密钥（立即作废旧链接） |
| `/apiblock status` | `apiblock.use` | 查看版本、TPS、动态限流系数与双通道连接状态 |
| `/apiblock admin` | `apiblock.admin`（默认 OP） | 生成限时管理员 Web 总控登录链接 |
| `/apiblock give <玩家> <output\|input> [等级] [数量]` | `apiblock.admin` | 发放指定等级的 APIBlock |
| `/apiblock reload` | `apiblock.admin` | 热重载配置、配方与通信通道 |

## 从源码构建

```bash
# 1. 构建单文件 Web UI 并自动嵌入 plugin 与 worker
cd web && npm install && npm run build

# 2. 编译打包 Spigot 插件（产物：plugin/target/APIBlock-1.0.0.jar）
cd ../plugin && mvn clean package

# 3. 校验或部署 Cloudflare Worker
cd ../worker && npm install && npm run typecheck

# (可选) 重新生成 README SVG 图表资源
cd .. && node scripts/generate-assets.mjs
```

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。
