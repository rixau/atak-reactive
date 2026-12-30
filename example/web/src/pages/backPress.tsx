import { useState } from 'react';
import { flushSync } from 'react-dom';
import { createRoot } from 'react-dom/client';
import { sendBroadcast, useBackHandler } from '@atak-reactive/sdk';

// End-to-end check for #118: two back presses with nothing between them take two
// steps back. The step after the last handler would close the panel and end the
// run, so there is a history entry, pushed for the purpose, for it to land on.
// WebView's back skips entries pushed by a page nobody has touched, so this relies
// on the Test tab having been opened with a tap.

// What ATAK's activity broadcasts for each press of the back button. Drop-downs
// are offered the press from here on exactly as for a real one.
const BACK_PRESS = 'com.android.arrowmaker.BACK_PRESS';

interface Result {
  name: string;
  pass: boolean;
  detail?: string;
}

const TIMEOUT_MS = 2000;

/** A view that back closes, with an optional modal over it that back closes first. */
function Probe({ withModal, onStep }: { withModal: boolean; onStep: (step: string) => void }) {
  const [detail, setDetail] = useState(true);
  const [modal, setModal] = useState(withModal);
  useBackHandler(() => { onStep('detail'); setDetail(false); }, detail);
  useBackHandler(() => { onStep('modal'); setModal(false); }, modal);
  return null;
}

/** Presses back twice at once and returns the steps taken, in order. */
async function pressTwice(withModal: boolean): Promise<string> {
  const steps: string[] = [];
  const root = createRoot(document.createElement('div'));
  const onPop = () => steps.push('history');
  window.history.pushState(window.history.state, '');
  window.addEventListener('popstate', onPop);
  try {
    flushSync(() => root.render(<Probe withModal={withModal} onStep={s => steps.push(s)} />));
    // Both are on their way before this page can react to either.
    sendBroadcast(BACK_PRESS);
    sendBroadcast(BACK_PRESS);
    const deadline = Date.now() + TIMEOUT_MS;
    while (steps.length < 2 && Date.now() < deadline) await new Promise(r => setTimeout(r, 20));
    // Long enough for a step too many to show up.
    await new Promise(r => setTimeout(r, 200));
    return steps.join(', ');
  } finally {
    window.removeEventListener('popstate', onPop);
    root.unmount();
    if (!steps.includes('history')) window.history.back();
    await new Promise(r => setTimeout(r, 100));
  }
}

export async function runBackPressTests(): Promise<Result[]> {
  const results: Result[] = [];
  const check = async (name: string, withModal: boolean, expected: string) => {
    const steps = await pressTwice(withModal);
    results.push({ name, pass: steps === expected, detail: steps || 'no steps' });
  };
  await check('two quick back presses: close a view, then go back in history', false, 'detail, history');
  await check('two quick back presses: close a modal, then the view under it', true, 'modal, detail');
  return results;
}
