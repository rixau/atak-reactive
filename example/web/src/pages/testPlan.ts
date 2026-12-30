// How many results each part of the Test page (IntegrationTest.tsx) must report
// (#107). integration-test.sh fails a run whose count for any phase differs, so
// a check that silently stops being recorded fails the run instead of leaving a
// smaller N/N that still passes.
//
// No imports: scripts/test/integration-test.test.sh loads this file in plain
// Node (type stripping) to build its logcat fixtures.

/** What the page found on the device, where that changes how many checks run. */
export interface DeviceFacts {
  /** Contacts the contacts phase saw, or null if that phase never ran. */
  contacts: number | null;
  /** Whether the page is the APK's bundled one; the navigation lock is off otherwise. */
  bundled: boolean;
}

/**
 * Every phase, in run order, with the number of results it records. A phase
 * that never runs still appears in the report, with nothing ran.
 */
export const TEST_PLAN = {
  // Phase 1's synchronous checks.
  setup: () => 21,
  // setDropdownSize, then the dropDownSizeChanged event and the size after it.
  dropdown: () => 3,
  nav: () => 1,
  // preferenceTypes.ts, customBridge.ts and asyncBridge.ts. A run that throws
  // records a single failure instead, which also comes up short.
  prefTypes: () => 16,
  customBridge: () => 5,
  asyncBridge: () => 5,
  // Phases 2-12.
  marker: () => 5,
  shape: () => 5,
  circle: () => 3,
  route: () => 8,
  // "useContact tracks contact" runs only when there is a contact to track.
  contacts: (f: DeviceFacts) => (f.contacts ? 3 : 2),
  chat: () => 5,
  geofence: () => 4,
  // navLock.ts
  navLock: (f: DeviceFacts) => (f.bundled ? 6 : 0),
  // backPress.tsx, last: it needs the panel to itself.
  backPress: () => 2,
} satisfies Record<string, (f: DeviceFacts) => number>;

export type Phase = keyof typeof TEST_PLAN;

export interface PhaseCount {
  phase: Phase;
  ran: number;
  expected: number;
}

export interface Summary {
  passed: number;
  total: number;
  expected: number;
  phases: PhaseCount[];
}

/** Counts results per phase against the plan. */
export function summarize(
  results: readonly { phase: Phase; pass: boolean }[],
  facts: DeviceFacts,
): Summary {
  const phases = (Object.keys(TEST_PLAN) as Phase[]).map(phase => ({
    phase,
    ran: results.filter(r => r.phase === phase).length,
    expected: TEST_PLAN[phase](facts),
  }));
  return {
    passed: results.filter(r => r.pass).length,
    total: results.length,
    expected: phases.reduce((n, p) => n + p.expected, 0),
    phases,
  };
}

/**
 * The lines logged at the end of a run, one per phase and then COMPLETE.
 * COMPLETE keeps "<passed>/<total>" as its first N/M, which is what older
 * parsers read.
 */
export function reportLines(s: Summary): string[] {
  return [
    ...s.phases.map(p => `INTEGRATION_TEST:PHASE:${p.phase}:${p.ran}/${p.expected}`),
    `INTEGRATION_TEST:COMPLETE:${s.passed}/${s.total} passed, ${s.expected} expected`,
  ];
}
