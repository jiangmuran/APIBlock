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
      return `# 1. 读取当前方块及 6 个面的信号状态
curl -H "Authorization: Bearer ${displayToken}" \\
  "${base}"

# 2. 控制指定面（${activeFace}）的红石强度 (0-15) 或开关
curl -X POST -H "Authorization: Bearer ${displayToken}" \\
  -H "Content-Type: application/json" \\
  -d '{"power": 15}' \\
  "${base}/faces/${activeFace}"

# 3. 发送脉冲信号（开启 800ms 后自动关闭）
curl -X POST -H "Authorization: Bearer ${displayToken}" \\
  -H "Content-Type: application/json" \\
  -d '{"power": 15, "durationMs": 800}' \\
  "${base}/faces/${activeFace}"

# 4. 一次性批量设置多个面
curl -X POST -H "Authorization: Bearer ${displayToken}" \\
  -H "Content-Type: application/json" \\
  -d '{"faces": {"north": 15, "east": 8, "up": 0}}' \\
  "${base}/faces"`;
    }
    return `# 1. 读取所有 6 个面收到的红石信号 (JSON)
curl -H "Authorization: Bearer ${displayToken}" \\
  "${base}"

# 2. 读取单个面 (${activeFace}) 详细状态
curl -H "Authorization: Bearer ${displayToken}" \\
  "${base}/faces/${activeFace}"

# 3. 纯数字格式（适合 ESP32 / Home Assistant / Shell 脚本）
curl "${base}/faces/${activeFace}?format=raw&token=${displayToken}"`;
  }

  if (lang === 'js') {
    if (block.mode === 'OUTPUT') {
      return `const API = "${base}";
const TOKEN = "${displayToken}";

// 设置 ${activeFace} 面的红石信号强度为 12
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

// 读取 Input 方块 6 个面的实时红石强度
const res = await fetch(API, {
  headers: { "Authorization": \`Bearer \${TOKEN}\` },
});
const data = await res.json();
console.log("6 faces:", data.faces); // { north, south, east, west, up, down }`;
  }

  if (lang === 'python') {
    if (block.mode === 'OUTPUT') {
      return `import requests

API = "${base}"
HEADERS = {"Authorization": "Bearer ${displayToken}"}

# 控制 ${activeFace} 面输出强度 15，持续 1000ms 脉冲
r = requests.post(
    f"{API}/faces/${activeFace}",
    headers=HEADERS,
    json={"power": 15, "durationMs": 1000},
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
    return `// 将 APIBlock 封装为 LLM / AI Agent 的“眼睛与手” (Tool / MCP 示例)
// 1) 看：读取环境传感器 (光照/天气/邻接箱子满载度/附近生物雷达)
const sensors = await fetch("${base}/sensors", {
  headers: { Authorization: "Bearer ${displayToken}" }
}).then(r => r.json());

// 2) 拍：获取低算力体素射线快照 (SVG 图像，可直接交给多模态大模型分析！)
const svgImageUrl = "${base}/snapshot?face=${activeFace}&format=svg&token=${displayToken}";

// 3) 控：由大模型决策触发红石机关 / 远程开关大型生电设施
await fetch("${base}/faces/${activeFace}", {
  method: "POST",
  headers: { Authorization: "Bearer ${displayToken}", "Content-Type": "application/json" },
  body: JSON.stringify({ power: 15, durationMs: 1200 })
});`;
  }

  return `// 实时监听方块信号变化 (Server-Sent Events)
const stream = new EventSource(
  "${base}/stream?token=${displayToken}"
);

stream.addEventListener("state", (event) => {
  const block = JSON.parse(event.data);
  console.log("实时红石变化:", block.faces);
});

stream.onerror = () => console.warn("Reconnecting SSE...");`;
}

export function renderEndpointCatalog(block: BlockInfo): string {
  const rows =
    block.mode === 'OUTPUT'
      ? [
          { m: 'GET', p: `/api/v1/blocks/${block.id}`, d: '获取方块元数据、区块加载状态及 6 个面当前强度' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/faces/{face}`, d: '查询单个面强度，附加 ?format=raw 返回纯数字 0-15' },
          { m: 'POST', p: `/api/v1/blocks/${block.id}/faces/{face}`, d: '控制单面开关/强度/脉冲：{"power":0-15, "on":bool, "durationMs":ms}' },
          { m: 'POST', p: `/api/v1/blocks/${block.id}/faces`, d: '原子批量更新多个面：{"faces":{"north":15,"up":4}}' },
          { m: 'PATCH', p: `/api/v1/blocks/${block.id}`, d: '修改方块显示名称：{"label":"大门红石控制器"}' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/sensors`, d: '读取坐标、光照、天气、6 面相邻方块与容器满载度、附近生物雷达' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/scan?radius=2`, d: '有限半径三维方块探测（默认屏蔽深埋矿物，防 X-Ray 作弊）' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/snapshot?face=north`, d: '体素射线摄像头快照（防透视），加 &format=svg 直接输出图像' },
          { m: 'POST', p: `/api/v1/blocks/${block.id}/chunk`, d: '按需临时强加载区块：{"keepLoadedSeconds":30}（受全服配额与 TPS 保护）' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/stream`, d: 'SSE 实时事件流，红石或活塞移动坐标变化时毫秒级推送' },
        ]
      : [
          { m: 'GET', p: `/api/v1/blocks/${block.id}`, d: '读取方块信息及 6 个面当前收到的红石强度 (0-15)' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/faces/{face}`, d: '读取单个面强度，附加 ?format=raw 返回纯文本数字' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/sensors`, d: '读取坐标、光照、生物群系、6 面邻接方块/箱子填充率与实体雷达' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/scan?radius=2`, d: '有限半径周边方块扫描（内置防矿透保护）' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/snapshot?face=north`, d: '服务器体素射线抓拍（可选 &format=svg 供网页或 LLM 直接查看）' },
          { m: 'POST', p: `/api/v1/blocks/${block.id}/chunk`, d: '按需唤醒并临时保持区块加载：{"keepLoadedSeconds":30}' },
          { m: 'PATCH', p: `/api/v1/blocks/${block.id}`, d: '修改方块显示名称：{"label":"仓库满箱传感器"}' },
          { m: 'GET', p: `/api/v1/blocks/${block.id}/stream`, d: 'SSE 实时事件流，输入信号或活塞移动时自动推送最新数值' },
        ];

  return `
    <div class="endpoint-list">
      ${rows
        .map(
          (r) => `
        <div class="endpoint-row">
          <span class="method-badge method-${r.m.toLowerCase()}">${r.m}</span>
          <code class="endpoint-path">${escapeHtml(r.p)}</code>
          <span class="endpoint-desc">${escapeHtml(r.d)}</span>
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
