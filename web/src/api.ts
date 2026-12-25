import type { AdminOverview, ApiResponse, BlockInfo, FaceName, ScanData, SensorData, SnapshotData } from './types';

export async function apiRequest<T = unknown>(
  url: string,
  options: {
    method?: string;
    token?: string;
    body?: unknown;
  } = {}
): Promise<ApiResponse<T>> {
  const start = performance.now();
  const headers: Record<string, string> = {
    Accept: 'application/json',
  };
  if (options.token) {
    headers['Authorization'] = `Bearer ${options.token}`;
  }
  let bodyStr: string | undefined;
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json';
    bodyStr = typeof options.body === 'string' ? options.body : JSON.stringify(options.body);
  }

  let res: Response;
  let rawText: string;
  try {
    res = await fetch(url, { method: options.method ?? 'GET', headers, body: bodyStr });
    rawText = await res.text();
  } catch {
    // Offline is an ordinary outcome for callers, not an exception each of them has to remember
    return {
      status: 0,
      ok: false,
      latencyMs: Math.round(performance.now() - start),
      headers: {},
      data: { error: '无法连接到服务器' } as T,
      rawText: '',
    };
  }
  const latencyMs = Math.round(performance.now() - start);
  let data: unknown = rawText;
  try {
    data = rawText ? JSON.parse(rawText) : {};
  } catch {
    // Keep raw text when response is plain text (e.g. ?format=raw)
  }

  const respHeaders: Record<string, string> = {};
  res.headers.forEach((v, k) => {
    respHeaders[k.toLowerCase()] = v;
  });

  return {
    status: res.status,
    ok: res.ok,
    latencyMs,
    headers: respHeaders,
    data: data as T,
    rawText,
  };
}

/** Human-readable reason of a failed response. */
export function errorOf(res: ApiResponse<unknown>): string {
  const error = (res.data as { error?: unknown } | null)?.error;
  return typeof error === 'string' && error ? error : `请求失败 (HTTP ${res.status})`;
}

export function fetchBlock(id: string, token: string): Promise<ApiResponse<BlockInfo>> {
  return apiRequest<BlockInfo>(`/api/v1/blocks/${encodeURIComponent(id)}`, { token });
}

export function setFacePower(
  id: string,
  token: string,
  face: FaceName,
  payload: { power?: number; on?: boolean; durationMs?: number }
): Promise<ApiResponse<BlockInfo>> {
  return apiRequest<BlockInfo>(`/api/v1/blocks/${encodeURIComponent(id)}/faces/${face}`, {
    method: 'POST',
    token,
    body: payload,
  });
}

export function setAllFaces(
  id: string,
  token: string,
  faces: Partial<Record<FaceName, number>>
): Promise<ApiResponse<BlockInfo>> {
  return apiRequest<BlockInfo>(`/api/v1/blocks/${encodeURIComponent(id)}/faces`, {
    method: 'POST',
    token,
    body: { faces },
  });
}

export function updateBlockLabel(
  id: string,
  token: string,
  label: string
): Promise<ApiResponse<BlockInfo>> {
  return apiRequest<BlockInfo>(`/api/v1/blocks/${encodeURIComponent(id)}`, {
    method: 'PATCH',
    token,
    body: { label },
  });
}

export function fetchAdminOverview(adminToken: string): Promise<ApiResponse<AdminOverview>> {
  return apiRequest<AdminOverview>('/api/v1/admin/blocks', { token: adminToken });
}

export function adminAction(
  adminToken: string,
  blockId: string,
  action: 'toggle' | 'zero' | 'regen' | 'repair' | 'delete'
): Promise<ApiResponse<BlockInfo>> {
  if (action === 'delete') {
    return apiRequest(`/api/v1/admin/blocks/${encodeURIComponent(blockId)}`, {
      method: 'DELETE',
      token: adminToken,
    });
  }
  return apiRequest(`/api/v1/admin/blocks/${encodeURIComponent(blockId)}/${action}`, {
    method: 'POST',
    token: adminToken,
    body: {},
  });
}

export function fetchHealth(): Promise<ApiResponse<Record<string, unknown>>> {
  return apiRequest('/api/v1/health');
}

export function fetchSensors(id: string, token: string): Promise<ApiResponse<SensorData>> {
  return apiRequest<SensorData>(`/api/v1/blocks/${encodeURIComponent(id)}/sensors`, { token });
}

export function fetchSnapshot(
  id: string,
  token: string,
  face: FaceName
): Promise<ApiResponse<SnapshotData>> {
  return apiRequest<SnapshotData>(
    `/api/v1/blocks/${encodeURIComponent(id)}/snapshot?face=${face}`,
    { token }
  );
}

export function fetchScan(id: string, token: string, radius = 2): Promise<ApiResponse<ScanData>> {
  return apiRequest<ScanData>(
    `/api/v1/blocks/${encodeURIComponent(id)}/scan?radius=${radius}`,
    { token }
  );
}

export function wakeBlockChunk(
  id: string,
  token: string,
  keepLoadedSeconds = 30
): Promise<ApiResponse<Record<string, unknown>>> {
  return apiRequest(`/api/v1/blocks/${encodeURIComponent(id)}/chunk`, {
    method: 'POST',
    token,
    body: { keepLoadedSeconds },
  });
}
