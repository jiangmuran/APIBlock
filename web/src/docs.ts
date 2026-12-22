import type { BlockInfo, FaceName } from './types';

export type DocLang = 'curl' | 'js' | 'python' | 'sse' | 'llm';

export function buildApiSnippets(
  block: BlockInfo,
  token: string,
  maskToken: boolean,
  activeFace: FaceName,
  lang: DocLang
): string {
  const origin = window.location.origin;
  const displayToken = maskToken ? 'YOUR_BLOCK_TOKEN' : token;
  const base = `${origin}/api/v1/blocks/${block.id}`;

  if (lang === 'curl') {
    if (block.mode === 'OUTPUT') {
      return `# 1. 读取当前方块状态、耐久与 6 个面红石强度
curl -H "Authorization: Bearer ${displayToken}" \\
  "${base}"

# 2. 控制指定面 (${activeFace}) 强度 (0-15) 或开关
curl -X POST -H "Authorization: Bearer ${displayToken}" \\
  -H "Content-Type: application/json" \\
  -d '{"power": 15}' \\
  "${base}/faces/${activeFace}"

# 3. 发送脉冲信号 (500ms 后自动关闭，石制及以上)
curl -X POST -H "Authorization: Bearer ${displayToken}" \\
  -H "Content-Type: application/json" \\
  -d '{"power": 15, "durationMs": 500}' \\
  "${base}/faces/${activeFace}"

# 4. 原子批量设置多个面 (铁制及以上)
curl -X POST -H "Authorization: Bearer ${displayToken}" \\
  -H "Content-Type: application/json" \\
  -d '{"faces": {"north": 15, "east": 8, "up": 0}}' \\
  "${base}/faces"`;
    }
    return `# 1. 读取 6 个面收到的红石强度与方块元数据
curl -H "Authorization: Bearer ${displayToken}" \\
  "${base}"

# 2. 读取单面 (${activeFace}) 详细数据
curl -H "Authorization: Bearer ${displayToken}" \\
  "${base}/faces/${activeFace}"

# 3. 纯数字格式 (适合 ESP32 / Home Assistant / Shell)
curl "${base}/faces/${activeFace}?format=raw&token=${displayToken}"`;
  }

  if (lang === 'js') {
    if (block.mode === 'OUTPUT') {
      return `const API = "${base}";
const TOKEN = "${displayToken}";

const res = await fetch(\`\${API}/faces/${activeFace}\`, {
  method: "POST",
  headers: {
    "Authorization": \`Bearer \${TOKEN}\`,
    "Content-Type": "application/json",
  },
  body: JSON.stringify({ power: 12 }),
});
const state = await res.json();
console.log("Updated faces:", state.faces);`;
    }
    return `const API = "${base}";
const TOKEN = "${displayToken}";

const res = await fetch(API, {
  headers: { "Authorization": \`Bearer \${TOKEN}\` },
});
const data = await res.json();
console.log("6 faces:", data.faces);`;
  }

  if (lang === 'python') {
    if (block.mode === 'OUTPUT') {
      return `import requests

API = "${base}"
HEADERS = {"Authorization": "Bearer ${displayToken}"}

r = requests.post(
    f"{API}/faces/${activeFace}",
    headers=HEADERS,
    json={"power": 15, "durationMs": 800},
    timeout=5,
)
print(r.status_code, r.json()["faces"])`;
    }
    return `import requests

API = "${base}"
HEADERS = {"Authorization": "Bearer ${displayToken}"}

r = requests.get(API, headers=HEADERS, timeout=5)
faces = r.json()["faces"]
print(f"North={faces['north']}, Up={faces['up']}")`;
  }

  if (lang === 'llm') {
    return `// 将 APIBlock 封装为 LLM / AI Agent 的感知与控制工具
const sensors = await fetch("${base}/sensors", {
  headers: { Authorization: "Bearer ${displayToken}" }
}).then(r => r.json());

// 直接获取防透视体素射线 SVG 画面供多模态模型视觉理解
const snapshotSvgUrl = "${base}/snapshot?face=${activeFace}&format=svg&token=${displayToken}";

// 由大模型决策触发红石输出
await fetch("${base}/faces/${activeFace}", {
  method: "POST",
  headers: { Authorization: "Bearer ${displayToken}", "Content-Type": "application/json" },
  body: JSON.stringify({ power: 15, durationMs: 1000 })
});`;
  }

  return `// 订阅 Server-Sent Events 实时推送流
const stream = new EventSource(
  "${base}/stream?token=${displayToken}"
);

stream.addEventListener("state", (event) => {
  const block = JSON.parse(event.data);
  console.log("State update:", block.faces, block.x, block.y, block.z);
});`;
}

export function renderEndpointCatalog(block: BlockInfo): string {
  const rows =
    block.mode === 'OUTPUT'
      ? [
          { m: 'GET', p: `/api/v1/blocks/${block.id}`, d: '获取方块元数据、等级能力、耐久与 6 面实时强度' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/faces/{face}`, d: '查询单面强度，附加 ?format=raw 返回纯数字' },
          { m: 'POST', p: `/api/v1/blocks/${block.id}/faces/{face}`, d: '控制单面开关/强度/脉冲：{"power":0-15, "on":bool, "durationMs":ms}' },
          { m: 'POST', p: `/api/v1/blocks/${block.id}/faces`, d: '原子批量更新多面（铁制+）：{"faces":{"north":15,"up":4}}' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/sensors`, d: '环境传感（石制+）：光照/天气、邻接箱子（铁制+）、实体雷达（钻石+）' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/scan?radius=2`, d: '有限半径防矿透 3D 扫描（钻石+）' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/snapshot?face=north`, d: '防透视体素射线快照（钻石+），加 &format=svg 输出图像' },
          { m: 'POST', p: `/api/v1/blocks/${block.id}/chunk`, d: '按需临时强加载区块（钻石+）：{"keepLoadedSeconds":30}' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/stream`, d: 'SSE 实时事件流，红石与活塞位移毫秒级推送' },
        ]
      : [
          { m: 'GET', p: `/api/v1/blocks/${block.id}`, d: '读取方块信息、耐久与 6 面收到的红石强度 (0-15)' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/faces/{face}`, d: '读取单面强度，附加 ?format=raw 返回纯文本数字' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/sensors`, d: '环境传感（石制+）、邻接容器（铁制+）、实体雷达（钻石+）' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/scan?radius=2`, d: '有限半径防矿透 3D 方块扫描（钻石+）' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/snapshot?face=north`, d: '体素射线抓拍（钻石+），加 &format=svg 直接输出图像' },
          { m: 'POST', p: `/api/v1/blocks/${block.id}/chunk`, d: '临时唤醒并保持区块加载（钻石+）：{"keepLoadedSeconds":30}' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/stream`, d: 'SSE 实时事件流，输入信号变化时自动推送' },
        ];

  return `
    <div class="endpoint-catalog">
      ${rows
        .map(
          (r) => `
        <div class="ep-item">
          <span class="ep-verb ${r.m.toLowerCase()}">${r.m}</span>
          <code class="ep-path">${escapeHtml(r.p)}</code>
          <span class="ep-desc">${escapeHtml(r.d)}</span>
        </div>`
        )
        .join('')}
    </div>`;
}

export function escapeHtml(str: string): string {
  return str
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}
