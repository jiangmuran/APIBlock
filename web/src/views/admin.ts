import { adminAction, errorOf, fetchAdminOverview } from '../api';
import { ICONS } from '../icons';
import { byId, delegate, escapeHtml, frameBatched, openDialog, setHtml, toast } from '../lib/dom';
import { openLiveStream, type LiveStatus } from '../lib/live';
import { themeSwitcher } from '../theme';
import { FACES, type AdminOverview, type BlockInfo } from '../types';
import { durability, HOME_LINK, liveBadge, renderNotice, tpsLevel } from './chrome';

type Action = 'toggle' | 'zero' | 'regen' | 'repair' | 'delete';
const REFRESH_MS = 10_000;

const CONFIRM: Partial<Record<Action, { title: string; body: string; confirm: string }>> = {
  regen: { title: '重置密钥？', body: '现有链接会立即失效，正在使用它的脚本和页面都会断开。', confirm: '重置密钥' },
  delete: { title: '移除注册？', body: '方块的 API 链接会永久失效，游戏里会留下一个普通方块。这一步无法撤销。', confirm: '移除' },
};

export async function mountAdmin(root: HTMLElement, token: string): Promise<void> {
  if (!token) {
    renderNotice(root, '需要管理员链接', '请在游戏内执行 /apiblock admin，然后点击生成的登录链接。');
    return;
  }
  renderNotice(root, '正在连接', '读取全服方块', false);
  const res = await fetchAdminOverview(token);
  if (res.ok) new AdminConsole(root, token, res.data);
  else renderNotice(root, res.status === 401 ? '管理员链接已过期' : '无法打开控制台', errorOf(res));
}

class AdminConsole {
  private status: LiveStatus = 'connecting';
  private readonly blocks = new Map<string, BlockInfo>();
  private readonly rows = new Map<string, HTMLTableRowElement>();
  private readonly paint = frameBatched(() => this.render());
  private readonly closeStream: () => void;
  private readonly timer: number;

  constructor(private readonly root: HTMLElement, private readonly token: string, private overview: AdminOverview) {
    document.title = '全服方块 · APIBlock';
    root.innerHTML = this.skeleton();
    this.load(overview);
    for (const id of ['search', 'mode', 'state']) byId(id).addEventListener('input', this.paint);
    delegate(root.querySelector('.view')!, {
      refresh: () => void this.refresh(true),
      block: (arg) => {
        const [action, id] = arg.split(':') as [Action, string];
        void this.act(action, id);
      },
    });
    this.closeStream = openLiveStream({
      url: `/api/v1/admin/stream?token=${encodeURIComponent(token)}`,
      onStatus: (status) => {
        this.status = status;
        this.paint();
      },
      onEvent: (type, data) => {
        if (type === 'state') this.merge(data as BlockInfo);
        else if (type === 'deleted') this.blocks.delete((data as { id: string }).id);
        else void this.refresh(); // a rotated key is only visible in the authenticated overview
        this.paint();
      },
      resync: () => this.refresh(),
    });
    // Request counters are not part of the event stream
    this.timer = window.setInterval(() => !document.hidden && void this.refresh(), REFRESH_MS);
    this.render();
  }

  private load(overview: AdminOverview): void {
    this.overview = overview;
    this.blocks.clear();
    // The server lists blocks in hash order; fix one so rows never jump around
    for (const b of overview.blocks.sort((a, c) => c.createdAt - a.createdAt || a.id.localeCompare(c.id))) this.blocks.set(b.id, b);
  }

  private merge(next: BlockInfo): void {
    // Broadcast events never contain keys, so keep the one we already have
    this.blocks.set(next.id, { ...next, token: next.token ?? this.blocks.get(next.id)?.token });
    if (next.serverTps !== undefined) this.overview.metrics.tps = next.serverTps;
  }

  private async refresh(announce = false): Promise<boolean> {
    const res = await fetchAdminOverview(this.token);
    if (res.status === 401) {
      this.closeStream();
      clearInterval(this.timer);
      this.render = () => {};
      renderNotice(this.root, '管理员链接已过期', errorOf(res));
      return false;
    }
    if (res.ok) this.load(res.data);
    if (announce) toast(res.ok ? '已刷新' : errorOf(res), res.ok ? 'info' : 'error');
    this.paint();
    return true;
  }

  private async act(action: Action, id: string): Promise<void> {
    const block = this.blocks.get(id);
    if (!block) return;
    const ask = CONFIRM[action];
    if (ask && (await openDialog({ ...ask, title: `${ask.title.replace('？', '')}「${block.label}」？`, danger: true })) === null) return;
    const res = await adminAction(this.token, id, action);
    if (!res.ok) {
      toast(errorOf(res), 'error');
      return;
    }
    if (action === 'delete') this.blocks.delete(id);
    else this.merge(res.data);
    toast({ toggle: res.data.enabled ? '已恢复' : '已停用', zero: '六面已归零', regen: '密钥已重置', repair: '耐久已修满', delete: '已移除' }[action]);
    this.paint();
  }

  private skeleton(): string {
    return `
      <div class="view">
        <header class="topbar">
          ${HOME_LINK}
          <div class="topbar-title"><div class="title-line"><h1>全服方块</h1><span class="tag">管理员</span></div><span id="session"></span></div>
          <div class="topbar-tools"><span id="live"></span>${themeSwitcher()}<button type="button" class="btn" data-act="refresh">${ICONS.refresh}刷新</button></div>
        </header>
        <main>
          <section class="kpis" id="kpis" aria-label="运行状态"></section>
          <section>
            <div class="section-head">
              <h2 id="count"></h2>
              <div class="row filters">
                <input id="search" class="input" type="search" placeholder="搜索名称、玩家、ID、世界" aria-label="搜索方块" />
                <select id="mode" class="input" aria-label="模式"><option value="">全部模式</option><option value="OUTPUT">输出</option><option value="INPUT">读取</option></select>
                <select id="state" class="input" aria-label="状态"><option value="">全部状态</option><option value="on">启用中</option><option value="off">已停用</option><option value="empty">耐久耗尽</option><option value="loaded">区块已加载</option></select>
              </div>
            </div>
            <table class="fleet">
              <thead><tr><th>方块</th><th>所有者</th><th>位置</th><th><span class="faces-head">${FACES.map((f) => `<abbr title="${f}">${f[0].toUpperCase()}</abbr>`).join('')}</span></th><th>耐久</th><th>调用</th><th><span class="sr-only">操作</span></th></tr></thead>
              <tbody id="rows"></tbody>
            </table>
            <p class="empty" id="none" hidden></p>
          </section>
        </main>
      </div>`;
  }

  private matches(b: BlockInfo): boolean {
    const q = byId<HTMLInputElement>('search').value.trim().toLowerCase();
    const mode = byId<HTMLSelectElement>('mode').value;
    const state = byId<HTMLSelectElement>('state').value;
    if (mode && b.mode !== mode) return false;
    if (state === 'on' && !b.enabled) return false;
    if (state === 'off' && b.enabled) return false;
    if (state === 'empty' && !b.depleted) return false;
    if (state === 'loaded' && !b.chunkLoaded) return false;
    return !q || `${b.label} ${b.id} ${b.ownerName} ${b.world} ${b.tierName} ${b.x},${b.y},${b.z}`.toLowerCase().includes(q);
  }

  private render(): void {
    const m = this.overview.metrics;
    const all = [...this.blocks.values()];
    const minutes = Math.max(0, Math.round((this.overview.sessionExpiresAt - Date.now()) / 60_000));
    setHtml(byId('session'), `MC ${escapeHtml(m.mcVersion)} · 插件 ${escapeHtml(m.pluginVersion)} · 会话还剩 ${minutes} 分钟`);
    setHtml(byId('live'), liveBadge(this.status));

    const outputs = all.filter((b) => b.mode === 'OUTPUT').length;
    const ticks = Math.round(m.tps);
    setHtml(byId('kpis'), `
      <div><span>TPS</span><strong class="${tpsLevel(m.tps)}">${m.tps.toFixed(1)}</strong><span class="ticks ${tpsLevel(m.tps)}" aria-hidden="true">${Array.from({ length: 20 }, (_, i) => `<i class="${i < ticks ? 'lit' : ''}"></i>`).join('')}</span></div>
      <div><span>方块</span><strong>${all.length}</strong><small>${outputs} 输出 · ${all.length - outputs} 读取 · ${all.filter((b) => b.chunkLoaded).length} 已加载</small></div>
      <div><span>近一分钟请求</span><strong>${m.requestsLastMinute.toLocaleString()}</strong><small>${m.throttledLastMinute ? `${m.throttledLastMinute.toLocaleString()} 次被限流` : '没有限流'} · ${m.activeStreams} 条实时流</small></div>
      <div><span>通道</span><ul><li class="${m.directEnabled ? 'ok' : ''}">直连${m.directEnabled ? ` :${m.directPort}` : ' 未启用'}</li><li class="${m.workerConnected ? 'ok' : m.workerEnabled ? 'warn' : ''}">Worker ${m.workerConnected ? '已连接' : m.workerEnabled ? '重连中' : '未启用'}</li></ul></div>`);

    // Keyed rows: only blocks that changed touch the DOM, and typing in the search box is never interrupted
    const body = byId('rows');
    let shown = 0;
    let index = 0;
    for (const b of all) {
      let row = this.rows.get(b.id);
      if (!row) {
        row = document.createElement('tr');
        this.rows.set(b.id, row);
      }
      if (body.children[index] !== row) body.insertBefore(row, body.children[index] ?? null);
      index++;
      setHtml(row, rowHtml(b));
      row.className = `${b.mode === 'OUTPUT' ? 'is-output' : 'is-input'} ${b.enabled ? '' : 'off'}`;
      row.hidden = !this.matches(b);
      if (!row.hidden) shown++;
    }
    for (const [id, row] of this.rows) {
      if (!this.blocks.has(id)) {
        row.remove();
        this.rows.delete(id);
      }
    }
    setHtml(byId('count'), shown === all.length ? `${all.length} 个方块` : `${shown} / ${all.length} 个方块`);
    byId('none').hidden = shown > 0;
    byId('none').textContent = all.length ? '没有符合条件的方块。' : '服务器上还没有人放置 APIBlock。';
  }
}

function rowHtml(b: BlockInfo): string {
  const dur = durability(b);
  const button = (action: Action, label: string, cls = '') =>
    `<button type="button" class="link ${cls}" data-act="block" data-arg="${action}:${escapeHtml(b.id)}">${label}</button>`;
  return `
    <td class="c-name"><strong>${escapeHtml(b.label)}</strong><span><span class="mode">${b.mode === 'OUTPUT' ? '输出' : '读取'}</span> ${escapeHtml(b.tierName ?? '')}${b.enabled ? '' : ' · <b class="bad">已停用</b>'}${b.depleted ? ' · <b class="bad">耐久耗尽</b>' : ''}</span></td>
    <td class="c-owner" data-label="所有者">${escapeHtml(b.ownerName)}</td>
    <td class="c-pos" data-label="位置"><code>${b.x}, ${b.y}, ${b.z}</code><span>${escapeHtml(b.world)}${b.chunkLoaded ? '' : ' · 未加载'}</span></td>
    <td class="c-faces" data-label="信号"><span class="levels">${FACES.map((f) => `<i class="${b.faces[f] ? 'lit' : ''}" style="--p:${b.faces[f] / 15}" title="${f} ${b.faces[f]}">${b.faces[f]}</i>`).join('')}</span></td>
    <td class="c-dur" data-label="耐久"><div class="meter ${b.infiniteDurability ? 'infinite' : dur.level}" title="${dur.text}"><i style="width:${dur.percent}%"></i></div><span>${b.infiniteDurability ? '无限' : `${dur.percent}%`}</span></td>
    <td class="c-calls" data-label="调用">${b.totalCalls.toLocaleString()}</td>
    <td class="c-actions"><div>
      ${b.token ? `<a class="link strong" href="/b/${encodeURIComponent(b.id)}?token=${encodeURIComponent(b.token)}" target="_blank" rel="noopener">打开</a>` : ''}
      ${button('toggle', b.enabled ? '停用' : '恢复')}
      ${b.mode === 'OUTPUT' ? button('zero', '归零') : ''}
      ${b.infiniteDurability ? '' : button('repair', '修满')}
      ${button('regen', '换密钥')}
      ${button('delete', '移除', 'bad')}
    </div></td>`;
}
