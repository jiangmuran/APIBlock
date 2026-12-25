import { apiRequest, errorOf, fetchBlock, fetchScan, fetchSensors, fetchSnapshot, setAllFaces, setFacePower, updateBlockLabel, wakeBlockChunk } from '../api';
import { buildSnippet, DOC_LANGS, renderEndpoints, type DocLang } from '../components/apidocs';
import { Cube } from '../components/cube';
import { FaceDeck } from '../components/faces';
import { Timeline } from '../components/timeline';
import { drawSnapshot, renderScan, renderSensors } from '../components/world';
import { createDemoBlock, createDemoScan, createDemoSensors, createDemoSnapshot } from '../demo';
import { ICONS } from '../icons';
import { byId, copyText, delegate, escapeHtml, frameBatched, openDialog, setHtml, toast } from '../lib/dom';
import { openLiveStream, type LiveStatus } from '../lib/live';
import { themeSwitcher } from '../theme';
import { FACE_META, FACES, type ApiResponse, type BlockInfo, type FaceName, type ScanData, type SensorData, type SnapshotData } from '../types';
import { durability, HOME_LINK, liveBadge, renderNotice, tpsLevel } from './chrome';

interface Target {
  id: string;
  token: string;
  demo: boolean;
}

const PULSE_MS = 500;

export async function mountWorkspace(root: HTMLElement, target: Target): Promise<void> {
  if (target.demo) {
    new Workspace(root, target, createDemoBlock());
    return;
  }
  if (!target.token) {
    renderNotice(root, '链接不完整', '链接里缺少访问密钥。请在游戏内右键你的 APIBlock，重新点击聊天栏里的链接。');
    return;
  }
  renderNotice(root, '正在连接', target.id, false);
  const res = await fetchBlock(target.id, target.token);
  if (res.ok) new Workspace(root, target, res.data);
  else renderNotice(root, res.status === 404 ? '方块不存在' : res.status === 401 ? '链接已失效' : '打不开这个方块', explain(res));
}

function explain(res: ApiResponse<unknown>): string {
  if (res.status === 404) return '它可能已被拆除。方块拆除后，对应链接会立即失效。';
  if (res.status === 401) return '密钥不正确，或已被重置。请在游戏内右键方块获取新链接。';
  return errorOf(res);
}

class Workspace {
  private selected: FaceName = 'north';
  private status: LiveStatus = 'connecting';
  private lang: DocLang = 'curl';
  private hideToken = false;
  private response: ApiResponse | null = null;
  private sensors: SensorData | null = null;
  private snapshot: SnapshotData | null = null;
  private scan: ScanData | null = null;
  private layer = 0;
  private readonly busy = new Set<string>();

  /** Local intent per face, shown instead of server state until the write settles. */
  private readonly pending = new Map<FaceName, number>();
  private readonly writing = new Set<FaceName>();
  private readonly lastOn: Partial<Record<FaceName, number>> = {};

  private readonly timeline = new Timeline();
  private readonly cube: Cube;
  private readonly deck: FaceDeck;
  private readonly paint = frameBatched(() => this.render());
  private closeStream = () => {};
  private readonly ticker: number;
  private readonly onKey = (e: KeyboardEvent) => this.handleKey(e);

  constructor(private readonly root: HTMLElement, private readonly target: Target, private block: BlockInfo) {
    root.innerHTML = this.skeleton();
    this.cube = new Cube(byId('cube'), (face) => {
      // First click selects; only a second click on the same face switches real redstone
      if (face === this.selected && this.writable) this.toggle(face);
      else this.select(face, false);
    });
    this.deck = new FaceDeck(byId('faces'), block, {
      onSelect: (face) => this.select(face),
      onPower: (face, power) => this.write(face, power),
    });
    this.bind();
    if (target.demo) {
      // An empty trace explains nothing, so the demo starts with a minute of plausible history
      for (const [ago, north, east, west] of [[58, 0, 8, 4], [47, 15, 8, 4], [44, 0, 3, 4], [29, 9, 3, 15], [24, 9, 11, 0], [12, 12, 11, 4]]) {
        this.timeline.record({ ...block.faces, north, east, west }, Date.now() - ago * 1000);
      }
    }
    this.accept(block);
    this.ticker = window.setInterval(() => this.paintTimeline(), 1000);

    if (target.demo) {
      this.status = 'live';
      this.sensors = createDemoSensors();
      this.snapshot = createDemoSnapshot();
      this.scan = createDemoScan();
    } else {
      this.closeStream = openLiveStream({
        url: `/api/v1/blocks/${encodeURIComponent(target.id)}/stream?token=${encodeURIComponent(target.token)}`,
        onStatus: (status) => {
          this.status = status;
          this.paint();
        },
        onEvent: (type, data) => {
          if (type === 'state') this.accept(data as BlockInfo);
          else if (type === 'deleted') this.end('方块已被拆除', '它的 API 链接已随之失效。耐久与等级保留在掉落的物品上。');
          else this.end('链接已失效', '这个方块的密钥刚刚被重置。请在游戏内右键方块获取新链接。');
        },
        resync: () => this.resync(),
      });
    }
    this.render();
  }

  // ---------------------------------------------------------------- state

  private get isOutput(): boolean {
    return this.block.mode === 'OUTPUT';
  }

  private get writable(): boolean {
    return this.isOutput && this.block.enabled && !this.block.depleted;
  }

  private faces(): Record<FaceName, number> {
    const view = { ...this.block.faces };
    for (const [face, power] of this.pending) view[face] = power;
    return view;
  }

  private accept(next: BlockInfo): void {
    this.block = next;
    for (const f of FACES) if (next.faces[f] > 0) this.lastOn[f] = next.faces[f];
    this.timeline.record(next.faces);
    this.paint();
  }

  private async resync(): Promise<boolean> {
    const res = await fetchBlock(this.target.id, this.target.token);
    if (res.ok) this.accept(res.data);
    if (res.status === 401 || res.status === 404) {
      this.end(res.status === 404 ? '方块已被拆除' : '链接已失效', explain(res));
      return false;
    }
    return true;
  }

  private end(title: string, detail: string): void {
    this.closeStream();
    clearInterval(this.ticker);
    window.removeEventListener('keydown', this.onKey);
    renderNotice(this.root, title, detail);
    this.render = () => {};
  }

  // --------------------------------------------------------------- actions

  private select(face: FaceName, turn = true): void {
    if (face === this.selected) return;
    this.selected = face;
    if (turn) this.cube.reveal(face);
    this.paint();
    this.paintTimeline();
  }

  private toggle(face: FaceName): void {
    this.write(face, this.faces()[face] > 0 ? 0 : (this.lastOn[face] ?? 15));
  }

  /**
   * Shows the new level at once and sends it. While a request for this face is in flight, newer values
   * replace each other, so a drag ends on the right level and replies can never arrive out of order.
   */
  private write(face: FaceName, power: number): void {
    if (!this.writable) return;
    this.pending.set(face, power);
    if (power > 0) this.lastOn[face] = power;
    this.paint();
    if (this.target.demo) this.settleDemo({ [face]: power });
    else if (!this.writing.has(face)) void this.flush(face);
  }

  private async flush(face: FaceName): Promise<void> {
    this.writing.add(face);
    const gap = 1000 / Math.max(1, this.block.capabilities?.rps ?? 10);
    let sent: number;
    do {
      sent = this.pending.get(face)!;
      const [res] = await Promise.all([
        setFacePower(this.target.id, this.target.token, face, { power: sent }),
        new Promise((done) => setTimeout(done, gap)),
      ]);
      if (!res.ok) {
        // Fall back to what the server last confirmed rather than showing a level that never applied
        this.pending.delete(face);
        this.writing.delete(face);
        this.fail(res);
        return;
      }
      if (this.pending.get(face) === sent) this.pending.delete(face);
      this.accept(res.data);
    } while (this.pending.has(face));
    this.writing.delete(face);
  }

  private async writeAll(power: number): Promise<void> {
    if (!this.writable) return;
    const all = Object.fromEntries(FACES.map((f) => [f, power])) as Record<FaceName, number>;
    if (this.target.demo) {
      this.settleDemo(all);
      return;
    }
    const res = await setAllFaces(this.target.id, this.target.token, all);
    if (res.ok) this.accept(res.data);
    else this.fail(res);
  }

  private async pulse(face: FaceName): Promise<void> {
    if (!this.writable) return;
    this.select(face);
    if (this.target.demo) {
      this.settleDemo({ [face]: 15 });
      setTimeout(() => this.settleDemo({ [face]: 0 }), PULSE_MS);
      return;
    }
    const res = await setFacePower(this.target.id, this.target.token, face, { power: 15, durationMs: PULSE_MS });
    if (res.ok) this.accept(res.data);
    else this.fail(res);
  }

  private settleDemo(faces: Partial<Record<FaceName, number>>): void {
    this.pending.clear();
    this.accept({ ...this.block, durability: (this.block.durability ?? 1) - 1, faces: { ...this.block.faces, ...faces } });
  }

  private fail(res: ApiResponse<unknown>): void {
    toast(res.status === 429 ? '操作太快，已被服务器限流，请稍等一下' : errorOf(res), 'error');
    this.paint();
  }

  /** Runs one request per button at a time and shows it as busy meanwhile. */
  private async guarded(key: string, work: () => Promise<void>): Promise<void> {
    if (this.busy.has(key)) return;
    this.busy.add(key);
    this.paint();
    await work();
    this.busy.delete(key);
    this.paint();
  }

  private loadSensors(): Promise<void> {
    return this.guarded('sensors', async () => {
      if (this.target.demo) return;
      const res = await fetchSensors(this.target.id, this.target.token);
      if (res.ok) this.sensors = res.data;
      else this.fail(res);
    });
  }

  private loadScan(): Promise<void> {
    return this.guarded('scan', async () => {
      if (this.target.demo) return;
      const res = await fetchScan(this.target.id, this.target.token, this.block.capabilities?.maxScanRadius ?? 2);
      if (!res.ok) return this.fail(res);
      this.scan = res.data;
      this.layer = Math.max(-res.data.radius, Math.min(res.data.radius, this.layer));
    });
  }

  private takeSnapshot(): Promise<void> {
    const face = this.selected;
    return this.guarded('snapshot', async () => {
      if (this.target.demo) {
        this.snapshot = { ...createDemoSnapshot(), face };
        return;
      }
      const res = await fetchSnapshot(this.target.id, this.target.token, face);
      if (res.ok) this.snapshot = res.data;
      else this.fail(res);
    });
  }

  private wakeChunk(): Promise<void> {
    return this.guarded('chunk', async () => {
      const seconds = this.block.capabilities?.chunkLeaseMaxSec ?? 30;
      if (!this.target.demo) {
        const res = await wakeBlockChunk(this.target.id, this.target.token, seconds);
        if (!res.ok) return this.fail(res);
        await this.resync();
      }
      toast(`区块将保持加载 ${seconds} 秒`);
    });
  }

  private tryRequest(kind: string): Promise<void> {
    return this.guarded('try', async () => {
      if (this.target.demo) {
        this.response = { status: 200, ok: true, latencyMs: 14, headers: { 'x-ratelimit-remaining': '39' }, data: this.block, rawText: '' };
        return;
      }
      if (kind === 'raw') {
        this.response = await apiRequest(`/api/v1/blocks/${encodeURIComponent(this.target.id)}/faces/${this.selected}?format=raw`, { token: this.target.token });
        return;
      }
      const res = await fetchBlock(this.target.id, this.target.token);
      if (res.ok) this.accept(res.data);
      this.response = res;
    });
  }

  private async rename(): Promise<void> {
    const label = await openDialog({ title: '重命名方块', body: '', confirm: '保存', input: { label: '名称', value: this.block.label, maxLength: 48 } });
    if (label === null || label === this.block.label) return;
    if (this.target.demo) {
      this.accept({ ...this.block, label: label || this.block.id });
      return;
    }
    const res = await updateBlockLabel(this.target.id, this.target.token, label);
    if (res.ok) this.accept(res.data);
    else this.fail(res);
  }

  private bind(): void {
    delegate(this.root.querySelector('.view')!, {
      select: (face) => this.select(face as FaceName),
      toggle: (face) => {
        this.select(face as FaceName);
        this.toggle(face as FaceName);
      },
      pulse: (face) => void this.pulse(face as FaceName),
      all: (power) => void this.writeAll(Number(power)),
      sensors: () => void this.loadSensors(),
      scan: () => void this.loadScan(),
      layer: (y) => {
        this.layer = Number(y);
        this.paint();
      },
      snapshot: () => void this.takeSnapshot(),
      chunk: () => void this.wakeChunk(),
      lang: (lang) => {
        this.lang = lang as DocLang;
        this.paint();
      },
      mask: () => {
        this.hideToken = !this.hideToken;
        this.paint();
      },
      try: (kind) => void this.tryRequest(kind),
      rename: () => void this.rename(),
      copyCode: () => void copyText(this.snippet(), '代码已复制'),
      copyLink: () => void copyText(location.href, '链接已复制。拿到它的人都能操作这个方块'),
    });
    window.addEventListener('keydown', this.onKey);
  }

  private handleKey(e: KeyboardEvent): void {
    // Leave keys alone while a control or dialog has focus: Space there means "press this button"
    if (e.ctrlKey || e.metaKey || e.altKey || (e.target as Element).closest?.('input, button, a, select, textarea, dialog')) return;
    const face = FACES[Number(e.key) - 1];
    if (e.key !== ' ' && face) this.select(face);
    if (e.code === 'Space' && this.writable && !e.repeat) {
      e.preventDefault();
      this.toggle(this.selected);
    }
  }

  // ------------------------------------------------------------- rendering

  private snippet(): string {
    return buildSnippet(this.block, this.hideToken ? 'YOUR_TOKEN' : this.target.token, this.selected, this.lang);
  }

  private skeleton(): string {
    const caps = this.block.capabilities;
    const locked = (tier: string) => `<span class="tag">${tier}解锁</span>`;
    return `
      <div class="view ${this.isOutput ? 'is-output' : 'is-input'}">
        <header class="topbar">
          ${HOME_LINK}
          <div class="topbar-title" id="title"></div>
          <div class="topbar-tools">
            <span id="health" class="health"></span>
            ${themeSwitcher()}
            <button type="button" class="btn" data-act="copyLink">${ICONS.copy}复制链接</button>
          </div>
        </header>
        <div id="alerts" aria-live="polite"></div>

        <main>
          <section class="bench" aria-label="红石控制台">
            <div class="stage">
              <div id="cube"></div>
              <p class="hint">拖动旋转，点击选面${this.isOutput ? '，再点一次切换开关' : ''}</p>
              <div id="durability"></div>
            </div>
            <div class="deck">
              <div class="section-head">
                <h2>${this.isOutput ? '六面输出' : '六面读取'}</h2>
                ${
                  this.isOutput
                    ? caps?.batchFaces !== false
                      ? `<div class="row"><button type="button" class="btn" data-act="all" data-arg="0">全部关闭</button><button type="button" class="btn signal" data-act="all" data-arg="15">全部开启</button></div>`
                      : `<span class="muted">批量控制 ${locked('铁制')}</span>`
                    : ''
                }
              </div>
              <div id="faces"></div>
              <details class="trace" open><summary>最近一分钟</summary><div id="timeline"></div></details>
            </div>
          </section>

          <div class="columns">
            <section aria-label="周边环境">
              <div class="section-head">
                <h2>周边环境</h2>
                <div class="row">
                  ${caps && caps.chunkLeaseMaxSec > 0 ? `<button type="button" class="btn" data-act="chunk" title="让所在区块保持加载 ${caps.chunkLeaseMaxSec} 秒">保持加载</button>` : ''}
                  ${caps?.basicSensors ? `<button type="button" class="btn" data-act="sensors">${ICONS.refresh}读取</button>` : locked('石制')}
                </div>
              </div>
              <div id="sensors"></div>
              <div class="pair">
                <div>
                  <div class="section-head small"><h3>体素相机</h3><span id="camAction">${caps?.voxelCamera ? '' : locked('钻石')}</span></div>
                  <div id="camera"></div>
                </div>
                <div>
                  <div class="section-head small"><h3>分层扫描</h3><span id="scanAction">${caps?.localScan ? '' : locked('钻石')}</span></div>
                  <div id="scan"></div>
                </div>
              </div>
            </section>

            <section aria-label="API">
              <div class="section-head">
                <h2>用代码控制</h2>
                <div class="row" id="codeTools"></div>
              </div>
              <div id="langs"></div>
              <pre class="code" tabindex="0" aria-label="示例代码"><code id="code"></code></pre>
              <div class="section-head small"><h3>试一试</h3>
                <div class="row">
                  ${this.isOutput ? '' : `<button type="button" class="btn" data-act="try" data-arg="raw">读取单面数字</button>`}
                  <button type="button" class="btn" data-act="try" data-arg="state">发送 GET 请求</button>
                </div>
              </div>
              <div id="response"></div>
            </section>
          </div>

          <section aria-label="端点">
            <div class="section-head"><h2>全部端点</h2><code class="muted">/api/v1/blocks/${escapeHtml(this.block.id)}</code></div>
            <ul class="endpoints">${renderEndpoints(this.block)}</ul>
          </section>
        </main>
      </div>`;
  }

  private render(): void {
    const b = this.block;
    const faces = this.faces();
    const caps = b.capabilities;
    document.title = `${b.label} · APIBlock`;

    this.cube.update(b, faces, this.selected);
    this.deck.update(faces, this.selected, this.writable);

    setHtml(byId('title'), `
      <div class="title-line"><h1>${escapeHtml(b.label)}</h1>
        <button type="button" class="icon-btn" data-act="rename" aria-label="重命名" title="重命名">${ICONS.edit}</button>
        <span class="mode">${this.isOutput ? '输出' : '读取'}</span><span class="tag">${escapeHtml(b.tierName ?? b.tier ?? '')}</span>${this.target.demo ? '<span class="tag">演示</span>' : ''}</div>
      <span>${escapeHtml(b.world)} ${b.x}, ${b.y}, ${b.z} · ${escapeHtml(b.ownerName)} · <code>${escapeHtml(b.id)}</code></span>`);

    const tps = b.serverTps ?? 20;
    setHtml(byId('health'), `${liveBadge(this.status)}<span class="tps ${tpsLevel(tps)}">TPS ${tps.toFixed(1)}</span>`);

    const dur = durability(b);
    setHtml(byId('durability'), `
      <div class="meter-head"><span>耐久</span><span>${dur.text}</span></div>
      <div class="meter ${b.infiniteDurability ? 'infinite' : dur.level}"><i style="width:${dur.percent}%"></i></div>`);

    const alerts: string[] = [];
    if (!b.enabled) alerts.push(`<div class="alert bad"><span>管理员已停用这个方块，所有输出保持为 0。</span></div>`);
    if (b.depleted) alerts.push(`<div class="alert bad"><span>耐久耗尽，输出已停止。在游戏内手持${escapeHtml(caps?.repairLabel ?? '对应材料')}潜行右键方块即可修复，每次恢复 25%。</span></div>`);
    if (!b.chunkLoaded) {
      alerts.push(`<div class="alert warn"><span>方块所在区块未加载，${this.isOutput ? '设置会在区块加载后生效' : '显示的是最后一次读数'}。</span>
        ${caps && caps.chunkLeaseMaxSec > 0 && !b.depleted ? `<button type="button" class="btn" data-act="chunk">加载 ${caps.chunkLeaseMaxSec} 秒</button>` : ''}</div>`);
    }
    setHtml(byId('alerts'), alerts.join(''));

    this.root.querySelectorAll<HTMLButtonElement>('[data-act="all"]').forEach((x) => (x.disabled = !this.writable));
    this.root.querySelectorAll<HTMLButtonElement>('[data-act="sensors"], [data-act="chunk"], [data-act="try"]').forEach((x) => {
      x.disabled = this.busy.has(x.dataset.act!) || (!!b.depleted && x.dataset.act !== 'try');
    });

    this.renderWorld();
    this.renderApi();
  }

  private renderWorld(): void {
    const caps = this.block.capabilities;
    const cost = (points: number) => (this.block.infiniteDurability ? '' : `每次消耗 ${points} 点耐久。`);
    setHtml(byId('sensors'), this.sensors
      ? renderSensors(this.sensors, this.selected)
      : `<p class="empty">${caps?.basicSensors ? `读取光照、天气${caps.neighborSensors ? '，以及六面相邻方块' : ''}。${cost(1)}` : '石制及以上等级可读取光照与天气。'}</p>`);

    const face = FACE_META[this.selected].label;
    if (caps?.voxelCamera) {
      setHtml(byId('camAction'), `<button type="button" class="btn" data-act="snapshot" ${this.busy.has('snapshot') || this.block.depleted ? 'disabled' : ''}>拍摄 ${face}</button>`);
    }
    const snap = this.snapshot;
    const changed = setHtml(byId('camera'), snap
      ? `<!-- ${snap.pixelsHex.length}:${hash(snap.pixelsHex)} --><canvas class="viewfinder" style="aspect-ratio:${snap.width}/${snap.height}" role="img" aria-label="${snap.face} 面视野"></canvas>
         <p class="caption"><span>${FACE_META[snap.face].label}</span><span>正前方 <code>${escapeHtml(snap.centerMaterial)}</code> ${snap.centerDistance} 格</span></p>`
      : `<p class="empty boxed">${caps?.voxelCamera ? `从选中的面向外看一眼。${cost(5)}` : '钻石及以上等级可拍摄方块视野。'}</p>`);
    if (changed && snap) drawSnapshot(byId('camera').querySelector('canvas')!, snap);

    if (caps?.localScan) {
      setHtml(byId('scanAction'), `<button type="button" class="btn" data-act="scan" ${this.busy.has('scan') || this.block.depleted ? 'disabled' : ''}>扫描</button>`);
    }
    setHtml(byId('scan'), this.scan
      ? renderScan(this.scan, this.layer)
      : `<p class="empty boxed">${caps?.localScan ? `逐层查看周围的方块。${cost(3)}` : '钻石及以上等级可扫描周围方块。'}</p>`);
  }

  private renderApi(): void {
    setHtml(byId('codeTools'), `
      <button type="button" class="btn" data-act="mask" aria-pressed="${this.hideToken}">${this.hideToken ? '显示密钥' : '隐藏密钥'}</button>
      <button type="button" class="btn" data-act="copyCode">${ICONS.copy}复制代码</button>`);
    setHtml(byId('langs'), `<div class="segmented" role="group" aria-label="示例语言">${DOC_LANGS.map(
      ([id, label]) => `<button type="button" data-act="lang" data-arg="${id}" aria-pressed="${id === this.lang}">${label}</button>`
    ).join('')}</div>`);
    setHtml(byId('code'), escapeHtml(this.snippet()));

    const r = this.response;
    setHtml(byId('response'), r
      ? `<p class="response-line"><strong class="${r.ok ? 'ok' : 'bad'}">${r.status || '无响应'}</strong><span>${r.latencyMs} ms</span>${
          r.headers['x-ratelimit-remaining'] ? `<span>剩余配额 ${escapeHtml(r.headers['x-ratelimit-remaining'])}</span>` : ''
        }</p><pre class="code response" tabindex="0" aria-label="响应内容"><code>${escapeHtml(typeof r.data === 'string' ? r.data : JSON.stringify(r.data, null, 2))}</code></pre>`
      : `<p class="empty">向你的服务器发送真实请求，查看状态码、延迟与返回内容。</p>`);
  }

  private paintTimeline(): void {
    const host = byId('timeline');
    if (document.hidden || !(host.closest('details') as HTMLDetailsElement).open) return;
    setHtml(host, this.timeline.render(this.selected));
  }
}

function hash(s: string): number {
  let h = 0;
  for (let i = 0; i < s.length; i++) h = (h * 31 + s.charCodeAt(i)) | 0;
  return h;
}
