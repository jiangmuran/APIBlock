import './styles.css';
import {
  adminAction,
  apiRequest,
  fetchAdminOverview,
  fetchBlock,
  fetchHealth,
  fetchSensors,
  fetchSnapshot,
  setAllFaces,
  setFacePower,
  updateBlockLabel,
  wakeBlockChunk,
} from './api';
import { renderAdminView, type AdminFilterState } from './admin';
import { renderIsometricCube } from './cube';
import { buildApiSnippets, escapeHtml, renderEndpointCatalog, type DocLang } from './docs';
import {
  FACE_META,
  FACES,
  type AdminOverview,
  type ApiResponse,
  type BlockInfo,
  type FaceName,
  type SensorData,
  type SnapshotData,
} from './types';

const appEl = document.getElementById('app')!;

let toastEl: HTMLDivElement | null = null;
let toastTimer: number | undefined;
function showToast(msg: string) {
  if (!toastEl) {
    toastEl = document.createElement('div');
    toastEl.className = 'toast';
    document.body.appendChild(toastEl);
  }
  toastEl.textContent = msg;
  toastEl.classList.add('show');
  window.clearTimeout(toastTimer);
  toastTimer = window.setTimeout(() => toastEl?.classList.remove('show'), 2600);
}

// ---------- Routing ----------
const url = new URL(window.location.href);
const path = url.pathname.replace(/\/+$/, '') || '/';
const queryToken = url.searchParams.get('token') ?? '';

const blockMatch = path.match(/^\/b\/([^/]+)$/);
if (blockMatch) {
  initBlockWorkspace(decodeURIComponent(blockMatch[1]), queryToken);
} else if (path === '/admin') {
  initAdminConsole(queryToken);
} else {
  initLandingPage();
}

// ---------- Landing Page ----------
async function initLandingPage() {
  let healthText = '正在检测服务器状态...';
  const render = () => {
    appEl.innerHTML = `
      <div class="shell">
        <div class="panel landing-card">
          <div class="brand" style="margin-bottom: 18px;">
            <div class="brand-logo">⚡</div>
            <div>
              <h1 class="landing-title">APIBlock Console</h1>
              <div class="brand-sub">${escapeHtml(healthText)}</div>
            </div>
          </div>
          <p class="landing-sub">
            将 Minecraft 红石信号与外部 HTTP / SSE API 优雅相连。放置 APIBlock 后点击游戏内生成的链接即可直接进入对应方块面板；也可以在下方手动粘贴链接或管理员令牌。
          </p>
          <div class="form-stack">
            <input id="quickUrl" class="input mono" placeholder="粘贴完整的方块链接或管理员链接，例如 /b/ab_xxxx?token=..." />
            <div style="display:flex; gap:10px;">
              <button class="btn btn-primary" id="btnGo" style="flex:1; justify-content:center;">打开控制台</button>
            </div>
          </div>
        </div>
      </div>`;
    document.getElementById('btnGo')?.addEventListener('click', () => {
      const val = (document.getElementById('quickUrl') as HTMLInputElement).value.trim();
      if (!val) return;
      try {
        const parsed = new URL(val, window.location.origin);
        window.location.href = parsed.pathname + parsed.search;
      } catch {
        showToast('请输入有效的链接地址');
      }
    });
  };
  render();

  try {
    const h = await fetchHealth();
    if (h.ok) {
      const d = h.data as Record<string, unknown>;
      healthText = `服务在线 · 通道: ${String(d.transport ?? 'direct')} · MC ${String(d.mcVersion ?? '')}`;
    } else {
      healthText = `服务状态异常 (HTTP ${h.status})`;
    }
  } catch {
    healthText = '无法连接至 API 服务';
  }
  render();
}

// ---------- Block Workspace ----------
function initBlockWorkspace(blockId: string, token: string) {
  let block: BlockInfo | null = null;
  let errorMsg: string | null = null;
  let sseConnected = false;
  let selectedFace: FaceName = 'north';
  let docLang: DocLang = 'curl';
  let maskToken = false;
  let lastNonZero: Record<FaceName, number> = {
    north: 15,
    south: 15,
    east: 15,
    west: 15,
    up: 15,
    down: 15,
  };
  let lastPlaygroundRes: ApiResponse | null = null;
  let sensors: SensorData | null = null;
  let snapshot: SnapshotData | null = null;
  let snapshotLoading = false;
  let eventLog: Array<{ time: string; text: string }> = [];
  const sliderDebounce: Partial<Record<FaceName, number>> = {};

  function pushLog(text: string) {
    const now = new Date();
    const time = now.toTimeString().slice(0, 8);
    eventLog.unshift({ time, text });
    if (eventLog.length > 30) eventLog.pop();
  }

  function applyIncomingState(next: BlockInfo) {
    if (block) {
      for (const f of FACES) {
        const prevVal = block.faces[f];
        const nextVal = next.faces[f];
        if (prevVal !== nextVal) {
          pushLog(`${f.toUpperCase()} (${FACE_META[f].zh}): ${prevVal} → ${nextVal}`);
        }
      }
    }
    for (const f of FACES) {
      if ((next.faces[f] ?? 0) > 0) {
        lastNonZero[f] = next.faces[f];
      }
    }
    block = next;
    errorMsg = null;
    render();
  }

  async function loadInitial() {
    if (!token) {
      errorMsg = '链接缺少访问令牌 (?token=...)，请在游戏内右键点击你的 APIBlock 重新获取完整链接。';
      render();
      return;
    }
    render();
    try {
      const res = await fetchBlock(blockId, token);
      if (!res.ok) {
        const errObj = res.data as unknown as Record<string, unknown>;
        errorMsg = String(errObj.error ?? `加载失败 (HTTP ${res.status})`);
        render();
        return;
      }
      applyIncomingState(res.data);
      connectStream();
      void loadSensors();
    } catch (e) {
      errorMsg = `网络请求失败：${String(e)}`;
      render();
    }
  }

  async function loadSensors() {
    const res = await fetchSensors(blockId, token);
    if (res.ok) {
      sensors = res.data;
      render();
    }
  }

  async function takeSnapshot(face: FaceName) {
    snapshotLoading = true;
    render();
    const res = await fetchSnapshot(blockId, token, face);
    snapshotLoading = false;
    if (res.ok) {
      snapshot = res.data;
      render();
      drawSnapshotCanvas(snapshot);
    } else {
      const errObj = res.data as unknown as Record<string, unknown>;
      showToast(String(errObj.error ?? `抓拍失败 (${res.status})`));
      render();
    }
  }

  function drawSnapshotCanvas(snap: SnapshotData | null) {
    if (!snap) return;
    const canvas = document.getElementById('voxelCamCanvas') as HTMLCanvasElement | null;
    if (!canvas) return;
    canvas.width = snap.width;
    canvas.height = snap.height;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    const img = ctx.createImageData(snap.width, snap.height);
    const hex = snap.pixelsHex;
    for (let i = 0; i < snap.width * snap.height; i++) {
      const offset = i * 6;
      const r = parseInt(hex.slice(offset, offset + 2), 16) || 0;
      const g = parseInt(hex.slice(offset + 2, offset + 4), 16) || 0;
      const b = parseInt(hex.slice(offset + 4, offset + 6), 16) || 0;
      const p = i * 4;
      img.data[p] = r;
      img.data[p + 1] = g;
      img.data[p + 2] = b;
      img.data[p + 3] = 255;
    }
    ctx.putImageData(img, 0, 0);
  }

  function connectStream() {
    const es = new EventSource(
      `/api/v1/blocks/${encodeURIComponent(blockId)}/stream?token=${encodeURIComponent(token)}`
    );
    es.onopen = () => {
      sseConnected = true;
      render();
    };
    es.addEventListener('state', (ev) => {
      try {
        const payload = JSON.parse((ev as MessageEvent).data) as BlockInfo;
        applyIncomingState(payload);
      } catch {
        // ignore malformed event
      }
    });
    es.onerror = () => {
      sseConnected = false;
      render();
    };
  }

  async function sendPower(face: FaceName, power: number, durationMs?: number) {
    if (!block) return;
    const clamped = Math.max(0, Math.min(15, Math.round(power)));
    // Optimistic UI update
    block.faces[face] = clamped;
    if (clamped > 0) lastNonZero[face] = clamped;
    render();

    const res = await setFacePower(block.id, token, face, {
      power: clamped,
      ...(durationMs ? { durationMs } : {}),
    });
    if (res.status === 429) {
      showToast('请求过于频繁，已触发服务器限流保护');
      return;
    }
    if (!res.ok) {
      const errObj = res.data as unknown as Record<string, unknown>;
      showToast(String(errObj.error ?? `更新失败 (${res.status})`));
      return;
    }
    applyIncomingState(res.data);
  }

  async function sendBulkPower(power: number) {
    if (!block) return;
    const facesPayload: Partial<Record<FaceName, number>> = {};
    for (const f of FACES) facesPayload[f] = power;
    const res = await setAllFaces(block.id, token, facesPayload);
    if (!res.ok) {
      showToast(`批量操作失败 (${res.status})`);
      return;
    }
    applyIncomingState(res.data);
    showToast(power > 0 ? '已开启全部 6 个面 (强度 15)' : '已关闭全部 6 个面');
  }

  function render() {
    if (errorMsg) {
      appEl.innerHTML = `
        <div class="shell">
          <div class="panel landing-card">
            <h2 style="margin-top:0;">无法打开 APIBlock</h2>
            <p class="landing-sub">${escapeHtml(errorMsg)}</p>
            <a href="/" class="btn btn-primary">返回首页</a>
          </div>
        </div>`;
      return;
    }

    if (!block) {
      appEl.innerHTML = `
        <div class="shell">
          <div class="panel landing-card" style="text-align:center;">
            <h2>正在连接 Minecraft 服务器...</h2>
            <p class="landing-sub mono">${escapeHtml(blockId)}</p>
          </div>
        </div>`;
      return;
    }

    const b = block;
    const isOut = b.mode === 'OUTPUT';
    const caps = b.capabilities;
    const tierKey = (b.tier ?? 'IRON').toLowerCase();
    const tps = b.serverTps ?? 20;
    const tpsClass = tps >= 19 ? 'tps-good' : tps >= 16.5 ? 'tps-warn' : 'tps-bad';
    const snippet = buildApiSnippets(b, token, maskToken, selectedFace, docLang);

    const durPct = b.infiniteDurability
      ? 100
      : Math.round((Math.max(0, b.durability ?? 0) / Math.max(1, b.maxDurability ?? 1)) * 100);
    const durCls = b.infiniteDurability
      ? 'dur-eternal'
      : durPct > 50
        ? 'dur-high'
        : durPct > 20
          ? 'dur-mid'
          : 'dur-low';

    appEl.innerHTML = `
      <div class="shell">
        <header class="topbar">
          <div class="brand">
            <div class="brand-logo ${isOut ? 'mode-output' : 'mode-input'}">${isOut ? '⚡' : '📡'}</div>
            <div>
              <div class="brand-title">
                <span>${escapeHtml(b.label || b.id)}</span>
                <span class="pill ${isOut ? 'pill-output' : 'pill-input'}">${isOut ? 'OUTPUT 输出端' : 'INPUT 读取端'}</span>
                <span class="pill pill-tier-${tierKey}">${escapeHtml(b.tierName ?? '铁制')} · ${caps ? `${caps.rps} req/s` : ''}</span>
                ${!b.enabled ? '<span class="pill pill-danger">已被管理员熔断</span>' : ''}
                ${b.depleted ? '<span class="pill pill-warn">耐久耗尽</span>' : ''}
              </div>
              <div class="brand-sub mono">
                ID: ${escapeHtml(b.id)} · ${escapeHtml(b.world)} (${b.x}, ${b.y}, ${b.z}) · 所有者: ${escapeHtml(b.ownerName)}
              </div>
              <div class="dur-header-row">
                <div class="dur-bar dur-bar-lg"><div class="dur-fill ${durCls}" style="width:${durPct}%"></div></div>
                <span class="mono" style="font-size:11.5px; color:var(--text-muted);">
                  ${
                    b.infiniteDurability
                      ? '✦ ♾️ 无限耐久 (下界之星赋能)'
                      : `耐久 ${durPct}% (${(b.durability ?? 0).toLocaleString()} / ${(b.maxDurability ?? 0).toLocaleString()}) · 修复: ${escapeHtml(caps?.repairLabel ?? '')}`
                  }
                </span>
              </div>
            </div>
          </div>
          <div class="topbar-actions">
            <span class="live-chip ${sseConnected ? 'is-live' : ''}">
              <span class="dot"></span>${sseConnected ? 'LIVE 实时推送' : '轮询/重连中'}
            </span>
            <span class="tps-chip ${tpsClass}">TPS ${tps.toFixed(1)}</span>
            <button class="btn btn-ghost" id="btnRename">重命名</button>
            <button class="btn btn-primary" id="btnCopyUrl">复制页面链接</button>
          </div>
        </header>

        ${
          !b.chunkLoaded
            ? `<div class="banner banner-warn">
                <span>⚠️ 当前方块所在区块尚未加载。${isOut ? '你仍可设定目标强度，或点击右侧按钮按需临时唤醒该区块。' : '点击右侧按钮可临时唤醒该区块以读取最新环境与红石。'}</span>
                <button class="btn btn-xs btn-warn" id="btnWakeChunk">唤醒区块 (30s)</button>
              </div>`
            : ''
        }

        ${
          b.depleted
            ? `<div class="banner banner-danger">
                <span>🔧 该 ${escapeHtml(b.tierName ?? '')} APIBlock 耐久已耗尽！请在游戏内手持 <strong>${escapeHtml(caps?.repairLabel ?? '对应材料')}</strong> 潜行右键该方块修复（每次恢复 25% 耐久），原有链接与线路均完好保留。</span>
              </div>`
            : ''
        }

        ${
          !b.enabled
            ? `<div class="banner banner-danger">
                <span>🛑 该 APIBlock 已被管理员暂停，控制请求暂时不会生效。</span>
              </div>`
            : ''
        }

        <div class="workspace-grid">
          <!-- Left Column: 3D Isometric Cube + 6-Face Grid -->
          <div>
            <section class="panel">
              <div class="panel-head">
                <h2>${isOut ? '六面红石输出控制' : '六面红石输入遥测'}</h2>
                <div class="bulk-bar">
                  ${
                    isOut
                      ? caps?.batchFaces !== false
                        ? `
                    <button class="btn btn-xs btn-output" id="btnAllOn">全部开启 (15)</button>
                    <button class="btn btn-xs btn-ghost" id="btnAllOff">全部关闭 (0)</button>
                  `
                        : `<span class="brand-sub">升级至铁制解锁批量操作</span>`
                      : `
                    <button class="btn btn-xs btn-ghost" id="btnRefreshInput">立即刷新</button>
                  `
                  }
                </div>
              </div>

              ${renderIsometricCube(b.mode, b.faces, selectedFace)}

              <div class="faces-grid" style="margin-top: 12px;">
                ${FACES.map((face) => renderFaceCard(b, face, selectedFace === face)).join('')}
              </div>
            </section>

            ${renderSensorsAndCamPanel(b, sensors, snapshot, selectedFace, snapshotLoading, token)}

            ${
              !isOut
                ? `<section class="panel">
                    <div class="panel-head">
                      <h2>实时信号变化日志</h2>
                      <span class="brand-sub">信号变动时由服务器主动推送</span>
                    </div>
                    <div class="event-feed">
                      ${
                        eventLog.length === 0
                          ? `<div class="brand-sub">等待红石输入变化... 给方块任意一面输入红石信号试试。</div>`
                          : eventLog
                              .map(
                                (item) =>
                                  `<div class="event-item"><span>${escapeHtml(item.text)}</span><span class="brand-sub">${item.time}</span></div>`
                              )
                              .join('')
                      }
                    </div>
                  </section>`
                : ''
            }
          </div>

          <!-- Right Column: Live API Docs & Interactive Playground -->
          <div>
            <section class="panel">
              <div class="panel-head">
                <h2>API 文档预览与调用示例</h2>
                <div class="bulk-bar">
                  <button class="btn btn-xs btn-ghost" id="btnMaskToken">${maskToken ? '显示密钥' : '隐藏密钥'}</button>
                  <button class="btn btn-xs btn-primary" id="btnCopyCode">复制代码</button>
                </div>
              </div>

              <div class="tabs">
                <button class="tab ${docLang === 'curl' ? 'active' : ''}" data-lang="curl">cURL</button>
                <button class="tab ${docLang === 'js' ? 'active' : ''}" data-lang="js">JavaScript</button>
                <button class="tab ${docLang === 'python' ? 'active' : ''}" data-lang="python">Python</button>
                <button class="tab ${docLang === 'sse' ? 'active' : ''}" data-lang="sse">SSE 实时流</button>
                <button class="tab ${docLang === 'llm' ? 'active' : ''}" data-lang="llm">LLM / Agent</button>
              </div>

              <pre class="code-box"><code>${escapeHtml(snippet)}</code></pre>

              <div class="playground-box">
                <div class="code-toolbar">
                  <strong style="font-size:13.5px;">在线测试当前选中面：<span class="mono">${selectedFace.toUpperCase()}</span></strong>
                  <div class="bulk-bar">
                    <button class="btn btn-xs btn-ghost" id="btnTestGet">测试 GET 状态</button>
                    ${
                      isOut
                        ? `<button class="btn btn-xs btn-output" id="btnTestPulse">测试 500ms 脉冲</button>`
                        : `<button class="btn btn-xs btn-primary" id="btnTestRaw">测试 ?format=raw</button>`
                    }
                  </div>
                </div>
                ${
                  lastPlaygroundRes
                    ? `
                  <div class="playground-meta">
                    <span>HTTP ${lastPlaygroundRes.status}</span>
                    <span>耗时 ${lastPlaygroundRes.latencyMs} ms</span>
                    ${
                      lastPlaygroundRes.headers['x-ratelimit-remaining']
                        ? `<span>剩余配额 ${lastPlaygroundRes.headers['x-ratelimit-remaining']}</span>`
                        : ''
                    }
                    ${
                      lastPlaygroundRes.headers['x-server-tps']
                        ? `<span>TPS ${lastPlaygroundRes.headers['x-server-tps']}</span>`
                        : ''
                    }
                  </div>
                  <pre class="code-box" style="max-height:190px;"><code>${escapeHtml(
                    typeof lastPlaygroundRes.data === 'string'
                      ? lastPlaygroundRes.data
                      : JSON.stringify(lastPlaygroundRes.data, null, 2)
                  )}</code></pre>`
                    : `<div class="brand-sub">点击上方按钮可直接在浏览器中发起真实 API 请求并查看响应头与 JSON。</div>`
                }
              </div>

              <div style="margin-top: 16px;">
                <strong style="font-size:13.5px;">支持端点一览</strong>
                ${renderEndpointCatalog(b)}
              </div>

              <div class="wiring-tip">
                <strong>💡 游戏内红石接线提示：</strong><br/>
                ${
                  isOut
                    ? '在 APIBlock 的任意面紧贴放置 <strong>红石粉 (Redstone Dust)</strong>，即可精确输出 <strong>0–15</strong> 独立模拟强度（并可继续驱动比较器、中继器、活塞等）；紧贴放置红石灯、铁门、活板门也会直接响应开关状态。'
                    : '将红石粉、中继器、比较器、红石块、拉杆或按钮直接接入 APIBlock 的任意面，即可独立读取该面收到的 <strong>0–15</strong> 精确红石强度。'
                }
              </div>
            </section>
          </div>
        </div>
      </div>`;

    bindWorkspaceEvents();
    drawSnapshotCanvas(snapshot);
  }

  function renderSensorsAndCamPanel(
    b: BlockInfo,
    s: SensorData | null,
    snap: SnapshotData | null,
    face: FaceName,
    loadingSnap: boolean,
    tok: string
  ): string {
    const caps = b.capabilities;
    const canSensors = caps ? caps.basicSensors : true;
    const canCam = caps ? caps.voxelCamera : true;
    const canChunk = caps ? caps.chunkLeaseMaxSec > 0 : true;
    const svgUrl = `/api/v1/blocks/${encodeURIComponent(b.id)}/snapshot?face=${face}&format=svg&token=${encodeURIComponent(tok)}`;
    return `
      <section class="panel">
        <div class="panel-head">
          <h2>环境感知与体素摄像头 (Sensors & Voxel Cam)</h2>
          <div class="bulk-bar">
            ${canSensors ? `<button class="btn btn-xs btn-ghost" id="btnRefreshSensors">刷新传感</button>` : `<span class="pill pill-warn">石制解锁传感</span>`}
            ${canChunk ? `<button class="btn btn-xs btn-ghost" id="btnRenewChunk">续租区块 ${Math.min(30, caps?.chunkLeaseMaxSec ?? 30)}s</button>` : `<span class="pill pill-warn">钻石解锁区块加载</span>`}
            ${canCam ? `<button class="btn btn-xs btn-primary" id="btnTakeSnapshot">${loadingSnap ? '射线渲染中...' : `拍摄 ${face.toUpperCase()} 视野`}</button>` : `<span class="pill pill-warn">钻石解锁体素相机</span>`}
          </div>
        </div>

        ${
          s && s.environment && s.light
            ? `
          <div class="sensor-pills">
            <span class="sensor-pill">🌍 ${escapeHtml(s.environment.biome)}</span>
            <span class="sensor-pill">${s.environment.isDay ? '☀️ 白天' : '🌙 夜晚'} (${s.environment.time})</span>
            <span class="sensor-pill">🌤 ${escapeHtml(s.environment.weather)}</span>
            <span class="sensor-pill">💡 光照 ${s.light.level} (天 ${s.light.sky} / 块 ${s.light.block})</span>
            ${
              s.radar
                ? `<span class="sensor-pill">📡 雷达(${s.radar.radius}m): 玩家 ${s.radar.players} · 生物 ${s.radar.mobs}</span>`
                : ''
            }
          </div>
          ${
            s.neighbors
              ? `<div class="neighbor-grid">
                  ${FACES.map((f) => {
                    const n = s.neighbors![f];
                    const cont = n?.container
                      ? ` · 📦 ${Math.round(n.container.fillRatio * 100)}% (比较器 ${n.container.comparatorSignal})`
                      : '';
                    return `<div class="neighbor-chip ${f === face ? 'is-selected' : ''}">
                      <span class="mono" style="color:var(--text-muted);">${f.toUpperCase()}</span>
                      <span class="mono" style="font-size:11.5px;">${escapeHtml(n ? n.material : 'UNKNOWN')}${cont}</span>
                    </div>`;
                  }).join('')}
                </div>`
              : ''
          }`
            : `<div class="brand-sub">点击「刷新传感」读取光照、天气、6 面邻接方块信息、箱子满载率与生物雷达。</div>`
        }

        <div class="cam-box">
          ${
            snap
              ? `<div class="cam-preview-wrap">
                  <canvas id="voxelCamCanvas" class="cam-canvas"></canvas>
                  <div class="cam-meta mono">
                    <div>方向: ${snap.face.toUpperCase()} · 分辨率 ${snap.width}×${snap.height} · 耗时 ${snap.renderMs}ms</div>
                    <div>准星目标: ${escapeHtml(snap.centerMaterial)} (${snap.centerDistance}m)</div>
                    <div style="margin-top:6px;">
                      <a class="btn btn-xs btn-ghost" href="${svgUrl}" target="_blank" rel="noopener">在新标签打开 SVG (供 LLM/网页直接读取)</a>
                    </div>
                  </div>
                </div>`
              : `<div class="brand-sub">点击「拍摄 ${face.toUpperCase()} 视野」执行防透视体素射线抓拍（仅渲染可见表面，受冷却与 TPS 保护）。</div>`
          }
        </div>
      </section>`;
  }

  function renderFaceCard(b: BlockInfo, face: FaceName, isSelected: boolean): string {
    const meta = FACE_META[face];
    const power = b.faces[face] ?? 0;
    const isOut = b.mode === 'OUTPUT';
    const activeCls = power > 0 ? (isOut ? 'active-output' : 'active-input') : '';

    if (isOut) {
      const analog = b.capabilities?.analogSignal !== false;
      const canPulse = b.capabilities?.pulse !== false;
      return `
        <div class="face-card ${activeCls} ${isSelected ? 'is-selected' : ''}" data-select-face="${face}">
          <div class="face-head">
            <div class="face-title">
              <span class="face-name">${meta.label}</span>
              <span class="face-zh">${meta.zh}</span>
              <span class="face-axis">${meta.axis}</span>
            </div>
            <div class="power-readout ${power > 0 ? 'out-on' : 'is-zero'}">${analog ? power : power > 0 ? 'ON' : 'OFF'}</div>
          </div>
          ${
            analog
              ? `<div class="slider-row">
                  <input type="range" min="0" max="15" value="${power}" class="power-slider" data-slider-face="${face}" />
                </div>`
              : `<div class="brand-sub" style="margin-bottom:10px;">木制等级仅支持开关 (升级至石制解锁 0–15 强度)</div>`
          }
          <div class="face-controls">
            ${
              analog
                ? `<div class="preset-group">
                    <button class="btn btn-xs btn-ghost" data-preset-face="${face}" data-val="0">关</button>
                    <button class="btn btn-xs btn-ghost" data-preset-face="${face}" data-val="1">1</button>
                    <button class="btn btn-xs btn-ghost" data-preset-face="${face}" data-val="8">8</button>
                    <button class="btn btn-xs btn-ghost" data-preset-face="${face}" data-val="15">15</button>
                  </div>`
                : `<span class="brand-sub">二进制输出</span>`
            }
            <div class="preset-group">
              <button class="btn btn-xs ${power > 0 ? 'btn-output' : 'btn-ghost'}" data-toggle-face="${face}">${power > 0 ? 'ON' : 'OFF'}</button>
              ${canPulse ? `<button class="btn btn-xs btn-ghost" data-pulse-face="${face}" title="输出 500ms 脉冲">脉冲</button>` : ''}
            </div>
          </div>
        </div>`;
    }

    const segs = Array.from({ length: 15 }, (_, idx) => {
      const lit = idx < power ? 'lit-in' : '';
      return `<div class="led-seg ${lit}"></div>`;
    }).join('');

    return `
      <div class="face-card ${activeCls} ${isSelected ? 'is-selected' : ''}" data-select-face="${face}">
        <div class="face-head">
          <div class="face-title">
            <span class="face-name">${meta.label}</span>
            <span class="face-zh">${meta.zh}</span>
            <span class="face-axis">${meta.axis}</span>
          </div>
          <div class="power-readout ${power > 0 ? 'in-on' : 'is-zero'}">${power}</div>
        </div>
        <div class="led-bar">${segs}</div>
        <div class="face-controls">
          <span class="brand-sub">${power > 0 ? `正在接收信号 (强度 ${power}/15)` : '无输入信号'}</span>
          <span class="mono" style="font-size:11px; color:var(--text-muted);">${Math.round((power / 15) * 100)}%</span>
        </div>
      </div>`;
  }

  function bindWorkspaceEvents() {
    if (!block) return;
    const b = block;

    // Cube click
    appEl.querySelectorAll<HTMLElement>('[data-face]').forEach((el) => {
      el.addEventListener('click', () => {
        const f = el.dataset.face as FaceName;
        selectedFace = f;
        if (b.mode === 'OUTPUT') {
          const nextPower = (b.faces[f] ?? 0) > 0 ? 0 : lastNonZero[f] || 15;
          void sendPower(f, nextPower);
        } else {
          render();
        }
      });
    });

    // Face card selection
    appEl.querySelectorAll<HTMLElement>('[data-select-face]').forEach((el) => {
      el.addEventListener('click', (e) => {
        const target = e.target as HTMLElement;
        if (target.closest('button') || target.closest('input')) return;
        selectedFace = el.dataset.selectFace as FaceName;
        render();
      });
    });

    // Sliders (smooth debounced API calls)
    appEl.querySelectorAll<HTMLInputElement>('[data-slider-face]').forEach((input) => {
      input.addEventListener('input', () => {
        const f = input.dataset.sliderFace as FaceName;
        const val = Number(input.value);
        selectedFace = f;
        b.faces[f] = val;
        const card = input.closest('.face-card');
        const readout = card?.querySelector('.power-readout');
        if (readout) readout.textContent = String(val);

        window.clearTimeout(sliderDebounce[f]);
        sliderDebounce[f] = window.setTimeout(() => {
          void sendPower(f, val);
        }, 65);
      });
    });

    // Presets
    appEl.querySelectorAll<HTMLButtonElement>('[data-preset-face]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const f = btn.dataset.presetFace as FaceName;
        selectedFace = f;
        void sendPower(f, Number(btn.dataset.val));
      });
    });

    // Toggle
    appEl.querySelectorAll<HTMLButtonElement>('[data-toggle-face]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const f = btn.dataset.toggleFace as FaceName;
        selectedFace = f;
        const next = (b.faces[f] ?? 0) > 0 ? 0 : lastNonZero[f] || 15;
        void sendPower(f, next);
      });
    });

    // Pulse
    appEl.querySelectorAll<HTMLButtonElement>('[data-pulse-face]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const f = btn.dataset.pulseFace as FaceName;
        selectedFace = f;
        void sendPower(f, lastNonZero[f] || 15, 500);
        showToast(`${f.toUpperCase()} 已发送 500ms 脉冲信号`);
      });
    });

    document.getElementById('btnAllOn')?.addEventListener('click', () => void sendBulkPower(15));
    document.getElementById('btnAllOff')?.addEventListener('click', () => void sendBulkPower(0));
    document.getElementById('btnRefreshInput')?.addEventListener('click', async () => {
      const res = await fetchBlock(b.id, token);
      if (res.ok) {
        applyIncomingState(res.data);
        showToast('已刷新最新红石输入状态');
      }
    });

    document.getElementById('btnCopyUrl')?.addEventListener('click', async () => {
      await navigator.clipboard.writeText(window.location.href);
      showToast('已复制方块直达链接');
    });

    document.getElementById('btnRename')?.addEventListener('click', async () => {
      const next = window.prompt('输入新的方块名称：', b.label || b.id);
      if (next === null) return;
      const res = await updateBlockLabel(b.id, token, next.trim());
      if (res.ok) {
        applyIncomingState(res.data);
        showToast('名称已更新');
      } else {
        showToast('更新名称失败');
      }
    });

    document.getElementById('btnMaskToken')?.addEventListener('click', () => {
      maskToken = !maskToken;
      render();
    });

    document.getElementById('btnCopyCode')?.addEventListener('click', async () => {
      const code = buildApiSnippets(b, token, maskToken, selectedFace, docLang);
      await navigator.clipboard.writeText(code);
      showToast('已复制 API 示例代码');
    });

    appEl.querySelectorAll<HTMLButtonElement>('[data-lang]').forEach((tab) => {
      tab.addEventListener('click', () => {
        docLang = tab.dataset.lang as DocLang;
        render();
      });
    });

    document.getElementById('btnTestGet')?.addEventListener('click', async () => {
      lastPlaygroundRes = await fetchBlock(b.id, token);
      if (lastPlaygroundRes.ok) applyIncomingState(lastPlaygroundRes.data as BlockInfo);
      else render();
    });

    document.getElementById('btnTestPulse')?.addEventListener('click', async () => {
      lastPlaygroundRes = await setFacePower(b.id, token, selectedFace, {
        power: 15,
        durationMs: 500,
      });
      if (lastPlaygroundRes.ok) applyIncomingState(lastPlaygroundRes.data as BlockInfo);
      else render();
    });

    document.getElementById('btnTestRaw')?.addEventListener('click', async () => {
      lastPlaygroundRes = await apiRequest(
        `/api/v1/blocks/${encodeURIComponent(b.id)}/faces/${selectedFace}?format=raw&token=${encodeURIComponent(token)}`
      );
      render();
    });

    document.getElementById('btnRefreshSensors')?.addEventListener('click', async () => {
      await loadSensors();
      showToast('环境传感器数据已刷新');
    });

    document.getElementById('btnTakeSnapshot')?.addEventListener('click', () => {
      void takeSnapshot(selectedFace);
    });

    const handleWake = async () => {
      const res = await wakeBlockChunk(b.id, token, 30);
      if (res.ok) {
        showToast('已临时加载区块 (30 秒租约)');
        const fresh = await fetchBlock(b.id, token);
        if (fresh.ok) applyIncomingState(fresh.data);
        void loadSensors();
      } else {
        showToast(`唤醒区块失败 (${res.status})`);
      }
    };
    document.getElementById('btnWakeChunk')?.addEventListener('click', () => void handleWake());
    document.getElementById('btnRenewChunk')?.addEventListener('click', () => void handleWake());
  }

  void loadInitial();
}

// ---------- Admin Console ----------
function initAdminConsole(adminToken: string) {
  let overview: AdminOverview | null = null;
  let errorMsg: string | null = null;
  let sseConnected = false;
  const filter: AdminFilterState = { query: '', mode: 'ALL', status: 'ALL' };

  async function refresh() {
    if (!adminToken) {
      errorMsg = '缺少管理员登录令牌。请在游戏内执行 /apiblock admin 生成专属管理员登录链接。';
      render();
      return;
    }
    const res = await fetchAdminOverview(adminToken);
    if (!res.ok) {
      const errObj = res.data as unknown as Record<string, unknown>;
      errorMsg = String(errObj.error ?? `认证失败或链接已过期 (HTTP ${res.status})`);
      render();
      return;
    }
    overview = res.data;
    errorMsg = null;
    render();
  }

  function connectAdminStream() {
    const es = new EventSource(`/api/v1/admin/stream?token=${encodeURIComponent(adminToken)}`);
    es.onopen = () => {
      sseConnected = true;
      render();
    };
    es.addEventListener('state', (ev) => {
      if (!overview) return;
      try {
        const updated = JSON.parse((ev as MessageEvent).data) as BlockInfo;
        const idx = overview.blocks.findIndex((b) => b.id === updated.id);
        if (idx >= 0) overview.blocks[idx] = updated;
        else overview.blocks.unshift(updated);
        if (updated.serverTps !== undefined) overview.metrics.tps = updated.serverTps;
        render();
      } catch {
        // ignore
      }
    });
    es.addEventListener('deleted', (ev) => {
      if (!overview) return;
      try {
        const payload = JSON.parse((ev as MessageEvent).data) as { id: string };
        overview.blocks = overview.blocks.filter((b) => b.id !== payload.id);
        render();
      } catch {
        // ignore
      }
    });
    es.onerror = () => {
      sseConnected = false;
      render();
    };
  }

  function render() {
    if (errorMsg) {
      appEl.innerHTML = `
        <div class="shell">
          <div class="panel landing-card">
            <h2 style="margin-top:0;">管理员认证失败</h2>
            <p class="landing-sub">${escapeHtml(errorMsg)}</p>
            <a href="/" class="btn btn-primary">返回首页</a>
          </div>
        </div>`;
      return;
    }
    if (!overview) {
      appEl.innerHTML = `
        <div class="shell">
          <div class="panel landing-card" style="text-align:center;">
            <h2>正在加载管理员总控面板...</h2>
          </div>
        </div>`;
      return;
    }

    const activeElId = document.activeElement?.id;
    appEl.innerHTML = renderAdminView(overview, filter, sseConnected);

    const searchInput = document.getElementById('adminSearch') as HTMLInputElement | null;
    if (activeElId === 'adminSearch' && searchInput) {
      searchInput.focus();
      searchInput.setSelectionRange(searchInput.value.length, searchInput.value.length);
    }

    searchInput?.addEventListener('input', () => {
      filter.query = searchInput.value;
      render();
    });
    document.getElementById('adminModeFilter')?.addEventListener('change', (e) => {
      filter.mode = (e.target as HTMLSelectElement).value as AdminFilterState['mode'];
      render();
    });
    document.getElementById('adminStatusFilter')?.addEventListener('change', (e) => {
      filter.status = (e.target as HTMLSelectElement).value as AdminFilterState['status'];
      render();
    });
    document.getElementById('btnAdminRefresh')?.addEventListener('click', () => {
      void refresh();
      showToast('已刷新全部方块状态');
    });

    appEl.querySelectorAll<HTMLButtonElement>('[data-admin-act]').forEach((btn) => {
      btn.addEventListener('click', async () => {
        const id = btn.dataset.id!;
        const act = btn.dataset.adminAct as 'toggle' | 'zero' | 'regen' | 'repair' | 'delete';
        if (act === 'delete' && !window.confirm(`确定要移除方块 ${id} 的注册记录吗？`)) return;
        if (act === 'regen' && !window.confirm(`重置 ${id} 的密钥将使原链接立即失效，确定继续吗？`)) return;
        const res = await adminAction(adminToken, id, act);
        if (res.ok) {
          showToast('操作已生效');
          void refresh();
        } else {
          showToast(`操作失败 (${res.status})`);
        }
      });
    });
  }

  void refresh().then(() => {
    if (!errorMsg) connectAdminStream();
  });
}
