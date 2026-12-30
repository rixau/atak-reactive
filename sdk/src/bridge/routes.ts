import type {
  RouteOptions,
  RouteUpdateOptions,
  WaypointOptions,
  NavigationState,
  NativeBridge,
  MapItemData,
} from '../types';
import { mockBridge } from '../mock';
import { on, off } from '../events';

function getBridge(): NativeBridge {
  return window._atak ?? mockBridge;
}

const managedRouteUids = new Set<string>();

/**
 * Create a route and return its UID. The route is added to the map shortly after this
 * returns; `useMapItems()` updates once it is there.
 */
export function addRoute(options: RouteOptions): string | null {
  const raw = getBridge().addRoute(JSON.stringify(options));
  if (raw === 'null') return null;
  managedRouteUids.add(raw);
  return raw;
}

/**
 * Update a route's title, color, method or direction.
 *
 * `true` means the route was found and the change was queued, not that it has been
 * applied. `useMapItems()` updates once it has.
 */
export function updateRoute(
  uid: string,
  options: RouteUpdateOptions,
): boolean {
  return getBridge().updateRoute(uid, JSON.stringify(options)) === 'true';
}

/**
 * Add a waypoint to a route.
 *
 * `true` means the route was found and the change was queued, not that it has been
 * applied. `useMapItems()` updates once it has.
 */
export function addWaypoint(
  routeUid: string,
  options: WaypointOptions,
): boolean {
  return (
    getBridge().addWaypoint(routeUid, JSON.stringify(options)) === 'true'
  );
}

/**
 * Remove a waypoint from a route.
 *
 * `true` means the route was found and the change was queued. It is also `true` when
 * the route has no such waypoint.
 */
export function removeWaypoint(
  routeUid: string,
  waypointUid: string,
): boolean {
  return getBridge().removeWaypoint(routeUid, waypointUid) === 'true';
}

/**
 * Remove a route and its waypoints.
 *
 * `true` means the route was found and the change was queued, not that it has been
 * applied. `useMapItems()` updates once it has.
 */
export function removeRoute(uid: string): boolean {
  managedRouteUids.delete(uid);
  return getBridge().removeRoute(uid) === 'true';
}

/**
 * Start navigating a route.
 *
 * `true` means the route was found and the start was queued, so `getNavigationState()`
 * straight afterwards can still be inactive. `useNavigationState()` updates once
 * navigation has started.
 */
export function startNavigation(
  routeUid: string,
  options?: { startIndex?: number },
): boolean {
  return (
    getBridge().startNavigation(routeUid, JSON.stringify(options ?? {})) ===
    'true'
  );
}

/**
 * Stop active navigation. The stop is queued, so `getNavigationState()` straight
 * afterwards can still be active. `useNavigationState()` updates once it has stopped.
 */
export function stopNavigation(): boolean {
  return getBridge().stopNavigation() === 'true';
}

export function getManagedRouteUids(): ReadonlySet<string> {
  return managedRouteUids;
}

export function getPluginRoutes(): MapItemData[] {
  const raw = getBridge().getPluginRoutes();
  if (raw === '[]') return [];
  return JSON.parse(raw) as MapItemData[];
}

export function getNavigationState(): NavigationState {
  const raw = getBridge().getNavigationState();
  return JSON.parse(raw) as NavigationState;
}

export function onNavigationStateChanged(
  cb: (state: NavigationState) => void,
): () => void {
  const listener = (state: NavigationState) => cb(state);
  on('navigationStateChanged', listener);
  return () => off('navigationStateChanged', listener);
}
