import { ICONS } from './icons';
import type { BlockMode, BlockTier, FaceName } from './types';

export interface CubeOrbitState {
  rotX: number;
  rotY: number;
  autoOrbit: boolean;
}

const FACE_ORDER: FaceName[] = ['south', 'north', 'east', 'west', 'up', 'down'];

export function renderCube3D(
  mode: BlockMode,
  tier: BlockTier,
  faces: Record<FaceName, number>,
  selectedFace: FaceName,
  orbit: CubeOrbitState
): string {
  const tierClass = `tier-${tier.toLowerCase()}`;
  const isOut = mode === 'OUTPUT';

  const faceHtml = FACE_ORDER.map((face) => {
    const val = faces[face] ?? 0;
    const isLit = val > 0;
    const ledCls = isLit ? (isOut ? 'lit-out' : 'lit-in') : '';
    const opacity = isLit ? (0.45 + (val / 15) * 0.55).toFixed(2) : '1';
    const selCls = selectedFace === face ? 'is-selected' : '';
    return `
      <div class="cube3d-face f-${face} ${selCls}" data-cube-face="${face}" title="${face.toUpperCase()}: ${val}">
        <div class="cube3d-led ${ledCls}" style="${isLit ? `opacity:${opacity}` : ''}">
          <span class="cube3d-face-tag">${face.toUpperCase()}</span>
          <span class="cube3d-face-val">${val}</span>
        </div>
      </div>`;
  }).join('');

  return `
    <div class="cube3d-stage ${tierClass}" id="cube3dStage">
      <div class="cube3d-toolbar">
        <span class="card-sub mono" style="font-size:11.5px;">3D INTERACTIVE BLOCK · ${tier}</span>
        <div class="seg-control" role="group" aria-label="Camera Presets">
          <button type="button" class="seg-btn" data-cube-preset="iso">等距</button>
          <button type="button" class="seg-btn" data-cube-preset="top">顶面</button>
          <button type="button" class="seg-btn" data-cube-preset="back">背面</button>
          <button type="button" class="seg-btn" data-cube-preset="bottom">底面</button>
          <button type="button" class="seg-btn ${orbit.autoOrbit ? 'active' : ''}" data-cube-preset="orbit" title="自动旋转">${ICONS.rotate}</button>
        </div>
      </div>

      <div class="cube3d-viewport" id="cube3dViewport">
        <div class="cube3d-object" id="cube3dObject" style="transform: rotateX(${orbit.rotX}deg) rotateY(${orbit.rotY}deg);">
          ${faceHtml}
        </div>
      </div>

      <div class="cube3d-footer">
        <span>拖拽任意角度旋转 · 按 1-6 选面 · Space 切换</span>
        <span class="mono" id="cubeSelectedReadout">选中面: ${selectedFace.toUpperCase()} (${faces[selectedFace] ?? 0}/15)</span>
      </div>
    </div>`;
}

/**
 * Surgically updates 3D cube face LEDs & values in-place at 60fps without rebuilding DOM or interrupting drag orbit.
 */
export function patchCube3DFaces(
  mode: BlockMode,
  faces: Record<FaceName, number>,
  selectedFace: FaceName
): void {
  const isOut = mode === 'OUTPUT';
  for (const face of FACE_ORDER) {
    const faceEl = document.querySelector<HTMLElement>(`[data-cube-face="${face}"]`);
    if (!faceEl) continue;
    const val = faces[face] ?? 0;
    const isLit = val > 0;
    faceEl.classList.toggle('is-selected', selectedFace === face);
    faceEl.title = `${face.toUpperCase()}: ${val}`;
    const led = faceEl.querySelector<HTMLElement>('.cube3d-led');
    if (led) {
      led.classList.toggle('lit-out', isLit && isOut);
      led.classList.toggle('lit-in', isLit && !isOut);
      led.style.opacity = isLit ? (0.45 + (val / 15) * 0.55).toFixed(2) : '1';
    }
    const valEl = faceEl.querySelector<HTMLElement>('.cube3d-face-val');
    if (valEl) valEl.textContent = String(val);
  }
  const readout = document.getElementById('cubeSelectedReadout');
  if (readout) {
    readout.textContent = `选中面: ${selectedFace.toUpperCase()} (${faces[selectedFace] ?? 0}/15)`;
  }
}

export function bindCube3D(
  orbit: CubeOrbitState,
  onSelectFace: (face: FaceName) => void
): () => void {
  const viewport = document.getElementById('cube3dViewport');
  const cube = document.getElementById('cube3dObject');
  if (!viewport || !cube) return () => {};

  let dragging = false;
  let moved = false;
  let startX = 0;
  let startY = 0;
  let baseRotX = orbit.rotX;
  let baseRotY = orbit.rotY;
  let rafId = 0;

  const applyTransform = () => {
    cube.style.transform = `rotateX(${orbit.rotX.toFixed(1)}deg) rotateY(${orbit.rotY.toFixed(1)}deg)`;
  };

  const loop = () => {
    if (orbit.autoOrbit && !dragging) {
      orbit.rotY = (orbit.rotY + 0.32) % 360;
      cube.classList.add('dragging');
      applyTransform();
    }
    rafId = window.requestAnimationFrame(loop);
  };
  if (orbit.autoOrbit) {
    rafId = window.requestAnimationFrame(loop);
  }

  const onDown = (e: PointerEvent) => {
    dragging = true;
    moved = false;
    startX = e.clientX;
    startY = e.clientY;
    baseRotX = orbit.rotX;
    baseRotY = orbit.rotY;
    cube.classList.add('dragging');
    viewport.setPointerCapture(e.pointerId);
  };

  const onMove = (e: PointerEvent) => {
    if (!dragging) return;
    const dx = e.clientX - startX;
    const dy = e.clientY - startY;
    if (Math.abs(dx) > 4 || Math.abs(dy) > 4) moved = true;
    orbit.rotY = baseRotY + dx * 0.55;
    orbit.rotX = Math.max(-85, Math.min(85, baseRotX - dy * 0.55));
    applyTransform();
  };

  const onUp = (e: PointerEvent) => {
    if (!dragging) return;
    dragging = false;
    cube.classList.remove('dragging');
    try {
      viewport.releasePointerCapture(e.pointerId);
    } catch {
      // ignore
    }
    if (!moved) {
      const target = document.elementFromPoint(e.clientX, e.clientY)?.closest<HTMLElement>('[data-cube-face]');
      if (target?.dataset.cubeFace) {
        onSelectFace(target.dataset.cubeFace as FaceName);
      }
    }
  };

  viewport.addEventListener('pointerdown', onDown);
  viewport.addEventListener('pointermove', onMove);
  viewport.addEventListener('pointerup', onUp);
  viewport.addEventListener('pointercancel', onUp);

  document.querySelectorAll<HTMLButtonElement>('[data-cube-preset]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const p = btn.dataset.cubePreset;
      cube.classList.remove('dragging');
      if (p === 'iso') {
        orbit.autoOrbit = false;
        orbit.rotX = -26;
        orbit.rotY = -36;
      } else if (p === 'top') {
        orbit.autoOrbit = false;
        orbit.rotX = -82;
        orbit.rotY = 0;
      } else if (p === 'bottom') {
        orbit.autoOrbit = false;
        orbit.rotX = 82;
        orbit.rotY = 0;
      } else if (p === 'back') {
        orbit.autoOrbit = false;
        orbit.rotX = -22;
        orbit.rotY = 148;
      } else if (p === 'orbit') {
        orbit.autoOrbit = !orbit.autoOrbit;
        btn.classList.toggle('active', orbit.autoOrbit);
        if (orbit.autoOrbit && !rafId) {
          rafId = window.requestAnimationFrame(loop);
        }
      }
      applyTransform();
    });
  });

  return () => {
    if (rafId) window.cancelAnimationFrame(rafId);
  };
}
