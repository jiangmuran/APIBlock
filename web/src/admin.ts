import { FACES, type AdminOverview, type BlockInfo } from './types';
import { escapeHtml } from './docs';

export interface AdminFilterState {
  query: string;
  mode: 'ALL' | 'OUTPUT' | 'INPUT';
  status: 'ALL' | 'ENABLED' | 'DISABLED' | 'LOADED';
}

export function renderAdminView(
  overview: AdminOverview,
  filter: AdminFilterState,
  sseConnected: boolean
): string {
  const m = overview.metrics;
  const tpsClass = m.tps >= 19 ? 'tps-good' : m.tps >= 16.5 ? 'tps-warn' : 'tps-bad';

  const filtered = overview.blocks.filter((b) => {
    if (filter.mode !== 'ALL' && b.mode !== filter.mode) return false;
    if (filter.status === 'ENABLED' && !b.enabled) return false;
    if (filter.status === 'DISABLED' && b.enabled) return false;
    if (filter.status === 'LOADED' && !b.chunkLoaded) return false;
    if (filter.query.trim()) {
      const q = filter.query.trim().toLowerCase();
      const hay = `${b.id} ${b.label} ${b.ownerName} ${b.world} ${b.x},${b.y},${b.z}`.toLowerCase();
      if (!hay.includes(q)) return false;
    }
    return true;
  });

  const expiresMin = Math.max(0, Math.round((overview.sessionExpiresAt - Date.now()) / 60000));

  return `
  <div class="shell admin-shell">
    <header class="topbar">
      <div class="brand">
        <div class="brand-logo admin-logo">⚡</div>
        <div>
          <div class="brand-title">APIBlock <span class="pill pill-admin">ADMIN CONSOLE</span></div>
          <div class="brand-sub">MC ${escapeHtml(m.mcVersion)} · Plugin v${escapeHtml(m.pluginVersion)} · 会话剩余 ${expiresMin} 分钟</div>
        </div>
      </div>
      <div class="topbar-actions">
        <span class="live-chip ${sseConnected ? 'is-live' : ''}">
          <span class="dot"></span>${sseConnected ? '实时同步中' : '重连中...'}
        </span>
        <span class="tps-chip ${tpsClass}">TPS ${m.tps.toFixed(1)}</span>
        <button class="btn btn-ghost" id="btnAdminRefresh">刷新数据</button>
      </div>
    </header>

    <section class="kpi-grid">
      <div class="kpi-card">
        <div class="kpi-label">总方块数</div>
        <div class="kpi-value">${m.totalBlocks}</div>
        <div class="kpi-sub">Output ${m.outputBlocks} · Input ${m.inputBlocks} · 已加载区块 ${m.loadedBlocks}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">近 1 分钟请求 / 限流</div>
        <div class="kpi-value">${m.requestsLastMinute} <span class="kpi-muted">/ ${m.throttledLastMinute}</span></div>
        <div class="kpi-sub">活跃实时流: ${m.activeStreams}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">直连端口模式</div>
        <div class="kpi-value">${m.directEnabled ? `:${m.directPort}` : '已关闭'}</div>
        <div class="kpi-sub">${m.directEnabled ? '本地 HTTP + SSE 运行中' : '可在 config.yml 开启'}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">Cloudflare Worker 隧道</div>
        <div class="kpi-value">${!m.workerEnabled ? '未启用' : m.workerConnected ? '已连接' : '重连中'}</div>
        <div class="kpi-sub">${m.workerEnabled ? 'MC 服务器反向 WSS 隧道' : '可在 config.yml 配置'}</div>
      </div>
    </section>

    <section class="panel">
      <div class="panel-head admin-toolbar">
        <h2>全部 APIBlock 实例 (${filtered.length} / ${overview.blocks.length})</h2>
        <div class="filter-bar">
          <input id="adminSearch" class="input" type="search" placeholder="搜索 ID / 名称 / 玩家 / 世界 / 坐标..." value="${escapeHtml(filter.query)}" />
          <select id="adminModeFilter" class="select">
            <option value="ALL" ${filter.mode === 'ALL' ? 'selected' : ''}>全部模式</option>
            <option value="OUTPUT" ${filter.mode === 'OUTPUT' ? 'selected' : ''}>仅 Output</option>
            <option value="INPUT" ${filter.mode === 'INPUT' ? 'selected' : ''}>仅 Input</option>
          </select>
          <select id="adminStatusFilter" class="select">
            <option value="ALL" ${filter.status === 'ALL' ? 'selected' : ''}>全部状态</option>
            <option value="ENABLED" ${filter.status === 'ENABLED' ? 'selected' : ''}>正常启用</option>
            <option value="DISABLED" ${filter.status === 'DISABLED' ? 'selected' : ''}>已熔断禁用</option>
            <option value="LOADED" ${filter.status === 'LOADED' ? 'selected' : ''}>区块已加载</option>
          </select>
        </div>
      </div>

      ${
        filtered.length === 0
          ? `<div class="empty-state">没有匹配的 APIBlock 方块。</div>`
          : `<div class="admin-table-wrap">
              <table class="admin-table">
                <thead>
                  <tr>
                    <th>方块 / ID</th>
                    <th>模式 / 等级</th>
                    <th>耐久度</th>
                    <th>所有者</th>
                    <th>坐标与区块</th>
                    <th>6 面实时信号 (U/N/E/S/W/D)</th>
                    <th>调用统计</th>
                    <th>管理操作</th>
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
  const modeClass = b.mode === 'OUTPUT' ? 'pill-output' : 'pill-input';
  const openHref = b.token ? `/b/${encodeURIComponent(b.id)}?token=${encodeURIComponent(b.token)}` : '#';
  const faceDots = FACES.map((f) => {
    const p = b.faces[f] ?? 0;
    const cls = p > 0 ? (b.mode === 'OUTPUT' ? 'mini-led-out' : 'mini-led-in') : 'mini-led-off';
    return `<span class="mini-led ${cls}" title="${f.toUpperCase()}: ${p}">${p}</span>`;
  }).join('');

  const tierKey = (b.tier ?? 'IRON').toLowerCase();
  const durHtml = b.infiniteDurability
    ? `<span class="pill pill-eternal">✦ ♾ 无限</span>`
    : (() => {
        const max = Math.max(1, b.maxDurability ?? 1);
        const cur = Math.max(0, b.durability ?? max);
        const pct = Math.round((cur / max) * 100);
        const cls = pct > 50 ? 'dur-high' : pct > 20 ? 'dur-mid' : 'dur-low';
        return `<div class="dur-mini">
          <div class="dur-bar"><div class="dur-fill ${cls}" style="width:${pct}%"></div></div>
          <span class="mono cell-sub">${pct}% (${cur.toLocaleString()})</span>
        </div>`;
      })();

  return `
    <tr class="${b.enabled ? '' : 'row-disabled'}">
      <td>
        <div class="cell-title">${escapeHtml(b.label || b.id)}</div>
        <div class="cell-sub mono">${escapeHtml(b.id)} ${b.enabled ? '' : '<span class="pill pill-danger">已熔断</span>'} ${b.depleted ? '<span class="pill pill-warn">耐久耗尽</span>' : ''}</div>
      </td>
      <td>
        <span class="pill ${modeClass}">${b.mode}</span>
        <span class="pill pill-tier-${tierKey}" style="margin-left:4px;">${escapeHtml(b.tierName ?? b.tier ?? '铁制')}</span>
      </td>
      <td>${durHtml}</td>
      <td>
        <div class="cell-title">${escapeHtml(b.ownerName)}</div>
      </td>
      <td class="mono">
        <div>${escapeHtml(b.world)} (${b.x}, ${b.y}, ${b.z})</div>
        <div class="cell-sub">${b.chunkLoaded ? '🟢 区块已加载' : '⚪ 区块未加载'}</div>
      </td>
      <td><div class="mini-led-strip">${faceDots}</div></td>
      <td class="mono">
        <div>${b.totalCalls} 次</div>
        <div class="cell-sub">${b.lastApiCallAt ? formatAgo(b.lastApiCallAt) : '暂无调用'}</div>
      </td>
      <td>
        <div class="row-actions">
          ${b.token ? `<a class="btn btn-xs btn-primary" href="${openHref}" target="_blank" rel="noopener">打开面板</a>` : ''}
          ${!b.infiniteDurability ? `<button class="btn btn-xs btn-ok" data-admin-act="repair" data-id="${escapeHtml(b.id)}">修满</button>` : ''}
          <button class="btn btn-xs ${b.enabled ? 'btn-warn' : 'btn-ok'}" data-admin-act="toggle" data-id="${escapeHtml(b.id)}">
            ${b.enabled ? '熔断' : '恢复'}
          </button>
          ${
            b.mode === 'OUTPUT'
              ? `<button class="btn btn-xs btn-ghost" data-admin-act="zero" data-id="${escapeHtml(b.id)}">归零</button>`
              : ''
          }
          <button class="btn btn-xs btn-ghost" data-admin-act="regen" data-id="${escapeHtml(b.id)}">换钥</button>
          <button class="btn btn-xs btn-danger" data-admin-act="delete" data-id="${escapeHtml(b.id)}">移除</button>
        </div>
      </td>
    </tr>`;
}

function formatAgo(ts: number): string {
  const sec = Math.max(0, Math.floor((Date.now() - ts) / 1000));
  if (sec < 5) return '刚刚';
  if (sec < 60) return `${sec} 秒前`;
  if (sec < 3600) return `${Math.floor(sec / 60)} 分钟前`;
  return `${Math.floor(sec / 3600)} 小时前`;
}
