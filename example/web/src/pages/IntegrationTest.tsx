import { useEffect, useRef, useState } from 'react';
import {
  addMarker,
  updateMarker,
  removeMarker,
  useMapItems,
  useMapItem,
  useMapGroups,
  useSelfLocation,
  toMGRS,
  toUTM,
  fromMGRS,
  fromUTM,
  formatCoordinate,
  distanceTo,
  useCoordinateFormat,
  getPreference,
  setPreference,
  removePreference,
  setDropdownSize,
  getDropdownSize,
  setNavVisible,
  getNavVisible,
  setItemMeta,
  getItemMeta,
  isNative,
  sendCot,
  sendBroadcast,
  addShape,
  addCircle,
  updateShape,
  removeShape,
  addRoute,
  addWaypoint,
  updateRoute,
  removeRoute,
  startNavigation,
  stopNavigation,
  useNavigationState,
  useContacts,
  useContact,
  useChat,
  useGeofenceAlerts,
  sendMessage,
  getChatHistory,
  getConversations,
  openConversation,
} from '@atak-reactive/sdk';
import { on, off } from '@atak-reactive/sdk';
import { runPreferenceTypeTests } from './preferenceTypes';
import { runCustomBridgeTests } from './customBridge';
import { runAsyncBridgeTests } from './asyncBridge';
import { runGeofenceTests } from './geofence';
import { isBundledPage, runNavLockTests } from './navLock';
import { runBackPressTests } from './backPress';
import { reportLines, summarize, type Phase } from './testPlan';

interface TestResult {
  name: string;
  pass: boolean;
  detail?: string;
}

function log(pass: boolean, name: string, detail?: string) {
  const d = detail ? ` — ${detail}` : '';
  console.log(`INTEGRATION_TEST:${pass ? 'PASS' : 'FAIL'}:${name}${d}`);
}

export function IntegrationTestPage() {
  const items = useMapItems();
  const [trackUid, setTrackUid] = useState<string | null>(null);
  const trackedItem = useMapItem(trackUid ?? '');
  const groups = useMapGroups();
  const location = useSelfLocation();
  const coordFormat = useCoordinateFormat();
  const nav = useNavigationState();
  const contacts = useContacts();
  const [trackContactUid, setTrackContactUid] = useState<string>('');
  const trackedContact = useContact(trackContactUid);
  void trackedContact; // used to verify hook doesn't crash
  const chatMessages = useChat('__test_integration__');
  const geofenceAlerts = useGeofenceAlerts();
  // The geofence tests run across renders, so they read the hooks through refs.
  const itemsRef = useRef(items);
  itemsRef.current = items;
  const alertsRef = useRef(geofenceAlerts);
  alertsRef.current = geofenceAlerts;
  const [results, setResults] = useState<(TestResult & { phase: Phase })[]>([]);
  const testMarkerUid = useRef<string | null>(null);
  const testShapeUid = useRef<string | null>(null);
  const testCircleUid = useRef<string | null>(null);
  const testRouteUid = useRef<string | null>(null);
  const prefTests = useRef<Promise<void> | null>(null);
  const bridgeTests = useRef<Promise<void> | null>(null);
  const asyncTests = useRef<Promise<void> | null>(null);
  const navTests = useRef<Promise<void> | null>(null);
  const dropdownTests = useRef<Promise<void> | null>(null);
  // Drives the banner and the COMPLETE line. phase.current is a ref, so setting
  // it to 'done' alone does not re-render.
  const [done, setDone] = useState(false);
  const phase = useRef<
    | 'setup' | 'verify-stream' | 'verify-update' | 'verify-meta' | 'verify-remove'
    | 'shape-create' | 'shape-verify-stream' | 'shape-update' | 'shape-verify-update' | 'shape-remove' | 'shape-verify-remove'
    | 'circle-create' | 'circle-verify-stream' | 'circle-remove' | 'circle-verify-remove'
    | 'route-create' | 'route-verify-stream' | 'route-update' | 'route-waypoint' | 'route-remove' | 'route-verify-remove'
    | 'contacts-test' | 'chat-test' | 'geofence-test' | 'prefs-test'
    | 'done'
  >('setup');

  // What the contacts phase found, for the expected count (testPlan.ts). Set
  // in that phase's effect; the count is only final once the run is done.
  const contactsSeen = useRef<number | null>(null);

  // Every check goes through here, tagged with its phase, so the final count can
  // be held against TEST_PLAN. Always an updater, never a replacing
  // setResults([...]): that would drop any result recorded before it (#107).
  const addResult = (phase: Phase, r: TestResult) => {
    log(r.pass, r.name, r.detail);
    setResults(prev => [...prev, { ...r, phase }]);
  };

  // Phase 1: Synchronous tests + drop a marker
  useEffect(() => {
    if (phase.current !== 'setup') return;
    phase.current = 'verify-stream';
    const check = (pass: boolean, name: string, detail?: string) =>
      addResult('setup', { name, pass, detail });

    // --- Preference types (#65) ---
    // Independent of the map-item chain below, so it runs alongside it and
    // still reports if that chain stalls.
    // A rejection is recorded as a failure rather than left unhandled: the final
    // phase waits on this promise, and without the catch COMPLETE would never
    // print and integration-test.sh would report a TIMEOUT instead.
    prefTests.current = runPreferenceTypeTests()
      .then(rs => rs.forEach(r => addResult('prefTypes', r)))
      .catch(e => addResult('prefTypes', { name: 'preference type tests ran', pass: false, detail: String(e) }));

    // --- Custom bridge (#81) ---
    // Also independent, and also awaited by the final phase.
    bridgeTests.current = runCustomBridgeTests()
      .then(rs => rs.forEach(r => addResult('customBridge', r)))
      .catch(e => addResult('customBridge', { name: 'custom bridge tests ran', pass: false, detail: String(e) }));

    // --- Async bridge methods (#120) ---
    asyncTests.current = runAsyncBridgeTests()
      .then(rs => rs.forEach(r => addResult('asyncBridge', r)))
      .catch(e => addResult('asyncBridge', { name: 'async bridge tests ran', pass: false, detail: String(e) }));

    // --- Bridge basics ---
    const native = isNative();
    check(native, 'isNative', String(native));

    // --- Markers ---
    const uid = addMarker({ lat: 38.8977, lng: -77.0365, title: 'TEST_MARKER' });
    check(!!uid, 'addMarker returns uid', uid ?? 'null');
    if (uid) {
      testMarkerUid.current = uid;
      setTrackUid(uid);
    }

    // --- Coordinate conversions ---
    const mgrs = toMGRS(38.8977, -77.0365);
    check(mgrs.length > 0, 'toMGRS', mgrs);

    const utm = toUTM(38.8977, -77.0365);
    check(utm.length > 0, 'toUTM', utm);

    const fromMgrs = fromMGRS(mgrs);
    check(fromMgrs !== null && Math.abs(fromMgrs.lat - 38.8977) < 0.01, 'fromMGRS roundtrip',
      fromMgrs ? `${fromMgrs.lat.toFixed(4)}, ${fromMgrs.lng.toFixed(4)}` : 'null');

    const fromUtm = fromUTM(utm);
    check(fromUtm !== null, 'fromUTM', fromUtm ? `${fromUtm.lat.toFixed(4)}, ${fromUtm.lng.toFixed(4)}` : 'null');

    const fmt = formatCoordinate(38.8977, -77.0365);
    check(fmt.length > 0, 'formatCoordinate', fmt);

    const dist = distanceTo({ lat: 38.0, lng: -77.0 }, { lat: 39.0, lng: -77.0 });
    check(dist !== null && dist.distance > 0, 'distanceTo',
      dist ? `${Math.round(dist.distance)}m, ${Math.round(dist.bearing)}°` : 'null');

    check(typeof coordFormat === 'string' && coordFormat.length > 0, 'useCoordinateFormat', coordFormat);

    // --- Preferences ---
    // The callsign is always set. coordinateFormat is not until the user changes
    // it, and this check only passed on it because an absent key read back as
    // undefined rather than null.
    const pref = getPreference('locationCallsign');
    check(typeof pref === 'string' && pref.length > 0, 'getPreference', pref ?? 'null');

    // --- Map groups ---
    check(Array.isArray(groups), 'useMapGroups returns array', `${groups.length} groups`);

    // --- Self location ---
    // May be null on emulator without GPS mock, so just check it doesn't crash
    check(true, 'useSelfLocation no crash', location ? `${location.lat.toFixed(4)}, ${location.lng.toFixed(4)}` : 'null (no GPS)');

    // --- CoT send (single device, just verify no crash) ---
    const cotResult = sendCot({
      uid: 'test-cot-event',
      type: 'a-f-G-U-C',
      lat: 38.8977,
      lng: -77.0365,
      alt: null,
      how: 'h-g-i-g-o',
      time: Date.now(),
      stale: Date.now() + 300000,
      callsign: 'TEST',
      team: 'Cyan',
      detail: {},
    }, 'internal');
    check(cotResult === true, 'sendCot internal', String(cotResult));

    // --- Intent send (just verify no crash) ---
    try {
      sendBroadcast('dev.atakreactive.example.TEST_INTENT', { test: true });
      check(true, 'sendBroadcast no crash');
    } catch (e) {
      check(false, 'sendBroadcast no crash', String(e));
    }

    // --- Preferences write/read roundtrip ---
    const prefKey = 'test.spike1.integration';
    const setPrefResult = setPreference(prefKey, 'test_value');
    check(setPrefResult, 'setPreference returns true', String(setPrefResult));

    const readBack = getPreference(prefKey);
    check(readBack === 'test_value', 'getPreference reads back written value', readBack ?? 'null');

    const removePrefResult = removePreference(prefKey);
    check(removePrefResult, 'removePreference returns true', String(removePrefResult));

    const afterRemove = getPreference(prefKey);
    check(afterRemove === null, 'getPreference returns null after remove', afterRemove ?? 'null');

    // --- Dropdown sizing ---
    // The resize itself is queued on the UI thread (#70). getDropdownSize() must
    // reflect the request straight away, and ATAK must then confirm it with a
    // dropDownSizeChanged event. The size is only restored once that has arrived,
    // so the restore cannot overtake the resize being checked. The event's two
    // checks are awaited by the final phase, so they land before the count.
    dropdownTests.current = new Promise<void>(resolve => {
      const isFull = (s: { width: number; height: number }) =>
        s.width === 1.0 && s.height === 1.0;
      let timer: ReturnType<typeof setTimeout> | undefined;
      let settled = false;
      const settle = (event: TestResult, after: TestResult) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        off('dropDownSizeChanged', onResized);
        addResult('dropdown', event);
        addResult('dropdown', after);
        try { setDropdownSize('half', 'full'); } catch { /* reported above */ }
        resolve();
      };
      const onResized = (s: { width: number; height: number }) => {
        if (!isFull(s)) return;
        const after = getDropdownSize();
        settle(
          { name: 'dropDownSizeChanged after setDropdownSize', pass: true, detail: `${s.width}x${s.height}` },
          { name: 'getDropdownSize after dropDownSizeChanged', pass: isFull(after), detail: `${after.width}x${after.height}` },
        );
      };
      try {
        on('dropDownSizeChanged', onResized);
        timer = setTimeout(() => settle(
          { name: 'dropDownSizeChanged after setDropdownSize', pass: false, detail: 'no event within 2s' },
          { name: 'getDropdownSize after dropDownSizeChanged', pass: false, detail: 'no event to check after' },
        ), 2000);

        setDropdownSize('full', 'full');
        const size = getDropdownSize();
        addResult('dropdown', { name: 'setDropdownSize + getDropdownSize', pass: isFull(size), detail: `${size.width}x${size.height}` });
      } catch (e) {
        addResult('dropdown', { name: 'setDropdownSize + getDropdownSize', pass: false, detail: String(e) });
        settle(
          { name: 'dropDownSizeChanged after setDropdownSize', pass: false, detail: 'not checked: setDropdownSize threw' },
          { name: 'getDropdownSize after dropDownSizeChanged', pass: false, detail: 'not checked: setDropdownSize threw' },
        );
      }
    });

    // --- Nav visibility ---
    try {
      const initialNav = getNavVisible();
      check(typeof initialNav === 'boolean', 'getNavVisible returns boolean', String(initialNav));
    } catch (e) {
      check(false, 'getNavVisible returns boolean', String(e));
    }
    // The hide makes an intent round-trip through ATAK, so wait for it rather
    // than read back after a fixed delay: 200 ms was too short under CI load
    // and failed about half the runs (#105). Awaited by the final phase, so a
    // failure fails the suite. The nav bar is shown again whatever happens.
    navTests.current = (async () => {
      await new Promise(r => setTimeout(r, 0));
      try {
        setNavVisible(false);
        const deadline = Date.now() + 3000;
        let afterHide: boolean;
        do {
          await new Promise(r => setTimeout(r, 50));
          afterHide = getNavVisible();
        } while (afterHide !== false && Date.now() < deadline);
        addResult('nav', { name: 'setNavVisible(false) hides nav', pass: afterHide === false, detail: String(afterHide) });
      } catch (e) {
        addResult('nav', { name: 'setNavVisible(false) hides nav', pass: false, detail: String(e) });
      } finally {
        try { setNavVisible(true); } catch { /* reported above */ }
      }
    })();

    // --- Back button ---
    // Real back presses are made at the end (backPress.tsx). Calling
    // closeDropdown() would close the panel mid-run, so only check it is there.
    check(typeof window._atak?.closeDropdown === 'function', 'bridge has closeDropdown');
    check(typeof window._atak?.setBackHandlerEnabled === 'function',
      'bridge has setBackHandlerEnabled');
  }, []);

  // Phase 2: Verify marker appears in useMapItems stream
  useEffect(() => {
    if (phase.current !== 'verify-stream' || !testMarkerUid.current) return;

    const found = items.find(i => i.uid === testMarkerUid.current);
    if (found) {
      phase.current = 'verify-update';

      addResult('marker', { name: 'useMapItems sees marker', pass: true });

      // Update the marker
      const updated = updateMarker(testMarkerUid.current!, { title: 'UPDATED_MARKER' });
      addResult('marker', { name: 'updateMarker returns true', pass: updated });
    }
  }, [items]);

  // Phase 3: Verify updateMarker reflected in useMapItem
  useEffect(() => {
    if (phase.current !== 'verify-update' || !trackedItem) return;

    if (trackedItem.title === 'UPDATED_MARKER') {
      phase.current = 'verify-meta';

      addResult('marker', { name: 'useMapItem sees update', pass: true, detail: trackedItem.title });

      // Set metadata
      setItemMeta(testMarkerUid.current!, 'test-key', 'test-value');
    }
  }, [trackedItem]);

  // Phase 4: Verify metadata write reflected in stream
  useEffect(() => {
    if (phase.current !== 'verify-meta' || !testMarkerUid.current) return;

    // Check if we can read the metadata back
    const meta = getItemMeta(testMarkerUid.current!, 'test-key');
    if (meta === 'test-value') {
      phase.current = 'verify-remove';

      addResult('marker', { name: 'setItemMeta + getItemMeta', pass: true, detail: meta });

      // Remove the marker
      removeMarker(testMarkerUid.current!);
    }
  }, [items]);

  // Phase 5: Verify marker removal → start shape tests
  useEffect(() => {
    if (phase.current !== 'verify-remove' || !testMarkerUid.current) return;

    const found = items.find(i => i.uid === testMarkerUid.current);
    if (!found) {
      phase.current = 'shape-create';
      addResult('marker', { name: 'removeMarker removes from stream', pass: true });

      // --- Shape: create polygon ---
      const uid = addShape({
        points: [
          { lat: 38.897, lng: -77.036 },
          { lat: 38.898, lng: -77.035 },
          { lat: 38.897, lng: -77.034 },
        ],
        closed: true,
        title: 'TEST_SHAPE',
        strokeColor: '#FFFF0000',
        fillColor: '#3300FF00',
      });
      addResult('shape', { name: 'addShape returns uid', pass: !!uid, detail: uid ?? 'null' });
      if (uid) {
        testShapeUid.current = uid;
        phase.current = 'shape-verify-stream';
      }
    }
  }, [items]);

  // Phase 6: Verify shape appears in stream
  useEffect(() => {
    if (phase.current !== 'shape-verify-stream' || !testShapeUid.current) return;

    const found = items.find(i => i.uid === testShapeUid.current);
    if (found) {
      phase.current = 'shape-update';
      addResult('shape', { name: 'useMapItems sees shape', pass: true, detail: found.type });

      const ok = updateShape(testShapeUid.current!, { strokeColor: '#FF00FF00', title: 'UPDATED_SHAPE' });
      addResult('shape', { name: 'updateShape returns true', pass: ok });
      if (ok) phase.current = 'shape-verify-update';
    }
  }, [items]);

  // Phase 7: Verify shape update in stream
  useEffect(() => {
    if (phase.current !== 'shape-verify-update' || !testShapeUid.current) return;

    const found = items.find(i => i.uid === testShapeUid.current);
    if (found && found.title === 'UPDATED_SHAPE') {
      phase.current = 'shape-remove';
      addResult('shape', { name: 'useMapItems sees shape update', pass: true, detail: found.title });

      removeShape(testShapeUid.current!);
      phase.current = 'shape-verify-remove';
    }
  }, [items]);

  // Phase 8: Verify shape removal
  useEffect(() => {
    if (phase.current !== 'shape-verify-remove' || !testShapeUid.current) return;

    const found = items.find(i => i.uid === testShapeUid.current);
    if (!found) {
      phase.current = 'circle-create';
      addResult('shape', { name: 'removeShape removes from stream', pass: true });

      // --- Circle: create ---
      const uid = addCircle({
        center: { lat: 38.897, lng: -77.036 },
        radius: 500,
        title: 'TEST_CIRCLE',
      });
      addResult('circle', { name: 'addCircle returns uid', pass: !!uid, detail: uid ?? 'null' });
      if (uid) {
        testCircleUid.current = uid;
        phase.current = 'circle-verify-stream';
      }
    }
  }, [items]);

  // Phase 9: Verify circle in stream → remove
  useEffect(() => {
    if (phase.current !== 'circle-verify-stream' || !testCircleUid.current) return;

    const found = items.find(i => i.uid === testCircleUid.current);
    if (found) {
      addResult('circle', { name: 'useMapItems sees circle', pass: true, detail: `radius=${found.radius}` });

      removeShape(testCircleUid.current!);
      phase.current = 'circle-verify-remove';
    }
  }, [items]);

  // Phase 10: Verify circle removal → start route tests
  useEffect(() => {
    if (phase.current !== 'circle-verify-remove' || !testCircleUid.current) return;

    const found = items.find(i => i.uid === testCircleUid.current);
    if (!found) {
      phase.current = 'route-create';
      addResult('circle', { name: 'removeShape(circle) removes from stream', pass: true });

      // --- Route: create ---
      const uid = addRoute({
        waypoints: [
          { lat: 38.88, lng: -77.03 },
          { lat: 38.89, lng: -77.02 },
          { lat: 38.90, lng: -77.01 },
        ],
        title: 'TEST_ROUTE',
        method: 'Driving',
        direction: 'Infil',
      });
      addResult('route', { name: 'addRoute returns uid', pass: !!uid, detail: uid ?? 'null' });
      if (uid) {
        testRouteUid.current = uid;
        phase.current = 'route-verify-stream';
      }
    }
  }, [items]);

  // Phase 11: Verify route in stream → update + waypoint
  useEffect(() => {
    if (phase.current !== 'route-verify-stream' || !testRouteUid.current) return;

    const found = items.find(i => i.uid === testRouteUid.current);
    if (found) {
      addResult('route', { name: 'useMapItems sees route', pass: true, detail: found.routeMethod ?? '' });

      const upOk = updateRoute(testRouteUid.current!, { title: 'UPDATED_ROUTE' });
      addResult('route', { name: 'updateRoute returns true', pass: upOk });

      const wpOk = addWaypoint(testRouteUid.current!, { lat: 38.91, lng: -77.0 });
      addResult('route', { name: 'addWaypoint returns true', pass: wpOk });

      // Navigation: start then immediately stop (just verify bridge calls work)
      const navStart = startNavigation(testRouteUid.current!);
      addResult('route', { name: 'startNavigation returns true', pass: navStart });

      const navStop = stopNavigation();
      addResult('route', { name: 'stopNavigation returns true', pass: navStop });

      // Remove route
      removeRoute(testRouteUid.current!);
      phase.current = 'route-verify-remove';
    }
  }, [items]);

  // Phase 12: Verify route removal → start contacts tests
  useEffect(() => {
    if (phase.current !== 'route-verify-remove' || !testRouteUid.current) return;

    const found = items.find(i => i.uid === testRouteUid.current);
    if (!found) {
      addResult('route', { name: 'removeRoute removes from stream', pass: true });

      // Navigation state check (should be inactive after stopNavigation)
      addResult('route', {
        name: 'useNavigationState returns state',
        pass: typeof nav.active === 'boolean',
        detail: `active=${nav.active}`,
      });

      phase.current = 'contacts-test';
    }
  }, [items]);

  // Phase 13: Contacts tests
  useEffect(() => {
    if (phase.current !== 'contacts-test') return;
    phase.current = 'chat-test';
    contactsSeen.current = contacts.length;

    // useContacts returns array (may be empty on emulator with no peers)
    addResult('contacts', {
      name: 'useContacts returns array',
      pass: Array.isArray(contacts),
      detail: `${contacts.length} contacts`,
    });

    // If contacts exist, verify data shape
    if (contacts.length > 0) {
      const first = contacts[0]!;
      const hasShape = typeof first.uid === 'string'
        && typeof first.name === 'string'
        && typeof first.status === 'string'
        && typeof first.type === 'string';
      addResult('contacts', {
        name: 'contact data shape valid',
        pass: hasShape,
        detail: `${first.name} (${first.status}, ${first.team ?? 'no team'})`,
      });

      // Track the first contact with useContact
      setTrackContactUid(first.uid);
      addResult('contacts', {
        name: 'useContact tracks contact',
        pass: true,
        detail: `tracking ${first.uid}`,
      });
    } else {
      addResult('contacts', {
        name: 'contact data shape valid',
        pass: true,
        detail: 'skipped (no contacts on device)',
      });
    }
    // phase.current is a dep in its own right: as `contacts.length > 0 ? 'ready'
    // : phase.current` the dep sat at 'ready' whenever contacts were already
    // there (a fresh ATAK on CI), so reaching contacts-test never re-ran this
    // effect and the run stalled before COMPLETE (#105).
  }, [contacts.length > 0, phase.current]);

  // Phase 14: Chat tests
  useEffect(() => {
    if (phase.current !== 'chat-test') return;
    phase.current = 'geofence-test';

    // useChat returns array (empty for test conversation)
    addResult('chat', {
      name: 'useChat returns array',
      pass: Array.isArray(chatMessages),
      detail: `${chatMessages.length} messages`,
    });

    // getChatHistory returns array
    try {
      const history = getChatHistory('__test_integration__', 10);
      addResult('chat', {
        name: 'getChatHistory returns array',
        pass: Array.isArray(history),
        detail: `${history.length} messages`,
      });
    } catch (e) {
      addResult('chat', { name: 'getChatHistory returns array', pass: false, detail: String(e) });
    }

    // getConversations returns array
    try {
      const convos = getConversations();
      addResult('chat', {
        name: 'getConversations returns array',
        pass: Array.isArray(convos),
        detail: `${convos.length} conversations`,
      });
    } catch (e) {
      addResult('chat', { name: 'getConversations returns array', pass: false, detail: String(e) });
    }

    // sendMessage does not crash (send to non-existent conversation, just bridge test)
    try {
      sendMessage('__test_integration__', 'integration test message');
      addResult('chat', { name: 'sendMessage no crash', pass: true });
    } catch (e) {
      addResult('chat', { name: 'sendMessage no crash', pass: false, detail: String(e) });
    }

    // openConversation does not crash
    try {
      openConversation('__test_nonexistent__');
      addResult('chat', { name: 'openConversation no crash', pass: true });
    } catch (e) {
      addResult('chat', { name: 'openConversation no crash', pass: false, detail: String(e) });
    }
  }, [phase.current === 'chat-test' ? 'run' : '']);

  // Phase 15: Geofence tests → preference types → done
  useEffect(() => {
    if (phase.current !== 'geofence-test') return;
    phase.current = 'prefs-test';

    // useGeofenceAlerts returns array (empty: the test fence is not created yet)
    addResult('geofence', {
      name: 'useGeofenceAlerts returns array',
      pass: Array.isArray(geofenceAlerts),
      detail: `${geofenceAlerts.length} alerts`,
    });

    const geofenceTests = runGeofenceTests({
      items: () => itemsRef.current,
      alerts: () => alertsRef.current,
    })
      .then(rs => rs.forEach(r => addResult('geofence', r)))
      .catch(e => addResult('geofence', { name: 'geofence tests ran', pass: false, detail: String(e) }));

    // Wait for the geofence tests, and the preference type, custom bridge, async bridge,
    // dropdown and nav visibility tests started in phase 1, then the
    // navigation lock, then the back presses, then the final count
    Promise.all([geofenceTests, prefTests.current, bridgeTests.current, asyncTests.current, dropdownTests.current, navTests.current]).then(async () => {
      if (isBundledPage()) {
        try {
          (await runNavLockTests()).forEach(r => addResult('navLock', r));
        } catch (e) {
          addResult('navLock', { name: 'navigation lock tests ran', pass: false, detail: String(e) });
        }
      }
      try {
        (await runBackPressTests()).forEach(r => addResult('backPress', r));
      } catch (e) {
        addResult('backPress', { name: 'back press tests ran', pass: false, detail: String(e) });
      }
      phase.current = 'done';
      setDone(true);
    });
  }, [phase.current === 'geofence-test' ? 'run' : '']);

  const summary = summarize(results, { contacts: contactsSeen.current, bundled: isBundledPage() });
  const { passed, total } = summary;
  const failed = total - passed;
  // Phases that recorded a different number of results than TEST_PLAN says.
  const offCount = summary.phases.filter(p => p.ran !== p.expected);
  const ok = failed === 0 && offCount.length === 0;

  // Logged from the render that shows the final count, so it covers every result
  // added before setDone, including the preference tests'. Each phase's count
  // goes out before COMPLETE, which integration-test.sh waits for, and is held
  // against TEST_PLAN there (#107).
  useEffect(() => {
    if (!done) return;
    reportLines(summary).forEach(line => console.log(line));
  }, [done]);

  return (
    <div>
      <div style={{
        display: 'flex', justifyContent: 'space-between', alignItems: 'center',
        padding: '10px 12px', marginBottom: 12, borderRadius: 8,
        background: done
          ? (ok ? '#1a3a2a' : '#3a1a1a')
          : '#16213e',
      }}>
        <span style={{ color: '#edf2f4', fontSize: 14, fontWeight: 600 }}>
          {!done ? 'Running...'
            : failed > 0 ? `${failed} Failed`
            : offCount.length > 0
              ? `Count off: ${offCount.map(p => `${p.phase} ${p.ran}/${p.expected}`).join(', ')}`
              : 'All Passed'}
        </span>
        <span style={{
          fontSize: 20, fontWeight: 700,
          color: !done ? '#8d99ae'
            : ok ? '#4ade80' : '#f87171',
        }}>
          {passed}/{total}
        </span>
      </div>
      {results.map((r, i) => (
        <div key={i} style={{
          padding: '6px 10px', marginBottom: 3, borderRadius: 4,
          background: r.pass ? '#1a3a2a' : '#3a1a1a',
          color: r.pass ? '#4ade80' : '#f87171',
          fontSize: 12,
        }}>
          {r.pass ? 'PASS' : 'FAIL'}: {r.name}{r.detail ? ` — ${r.detail}` : ''}
        </div>
      ))}
      {!done && phase.current !== 'setup' && (
        <div style={{ color: '#555', padding: '8px 0', fontSize: 12 }}>
          Phase: {phase.current}...
        </div>
      )}
    </div>
  );
}
