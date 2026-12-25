import { ICONS } from './icons';

type ThemePreference = 'light' | 'dark' | 'auto';

const STORAGE_KEY = 'apiblock_theme';
const systemLight = window.matchMedia('(prefers-color-scheme: light)');

function preference(): ThemePreference {
  try {
    const v = localStorage.getItem(STORAGE_KEY);
    if (v === 'light' || v === 'dark') return v;
  } catch {
    // storage may be blocked
  }
  return 'auto';
}

function apply(): void {
  const pref = preference();
  document.documentElement.dataset.theme = pref === 'auto' ? (systemLight.matches ? 'light' : 'dark') : pref;
  document.querySelectorAll<HTMLElement>('[data-theme-option]').forEach((b) => {
    b.setAttribute('aria-pressed', String(b.dataset.themeOption === pref));
  });
}

/** Handles every theme switcher on the page, including ones rendered later. */
export function initTheme(): void {
  apply();
  systemLight.addEventListener('change', apply);
  document.addEventListener('click', (e) => {
    const option = (e.target as Element).closest<HTMLElement>('[data-theme-option]')?.dataset.themeOption;
    if (!option) return;
    try {
      localStorage.setItem(STORAGE_KEY, option);
    } catch {
      // storage may be blocked
    }
    apply();
  });
}

export function themeSwitcher(): string {
  const pref = preference();
  const option = (value: ThemePreference, label: string, icon: string) =>
    `<button type="button" data-theme-option="${value}" aria-pressed="${pref === value}" aria-label="${label}" title="${label}">${icon}</button>`;
  return `<div class="segmented icons" role="group" aria-label="外观">
    ${option('light', '浅色', ICONS.sun)}${option('auto', '跟随系统', ICONS.monitor)}${option('dark', '深色', ICONS.moon)}
  </div>`;
}
