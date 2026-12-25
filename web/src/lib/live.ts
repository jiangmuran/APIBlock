export type LiveStatus = 'connecting' | 'live' | 'retrying';

interface LiveOptions {
  url: string;
  onEvent: (type: 'state' | 'deleted' | 'revoked', data: unknown) => void;
  onStatus: (status: LiveStatus) => void;
  /** Runs before each manual reconnect. Return false when the link itself is no longer valid. */
  resync: () => Promise<boolean>;
}

/**
 * EventSource with real recovery. The browser only retries dropped connections; after any HTTP error
 * (tunnel offline, server restarting) it gives up for good, so that case is retried here with backoff.
 */
export function openLiveStream({ url, onEvent, onStatus, resync }: LiveOptions): () => void {
  let source: EventSource | null = null;
  let timer = 0;
  let delay = 1000;
  let stopped = false;

  const connect = () => {
    source = new EventSource(url);
    source.onopen = () => {
      delay = 1000;
      onStatus('live');
    };
    for (const type of ['state', 'deleted', 'revoked'] as const) {
      source.addEventListener(type, (e) => onEvent(type, JSON.parse((e as MessageEvent<string>).data)));
    }
    source.onerror = () => {
      if (stopped) return;
      onStatus('retrying');
      if (source?.readyState === EventSource.CLOSED) scheduleRetry();
    };
  };

  const scheduleRetry = () => {
    clearTimeout(timer);
    timer = window.setTimeout(async () => {
      if (stopped || !(await resync()) || stopped) return;
      connect();
    }, delay);
    delay = Math.min(delay * 2, 30_000);
  };

  onStatus('connecting');
  connect();
  return () => {
    stopped = true;
    clearTimeout(timer);
    source?.close();
  };
}
