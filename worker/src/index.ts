import { BridgeHub } from './bridge-do';
import type { Env } from './protocol';
import { WEB_UI_HTML } from './web-ui';

export { BridgeHub };

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    const path = url.pathname;

    // Handle CORS preflight at edge
    if (request.method === 'OPTIONS') {
      return new Response(null, {
        status: 204,
        headers: {
          'Access-Control-Allow-Origin': '*',
          'Access-Control-Allow-Methods': 'GET, POST, PUT, PATCH, DELETE, OPTIONS',
          'Access-Control-Allow-Headers': 'Authorization, Content-Type, X-API-Token',
          'Access-Control-Max-Age': '86400',
        },
      });
    }

    // Forward MC reverse tunnel & API endpoints to singleton Durable Object
    if (path === '/_mc/tunnel' || path.startsWith('/api/')) {
      const id = env.BRIDGE_HUB.idFromName('primary');
      const stub = env.BRIDGE_HUB.get(id);
      return stub.fetch(request);
    }

    // Serve the embedded Web UI directly from Cloudflare Edge (zero MC round-trip!)
    if (
      (request.method === 'GET' || request.method === 'HEAD') &&
      (path === '/' || path === '/demo' || path === '/admin' || path.startsWith('/b/'))
    ) {
      return new Response(request.method === 'HEAD' ? null : WEB_UI_HTML, {
        status: 200,
        headers: {
          'Content-Type': 'text/html; charset=utf-8',
          'Cache-Control': 'public, max-age=60',
          'X-Content-Type-Options': 'nosniff',
          'Referrer-Policy': 'no-referrer',
          'X-Frame-Options': 'DENY',
        },
      });
    }

    return new Response(JSON.stringify({ error: 'Not Found' }), {
      status: 404,
      headers: { 'Content-Type': 'application/json; charset=utf-8' },
    });
  },
};
