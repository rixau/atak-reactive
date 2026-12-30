import type {
  GeoPoint,
  MarkerOptions,
  MarkerUpdateOptions,
  NativeBridge,
  SelfLocation,
} from '../types';
import { mockBridge } from '../mock';

declare const __SDK_VERSION__: string;
export const SDK_VERSION: string = typeof __SDK_VERSION__ !== 'undefined' ? __SDK_VERSION__ : '0.0.0';

let versionChecked = false;

function getBridge(): NativeBridge {
  const bridge = window._atak ?? mockBridge;

  if (!versionChecked) {
    const bridgeVersion = bridge.getBridgeVersion?.() ?? 'unknown';
    // The mock answers until the native bridge injects window._atak, which can
    // land after the first SDK call. Latching on a mock answer would mean the
    // real bridge's version is never checked for the whole session.
    if (bridgeVersion !== 'mock') versionChecked = true;
    if (bridgeVersion !== SDK_VERSION && bridgeVersion !== 'unknown' && bridgeVersion !== 'mock') {
      // The ATAK build is named when the bridge can report it: the AAR is
      // published per-ATAK-version, so the wrong artifact for the project is a
      // failure the version number alone does not describe.
      const atak = bridge.getBridgeAtakVersion?.();
      console.warn(
        `[atak-reactive] Version mismatch: SDK ${SDK_VERSION}, bridge ${bridgeVersion}` +
        `${atak ? ` (built against ATAK ${atak})` : ''}. ` +
        `Run 'npx @atak-reactive/cli init' to sync.`,
      );
    }
  }

  return bridge;
}

export function isNative(): boolean {
  return typeof window._atak !== 'undefined';
}

export function getSelfLocation(): SelfLocation | null {
  const raw = getBridge().getSelfLocation();
  if (raw === 'null') return null;
  return JSON.parse(raw) as SelfLocation;
}

export function getMapCenter(): GeoPoint | null {
  const raw = getBridge().getMapCenter();
  if (raw === 'null') return null;
  return JSON.parse(raw) as GeoPoint;
}

const managedUids = new Set<string>();

/**
 * Create a marker and return its UID.
 *
 * The marker is added to the map shortly after this returns, so `getMapItem(uid)`
 * straight afterwards can be `null`. `updateMarker()` and `removeMarker()` already
 * work on it. `useMapItems()` updates once it is on the map.
 */
export function addMarker(options: MarkerOptions): string | null {
  const raw = getBridge().addMarker(JSON.stringify(options));
  if (raw === 'null') return null;
  managedUids.add(raw);
  return raw;
}

/**
 * Update a marker's title, type, position or icon.
 *
 * `true` means the marker was found and the change was queued, not that it has been
 * applied. `useMapItems()` updates once it has.
 */
export function updateMarker(
  uid: string,
  options: MarkerUpdateOptions,
): boolean {
  return getBridge().updateMarker(uid, JSON.stringify(options)) === 'true';
}

/**
 * Remove a marker from the map.
 *
 * `true` means the marker was found and the change was queued, not that it has been
 * applied. `useMapItems()` updates once it has.
 */
export function removeMarker(uid: string): boolean {
  managedUids.delete(uid);
  return getBridge().removeMarker(uid) === 'true';
}

export function getManagedUids(): ReadonlySet<string> {
  return managedUids;
}

/**
 * Pan the map camera. The move is queued and then animated, so `getMapCenter()`
 * straight afterwards can return the old center.
 */
export function panTo(lat: number, lng: number, zoom?: number): void {
  getBridge().panTo(lat, lng, zoom ?? 0);
}

export function getPreference(key: string): string | null {
  const raw = getBridge().getPreference(key);
  if (raw === 'null') return null;
  return raw;
}

/** Write an ATAK preference. Applied before this returns: `getPreference()` sees it. */
export function setPreference(key: string, value: string): boolean {
  const raw = getBridge().setPreference(key, value);
  return raw === 'true';
}

/** Remove an ATAK preference. Applied before this returns: `getPreference()` sees it. */
export function removePreference(key: string): boolean {
  const raw = getBridge().removePreference(key);
  return raw === 'true';
}
