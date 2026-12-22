import { ICONS } from './icons';

export type ThemePreference = 'light' | 'dark' | 'auto';

const STORAGE_KEY = 'apiblock_theme';

export function getThemePreference(): ThemePreference {
  try {
    const v = localStorage.getItem(STORAGE_KEY);
    if (v === 'light' || v === 'dark' || v === 'auto') return v;
  } catch {
    // ignore
  }
  return 'auto';
}

export function resolveTheme(pref: ThemePreference): 'light' | 'dark' {
  if (pref === 'light' || pref === 'dark') return pref;
  return window.matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark';
}

export function applyTheme(pref: ThemePreference): void {
  try {
    localStorage.setItem(STORAGE_KEY, pref);
  } catch {
    // ignore
  }
  const resolved = resolveTheme(pref);
  document.documentElement.setAttribute('data-theme', resolved);
}

export function initThemeWatcher(): void {
  applyTheme(getThemePreference());
  const mq = window.matchMedia('(prefers-color-scheme: light)');
  mq.addEventListener('change', () => {
    if (getThemePreference() === 'auto') {
      applyTheme('auto');
    }
  });
}

export function renderThemeSwitcher(): string {
  const pref = getThemePreference();
  return `
    <div class="seg-control theme-switcher" role="group" aria-label="Appearance">
      <button type="button" class="seg-btn ${pref === 'light' ? 'active' : ''}" data-set-theme="light" title="浅色模式">${ICONS.sun}</button>
      <button type="button" class="seg-btn ${pref === 'auto' ? 'active' : ''}" data-set-theme="auto" title="跟随系统">${ICONS.monitor}</button>
      <button type="button" class="seg-btn ${pref === 'dark' ? 'active' : ''}" data-set-theme="dark" title="深色模式">${ICONS.moon}</button>
    </div>`;
}

export function bindThemeSwitcher(root: HTMLElement, onChanged?: () => void): void {
  root.querySelectorAll<HTMLButtonElement>('[data-set-theme]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const pref = btn.dataset.setTheme as ThemePreference;
      applyTheme(pref);
      root.querySelectorAll<HTMLButtonElement>('[data-set-theme]').forEach((b) => {
        b.classList.toggle('active', b.dataset.setTheme === pref);
      });
      onChanged?.();
    });
  });
}
