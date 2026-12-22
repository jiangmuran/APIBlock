import type {
  Env,
  IncomingMcMessage,
  TunnelHttpRequest,
  TunnelHttpResponse,
} from './protocol';

interface PendingReq {
  resolve: (res: TunnelHttpResponse) => void;
  reject: (err: Error) => void;
  timer: ReturnType<typeof setTimeout>;
}

interface TokenBucket {
  tokens: number;
  lastRefill: number;
}

interface SseClient {
  writer: WritableStreamDefaultWriter<Uint8Array>;
  keepalive: ReturnType<typeof setInterval>;
}

const encoder = new TextEncoder();

function timingSafeEqual(a: string, b: string): boolean {
  const maxLen = Math.max(a.length, b.length);
  let diff = a.length ^ b.length;
  for (let i = 0; i < maxLen; i++) {
    const ca = i < a.length ? a.charCodeAt(i) : 0;
    const cb = i < b.length ? b.charCodeAt(i) : 0;
    diff |= ca ^ cb;
  }
  return diff === 0;
}

export class BridgeHub implements DurableObject {
  private readonly env: Env;
  private mcSocket: WebSocket | null = null;
  private mcMeta = {
    mcVersion: 'unknown',
    pluginVersion: 'unknown',
    tps: 20.0,
    connectedAt: 0,
  };

  private static readonly MAX_SSE_STREAMS = 500;
  private readonly pending = new Map<string, PendingReq>();
  private readonly blockStreams = new Map<string, Set<SseClient>>();
  private readonly adminStreams = new Set<SseClient>();
  private readonly buckets = new Map<string, TokenBucket>();
  private pingTimer: ReturnType<typeof setInterval> | null = null;

  constructor(_state: DurableObjectState, env: Env) {
    this.env = env;
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const path = url.pathname;

    // 1. Reverse WebSocket tunnel from MC Server
    if (path === '/_mc/tunnel') {
      return this.handleMcTunnelUpgrade(request);
    }

    // 2. Edge health check (works even if MC server is offline)
    if (path === '/api/v1/health') {
      return this.jsonResponse(200, {
        ok: true,
        transport: 'cloudflare-worker',
        serverName: this.env.SERVER_NAME ?? 'Minecraft APIBlock',
        mcConnected: this.isMcConnected(),
        mcVersion: this.mcMeta.mcVersion,
        pluginVersion: this.mcMeta.pluginVersion,
        tps: this.mcMeta.tps,
        activeStreams: this.countStreams(),
      });
    }

    // 3. Edge rate-limit guard before hitting MC tunnel
    const clientIp = request.headers.get('CF-Connecting-IP') ?? 'unknown';
    const rate = this.consumeEdgeToken(clientIp);
    if (!rate.allowed) {
      return this.jsonResponse(
        429,
        { error: 'Edge rate limit exceeded. Please slow down.' },
        {
          'Retry-After': '1',
          'X-RateLimit-Remaining': '0',
        }
      );
    }

    if (!this.isMcConnected()) {
      return this.jsonResponse(503, {
        error: 'Minecraft server tunnel is currently offline. Waiting for reverse reconnect.',
      });
    }

    // 4. Real-time SSE endpoints (fanned out at the Cloudflare Edge!)
    const blockStreamMatch = path.match(/^\/api\/v1\/blocks\/([^/]+)\/stream$/);
    if (blockStreamMatch && request.method === 'GET') {
      return this.handleBlockStream(request, decodeURIComponent(blockStreamMatch[1]));
    }
    if (path === '/api/v1/admin/stream' && request.method === 'GET') {
      return this.handleAdminStream(request);
    }

    // 5. Standard API proxy over the reverse WebSocket
    try {
      const bodyText =
        request.method === 'GET' || request.method === 'HEAD' ? '' : await request.text();
      if (bodyText.length > 65536) {
        return this.jsonResponse(413, { error: 'Payload too large (max 64KB)' });
      }
      const proxyRes = await this.forwardToMc({
        method: request.method,
        path,
        query: url.search ? url.search.slice(1) : '',
        headers: this.pickForwardHeaders(request.headers),
        body: bodyText,
      });

      const outHeaders = new Headers(proxyRes.headers ?? {});
      if (!outHeaders.has('Content-Type')) {
        outHeaders.set('Content-Type', 'application/json; charset=utf-8');
      }
      outHeaders.set('X-APIBlock-Transport', 'cloudflare-worker');
      outHeaders.set('X-Edge-RateLimit-Remaining', String(rate.remaining));
      this.applyCors(outHeaders);
      return new Response(proxyRes.body, {
        status: proxyRes.status,
        headers: outHeaders,
      });
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      const status = msg.includes('timeout') ? 504 : 502;
      return this.jsonResponse(status, { error: msg });
    }
  }

  private handleMcTunnelUpgrade(request: Request): Response {
    const expectedSecret = this.env.TUNNEL_SECRET;
    if (!expectedSecret) {
      return this.jsonResponse(500, {
        error: 'TUNNEL_SECRET is not configured on this Worker. Run `wrangler secret put TUNNEL_SECRET`.',
      });
    }

    const auth = request.headers.get('Authorization') ?? '';
    const bearer = auth.startsWith('Bearer ') ? auth.slice(7).trim() : '';
    const querySecret = new URL(request.url).searchParams.get('secret') ?? '';
    const provided = bearer || querySecret;
    if (!provided || !timingSafeEqual(provided, expectedSecret)) {
      return this.jsonResponse(401, { error: 'Invalid tunnel secret' });
    }

    if (request.headers.get('Upgrade')?.toLowerCase() !== 'websocket') {
      return this.jsonResponse(426, { error: 'Expected WebSocket upgrade' });
    }

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    server.accept();

    // Close any prior MC connection cleanly
    if (this.mcSocket) {
      try {
        this.mcSocket.close(1000, 'Replaced by newer MC server connection');
      } catch {
        // ignore
      }
    }

    this.mcSocket = server;
    this.mcMeta.connectedAt = Date.now();
    this.startPingLoop();

    server.addEventListener('message', (event) => {
      if (typeof event.data !== 'string') return;
      this.handleMcMessage(event.data);
    });

    const onDisconnect = () => {
      if (this.mcSocket === server) {
        this.mcSocket = null;
        this.stopPingLoop();
        for (const [, p] of this.pending) {
          clearTimeout(p.timer);
          p.reject(new Error('Minecraft server tunnel disconnected'));
        }
        this.pending.clear();
      }
    };

    server.addEventListener('close', onDisconnect);
    server.addEventListener('error', onDisconnect);

    return new Response(null, { status: 101, webSocket: client });
  }

  private handleMcMessage(raw: string): void {
    let msg: IncomingMcMessage;
    try {
      msg = JSON.parse(raw) as IncomingMcMessage;
    } catch {
      return;
    }

    if (msg.type === 'hello') {
      this.mcMeta.mcVersion = msg.mcVersion ?? this.mcMeta.mcVersion;
      this.mcMeta.pluginVersion = msg.pluginVersion ?? this.mcMeta.pluginVersion;
      if (typeof msg.tps === 'number') this.mcMeta.tps = msg.tps;
      return;
    }

    if (msg.type === 'ping') {
      this.sendToMc({ type: 'pong', ts: msg.ts });
      return;
    }

    if (msg.type === 'http_res') {
      const entry = this.pending.get(msg.reqId);
      if (!entry) return;
      this.pending.delete(msg.reqId);
      clearTimeout(entry.timer);
      entry.resolve(msg);
      return;
    }

    if (msg.type === 'event') {
      const payloadObj = msg.payload as Record<string, unknown> | undefined;
      if (payloadObj && typeof payloadObj.serverTps === 'number') {
        this.mcMeta.tps = payloadObj.serverTps;
      }
      const sseFrame = `event: ${msg.event}\ndata: ${JSON.stringify(msg.payload)}\n\n`;
      this.broadcastToSet(this.blockStreams.get(msg.blockId), sseFrame);
      this.broadcastToSet(this.adminStreams, sseFrame);
    }
  }

  private async handleBlockStream(request: Request, blockId: string): Promise<Response> {
    const url = new URL(request.url);
    const verifyRes = await this.forwardToMc({
      method: 'GET',
      path: `/api/v1/blocks/${encodeURIComponent(blockId)}`,
      query: url.search ? url.search.slice(1) : '',
      headers: this.pickForwardHeaders(request.headers),
      body: '',
    });

    if (verifyRes.status !== 200) {
      return this.jsonResponse(verifyRes.status, this.safeParse(verifyRes.body));
    }

    return this.createSseResponse(
      (client) => {
        let set = this.blockStreams.get(blockId);
        if (!set) {
          set = new Set();
          this.blockStreams.set(blockId, set);
        }
        set.add(client);
      },
      (client) => {
        const set = this.blockStreams.get(blockId);
        if (set) {
          set.delete(client);
          if (set.size === 0) this.blockStreams.delete(blockId);
        }
      },
      `event: state\ndata: ${verifyRes.body}\n\n`
    );
  }

  private async handleAdminStream(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const verifyRes = await this.forwardToMc({
      method: 'GET',
      path: '/api/v1/admin/verify',
      query: url.search ? url.search.slice(1) : '',
      headers: this.pickForwardHeaders(request.headers),
      body: '',
    });

    if (verifyRes.status !== 200) {
      return this.jsonResponse(verifyRes.status, this.safeParse(verifyRes.body));
    }

    return this.createSseResponse(
      (client) => this.adminStreams.add(client),
      (client) => this.adminStreams.delete(client),
      `: connected\n\n`
    );
  }

  private createSseResponse(
    onRegister: (client: SseClient) => void,
    onCleanup: (client: SseClient) => void,
    initialFrame: string
  ): Response {
    if (this.countStreams() >= BridgeHub.MAX_SSE_STREAMS) {
      return this.jsonResponse(503, { error: 'Edge SSE stream capacity reached' });
    }
    const { readable, writable } = new TransformStream<Uint8Array, Uint8Array>();
    const writer = writable.getWriter();

    const client: SseClient = {
      writer,
      keepalive: setInterval(() => {
        writer.write(encoder.encode(': keepalive\n\n')).catch(() => {
          clearInterval(client.keepalive);
          onCleanup(client);
        });
      }, 20000),
    };

    onRegister(client);
    writer.write(encoder.encode(initialFrame)).catch(() => {
      clearInterval(client.keepalive);
      onCleanup(client);
    });

    writer.closed.finally(() => {
      clearInterval(client.keepalive);
      onCleanup(client);
    });

    const headers = new Headers({
      'Content-Type': 'text/event-stream; charset=utf-8',
      'Cache-Control': 'no-cache, no-transform',
      Connection: 'keep-alive',
      'X-APIBlock-Transport': 'cloudflare-worker',
    });
    this.applyCors(headers);
    return new Response(readable, { status: 200, headers });
  }

  private broadcastToSet(set: Set<SseClient> | undefined, frame: string): void {
    if (!set || set.size === 0) return;
    const bytes = encoder.encode(frame);
    for (const client of Array.from(set)) {
      client.writer.write(bytes).catch(() => {
        clearInterval(client.keepalive);
        set.delete(client);
      });
    }
  }

  private forwardToMc(
    req: Omit<TunnelHttpRequest, 'type' | 'reqId'>
  ): Promise<TunnelHttpResponse> {
    return new Promise((resolve, reject) => {
      if (!this.isMcConnected()) {
        reject(new Error('Minecraft server tunnel is offline'));
        return;
      }
      const reqId = crypto.randomUUID();
      const timer = setTimeout(() => {
        this.pending.delete(reqId);
        reject(new Error('Minecraft server response timeout (8s)'));
      }, 8000);

      this.pending.set(reqId, { resolve, reject, timer });
      const packet: TunnelHttpRequest = {
        type: 'http_req',
        reqId,
        ...req,
      };
      this.sendToMc(packet);
    });
  }

  private sendToMc(payload: unknown): void {
    if (!this.mcSocket) return;
    try {
      this.mcSocket.send(JSON.stringify(payload));
    } catch {
      // socket close handler will clean up
    }
  }

  private isMcConnected(): boolean {
    return this.mcSocket !== null && this.mcSocket.readyState === WebSocket.READY_STATE_OPEN;
  }

  private startPingLoop(): void {
    this.stopPingLoop();
    this.pingTimer = setInterval(() => {
      if (this.isMcConnected()) {
        this.sendToMc({ type: 'ping', ts: Date.now() });
      }
    }, 15000);
  }

  private stopPingLoop(): void {
    if (this.pingTimer) {
      clearInterval(this.pingTimer);
      this.pingTimer = null;
    }
  }

  private consumeEdgeToken(key: string): { allowed: boolean; remaining: number } {
    const ratePerSec = Math.max(1, Number(this.env.EDGE_RATE_LIMIT_PER_SEC ?? 30));
    const burst = Math.max(ratePerSec, Number(this.env.EDGE_RATE_BURST ?? 60));
    const now = Date.now();

    let bucket = this.buckets.get(key);
    if (!bucket) {
      bucket = { tokens: burst, lastRefill: now };
      this.buckets.set(key, bucket);
      if (this.buckets.size > 4096) {
        const firstKey = this.buckets.keys().next().value;
        if (firstKey) this.buckets.delete(firstKey);
      }
    }

    const elapsedSec = (now - bucket.lastRefill) / 1000;
    bucket.tokens = Math.min(burst, bucket.tokens + elapsedSec * ratePerSec);
    bucket.lastRefill = now;

    if (bucket.tokens < 1) {
      return { allowed: false, remaining: 0 };
    }
    bucket.tokens -= 1;
    return { allowed: true, remaining: Math.floor(bucket.tokens) };
  }

  private pickForwardHeaders(headers: Headers): Record<string, string> {
    const out: Record<string, string> = {};
    const allow = ['authorization', 'x-api-token', 'content-type', 'accept', 'cf-connecting-ip'];
    for (const k of allow) {
      const v = headers.get(k);
      if (v) out[k] = v;
    }
    return out;
  }

  private countStreams(): number {
    let total = this.adminStreams.size;
    for (const set of this.blockStreams.values()) total += set.size;
    return total;
  }

  private safeParse(body: string): unknown {
    try {
      return JSON.parse(body);
    } catch {
      return { error: body };
    }
  }

  private applyCors(headers: Headers): void {
    headers.set('Access-Control-Allow-Origin', '*');
    headers.set('Access-Control-Allow-Methods', 'GET, POST, PUT, PATCH, DELETE, OPTIONS');
    headers.set('Access-Control-Allow-Headers', 'Authorization, Content-Type, X-API-Token');
  }

  private jsonResponse(
    status: number,
    data: unknown,
    extraHeaders?: Record<string, string>
  ): Response {
    const headers = new Headers({
      'Content-Type': 'application/json; charset=utf-8',
      'X-APIBlock-Transport': 'cloudflare-worker',
      ...(extraHeaders ?? {}),
    });
    this.applyCors(headers);
    return new Response(JSON.stringify(data), { status, headers });
  }
}
