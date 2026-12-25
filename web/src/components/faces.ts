import { ICONS } from '../icons';
import { FACE_META, FACES, type BlockInfo, type FaceName } from '../types';

interface FaceRowHandlers {
  onSelect: (face: FaceName) => void;
  /** Fires continuously while dragging. */
  onPower: (face: FaceName, power: number) => void;
}

/** Fifteen cells, one per redstone signal level. The same scale is used across the whole UI. */
export function signalCells(): string {
  return `<span class="cells" aria-hidden="true">${'<i></i>'.repeat(15)}</span>`;
}

/** The six-row signal deck. Rows are created once and only ever patched, so dragging is never interrupted. */
export class FaceDeck {
  constructor(private readonly host: HTMLElement, block: BlockInfo, handlers: FaceRowHandlers) {
    const isOut = block.mode === 'OUTPUT';
    const analog = block.capabilities?.analogSignal !== false;
    const pulse = block.capabilities?.pulse !== false;

    host.innerHTML = FACES.map((face, i) => {
      const { label, zh, axis } = FACE_META[face];
      const name = `${label} ${zh}`;
      const fader = isOut
        ? `<div class="fader" data-fader="${face}">
             <input type="range" min="0" max="15" step="${analog ? 1 : 15}" aria-label="${name} 信号强度" />${signalCells()}
           </div>`
        : `<div class="fader" role="meter" aria-label="${name} 信号强度" aria-valuemin="0" aria-valuemax="15">${signalCells()}</div>`;
      return `
        <div class="face-row" data-row="${face}">
          <button type="button" class="face-name" data-act="select" data-arg="${face}" title="选中此面（快捷键 ${i + 1}）">
            <strong>${label}</strong><span>${zh}</span><small>${axis}</small>
          </button>
          ${fader}
          <output class="face-value">0</output>
          ${
            isOut
              ? `<div class="face-tools">
                   ${pulse ? `<button type="button" class="icon-btn" data-act="pulse" data-arg="${face}" aria-label="${name} 发送 500 毫秒脉冲" title="500 ms 脉冲">${ICONS.pulse}</button>` : ''}
                   <button type="button" class="switch" role="switch" data-act="toggle" data-arg="${face}" aria-label="${name} 开关"></button>
                 </div>`
              : ''
          }
        </div>`;
    }).join('');

    host.querySelectorAll<HTMLElement>('[data-fader]').forEach((fader) => {
      const face = fader.dataset.fader as FaceName;
      const input = fader.querySelector('input')!;
      let dragging = false;

      const report = (e: PointerEvent) => {
        const box = fader.getBoundingClientRect();
        const level = Math.max(0, Math.min(15, Math.ceil(((e.clientX - box.left) / box.width) * 15)));
        const next = analog ? level : level > 7 ? 15 : 0;
        if (next !== Number(input.value)) {
          input.value = String(next);
          handlers.onPower(face, next);
        }
      };
      fader.addEventListener('pointerdown', (e) => {
        if (e.button !== 0) return;
        dragging = true;
        fader.setPointerCapture(e.pointerId);
        handlers.onSelect(face);
        input.focus({ preventScroll: true });
        report(e);
        e.preventDefault();
      });
      fader.addEventListener('pointermove', (e) => dragging && report(e));
      fader.addEventListener('pointerup', () => (dragging = false));
      fader.addEventListener('pointercancel', () => (dragging = false));
      input.addEventListener('input', () => {
        handlers.onSelect(face);
        handlers.onPower(face, Number(input.value));
      });
    });
  }

  update(faces: Record<FaceName, number>, selected: FaceName, writable: boolean): void {
    for (const face of FACES) {
      const row = this.host.querySelector<HTMLElement>(`[data-row="${face}"]`)!;
      const power = faces[face];
      row.classList.toggle('selected', face === selected);
      row.classList.toggle('on', power > 0);
      row.querySelector('.face-value')!.textContent = String(power);
      row.querySelectorAll('.cells i').forEach((cell, i) => cell.classList.toggle('lit', i < power));
      row.querySelector('[role="meter"]')?.setAttribute('aria-valuenow', String(power));
      row.querySelector('.switch')?.setAttribute('aria-checked', String(power > 0));
      const input = row.querySelector('input');
      if (input) input.value = String(power);
      row.querySelector('[data-fader]')?.classList.toggle('locked', !writable);
      row.querySelectorAll<HTMLButtonElement | HTMLInputElement>('.face-tools button, input').forEach((c) => (c.disabled = !writable));
    }
  }
}
