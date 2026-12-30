import type { AsyncBridgeMethod } from '@atak-reactive/sdk';
import { loadReport } from '../bridges/reports';

// End-to-end check for #120: async methods of a custom bridge, including in the
// minified release build, where they only exist if R8 kept them.

interface Result {
  name: string;
  pass: boolean;
  detail?: string;
}

/** The async methods ExampleBridge has for this check. */
interface AsyncExample {
  join: AsyncBridgeMethod<[text: string | undefined, whole: number, part: number, flag: boolean]>;
  fail: AsyncBridgeMethod<[message: string], void>;
  tooSlow: AsyncBridgeMethod<[], void>;
}

export async function runAsyncBridgeTests(): Promise<Result[]> {
  const bridge = window._example as unknown as AsyncExample;
  const results: Result[] = [];

  const check = async (name: string, expected: string, run: () => Promise<unknown>) => {
    const got = await run().then(String, e => `rejected: ${e instanceof Error ? e.message : String(e)}`);
    results.push({ name, pass: got === expected, detail: got });
  };

  const text = 'é "\'\\\n\u2028\u2029';
  await check('async arguments and result arrive intact', `${text}|3|0.5|true`,
    () => bridge.join(text, 3.9, 0.5, true));

  await check('async results arrive in the order they finish, while the page runs', 'fast,slow,running', async () => {
    const order: string[] = [];
    let ticks = 0;
    const timer = setInterval(() => ticks++, 50);
    await Promise.all([
      loadReport('slow', 2).then(r => order.push(r.id)),
      loadReport('fast', 1).then(r => order.push(r.id)),
    ]);
    clearInterval(timer);
    // 40 ticks if nothing else is running; blocked, there would be none.
    return [...order, ticks >= 10 ? 'running' : `only ${ticks} ticks`].join();
  });

  await check('async exception rejects with its text', 'rejected: java.lang.IllegalStateException: "no"',
    () => bridge.fail('"no"'));
  await check('async timeout rejects', 'rejected: _example.tooSlow timed out after 300 ms',
    () => bridge.tooSlow());
  await check('async argument that does not fit rejects', 'rejected: _example.join: argument 2 is NaN; pass a string, number or boolean',
    () => bridge.join('a', NaN, 0, false));

  return results;
}
