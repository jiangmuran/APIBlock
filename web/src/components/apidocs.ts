import { escapeHtml } from '../lib/dom';
import type { BlockInfo, FaceName, TierCapabilities } from '../types';

export type DocLang = 'curl' | 'js' | 'python' | 'sse' | 'llm';
export const DOC_LANGS: Array<[DocLang, string]> = [
  ['curl', 'cURL'],
  ['js', 'JavaScript'],
  ['python', 'Python'],
  ['sse', 'SSE'],
  ['llm', 'LLM 工具'],
];

/** Runnable snippets with the real URL, key and selected face filled in, limited to what this tier can do. */
export function buildSnippet(block: BlockInfo, token: string, face: FaceName, lang: DocLang): string {
  const base = `${location.origin}/api/v1/blocks/${block.id}`;
  const isOut = block.mode === 'OUTPUT';
  const caps = block.capabilities;
  const pulse = caps?.pulse !== false;
  const auth = `-H "Authorization: Bearer ${token}"`;
  const json = `-H "Content-Type: application/json"`;

  switch (lang) {
    case 'curl': {
      const parts = [`# 读取状态、耐久与 6 面强度\ncurl ${auth} \\\n  "${base}"`];
      if (isOut) {
        parts.push(`# 设置 ${face} 面${caps?.analogSignal === false ? '开关' : '强度 (0-15)'}\ncurl -X POST ${auth} \\\n  ${json} \\\n  -d '${caps?.analogSignal === false ? '{"on": true}' : '{"power": 12}'}' \\\n  "${base}/faces/${face}"`);
        if (pulse) parts.push(`# 500 毫秒脉冲，到时自动归零\ncurl -X POST ${auth} \\\n  ${json} \\\n  -d '{"power": 15, "durationMs": 500}' \\\n  "${base}/faces/${face}"`);
        if (caps?.batchFaces !== false) parts.push(`# 一次设置多个面，全部生效或全部不生效\ncurl -X POST ${auth} \\\n  ${json} \\\n  -d '{"faces": {"north": 15, "east": 8, "up": 0}}' \\\n  "${base}/faces"`);
      } else {
        parts.push(`# 只读 ${face} 面\ncurl ${auth} \\\n  "${base}/faces/${face}"`);
        parts.push(`# 只返回数字，适合 ESP32 / Home Assistant / Shell\ncurl "${base}/faces/${face}?format=raw&token=${token}"`);
      }
      return parts.join('\n\n');
    }
    case 'js':
      return isOut
        ? `const res = await fetch("${base}/faces/${face}", {
  method: "POST",
  headers: {
    "Authorization": "Bearer ${token}",
    "Content-Type": "application/json",
  },
  body: JSON.stringify({ power: 15 }),
});
const block = await res.json();
if (!res.ok) throw new Error(block.error);
console.log(block.faces);`
        : `const res = await fetch("${base}", {
  headers: { "Authorization": "Bearer ${token}" },
});
const block = await res.json();
if (!res.ok) throw new Error(block.error);
console.log(block.faces.${face});`;
    case 'python':
      return isOut
        ? `import requests

r = requests.post(
    "${base}/faces/${face}",
    headers={"Authorization": "Bearer ${token}"},
    json={"power": 15${pulse ? ', "durationMs": 800' : ''}},
    timeout=5,
)
r.raise_for_status()
print(r.json()["faces"])`
        : `import requests

r = requests.get(
    "${base}",
    headers={"Authorization": "Bearer ${token}"},
    timeout=5,
)
r.raise_for_status()
print(r.json()["faces"]["${face}"])`;
    case 'sse':
      return `// 红石变化与活塞位移实时推送，断线由浏览器自动重连
const stream = new EventSource(
  "${base}/stream?token=${token}"
);

stream.addEventListener("state", (event) => {
  const block = JSON.parse(event.data);
  console.log(block.faces, block.x, block.y, block.z);
});

// 方块被拆除，或密钥被重置
stream.addEventListener("deleted", () => stream.close());
stream.addEventListener("revoked", () => stream.close());`;
    case 'llm':
      return `// 把方块包装成智能体的「看」${isOut ? '和「动手」' : ''}
const headers = {
  "Authorization": "Bearer ${token}",
  "Content-Type": "application/json",
};

// 光照、天气、邻接方块与容器、附近实体
const sensors = await fetch("${base}/sensors", { headers })
  .then((r) => r.json());

// ${face} 面视野的 SVG 图像，可直接交给多模态模型
const view = "${base}/snapshot?face=${face}&format=svg&token=${token}";${
        isOut
          ? `

await fetch("${base}/faces/${face}", {
  method: "POST",
  headers,
  body: JSON.stringify({ power: 15${pulse ? ', durationMs: 1000' : ''} }),
});`
          : ''
      }`;
  }
}

type Gate = [keyof TierCapabilities, string];
interface Endpoint {
  verb: 'GET' | 'POST' | 'PATCH';
  path: string;
  about: string;
  gate?: Gate;
  output?: true;
}

const ENDPOINTS: Endpoint[] = [
  { verb: 'GET', path: '', about: '方块信息、等级能力、耐久与 6 面强度' },
  { verb: 'PATCH', path: '', about: '重命名：{"label": "…"}' },
  { verb: 'GET', path: '/faces/{face}', about: '单面强度；?format=raw 只返回数字' },
  { verb: 'POST', path: '/faces/{face}', about: '设置单面：power 0-15 或 on，可带 durationMs 脉冲', output: true },
  { verb: 'POST', path: '/faces', about: '批量设置多面，全部生效或全部不生效', output: true, gate: ['batchFaces', '铁制'] },
  { verb: 'GET', path: '/stream', about: 'SSE 实时事件流' },
  { verb: 'GET', path: '/sensors', about: '光照、天气；铁制起含邻接方块，钻石起含雷达', gate: ['basicSensors', '石制'] },
  { verb: 'GET', path: '/scan?radius=2', about: '周边三维扫描，深埋矿物脱敏', gate: ['localScan', '钻石'] },
  { verb: 'GET', path: '/snapshot?face=north', about: '体素相机；&format=svg 直接返回图像', gate: ['voxelCamera', '钻石'] },
  { verb: 'POST', path: '/chunk', about: '临时加载所在区块：{"keepLoadedSeconds": 30}', gate: ['chunkLeaseMaxSec', '钻石'] },
];

export function renderEndpoints(block: BlockInfo): string {
  return ENDPOINTS.filter((e) => !e.output || block.mode === 'OUTPUT')
    .map((e) => {
      const locked = e.gate && block.capabilities && !block.capabilities[e.gate[0]];
      return `<li class="${locked ? 'locked' : ''}">
        <span class="verb">${e.verb}</span>
        <code>${escapeHtml(e.path || '/')}</code>
        <span class="about">${escapeHtml(e.about)}</span>
        ${locked ? `<span class="tag">${e.gate![1]}解锁</span>` : ''}
      </li>`;
    })
    .join('');
}
