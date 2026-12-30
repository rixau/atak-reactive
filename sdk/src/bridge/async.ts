/**
 * The page's side of @AsyncBridgeMethod: adds a function that returns a promise to
 * window._<name> for each one, and settles it when Java calls back.
 *
 * Runs once per page. A hot reload, or a second copy of the SDK, finds
 * window.__atakAsync and leaves it alone: a new token would cancel the calls the page
 * is waiting for. An iframe is left out, because Java can only answer the main page.
 */
function install(): void {
  const atak = window._atak;
  // startAsyncPage is absent on bridges at or below 0.6.0.
  if (!atak?.startAsyncPage || window.__atakAsync || window.parent !== window) return;

  const token = `${Date.now()}-${Math.random()}`;
  const pending = new Map<number, { resolve(value: unknown): void; reject(error: Error): void }>();
  let lastId = 0;

  window.__atakAsync = {
    settle(from, id, ok, value) {
      const call = pending.get(id);
      if (from !== token || !call) return;
      pending.delete(id);
      if (ok) call.resolve(value);
      else call.reject(new Error(String(value)));
    },
  };

  const call = (bridge: string, method: string, args: unknown[]) =>
    new Promise<unknown>((resolve, reject) => {
      // JSON would quietly turn NaN into null and a Date into a string.
      args.forEach((arg, i) => {
        if (typeof arg === 'number' ? !Number.isFinite(arg) : !isPlain(arg)) {
          throw new TypeError(
            `${bridge}.${method}: argument ${i + 1} is ${typeof arg === 'number' ? arg : `of type ${typeof arg}`}; ` +
              'pass a string, number or boolean',
          );
        }
      });
      const id = ++lastId;
      const refused = atak.callAsync!(token, id, bridge, method, JSON.stringify(args));
      if (refused) throw new Error(refused);
      pending.set(id, { resolve, reject });
    });

  const names = JSON.parse(atak.startAsyncPage(token)) as Record<string, string[]>;
  for (const [bridge, methods] of Object.entries(names)) {
    // Missing if it was added after this page started loading.
    const target = (window as unknown as Record<string, Record<string, unknown> | undefined>)[bridge];
    if (!target) continue;
    for (const method of methods) {
      target[method] = (...args: unknown[]) => call(bridge, method, args);
    }
  }
}

function isPlain(value: unknown): boolean {
  return value == null || typeof value === 'string' || typeof value === 'boolean';
}

install();

export {};
