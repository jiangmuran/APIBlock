import { FACES, type BlockInfo, type FaceName } from '../types';
import { blockTexture } from './textures';

type View = Record<FaceName, number>;

/** Camera angles that bring a face to the front while two neighbors stay visible. */
const FACING: Record<FaceName, { x?: number; y?: number }> = {
  south: { x: -24, y: -32 },
  east: { x: -24, y: -58 },
  north: { x: -24, y: 148 },
  west: { x: -24, y: 58 },
  up: { x: -56 },
  down: { x: 56 },
};

/** Interactive block that mirrors the in-game look: base texture, trim bands, one emitter per face. */
export class Cube {
  private readonly object: HTMLElement;
  private rotX = -24;
  private rotY = 148;

  constructor(host: HTMLElement, private readonly onPick?: (face: FaceName) => void) {
    host.innerHTML = `<div class="cube-scene"><div class="cube">${FACES.map(
      (f) => `<div class="cube-face f-${f}" data-face="${f}"><i class="emitter"><b></b></i><span>${f}</span></div>`
    ).join('')}</div></div>`;
    this.object = host.querySelector('.cube')!;
    this.applyRotation();
    this.bindDrag(host.querySelector<HTMLElement>('.cube-scene')!);
  }

  update(block: Pick<BlockInfo, 'mode' | 'tier' | 'enabled' | 'depleted'>, faces: View, selected: FaceName | null): void {
    const tier = block.tier ?? 'IRON';
    this.object.dataset.tier = tier.toLowerCase();
    this.object.dataset.mode = block.mode.toLowerCase();
    this.object.classList.toggle('dead', !block.enabled || !!block.depleted);
    this.object.style.setProperty('--texture', `url(${blockTexture(tier, block.mode)})`);
    for (const face of FACES) {
      const el = this.object.querySelector<HTMLElement>(`[data-face="${face}"]`)!;
      const power = faces[face];
      el.classList.toggle('selected', face === selected);
      el.classList.toggle('lit', power > 0);
      el.style.setProperty('--p', String(power / 15));
      el.querySelector('b')!.textContent = String(power);
    }
  }

  /** Turns the requested face toward the viewer along the shorter way round. */
  reveal(face: FaceName): void {
    const { x, y } = FACING[face];
    if (x !== undefined) this.rotX = x;
    if (y !== undefined) this.rotY += ((((y - this.rotY) % 360) + 540) % 360) - 180;
    this.applyRotation();
  }

  /** Slow idle rotation, used where the cube is decoration. */
  spin(): void {
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;
    this.object.classList.add('dragging');
    const step = () => {
      if (!this.object.isConnected) return;
      this.rotY += 0.18;
      this.applyRotation();
      requestAnimationFrame(step);
    };
    requestAnimationFrame(step);
  }

  private applyRotation(): void {
    this.object.style.transform = `rotateX(${this.rotX}deg) rotateY(${this.rotY}deg)`;
    // Keeps the lettering on the top and bottom faces upright for the viewer
    this.object.style.setProperty('--turn', `${Math.round(this.rotY / 90) * 90}deg`);
  }

  private bindDrag(scene: HTMLElement): void {
    let start: { x: number; y: number; rotX: number; rotY: number } | null = null;
    let moved = false;

    scene.addEventListener('pointerdown', (e) => {
      start = { x: e.clientX, y: e.clientY, rotX: this.rotX, rotY: this.rotY };
      moved = false;
    });
    scene.addEventListener('pointermove', (e) => {
      if (!start) return;
      const dx = e.clientX - start.x;
      const dy = e.clientY - start.y;
      if (!moved && Math.hypot(dx, dy) < 5) return;
      if (!moved) {
        moved = true;
        scene.setPointerCapture(e.pointerId);
        this.object.classList.add('dragging');
      }
      this.rotY = start.rotY + dx * 0.55;
      this.rotX = Math.max(-88, Math.min(88, start.rotX - dy * 0.55));
      this.applyRotation();
    });
    const end = (e: PointerEvent) => {
      if (!start) return;
      start = null;
      this.object.classList.remove('dragging');
      if (moved || e.type !== 'pointerup') return;
      const face = document.elementFromPoint(e.clientX, e.clientY)?.closest<HTMLElement>('[data-face]')?.dataset.face;
      if (face) this.onPick?.(face as FaceName);
    };
    scene.addEventListener('pointerup', end);
    scene.addEventListener('pointercancel', end);
  }
}
