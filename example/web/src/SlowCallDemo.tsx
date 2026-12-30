import { useEffect, useState } from 'react';
import { loadReport } from './bridges/reports';
import { TOUCH_GAP, TOUCH_TARGET } from './touch';

const SECONDS = 5;

/**
 * A bridge call that takes 5 seconds. The clock and the tap counter are plain React
 * state, so they would stop if the call blocked the page.
 */
export function SlowCallDemo() {
  const [status, setStatus] = useState('Not loaded');
  const [loading, setLoading] = useState(false);
  const [tenths, setTenths] = useState(0);
  const [taps, setTaps] = useState(0);

  useEffect(() => {
    if (!loading) return;
    setTenths(0);
    const timer = setInterval(() => setTenths(t => t + 1), 100);
    return () => clearInterval(timer);
  }, [loading]);

  const load = async () => {
    setLoading(true);
    setStatus('Loading...');
    try {
      const report = await loadReport('daily', SECONDS);
      setStatus(`Loaded "${report.id}"`);
    } catch (e) {
      setStatus(e instanceof Error ? e.message : String(e));
    } finally {
      setLoading(false);
    }
  };

  return (
    <>
      <p style={{ color: '#8d99ae', fontSize: 13, marginBottom: 8 }}>
        Java takes {SECONDS} seconds to answer. The page keeps running: scroll it, or tap below.
      </p>
      <p style={{ color: '#edf2f4', fontSize: 13, marginBottom: 8 }}>
        {status} ({(tenths / 10).toFixed(1)} s)
      </p>
      <button onClick={load} disabled={loading} style={{ ...button, background: '#4cc9f0', color: '#0f0f23', opacity: loading ? 0.4 : 1 }}>
        Load report
      </button>
      <button onClick={() => setTaps(n => n + 1)} style={{ ...button, marginTop: TOUCH_GAP, background: 'transparent', color: '#4cc9f0', border: '1px solid #4cc9f0' }}>
        Tapped {taps} times
      </button>
    </>
  );
}

const button = { width: '100%', minHeight: TOUCH_TARGET, border: 'none', borderRadius: 6, fontWeight: 600, fontSize: 13, cursor: 'pointer' } as const;
