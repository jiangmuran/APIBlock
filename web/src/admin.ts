import { ICONS } from './icons';
import { renderThemeSwitcher } from './theme';
import { FACES, type AdminOverview, type BlockInfo } from './types';
import { escapeHtml } from './docs';

export interface AdminFilterState {
  query: string;
  mode: 'ALL' | 'OUTPUT' | 'INPUT';
  status: 'ALL' | 'ENABLED' | 'DISABLED' | 'LOADED';
}

function renderTpsRing(tps: number): string {
  const ratio = Math.max(0, Math.min(1, tps / 20));
  const r = 18;
  const c = 2 * Math.PI * r;
  const offset = c * (1 - ratio);
  const stroke = tps >= 19 ? 'var(--ok)' : tps >= 16.5 ? 'var(--warn)' : 'var(--danger)';
  return `
    <svg width="46" height="46" viewBox="0 0 46 46" aria-hidden="true">
      <circle cx="23" cy="23" r="${r}" fill="none" stroke="var(--slider-track)" stroke-width="4"/>
      <circle cx="23" cy="23" r="${r}" fill="none" stroke="${stroke}" stroke-width="4"
        stroke-linecap="round" stroke-dasharray="${c.toFixed(1)}" stroke-dashoffset="${offset.toFixed(1)}"
        transform="rotate(-90 23 23)"/>
    </svg>`;
}

export function renderAdminView(
  overview: AdminOverview,
  filter: AdminFilterState,
  sseConnected: boolean
): string {
  const m = overview.metrics;
  const expiresMin = Math.max(0, Math.round((overview.sessionExpiresAt - Date.now()) / 60000));

  const filtered = overview.blocks.filter((b) => {
    if (filter.mode !== 'ALL' && b.mode !== filter.mode) return false;
    if (filter.status === 'ENABLED' && !b.enabled) return false;
    if (filter.status === 'DISABLED' && b.enabled) return false;
    if (filter.status === 'LOADED' && !b.chunkLoaded) return false;
    if (filter.query.trim()) {
      const q = filter.query.trim().toLowerCase();
      const hay = `${b.id} ${b.label} ${b.ownerName} ${b.world} ${b.tier ?? ''} ${b.x},${b.y},${b.z}`.toLowerCase();
      if (!hay.includes(q)) return false;
    }
    return true;
  });

  return `
  <div class="shell">
    <header class="nav-bar">
      <div class="brand-group">
        <div class="brand-emblem admin">${ICONS.shield}</div>
        <div class="brand-meta">
          <div class="brand-title-row">
            <h1 class="brand-title">APIBlock Fleet Console</h1>
            <span class="pill pill-admin">ADMIN</span>
          </div>
          <div class="brand-sub mono">MC ${escapeHtml(m.mcVersion)} · Plugin v${escapeHtml(m.pluginVersion)} · 会话剩余 ${expiresMin} 分钟</div>
        </div>
      </div>
      <div class="nav-actions">
        <span class="status-chip ${sseConnected ? 'live' : ''}">
          <span class="live-dot"></span>${sseConnected ? 'LIVE' : '重连中'}
        </span>
        ${renderThemeSwitcher()}
        <button type="button" class="btn btn-sm" id="btnAdminRefresh">${ICONS.refresh}<span>刷新</span></button>
      </div>
    </header>

    <section class="kpi-row">
      <div class="kpi-tile">
        <div>
          <div class="kpi-k">服务端 TPS</div>
          <div class="kpi-v mono">${m.tps.toFixed(1)}</div>
          <div class="kpi-s">活跃流: ${m.activeStreams}</div>
        </div>
        ${renderTpsRing(m.tps)}
      </div>
      <div class="kpi-tile">
        <div>
          <div class="kpi-k">全服方块实例</div>
          <div class="kpi-v mono">${m.totalBlocks}</div>
          <div class="kpi-s">Output ${m.outputBlocks} · Input ${m.inputBlocks} · 加载 ${m.loadedBlocks}</div>
        </div>
      </div>
      <div class="kpi-tile">
        <div>
          <div class="kpi-k">近 1 分钟请求 / 限流</div>
          <div class="kpi-v mono">${m.requestsLastMinute} <span style="font-size:15px; color:var(--text-tertiary);">/ ${m.throttledLastMinute}</span></div>
          <div class="kpi-s">三级 TPS 自适应令牌桶</div>
        </div>
      </div>
      <div class="kpi-tile">
        <div>
          <div class="kpi-k">双通道连接状态</div>
          <div class="kpi-v mono" style="font-size:16px; margin-top:6px;">
            ${m.directEnabled ? `Direct :${m.directPort}` : 'Direct 关闭'}
          </div>
          <div class="kpi-s">Worker: ${!m.workerEnabled ? '未启用' : m.workerConnected ? '已连接' : '重连中'}</div>
        </div>
      </div>
    </section>

    <section class="card">
      <div class="card-head">
        <div class="card-title-wrap">
          ${ICONS.layers}
          <h2 class="card-title">全部 APIBlock (${filtered.length} / ${overview.blocks.length})</h2>
        </div>
        <div style="display:flex; flex-wrap:wrap; gap:8px; align-items:center;">
          <input id="adminSearch" class="input" type="search" placeholder="搜索 ID / 名称 / 玩家 / 世界 / 等级..." value="${escapeHtml(filter.query)}" />
          <select id="adminModeFilter" class="select">
            <option value="ALL" ${filter.mode === 'ALL' ? 'selected' : ''}>全部模式</option>
            <option value="OUTPUT" ${filter.mode === 'OUTPUT' ? 'selected' : ''}>仅 Output</option>
            <option value="INPUT" ${filter.mode === 'INPUT' ? 'selected' : ''}>仅 Input</option>
          </select>
          <select id="adminStatusFilter" class="select">
            <option value="ALL" ${filter.status === 'ALL' ? 'selected' : ''}>全部状态</option>
            <option value="ENABLED" ${filter.status === 'ENABLED' ? 'selected' : ''}>正常启用</option>
            <option value="DISABLED" ${filter.status === 'DISABLED' ? 'selected' : ''}>已熔断</option>
            <option value="LOADED" ${filter.status === 'LOADED' ? 'selected' : ''}>区块已加载</option>
          </select>
        </div>
      </div>

      ${
        filtered.length === 0
          ? `<div class="card-sub" style="text-align:center; padding:40px 12px;">没有匹配的 APIBlock 实例。</div>`
          : `<div class="table-scroll">
              <table class="fleet-table">
                <thead>
                  <tr>
                    <th>方块 / ID</th>
                    <th>模式与等级</th>
                    <th>耐久度</th>
                    <th>所有者</th>
                    <th>坐标与区块</th>
                    <th>6 面信号 (U/N/E/S/W/D)</th>
                    <th>调用</th>
                    <th>操作</th>
                  </tr>
                </thead>
                <tbody>
                  ${filtered.map(renderAdminRow).join('')}
                </tbody>
              </table>
            </div>`
      }
    </section>
  </div>`;
}

function renderAdminRow(b: BlockInfo): string {
  const modeCls = b.mode === 'OUTPUT' ? 'pill-out' : 'pill-in';
  const tierKey = (b.tier ?? 'IRON').toLowerCase();
  const openHref = b.token ? `/b/${encodeURIComponent(b.id)}?token=${encodeURIComponent(b.token)}` : '#';

  const durHtml = b.infiniteDurability
    ? `<span class="pill pill-tier-eternal">INFINITE</span>`
    : (() => {
        const max = Math.max(1, b.maxDurability ?? 1);
        const cur = Math.max(0, b.durability ?? max);
        const pct = Math.round((cur / max) * 100);
        const cls = pct > 50 ? 'dur-high' : pct > 20 ? 'dur-mid' : 'dur-low';
        return `<div style="display:flex; flex-direction:column; gap:4px;">
          <div class="dur-track" style="width:84px;"><div class="dur-fill ${cls}" style="width:${pct}%"></div></div>
          <span class="mono" style="font-size:11px; color:var(--text-tertiary);">${pct}% (${cur.toLocaleString()})</span>
        </div>`;
      })();

  const strip = FACES.map((f) => {
    const p = b.faces[f] ?? 0;
    const cls = p > 0 ? (b.mode === 'OUTPUT' ? 'out' : 'in') : '';
    return `<span class="mini-cell ${cls}" title="${f.toUpperCase()}: ${p}">${p}</span>`;
  }).join('');

  return `
    <tr class="${b.enabled ? '' : 'is-disabled'}">
      <td>
        <div style="font-weight:650;">${escapeHtml(b.label || b.id)}</div>
        <div class="mono" style="font-size:11px; color:var(--text-tertiary); margin-top:2px;">
          ${escapeHtml(b.id)}
          ${b.enabled ? '' : '<span class="pill pill-danger" style="margin-left:4px;">熔断</span>'}
          ${b.depleted ? '<span class="pill pill-warn" style="margin-left:4px;">耗尽</span>' : ''}
        </div>
      </td>
      <td>
        <div style="display:flex; flex-wrap:wrap; gap:4px;">
          <span class="pill ${modeCls}">${b.mode}</span>
          <span class="pill pill-tier-${tierKey}">${escapeHtml(b.tierName ?? b.tier ?? '铁制')}</span>
        </div>
      </td>
      <td>${durHtml}</td>
      <td style="font-weight:500;">${escapeHtml(b.ownerName)}</td>
      <td class="mono" style="font-size:12px;">
        <div>${escapeHtml(b.world)} (${b.x}, ${b.y}, ${b.z})</div>
        <div style="font-size:11px; color:${b.chunkLoaded ? 'var(--ok)' : 'var(--text-tertiary)'};">${b.chunkLoaded ? 'Loaded' : 'Unloaded'}</div>
      </td>
      <td><div class="mini-strip">${strip}</div></td>
      <td class="mono" style="font-size:12px;">
        <div>${b.totalCalls.toLocaleString()}</div>
        <div style="font-size:11px; color:var(--text-tertiary);">${b.lastApiCallAt ? formatAgo(b.lastApiCallAt) : '暂无'}</div>
      </td>
      <td>
        <div style="display:flex; flex-wrap:wrap; gap:5px;">
          ${b.token ? `<a class="btn btn-xs btn-primary" href="${openHref}" target="_blank" rel="noopener">${ICONS.external}<span>面板</span></a>` : ''}
          ${!b.infiniteDurability ? `<button type="button" class="btn btn-xs btn-soft-ok" data-admin-act="repair" data-id="${escapeHtml(b.id)}">修满</button>` : ''}
          <button type="button" class="btn btn-xs ${b.enabled ? 'btn-soft-warn' : 'btn-soft-ok'}" data-admin-act="toggle" data-id="${escapeHtml(b.id)}">${b.enabled ? '熔断' : '恢复'}</button>
          ${b.mode === 'OUTPUT' ? `<button type="button" class="btn btn-xs" data-admin-act="zero" data-id="${escapeHtml(b.id)}">归零</button>` : ''}
          <button type="button" class="btn btn-xs" data-admin-act="regen" data-id="${escapeHtml(b.id)}">换钥</button>
          <button type="button" class="btn btn-xs btn-soft-danger" data-admin-act="delete" data-id="${escapeHtml(b.id)}">移除</button>
        </div>
      </td>
    </tr>`;
}

function formatAgo(ts: number): string {
  const sec = Math.max(0, Math.floor((Date.now() - ts) / 1000));
  if (sec < 5) return '刚刚';
  if (sec < 60) return `${sec}s 前`;
  if (sec < 3600) return `${Math.floor(sec / 60)}m 前`;
  return `${Math.floor(sec / 3600)}h 前`;
}
