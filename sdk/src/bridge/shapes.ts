import type {
  ShapeOptions,
  CircleOptions,
  EllipseOptions,
  RectangleOptions,
  ShapeUpdateOptions,
  NativeBridge,
  MapItemData,
} from '../types';
import { mockBridge } from '../mock';

function getBridge(): NativeBridge {
  return window._atak ?? mockBridge;
}

const managedShapeUids = new Set<string>();

/**
 * Create a shape and return its UID. The shape is added to the map shortly after this
 * returns; `useMapItems()` updates once it is there.
 */
export function addShape(options: ShapeOptions): string | null {
  const raw = getBridge().addShape(JSON.stringify(options));
  if (raw === 'null') return null;
  managedShapeUids.add(raw);
  return raw;
}

/**
 * Create a circle and return its UID. The circle is added to the map shortly after this
 * returns; `useMapItems()` updates once it is there.
 */
export function addCircle(options: CircleOptions): string | null {
  const raw = getBridge().addCircle(JSON.stringify(options));
  if (raw === 'null') return null;
  managedShapeUids.add(raw);
  return raw;
}

/**
 * Create an ellipse and return its UID. The ellipse is added to the map shortly after this
 * returns; `useMapItems()` updates once it is there.
 */
export function addEllipse(options: EllipseOptions): string | null {
  const raw = getBridge().addEllipse(JSON.stringify(options));
  if (raw === 'null') return null;
  managedShapeUids.add(raw);
  return raw;
}

/**
 * Create a rectangle and return its UID. The rectangle is added to the map shortly after this
 * returns; `useMapItems()` updates once it is there.
 */
export function addRectangle(options: RectangleOptions): string | null {
  const raw = getBridge().addRectangle(JSON.stringify(options));
  if (raw === 'null') return null;
  managedShapeUids.add(raw);
  return raw;
}

/**
 * Update a shape's geometry, style or title.
 *
 * `true` means the shape was found and the change was queued, not that it has been
 * applied. `useMapItems()` updates once it has.
 */
export function updateShape(
  uid: string,
  options: ShapeUpdateOptions,
): boolean {
  return getBridge().updateShape(uid, JSON.stringify(options)) === 'true';
}

/**
 * Remove a shape from the map.
 *
 * `true` means the shape was found and the change was queued, not that it has been
 * applied. `useMapItems()` updates once it has.
 */
export function removeShape(uid: string): boolean {
  managedShapeUids.delete(uid);
  return getBridge().removeShape(uid) === 'true';
}

export function getManagedShapeUids(): ReadonlySet<string> {
  return managedShapeUids;
}

export function getPluginShapes(): MapItemData[] {
  const raw = getBridge().getPluginShapes();
  if (raw === '[]') return [];
  return JSON.parse(raw) as MapItemData[];
}
