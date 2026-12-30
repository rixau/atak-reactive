// End-to-end check for part 3 of #94: in a release build another site cannot load
// in the panel, where it could call the bridge. The other site is a server inside
// the plugin (OtherSite.java) that records what reaches it. Only for bundled pages:
// in a debug build the lock is off and the navigation below would leave the page.
//
// If the lock breaks, that navigation can replace this page, and the run then fails
// with a TIMEOUT rather than with a failed check.

interface Result {
  name: string;
  pass: boolean;
  detail?: string;
}

interface OtherSite {
  startOtherSite(): number;
  otherSiteHits(): string;
  stopOtherSite(): void;
}

const ACTIVATION_TIMEOUT_MS = 10_000;
/** How long a load that should be blocked gets to reach the site. */
const ARRIVAL_MS = 1000;

const sleep = (ms: number) => new Promise(r => setTimeout(r, ms));

/** Whether the page comes from the APK's assets, as in a release build. */
export const isBundledPage = () => location.origin === 'https://appassets.androidplatform.net';

export async function runNavLockTests(): Promise<Result[]> {
  const bridge = window._example as unknown as OtherSite;
  const port = bridge.startOtherSite();
  if (port < 0) throw new Error('the other site did not start');
  const site = `http://127.0.0.1:${port}`;
  const arrived = (path: string) => bridge.otherSiteHits().split('\n').includes(path);
  const results: Result[] = [];
  const added: HTMLElement[] = [];
  const add = <T extends HTMLElement>(el: T): T => {
    el.style.display = 'none';
    added.push(el);
    return document.body.appendChild(el);
  };
  const blocked = async (name: string, path: string, load: (url: string) => void) => {
    load(site + path);
    await sleep(ARRIVAL_MS);
    results.push({ name, pass: !arrived(path), detail: arrived(path) ? 'it arrived' : 'blocked' });
  };

  try {
    // First, so a site nothing can reach does not pass as everything blocked.
    await fetch(`${site}/fetch`).catch(() => undefined);
    results.push({ name: 'fetch to another site arrives', pass: arrived('/fetch') });

    const csp = (await fetch(location.href)).headers.get('content-security-policy') ?? 'none';
    results.push({
      name: 'bundled page limits frames and forms',
      pass: csp.includes('frame-src') && csp.includes('form-action'),
      detail: csp,
    });

    await blocked('iframe of another site is blocked', '/iframe', url => {
      add(document.createElement('iframe')).src = url;
    });

    // The headers WebView's own document loads carry, which is how the lock knows
    // them when no policy of ours covers the page that makes them.
    await blocked('document request to another site is blocked', '/document', url => {
      fetch(url, { headers: { Accept: 'text/html', 'Upgrade-Insecure-Requests': '1' } })
        .catch(() => undefined);
    });

    await blocked('form post to another site is blocked', '/form', url => {
      const form = add(document.createElement('form'));
      form.method = 'post';
      form.action = url;
      form.submit();
    });

    // Soon after a tap this would open the browser instead, over ATAK.
    const deadline = Date.now() + ACTIVATION_TIMEOUT_MS;
    while (navigator.userActivation?.isActive && Date.now() < deadline) await sleep(100);
    // Opened there anyway, it covers this page before it reaches the site.
    let covered = false;
    const onVisibility = () => { covered ||= document.visibilityState === 'hidden'; };
    document.addEventListener('visibilitychange', onVisibility);
    location.href = `${site}/navigation`;
    await sleep(ARRIVAL_MS * 2);
    document.removeEventListener('visibilitychange', onVisibility);
    results.push({
      name: 'navigation to another site is blocked',
      pass: !covered && !arrived('/navigation'),
      detail: covered ? 'another app opened' : arrived('/navigation') ? 'it arrived' : 'blocked',
    });
  } finally {
    added.forEach(el => el.remove());
    bridge.stopOtherSite();
  }
  return results;
}
