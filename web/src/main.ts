import './styles.css';
import {
  adminAction,
  apiRequest,
  fetchAdminOverview,
  fetchBlock,
  fetchHealth,
  fetchScan,
  fetchSensors,
  fetchSnapshot,
  setAllFaces,
  setFacePower,
  updateBlockLabel,
  wakeBlockChunk,
} from './api';
import { renderAdminView, type AdminFilterState } from './admin';
import { bindCube3D, patchCube3DFaces, renderCube3D, type CubeOrbitState } from './cube3d';
import { createDemoBlock, createDemoScan, createDemoSensors, createDemoSnapshot } from './demo';
import { buildApiSnippets, escapeHtml, renderEndpointCatalog, type DocLang } from './docs';
import { ICONS } from './icons';
import { bindThemeSwitcher, initThemeWatcher, renderThemeSwitcher } from './theme';
import {
  FACE_META,
  FACES,
  type AdminOverview,
  type ApiResponse,
  type BlockInfo,
  type FaceName,
  type ScanData,
  type SensorData,
  type SnapshotData,
} from './types';
import { drawSnapshotToCanvas, renderScanSliceMap, renderSparkline } from './visualizer';

initThemeWatcher();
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
  toastTimer = window.setTimeout(() => toastEl?.classList.remove('show'), 2500);
}

// ---------- Client Router ----------
const url = new URL(window.location.href);
const path = url.pathname.replace(/\/+$/, '') || '/';
const queryToken = url.searchParams.get('token') ?? '';
const isDemo = url.searchParams.get('demo') === '1' || path === '/demo';

const blockMatch = path.match(/^\/b\/([^/]+)$/);
if (isDemo) {
  initBlockWorkspace('out_demo9f4a', 'demo_token_preview', true);
} else if (blockMatch) {
  initBlockWorkspace(decodeURIComponent(blockMatch[1]), queryToken, false);
} else if (path === '/admin') {
  initAdminConsole(queryToken);
} else {
  initLandingPage();
}

// ---------- Landing Page ----------
async function initLandingPage() {
  let healthText = '正在检测 API 服务状态...';
  let online = false;

  const render = () => {
    appEl.innerHTML = `
      <div class="shell">
        <header class="nav-bar">
          <div class="brand-group">
            <div class="brand-emblem out">${ICONS.cube}</div>
            <div class="brand-meta">
              <div class="brand-title-row">
                <h1 class="brand-title">APIBlock Studio</h1>
                <span class="pill ${online ? 'pill-ok' : 'pill-neutral'}">${online ? 'ONLINE' : 'STANDBY'}</span>
              </div>
              <div class="brand-sub">${escapeHtml(healthText)}</div>
            </div>
          </div>
          <div class="nav-actions">
            ${renderThemeSwitcher()}
            <a class="btn btn-sm" href="/?demo=1">${ICONS.eye}<span>交互演示</span></a>
          </div>
        </header>

        <div class="landing-wrap">
          <div class="card">
            <div class="landing-hero">
              <div class="brand-emblem out" style="width:58px; height:58px; margin:0 auto; border-radius:16px;">${ICONS.cube}</div>
              <h2 class="landing-title">Minecraft Redstone-to-API Studio</h2>
              <p class="card-sub" style="max-width:460px; margin:0 auto;">
                在游戏内放置 APIBlock 后直接点击聊天链接进入该方块的 3D 控制台与接口文档；或将方块链接 / 管理员链接粘贴到下方打开。
              </p>
            </div>
            <div style="display:flex; flex-direction:column; gap:10px;">
              <input id="quickUrl" class="input mono" placeholder="粘贴完整链接，例如 /b/out_xxxx?token=... 或 /admin?token=..." />
              <div style="display:flex; flex-wrap:wrap; gap:10px;">
                <button type="button" class="btn btn-primary" id="btnGo" style="flex:1;">${ICONS.external}<span>打开控制台</span></button>
                <a class="btn" href="/?demo=1">${ICONS.play}<span>体验离线演示模式</span></a>
              </div>
            </div>
          </div>
        </div>
      </div>`;

    bindThemeSwitcher(appEl);
    document.getElementById('btnGo')?.addEventListener('click', () => {
      const val = (document.getElementById('quickUrl') as HTMLInputElement).value.trim();
      if (!val) return;
      try {
        const parsed = new URL(val, window.location.origin);
        window.location.href = parsed.pathname + parsed.search;
      } catch {
        showToast('请输入有效的方块或管理员链接');
      }
    });
  };

  render();
  try {
    const h = await fetchHealth();
    if (h.ok) {
      online = true;
      const d = h.data as Record<string, unknown>;
      healthText = `通道: ${String(d.transport ?? 'direct')} · MC ${String(d.mcVersion ?? '')} · TPS ${String(d.tps ?? '20.0')}`;
    } else {
      healthText = `API 服务状态异常 (HTTP ${h.status})`;
    }
  } catch {
    healthText = '未检测到本地或边缘 API 连接（可使用右上角「交互演示」体验界面）';
  }
  render();
}

// ---------- Block Workspace ----------
function initBlockWorkspace(blockId: string, token: string, demoMode: boolean) {
  let block: BlockInfo | null = demoMode ? createDemoBlock() : null;
  let errorMsg: string | null = null;
  let sseConnected = demoMode;
  let selectedFace: FaceName = 'north';
  let docLang: DocLang = 'curl';
  let maskToken = false;
  let lastPlaygroundRes: ApiResponse | null = null;
  let sensors: SensorData | null = demoMode ? createDemoSensors() : null;
  let snapshot: SnapshotData | null = demoMode ? createDemoSnapshot() : null;
  let scan: ScanData | null = demoMode ? createDemoScan() : null;
  let activeSliceY = 0;
  let snapshotLoading = false;
  let scanLoading = false;
  let cleanupCube: (() => void) | null = null;

  const orbit: CubeOrbitState = { rotX: -26, rotY: -36, autoOrbit: false };
  const lastNonZero: Record<FaceName, number> = {
    north: 15,
    south: 15,
    east: 15,
    west: 15,
    up: 15,
    down: 15,
  };
  const eventLog: Array<{ time: string; text: string }> = [];
  const signalHistory: number[] = demoMode ? [4, 6, 12, 12, 8, 15, 10, 12, 15] : [];
  const sliderDebounce: Partial<Record<FaceName, number>> = {};

  function pushLog(text: string) {
    eventLog.unshift({ time: new Date().toTimeString().slice(0, 8), text });
    if (eventLog.length > 28) eventLog.pop();
  }

  let mountedBlockDom = false;

  function applyIncomingState(next: BlockInfo) {
    const prevBlock = block;
    if (prevBlock) {
      for (const f of FACES) {
        const prev = prevBlock.faces[f];
        const cur = next.faces[f];
        if (prev !== cur) {
          pushLog(`${f.toUpperCase()} (${FACE_META[f].zh}): ${prev} -> ${cur}`);
        }
      }
    }
    let maxVal = 0;
    for (const f of FACES) {
      const v = next.faces[f] ?? 0;
      if (v > 0) lastNonZero[f] = v;
      if (v > maxVal) maxVal = v;
    }
    signalHistory.push(maxVal);
    if (signalHistory.length > 24) signalHistory.shift();

    const needsFullRender =
      !mountedBlockDom ||
      !prevBlock ||
      prevBlock.enabled !== next.enabled ||
      prevBlock.depleted !== next.depleted ||
      prevBlock.chunkLoaded !== next.chunkLoaded ||
      prevBlock.label !== next.label ||
      prevBlock.mode !== next.mode ||
      prevBlock.tier !== next.tier;

    block = next;
    errorMsg = null;

    if (needsFullRender) {
      render();
    } else {
      patchLiveDom(next);
    }
  }

  /**
   * 60fps surgical DOM updater: patches live faces, 3D cube LEDs, sliders, iOS switches,
   * durability bar, piston-moved coordinates, and TPS without tearing down DOM or cancelling animations.
   */
  function patchLiveDom(b: BlockInfo) {
    patchCube3DFaces(b.mode, b.faces, selectedFace);

    const coordsEl = document.getElementById('liveCoords');
    if (coordsEl) {
      coordsEl.textContent = `${b.id} · ${b.world} (${b.x}, ${b.y}, ${b.z}) · ${b.ownerName}`;
    }

    const tps = b.serverTps ?? 20;
    const tpsEl = document.getElementById('liveTpsPill');
    if (tpsEl) {
      tpsEl.textContent = `TPS ${tps.toFixed(1)}`;
      tpsEl.className = `pill ${tps >= 19 ? 'pill-ok' : tps >= 16.5 ? 'pill-warn' : 'pill-danger'} mono`;
    }

    if (!b.infiniteDurability) {
      const durPct = Math.round((Math.max(0, b.durability ?? 0) / Math.max(1, b.maxDurability ?? 1)) * 100);
      const durBar = document.getElementById('liveDurBar');
      if (durBar) {
        durBar.style.width = `${durPct}%`;
        durBar.className = `dur-fill ${durPct > 50 ? 'dur-high' : durPct > 20 ? 'dur-mid' : 'dur-low'}`;
      }
      const durText = document.getElementById('liveDurText');
      if (durText) {
        durText.textContent = `耐久 ${durPct}% (${(b.durability ?? 0).toLocaleString()} / ${(b.maxDurability ?? 0).toLocaleString()})`;
      }
    }

    const isOut = b.mode === 'OUTPUT';
    const analog = b.capabilities?.analogSignal !== false;

    for (const face of FACES) {
      const power = b.faces[face] ?? 0;
      const tile = document.querySelector<HTMLElement>(`[data-select-face="${face}"]`);
      if (!tile) continue;
      tile.classList.toggle('selected', selectedFace === face);
      tile.classList.toggle('active-out', isOut && power > 0);
      tile.classList.toggle('active-in', !isOut && power > 0);

      const num = tile.querySelector<HTMLElement>('.face-num');
      if (num) {
        num.textContent = isOut ? (analog ? String(power) : power > 0 ? 'ON' : 'OFF') : String(power);
        num.className = `face-num ${power > 0 ? (isOut ? 'out' : 'in') : 'zero'}`;
      }

      if (isOut) {
        const slider = tile.querySelector<HTMLInputElement>(`[data-slider-face="${face}"]`);
        if (slider && document.activeElement !== slider) {
          slider.value = String(power);
          const pct = Math.round((power / 15) * 100);
          slider.style.background = `linear-gradient(90deg, var(--accent-out) ${pct}%, var(--slider-track) ${pct}%)`;
        }
        const sw = tile.querySelector<HTMLButtonElement>(`[data-toggle-face="${face}"]`);
        if (sw) sw.classList.toggle('on', power > 0);
      } else {
        const cells = tile.querySelectorAll<HTMLElement>('.led-cell');
        cells.forEach((cell, idx) => cell.classList.toggle('lit', idx < power));
      }
    }

    const sparkWrap = document.getElementById('liveSparkWrap');
    if (sparkWrap) sparkWrap.innerHTML = renderSparkline(signalHistory);
  }

  async function loadInitial() {
    if (demoMode) {
      render();
      return;
    }
    if (!token) {
      errorMsg = '链接缺少访问密钥 (?token=...)。请在游戏内右键点击你的 APIBlock 获取完整直达链接。';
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
      if (res.data.capabilities?.basicSensors !== false) {
        void loadSensors();
      }
    } catch (e) {
      errorMsg = `无法连接至 API 服务器：${String(e)}`;
      render();
    }
  }

  function connectStream() {
    if (demoMode) return;
    const es = new EventSource(
      `/api/v1/blocks/${encodeURIComponent(blockId)}/stream?token=${encodeURIComponent(token)}`
    );
    es.onopen = () => {
      sseConnected = true;
      render();
    };
    es.addEventListener('state', (ev) => {
      try {
        applyIncomingState(JSON.parse((ev as MessageEvent).data) as BlockInfo);
      } catch {
        // ignore
      }
    });
    es.onerror = () => {
      sseConnected = false;
      render();
    };
  }

  async function loadSensors() {
    if (demoMode) {
      sensors = createDemoSensors();
      render();
      return;
    }
    const res = await fetchSensors(blockId, token);
    if (res.ok) {
      sensors = res.data;
      render();
    }
  }

  async function loadScan() {
    if (demoMode) {
      scan = createDemoScan();
      activeSliceY = 0;
      render();
      showToast('已刷新周边 3D 分层切片 (演示数据)');
      return;
    }
    scanLoading = true;
    render();
    const res = await fetchScan(blockId, token, block?.capabilities?.maxScanRadius ?? 2);
    scanLoading = false;
    if (res.ok) {
      scan = res.data;
      activeSliceY = 0;
      render();
    } else {
      const errObj = res.data as unknown as Record<string, unknown>;
      showToast(String(errObj.error ?? `扫描失败 (${res.status})`));
      render();
    }
  }

  async function takeSnapshot(face: FaceName) {
    if (demoMode) {
      snapshot = { ...createDemoSnapshot(), face };
      render();
      showToast(`已拍摄 ${face.toUpperCase()} 视野快照 (演示数据)`);
      return;
    }
    snapshotLoading = true;
    render();
    const res = await fetchSnapshot(blockId, token, face);
    snapshotLoading = false;
    if (res.ok) {
      snapshot = res.data;
      render();
    } else {
      const errObj = res.data as unknown as Record<string, unknown>;
      showToast(String(errObj.error ?? `抓拍失败 (${res.status})`));
      render();
    }
  }

  async function sendPower(face: FaceName, power: number, durationMs?: number) {
    if (!block) return;
    const clamped = Math.max(0, Math.min(15, Math.round(power)));
    block.faces[face] = clamped;
    if (clamped > 0) lastNonZero[face] = clamped;
    if (demoMode) {
      if (block.durability && block.durability > 0) block.durability -= 1;
      applyIncomingState({ ...block, faces: { ...block.faces } });
      if (durationMs && clamped > 0) {
        window.setTimeout(() => {
          if (block) {
            block.faces[face] = 0;
            applyIncomingState({ ...block, faces: { ...block.faces } });
          }
        }, durationMs);
      }
      return;
    }

    patchLiveDom(block);
    const res = await setFacePower(block.id, token, face, {
      power: clamped,
      ...(durationMs ? { durationMs } : {}),
    });
    if (res.status === 429) {
      showToast('请求频率过高，已触发服务器限流保护');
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
    if (demoMode) {
      for (const f of FACES) block.faces[f] = power;
      applyIncomingState({ ...block, faces: { ...block.faces } });
      showToast(power > 0 ? '已开启全部 6 个面' : '已关闭全部 6 个面');
      return;
    }
    const res = await setAllFaces(block.id, token, facesPayload);
    if (!res.ok) {
      const errObj = res.data as unknown as Record<string, unknown>;
      showToast(String(errObj.error ?? `批量操作失败 (${res.status})`));
      return;
    }
    applyIncomingState(res.data);
    showToast(power > 0 ? '已开启全部 6 个面 (15)' : '已关闭全部 6 个面 (0)');
  }

  function render() {
    cleanupCube?.();
    cleanupCube = null;

    if (errorMsg) {
      appEl.innerHTML = `
        <div class="shell">
          <header class="nav-bar">
            <div class="brand-group">
              <div class="brand-emblem out">${ICONS.cube}</div>
              <div class="brand-meta"><h1 class="brand-title">APIBlock Studio</h1></div>
            </div>
            <div class="nav-actions">${renderThemeSwitcher()}</div>
          </header>
          <div class="landing-wrap">
            <div class="card">
              <h2 class="card-title" style="margin-bottom:8px;">无法打开 APIBlock</h2>
              <p class="card-sub" style="margin-bottom:18px;">${escapeHtml(errorMsg)}</p>
              <a href="/" class="btn btn-primary">返回首页</a>
            </div>
          </div>
        </div>`;
      bindThemeSwitcher(appEl);
      return;
    }

    if (!block) {
      appEl.innerHTML = `
        <div class="shell">
          <div class="landing-wrap">
            <div class="card" style="text-align:center; padding:40px;">
              <h2 class="card-title">正在连接 Minecraft 服务器...</h2>
              <p class="card-sub mono" style="margin-top:6px;">${escapeHtml(blockId)}</p>
            </div>
          </div>
        </div>`;
      return;
    }

    const b = block;
    const isOut = b.mode === 'OUTPUT';
    const tier = b.tier ?? 'IRON';
    const tierKey = tier.toLowerCase();
    const caps = b.capabilities;
    const tps = b.serverTps ?? 20;
    const tpsPill = tps >= 19 ? 'pill-ok' : tps >= 16.5 ? 'pill-warn' : 'pill-danger';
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
        <header class="nav-bar">
          <div class="brand-group">
            <div class="brand-emblem ${isOut ? 'out' : 'in'}">${isOut ? ICONS.signalOut : ICONS.signalIn}</div>
            <div class="brand-meta">
              <div class="brand-title-row">
                <h1 class="brand-title">${escapeHtml(b.label || b.id)}</h1>
                <span class="pill ${isOut ? 'pill-out' : 'pill-in'}">${isOut ? 'OUTPUT' : 'INPUT'}</span>
                <span class="pill pill-tier-${tierKey}">${escapeHtml(b.tierName ?? tier)} ${caps ? `· ${caps.rps} RPS` : ''}</span>
                ${demoMode ? '<span class="pill pill-admin">DEMO</span>' : ''}
                ${!b.enabled ? '<span class="pill pill-danger">已熔断</span>' : ''}
                ${b.depleted ? '<span class="pill pill-warn">耐久耗尽</span>' : ''}
              </div>
              <div class="brand-sub mono" id="liveCoords">
                ${escapeHtml(b.id)} · ${escapeHtml(b.world)} (${b.x}, ${b.y}, ${b.z}) · ${escapeHtml(b.ownerName)}
              </div>
              <div class="dur-strip">
                <div class="dur-track"><div class="dur-fill ${durCls}" id="liveDurBar" style="width:${durPct}%"></div></div>
                <span class="mono" id="liveDurText" style="font-size:11.5px; color:var(--text-secondary);">
                  ${
                    b.infiniteDurability
                      ? 'INFINITE DURABILITY (NETHER STAR)'
                      : `耐久 ${durPct}% (${(b.durability ?? 0).toLocaleString()} / ${(b.maxDurability ?? 0).toLocaleString()})`
                  }
                </span>
              </div>
            </div>
          </div>

          <div class="nav-actions">
            <span class="status-chip ${sseConnected ? 'live' : ''}">
              <span class="live-dot"></span>${sseConnected ? 'LIVE' : '重连中'}
            </span>
            <span class="pill ${tpsPill} mono" id="liveTpsPill">TPS ${tps.toFixed(1)}</span>
            ${renderThemeSwitcher()}
            <button type="button" class="btn btn-sm" id="btnRename" title="重命名">${ICONS.edit}<span>重命名</span></button>
            <button type="button" class="btn btn-sm btn-primary" id="btnCopyUrl">${ICONS.copy}<span>复制链接</span></button>
          </div>
        </header>

        ${
          !b.chunkLoaded
            ? `<div class="banner banner-warn">
                <span>当前方块所在区块未加载。${isOut ? '可先设定目标强度，或临时唤醒该区块。' : '点击右侧按钮可临时加载区块以读取最新红石与传感数据。'}</span>
                ${caps && caps.chunkLeaseMaxSec > 0 ? `<button type="button" class="btn btn-sm btn-soft-warn" id="btnWakeChunk">唤醒区块 (30s)</button>` : ''}
              </div>`
            : ''
        }

        ${
          b.depleted
            ? `<div class="banner banner-danger">
                <span>耐久已耗尽。请在游戏内手持 <strong>${escapeHtml(caps?.repairLabel ?? '对应材料')}</strong> 潜行右键方块修复（每次恢复 25%），原有线路与链接均完整保留。</span>
              </div>`
            : ''
        }

        ${
          !b.enabled
            ? `<div class="banner banner-danger"><span>该 APIBlock 已被管理员熔断暂停，写入请求暂不生效。</span></div>`
            : ''
        }

        <div class="workspace-grid">
          <!-- Left Column: Interactive 3D Cube + 6-Face Control Deck + Spatial Visualizers -->
          <div class="stack">
            <section class="card">
              <div class="card-head">
                <div class="card-title-wrap">
                  ${ICONS.cube}
                  <h2 class="card-title">${isOut ? '六面红石输出控制台' : '六面红石输入遥测'}</h2>
                </div>
                <div style="display:flex; flex-wrap:wrap; gap:6px; align-items:center;">
                  ${
                    isOut
                      ? caps?.batchFaces !== false
                        ? `
                      <button type="button" class="btn btn-sm btn-output" id="btnAllOn">${ICONS.power}<span>全开 (15)</span></button>
                      <button type="button" class="btn btn-sm" id="btnAllOff">全关 (0)</button>
                    `
                        : `<span class="pill pill-neutral">铁制解锁批量控制</span>`
                      : `<button type="button" class="btn btn-sm" id="btnRefreshInput">${ICONS.refresh}<span>刷新</span></button>`
                  }
                </div>
              </div>

              ${renderCube3D(b.mode, tier, b.faces, selectedFace, orbit)}

              <div class="faces-grid">
                ${FACES.map((face) => renderFaceTile(b, face, selectedFace === face)).join('')}
              </div>
            </section>

            ${renderVisualTelemetryCard(b, sensors, snapshot, scan, activeSliceY, selectedFace, snapshotLoading, scanLoading, token)}

            ${
              !isOut
                ? `<section class="card">
                    <div class="card-head">
                      <div class="card-title-wrap">
                        ${ICONS.pulse}
                        <h2 class="card-title">实时信号波形与变更日志</h2>
                      </div>
                      <span class="card-sub">SSE 毫秒级推送</span>
                    </div>
                    <div id="liveSparkWrap">${renderSparkline(signalHistory)}</div>
                    <div style="margin-top:10px; max-height:150px; overflow-y:auto; display:flex; flex-direction:column; gap:6px;">
                      ${
                        eventLog.length === 0
                          ? `<div class="card-sub">等待游戏内输入红石信号变化...</div>`
                          : eventLog
                              .map(
                                (item) =>
                                  `<div class="neighbor-row mono"><span>${escapeHtml(item.text)}</span><span style="color:var(--text-tertiary);">${item.time}</span></div>`
                              )
                              .join('')
                      }
                    </div>
                  </section>`
                : ''
            }
          </div>

          <!-- Right Column: Interactive API Docs & Live Playground -->
          <div class="stack">
            <section class="card">
              <div class="card-head">
                <div class="card-title-wrap">
                  ${ICONS.terminal}
                  <h2 class="card-title">API 文档预览与在线调试</h2>
                </div>
                <div style="display:flex; gap:6px; align-items:center;">
                  <button type="button" class="btn btn-sm" id="btnMaskToken">${ICONS.lock}<span>${maskToken ? '显示密钥' : '脱敏密钥'}</span></button>
                  <button type="button" class="btn btn-sm btn-primary" id="btnCopyCode">${ICONS.copy}<span>复制</span></button>
                </div>
              </div>

              <div style="overflow-x:auto; margin-bottom:12px;">
                <div class="seg-control">
                  <button type="button" class="seg-btn ${docLang === 'curl' ? 'active' : ''}" data-lang="curl">cURL</button>
                  <button type="button" class="seg-btn ${docLang === 'js' ? 'active' : ''}" data-lang="js">JavaScript</button>
                  <button type="button" class="seg-btn ${docLang === 'python' ? 'active' : ''}" data-lang="python">Python</button>
                  <button type="button" class="seg-btn ${docLang === 'sse' ? 'active' : ''}" data-lang="sse">SSE</button>
                  <button type="button" class="seg-btn ${docLang === 'llm' ? 'active' : ''}" data-lang="llm">LLM / MCP</button>
                </div>
              </div>

              <pre class="code-block"><code>${escapeHtml(snippet)}</code></pre>

              <div class="playground-bar">
                <span style="font-size:13px; font-weight:650;">当前选中面：<span class="mono">${selectedFace.toUpperCase()}</span></span>
                <div style="display:flex; flex-wrap:wrap; gap:6px;">
                  <button type="button" class="btn btn-sm" id="btnTestGet">${ICONS.play}<span>测试 GET</span></button>
                  ${
                    isOut
                      ? caps?.pulse !== false
                        ? `<button type="button" class="btn btn-sm btn-output" id="btnTestPulse">${ICONS.pulse}<span>500ms 脉冲</span></button>`
                        : ''
                      : `<button type="button" class="btn btn-sm btn-primary" id="btnTestRaw">测试 ?format=raw</button>`
                  }
                </div>
              </div>

              ${
                lastPlaygroundRes
                  ? `
                <div class="mono" style="display:flex; flex-wrap:wrap; gap:10px; font-size:11.5px; color:var(--text-secondary); margin-bottom:8px;">
                  <span class="pill ${lastPlaygroundRes.ok ? 'pill-ok' : 'pill-danger'}">HTTP ${lastPlaygroundRes.status}</span>
                  <span>${lastPlaygroundRes.latencyMs} ms</span>
                  ${lastPlaygroundRes.headers['x-ratelimit-remaining'] ? `<span>剩余配额 ${lastPlaygroundRes.headers['x-ratelimit-remaining']}</span>` : ''}
                  ${lastPlaygroundRes.headers['x-server-tps'] ? `<span>TPS ${lastPlaygroundRes.headers['x-server-tps']}</span>` : ''}
                </div>
                <pre class="code-block" style="max-height:190px;"><code>${escapeHtml(
                  typeof lastPlaygroundRes.data === 'string'
                    ? lastPlaygroundRes.data
                    : JSON.stringify(lastPlaygroundRes.data, null, 2)
                )}</code></pre>`
                  : `<div class="card-sub">点击上方按钮可直接向你的服务器发起真实请求并检查响应头与 JSON。</div>`
              }

              <div style="margin-top:18px;">
                <div class="card-title" style="font-size:13.5px; margin-bottom:8px;">当前等级特性矩阵 (${escapeHtml(b.tierName ?? tier)})</div>
                <div style="display:flex; flex-wrap:wrap; gap:6px; margin-bottom:16px;">
                  ${renderTierFeaturePills(caps)}
                </div>
                <div class="card-title" style="font-size:13.5px; margin-bottom:4px;">完整端点清单</div>
                ${renderEndpointCatalog(b)}
              </div>
            </section>
          </div>
        </div>
      </div>`;

    mountedBlockDom = true;
    bindWorkspaceEvents();
    drawSnapshotToCanvas(snapshot);
  }

  function renderTierFeaturePills(caps: BlockInfo['capabilities']): string {
    if (!caps) return '';
    const list: Array<[string, boolean]> = [
      ['0-15 模拟强度', caps.analogSignal],
      ['定时脉冲', caps.pulse],
      ['批量多面写入', caps.batchFaces],
      ['光照与天气传感', caps.basicSensors],
      ['邻接方块与容器', caps.neighborSensors],
      ['活塞与飞行器推动', caps.pistonMovable],
      [`3D 扫描 (r<=${caps.maxScanRadius})`, caps.localScan],
      ['实体雷达', caps.entityRadar],
      ['防透视体素相机', caps.voxelCamera],
      [`按需区块加载 (${caps.chunkLeaseMaxSec}s)`, caps.chunkLeaseMaxSec > 0],
    ];
    return list
      .map(
        ([label, on]) =>
          `<span class="pill ${on ? 'pill-ok' : 'pill-neutral'}" style="${on ? '' : 'opacity:0.55;'}">${escapeHtml(label)}</span>`
      )
      .join('');
  }

  function renderFaceTile(b: BlockInfo, face: FaceName, isSelected: boolean): string {
    const meta = FACE_META[face];
    const power = b.faces[face] ?? 0;
    const isOut = b.mode === 'OUTPUT';
    const activeCls = power > 0 ? (isOut ? 'active-out' : 'active-in') : '';

    if (isOut) {
      const analog = b.capabilities?.analogSignal !== false;
      const canPulse = b.capabilities?.pulse !== false;
      const pct = Math.round((power / 15) * 100);
      return `
        <div class="face-tile ${activeCls} ${isSelected ? 'selected' : ''}" data-select-face="${face}">
          <div class="face-top">
            <div class="face-label-group">
              <span class="face-code">${meta.label}</span>
              <span class="face-zh">${meta.zh}</span>
              <span class="face-axis">${meta.axis}</span>
            </div>
            <div class="face-num ${power > 0 ? 'out' : 'zero'}">${analog ? power : power > 0 ? 'ON' : 'OFF'}</div>
          </div>
          ${
            analog
              ? `<input type="range" min="0" max="15" value="${power}" class="apple-slider"
                   style="background:linear-gradient(90deg, var(--accent-out) ${pct}%, var(--slider-track) ${pct}%);"
                   data-slider-face="${face}" />`
              : `<div class="card-sub" style="margin:6px 0 12px;">木制仅支持开关（石制解锁 0-15）</div>`
          }
          <div class="face-actions">
            ${
              analog
                ? `<div class="preset-pills">
                    <button type="button" class="btn btn-xs" data-preset-face="${face}" data-val="0">0</button>
                    <button type="button" class="btn btn-xs" data-preset-face="${face}" data-val="1">1</button>
                    <button type="button" class="btn btn-xs" data-preset-face="${face}" data-val="8">8</button>
                    <button type="button" class="btn btn-xs" data-preset-face="${face}" data-val="15">15</button>
                  </div>`
                : `<span class="card-sub mono" style="font-size:11px;">BINARY</span>`
            }
            <div style="display:flex; align-items:center; gap:8px;">
              ${canPulse ? `<button type="button" class="btn btn-xs" data-pulse-face="${face}" title="发送 500ms 脉冲">${ICONS.pulse}</button>` : ''}
              <button type="button" class="ios-switch ${power > 0 ? 'on' : ''}" data-toggle-face="${face}" aria-label="Toggle ${meta.label}"></button>
            </div>
          </div>
        </div>`;
    }

    const cells = Array.from({ length: 15 }, (_, idx) => `<div class="led-cell ${idx < power ? 'lit' : ''}"></div>`).join('');
    return `
      <div class="face-tile ${activeCls} ${isSelected ? 'selected' : ''}" data-select-face="${face}">
        <div class="face-top">
          <div class="face-label-group">
            <span class="face-code">${meta.label}</span>
            <span class="face-zh">${meta.zh}</span>
            <span class="face-axis">${meta.axis}</span>
          </div>
          <div class="face-num ${power > 0 ? 'in' : 'zero'}">${power}</div>
        </div>
        <div class="led-meter">${cells}</div>
        <div class="face-actions">
          <span class="card-sub">${power > 0 ? `正在接收 (${power}/15)` : '无输入信号'}</span>
          <span class="mono card-sub">${Math.round((power / 15) * 100)}%</span>
        </div>
      </div>`;
  }

  function renderVisualTelemetryCard(
    b: BlockInfo,
    s: SensorData | null,
    snap: SnapshotData | null,
    sc: ScanData | null,
    sliceY: number,
    face: FaceName,
    loadingSnap: boolean,
    loadingScan: boolean,
    tok: string
  ): string {
    const caps = b.capabilities;
    const canSensors = caps ? caps.basicSensors : true;
    const canScan = caps ? caps.localScan : true;
    const canCam = caps ? caps.voxelCamera : true;
    const canChunk = caps ? caps.chunkLeaseMaxSec > 0 : true;
    const svgUrl = `/api/v1/blocks/${encodeURIComponent(b.id)}/snapshot?face=${face}&format=svg&token=${encodeURIComponent(tok)}`;

    return `
      <section class="card">
        <div class="card-head">
          <div class="card-title-wrap">
            ${ICONS.radar}
            <h2 class="card-title">空间感知与可视化检视</h2>
          </div>
          <div style="display:flex; flex-wrap:wrap; gap:6px;">
            ${canSensors ? `<button type="button" class="btn btn-sm" id="btnRefreshSensors">${ICONS.refresh}<span>传感</span></button>` : `<span class="pill pill-neutral">石制解锁传感</span>`}
            ${canChunk ? `<button type="button" class="btn btn-sm" id="btnRenewChunk">续租区块</button>` : `<span class="pill pill-neutral">钻石解锁区块</span>`}
          </div>
        </div>

        ${
          s && s.environment && s.light
            ? `
          <div class="telemetry-grid">
            <div class="metric-pill">
              <div class="metric-pill-k">Biome</div>
              <div class="metric-pill-v mono" style="font-size:12.5px;">${escapeHtml(s.environment.biome)}</div>
            </div>
            <div class="metric-pill">
              <div class="metric-pill-k">Time / Weather</div>
              <div class="metric-pill-v mono" style="font-size:12.5px;">${s.environment.isDay ? 'DAY' : 'NIGHT'} · ${escapeHtml(s.environment.weather)}</div>
            </div>
            <div class="metric-pill">
              <div class="metric-pill-k">Light Level</div>
              <div class="metric-pill-v mono" style="font-size:12.5px;">${s.light.level} (Sky ${s.light.sky} / Blk ${s.light.block})</div>
            </div>
            ${
              s.radar
                ? `<div class="metric-pill">
                    <div class="metric-pill-k">Radar (${s.radar.radius}m)</div>
                    <div class="metric-pill-v mono" style="font-size:12.5px;">Players ${s.radar.players} · Mobs ${s.radar.mobs}</div>
                  </div>`
                : ''
            }
          </div>
          ${
            s.neighbors
              ? `<div class="neighbor-list">
                  ${FACES.map((f) => {
                    const n = s.neighbors![f];
                    const cont = n?.container
                      ? ` · ${Math.round(n.container.fillRatio * 100)}% (C:${n.container.comparatorSignal})`
                      : '';
                    return `<div class="neighbor-row ${f === face ? 'active' : ''}">
                      <span class="mono" style="color:var(--text-tertiary); font-weight:700;">${f.toUpperCase()}</span>
                      <span class="mono" style="font-size:11.5px;">${escapeHtml(n ? n.material : 'UNKNOWN')}${cont}</span>
                    </div>`;
                  }).join('')}
                </div>`
              : ''
          }`
            : `<div class="card-sub" style="margin-bottom:10px;">${canSensors ? '点击「传感」读取当前光照、天气、群系、6 面邻接容器填充率与实体雷达。' : '当前等级不支持世界传感，升级至石制及以上解锁。'}</div>`
        }

        <div class="vis-split">
          <div class="vis-box">
            <div class="vis-box-head">
              <span style="display:flex; align-items:center; gap:6px; font-weight:650; font-size:13px;">${ICONS.camera}体素摄像头 (${face.toUpperCase()})</span>
              ${
                canCam
                  ? `<button type="button" class="btn btn-xs btn-primary" id="btnTakeSnapshot">${loadingSnap ? '渲染中...' : '拍摄'}</button>`
                  : `<span class="pill pill-neutral">钻石解锁</span>`
              }
            </div>
            ${
              snap
                ? `<canvas id="voxelCamCanvas" class="cam-canvas"></canvas>
                   <div class="card-sub mono" style="display:flex; justify-content:space-between; align-items:center; margin-top:8px; font-size:11px;">
                     <span>${escapeHtml(snap.centerMaterial)} (${snap.centerDistance}m) · ${snap.renderMs}ms</span>
                     ${!demoMode ? `<a class="btn btn-xs" href="${svgUrl}" target="_blank" rel="noopener">SVG</a>` : ''}
                   </div>`
                : `<div class="card-sub" style="padding:26px 8px; text-align:center;">点击「拍摄」渲染当前选中面防透视视线画面</div>`
            }
          </div>

          <div class="vis-box">
            <div class="vis-box-head">
              <span style="display:flex; align-items:center; gap:6px; font-weight:650; font-size:13px;">${ICONS.layers}3D 周边分层切片</span>
              ${
                canScan
                  ? `<button type="button" class="btn btn-xs" id="btnRunScan">${loadingScan ? '扫描中...' : '扫描周围'}</button>`
                  : `<span class="pill pill-neutral">钻石解锁</span>`
              }
            </div>
            ${renderScanSliceMap(sc, sliceY)}
          </div>
        </div>
      </section>`;
  }

  function bindWorkspaceEvents() {
    if (!block) return;
    const b = block;

    bindThemeSwitcher(appEl);

    cleanupCube = bindCube3D(orbit, (face) => {
      selectedFace = face;
      if (b.mode === 'OUTPUT') {
        const next = (b.faces[face] ?? 0) > 0 ? 0 : lastNonZero[face] || 15;
        void sendPower(face, next);
      } else {
        render();
      }
    });

    appEl.querySelectorAll<HTMLElement>('[data-select-face]').forEach((el) => {
      el.addEventListener('click', (e) => {
        const t = e.target as HTMLElement;
        if (t.closest('button') || t.closest('input')) return;
        selectedFace = el.dataset.selectFace as FaceName;
        render();
      });
    });

    appEl.querySelectorAll<HTMLInputElement>('[data-slider-face]').forEach((input) => {
      input.addEventListener('input', () => {
        const f = input.dataset.sliderFace as FaceName;
        const val = Number(input.value);
        selectedFace = f;
        b.faces[f] = val;
        const pct = Math.round((val / 15) * 100);
        input.style.background = `linear-gradient(90deg, var(--accent-out) ${pct}%, var(--slider-track) ${pct}%)`;
        patchLiveDom(b);

        window.clearTimeout(sliderDebounce[f]);
        sliderDebounce[f] = window.setTimeout(() => void sendPower(f, val), 60);
      });
    });

    appEl.querySelectorAll<HTMLButtonElement>('[data-preset-face]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const f = btn.dataset.presetFace as FaceName;
        selectedFace = f;
        void sendPower(f, Number(btn.dataset.val));
      });
    });

    appEl.querySelectorAll<HTMLButtonElement>('[data-toggle-face]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const f = btn.dataset.toggleFace as FaceName;
        selectedFace = f;
        const next = (b.faces[f] ?? 0) > 0 ? 0 : lastNonZero[f] || 15;
        void sendPower(f, next);
      });
    });

    appEl.querySelectorAll<HTMLButtonElement>('[data-pulse-face]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const f = btn.dataset.pulseFace as FaceName;
        selectedFace = f;
        void sendPower(f, lastNonZero[f] || 15, 500);
        showToast(`${f.toUpperCase()} 已发送 500ms 脉冲`);
      });
    });

    appEl.querySelectorAll<HTMLButtonElement>('[data-slice-y]').forEach((btn) => {
      btn.addEventListener('click', () => {
        activeSliceY = Number(btn.dataset.sliceY);
        render();
      });
    });

    document.getElementById('btnAllOn')?.addEventListener('click', () => void sendBulkPower(15));
    document.getElementById('btnAllOff')?.addEventListener('click', () => void sendBulkPower(0));
    document.getElementById('btnRefreshInput')?.addEventListener('click', async () => {
      if (demoMode) {
        showToast('演示模式数据已是最新');
        return;
      }
      const res = await fetchBlock(b.id, token);
      if (res.ok) {
        applyIncomingState(res.data);
        showToast('已刷新输入状态');
      }
    });

    document.getElementById('btnCopyUrl')?.addEventListener('click', async () => {
      await navigator.clipboard.writeText(window.location.href);
      showToast('已复制方块直达链接');
    });

    document.getElementById('btnRename')?.addEventListener('click', async () => {
      const next = window.prompt('输入新的方块名称：', b.label || b.id);
      if (next === null) return;
      if (demoMode) {
        b.label = next.trim() || b.id;
        render();
        showToast('已重命名 (演示模式)');
        return;
      }
      const res = await updateBlockLabel(b.id, token, next.trim());
      if (res.ok) {
        applyIncomingState(res.data);
        showToast('名称已更新');
      }
    });

    document.getElementById('btnMaskToken')?.addEventListener('click', () => {
      maskToken = !maskToken;
      render();
    });

    document.getElementById('btnCopyCode')?.addEventListener('click', async () => {
      await navigator.clipboard.writeText(buildApiSnippets(b, token, maskToken, selectedFace, docLang));
      showToast('已复制示例代码');
    });

    appEl.querySelectorAll<HTMLButtonElement>('[data-lang]').forEach((btn) => {
      btn.addEventListener('click', () => {
        docLang = btn.dataset.lang as DocLang;
        render();
      });
    });

    document.getElementById('btnTestGet')?.addEventListener('click', async () => {
      if (demoMode) {
        lastPlaygroundRes = {
          status: 200,
          ok: true,
          latencyMs: 14,
          headers: { 'x-ratelimit-remaining': '39', 'x-server-tps': '20.0' },
          data: b,
          rawText: JSON.stringify(b),
        };
        render();
        return;
      }
      lastPlaygroundRes = await fetchBlock(b.id, token);
      if (lastPlaygroundRes.ok) applyIncomingState(lastPlaygroundRes.data as BlockInfo);
      else render();
    });

    document.getElementById('btnTestPulse')?.addEventListener('click', async () => {
      if (demoMode) {
        void sendPower(selectedFace, 15, 500);
        lastPlaygroundRes = {
          status: 200,
          ok: true,
          latencyMs: 16,
          headers: { 'x-ratelimit-remaining': '38', 'x-server-tps': '20.0' },
          data: b,
          rawText: JSON.stringify(b),
        };
        render();
        return;
      }
      lastPlaygroundRes = await setFacePower(b.id, token, selectedFace, { power: 15, durationMs: 500 });
      if (lastPlaygroundRes.ok) applyIncomingState(lastPlaygroundRes.data as BlockInfo);
      else render();
    });

    document.getElementById('btnTestRaw')?.addEventListener('click', async () => {
      lastPlaygroundRes = await apiRequest(
        `/api/v1/blocks/${encodeURIComponent(b.id)}/faces/${selectedFace}?format=raw&token=${encodeURIComponent(token)}`
      );
      render();
    });

    document.getElementById('btnRefreshSensors')?.addEventListener('click', () => {
      void loadSensors();
      showToast('已刷新环境传感数据');
    });
    document.getElementById('btnTakeSnapshot')?.addEventListener('click', () => void takeSnapshot(selectedFace));
    document.getElementById('btnRunScan')?.addEventListener('click', () => void loadScan());

    const handleWake = async () => {
      if (demoMode) {
        showToast('演示模式：已模拟续租区块 30 秒');
        return;
      }
      const res = await wakeBlockChunk(b.id, token, 30);
      if (res.ok) {
        showToast('已临时唤醒区块 (30 秒租约)');
        const fresh = await fetchBlock(b.id, token);
        if (fresh.ok) applyIncomingState(fresh.data);
        void loadSensors();
      } else {
        const errObj = res.data as unknown as Record<string, unknown>;
        showToast(String(errObj.error ?? `唤醒区块失败 (${res.status})`));
      }
    };
    document.getElementById('btnWakeChunk')?.addEventListener('click', () => void handleWake());
    document.getElementById('btnRenewChunk')?.addEventListener('click', () => void handleWake());
  }

  // Keyboard shortcuts: 1-6 select face, Space toggles selected Output face
  window.addEventListener('keydown', (e) => {
    if (!block) return;
    const tag = (e.target as HTMLElement | null)?.tagName;
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return;
    const idx = Number(e.key) - 1;
    if (idx >= 0 && idx < FACES.length) {
      selectedFace = FACES[idx];
      patchLiveDom(block);
      return;
    }
    if (e.code === 'Space' && block.mode === 'OUTPUT') {
      e.preventDefault();
      const next = (block.faces[selectedFace] ?? 0) > 0 ? 0 : lastNonZero[selectedFace] || 15;
      void sendPower(selectedFace, next);
    }
  });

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
          <header class="nav-bar">
            <div class="brand-group">
              <div class="brand-emblem admin">${ICONS.shield}</div>
              <div class="brand-meta"><h1 class="brand-title">APIBlock Fleet Console</h1></div>
            </div>
            <div class="nav-actions">${renderThemeSwitcher()}</div>
          </header>
          <div class="landing-wrap">
            <div class="card">
              <h2 class="card-title" style="margin-bottom:8px;">管理员认证失败</h2>
              <p class="card-sub" style="margin-bottom:18px;">${escapeHtml(errorMsg)}</p>
              <a href="/" class="btn btn-primary">返回首页</a>
            </div>
          </div>
        </div>`;
      bindThemeSwitcher(appEl);
      return;
    }

    if (!overview) {
      appEl.innerHTML = `
        <div class="shell">
          <div class="landing-wrap">
            <div class="card" style="text-align:center; padding:40px;">
              <h2 class="card-title">正在加载管理员总控面板...</h2>
            </div>
          </div>
        </div>`;
      return;
    }

    const activeElId = document.activeElement?.id;
    appEl.innerHTML = renderAdminView(overview, filter, sseConnected);
    bindThemeSwitcher(appEl);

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
