import type { NativeBridge } from '../types';
import { mockBridge } from '../mock';

function getBridge(): NativeBridge {
  return window._atak ?? mockBridge;
}

/**
 * Create a map group.
 *
 * `true` means this plugin had not already created that name, the parent was found, and
 * the group was queued to be added; `getMapGroups()` straight afterwards can be without
 * it. A clash with a group ATAK already has still returns `true`. A parent must
 * already be on the map, so creating a parent and its child back to back can return
 * `false` for the child.
 */
export function createMapGroup(name: string, parent?: string): boolean {
  return getBridge().createMapGroup(name, parent ?? '') === 'true';
}

/**
 * Remove a map group this plugin created.
 *
 * `true` means the group was found and the change was queued, not that it has been
 * applied. `getMapGroups()` can still list it.
 */
export function removeMapGroup(name: string): boolean {
  return getBridge().removeMapGroup(name) === 'true';
}

/**
 * Show or hide a group and its children. `true` means the group was found and the
 * change was queued, not that it has been applied.
 */
export function setGroupVisible(name: string, visible: boolean): boolean {
  return getBridge().setGroupVisible(name, String(visible)) === 'true';
}
