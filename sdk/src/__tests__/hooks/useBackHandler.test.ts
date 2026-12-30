import { describe, it, expect, vi } from 'vitest';
import { createElement, startTransition, useLayoutEffect, useState, type ReactNode } from 'react';
import { act, render, renderHook } from '@testing-library/react';
import { createMockBridge } from '../setup';
import { emitFromNative } from '../helpers';

function loadModules() {
  return import('../../index');
}

describe('useBackHandler', () => {
  it('enables the native flag while mounted and clears it on unmount', async () => {
    const spy = vi.fn();
    window._atak = createMockBridge({ setBackHandlerEnabled: spy });
    const { useBackHandler } = await loadModules();

    const { unmount } = renderHook(() => useBackHandler(() => {}));
    expect(spy).toHaveBeenLastCalledWith(true);

    unmount();
    expect(spy).toHaveBeenLastCalledWith(false);
  });

  it('calls the handler on backPressed', async () => {
    window._atak = createMockBridge();
    const { useBackHandler } = await loadModules();
    const handler = vi.fn();

    const { unmount } = renderHook(() => useBackHandler(handler));
    emitFromNative('backPressed', {});
    expect(handler).toHaveBeenCalledTimes(1);

    unmount();
    emitFromNative('backPressed', {});
    expect(handler).toHaveBeenCalledTimes(1);
  });

  it('runs only the most recently mounted handler', async () => {
    window._atak = createMockBridge();
    const { useBackHandler } = await loadModules();
    const first = vi.fn();
    const second = vi.fn();

    const a = renderHook(() => useBackHandler(first));
    const b = renderHook(() => useBackHandler(second));

    emitFromNative('backPressed', {});
    expect(second).toHaveBeenCalledTimes(1);
    expect(first).not.toHaveBeenCalled();

    // Unmounting the top one hands back presses to the one below it.
    b.unmount();
    emitFromNative('backPressed', {});
    expect(first).toHaveBeenCalledTimes(1);
    expect(second).toHaveBeenCalledTimes(1);

    a.unmount();
  });

  it('keeps the flag set until the last handler unmounts', async () => {
    const spy = vi.fn();
    window._atak = createMockBridge({ setBackHandlerEnabled: spy });
    const { useBackHandler } = await loadModules();

    const a = renderHook(() => useBackHandler(() => {}));
    const b = renderHook(() => useBackHandler(() => {}));
    a.unmount();
    expect(spy).toHaveBeenCalledTimes(1);
    expect(spy).toHaveBeenLastCalledWith(true);

    b.unmount();
    expect(spy).toHaveBeenLastCalledWith(false);
  });

  it('uses the latest handler without re-registering', async () => {
    const spy = vi.fn();
    window._atak = createMockBridge({ setBackHandlerEnabled: spy });
    const { useBackHandler } = await loadModules();
    const before = vi.fn();
    const after = vi.fn();

    const { rerender, unmount } = renderHook(({ fn }) => useBackHandler(fn), {
      initialProps: { fn: before },
    });
    rerender({ fn: after });

    emitFromNative('backPressed', {});
    expect(after).toHaveBeenCalledTimes(1);
    expect(before).not.toHaveBeenCalled();
    expect(spy).toHaveBeenCalledTimes(1);

    unmount();
  });

  it('does nothing while disabled', async () => {
    const spy = vi.fn();
    window._atak = createMockBridge({ setBackHandlerEnabled: spy });
    const { useBackHandler } = await loadModules();
    const handler = vi.fn();

    const { rerender, unmount } = renderHook(
      ({ enabled }) => useBackHandler(handler, enabled),
      { initialProps: { enabled: false } },
    );
    expect(spy).not.toHaveBeenCalled();

    rerender({ enabled: true });
    expect(spy).toHaveBeenLastCalledWith(true);
    emitFromNative('backPressed', {});
    expect(handler).toHaveBeenCalledTimes(1);

    rerender({ enabled: false });
    expect(spy).toHaveBeenLastCalledWith(false);
    emitFromNative('backPressed', {});
    expect(handler).toHaveBeenCalledTimes(1);

    unmount();
  });

  it('runs a child before a parent mounted in the same commit', async () => {
    window._atak = createMockBridge();
    const { useBackHandler } = await loadModules();
    const parent = vi.fn();
    const child = vi.fn();

    // Effects run child-first, so registration order alone would rank the parent on top.
    function Child() {
      useBackHandler(child);
      return null;
    }
    function Parent({ children }: { children?: ReactNode }) {
      useBackHandler(parent);
      return children;
    }

    const { unmount } = render(createElement(Parent, null, createElement(Child)));
    emitFromNative('backPressed', {});
    expect(child).toHaveBeenCalledTimes(1);
    expect(parent).not.toHaveBeenCalled();

    unmount();
  });

  it('keeps an open child on top when the parent handler is toggled', async () => {
    window._atak = createMockBridge();
    const { useBackHandler } = await loadModules();
    const parent = vi.fn();
    const child = vi.fn();

    function Child() {
      useBackHandler(child);
      return null;
    }
    function Parent({ enabled, showChild }: { enabled: boolean; showChild: boolean }) {
      useBackHandler(parent, enabled);
      return showChild ? createElement(Child) : null;
    }

    const { rerender, unmount } = render(
      createElement(Parent, { enabled: true, showChild: false }),
    );
    rerender(createElement(Parent, { enabled: true, showChild: true }));
    rerender(createElement(Parent, { enabled: false, showChild: true }));
    rerender(createElement(Parent, { enabled: true, showChild: true }));

    emitFromNative('backPressed', {});
    expect(child).toHaveBeenCalledTimes(1);
    expect(parent).not.toHaveBeenCalled();

    // Closing the child hands back presses to the parent again.
    rerender(createElement(Parent, { enabled: true, showChild: false }));
    emitFromNative('backPressed', {});
    expect(parent).toHaveBeenCalledTimes(1);

    unmount();
  });

  it('does not throw on a bridge without setBackHandlerEnabled', async () => {
    const bridge = createMockBridge();
    delete bridge.setBackHandlerEnabled;
    window._atak = bridge;
    const { useBackHandler } = await loadModules();
    const handler = vi.fn();

    const { unmount } = renderHook(() => useBackHandler(handler));
    emitFromNative('backPressed', {});
    expect(handler).toHaveBeenCalledTimes(1);
    expect(() => unmount()).not.toThrow();
  });
});

describe('useBackHandler answers', () => {
  // What Java sends for each press: the event with the press's ID.
  function press(id: number) {
    emitFromNative('backPressed', { id });
  }

  function answers() {
    const answer = vi.fn();
    window._atak = createMockBridge({ answerBackPress: answer });
    return answer;
  }

  /** A detail view with a handler, over a list with none. */
  async function detailView(onBack?: () => void) {
    const { useBackHandler } = await loadModules();
    function Detail({ close }: { close: () => void }) {
      useBackHandler(() => {
        onBack?.();
        close();
      });
      return createElement('p', null, 'detail');
    }
    return function App() {
      const [open, setOpen] = useState(true);
      return open
        ? createElement(Detail, { close: () => setOpen(false) })
        : createElement('p', null, 'list');
    };
  }

  it('hands back the second of two quick presses when the first closes the last handler', async () => {
    const answer = answers();
    const onBack = vi.fn();
    const { container, unmount } = render(createElement(await detailView(onBack)));

    // Nothing runs between the two, so only flushSync can have updated the UI.
    act(() => {
      press(1);
      expect(container.textContent).toBe('list');
      press(2);
    });

    expect(onBack).toHaveBeenCalledTimes(1);
    expect(answer.mock.calls).toEqual([[1, true], [2, false]]);
    unmount();
  });

  it('closes a modal and then the detail view under it on two quick presses', async () => {
    const answer = answers();
    const { useBackHandler } = await loadModules();
    function Layer({ close, children }: { close: () => void; children?: ReactNode }) {
      useBackHandler(close);
      return children;
    }
    function App() {
      const [detail, setDetail] = useState(true);
      const [modal, setModal] = useState(true);
      if (!detail) return 'list';
      return createElement(Layer, { close: () => setDetail(false) },
        'detail', modal && createElement(Layer, { close: () => setModal(false) }, '+modal'));
    }
    const { container, unmount } = render(createElement(App));
    expect(container.textContent).toBe('detail+modal');

    act(() => {
      press(1);
      expect(container.textContent).toBe('detail');
      press(2);
      expect(container.textContent).toBe('list');
    });
    expect(answer.mock.calls).toEqual([[1, true], [2, true]]);
    unmount();
  });

  it('clears the native flag before it answers', async () => {
    const calls: unknown[][] = [];
    window._atak = createMockBridge({
      setBackHandlerEnabled: (enabled) => calls.push(['enabled', enabled]),
      answerBackPress: (id, handled) => calls.push(['answer', id, handled]),
    });
    const { unmount } = render(createElement(await detailView()));
    act(() => press(1));
    expect(calls).toEqual([['enabled', true], ['enabled', false], ['answer', 1, true]]);
    unmount();
  });

  it('answers "not used" with no handler, and with only disabled ones', async () => {
    const answer = answers();
    const { useBackHandler } = await loadModules();
    press(1);
    const { unmount } = renderHook(() => useBackHandler(() => {}, false));
    press(2);
    expect(answer.mock.calls).toEqual([[1, false], [2, false]]);
    unmount();
  });

  it('answers "used" when the handler throws after closing its view', async () => {
    const answer = answers();
    const error = vi.spyOn(console, 'error').mockImplementation(() => {});
    const { useBackHandler } = await loadModules();
    function Detail({ close }: { close: () => void }) {
      useBackHandler(() => {
        close();
        throw new Error('broken handler');
      });
      return 'detail';
    }
    function App() {
      const [open, setOpen] = useState(true);
      return open ? createElement(Detail, { close: () => setOpen(false) }) : 'list';
    }
    const { container, unmount } = render(createElement(App));

    act(() => press(1));
    expect(container.textContent).toBe('list');
    expect(answer.mock.calls).toEqual([[1, true]]);
    expect(error.mock.calls.flat().map(String).join()).toContain('broken handler');

    unmount();
    error.mockRestore();
  });

  it('answers "not used" when the handler throws before doing anything', async () => {
    const answer = answers();
    const error = vi.spyOn(console, 'error').mockImplementation(() => {});
    const { useBackHandler } = await loadModules();
    const { unmount } = renderHook(() => useBackHandler(() => {
      throw new Error('broken handler');
    }));

    act(() => press(1));
    expect(answer.mock.calls).toEqual([[1, false]]);
    expect(error.mock.calls.flat().map(String).join()).toContain('broken handler');

    unmount();
    error.mockRestore();
  });

  it('still runs the handler and answers when React is already rendering', async () => {
    const answer = answers();
    const error = vi.spyOn(console, 'error').mockImplementation(() => {});
    const handler = vi.fn();
    const { useBackHandler } = await loadModules();
    function Presser() {
      useLayoutEffect(() => press(1), []);
      return null;
    }
    const { unmount } = renderHook(() => useBackHandler(handler));
    // React refuses to flush from inside a lifecycle method, but runs the callback.
    const presser = render(createElement(Presser));
    expect(handler).toHaveBeenCalledTimes(1);
    expect(answer.mock.calls).toEqual([[1, true]]);

    presser.unmount();
    unmount();
    error.mockRestore();
  });

  // The documented limit: work the handler leaves to finish later is not
  // flushed, so the handler is still there for a second quick press.
  it('runs the handler again if its update has not landed yet', async () => {
    const answer = answers();
    const { useBackHandler } = await loadModules();
    const onBack = vi.fn();
    function Detail({ close }: { close: () => void }) {
      useBackHandler(() => {
        onBack();
        startTransition(close);
      });
      return null;
    }
    function App() {
      const [open, setOpen] = useState(true);
      return open ? createElement(Detail, { close: () => setOpen(false) }) : null;
    }
    const { unmount } = render(createElement(App));
    act(() => {
      press(1);
      press(2);
    });
    expect(onBack).toHaveBeenCalledTimes(2);
    expect(answer.mock.calls).toEqual([[1, true], [2, true]]);
    unmount();
  });

  it('does not answer a press without an ID, from a bridge that takes no answers', async () => {
    const answer = answers();
    const { useBackHandler } = await loadModules();
    const handler = vi.fn();
    const { unmount } = renderHook(() => useBackHandler(handler));
    emitFromNative('backPressed', {});
    expect(handler).toHaveBeenCalledTimes(1);
    expect(answer).not.toHaveBeenCalled();
    unmount();
  });
});

describe('useBackHandler module load', () => {
  it('declares that this page answers, after clearing the flag', async () => {
    vi.resetModules();
    const calls: string[] = [];
    window._atak = createMockBridge({
      setBackHandlerEnabled: () => calls.push('clear'),
      enableBackPressAnswers: () => calls.push('declare'),
    });
    await import('../../hooks/useBackHandler');
    expect(calls).toEqual(['clear', 'declare']);
  });

  it('clears a flag left set by the previous page before any handler mounts', async () => {
    // A reload skips the old page's unmount cleanup, so Java may still hold the
    // flag. Loading the SDK must clear it.
    vi.resetModules();
    const spy = vi.fn();
    window._atak = createMockBridge({ setBackHandlerEnabled: spy });
    await import('../../hooks/useBackHandler');
    expect(spy).toHaveBeenCalledWith(false);
  });
});
