import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AsyncBridgeMethod } from '../index';
import { createMockBridge } from './setup';

type Any = Record<string, (...args: unknown[]) => Promise<unknown>>;
const w = window as unknown as { _store?: Any; _plain?: Any };

/** A page load: a fresh SDK, and an AAR whose _store bridge has these async methods. */
async function load(names: Record<string, string[]> = { _store: ['load', 'save'] }) {
  const atak = createMockBridge({
    startAsyncPage: vi.fn((_token: string) => JSON.stringify(names)),
    callAsync: vi.fn((..._args: unknown[]) => ''),
  });
  window._atak = atak;
  w._store = { now: () => 'blocking' } as unknown as Any;
  vi.resetModules();
  await import('../index');
  const start = vi.mocked(atak.startAsyncPage!);
  return { start, call: vi.mocked(atak.callAsync!), token: start.mock.calls[0]?.[0] ?? '' };
}

const settle = (token: string, id: number, ok: boolean, value: unknown) =>
  window.__atakAsync!.settle(token, id, ok, value);

afterEach(() => {
  delete window.__atakAsync;
  delete w._store;
  vi.restoreAllMocks();
});

describe('async bridge methods', () => {
  it('adds promise functions beside the blocking ones', async () => {
    const { call, token } = await load();
    const result = w._store!.load!('a"b', 1.5, true, undefined, null);
    expect(result).toBeInstanceOf(Promise);
    expect(call).toHaveBeenCalledWith(token, 1, '_store', 'load', '["a\\"b",1.5,true,null,null]');
    settle(token, 1, true, 'x');
    await expect(result).resolves.toBe('x');
    expect(w._store!.now!()).toBe('blocking');
  });

  it('matches results to calls in any order', async () => {
    const { token } = await load();
    const [a, b] = [w._store!.load!('a'), w._store!.save!('b')];
    settle(token, 2, true, undefined);
    settle(token, 1, true, 'A');
    await expect(Promise.all([a, b])).resolves.toEqual(['A', undefined]);
  });

  it("rejects with an Error that has the exception's text", async () => {
    const { token } = await load();
    const result = w._store!.load!('a');
    settle(token, 1, false, 'java.io.IOException: no route');
    await expect(result).rejects.toEqual(new Error('java.io.IOException: no route'));
  });

  it('rejects at once when Java refuses the call or throws', async () => {
    const { call } = await load();
    call.mockReturnValueOnce('_store.load takes 1 argument(s), got 0');
    await expect(w._store!.load!()).rejects.toThrow('takes 1 argument(s), got 0');
    call.mockImplementationOnce(() => { throw new Error('Java exception was raised'); });
    await expect(w._store!.load!()).rejects.toThrow('Java exception was raised');
  });

  it.each([
    ['NaN', NaN, 'argument 2 is NaN'],
    ['Infinity', Infinity, 'argument 2 is Infinity'],
    ['an object', {}, 'argument 2 is of type object'],
    ['a Date', new Date(), 'argument 2 is of type object'],
    ['a function', () => 1, 'argument 2 is of type function'],
  ])('rejects %s, which JSON would change', async (_name, value, message) => {
    const { call } = await load();
    await expect(w._store!.load!('a', value)).rejects.toThrow(`_store.load: ${message}`);
    expect(call).not.toHaveBeenCalled();
  });

  it("ignores results for another page's token, and repeats", async () => {
    const { token } = await load();
    const result = w._store!.load!('a');
    settle('old page', 1, true, 'old');
    settle(token, 1, true, 'new');
    settle(token, 1, true, 'again');
    await expect(result).resolves.toBe('new');
  });

  it('is set up once: a second copy keeps the pending calls', async () => {
    const { token } = await load();
    const result = w._store!.load!('a');
    const second = vi.fn(() => '{}');
    window._atak!.startAsyncPage = second;
    vi.resetModules();
    await import('../index');
    expect(second).not.toHaveBeenCalled();
    settle(token, 1, true, 'kept');
    await expect(result).resolves.toBe('kept');
  });

  it('skips a bridge added after the page started loading', async () => {
    await load({ _late: ['go'], _store: ['load'] });
    expect(w._store!.load).toBeTypeOf('function');
  });

  it('is not set up in an iframe', async () => {
    vi.spyOn(window, 'parent', 'get').mockReturnValue({} as Window);
    const { start } = await load();
    expect(start).not.toHaveBeenCalled();
    expect(window.__atakAsync).toBeUndefined();
  });

  it('leaves an older AAR, and the browser mock, as they were', async () => {
    window._atak = createMockBridge();
    vi.resetModules();
    const old = await import('../index');
    expect(old.isNative()).toBe(true);
    expect(window.__atakAsync).toBeUndefined();

    delete window._atak;
    vi.spyOn(console, 'log').mockImplementation(() => {});
    vi.resetModules();
    const browser = await import('../index');
    expect(browser.getMapCenter()).toEqual({ lat: 38.8977, lng: -77.0365 });
    expect(window.__atakAsync).toBeUndefined();
  });

  it('exports the type', () => {
    const one: AsyncBridgeMethod<[id: string]> = (id) => Promise.resolve(id);
    const none: AsyncBridgeMethod<[], void> = () => Promise.resolve();
    // @ts-expect-error: the arguments are typed
    void one(1);
    void none();
  });
});
