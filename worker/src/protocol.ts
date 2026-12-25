export interface TunnelHttpRequest {
  type: 'http_req';
  reqId: string;
  method: string;
  path: string;
  query: string;
  headers: Record<string, string>;
  body: string;
}

export interface TunnelHttpResponse {
  type: 'http_res';
  reqId: string;
  status: number;
  headers?: Record<string, string>;
  body: string;
}

export interface TunnelHelloMessage {
  type: 'hello';
  mcVersion?: string;
  pluginVersion?: string;
  tps?: number;
}

export interface TunnelEventMessage {
  type: 'event';
  event: 'state' | 'deleted' | 'revoked';
  blockId: string;
  payload: unknown;
}

export interface TunnelPingMessage {
  type: 'ping' | 'pong';
  ts: number;
  tps?: number;
}

export type IncomingMcMessage =
  | TunnelHelloMessage
  | TunnelHttpResponse
  | TunnelEventMessage
  | TunnelPingMessage;

export interface Env {
  BRIDGE_HUB: DurableObjectNamespace;
  TUNNEL_SECRET?: string;
  SERVER_NAME?: string;
  EDGE_RATE_LIMIT_PER_SEC?: string;
  EDGE_RATE_BURST?: string;
}
