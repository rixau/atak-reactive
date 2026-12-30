import { useEffect, useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import { on } from '../events';
import {
  answerBackPress,
  enableBackPressAnswers,
  setBackHandlerEnabled,
} from '../bridge/dropdown';

interface Entry {
  order: number;
  run: () => void;
}

/** Enabled handlers. The one with the highest order runs. */
const handlers = new Set<Entry>();

/** Hands out each hook's order at its first render. */
let nextOrder = 0;

// A reloaded page never ran the previous page's unmount cleanup, so Java may
// still hold the flag from it, and every back press would go to a handler that
// no longer exists. Clear it before any effect of this page can set it. Calls
// from one page reach the bridge in order, so this cannot land after a handler
// mounted on first render.
setBackHandlerEnabled(false);
enableBackPressAnswers();

// Never removed. Java can send a press on the strength of a flag this page is
// just about to clear, so one can arrive after the last handler has gone, and it
// must be answered for Java to go back or close the panel instead.
on('backPressed', dispatch);

function dispatch({ id }: { id?: number }) {
  let top: Entry | undefined;
  handlers.forEach((e) => {
    if (!top || e.order > top.order) top = e;
  });
  const entry = top;
  let handled = false;
  try {
    if (entry) {
      // Rendered before the next press is looked at, so that one sees the UI this
      // one leaves behind: a second quick press must not run the same handler.
      flushSync(() => {
        entry.run();
        handled = true;
      });
    }
  } finally {
    // A handler that threw used the press if it got as far as closing its UI. If
    // it is still there, going on to the next step back is what keeps a broken
    // handler from taking the back button away.
    if (entry && !handlers.has(entry)) handled = true;
    if (id !== undefined) answerBackPress(id, handled);
  }
}

/**
 * Handle the Android back button yourself, e.g. to close a modal or step back
 * through a form. While any handler is mounted (and enabled), back presses come
 * here instead of going back in router history or closing the panel.
 *
 * When more than one is enabled, the one in the most recently rendered UI runs:
 * a child before its parent, and a modal opened later before the page under it,
 * however often the page's handler is toggled while the modal is open.
 *
 * Unmount it, or pass `enabled: false`, once there is nothing left to go back
 * from, so back falls through to router history and then closes the panel.
 *
 * State the handler sets is rendered before it returns (`flushSync`), so two
 * quick presses take two steps back. That does not cover anything the handler
 * starts and leaves to finish later, such as `history.back()`, a router's
 * `navigate()` or `startTransition`: until it lands the handler is still mounted,
 * and a second quick press runs it again.
 */
export function useBackHandler(handler: () => void, enabled = true): void {
  const ref = useRef(handler);
  // Fixed at first render, never on enable. Effects run child-first, so the order
  // they register in would put a parent above a child mounted with it; renders
  // run parent-first, so a counter read here ranks the child higher.
  const [order] = useState(() => ++nextOrder);

  useEffect(() => {
    ref.current = handler;
  });

  useEffect(() => {
    if (!enabled) return;
    const entry: Entry = { order, run: () => ref.current() };
    handlers.add(entry);
    if (handlers.size === 1) {
      setBackHandlerEnabled(true);
    }

    return () => {
      handlers.delete(entry);
      if (handlers.size === 0) {
        setBackHandlerEnabled(false);
      }
    };
  }, [enabled, order]);
}
