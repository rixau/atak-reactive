import { on, off, type AtakEventMap, type AtakEventName } from '@atak-reactive/sdk';

// End-to-end check for #81: ExampleBridge is registered with
// addBridge("example", ...), so it must be window._example in every build,
// including the minified release build that renames its class. Its events go
// through the view's emitToJs, and the built-in bridge must still be _atak. An
// event name with quotes in it must arrive as-is, not break out of the script.

interface Result {
  name: string;
  pass: boolean;
  detail?: string;
}

interface ExampleBridge {
  echo(value: string): string;
  ping(token: string): void;
  pingAs(eventName: string, token: string): void;
}

declare global {
  interface Window {
    _example?: ExampleBridge;
    __exampleInjected?: boolean;
  }
}

const PING_EVENT = 'exampleBridgePing';
// Pasted unquoted into emit('<name>', <payload>), as before the fix, this name
// closes the string and runs window.__exampleInjected = true.
const QUOTED_EVENT = `x"', {}); window.__exampleInjected = true; ('`;
const TIMEOUT_MS = 2000;

type Ping = { token: string };

// on()/off() are typed to the SDK's built-in events. A custom bridge's events
// arrive through the same dispatcher, so the name and handler are cast.
const onPing = (event: string, fn: (p: Ping) => void) =>
  on(event as AtakEventName, fn as unknown as (d: AtakEventMap[AtakEventName]) => void);
const offPing = (event: string, fn: (p: Ping) => void) =>
  off(event as AtakEventName, fn as unknown as (d: AtakEventMap[AtakEventName]) => void);

// Resolves with the token once `event` arrives carrying it, or null on timeout.
function awaitPing(event: string, token: string, send: () => void): Promise<string | null> {
  return new Promise(resolve => {
    const handler = (p: Ping) => {
      if (p?.token !== token) return;
      finish(p.token);
    };
    const timer = setTimeout(() => finish(null), TIMEOUT_MS);
    function finish(value: string | null) {
      clearTimeout(timer);
      offPing(event, handler);
      resolve(value);
    }
    onPing(event, handler);
    try {
      send();
    } catch (e) {
      console.error('[test] _example ping threw', e);
    }
  });
}

export async function runCustomBridgeTests(): Promise<Result[]> {
  const results: Result[] = [];
  const bridge = window._example;

  results.push({
    name: 'custom bridge is window._example',
    pass: typeof bridge?.echo === 'function' && typeof bridge?.ping === 'function',
    detail: bridge ? 'present' : 'undefined',
  });

  // The built-in bridge, not a custom one that took its name.
  const atak = window._atak;
  results.push({
    name: 'window._atak is still the core bridge',
    pass: typeof atak?.subscribe === 'function' && typeof atak?.getSelfLocation === 'function',
  });

  if (!bridge) {
    results.push({ name: 'custom bridge echo', pass: false, detail: 'no bridge' });
    results.push({ name: 'custom bridge event reaches JS', pass: false, detail: 'no bridge' });
    results.push({ name: 'event name with quotes arrives intact', pass: false, detail: 'no bridge' });
    return results;
  }

  try {
    const value = 'héllo "bridge"';
    const echoed = bridge.echo(value);
    results.push({ name: 'custom bridge echo', pass: echoed === value, detail: echoed });
  } catch (e) {
    results.push({ name: 'custom bridge echo', pass: false, detail: String(e) });
  }

  const token = `t${Date.now()}`;
  const received = await awaitPing(PING_EVENT, token, () => bridge.ping(token));
  results.push({
    name: 'custom bridge event reaches JS',
    pass: received === token,
    detail: received ?? `no ${PING_EVENT} within ${TIMEOUT_MS}ms`,
  });

  const quotedToken = `q${Date.now()}`;
  const quotedReceived = await awaitPing(QUOTED_EVENT, quotedToken,
    () => bridge.pingAs(QUOTED_EVENT, quotedToken));
  results.push({
    name: 'event name with quotes arrives intact',
    pass: quotedReceived === quotedToken && window.__exampleInjected === undefined,
    detail: window.__exampleInjected !== undefined
      ? 'the name ran as script'
      : quotedReceived ?? `not received within ${TIMEOUT_MS}ms`,
  });

  return results;
}
