import { escapeHtml } from '../lib/dom';
import { FACE_META, FACES, type FaceName, type ScanData, type SensorData, type SnapshotData } from '../types';

const WEATHER: Record<string, string> = { CLEAR: '晴', RAIN: '雨', THUNDER: '雷暴' };

export function renderSensors(s: SensorData, selected: FaceName): string {
  if (!s.environment || !s.light) return `<p class="empty">方块所在区块未加载，没有可用读数。</p>`;
  const env = s.environment;
  const hour = Math.floor(((env.time / 1000 + 6) % 24) * 60);
  const clock = `${String(Math.floor(hour / 60)).padStart(2, '0')}:${String(hour % 60).padStart(2, '0')}`;
  const facts: Array<[string, string, string]> = [
    ['群系', env.biome, ''],
    ['时间', clock, env.isDay ? '白天' : '夜晚'],
    ['天气', WEATHER[env.weather] ?? env.weather, ''],
    ['光照', String(s.light.level), `天空 ${s.light.sky} · 方块 ${s.light.block}`],
  ];
  if (s.radar) facts.push([`雷达 ${s.radar.radius} 格`, `${s.radar.players} 玩家`, `${s.radar.mobs} 生物 · ${s.radar.others} 其他`]);

  const neighbors = s.neighbors
    ? `<ul class="neighbors">${FACES.map((f) => {
        const n = s.neighbors![f];
        const box = n?.container;
        const fill = box ? Math.round(box.fillRatio * 100) : 0;
        return `<li class="${f === selected ? 'selected' : ''}">
          <span>${FACE_META[f].label}</span><code>${n ? escapeHtml(n.material) : '未加载'}</code>
          ${box ? `<span class="fill" title="${box.occupiedSlots}/${box.totalSlots} 格已占用，比较器信号 ${box.comparatorSignal}"><i style="width:${fill}%"></i></span><small>${fill}%</small>` : ''}
        </li>`;
      }).join('')}</ul>`
    : '';
  return `<dl class="facts">${facts
    .map(([k, v, d]) => `<div><dt>${k}</dt><dd>${escapeHtml(v)}</dd>${d ? `<dd class="sub">${escapeHtml(d)}</dd>` : ''}</div>`)
    .join('')}</dl>${neighbors}`;
}

export function drawSnapshot(canvas: HTMLCanvasElement, snap: SnapshotData): void {
  canvas.width = snap.width;
  canvas.height = snap.height;
  const ctx = canvas.getContext('2d')!;
  const image = ctx.createImageData(snap.width, snap.height);
  for (let i = 0; i < snap.width * snap.height; i++) {
    const rgb = parseInt(snap.pixelsHex.substr(i * 6, 6), 16) || 0;
    image.data.set([rgb >> 16, (rgb >> 8) & 255, rgb & 255, 255], i * 4);
  }
  ctx.putImageData(image, 0, 0);
}

const MATERIAL_COLORS: Array<[RegExp, string]> = [
  [/^MASKED_STONE$/, '#5a5d63'],
  [/GRASS|MOSS|FERN/, '#5b9440'],
  [/LEAVES|VINE/, '#3f7a31'],
  [/WATER|LAPIS|BLUE/, '#3565d6'],
  [/LAVA|MAGMA/, '#e8641b'],
  [/REDSTONE_LAMP|GLOW|GOLD|TORCH|LANTERN/, '#e0a92e'],
  [/REDSTONE|TNT/, '#cf2b1a'],
  [/CHEST|BARREL|WOOD|PLANK|LOG|OAK|SPRUCE|BIRCH/, '#9a7044'],
  [/DIAMOND|PRISMARINE/, '#3fb8b4'],
  [/IRON|QUARTZ|SNOW/, '#d2d5d9'],
  [/OBSIDIAN|BLACKSTONE|NETHERITE|COAL|DEEPSLATE/, '#33323a'],
  [/GLASS|ICE/, '#9bd2ee'],
  [/SAND/, '#d9ca93'],
  [/DIRT|MUD/, '#80593a'],
];
const materialColor = (name: string) => MATERIAL_COLORS.find(([re]) => re.test(name))?.[1] ?? '#85898f';

export function renderScan(scan: ScanData, layer: number): string {
  if (!scan.chunkLoaded) return `<p class="empty">方块所在区块未加载，无法扫描。</p>`;
  const r = scan.radius;
  const range = Array.from({ length: r * 2 + 1 }, (_, i) => i - r);
  const cells = new Map<string, string>();
  const counts = new Map<string, number>();
  for (const [dx, dy, dz, id] of scan.blocks) {
    if (dy !== layer) continue;
    const name = scan.palette[id] ?? 'UNKNOWN';
    cells.set(`${dx},${dz}`, name);
    counts.set(name, (counts.get(name) ?? 0) + 1);
  }
  const grid = range
    .flatMap((dz) =>
      range.map((dx) => {
        const at = `(${dx}, ${layer}, ${dz})`;
        if (!dx && !dz && !layer) return `<i class="core" title="APIBlock ${at}"></i>`;
        const name = cells.get(`${dx},${dz}`);
        return name
          ? `<i style="background:${materialColor(name)}" title="${escapeHtml(name)} ${at}"></i>`
          : `<i class="air" title="空气 ${at}"></i>`;
      })
    )
    .join('');
  const legend = [...counts]
    .sort((a, b) => b[1] - a[1])
    .map(([name, n]) => `<li><i style="background:${materialColor(name)}"></i><code>${escapeHtml(name)}</code><small>${n}</small></li>`)
    .join('');
  return `
    <div class="slice">
      <div class="slice-layers" role="group" aria-label="高度层">${[...range]
        .reverse()
        .map((y) => `<button type="button" data-act="layer" data-arg="${y}" aria-pressed="${y === layer}" title="Y${y >= 0 ? '+' : ''}${y} 层">${y > 0 ? '+' : ''}${y}</button>`)
        .join('')}</div>
      <div class="slice-map"><span>N</span><div class="slice-grid" style="--n:${r * 2 + 1}">${grid}</div></div>
    </div>
    <ul class="legend">${legend || '<li class="none">这一层全是空气</li>'}</ul>`;
}
