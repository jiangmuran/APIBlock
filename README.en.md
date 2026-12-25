<div align="center">

![APIBlock Banner](docs/assets/hero-en.svg)

[![Minecraft](https://img.shields.io/badge/Minecraft-1.16.5%20~%2026.x%2B-22c55e?style=flat-square&logo=minecraft)](https://github.com/jiangmuran/APIBlock)
[![Java](https://img.shields.io/badge/Java-8%20~%2025%2B-f59e0b?style=flat-square&logo=openjdk)](https://github.com/jiangmuran/APIBlock)
[![Cloudflare Workers](https://img.shields.io/badge/Cloudflare%20Worker-Reverse%20Tunnel-f38020?style=flat-square&logo=cloudflare)](https://github.com/jiangmuran/APIBlock/tree/main/worker)
[![CI](https://img.shields.io/github/actions/workflow/status/jiangmuran/APIBlock/ci.yml?style=flat-square&label=CI)](https://github.com/jiangmuran/APIBlock/actions)
[![License: MIT](https://img.shields.io/badge/License-MIT-6366f1?style=flat-square)](LICENSE)

[简体中文](README.md) | **English**

</div>

---

## Overview

**APIBlock** is a survival-craftable Spigot / Paper / Purpur plugin that connects all **6 faces (`NORTH`, `SOUTH`, `EAST`, `WEST`, `UP`, `DOWN`)** of an in-game redstone block to external **HTTP / SSE APIs** and a built-in **Web Console**:

- **Output Mode**: Placing the block generates a clickable capability URL. Control each face's redstone state (ON/OFF, **exact 0–15 analog signal strength**, and timed pulses via `durationMs`) from the Web UI or REST API.
- **Input Mode**: Continuously measures incoming redstone power (**0–15**) on all 6 faces, accessible as JSON, plain numeric text (`?format=raw` for ESP32 / Home Assistant), or real-time **Server-Sent Events (SSE)**.
- **Direct Link = Console + Live Docs**: Clicking the in-game chat link opens a dedicated workspace with an interactive 3D isometric cube, durability & sensor/camera panels, and pre-populated API documentation (cURL / JS / Python / SSE / LLM) with a live playground.
- **Admin Fleet Console**: Run `/apiblock admin` to mint a time-limited admin link showing server TPS, request/throttle telemetry, and every APIBlock across all worlds—with remote kill-switch, zero-out, repair, token rotation, and removal.

---

## Web Console & In-Game 3D Block Appearance

The Web Console pairs a drag-to-orbit 3D block with one 15-step signal bar per face; drag a bar to set its strength. Red means output, blue means input. Below are a one-minute signal trace, surroundings, voxel camera, layer scanner, and ready-to-run code. It has light, dark, and system themes, works on phones, and its interface is in Chinese. Visit `/?demo=1` for an offline demo.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/webui-dark.png">
  <img alt="APIBlock Web Console" src="docs/assets/webui-light.png">
</picture>

In-game on MC `1.19.4+` (including `26.x+`), zero resource packs or client mods are required: non-persistent `BlockDisplay` primitives render 3-axis tier-matched chassis trim bands, dynamic 0–15 glowing face emitter cores, and a close-range durability badge:

![APIBlock In-Game 3D Appearance](docs/assets/block-appearance.svg)

---

## Architecture & How It Works

APIBlock ships with **two transport modes** out of the box—either standalone or running side by side:
1. **Cloudflare Worker Reverse Tunnel** — The Minecraft server initiates an **outbound** WSS connection to a Cloudflare Worker Durable Object (zero open inbound ports required on your MC host).
2. **Direct Port Mode** — Embedded single-port HTTP/1.1 + SSE server hosted directly inside the plugin.

![APIBlock Architecture](docs/assets/architecture-en.svg)

### Core Engineering Details

- **Per-Face 0–15 Analog Output (Zero NMS)**: Writes exact `AnaloguePowerable` strength (`0–15`) onto adjacent `REDSTONE_WIRE` and pins it inside `BlockRedstoneEvent` via O(1) spatial lookup, plus direct-touch support for Redstone Lamps, Doors, Trapdoors, Fence Gates, and Note Blocks. Multiple writes to the same face within a single tick coalesce automatically (last-write-wins) under a configurable per-tick budget (`max-redstone-updates-per-tick`).
- **Near-Zero Overhead Input Tracking**: Uses a `(world, chunkX, chunkZ)` spatial index so `BlockPhysicsEvent` and `BlockRedstoneEvent` skip untouched chunks in O(1) with zero allocations. Dirty Input blocks are scanned at most once per tick and publish SSE updates only when values change.
- **Cloudflare Edge SSE Fan-Out**: Static Web UI assets are served straight from Cloudflare Edge. The MC server pushes each state transition once over the reverse tunnel to the Durable Object, which fans it out to any number of concurrent viewers at the edge.
- **Leak-Free 3D Visuals**: On MC `1.19.4+` (including `1.20.x`, `1.21.x`, and `26.x+`), reflection renders non-persistent (`persistent=false`) 3D `BlockDisplay` LED pads on all 6 faces and a floating `TextDisplay` durability badge—cleanly falling back to colored dust particles on `1.16.5–1.19.3`.

---

## What Can You Build? (Use Cases)

![APIBlock Use Cases](docs/assets/use-cases-en.svg)

| Category | Recommended Tier | How It Works |
|---|---|---|
| **External-Compute Redstone ALU** | Stone / Iron | Each face carries 4 bits (`0–15`), turning **one APIBlock into a 24-bit parallel bus**. Offload heavy math, sorting, cryptography, or game logic to Python/Node while keeping authentic redstone I/O in-game. |
| **Smart Intruder Traps & Alerts** | Diamond | Wire tripwires or sculk sensors into an Input block. On SSE trigger, read `/sensors` (entity radar) and `/snapshot?format=svg` (voxel camera capture), forward alerts to Discord/Telegram, and trigger Output traps remotely. |
| **Large Technical Farms & World-Eaters** | Iron / Diamond / Netherite | Read chest fill ratios (`container.fillRatio`) to auto-halt farms before overflow; wake remote farms on demand via `POST /chunk`; mount APIBlocks on **piston flying machines / tunnel bores** to stream live `(x, y, z)` coordinates and inspect terrain ahead. |
| **LLM / AI Agent Eyes & Hands** | Diamond / Eternal | Expose `/sensors`, `/snapshot?format=svg` (directly viewable by multimodal LLMs), and `/faces` as MCP or Function Calling tools so an AI assistant can inspect your base and operate redstone machinery. |
| **Live Telemetry & Smart-Home IoT** | Iron / Diamond | Stream SSE events into Grafana, Prometheus, or Home Assistant to chart hourly farm yields, mirror in-game weather on real desk LEDs, or trigger in-game fireworks from a phone shortcut. |

---

## 6-Tier Survival Progression & Crafting Recipes

![APIBlock Tiers and Crafting Recipes](docs/assets/tiers-recipes-en.svg)

### Tier Capabilities & Durability Matrix

| Tier | Yield | Durability (Ops) | Rate Limit (RPS / Burst) | Redstone Precision | Unlocked Capabilities | Base Block (Out / In) | Sneak+Right-Click Repair (+25%) |
|---|---|---|---|---|---|---|---|
| `WOOD` | **x2** | `1,500` | `2/s` (`4`) | ON / OFF (`0` or `15`) | Coords + 6-face binary I/O | Stripped Dark Oak / Stripped Spruce | Any Planks |
| `STONE` | **x2** | `8,000` | `5/s` (`10`) | **0–15 Analog + Pulse** | + Basic Sensors (light, weather, time, biome) | Polished Andesite / Chiseled Stone Bricks | Cobblestone / Stone |
| `IRON` | **x2** | `30,000` | `12/s` (`24`) | + Batch `/faces` | + **6-Face Neighbors & Container Fill** + **Piston Movable** | Iron Block / Chiseled Polished Blackstone | Iron Ingot |
| `DIAMOND` | **x2** | `150,000` | `20/s` (`40`) | Full Redstone | + **3D Scan (`r<=2`)** + **Entity Radar** + **Voxel Cam (`32x22`)** + **Chunk Lease (`30s`)** | Diamond Block / Dark Prismarine | Diamond |
| `NETHERITE` | **x2** | `1,000,000` | `30/s` (`60`) | Full Redstone | + **3D Scan (`r<=3`)** + **Voxel Cam (`40x28`)** + **Chunk Lease (`120s`)** | Ancient Debris / Netherite Block | Netherite Ingot |
| `ETERNAL` | **x2** | **Infinite** | `45/s` (`90`) | Full Redstone | All features maxed + **Voxel Cam (`48x32`)** + **Chunk Lease (`300s`)** | Gilded Blackstone / Sea Lantern | Never degrades |

> See the living **[FEATURES.md](FEATURES.md)** for the complete feature matrix, piston physics details, and security architecture.

> **Fast Durability Inspection & Zero-Loss Maintenance**:
> 1. **Crosshair ActionBar HUD**: Look at any APIBlock within 6 blocks to see its tier, color-coded durability bar, and live max signal above your hotbar.
> 2. **3D Floating Badge & Web UI**: Shows remaining durability percentage (or infinite status) both in-world and in the Web Console.
> 3. **Never Loses Wiring or Links**: At `0` durability, the block safely pauses without breaking or invalidating its URL. **Sneak + Right-Click** with its repair material restores `+25%`, and breaking the block preserves remaining durability in the dropped item.

### Core 3x3 Crafting Recipes (All Yield x2)

> Recipes can be toggled in `config.yml`. Blocks at full durability support shapeless mode conversion within a tier: **`Output + Observer <-> Input + Redstone Torch`**; repair worn blocks first. Apart from conversion, an APIBlock cannot be used in vanilla crafting, smelting, or as fuel, so it cannot be turned back into valuable materials.

| Tier | Output Recipe (3x3 -> x2) | Input Recipe (3x3 -> x2) |
|---|---|---|
| **`WOOD`** (~12 logs equiv.) | `Log` `Plank` `Log`<br>`Cobble` `Redstone` `Cobble`<br>`Plank` `Redstone Torch` `Plank` | `Log` `Plank` `Log`<br>`Cobble` `Redstone` `Cobble`<br>`Plank` `Lever` `Plank` |
| **`STONE`** | `Stone` `Redstone` `Stone`<br>`Repeater` `Iron Nugget` `Repeater`<br>`Stone` `Redstone Torch` `Stone` | `Stone` `Redstone` `Stone`<br>`Repeater` `Iron Nugget` `Repeater`<br>`Stone` `Stone Pressure Plate` `Stone` |
| **`IRON`** | `Iron Ingot` `Redstone Torch` `Iron Ingot`<br>`Comparator` `Ender Pearl` `Comparator`<br>`Iron Ingot` `Redstone Block` `Iron Ingot` | `Iron Ingot` `Daylight Detector` `Iron Ingot`<br>`Comparator` `Ender Pearl` `Comparator`<br>`Iron Ingot` `Observer` `Iron Ingot` |
| **`DIAMOND`** | `Diamond` `Observer` `Diamond`<br>`Comparator` `Eye of Ender` `Comparator`<br>`Diamond` `Redstone Block` `Diamond` | `Diamond` `Daylight Detector` `Diamond`<br>`Comparator` `Eye of Ender` `Comparator`<br>`Diamond` `Observer` `Diamond` |
| **`NETHERITE`** | `Crying Obsidian` `Diamond` `Crying Obsidian`<br>`Comparator` `Netherite Ingot` `Comparator`<br>`Crying Obsidian` `Redstone Block` `Crying Obsidian` | `Crying Obsidian` `Diamond` `Crying Obsidian`<br>`Comparator` `Netherite Ingot` `Comparator`<br>`Crying Obsidian` `Observer` `Crying Obsidian` |
| **`ETERNAL`** (Infinite) | `Netherite Ingot` `Eye of Ender` `Netherite Ingot`<br>`Crying Obsidian` **`Nether Star`** `Crying Obsidian`<br>`Redstone Block` `Eye of Ender` `Redstone Block` | `Netherite Ingot` `Eye of Ender` `Netherite Ingot`<br>`Crying Obsidian` **`Nether Star`** `Crying Obsidian`<br>`Observer` `Eye of Ender` `Observer` |

---

## Compatibility & Gameplay Fairness

### Broad Version & Runtime Compatibility

| Dimension | Support Matrix |
|---|---|
| **Minecraft Versions** | **1.16.5 – 1.21.x – 26.x / 27.x+** (parses both classic `1.x` and Mojang's year-based `26.x+` versioning; zero NMS) |
| **Server Software** | Spigot, Paper, Purpur, and compatible forks |
| **Java Runtime** | Compiled to **Java 8 bytecode** with shaded/relocated dependencies (`Java-WebSocket`, `slf4j-nop`), running cleanly on Java 8 through Java 25+ |
| **Adaptive Visuals** | MC `1.19.4+` (including `26.x+`) renders 3D `BlockDisplay` LEDs and `TextDisplay` badges; `1.16.5–1.19.3` gracefully falls back to particles and ActionBar HUD |

### Anti-Cheat, Fairness & Server-Load Guards

| Risk Area | Built-In Safeguards |
|---|---|
| **Anti-X-Ray Protection** | `/scan` is hard-capped (`radius <= 3`) and masks buried ores & spawners (`hide-buried-ores: true`) as `MASKED_STONE`. The DDA Voxel Camera (`/snapshot`) halts at the first opaque block—strictly line-of-sight only. |
| **Privacy-Respecting Radar** | Entity radar defaults to `<= 8` blocks, ignores Spectators and Invisible entities, and hides player names by default (`expose-player-names: false`). Adjacent containers report vanilla comparator fill ratios only. |
| **Budgeted Chunk Loading** | Uses plugin chunk tickets, which are never saved to the world and cannot outlive a crash. Unlocked at Diamond+ with strict global (`max-global-chunks: 16`) and per-player (`2`) caps, automatic TTL expiry, and immediate emergency release if TPS drops. |
| **Zero Bedrock-Lock Exploit** | No owner-only break lock or artificial explosion immunity. Blocks obey authentic vanilla hardness and blast resistance (so cheap Wood blocks cannot be abused as unbreakable walls) while natively honoring land-claim plugins (WorldGuard / GriefPrevention / Towny). Breaking a block immediately revokes its old API URL. |
| **Multi-Tier Adaptive Rate Limiting** | Cloudflare edge rate limit + per-block (tier-based), per-player, and global token buckets + **TPS-aware dynamic throttling** (linearly scales down below 18.5 TPS and throttles to 15% below 16.0 TPS). |

---

## Quick Start

### Mode A: Direct Port

1. Download `APIBlock-1.0.0.jar` from [Releases](https://github.com/jiangmuran/APIBlock/releases), drop it into `plugins/`, and start the server.
2. Update `transport.direct.public-url` in `plugins/APIBlock/config.yml` (e.g. `http://your-domain:8765`) and run `/apiblock reload`.

### Mode B: Cloudflare Worker Reverse Tunnel (No Public MC Ports)

```bash
cd worker
npm install
npx wrangler secret put TUNNEL_SECRET
npx wrangler deploy
```

Enable the Worker transport in `plugins/APIBlock/config.yml` and run `/apiblock reload`:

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

## REST & SSE API Reference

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

## Building from Source

```bash
# 1. Build single-file Web UI and embed into plugin & worker
cd web && npm install && npm run build

# 2. Build & test Spigot plugin (output: plugin/target/APIBlock-1.0.0.jar)
cd ../plugin && mvn clean package

# 3. Typecheck Cloudflare Worker
cd ../worker && npm install && npm run typecheck

# (Optional) Regenerate README SVG diagrams
cd .. && node scripts/generate-assets.mjs
```

## License

Released under the [MIT License](LICENSE).
