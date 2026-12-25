import { FACE_META, FACES, type FaceName } from '../types';

const WINDOW_MS = 60_000;
const W = 600;
const LANE = 26;

interface Sample {
  at: number;
  faces: Record<FaceName, number>;
}

/** Logic-analyzer view: one step trace per face over the last minute. */
export class Timeline {
  private samples: Sample[] = [];

  record(faces: Record<FaceName, number>, at = Date.now()): void {
    const last = this.samples[this.samples.length - 1];
    if (last && FACES.every((f) => last.faces[f] === faces[f])) return;
    this.samples.push({ at, faces: { ...faces } });
    // Keep one sample older than the window: it is the level the visible trace starts from
    while (this.samples.length > 2 && this.samples[1].at < Date.now() - WINDOW_MS) this.samples.shift();
    if (this.samples.length > 600) this.samples.shift();
  }

  render(selected: FaceName): string {
    const now = Date.now();
    const x = (t: number) => Math.max(0, ((t - (now - WINDOW_MS)) / WINDOW_MS) * W);
    const y = (p: number) => LANE - 4 - (p / 15) * (LANE - 8);
    const lanes = FACES.map((face) => {
      let path = '';
      let peak = 0;
      this.samples.forEach((s, i) => {
        const level = s.faces[face];
        const end = this.samples[i + 1]?.at ?? now;
        if (end < now - WINDOW_MS) return;
        if (level > peak) peak = level;
        path += `${path ? 'V' : `M${x(s.at).toFixed(1)} `}${y(level).toFixed(1)}H${x(end).toFixed(1)}`;
      });
      return `<div class="lane ${face === selected ? 'selected' : ''} ${peak ? '' : 'flat'}">
        <span>${FACE_META[face].label}</span>
        <svg viewBox="0 0 ${W} ${LANE}" preserveAspectRatio="none" aria-hidden="true"><path d="${path}" vector-effect="non-scaling-stroke"/></svg>
        <small title="这一分钟内的峰值">${peak}</small>
      </div>`;
    }).join('');
    return `${lanes}<div class="lane-axis"><span>60 秒前</span><span>现在</span></div>`;
  }
}
