<div align="center">

# ⚡ APIBlock

**A survival-craftable bidirectional Redstone-to-API bridge block for Minecraft Spigot / Paper servers.**

[![Minecraft](https://img.shields.io/badge/Minecraft-1.16.5%20~%2026.x%2B-22c55e?style=flat-square&logo=minecraft)](https://github.com/jiangmuran/APIBlock)
[![Java](https://img.shields.io/badge/Java-8%20~%2025%2B-f59e0b?style=flat-square&logo=openjdk)](https://github.com/jiangmuran/APIBlock)
[![Cloudflare Workers](https://img.shields.io/badge/Cloudflare%20Worker-Reverse%20Tunnel-f38020?style=flat-square&logo=cloudflare)](https://github.com/jiangmuran/APIBlock/tree/main/worker)
[![CI](https://img.shields.io/github/actions/workflow/status/jiangmuran/APIBlock/ci.yml?style=flat-square&label=CI)](https://github.com/jiangmuran/APIBlock/actions)
[![License: MIT](https://img.shields.io/badge/License-MIT-6366f1?style=flat-square)](LICENSE)

[简体中文](README.md) · **English**

</div>

---

## ✨ Overview

**APIBlock** lets survival players craft and place a programmable redstone bridge block whose **6 faces (`NORTH`, `SOUTH`, `EAST`, `WEST`, `UP`, `DOWN`)** connect directly to external **HTTP / SSE APIs** and a sleek embedded **Web Console**:

- **⚡ Output Mode**: Placing the block generates a clickable capability URL. Control any face's redstone state (ON/OFF, **exact 0–15 analog power**, and timed pulses via `durationMs`) from the Web UI or REST API.
- **📡 Input Mode**: Read incoming redstone power (**0–15**) on all 6 faces via JSON, plain numeric output (`?format=raw` for ESP32 / Home Assistant), or real-time **Server-Sent Events (SSE)**.
- **🔗 Clickable Link = Live Console + API Docs**: Opening the in-game link brings you straight to an interactive **3D isometric cube visualizer**, live durability & sensor/camera panels, and **pre-populated API docs (cURL / JS / Python / SSE / LLM) with a built-in live playground**.
- **🛡 Admin Fleet Console**: Run `/apiblock admin` to mint a time-limited admin link displaying server TPS, request/throttle telemetry, and every APIBlock across all worlds—with remote kill-switch, zero-out, repair, token rotation, and removal.

---

## 🧠 Architecture & How It Works

APIBlock supports **two transport modes** out of the box—either standalone or running simultaneously:
1. **Cloudflare Worker Reverse Tunnel** — Your Minecraft server dials **outbound** over WSS to a Cloudflare Worker Durable Object (zero inbound firewall ports required!).
2. **Direct Port Mode** — Built-in single-port HTTP/1.1 + SSE server hosted directly by the Minecraft server.

```mermaid
flowchart LR
    User["🌐 Web UI / Python / IoT / LLM Agent"]

    subgraph Edge["Mode A: Cloudflare Worker (Zero Open Ports on MC)"]
        CFW["Cloudflare Worker<br/>Edge-Served Single-File Web UI"]
        DO["Durable Object (BridgeHub)<br/>Edge Rate-Limit · SSE Fan-Out · Multiplexing"]
        CFW --> DO
    end

    subgraph MC["Minecraft Server (Spigot / Paper / Purpur)"]
        WTC["WorkerTunnelClient<br/>Outbound Reverse WSS Tunnel"]
        DHS["DirectHttpServer<br/>Mode B: Embedded HTTP + SSE"]
        Router["ApiRouter + 3-Tier TPS-Aware Rate Limiter + Durability"]
        Engine["RedstoneEngine (Tick Coalescing + O(1) Chunk Index)"]
        World["WorldSensor / VoxelCamera / ChunkLease / 3D Displays"]
        WTC --> Router
        DHS --> Router
        Router --> Engine
        Router --> World
    end

    User -- "HTTPS / SSE" --> CFW
    User -. "HTTP / SSE (Direct Mode)" .-> DHS
    WTC == "Outbound Reverse WSS" ==> DO
```

### Under the Hood
- **Per-Face 0–15 Redstone Output (Zero NMS)**: Sets exact `AnaloguePowerable` strength (`0–15`) on adjacent `REDSTONE_WIRE` and pins it inside `BlockRedstoneEvent` via O(1) spatial lookup—plus direct-touch support for Redstone Lamps, Doors, Trapdoors, Fence Gates, and Note Blocks. Rapid API writes within the same tick coalesce automatically (last-write-wins) under a strict per-tick update budget (`max-redstone-updates-per-tick`).
- **Near-Zero Overhead Input Tracking**: `BlockPhysicsEvent` and `BlockRedstoneEvent` skip untouched chunks in O(1) with zero object allocations; dirty Input blocks are scanned at most once per tick and emit SSE events only on actual value transitions.
- **Edge SSE Fan-Out**: In Cloudflare Worker mode, MC emits a single event frame per change to the Durable Object, which fans it out to hundreds of concurrent viewers at the Cloudflare edge.
- **Leak-Free 3D Visuals**: On MC `1.19.4+` (including `1.20.x`, `1.21.x`, and `26.x+`), reflection spawns non-persistent (`persistent=false`) 3D `BlockDisplay` glowing LED pads on all 6 faces plus a compact `TextDisplay` durability badge—gracefully falling back to colored dust particles on `1.16.5–1.19.3`.

---

## 🎯 What Can You Build? (Use Cases)

| Use Case | Recommended Tier | How It Works |
|---|---|---|
| **🧮 External-Compute Redstone ALU / Calculator** | Stone / Iron | Each face carries 4 bits (`0–15`), making **one APIBlock a 24-bit parallel bus**. Offload heavy math, sorting, cryptography, or game logic to Python/Node while keeping authentic redstone I/O in-game. |
| **🪤 Smart Intruder Traps & Alerts** | Diamond | Hide an Input block behind tripwires/sculk sensors. On SSE trigger, query `/sensors` (entity radar) + `/snapshot?format=svg` (voxel camera capture), forward the alert to Discord/Telegram, and trigger an Output trap remotely. |
| **🏭 Large Technical Farms & World-Eater Control** | Iron / Diamond / Netherite | Monitor chest fill ratios (`container.fillRatio`) to auto-halt farms before item overflow; wake remote farms on demand via `POST /chunk`; mount APIBlocks on **piston flying machines / tunnel bores** to stream live `(x, y, z)` coordinates and inspect terrain ahead. |
| **🤖 LLM / AI Agent Tools (Eyes & Hands in MC)** | Diamond / Eternal | Expose `/sensors`, `/snapshot?format=svg` (directly readable by vision LLMs), and `/faces` as MCP or Function Calling tools so an AI assistant can inspect your base and control doors, lighting, or redstone machinery. |
| **📊 Live Telemetry & Smart-Home Automation** | Iron / Diamond | Pipe SSE streams into Grafana, Prometheus, or Home Assistant—track farm rates, sync in-game weather to real-world desk LEDs, or trigger in-game fireworks from a phone shortcut. |

---

## 🏆 6-Tier Survival Progression Matrix

Designed for both **Day-1 survival accessibility** and **large-scale factory mass production** (every recipe yields **×2**), culminating in an **infinite-durability Nether Star** endgame tier:

| Tier | Yield | Durability (Ops) | Rate Limit (RPS / Burst) | Redstone Precision | Unlocked Capabilities | Base Block (Out / In) | Sneak+Right-Click Repair (+25%) |
|---|---|---|---|---|---|---|---|
| **`WOOD`** | **×2** | `1,500` | `2/s` (`4`) | ON / OFF (`0` or `15`) | Coords + 6-face binary I/O | Stripped Dark Oak / Stripped Oak Wood | Any Planks |
| **`STONE`** | **×2** | `8,000` | `5/s` (`10`) | **0–15 Analog + Pulse** | + Basic Sensors (light, weather, time, biome) | Smooth Stone / Chiseled Stone Bricks | Cobblestone / Stone |
| **`IRON`** | **×2** | `30,000` | `12/s` (`24`) | + Batch `/faces` | + **6-Face Neighbors & Container Fill** + **Piston Movable** | Iron Block / Chiseled Polished Blackstone | Iron Ingot |
| **`DIAMOND`** | **×2** | `150,000` | `20/s` (`40`) | Full Redstone | + **3D Scan (`r≤2`)** + **Entity Radar** + **Voxel Cam (`32×22`)** + **Chunk Lease (`30s`)** | Diamond Block / Prismarine Bricks | Diamond |
| **`NETHERITE`** | **×2** | `1,000,000` | `30/s` (`60`) | Full Redstone | + **3D Scan (`r≤3`)** + **Voxel Cam (`40×28`)** + **Chunk Lease (`120s`)** | Lodestone / Netherite Block | Netherite Ingot |
| **`ETERNAL`** | **×2** | **✦ ♾️ Infinite** | `45/s` (`90`) | Full Redstone | All features maxed + **Voxel Cam (`48×32`)** + **Chunk Lease (`300s`)** | Gilded Blackstone / Sea Lantern | Never degrades |

> **Fast Durability Inspection & Zero-Loss Maintenance**
> - **Crosshair ActionBar HUD**: Simply look at any APIBlock within 6 blocks to see its tier, color-coded durability bar, and live max signal right above your hotbar.
> - **3D Floating Badge & Web UI**: Displays remaining durability % (or `♾`) in-world and in the Web Console.
> - **Never Loses Your Wiring or URL**: At `0` durability, the block safely pauses instead of breaking. **Sneak + Right-Click** with its repair material restores `+25%`, and breaking the block preserves remaining durability in the dropped item.

---

## 🛠 Crafting Recipes (All Yield ×2)

> Recipes can be toggled in `config.yml`. Any tier supports shapeless mode conversion: **`Output + Observer ↔ Input + Redstone Torch`**.

| Tier | Output Recipe (3×3 → ×2) | Input Recipe (3×3 → ×2) |
|---|---|---|
| **`WOOD`** | `Log` `Plank` `Log`<br>`Cobble` `Redstone` `Cobble`<br>`Plank` `Redstone Torch` `Plank` | `Log` `Plank` `Log`<br>`Cobble` `Redstone` `Cobble`<br>`Plank` `Lever` `Plank` |
| **`STONE`** | `Stone` `Redstone` `Stone`<br>`Repeater` `Iron Nugget` `Repeater`<br>`Stone` `Redstone Torch` `Stone` | `Stone` `Redstone` `Stone`<br>`Repeater` `Iron Nugget` `Repeater`<br>`Stone` `Stone Pressure Plate` `Stone` |
| **`IRON`** | `Iron Ingot` `Redstone Torch` `Iron Ingot`<br>`Comparator` `Ender Pearl` `Comparator`<br>`Iron Ingot` `Redstone Block` `Iron Ingot` | `Iron Ingot` `Daylight Detector` `Iron Ingot`<br>`Comparator` `Ender Pearl` `Comparator`<br>`Iron Ingot` `Observer` `Iron Ingot` |
| **`DIAMOND`** | `Diamond` `Observer` `Diamond`<br>`Comparator` `Eye of Ender` `Comparator`<br>`Diamond` `Redstone Block` `Diamond` | `Diamond` `Daylight Detector` `Diamond`<br>`Comparator` `Eye of Ender` `Comparator`<br>`Diamond` `Observer` `Diamond` |
| **`NETHERITE`** | `Crying Obsidian` `Diamond` `Crying Obsidian`<br>`Comparator` `Netherite Ingot` `Comparator`<br>`Crying Obsidian` `Redstone Block` `Crying Obsidian` | `Crying Obsidian` `Diamond` `Crying Obsidian`<br>`Comparator` `Netherite Ingot` `Comparator`<br>`Crying Obsidian` `Observer` `Crying Obsidian` |
| **`ETERNAL`**<br>*(Infinite)* | `Netherite Ingot` `Eye of Ender` `Netherite Ingot`<br>`Crying Obsidian` **`Nether Star`** `Crying Obsidian`<br>`Redstone Block` `Eye of Ender` `Redstone Block` | `Netherite Ingot` `Eye of Ender` `Netherite Ingot`<br>`Crying Obsidian` **`Nether Star`** `Crying Obsidian`<br>`Observer` `Eye of Ender` `Observer` |

---

## ⚖️ Compatibility & Gameplay Fairness

### Broad Version & Runtime Compatibility
- **Minecraft Versions**: **1.16.5 – 1.21.x – 26.x / 27.x+** (explicitly parses both classic `1.x` and Mojang's year-based `26.x+` version format; zero NMS).
- **Server Software**: Spigot, Paper, Purpur, and compatible forks.
- **Java Runtime**: Compiled to **Java 8 bytecode** with shaded/relocated dependencies (`Java-WebSocket`, `slf4j-nop`), running cleanly on Java 8 through Java 25+.

### Anti-Cheat, Fairness & Server-Load Guards
- **Anti-X-Ray Protection**: `/scan` is bounded (`radius ≤ 3`) and masks buried ores & spawners (`hide-buried-ores: true`) as `MASKED_STONE`. The DDA Voxel Camera (`/snapshot`) halts at the first opaque block—100% line-of-sight only.
- **Privacy-Respecting Radar**: Entity radar defaults to `≤ 8` blocks, ignores Spectators and Invisible entities, and hides player names by default (`expose-player-names: false`). Adjacent containers report vanilla comparator fill ratios only.
- **Budgeted Chunk Loading**: Strictly capped globally (`max-global-chunks: 16`) and per-player (`2`) with automatic TTL expiry and immediate emergency release if TPS drops.
- **Multi-Tier Adaptive Rate Limiting**: Edge rate limit (CF Worker) + per-block (tier-based), per-player, and global token buckets + **TPS-aware dynamic throttling** (linearly scales down below 18.5 TPS and emergency-throttles to 15% below 16.0 TPS).

---

## 🚀 Quick Start

### Mode A: Direct Port
1. Drop `APIBlock-1.0.0.jar` from [Releases](https://github.com/jiangmuran/APIBlock/releases) into `plugins/` and restart.
2. Set `transport.direct.public-url` in `plugins/APIBlock/config.yml` (e.g. `http://your-domain:8765`) and run `/apiblock reload`.

### Mode B: Cloudflare Worker Reverse Tunnel (No Public MC Ports)
```bash
cd worker
npm install
npx wrangler secret put TUNNEL_SECRET
npx wrangler deploy
```
Configure `plugins/APIBlock/config.yml` and run `/apiblock reload`:
```yaml
primary-link-mode: "worker"
transport:
  direct:
    enabled: false
  worker:
    enabled: true
    public-url: "https://apiblock-bridge.your-subdomain.workers.dev"
    secret: "same-value-as-TUNNEL_SECRET"
```

---

## 🔌 REST & SSE API Reference

Authenticate via `Authorization: Bearer <token>`, `X-API-Token: <token>`, or `?token=<token>`.

| Method | Endpoint | Description |
|---|---|---|
| `GET` | `/api/v1/health` | Health check, transport mode, MC version, and server TPS |
| `GET` | `/api/v1/blocks/{id}` | Block metadata, tier capabilities, durability, chunk state, and all 6 faces |
| `GET` | `/api/v1/blocks/{id}/faces/{face}` | Single-face readout (`?format=raw` returns plain integer `0-15`) |
| `POST` | `/api/v1/blocks/{id}/faces/{face}` | Output write: `{"power":15}`, `{"on":true}`, or `{"power":15,"durationMs":500}` |
| `POST` | `/api/v1/blocks/{id}/faces` | Batch Output write (Iron+): `{"faces":{"north":15,"up":4}}` |
| `GET` | `/api/v1/blocks/{id}/sensors` | Light/weather/biome (Stone+), neighbors/containers (Iron+), entity radar (Diamond+) |
| `GET` | `/api/v1/blocks/{id}/scan?radius=2` | Anti-X-Ray bounded 3D local block scan (Diamond+) |
| `GET` | `/api/v1/blocks/{id}/snapshot?face=north` | Line-of-sight voxel raycast snapshot (Diamond+; add `&format=svg` for direct SVG image) |
| `POST` | `/api/v1/blocks/{id}/chunk` | Request temporary chunk lease (Diamond+): `{"keepLoadedSeconds":30}` |
| `GET` | `/api/v1/blocks/{id}/stream` | Real-time SSE stream (`event: state`) |
| `GET` | `/api/v1/admin/blocks` | Admin fleet overview & live server metrics (token via `/apiblock admin`) |

## 🔨 Building from Source

```bash
# 1. Build single-file Web UI and embed into plugin & worker
cd web && npm install && npm run build

# 2. Build & test Spigot plugin (output: plugin/target/APIBlock-1.0.0.jar)
cd ../plugin && mvn clean package

# 3. Typecheck Cloudflare Worker
cd ../worker && npm install && npm run typecheck
```

## 📄 License

Released under the [MIT License](LICENSE).
