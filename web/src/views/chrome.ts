import { ICONS } from '../icons';
import { escapeHtml } from '../lib/dom';
import type { LiveStatus } from '../lib/live';
import { themeSwitcher } from '../theme';

export const HOME_LINK = `<a class="home" href="/" aria-label="APIBlock 首页">${ICONS.cube}</a>`;

/** Full-page notice: loading, invalid link, block gone. */
export function renderNotice(root: HTMLElement, title: string, detail: string, showHome = true): void {
  document.title = `${title} · APIBlock`;
  root.innerHTML = `
    <header class="topbar">${HOME_LINK}<div class="topbar-title"><strong>APIBlock</strong></div><div class="topbar-tools">${themeSwitcher()}</div></header>
    <main class="notice">
      <h1>${escapeHtml(title)}</h1>
      <p>${escapeHtml(detail)}</p>
      ${showHome ? '<a class="btn solid" href="/">返回首页</a>' : ''}
    </main>`;
}

const STATUS_TEXT: Record<LiveStatus, string> = { connecting: '连接中', live: '实时', retrying: '重连中' };

export function liveBadge(status: LiveStatus): string {
  return `<span class="live ${status}">${STATUS_TEXT[status]}</span>`;
}

/** 20-cell TPS gauge: one cell per tick per second. */
export function tpsLevel(tps: number): 'ok' | 'warn' | 'bad' {
  return tps >= 19 ? 'ok' : tps >= 16.5 ? 'warn' : 'bad';
}

export function durability(b: { durability?: number; maxDurability?: number; infiniteDurability?: boolean }): {
  percent: number;
  level: 'ok' | 'warn' | 'bad';
  text: string;
} {
  if (b.infiniteDurability) return { percent: 100, level: 'ok', text: '无限' };
  const max = Math.max(1, b.maxDurability ?? 1);
  const left = Math.max(0, b.durability ?? 0);
  // Never round a nearly empty block to 0% or a worn one to 100%
  const exact = (left / max) * 100;
  const percent = left === 0 ? 0 : Math.max(1, Math.floor(exact));
  return { percent, level: percent > 50 ? 'ok' : percent > 20 ? 'warn' : 'bad', text: `${left.toLocaleString()} / ${max.toLocaleString()}` };
}
