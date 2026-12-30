import type { MapItemData, MapGroupData, MarkerIconOptions, NativeBridge } from '../types';
import { mockBridge } from '../mock';

function getBridge(): NativeBridge {
  return window._atak ?? mockBridge;
}

export function getMapItemsSnapshot(): MapItemData[] {
  const raw = getBridge().getMapItemsSnapshot();
  if (raw === '[]' || raw === 'null') return [];
  return JSON.parse(raw) as MapItemData[];
}

export function getMapItem(uid: string): MapItemData | null {
  const raw = getBridge().getMapItem(uid);
  if (raw === 'null') return null;
  return JSON.parse(raw) as MapItemData;
}

export function getMapGroups(): MapGroupData[] {
  const raw = getBridge().getMapGroups();
  if (raw === '[]' || raw === 'null') return [];
  return JSON.parse(raw) as MapGroupData[];
}

export function getPluginMarkers(): MapItemData[] {
  const raw = getBridge().getPluginMarkers();
  if (raw === '[]' || raw === 'null') return [];
  return JSON.parse(raw) as MapItemData[];
}

export function startMapItemStream(): void {
  getBridge().startMapItemStream();
}

export function stopMapItemStream(): void {
  getBridge().stopMapItemStream();
}

/**
 * Write string metadata on any map item.
 *
 * `true` means the item was found and the write was queued, not that it has been
 * applied: `getItemMeta()` straight afterwards can still return the old value.
 * `useMapItems()` updates once the write has landed, so read the value again then.
 * Returns `false` for an item that is not on the map, which includes one whose
 * `addMarker()` is still queued.
 */
export function setItemMeta(uid: string, key: string, value: string): boolean {
  return getBridge().setItemMeta(uid, key, value) === 'true';
}

/**
 * Write numeric metadata on any map item. Queued like `setItemMeta()`: `true` means
 * accepted, not applied. Reading the value back with `getItemMeta()` throws in Java
 * (#130).
 */
export function setItemMetaDouble(uid: string, key: string, value: number): boolean {
  return getBridge().setItemMetaDouble(uid, key, value) === 'true';
}

/**
 * Write boolean metadata on any map item. Queued like `setItemMeta()`: `true` means
 * accepted, not applied. Reading the value back with `getItemMeta()` throws in Java
 * (#130).
 */
export function setItemMetaBool(uid: string, key: string, value: boolean): boolean {
  return getBridge().setItemMetaBool(uid, key, value) === 'true';
}

/**
 * Read string metadata from any map item. Does not wait for queued writes, so it can
 * return the old value straight after `setItemMeta()`. For a value stored as a
 * double or boolean, such as one written with `setItemMetaDouble()` or
 * `setItemMetaBool()`, it throws in Java (#130).
 */
export function getItemMeta(uid: string, key: string): string | null {
  const raw = getBridge().getItemMeta(uid, key);
  if (raw === 'null') return null;
  return raw;
}

/**
 * Set or change a marker's icon.
 *
 * `true` means the marker was found and the change was queued, not that it has been
 * applied. `useMapItems()` updates once it has.
 */
export function setMarkerIcon(uid: string, options: MarkerIconOptions): boolean {
  return getBridge().setMarkerIcon(uid, JSON.stringify(options)) === 'true';
}
