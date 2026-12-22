import type { BlockMode, FaceName } from './types';

function faceColor(mode: BlockMode, power: number): { fill: string; stroke: string; glow: number } {
  const ratio = Math.max(0, Math.min(15, power)) / 15;
  if (mode === 'OUTPUT') {
    if (power <= 0) return { fill: '#1b202d', stroke: '#333d52', glow: 0 };
    const r = Math.round(140 + ratio * 115);
    const g = Math.round(32 + ratio * 55);
    const b = Math.round(28 + ratio * 24);
    return {
      fill: `rgb(${r}, ${g}, ${b})`,
      stroke: `rgba(255, 118, 92, ${0.45 + ratio * 0.55})`,
      glow: ratio,
    };
  } else {
    if (power <= 0) return { fill: '#17202b', stroke: '#2c3d52', glow: 0 };
    const r = Math.round(12 + ratio * 20);
    const g = Math.round(118 + ratio * 118);
    const b = Math.round(150 + ratio * 105);
    return {
      fill: `rgb(${r}, ${g}, ${b})`,
      stroke: `rgba(72, 232, 255, ${0.45 + ratio * 0.55})`,
      glow: ratio,
    };
  }
}

export function renderIsometricCube(
  mode: BlockMode,
  faces: Record<FaceName, number>,
  selectedFace: FaceName | null
): string {
  const up = faceColor(mode, faces.up);
  const south = faceColor(mode, faces.south);
  const east = faceColor(mode, faces.east);
  const north = faceColor(mode, faces.north);
  const west = faceColor(mode, faces.west);
  const down = faceColor(mode, faces.down);

  const sel = (f: FaceName) => (selectedFace === f ? 'cube-face-selected' : '');
  const accentHex = mode === 'OUTPUT' ? '#ff4d42' : '#00d4ff';

  return `
  <div class="cube-stage">
    <svg viewBox="0 0 320 270" class="cube-svg" role="img" aria-label="APIBlock 6-Face Visualizer">
      <defs>
        <filter id="abGlow" x="-40%" y="-40%" width="180%" height="180%">
          <feGaussianBlur stdDeviation="5" result="blur" />
          <feMerge>
            <feMergeNode in="blur" />
            <feMergeNode in="SourceGraphic" />
          </feMerge>
        </filter>
        <linearGradient id="casingTop" x1="0%" y1="0%" x2="100%" y2="100%">
          <stop offset="0%" stop-color="#293246"/>
          <stop offset="100%" stop-color="#1a2130"/>
        </linearGradient>
        <linearGradient id="casingLeft" x1="0%" y1="0%" x2="0%" y2="100%">
          <stop offset="0%" stop-color="#1e2536"/>
          <stop offset="100%" stop-color="#131824"/>
        </linearGradient>
        <linearGradient id="casingRight" x1="0%" y1="0%" x2="0%" y2="100%">
          <stop offset="0%" stop-color="#171d2b"/>
          <stop offset="100%" stop-color="#0f131d"/>
        </linearGradient>
      </defs>

      <!-- Back/Hidden Faces Orbit Chips: NORTH (-Z) & WEST (-X) & DOWN (-Y) -->
      <g class="cube-orbit-chip ${sel('north')}" data-face="north" transform="translate(232, 34)">
        <rect x="-38" y="-16" width="76" height="32" rx="8" fill="${north.fill}" stroke="${north.stroke}" stroke-width="1.6" />
        <text x="0" y="-2" text-anchor="middle" class="cube-chip-title">NORTH</text>
        <text x="0" y="11" text-anchor="middle" class="cube-chip-val">${faces.north}</text>
      </g>
      <line x1="194" y1="42" x2="178" y2="62" stroke="${north.stroke}" stroke-dasharray="3 3" stroke-width="1.2" opacity="0.7" />

      <g class="cube-orbit-chip ${sel('west')}" data-face="west" transform="translate(64, 52)">
        <rect x="-36" y="-16" width="72" height="32" rx="8" fill="${west.fill}" stroke="${west.stroke}" stroke-width="1.6" />
        <text x="0" y="-2" text-anchor="middle" class="cube-chip-title">WEST</text>
        <text x="0" y="11" text-anchor="middle" class="cube-chip-val">${faces.west}</text>
      </g>
      <line x1="100" y1="58" x2="118" y2="74" stroke="${west.stroke}" stroke-dasharray="3 3" stroke-width="1.2" opacity="0.7" />

      <!-- Main Isometric Cube Casing -->
      <!-- Top Face (UP) -->
      <polygon points="160,52 238,96 160,140 82,96" fill="url(#casingTop)" stroke="#38445c" stroke-width="1.5" />
      <!-- Front-Left Face (SOUTH) -->
      <polygon points="82,96 160,140 160,218 82,174" fill="url(#casingLeft)" stroke="#303b52" stroke-width="1.5" />
      <!-- Front-Right Face (EAST) -->
      <polygon points="238,96 160,140 160,218 238,174" fill="url(#casingRight)" stroke="#293246" stroke-width="1.5" />

      <!-- Glowing Interactive Face Pads -->
      <!-- UP Pad -->
      <g class="cube-pad ${sel('up')}" data-face="up">
        <polygon points="160,68 210,96 160,124 110,96"
          fill="${up.fill}" stroke="${up.stroke}" stroke-width="2"
          ${up.glow > 0 ? 'filter="url(#abGlow)"' : ''} />
        <text x="160" y="92" text-anchor="middle" class="cube-face-lbl">UP</text>
        <text x="160" y="108" text-anchor="middle" class="cube-face-num">${faces.up}</text>
      </g>

      <!-- SOUTH Pad -->
      <g class="cube-pad ${sel('south')}" data-face="south">
        <polygon points="96,118 146,146 146,196 96,168"
          fill="${south.fill}" stroke="${south.stroke}" stroke-width="2"
          ${south.glow > 0 ? 'filter="url(#abGlow)"' : ''} />
        <text x="121" y="152" text-anchor="middle" class="cube-face-lbl">SOUTH</text>
        <text x="121" y="169" text-anchor="middle" class="cube-face-num">${faces.south}</text>
      </g>

      <!-- EAST Pad -->
      <g class="cube-pad ${sel('east')}" data-face="east">
        <polygon points="224,118 174,146 174,196 224,168"
          fill="${east.fill}" stroke="${east.stroke}" stroke-width="2"
          ${east.glow > 0 ? 'filter="url(#abGlow)"' : ''} />
        <text x="199" y="152" text-anchor="middle" class="cube-face-lbl">EAST</text>
        <text x="199" y="169" text-anchor="middle" class="cube-face-num">${faces.east}</text>
      </g>

      <!-- Exploded Bottom Face (DOWN) -->
      <line x1="160" y1="218" x2="160" y2="231" stroke="${down.stroke}" stroke-dasharray="3 3" stroke-width="1.2" opacity="0.7" />
      <g class="cube-orbit-chip ${sel('down')}" data-face="down" transform="translate(160, 248)">
        <rect x="-46" y="-16" width="92" height="32" rx="8" fill="${down.fill}" stroke="${down.stroke}" stroke-width="1.6" />
        <text x="-12" y="4" text-anchor="middle" class="cube-chip-title">DOWN</text>
        <text x="26" y="4" text-anchor="middle" class="cube-chip-val">${faces.down}</text>
      </g>

      <!-- Subtle Core Mode Indicator Dot -->
      <circle cx="160" cy="140" r="4.5" fill="${accentHex}" filter="url(#abGlow)" />
    </svg>
    <div class="cube-hint">点击立方体任意面可快速定位 / 切换信号</div>
  </div>`;
}
