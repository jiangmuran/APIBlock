import './styles.css';
import { initTheme } from './theme';
import { mountAdmin } from './views/admin';
import { mountLanding } from './views/landing';
import { mountWorkspace } from './views/workspace';

initTheme();

const root = document.getElementById('app')!;
const url = new URL(location.href);
const path = url.pathname.replace(/\/+$/, '') || '/';
const token = url.searchParams.get('token') ?? '';
const blockPath = path.match(/^\/b\/([^/]+)$/);

if (path === '/demo' || url.searchParams.get('demo') === '1') {
  void mountWorkspace(root, { id: 'out_demo9f4a', token: 'demo_token', demo: true });
} else if (blockPath) {
  void mountWorkspace(root, { id: decodeURIComponent(blockPath[1]), token, demo: false });
} else if (path === '/admin') {
  void mountAdmin(root, token);
} else {
  mountLanding(root);
}
