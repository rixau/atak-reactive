import {
  addCircle,
  addMarker,
  createGeofence,
  removeGeofence,
  removeMarker,
  removeShape,
  updateMarker,
  type GeofenceAlertData,
} from '@atak-reactive/sdk';

// End-to-end check for #103: a marker moved into a fenced circle must raise an
// alert that reaches useGeofenceAlerts(). ATAK checks its fences every 2 s.

interface Result {
  name: string;
  pass: boolean;
  detail?: string;
}

/** The page's hooks, read at the moment of the call. */
interface Hooks {
  items: () => readonly { uid: string }[];
  alerts: () => readonly GeofenceAlertData[];
}

const CENTER = { lat: 38.897, lng: -77.036 };
const OUTSIDE = { lat: 38.907, lng: -77.036 }; // about 1.1 km north
const RADIUS_M = 200;
// Long enough for ATAK to start watching the fence, or to check it once.
const MOVE_MS = 5000;
const MOVES = 5;

async function waitFor(cond: () => boolean, ms: number): Promise<boolean> {
  const deadline = Date.now() + ms;
  while (!cond()) {
    if (Date.now() > deadline) return false;
    await new Promise(r => setTimeout(r, 100));
  }
  return true;
}

/** Always three results, and nothing left on the map. */
export async function runGeofenceTests({ items, alerts }: Hooks): Promise<Result[]> {
  const results: Result[] = [];
  const fence = addCircle({ center: CENTER, radius: RADIUS_M, title: 'TEST_GEOFENCE_CIRCLE' });
  const marker = addMarker({ ...OUTSIDE, title: 'TEST_GEOFENCE_MARKER' });
  try {
    // Items are added on ATAK's UI thread, and createGeofence does nothing for
    // a shape that is not on the map yet.
    const onMap = !!fence && !!marker && await waitFor(
      () => [fence, marker].every(uid => items().some(i => i.uid === uid)), 5000);

    try {
      if (onMap) createGeofence({ shapeUid: fence, trigger: 'both', monitoredTypes: 'all' });
      results.push({
        name: 'createGeofence no crash',
        pass: onMap,
        detail: onMap ? `on ${fence}` : 'test circle and marker never reached the map',
      });
    } catch (e) {
      results.push({ name: 'createGeofence no crash', pass: false, detail: String(e) });
    }

    // ATAK starts watching a moment after createGeofence returns, and takes
    // wherever the marker is then as its starting side. Moving in and out until
    // an entry is reported does not depend on how long that takes.
    const entry = () => alerts().find(a =>
      a.fenceUid === fence && a.itemUid === marker && a.entered);
    if (onMap) {
      await waitFor(() => false, MOVE_MS);
      for (let i = 0; i < MOVES && !entry(); i++) {
        updateMarker(marker, i % 2 === 0 ? CENTER : OUTSIDE);
        await waitFor(() => !!entry(), MOVE_MS);
      }
    }
    const alert = entry();
    results.push({
      name: 'geofence entry reaches useGeofenceAlerts',
      pass: !!alert && Math.abs(alert.lat - CENTER.lat) < 0.001,
      detail: alert
        ? `entered at ${alert.lat.toFixed(4)}, ${alert.lng.toFixed(4)}`
        : `no entry alert (${alerts().length} alerts in all)`,
    });
  } finally {
    try {
      if (fence) removeGeofence(fence);
      results.push({ name: 'removeGeofence no crash', pass: !!fence });
    } catch (e) {
      results.push({ name: 'removeGeofence no crash', pass: false, detail: String(e) });
    }
    if (marker) removeMarker(marker);
    if (fence) removeShape(fence);
  }
  return results;
}
