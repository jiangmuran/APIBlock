import { fetchHealth } from '../api';
import { Cube } from '../components/cube';
import { byId, setHtml } from '../lib/dom';
import { themeSwitcher } from '../theme';
import { HOME_LINK } from './chrome';

export function mountLanding(root: HTMLElement): void {
  document.title = 'APIBlock';
  root.innerHTML = `
    <header class="topbar">${HOME_LINK}<div class="topbar-title"><strong>APIBlock</strong><span id="health">正在检测服务</span></div>
      <div class="topbar-tools">${themeSwitcher()}</div></header>
    <main class="landing">
      <div class="landing-copy">
        <h1>一个方块，六个面，<br />一条 API 链接。</h1>
        <p>在游戏里放下 APIBlock，点击聊天栏里的链接，就能从浏览器或代码读写它每一面的红石信号。</p>
        <form id="openForm" novalidate>
          <label class="field"><span>已有链接？粘贴到这里</span>
            <input id="link" class="input mono" autocomplete="off" spellcheck="false" placeholder="https://…/b/out_…?token=…" aria-describedby="linkError" /></label>
          <p id="linkError" class="field-error" role="alert"></p>
          <div class="row"><button class="btn solid">打开控制台</button><a class="btn" href="/?demo=1">看看演示方块</a></div>
        </form>
      </div>
      <div id="landingCube" class="landing-cube" aria-hidden="true"></div>
    </main>`;

  const cube = new Cube(byId('landingCube'));
  cube.update({ mode: 'OUTPUT', tier: 'DIAMOND', enabled: true }, { up: 15, north: 12, east: 8, south: 4, west: 15, down: 2 }, null);
  cube.spin();

  byId('openForm').addEventListener('submit', (e) => {
    e.preventDefault();
    const target = parseLink(byId<HTMLInputElement>('link').value.trim());
    if (target) location.href = target;
    else byId('linkError').textContent = '这不是方块链接或管理员链接。链接里应包含 /b/… 或 /admin，以及 token。';
  });

  void fetchHealth().then((res) => {
    const d = res.data as Record<string, unknown>;
    const tunnelDown = d.mcConnected === false;
    setHtml(
      byId('health'),
      !res.ok ? '未连接到服务器，仍可查看演示' : tunnelDown ? '边缘节点在线，等待 Minecraft 服务器接入' : `已连接 · MC ${String(d.mcVersion).replace(/[^\w.]/g, '')} · TPS ${Number(d.tps).toFixed(1)}`
    );
  });
}

function parseLink(raw: string): string | null {
  try {
    const url = new URL(raw, location.origin);
    const known = /^\/(b\/[^/]+|admin)\/?$/.test(url.pathname) && url.searchParams.has('token');
    return known && /^https?:$/.test(url.protocol) ? url.href : null;
  } catch {
    return null;
  }
}
