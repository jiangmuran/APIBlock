import type { ScanData, SnapshotData } from './types';
import { escapeHtml } from './docs';

export function drawSnapshotToCanvas(snap: SnapshotData | null, canvasId = 'voxelCamCanvas'): void {
  if (!snap) return;
  const canvas = document.getElementById(canvasId) as HTMLCanvasElement | null;
  if (!canvas) return;
  canvas.width = snap.width;
  canvas.height = snap.height;
  const ctx = canvas.getContext('2d');
  if (!ctx) return;
  const img = ctx.createImageData(snap.width, snap.height);
  const hex = snap.pixelsHex;
  const total = snap.width * snap.height;
  for (let i = 0; i < total; i++) {
    const off = i * 6;
    const p = i * 4;
    img.data[p] = parseInt(hex.slice(off, off + 2), 16) || 0;
    img.data[p + 1] = parseInt(hex.slice(off + 2, off + 4), 16) || 0;
    img.data[p + 2] = parseInt(hex.slice(off + 4, off + 6), 16) || 0;
    img.data[p + 3] = 255;
  }
  ctx.putImageData(img, 0, 0);
}

function materialColor(name: string): string {
  if (name === 'MASKED_STONE') return '#52525b';
  if (name.includes('GRASS')) return '#4d8f3a';
  if (name.includes('LEAVES')) return '#366f2b';
  if (name.includes('WATER')) return '#2563eb';
  if (name.includes('LAVA')) return '#ea580c';
  if (name.includes('REDSTONE')) return '#dc2626';
  if (name.includes('CHEST') || name.includes('BARREL') || name.includes('WOOD') || name.includes('PLANK') || name.includes('OAK')) return '#9a6e43';
  if (name.includes('DIAMOND') || name.includes('PRISMARINE')) return '#06b6d4';
  if (name.includes('GOLD') || name.includes('LAMP') || name.includes('GLOW')) return '#eab308';
  if (name.includes('IRON') || name.includes('QUARTZ')) return '#cbd5e1';
  if (name.includes('OBSIDIAN') || name.includes('BLACKSTONE') || name.includes('NETHERITE')) return '#27272a';
  if (name.includes('GLASS')) return '#7dd3fc';
  if (name.includes('SAND')) return '#d6c78d';
  if (name.includes('DIRT')) return '#7c5539';
  return '#71717a';
}

export function renderScanSliceMap(scan: ScanData | null, activeY: number): string {
  if (!scan) {
    return `<div class="card-sub" style="padding:26px 8px; text-align:center;">点击「扫描周围」查看防矿透 3D 分层切片图</div>`;
  }
  const r = scan.radius;
  const size = r * 2 + 1;
  const layerMap = new Map<string, string>();
  for (const [dx, dy, dz, pid] of scan.blocks) {
    if (dy === activeY) {
      layerMap.set(`${dx},${dz}`, scan.palette[pid] ?? 'UNKNOWN');
    }
  }

  let cells = '';
  for (let dz = -r; dz <= r; dz++) {
    for (let dx = -r; dx <= r; dx++) {
      if (dx === 0 && dz === 0 && activeY === 0) {
        cells += `<div class="slice-cell is-core" style="background:var(--accent-out);" title="APIBlock Core (0, 0, 0)">AB</div>`;
        continue;
      }
      const mat = layerMap.get(`${dx},${dz}`);
      if (!mat) {
        cells += `<div class="slice-cell" style="background:rgba(148,163,184,0.06);" title="AIR (${dx}, ${activeY}, ${dz})"></div>`;
      } else {
        const bg = materialColor(mat);
        const short = mat.replace('_BLOCK', '').slice(0, 2);
        cells += `<div class="slice-cell" style="background:${bg};" title="${escapeHtml(mat)} (${dx}, ${activeY}, ${dz})">${escapeHtml(short)}</div>`;
      }
    }
  }

  const yButtons = Array.from({ length: size }, (_, i) => i - r)
    .map(
      (y) =>
        `<button type="button" class="seg-btn ${y === activeY ? 'active' : ''}" data-slice-y="${y}" style="padding:3px 7px; font-size:11px;">Y${y >= 0 ? `+${y}` : y}</button>`
    )
    .join('');

  return `
    <div style="display:flex; justify-content:center; margin-bottom:10px;">
      <div class="seg-control">${yButtons}</div>
    </div>
    <div class="slice-grid" style="grid-template-columns: repeat(${size}, 1fr);">
      ${cells}
    </div>
    <div class="card-sub mono" style="text-align:center; margin-top:8px; font-size:11px;">
      悬停方块查看材质 · ${scan.oresMasked ? '深埋矿物已自动脱敏' : '标准模式'} · N(-Z) 在上
    </div>`;
}

export function renderSparkline(history: number[]): string {
  if (history.length < 2) {
    return `<div class="card-sub" style="padding:12px 0;">信号波动趋势将在接收到多次变化后自动绘制。</div>`;
  }
  const w = 320;
  const h = 58;
  const pts = history
    .map((val, i) => {
      const x = (i / Math.max(1, history.length - 1)) * (w - 8) + 4;
      const y = h - 6 - (Math.max(0, Math.min(15, val)) / 15) * (h - 12);
      return `${x.toFixed(1)},${y.toFixed(1)}`;
    })
    .join(' ');
  const areaPts = `4,${h - 6} ${pts} ${(w - 4).toFixed(1)},${h - 6}`;
  return `
    <svg viewBox="0 0 ${w} ${h}" style="width:100%; height:64px; display:block;" role="img" aria-label="Signal Waveform">
      <defs>
        <linearGradient id="sparkFill" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%" stop-color="var(--accent-in)" stop-opacity="0.32"/>
          <stop offset="100%" stop-color="var(--accent-in)" stop-opacity="0"/>
        </linearGradient>
      </defs>
      <polygon points="${areaPts}" fill="url(#sparkFill)"/>
      <polyline points="${pts}" fill="none" stroke="var(--accent-in)" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>
    </svg>`;
}
