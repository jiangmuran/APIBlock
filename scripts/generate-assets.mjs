import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const outDir = path.resolve(__dirname, '../docs/assets');
fs.mkdirSync(outDir, { recursive: true });

const SANS = `'Inter', -apple-system, BlinkMacSystemFont, 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', 'Noto Sans CJK SC', 'Segoe UI', sans-serif`;
const MONO = `'JetBrains Mono', 'Fira Code', ui-monospace, SFMono-Regular, Menlo, Consolas, monospace`;

function esc(s) {
  return String(s)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

function commonDefs(extra = '') {
  return `<defs>
    <pattern id="grid" width="32" height="32" patternUnits="userSpaceOnUse">
      <path d="M 32 0 L 0 0 0 32" fill="none" stroke="rgba(148,163,184,0.06)" stroke-width="1"/>
    </pattern>
    <linearGradient id="bgGrad" x1="0%" y1="0%" x2="100%" y2="100%">
      <stop offset="0%" stop-color="#0a0e17"/>
      <stop offset="50%" stop-color="#0f1524"/>
      <stop offset="100%" stop-color="#090d16"/>
    </linearGradient>
    <radialGradient id="redGlow" cx="50%" cy="50%" r="50%">
      <stop offset="0%" stop-color="rgba(255,77,66,0.34)"/>
      <stop offset="100%" stop-color="rgba(255,77,66,0)"/>
    </radialGradient>
    <radialGradient id="cyanGlow" cx="50%" cy="50%" r="50%">
      <stop offset="0%" stop-color="rgba(0,212,255,0.26)"/>
      <stop offset="100%" stop-color="rgba(0,212,255,0)"/>
    </radialGradient>
    <filter id="glowSoft" x="-30%" y="-30%" width="160%" height="160%">
      <feGaussianBlur stdDeviation="3.5" result="b"/>
      <feMerge><feMergeNode in="b"/><feMergeNode in="SourceGraphic"/></feMerge>
    </filter>
    <marker id="arrowCyan" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
      <path d="M 0 1 L 10 5 L 0 9 z" fill="#38bdf8"/>
    </marker>
    <marker id="arrowRed" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
      <path d="M 0 1 L 10 5 L 0 9 z" fill="#fb7185"/>
    </marker>
    <marker id="arrowOrange" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
      <path d="M 0 1 L 10 5 L 0 9 z" fill="#fb923c"/>
    </marker>
    <marker id="arrowSlate" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
      <path d="M 0 1 L 10 5 L 0 9 z" fill="#94a3b8"/>
    </marker>
    ${extra}
  </defs>`;
}

/** Draws a crisp isometric voxel block centered at (cx, cy) with radius r */
function drawIsoBlock(cx, cy, r, palette, ledColor = '#ff4d42', showSignals = false) {
  const dx = r * 0.866;
  const dy = r * 0.5;
  const topPts = `${cx},${cy - r} ${cx + dx},${cy - dy} ${cx},${cy} ${cx - dx},${cy - dy}`;
  const leftPts = `${cx - dx},${cy - dy} ${cx},${cy} ${cx},${cy + r} ${cx - dx},${cy + dy}`;
  const rightPts = `${cx + dx},${cy - dy} ${cx},${cy} ${cx},${cy + r} ${cx + dx},${cy + dy}`;

  const s = 0.44;
  const topPad = `${cx},${cy - r * (0.5 + s * 0.5)} ${cx + dx * s},${cy - dy} ${cx},${cy - r * (0.5 - s * 0.5)} ${cx - dx * s},${cy - dy}`;
  const lcx = cx - dx * 0.5, lcy = cy + dy * 0.5;
  const leftPad = `${lcx - dx * s * 0.5},${lcy - dy * s * 0.5 - r * s * 0.5} ${lcx + dx * s * 0.5},${lcy + dy * s * 0.5 - r * s * 0.5} ${lcx + dx * s * 0.5},${lcy + dy * s * 0.5 + r * s * 0.5} ${lcx - dx * s * 0.5},${lcy - dy * s * 0.5 + r * s * 0.5}`;
  const rcx = cx + dx * 0.5, rcy = cy + dy * 0.5;
  const rightPad = `${rcx - dx * s * 0.5},${rcy + dy * s * 0.5 - r * s * 0.5} ${rcx + dx * s * 0.5},${rcy - dy * s * 0.5 - r * s * 0.5} ${rcx + dx * s * 0.5},${rcy - dy * s * 0.5 + r * s * 0.5} ${rcx - dx * s * 0.5},${rcy + dy * s * 0.5 + r * s * 0.5}`;

  let beams = '';
  if (showSignals) {
    beams = `
      <g opacity="0.92">
        <line x1="${cx}" y1="${cy - r - 6}" x2="${cx}" y2="${cy - r - 48}" stroke="#ff4d42" stroke-width="2.5" stroke-dasharray="5 4"/>
        <circle cx="${cx}" cy="${cy - r - 52}" r="4.5" fill="#ff4d42" filter="url(#glowSoft)"/>
        <text x="${cx + 12}" y="${cy - r - 48}" fill="#fca5a5" font-family="${MONO}" font-size="11" font-weight="700">UP: 15</text>

        <line x1="${cx - dx - 6}" y1="${cy + dy * 0.25}" x2="${cx - dx - 52}" y2="${cy + dy * 0.25 + 24}" stroke="#38bdf8" stroke-width="2.5" stroke-dasharray="5 4"/>
        <circle cx="${cx - dx - 56}" cy="${cy + dy * 0.25 + 26}" r="4.5" fill="#38bdf8" filter="url(#glowSoft)"/>
        <text x="${cx - dx - 114}" y="${cy + dy * 0.25 + 45}" fill="#7dd3fc" font-family="${MONO}" font-size="11" font-weight="700">SOUTH: 12</text>

        <line x1="${cx + dx + 6}" y1="${cy + dy * 0.25}" x2="${cx + dx + 52}" y2="${cy + dy * 0.25 + 24}" stroke="#fb923c" stroke-width="2.5" stroke-dasharray="5 4"/>
        <circle cx="${cx + dx + 56}" cy="${cy + dy * 0.25 + 26}" r="4.5" fill="#fb923c" filter="url(#glowSoft)"/>
        <text x="${cx + dx + 34}" y="${cy + dy * 0.25 + 45}" fill="#fdba74" font-family="${MONO}" font-size="11" font-weight="700">EAST: 08</text>
      </g>`;
  }

  return `<g>
    ${beams}
    <polygon points="${topPts}" fill="${palette.top}" stroke="${palette.stroke}" stroke-width="1.5"/>
    <polygon points="${leftPts}" fill="${palette.left}" stroke="${palette.stroke}" stroke-width="1.5"/>
    <polygon points="${rightPts}" fill="${palette.right}" stroke="${palette.stroke}" stroke-width="1.5"/>
    <polygon points="${topPad}" fill="${ledColor}" opacity="0.92" filter="url(#glowSoft)"/>
    <polygon points="${leftPad}" fill="${ledColor}" opacity="0.72"/>
    <polygon points="${rightPad}" fill="${ledColor}" opacity="0.58"/>
    <circle cx="${cx}" cy="${cy}" r="${Math.max(2.5, r * 0.055)}" fill="#ffffff" opacity="0.9"/>
  </g>`;
}

// ============================================================================
// 1. HERO BANNER (ZH & EN)
// ============================================================================
function buildHero(lang) {
  const isZh = lang === 'zh';
  const subtitle = isZh
    ? '面向 Spigot / Paper 服务器的生存可合成红石 API 桥接方块'
    : 'Survival-Craftable Bidirectional Redstone-to-API Bridge for Spigot & Paper';
  const desc = isZh
    ? '六面 0-15 模拟红石 I/O  ·  Cloudflare Worker 反向隧道 + 直连端口  ·  内嵌 Web 控制台与体素相机'
    : '6-Face 0-15 Analog Redstone  ·  Cloudflare Worker Reverse Tunnel & Direct Port  ·  Web UI & Voxel Cam';

  const pills = isZh
    ? ['MC 1.16.5 - 26.x+', 'Java 8 - 25+ 零 NMS', '六阶耐久成长体系', '防矿透与 TPS 保护']
    : ['MC 1.16.5 - 26.x+', 'Java 8 - 25+ Zero NMS', '6-Tier Progression', 'Anti-X-Ray & TPS Guard'];

  const pillSvg = pills
    .map((label, i) => {
      const w = 170;
      const x = 420 + i * (w + 12);
      return `<g transform="translate(${x}, 244)">
        <rect width="${w}" height="32" rx="8" fill="rgba(30,41,59,0.85)" stroke="rgba(148,163,184,0.28)" stroke-width="1"/>
        <text x="${w / 2}" y="20" text-anchor="middle" fill="#e2e8f0" font-family="${SANS}" font-size="12.5" font-weight="600">${esc(label)}</text>
      </g>`;
    })
    .join('\n');

  return `<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="340" viewBox="0 0 1200 340">
  ${commonDefs()}
  <rect width="1200" height="340" rx="18" fill="url(#bgGrad)"/>
  <rect width="1200" height="340" rx="18" fill="url(#grid)"/>
  <circle cx="220" cy="180" r="190" fill="url(#redGlow)"/>
  <circle cx="960" cy="70" r="220" fill="url(#cyanGlow)"/>
  <rect x="1" y="1" width="1198" height="338" rx="17" fill="none" stroke="rgba(148,163,184,0.18)" stroke-width="1.5"/>

  ${drawIsoBlock(212, 184, 82, { top: '#334155', left: '#1e293b', right: '#0f172a', stroke: '#64748b' }, '#ff4d42', true)}

  <g transform="translate(420, 62)">
    <rect width="232" height="26" rx="13" fill="rgba(255,77,66,0.14)" stroke="rgba(255,77,66,0.42)"/>
    <circle cx="15" cy="13" r="4" fill="#ff4d42"/>
    <text x="27" y="17" fill="#fda4af" font-family="${MONO}" font-size="11.5" font-weight="700">SPIGOT PLUGIN + CF WORKER</text>
  </g>

  <text x="420" y="146" fill="#f8fafc" font-family="${SANS}" font-size="56" font-weight="800" letter-spacing="-1">APIBlock</text>
  <text x="682" y="144" fill="#38bdf8" font-family="${MONO}" font-size="18" font-weight="700">v1.0.0</text>
  <text x="420" y="186" fill="#cbd5e1" font-family="${SANS}" font-size="19" font-weight="600">${esc(subtitle)}</text>
  <text x="420" y="216" fill="#94a3b8" font-family="${SANS}" font-size="13">${esc(desc)}</text>

  ${pillSvg}

  <text x="420" y="308" fill="#64748b" font-family="${MONO}" font-size="11.5">OUTPUT (0-15 ANALOG / PULSE)  |  INPUT (REAL-TIME SSE)  |  VOXEL CAMERA  |  PISTON MOVABLE</text>
</svg>`;
}

// ============================================================================
// 2. SYSTEM ARCHITECTURE DIAGRAM (ZH & EN) — Clean Non-Crossing Lanes
// ============================================================================
function buildArchitecture(lang) {
  const isZh = lang === 'zh';
  const t = isZh
    ? {
        title: 'APIBlock 双通道系统架构与实时数据流',
        sub: '支持 Cloudflare Worker 免公网端口反向隧道 与 直连端口模式独立或并行运行',
        clientsTitle: '外部客户端与生态接入',
        clientsItems: ['浏览器 Web 控制台 (点击直达)', 'Python / Node.js / cURL 脚本', 'ESP32 / Home Assistant 物联网', 'LLM / AI Agent (MCP / Vision)'],
        edgeTitle: '通道 A : Cloudflare Worker (免开公网端口)',
        cfwTitle: 'Cloudflare Worker 边缘入口',
        cfwDesc1: '静态 Web UI 边缘零回源分发',
        cfwDesc2: 'CORS 预检与基础路由',
        doTitle: 'Durable Object (BridgeHub)',
        doDesc1: '边缘令牌桶限流 + 请求多路复用',
        doDesc2: 'SSE 多人扇出 (MC 端 O(1) 开销)',
        mcTitle: 'Minecraft 服务端 (Spigot / Paper / Purpur)',
        wtcTitle: 'WorkerTunnelClient',
        wtcDesc1: 'MC 主动向外拨号 WSS',
        wtcDesc2: '指数退避重连 + 15s 心跳',
        dhsTitle: '通道 B : DirectHttpServer',
        dhsDesc1: '单端口 HTTP/1.1 + SSE',
        dhsDesc2: '内嵌同一套 Web UI',
        routerTitle: '统一 ApiRouter 核心网关',
        routerDesc: 'Token 鉴权 · 等级能力校验 · 耐久扣除 · 三级 TPS 自适应限流',
        engineTitle: 'RedstoneEngine 红石引擎',
        engineDesc: 'Tick 合并 · 写入预算 · O(1) 过滤',
        worldTitle: '世界感知与视觉子系统',
        worldDesc: '传感 · 体素相机 · 区块租约 · 3D LED',
        arrowDirect: '通道 B : 直连 HTTP / SSE',
        arrowHttps: 'HTTPS / SSE',
      }
    : {
        title: 'APIBlock Dual-Transport System Architecture',
        sub: 'Run Cloudflare Worker Reverse WSS Tunnel (Zero Open Ports) and/or Direct Port Mode Simultaneously',
        clientsTitle: 'External Clients & Integrations',
        clientsItems: ['Embedded Web Console (Direct Link)', 'Python / Node.js / cURL Scripts', 'ESP32 / Home Assistant IoT', 'LLM / AI Agents (MCP & Vision)'],
        edgeTitle: 'Mode A : Cloudflare Worker (Zero MC Ports)',
        cfwTitle: 'Cloudflare Worker Edge Router',
        cfwDesc1: 'Edge-served Single-File Web UI',
        cfwDesc2: 'CORS preflight & static routing',
        doTitle: 'Durable Object (BridgeHub)',
        doDesc1: 'Edge rate limit & RPC multiplexer',
        doDesc2: 'SSE fan-out (O(1) traffic on MC)',
        mcTitle: 'Minecraft Server (Spigot / Paper / Purpur)',
        wtcTitle: 'WorkerTunnelClient',
        wtcDesc1: 'Outbound reverse WSS dialer',
        wtcDesc2: 'Backoff reconnect + 15s ping',
        dhsTitle: 'Mode B : DirectHttpServer',
        dhsDesc1: 'Single-port HTTP/1.1 + SSE',
        dhsDesc2: 'Serves embedded Web UI directly',
        routerTitle: 'Unified ApiRouter Gateway',
        routerDesc: 'Token Auth · Tier Gating · Durability · 3-Tier TPS Rate Limiter',
        engineTitle: 'RedstoneEngine (Main Thread)',
        engineDesc: 'Tick Coalesce · Budget Cap · O(1) Filter',
        worldTitle: 'World Sensors & Visual Subsystem',
        worldDesc: 'Sensors · VoxelCam · ChunkLease · 3D LED',
        arrowDirect: 'Mode B : Direct HTTP / SSE',
        arrowHttps: 'HTTPS / SSE',
      };

  const clientBoxes = t.clientsItems
    .map((item, idx) => {
      const y = 148 + idx * 80;
      return `<g transform="translate(44, ${y})">
        <rect width="234" height="58" rx="10" fill="#131b2c" stroke="rgba(56,189,248,0.35)" stroke-width="1.2"/>
        <rect x="0" y="0" width="5" height="58" rx="2.5" fill="#38bdf8"/>
        <text x="18" y="34" fill="#e2e8f0" font-family="${SANS}" font-size="13" font-weight="600">${esc(item)}</text>
      </g>`;
    })
    .join('\n');

  return `<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="548" viewBox="0 0 1200 548">
  ${commonDefs()}
  <rect width="1200" height="548" rx="16" fill="url(#bgGrad)"/>
  <rect width="1200" height="548" rx="16" fill="url(#grid)"/>
  <rect x="1" y="1" width="1198" height="546" rx="15" fill="none" stroke="rgba(148,163,184,0.18)" stroke-width="1.5"/>

  <text x="32" y="44" fill="#f8fafc" font-family="${SANS}" font-size="22" font-weight="800">${esc(t.title)}</text>
  <text x="32" y="68" fill="#94a3b8" font-family="${SANS}" font-size="13">${esc(t.sub)}</text>

  <!-- Column 1: Clients -->
  <rect x="28" y="96" width="266" height="422" rx="14" fill="rgba(15,23,42,0.72)" stroke="rgba(148,163,184,0.18)"/>
  <text x="44" y="126" fill="#7dd3fc" font-family="${SANS}" font-size="13.5" font-weight="700">${esc(t.clientsTitle)}</text>
  ${clientBoxes}

  <!-- Column 2 Top: Mode A Cloudflare Edge -->
  <rect x="356" y="96" width="298" height="258" rx="14" fill="rgba(251,146,60,0.06)" stroke="rgba(251,146,60,0.4)" stroke-dasharray="6 4"/>
  <text x="372" y="122" fill="#fdba74" font-family="${SANS}" font-size="12.5" font-weight="700">${esc(t.edgeTitle)}</text>

  <g transform="translate(372, 138)">
    <rect width="266" height="84" rx="10" fill="#171f33" stroke="rgba(251,146,60,0.42)"/>
    <text x="14" y="26" fill="#fed7aa" font-family="${SANS}" font-size="13" font-weight="700">${esc(t.cfwTitle)}</text>
    <text x="14" y="48" fill="#94a3b8" font-family="${SANS}" font-size="11.5">${esc(t.cfwDesc1)}</text>
    <text x="14" y="67" fill="#64748b" font-family="${SANS}" font-size="11">${esc(t.cfwDesc2)}</text>
  </g>
  <line x1="505" y1="222" x2="505" y2="246" stroke="#fb923c" stroke-width="2" marker-end="url(#arrowOrange)"/>
  <g transform="translate(372, 250)">
    <rect width="266" height="88" rx="10" fill="#171f33" stroke="rgba(251,146,60,0.55)"/>
    <text x="14" y="26" fill="#fed7aa" font-family="${SANS}" font-size="13" font-weight="700">${esc(t.doTitle)}</text>
    <text x="14" y="48" fill="#94a3b8" font-family="${SANS}" font-size="11.5">${esc(t.doDesc1)}</text>
    <text x="14" y="68" fill="#cbd5e1" font-family="${SANS}" font-size="11.2">${esc(t.doDesc2)}</text>
  </g>

  <!-- Column 2 Bottom: Mode B Direct Port -->
  <rect x="356" y="380" width="298" height="138" rx="14" fill="rgba(56,189,248,0.06)" stroke="rgba(56,189,248,0.42)" stroke-dasharray="6 4"/>
  <text x="372" y="406" fill="#7dd3fc" font-family="${SANS}" font-size="12.5" font-weight="700">${esc(t.arrowDirect)}</text>
  <g transform="translate(372, 420)">
    <rect width="266" height="82" rx="10" fill="#131c2e" stroke="rgba(56,189,248,0.5)"/>
    <text x="14" y="26" fill="#7dd3fc" font-family="${SANS}" font-size="13" font-weight="700">${esc(t.dhsTitle)}</text>
    <text x="14" y="48" fill="#cbd5e1" font-family="${SANS}" font-size="11.5">${esc(t.dhsDesc1)}</text>
    <text x="14" y="67" fill="#94a3b8" font-family="${SANS}" font-size="11">${esc(t.dhsDesc2)}</text>
  </g>

  <!-- Arrows from Clients -> Mode A & Mode B -->
  <path d="M 294 180 L 368 180" fill="none" stroke="#38bdf8" stroke-width="2.2" marker-end="url(#arrowCyan)"/>
  <text x="331" y="170" text-anchor="middle" fill="#7dd3fc" font-family="${MONO}" font-size="10">${esc(t.arrowHttps)}</text>

  <path d="M 294 460 L 368 460" fill="none" stroke="#38bdf8" stroke-width="2.2" stroke-dasharray="5 4" marker-end="url(#arrowCyan)"/>
  <text x="331" y="450" text-anchor="middle" fill="#7dd3fc" font-family="${MONO}" font-size="10">HTTP/SSE</text>

  <!-- Column 3: Minecraft Server Core -->
  <rect x="742" y="96" width="430" height="422" rx="14" fill="rgba(255,77,66,0.05)" stroke="rgba(255,77,66,0.34)"/>
  <text x="760" y="124" fill="#fca5a5" font-family="${SANS}" font-size="13.5" font-weight="700">${esc(t.mcTitle)}</text>

  <!-- WorkerTunnelClient (Full Width, aligned with DO!) -->
  <g transform="translate(760, 142)">
    <rect width="394" height="72" rx="10" fill="#151d30" stroke="rgba(251,146,60,0.5)"/>
    <text x="16" y="27" fill="#fdba74" font-family="${MONO}" font-size="13" font-weight="700">${esc(t.wtcTitle)}</text>
    <text x="16" y="51" fill="#cbd5e1" font-family="${SANS}" font-size="11.5">${esc(t.wtcDesc1)}  ·  ${esc(t.wtcDesc2)}</text>
  </g>

  <!-- Reverse WSS Arrow: MC WorkerTunnelClient -> CF Durable Object (ZERO crossings!) -->
  <path d="M 760 178 L 680 178 L 680 294 L 642 294" fill="none" stroke="#fb923c" stroke-width="2.6" marker-end="url(#arrowOrange)"/>
  <rect x="646" y="218" width="76" height="34" rx="6" fill="#1c1410" stroke="rgba(251,146,60,0.55)"/>
  <text x="684" y="232" text-anchor="middle" fill="#fdba74" font-family="${MONO}" font-size="9" font-weight="700">REVERSE</text>
  <text x="684" y="245" text-anchor="middle" fill="#fed7aa" font-family="${MONO}" font-size="9" font-weight="700">WSS TUNNEL</text>

  <!-- Direct Port Arrow: Mode B DirectHttpServer -> ApiRouter (ZERO crossings!) -->
  <path d="M 638 460 L 718 460 L 718 286 L 756 286" fill="none" stroke="#38bdf8" stroke-width="2.2" stroke-dasharray="5 4" marker-end="url(#arrowCyan)"/>

  <!-- ApiRouter -->
  <g transform="translate(760, 240)">
    <rect width="394" height="72" rx="10" fill="#1a1f36" stroke="rgba(168,85,247,0.5)"/>
    <text x="16" y="28" fill="#d8b4fe" font-family="${SANS}" font-size="13.5" font-weight="700">${esc(t.routerTitle)}</text>
    <text x="16" y="52" fill="#94a3b8" font-family="${SANS}" font-size="11.5">${esc(t.routerDesc)}</text>
  </g>

  <!-- RedstoneEngine + World Services -->
  <g transform="translate(760, 336)">
    <rect width="190" height="84" rx="10" fill="#1b1622" stroke="rgba(255,77,66,0.45)"/>
    <text x="12" y="26" fill="#fda4af" font-family="${SANS}" font-size="12.5" font-weight="700">${esc(t.engineTitle)}</text>
    <text x="12" y="49" fill="#94a3b8" font-family="${SANS}" font-size="10.5">${esc(t.engineDesc)}</text>
    <text x="12" y="69" fill="#fca5a5" font-family="${MONO}" font-size="10">0-15 Analog + Pulse</text>
  </g>
  <g transform="translate(964, 336)">
    <rect width="190" height="84" rx="10" fill="#13222b" stroke="rgba(16,185,129,0.45)"/>
    <text x="12" y="26" fill="#6ee7b7" font-family="${SANS}" font-size="12.5" font-weight="700">${esc(t.worldTitle)}</text>
    <text x="12" y="49" fill="#94a3b8" font-family="${SANS}" font-size="10.5">${esc(t.worldDesc)}</text>
    <text x="12" y="69" fill="#6ee7b7" font-family="${MONO}" font-size="10">Anti-X-Ray + Zero Leak</text>
  </g>

  <!-- Storage Footer -->
  <g transform="translate(760, 444)">
    <rect width="394" height="50" rx="9" fill="#0f172a" stroke="rgba(148,163,184,0.28)"/>
    <text x="197" y="30" text-anchor="middle" fill="#cbd5e1" font-family="${MONO}" font-size="11.5">BlockRepository  |  O(1) Spatial Index  |  Atomic Async JSON</text>
  </g>

  <!-- Clean Internal Connectors -->
  <line x1="957" y1="214" x2="957" y2="236" stroke="#fb923c" stroke-width="1.8" marker-end="url(#arrowOrange)"/>
  <line x1="855" y1="312" x2="855" y2="332" stroke="#fb7185" stroke-width="1.8" marker-end="url(#arrowRed)"/>
  <line x1="1059" y1="312" x2="1059" y2="332" stroke="#38bdf8" stroke-width="1.8" marker-end="url(#arrowCyan)"/>
  <line x1="957" y1="420" x2="957" y2="440" stroke="#94a3b8" stroke-width="1.6" marker-end="url(#arrowSlate)"/>
</svg>`;
}

// Clean up that extra stub path in architecture! Let's fix the Direct Port bypass arrow right before saving.

// ============================================================================
// 3. WEB UI & VOXEL CAMERA REFERENCE PREVIEW
// ============================================================================
function buildWebUiPreview() {
  const camW = 28, camH = 18;
  const pixSize = 7;
  let camRects = '';
  for (let y = 0; y < camH; y++) {
    for (let x = 0; x < camW; x++) {
      let c = '#5ea0f5';
      if (y < 4) c = '#4c8ee6';
      else if (y >= 13) c = (x + y) % 3 === 0 ? '#508a37' : '#5d9c42';
      else if (x >= 7 && x <= 20 && y >= 6 && y <= 12) {
        if (x >= 12 && x <= 14 && y >= 9) c = '#475569';
        else if ((x === 10 || x === 16) && y === 8) c = '#f59e0b';
        else if (y === 6) c = '#475569';
        else c = (x + y) % 2 === 0 ? '#7e8491' : '#717784';
      } else if (x >= 2 && x <= 5 && y >= 8 && y <= 12) {
        c = y <= 10 ? '#3d7a2f' : '#8b6343';
      } else if (x === 23 && y >= 10 && y <= 12) {
        c = '#38bdf8';
      }
      camRects += `<rect x="${x * pixSize}" y="${y * pixSize}" width="${pixSize}" height="${pixSize}" fill="${c}"/>`;
    }
  }

  const faces = [
    { name: 'UP', zh: '+Y', val: 15, x: 36, y: 316 },
    { name: 'NORTH', zh: '-Z', val: 12, x: 326, y: 316 },
    { name: 'EAST', zh: '+X', val: 8, x: 36, y: 392 },
    { name: 'SOUTH', zh: '+Z', val: 0, x: 326, y: 392 },
    { name: 'WEST', zh: '-X', val: 4, x: 36, y: 468 },
    { name: 'DOWN', zh: '-Y', val: 0, x: 326, y: 468 },
  ];

  const faceCards = faces
    .map((f) => {
      const on = f.val > 0;
      const barW = Math.round((f.val / 15) * 190);
      return `<g transform="translate(${f.x}, ${f.y})">
        <rect width="274" height="64" rx="10" fill="#151d2f" stroke="${on ? 'rgba(255,77,66,0.5)' : 'rgba(148,163,184,0.14)'}"/>
        <text x="14" y="23" fill="#f1f5f9" font-family="${MONO}" font-size="12" font-weight="700">${f.name} <tspan fill="#64748b" font-weight="400">${f.zh}</tspan></text>
        <text x="260" y="25" text-anchor="end" fill="${on ? '#ff7b72' : '#475569'}" font-family="${MONO}" font-size="17" font-weight="800">${f.val}</text>
        <rect x="14" y="38" width="190" height="7" rx="3.5" fill="rgba(255,255,255,0.07)"/>
        ${barW > 0 ? `<rect x="14" y="38" width="${barW}" height="7" rx="3.5" fill="#ff4d42"/>` : ''}
        <rect x="216" y="32" width="44" height="20" rx="5" fill="${on ? 'rgba(255,77,66,0.2)' : 'rgba(148,163,184,0.1)'}" stroke="${on ? 'rgba(255,77,66,0.5)' : 'rgba(148,163,184,0.2)'}"/>
        <text x="238" y="46" text-anchor="middle" fill="${on ? '#fca5a5' : '#94a3b8'}" font-family="${MONO}" font-size="10" font-weight="700">${on ? 'ON' : 'OFF'}</text>
      </g>`;
    })
    .join('\n');

  const extraDefs = `<clipPath id="camClip"><rect x="0" y="0" width="${camW * pixSize}" height="${camH * pixSize}" rx="5"/></clipPath>`;

  return `<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="700" viewBox="0 0 1200 700">
  ${commonDefs(extraDefs)}
  <rect width="1200" height="700" rx="16" fill="#090c12"/>
  <rect width="1200" height="700" rx="16" fill="url(#grid)"/>
  <rect x="1" y="1" width="1198" height="698" rx="15" fill="none" stroke="rgba(148,163,184,0.2)" stroke-width="1.5"/>

  <!-- Browser Chrome -->
  <rect x="1" y="1" width="1198" height="40" rx="15" fill="#111622"/>
  <circle cx="24" cy="21" r="5.5" fill="#ef4444" opacity="0.8"/>
  <circle cx="42" cy="21" r="5.5" fill="#f59e0b" opacity="0.8"/>
  <circle cx="60" cy="21" r="5.5" fill="#10b981" opacity="0.8"/>
  <rect x="260" y="9" width="680" height="24" rx="7" fill="#090d16" stroke="rgba(148,163,184,0.16)"/>
  <text x="600" y="25" text-anchor="middle" fill="#94a3b8" font-family="${MONO}" font-size="11.5">https://apiblock.example.com/b/out_9f4a21c8?token=••••••••••••</text>

  <!-- App Header Bar -->
  <g transform="translate(24, 56)">
    <rect width="1152" height="74" rx="12" fill="#111622" stroke="rgba(148,163,184,0.14)"/>
    <rect x="16" y="15" width="44" height="44" rx="10" fill="rgba(255,77,66,0.18)" stroke="rgba(255,77,66,0.5)"/>
    <polygon points="38,24 50,31 38,38 26,31" fill="#ff4d42"/>
    <polygon points="26,31 38,38 38,50 26,43" fill="#dc2626"/>
    <polygon points="50,31 38,38 38,50 50,43" fill="#991b1b"/>

    <text x="74" y="33" fill="#f8fafc" font-family="${SANS}" font-size="17" font-weight="700">Main Base Gate Controller</text>
    <rect x="302" y="18" width="76" height="20" rx="10" fill="rgba(255,77,66,0.18)" stroke="rgba(255,77,66,0.45)"/>
    <text x="340" y="32" text-anchor="middle" fill="#fca5a5" font-family="${MONO}" font-size="10" font-weight="700">OUTPUT</text>
    <rect x="386" y="18" width="126" height="20" rx="10" fill="rgba(34,211,238,0.16)" stroke="rgba(34,211,238,0.45)"/>
    <text x="449" y="32" text-anchor="middle" fill="#67e8f9" font-family="${MONO}" font-size="10" font-weight="700">DIAMOND · 20 RPS</text>

    <text x="74" y="54" fill="#94a3b8" font-family="${MONO}" font-size="11">ID: out_9f4a21c8  |  world (142, 68, -310)  |  Durability 94% (141,020 / 150,000)</text>
    <rect x="526" y="46" width="110" height="7" rx="3.5" fill="rgba(255,255,255,0.08)"/>
    <rect x="526" y="46" width="103" height="7" rx="3.5" fill="#10b981"/>

    <rect x="888" y="22" width="114" height="28" rx="14" fill="#171e2e" stroke="rgba(16,185,129,0.4)"/>
    <circle cx="904" cy="36" r="4" fill="#10b981"/>
    <text x="916" y="40" fill="#6ee7b7" font-family="${MONO}" font-size="11" font-weight="700">SSE LIVE</text>
    <rect x="1012" y="22" width="120" height="28" rx="14" fill="#171e2e" stroke="rgba(16,185,129,0.35)"/>
    <text x="1072" y="40" text-anchor="middle" fill="#6ee7b7" font-family="${MONO}" font-size="11" font-weight="700">TPS 20.0</text>
  </g>

  <!-- Left Column: Cube + 6 Faces + Voxel Cam -->
  <rect x="24" y="144" width="592" height="534" rx="12" fill="#111622" stroke="rgba(148,163,184,0.14)"/>
  <text x="40" y="172" fill="#f1f5f9" font-family="${SANS}" font-size="14" font-weight="700">6-Face Redstone Control &amp; 3D Visualizer</text>

  ${drawIsoBlock(184, 232, 50, { top: '#273247', left: '#1a2335', right: '#121826', stroke: '#475569' }, '#ff4d42', false)}
  <text x="184" y="302" text-anchor="middle" fill="#64748b" font-family="${MONO}" font-size="10.5">Interactive 6-Face Cube</text>

  <!-- Live Voxel Raycast Camera Preview -->
  <g transform="translate(326, 162)">
    <text x="0" y="10" fill="#cbd5e1" font-family="${SANS}" font-size="12" font-weight="700">Voxel Raycast Camera (NORTH)</text>
    <g transform="translate(0, 18)">
      <rect x="-2" y="-2" width="${camW * pixSize + 4}" height="${camH * pixSize + 4}" rx="7" fill="#06080d" stroke="rgba(56,189,248,0.45)"/>
      <g clip-path="url(#camClip)">${camRects}</g>
    </g>
    <text x="208" y="38" fill="#7dd3fc" font-family="${MONO}" font-size="10.5">40x28 DDA</text>
    <text x="208" y="56" fill="#94a3b8" font-family="${MONO}" font-size="10">0.84 ms</text>
    <text x="208" y="74" fill="#94a3b8" font-family="${MONO}" font-size="10">Line-of-Sight</text>
    <text x="208" y="92" fill="#6ee7b7" font-family="${MONO}" font-size="10">Anti-X-Ray</text>
    <text x="208" y="114" fill="#cbd5e1" font-family="${MONO}" font-size="10">Hit: STONE</text>
    <text x="208" y="130" fill="#cbd5e1" font-family="${MONO}" font-size="10">Dist: 7.5m</text>
  </g>

  ${faceCards}

  <g transform="translate(36, 548)">
    <rect width="564" height="114" rx="10" fill="#0d1320" stroke="rgba(148,163,184,0.14)"/>
    <text x="14" y="24" fill="#cbd5e1" font-family="${SANS}" font-size="12.5" font-weight="700">World Sensors &amp; Container Telemetry</text>
    <text x="14" y="48" fill="#94a3b8" font-family="${MONO}" font-size="10.5">BIOME: PLAINS | TIME: 6420 (DAY) | WEATHER: CLEAR | LIGHT: 15 (SKY 15 / BLK 8)</text>
    <text x="14" y="72" fill="#7dd3fc" font-family="${MONO}" font-size="10.5">RADAR (8m): Players 1 · Mobs 2    |    CHUNK LEASE: Active (24s remaining)</text>
    <text x="14" y="96" fill="#6ee7b7" font-family="${MONO}" font-size="10.5">EAST NEIGHBOR: CHEST (Occupied 22/27 · Fill 81.5% · Comparator 12)</text>
  </g>

  <!-- Right Column: Pre-filled API Docs & Live Playground -->
  <rect x="632" y="144" width="544" height="534" rx="12" fill="#111622" stroke="rgba(148,163,184,0.14)"/>
  <text x="650" y="172" fill="#f1f5f9" font-family="${SANS}" font-size="14" font-weight="700">Interactive API Documentation &amp; Live Playground</text>

  <g transform="translate(650, 186)">
    <rect width="62" height="26" rx="7" fill="rgba(99,102,241,0.24)" stroke="rgba(129,140,248,0.6)"/>
    <text x="31" y="17" text-anchor="middle" fill="#e0e7ff" font-family="${MONO}" font-size="11" font-weight="700">cURL</text>
    <rect x="70" width="88" height="26" rx="7" fill="transparent" stroke="rgba(148,163,184,0.2)"/>
    <text x="114" y="17" text-anchor="middle" fill="#94a3b8" font-family="${MONO}" font-size="11">JavaScript</text>
    <rect x="166" width="68" height="26" rx="7" fill="transparent" stroke="rgba(148,163,184,0.2)"/>
    <text x="200" y="17" text-anchor="middle" fill="#94a3b8" font-family="${MONO}" font-size="11">Python</text>
    <rect x="242" width="56" height="26" rx="7" fill="transparent" stroke="rgba(148,163,184,0.2)"/>
    <text x="270" y="17" text-anchor="middle" fill="#94a3b8" font-family="${MONO}" font-size="11">SSE</text>
    <rect x="306" width="96" height="26" rx="7" fill="transparent" stroke="rgba(148,163,184,0.2)"/>
    <text x="354" y="17" text-anchor="middle" fill="#94a3b8" font-family="${MONO}" font-size="11">LLM / Agent</text>
  </g>

  <g transform="translate(650, 224)">
    <rect width="508" height="172" rx="10" fill="#070a10" stroke="rgba(148,163,184,0.16)"/>
    <text x="14" y="24" fill="#64748b" font-family="${MONO}" font-size="10.8"># Set NORTH face redstone power to 12</text>
    <text x="14" y="44" fill="#93c5fd" font-family="${MONO}" font-size="10.8">curl -X POST -H "Authorization: Bearer ab_tok_..." \</text>
    <text x="14" y="62" fill="#e2e8f0" font-family="${MONO}" font-size="10.8">  -H "Content-Type: application/json" \</text>
    <text x="14" y="80" fill="#86efac" font-family="${MONO}" font-size="10.8">  -d '{"power": 12, "durationMs": 800}' \</text>
    <text x="14" y="98" fill="#fcd34d" font-family="${MONO}" font-size="10.8">  "https://apiblock.example.com/api/v1/blocks/out_9f4a21c8/faces/north"</text>
    <text x="14" y="128" fill="#64748b" font-family="${MONO}" font-size="10.8"># Capture line-of-sight SVG snapshot for Vision LLM</text>
    <text x="14" y="148" fill="#93c5fd" font-family="${MONO}" font-size="10.8">curl ".../api/v1/blocks/out_9f4a21c8/snapshot?face=north&amp;format=svg"</text>
  </g>

  <g transform="translate(650, 412)">
    <text x="0" y="12" fill="#cbd5e1" font-family="${SANS}" font-size="12.5" font-weight="700">Live Playground Response</text>
    <text x="0" y="34" fill="#6ee7b7" font-family="${MONO}" font-size="10.8">HTTP 200 OK  |  18 ms  |  X-RateLimit-Remaining: 39  |  X-Server-TPS: 20.0</text>
    <rect y="44" width="508" height="198" rx="10" fill="#070a10" stroke="rgba(16,185,129,0.28)"/>
    <text x="14" y="68" fill="#e2e8f0" font-family="${MONO}" font-size="10.8">{</text>
    <text x="28" y="86" fill="#93c5fd" font-family="${MONO}" font-size="10.8">"id": <tspan fill="#86efac">"out_9f4a21c8"</tspan>, "mode": <tspan fill="#86efac">"OUTPUT"</tspan>, "tier": <tspan fill="#67e8f9">"DIAMOND"</tspan>,</text>
    <text x="28" y="104" fill="#93c5fd" font-family="${MONO}" font-size="10.8">"durability": <tspan fill="#fcd34d">141020</tspan>, "maxDurability": <tspan fill="#fcd34d">150000</tspan>, "chunkLoaded": <tspan fill="#c4b5fd">true</tspan>,</text>
    <text x="28" y="122" fill="#93c5fd" font-family="${MONO}" font-size="10.8">"faces": {</text>
    <text x="44" y="140" fill="#cbd5e1" font-family="${MONO}" font-size="10.8">"up": <tspan fill="#ff7b72">15</tspan>, "north": <tspan fill="#ff7b72">12</tspan>, "east": <tspan fill="#ff7b72">8</tspan>, "south": 0, "west": <tspan fill="#ff7b72">4</tspan>, "down": 0</text>
    <text x="28" y="158" fill="#93c5fd" font-family="${MONO}" font-size="10.8">},</text>
    <text x="28" y="176" fill="#93c5fd" font-family="${MONO}" font-size="10.8">"transport": <tspan fill="#fdba74">"cloudflare-worker"</tspan>, "serverTps": <tspan fill="#6ee7b7">20.0</tspan></text>
    <text x="14" y="194" fill="#e2e8f0" font-family="${MONO}" font-size="10.8">}</text>
  </g>
</svg>`;
}

// ============================================================================
// 4. 6-TIER PROGRESSION & CRAFTING GRIDS (ZH & EN)
// ============================================================================
function drawCraftItem(cx, cy, code) {
  switch (code) {
    case 'L':
      return `<rect x="${cx - 11}" y="${cy - 11}" width="22" height="22" rx="3" fill="#6b4a2b" stroke="#3f2a17" stroke-width="1.5"/>
              <rect x="${cx - 6}" y="${cy - 6}" width="12" height="12" rx="2" fill="#a67c52"/>`;
    case 'P':
      return `<rect x="${cx - 11}" y="${cy - 11}" width="22" height="22" rx="2" fill="#c2955b" stroke="#7c5b32" stroke-width="1.3"/>
              <line x1="${cx - 11}" y1="${cy}" x2="${cx + 11}" y2="${cy}" stroke="#7c5b32" stroke-width="1.2"/>`;
    case 'C':
      return `<rect x="${cx - 11}" y="${cy - 11}" width="22" height="22" rx="3" fill="#7c828d" stroke="#4b515c" stroke-width="1.4"/>
              <rect x="${cx - 7}" y="${cy - 7}" width="7" height="6" fill="#9ca3af" opacity="0.6"/>
              <rect x="${cx + 1}" y="${cy + 1}" width="6" height="6" fill="#5b616e" opacity="0.7"/>`;
    case 'R':
      return `<circle cx="${cx}" cy="${cy}" r="7" fill="#ef4444"/><circle cx="${cx - 4}" cy="${cy - 2}" r="3" fill="#fca5a5"/>`;
    case 'T':
      return `<rect x="${cx - 2.5}" y="${cy - 4}" width="5" height="14" rx="1" fill="#8b5a2b"/>
              <circle cx="${cx}" cy="${cy - 6}" r="5.5" fill="#ff4d42" filter="url(#glowSoft)"/>`;
    case 'Q':
      return `<rect x="${cx - 11}" y="${cy - 7}" width="22" height="14" rx="2" fill="#64748b" stroke="#334155"/>
              <circle cx="${cx - 5}" cy="${cy - 1}" r="3" fill="#ef4444"/>
              <circle cx="${cx + 5}" cy="${cy - 1}" r="3" fill="#ef4444"/>
              <circle cx="${cx}" cy="${cy - 6}" r="2.6" fill="#f8fafc"/>`;
    case 'N':
      return `<polygon points="${cx - 10},${cy + 2} ${cx - 3},${cy - 8} ${cx + 10},${cy - 4} ${cx + 3},${cy + 8}" fill="#e2e8f0" stroke="#94a3b8" stroke-width="1.2"/>`;
    case 'E':
      return `<circle cx="${cx}" cy="${cy}" r="9" fill="#0f766e" stroke="#2dd4bf" stroke-width="1.5"/>
              <circle cx="${cx - 3}" cy="${cy - 3}" r="2.8" fill="#99f6e4"/>`;
    case 'Y':
      return `<circle cx="${cx}" cy="${cy}" r="9.5" fill="#047857" stroke="#34d399" stroke-width="1.4"/>
              <ellipse cx="${cx}" cy="${cy}" rx="3" ry="6" fill="#0f172a"/>
              <circle cx="${cx - 1}" cy="${cy - 2}" r="1.5" fill="#a7f3d0"/>`;
    case 'B':
      return `<rect x="${cx - 11}" y="${cy - 11}" width="22" height="22" rx="3" fill="#dc2626" stroke="#f87171" stroke-width="1.4"/>
              <rect x="${cx - 5}" y="${cy - 5}" width="10" height="10" fill="#ef4444"/>`;
    case 'O':
      return `<rect x="${cx - 11}" y="${cy - 11}" width="22" height="22" rx="3" fill="#475569" stroke="#94a3b8" stroke-width="1.3"/>
              <rect x="${cx - 7}" y="${cy - 4}" width="5" height="3" fill="#e2e8f0"/>
              <rect x="${cx + 2}" y="${cy - 4}" width="5" height="3" fill="#e2e8f0"/>
              <rect x="${cx - 5}" y="${cy + 3}" width="10" height="3" fill="#ef4444"/>`;
    case 'D':
      return `<polygon points="${cx},${cy - 10} ${cx + 10},${cy} ${cx},${cy + 10} ${cx - 10},${cy}" fill="#22d3ee" stroke="#a5f3fc" stroke-width="1.4"/>`;
    case 'K':
      return `<rect x="${cx - 11}" y="${cy - 11}" width="22" height="22" rx="3" fill="#1e1b2e" stroke="#7e22ce" stroke-width="1.5"/>
              <circle cx="${cx - 4}" cy="${cy - 3}" r="2.5" fill="#c084fc"/>
              <circle cx="${cx + 4}" cy="${cy + 4}" r="2.5" fill="#a855f7"/>`;
    case 'M':
      return `<polygon points="${cx - 11},${cy + 3} ${cx - 3},${cy - 8} ${cx + 11},${cy - 4} ${cx + 3},${cy + 8}" fill="#44403c" stroke="#a8a29e" stroke-width="1.4"/>`;
    case 'S':
      return `<polygon points="${cx},${cy - 12} ${cx + 3.5},${cy - 3.5} ${cx + 12},${cy} ${cx + 3.5},${cy + 3.5} ${cx},${cy + 12} ${cx - 3.5},${cy + 3.5} ${cx - 12},${cy} ${cx - 3.5},${cy - 3.5}" fill="#f5d0fe" stroke="#e879f9" stroke-width="1.4" filter="url(#glowSoft)"/>`;
    default:
      return '';
  }
}

function buildTiersAndRecipes(lang) {
  const isZh = lang === 'zh';
  const title = isZh
    ? '六阶生存成长体系与核心 3x3 合成配方（每轮均产出 x2）'
    : '6-Tier Survival Progression & Core 3x3 Crafting Recipes (All Yield x2)';
  const sub = isZh
    ? '从生存第一天手搓木制开关，到工厂量产铁/钻级节点，直至下界之星赋能的无限耐久终极核心'
    : 'From Day-1 Wooden switches to mass-producible Iron/Diamond nodes and Infinite-Durability Nether Star cores';

  const tiers = [
    {
      name: isZh ? '木制 WOOD' : 'WOOD TIER',
      dur: '1,500',
      rps: '2 req/s',
      accent: '#d99b52',
      cube: { top: '#8c6239', left: '#6d4c2c', right: '#543a21', stroke: '#b07d4b' },
      led: '#ef4444',
      feat1: isZh ? '仅开关 (0 / 15)' : 'ON / OFF (0 / 15)',
      feat2: isZh ? '约 12 原木等效' : '~12 Logs Equiv.',
      grid: ['L', 'P', 'L', 'C', 'R', 'C', 'P', 'T', 'P'],
      legend: isZh ? '原木+木板+圆石+红石' : 'Logs+Planks+Cobble',
    },
    {
      name: isZh ? '石制 STONE' : 'STONE TIER',
      dur: '8,000',
      rps: '5 req/s',
      accent: '#94a3b8',
      cube: { top: '#94a3b8', left: '#64748b', right: '#475569', stroke: '#cbd5e1' },
      led: '#f97316',
      feat1: isZh ? '0-15 模拟强度+脉冲' : '0-15 Analog + Pulse',
      feat2: isZh ? '+光照/天气/昼夜' : '+Light / Weather',
      grid: ['C', 'R', 'C', 'Q', 'N', 'Q', 'C', 'T', 'C'],
      legend: isZh ? '圆石+中继器+铁粒' : 'Stone+Repeater+Iron',
    },
    {
      name: isZh ? '铁制 IRON' : 'IRON TIER',
      dur: '30,000',
      rps: '12 req/s',
      accent: '#e2e8f0',
      cube: { top: '#e2e8f0', left: '#cbd5e1', right: '#94a3b8', stroke: '#f8fafc' },
      led: '#ff4d42',
      feat1: isZh ? '+批量写入 / 邻接箱子' : '+Batch / Containers',
      feat2: isZh ? '+活塞/飞行器推动' : '+Piston Movable',
      grid: ['N', 'T', 'N', 'Q', 'E', 'Q', 'N', 'B', 'N'],
      legend: isZh ? '铁锭+比较器+珍珠' : 'Iron+Comp+Pearl',
    },
    {
      name: isZh ? '钻石 DIAMOND' : 'DIAMOND TIER',
      dur: '150,000',
      rps: '20 req/s',
      accent: '#22d3ee',
      cube: { top: '#38bdf8', left: '#0ea5e9', right: '#0284c7', stroke: '#7dd3fc' },
      led: '#38bdf8',
      feat1: isZh ? '+3D扫描 / 实体雷达' : '+3D Scan / Radar',
      feat2: isZh ? '+体素相机 / 区块30s' : '+VoxelCam / Chunk 30s',
      grid: ['D', 'O', 'D', 'Q', 'Y', 'Q', 'D', 'B', 'D'],
      legend: isZh ? '钻石+侦测器+末影眼' : 'Diamond+Obs+Eye',
    },
    {
      name: isZh ? '下界合金' : 'NETHERITE',
      dur: '1,000,000',
      rps: '30 req/s',
      accent: '#a855f7',
      cube: { top: '#57534e', left: '#44403c', right: '#292524', stroke: '#a855f7' },
      led: '#c084fc',
      feat1: isZh ? '40x28 相机 / r=3 扫描' : '40x28 Cam / r=3 Scan',
      feat2: isZh ? '区块强加载 120s' : 'Chunk Lease 120s',
      grid: ['K', 'D', 'K', 'Q', 'M', 'Q', 'K', 'B', 'K'],
      legend: isZh ? '哭泣黑曜石+合金锭' : 'CryObs+Netherite',
    },
    {
      name: isZh ? '星辰合金' : 'ETERNAL STAR',
      dur: isZh ? '无限耐久' : 'INFINITE',
      rps: '45 req/s',
      accent: '#e879f9',
      cube: { top: '#312e81', left: '#1e1b4b', right: '#0f172a', stroke: '#f0abfc' },
      led: '#f0abfc',
      feat1: isZh ? '永不磨损 · 48x32 相机' : 'No Wear · 48x32 Cam',
      feat2: isZh ? '全特性拉满 · 区块300s' : 'Max Spec · Chunk 300s',
      grid: ['M', 'Y', 'M', 'K', 'S', 'K', 'B', 'Y', 'B'],
      legend: isZh ? '下界之星 + 合金锭' : 'Nether Star + Ingot',
    },
  ];

  const cards = tiers
    .map((tier, i) => {
      const col = i % 3;
      const row = Math.floor(i / 3);
      const x = 28 + col * 386;
      const y = 96 + row * 280;

      let cells = '';
      for (let gy = 0; gy < 3; gy++) {
        for (let gx = 0; gx < 3; gx++) {
          const cx = 18 + gx * 38;
          const cy = 122 + gy * 38;
          cells += `<rect x="${cx}" y="${cy}" width="34" height="34" rx="5" fill="#0b101b" stroke="rgba(148,163,184,0.22)"/>`;
          cells += drawCraftItem(cx + 17, cy + 17, tier.grid[gy * 3 + gx]);
        }
      }

      return `<g transform="translate(${x}, ${y})">
        <rect width="368" height="260" rx="14" fill="#111827" stroke="${tier.accent}" stroke-opacity="0.45" stroke-width="1.3"/>
        <rect width="368" height="4" rx="2" fill="${tier.accent}"/>

        ${drawIsoBlock(46, 56, 26, tier.cube, tier.led, false)}
        <text x="86" y="38" fill="${tier.accent}" font-family="${SANS}" font-size="16" font-weight="800">${esc(tier.name)}</text>
        <rect x="296" y="20" width="54" height="22" rx="6" fill="rgba(255,255,255,0.06)" stroke="${tier.accent}" stroke-opacity="0.5"/>
        <text x="323" y="35" text-anchor="middle" fill="#f8fafc" font-family="${MONO}" font-size="11" font-weight="700">x2</text>

        <text x="86" y="60" fill="#e2e8f0" font-family="${MONO}" font-size="11.5">${isZh ? '耐久' : 'DUR'}: ${esc(tier.dur)} | ${esc(tier.rps)}</text>
        <text x="86" y="80" fill="#94a3b8" font-family="${SANS}" font-size="11.5">${esc(tier.feat1)}</text>
        <text x="86" y="98" fill="#7dd3fc" font-family="${SANS}" font-size="11.5">${esc(tier.feat2)}</text>

        ${cells}

        <line x1="140" y1="178" x2="170" y2="178" stroke="${tier.accent}" stroke-width="2" marker-end="url(#arrowSlate)"/>
        <rect x="178" y="128" width="174" height="102" rx="10" fill="#0b101b" stroke="rgba(148,163,184,0.18)"/>
        <text x="190" y="150" fill="#cbd5e1" font-family="${MONO}" font-size="10.5" font-weight="700">OUTPUT RECIPE (3x3)</text>
        <text x="190" y="172" fill="#e2e8f0" font-family="${SANS}" font-size="11.5">${esc(tier.legend)}</text>
        <text x="190" y="196" fill="#94a3b8" font-family="${SANS}" font-size="10.5">${isZh ? '同级无序互转：' : 'Mode Toggle:'}</text>
        <text x="190" y="214" fill="${tier.accent}" font-family="${SANS}" font-size="10.5">${isZh ? '+侦测器 / +红石火把' : '+Observer / +RS Torch'}</text>
      </g>`;
    })
    .join('\n');

  return `<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="668" viewBox="0 0 1200 668">
  ${commonDefs()}
  <rect width="1200" height="668" rx="16" fill="url(#bgGrad)"/>
  <rect width="1200" height="668" rx="16" fill="url(#grid)"/>
  <rect x="1" y="1" width="1198" height="666" rx="15" fill="none" stroke="rgba(148,163,184,0.18)" stroke-width="1.5"/>

  <text x="28" y="42" fill="#f8fafc" font-family="${SANS}" font-size="22" font-weight="800">${esc(title)}</text>
  <text x="28" y="66" fill="#94a3b8" font-family="${SANS}" font-size="13">${esc(sub)}</text>

  ${cards}
</svg>`;
}

// ============================================================================
// 5. USE-CASE BLUEPRINT CARDS (ZH & EN)
// ============================================================================
function buildUseCases(lang) {
  const isZh = lang === 'zh';
  const title = isZh ? '典型应用场景与创意玩法蓝图' : 'Real-World Use Cases & Technical Blueprints';
  const sub = isZh
    ? '将 Minecraft 红石电路与外部脚本、传感器、大语言模型与自动化设施无缝连接'
    : 'Bridge Minecraft redstone contraptions with external compute, vision LLMs, telemetry, and large-scale farms';

  const items = isZh
    ? [
        { tag: 'COMPUTE', color: '#38bdf8', h: '外部算力红石 ALU', l1: '单方块 6 面 = 24-bit 总线', l2: '浮点/排序交给 Python 算', l3: '游戏内红石只做 I/O 显示' },
        { tag: 'SECURITY', color: '#fb7185', h: '智能陷阱与抓拍告警', l1: 'Input 监听绊线/幽匿', l2: '体素相机抓拍发往 IM', l3: '手机一键远程触发机关' },
        { tag: 'TECHNICAL', color: '#f59e0b', h: '世吞盾构与生电总控', l1: '读箱子满载度自动停机', l2: '按需临时强加载远端区块', l3: '随活塞移动推送实时坐标' },
        { tag: 'AI AGENT', color: '#a855f7', h: 'LLM 智能体眼与手', l1: '/sensors 感知光照与生物', l2: '体素相机 SVG 视觉分析', l3: 'MCP 工具开关大门与农场' },
        { tag: 'IOT / DATA', color: '#10b981', h: '数据大屏与智能家居', l1: 'SSE 实时流接入 Grafana', l2: '统计刷怪塔每小时产率', l3: '游戏天气联动现实灯光' },
      ]
    : [
        { tag: 'COMPUTE', color: '#38bdf8', h: 'External Redstone ALU', l1: '6 faces x 4-bit = 24-bit', l2: 'Offload math to Python', l3: 'Lag-free in-game I/O' },
        { tag: 'SECURITY', color: '#fb7185', h: 'Smart Traps & Alerts', l1: 'Input listens to sculk', l2: 'VoxelCam SVG to Discord', l3: 'Remote trigger from phone' },
        { tag: 'TECHNICAL', color: '#f59e0b', h: 'World-Eater & Farms', l1: 'Halt farms on full chest', l2: 'On-demand chunk wake-up', l3: 'Live piston XYZ telemetry' },
        { tag: 'AI AGENT', color: '#a855f7', h: 'LLM Eyes & Hands', l1: '/sensors reads world state', l2: 'Vision LLM reads SVG cam', l3: 'MCP tools toggle base IO' },
        { tag: 'IOT / DATA', color: '#10b981', h: 'Telemetry & Home IoT', l1: 'Stream SSE into Grafana', l2: 'Track hourly farm output', l3: 'Sync MC weather to LEDs' },
      ];

  const cards = items
    .map((it, i) => {
      const x = 24 + i * 234;
      return `<g transform="translate(${x}, 96)">
        <rect width="218" height="226" rx="12" fill="#111827" stroke="${it.color}" stroke-opacity="0.4" stroke-width="1.2"/>
        <rect x="14" y="16" width="88" height="22" rx="6" fill="rgba(255,255,255,0.05)" stroke="${it.color}" stroke-opacity="0.5"/>
        <text x="58" y="31" text-anchor="middle" fill="${it.color}" font-family="${MONO}" font-size="10.5" font-weight="700">${it.tag}</text>
        <text x="14" y="68" fill="#f8fafc" font-family="${SANS}" font-size="15.5" font-weight="700">${esc(it.h)}</text>
        <line x1="14" y1="84" x2="204" y2="84" stroke="rgba(148,163,184,0.16)"/>
        <circle cx="20" cy="110" r="3" fill="${it.color}"/>
        <text x="30" y="114" fill="#cbd5e1" font-family="${SANS}" font-size="12">${esc(it.l1)}</text>
        <circle cx="20" cy="146" r="3" fill="${it.color}"/>
        <text x="30" y="150" fill="#cbd5e1" font-family="${SANS}" font-size="12">${esc(it.l2)}</text>
        <circle cx="20" cy="182" r="3" fill="${it.color}"/>
        <text x="30" y="186" fill="#cbd5e1" font-family="${SANS}" font-size="12">${esc(it.l3)}</text>
      </g>`;
    })
    .join('\n');

  return `<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="350" viewBox="0 0 1200 350">
  ${commonDefs()}
  <rect width="1200" height="350" rx="16" fill="url(#bgGrad)"/>
  <rect width="1200" height="350" rx="16" fill="url(#grid)"/>
  <rect x="1" y="1" width="1198" height="348" rx="15" fill="none" stroke="rgba(148,163,184,0.18)" stroke-width="1.5"/>

  <text x="24" y="42" fill="#f8fafc" font-family="${SANS}" font-size="22" font-weight="800">${esc(title)}</text>
  <text x="24" y="66" fill="#94a3b8" font-family="${SANS}" font-size="13">${esc(sub)}</text>

  ${cards}
</svg>`;
}

// Fix the duplicate path line in buildArchitecture cleanly before generating
const archFix = (svg) =>
  svg.replace(
    `  <path d="M 294 452 L 696 452 L 696 410 L 1164 410 L 1164 180 L 1158 180" fill="none" stroke="#38bdf8" stroke-width="2" stroke-dasharray="6 4"/>\n`,
    ''
  );

// ============================================================================
// 6. IN-GAME 3D ARCHITECTURAL BLOCK APPEARANCE SHOWCASE
// ============================================================================
function buildBlockAppearance() {
  const tiers = [
    { name: 'WOOD', sub: 'Timber + Dark Oak Trim', cube: { top: '#8c6239', left: '#6d4c2c', right: '#543a21', stroke: '#3f2814' }, trim: '#3f2a17', led: '#ef4444' },
    { name: 'STONE', sub: 'Polished Andesite + Basalt', cube: { top: '#94a3b8', left: '#64748b', right: '#475569', stroke: '#334155' }, trim: '#334155', led: '#f97316' },
    { name: 'IRON', sub: 'Brushed Iron + Blackstone', cube: { top: '#e2e8f0', left: '#cbd5e1', right: '#94a3b8', stroke: '#475569' }, trim: '#1f2430', led: '#ff3b30' },
    { name: 'DIAMOND', sub: 'Diamond + Dark Prismarine', cube: { top: '#38bdf8', left: '#0ea5e9', right: '#0284c7', stroke: '#155e75' }, trim: '#134e4a', led: '#64d2ff' },
    { name: 'NETHERITE', sub: 'Lodestone + Crying Obsidian', cube: { top: '#57534e', left: '#44403c', right: '#292524', stroke: '#7e22ce' }, trim: '#3b0764', led: '#c084fc' },
    { name: 'ETERNAL', sub: 'Gilded Blackstone + Gold Trim', cube: { top: '#272038', left: '#1a1529', right: '#110d1c', stroke: '#eab308' }, trim: '#ca8a04', led: '#f0abfc' },
  ];

  const blocks = tiers
    .map((t, i) => {
      const cx = 112 + i * 194;
      const cy = 192;
      const r = 56;
      const dx = r * 0.866;
      const dy = r * 0.5;
      // 3-axis chassis trim lines across faces
      return `<g>
        <rect x="${cx - 86}" y="92" width="172" height="218" rx="14" fill="rgba(24,24,27,0.72)" stroke="rgba(255,255,255,0.08)"/>
        <rect x="${cx - 46}" y="106" width="92" height="20" rx="10" fill="rgba(10,12,18,0.85)" stroke="rgba(255,255,255,0.12)"/>
        <text x="${cx}" y="120" text-anchor="middle" fill="#e4e4e7" font-family="${MONO}" font-size="9.5" font-weight="700">${t.name} 100%</text>
        ${drawIsoBlock(cx, cy, r, t.cube, t.led, false)}
        <!-- 3-Axis Beveled Trim Band Overlay -->
        <line x1="${cx - dx}" y1="${cy - dy + r * 0.5}" x2="${cx}" y2="${cy + r * 0.5}" stroke="${t.trim}" stroke-width="5.5" opacity="0.85"/>
        <line x1="${cx + dx}" y1="${cy - dy + r * 0.5}" x2="${cx}" y2="${cy + r * 0.5}" stroke="${t.trim}" stroke-width="5.5" opacity="0.85"/>
        <line x1="${cx - dx * 0.5}" y1="${cy - dy * 1.5}" x2="${cx + dx * 0.5}" y2="${cy - dy * 0.5}" stroke="${t.trim}" stroke-width="4.5" opacity="0.85"/>
        <line x1="${cx + dx * 0.5}" y1="${cy - dy * 1.5}" x2="${cx - dx * 0.5}" y2="${cy - dy * 0.5}" stroke="${t.trim}" stroke-width="4.5" opacity="0.85"/>
        <polygon points="${cx},${cy - r * 0.72} ${cx + dx * 0.28},${cy - dy} ${cx},${cy - r * 0.28} ${cx - dx * 0.28},${cy - dy}" fill="${t.led}" filter="url(#glowSoft)"/>
        <text x="${cx}" y="274" text-anchor="middle" fill="#f5f5f7" font-family="${MONO}" font-size="12.5" font-weight="700">${t.name}</text>
        <text x="${cx}" y="294" text-anchor="middle" fill="#94a3b8" font-family="${SANS}" font-size="10.5">${esc(t.sub)}</text>
      </g>`;
    })
    .join('\n');

  return `<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="336" viewBox="0 0 1200 336">
  ${commonDefs()}
  <rect width="1200" height="336" rx="16" fill="url(#bgGrad)"/>
  <rect width="1200" height="336" rx="16" fill="url(#grid)"/>
  <rect x="1" y="1" width="1198" height="334" rx="15" fill="none" stroke="rgba(148,163,184,0.18)" stroke-width="1.5"/>

  <text x="28" y="42" fill="#f8fafc" font-family="${SANS}" font-size="21" font-weight="800">In-Game 3D Architectural Block Appearance (Zero Resource Pack)</text>
  <text x="28" y="66" fill="#94a3b8" font-family="${SANS}" font-size="12.5">MC 1.19.4 - 26.x+ Non-Persistent BlockDisplay 3-Axis Chassis Trim + Dynamic 0-15 Face Emitter Cores + Close-Range HUD Badge</text>

  ${blocks}
</svg>`;
}

const outputs = {
  'hero-zh.svg': buildHero('zh'),
  'hero-en.svg': buildHero('en'),
  'architecture-zh.svg': archFix(buildArchitecture('zh')),
  'architecture-en.svg': archFix(buildArchitecture('en')),
  'webui-preview.svg': buildWebUiPreview(),
  'block-appearance.svg': buildBlockAppearance(),
  'tiers-recipes-zh.svg': buildTiersAndRecipes('zh'),
  'tiers-recipes-en.svg': buildTiersAndRecipes('en'),
  'use-cases-zh.svg': buildUseCases('zh'),
  'use-cases-en.svg': buildUseCases('en'),
};

for (const [name, svg] of Object.entries(outputs)) {
  const target = path.join(outDir, name);
  fs.writeFileSync(target, svg, 'utf8');
  console.log(`Generated docs/assets/${name} (${(Buffer.byteLength(svg) / 1024).toFixed(1)} KB)`);
}
