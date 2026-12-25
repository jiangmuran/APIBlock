export function escapeHtml(value: unknown): string {
  return String(value)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

export function byId<T extends HTMLElement = HTMLElement>(id: string): T {
  const el = document.getElementById(id);
  if (!el) throw new Error(`Missing #${id}`);
  return el as T;
}

const lastHtml = new WeakMap<Element, string>();

/**
 * Renders a region only when its markup changed, and keeps keyboard focus on the same control.
 * Regions that did not change keep their DOM: scroll position, selection and animations survive.
 */
export function setHtml(el: Element, html: string): boolean {
  if (lastHtml.get(el) === html) return false;
  const focused = document.activeElement as HTMLElement | null;
  const focusKey = focused && el.contains(focused) ? focused.dataset.act : undefined;
  const focusArg = focused?.dataset.arg;
  el.innerHTML = html;
  lastHtml.set(el, html);
  if (focusKey) {
    [...el.querySelectorAll<HTMLElement>('[data-act]')]
      .find((b) => b.dataset.act === focusKey && b.dataset.arg === focusArg)
      ?.focus({ preventScroll: true });
  }
  return true;
}

export type Actions = Record<string, (arg: string, el: HTMLElement) => void>;

/** One delegated listener per view: `data-act="name" data-arg="..."` calls `actions.name(arg)`. */
export function delegate(root: HTMLElement, actions: Actions): void {
  root.addEventListener('click', (e) => {
    const el = (e.target as Element).closest<HTMLElement>('[data-act]');
    if (el && root.contains(el) && !(el as HTMLButtonElement).disabled) {
      actions[el.dataset.act!]?.(el.dataset.arg ?? '', el);
    }
  });
}

/** Collapses any number of repaint requests within a frame into one. */
export function frameBatched(paint: () => void): () => void {
  let queued = false;
  return () => {
    if (queued) return;
    queued = true;
    requestAnimationFrame(() => {
      queued = false;
      paint();
    });
  };
}

let toastTimer = 0;
export function toast(message: string, kind: 'info' | 'error' = 'info'): void {
  let el = document.querySelector<HTMLElement>('.toast');
  if (!el) {
    el = document.createElement('div');
    el.setAttribute('role', 'status');
    document.body.append(el);
  }
  el.className = `toast ${kind}`;
  el.textContent = message;
  void el.offsetWidth; // restart the entrance transition
  el.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = window.setTimeout(() => el.classList.remove('show'), kind === 'error' ? 5000 : 2400);
}

/**
 * navigator.clipboard only exists on HTTPS and localhost, but direct mode is normally plain
 * http://server-ip:8765, so the legacy path is the common one here.
 */
export async function copyText(text: string, done: string): Promise<void> {
  try {
    if (!navigator.clipboard) throw new Error('insecure context');
    await navigator.clipboard.writeText(text);
  } catch {
    const area = document.createElement('textarea');
    area.value = text;
    area.style.cssText = 'position:fixed;opacity:0';
    document.body.append(area);
    area.select();
    const ok = document.execCommand('copy');
    area.remove();
    if (!ok) {
      toast('浏览器拒绝了复制，请手动选择文本复制', 'error');
      return;
    }
  }
  toast(done);
}

interface DialogOptions {
  title: string;
  body: string;
  confirm: string;
  danger?: boolean;
  input?: { label: string; value: string; maxLength: number };
}

/** Resolves to null when dismissed, otherwise to the input value ('' without an input). */
export function openDialog(o: DialogOptions): Promise<string | null> {
  const dialog = document.createElement('dialog');
  dialog.className = 'dialog';
  dialog.innerHTML = `
    <form method="dialog">
      <h2>${escapeHtml(o.title)}</h2>
      ${o.body ? `<p>${escapeHtml(o.body)}</p>` : ''}
      ${o.input ? `<label class="field"><span>${escapeHtml(o.input.label)}</span>
        <input class="input" name="value" maxlength="${o.input.maxLength}" value="${escapeHtml(o.input.value)}" autocomplete="off" /></label>` : ''}
      <div class="dialog-actions">
        <button class="btn" type="button" data-cancel>取消</button>
        <button class="btn ${o.danger ? 'danger' : 'solid'}" value="ok">${escapeHtml(o.confirm)}</button>
      </div>
    </form>`;
  document.body.append(dialog);
  dialog.querySelector('[data-cancel]')!.addEventListener('click', () => dialog.close('cancel'));
  const input = dialog.querySelector<HTMLInputElement>('input');
  dialog.showModal();
  input?.select();
  return new Promise((resolve) => {
    dialog.addEventListener('close', () => {
      dialog.remove();
      resolve(dialog.returnValue === 'ok' ? (input?.value.trim() ?? '') : null);
    });
  });
}
