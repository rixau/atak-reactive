/**
 * Test kit for CLI integration tests.
 *
 * Runs the real built CLI against a throwaway project, with `adb`, `gradlew` and
 * `npx` replaced by stubs on PATH that record every invocation. No device, no
 * emulator, no Android SDK: the commands' sequencing and arguments are what is
 * under test.
 */
import { mkdtempSync, mkdirSync, writeFileSync, readFileSync, existsSync, utimesSync } from 'fs';
import { join, dirname } from 'path';
import { tmpdir } from 'os';
import { spawnSync } from 'child_process';
import { fileURLToPath } from 'url';
import { createServer, type Server } from 'net';
import { holdPort, releasePort } from './commands/preflight.js';

const HERE = dirname(fileURLToPath(import.meta.url));
export const CLI_ENTRY = join(HERE, '..', 'dist', 'index.cjs');

/**
 * The version the BUILT cli reports. Not utils.CLI_VERSION — that is injected at
 * build time, so importing it from source under vitest yields the '0.0.0' fallback
 * and would not match what dist/index.cjs actually compares against.
 */
export const BUILT_CLI_VERSION: string = JSON.parse(
  readFileSync(join(HERE, '..', 'package.json'), 'utf-8'),
).version;

/*
 * Dev server ports for tests.
 *
 * A port that is free when picked must still be free when the CLI's preflight
 * binds it, or the CLI correctly aborts with "Port N is already in use" and the
 * test fails on whatever it asserts next. Two things could take it in between:
 *
 *  - The kernel. Random ports used to come from 41000-48999, inside Linux's
 *    ephemeral range (32768-60999), which the kernel hands to every outbound
 *    connection on the machine. These ports sit below it, and below macOS's
 *    (49152-65535), so nothing is ever assigned one implicitly.
 *  - Another test process (a parallel test file, or a second vitest run). Each
 *    module instance claims a block of BLOCK_SIZE ports by binding that block's
 *    lock port and keeping it bound until the process exits, so no two
 *    processes ever hand out the same port. The kernel releases the lock if the
 *    process dies, so nothing goes stale.
 *
 * Ports in the block that something on the machine is already listening on are
 * skipped up front.
 */
const PORT_BASE = 20000; // claimed ports: 20000-29999
const BLOCK_SIZE = 100;
const BLOCK_COUNT = 100;
const LOCK_BASE = 10000; // lock ports: 10000-10099, one per block

/**
 * Bind a lock port on one fixed address, with no fallback. holdPort's :: then
 * 0.0.0.0 fallback is wrong here: on macOS a 0.0.0.0 bind can succeed while
 * another process holds ::, and both would claim the same block.
 */
function bindLock(port: number): Promise<Server | null> {
  return new Promise((resolve) => {
    const server = createServer((socket) => socket.destroy());
    server.once('error', () => resolve(null));
    server.once('listening', () => resolve(server));
    server.listen(port, '127.0.0.1');
  });
}

async function claimPortBlock(): Promise<number[]> {
  for (let block = 0; block < BLOCK_COUNT; block++) {
    const lock = await bindLock(LOCK_BASE + block);
    if (!lock) continue;
    lock.unref(); // held for the life of the process, but never keeps it alive

    const free: number[] = [];
    for (let p = PORT_BASE + block * BLOCK_SIZE; p < PORT_BASE + (block + 1) * BLOCK_SIZE; p++) {
      const probe = await holdPort(p);
      if (probe) {
        await releasePort(probe);
        free.push(p);
      }
    }
    return free;
  }
  throw new Error(`No free test port block: lock ports ${LOCK_BASE}-${LOCK_BASE + BLOCK_COUNT - 1} are all taken.`);
}

const portPool = await claimPortBlock();

/**
 * A port no other test, test process or outbound connection will take. Each
 * call returns a new one; use it wherever a test needs a second port (a --port
 * override, say) rather than deriving one from fx.port.
 */
export function testPort(): number {
  const port = portPool.shift();
  if (port === undefined) {
    throw new Error(`Test port block exhausted — raise BLOCK_SIZE in __testkit.ts (now ${BLOCK_SIZE}).`);
  }
  return port;
}

export interface Fixture {
  root: string;
  callLog: string;
  /** The dev server port this fixture is configured for. */
  port: number;
  /** Invocations recorded by the stubs, in order. */
  calls(): string[];
  /** Write an APK into the flavor/buildType output dir with an explicit mtime. */
  addApk(buildType: string, name: string, mtimeMs: number, flavor?: string): void;
}

export interface FixtureOpts {
  /**
   * Output of `adb devices`. Default: one emulator.
   * Read by `runCli`, not `makeFixture` — pass it to the call, not the fixture.
   */
  devices?: string;
  /**
   * Output of `adb reverse --list`. Default: empty.
   * Read by `runCli`, not `makeFixture` — pass it to the call, not the fixture.
   */
  reverseList?: string;
  /** Extra lines appended to app/build.gradle (e.g. a buildWebAssets task). */
  gradleExtra?: string;
  /**
   * Dev server port. Defaults to testPort() — tests must never depend on
   * whether 5173, or any port picked at random, is free on the machine.
   */
  port?: number;
  /** Extra lines for local.properties, appended after devServerPort. */
  localProperties?: string;
  /** Omit web/node_modules to exercise the dependency guard. */
  withNodeModules?: boolean;
  /** Omit web/ entirely so `init` performs a real scaffold. */
  withWeb?: boolean;
  /** Pretend the project already has the AAR dependency at this version. */
  aarVersion?: string;
  /** Extra environment for the CLI process (e.g. ANDROID_SERIAL). */
  env?: Record<string, string>;
}

export function makeFixture(opts: FixtureOpts = {}): Fixture {
  const {
    gradleExtra = '',
    localProperties = 'sdk.dir=/x\n',
    withNodeModules = true,
    withWeb = true,
    aarVersion,
  } = opts;
  const port = opts.port ?? testPort();

  const root = mkdtempSync(join(tmpdir(), 'atak-cli-'));
  const stubbin = join(root, '.stubbin');
  const callLog = join(root, 'calls.log');
  mkdirSync(stubbin, { recursive: true });
  mkdirSync(join(root, 'app'), { recursive: true });
  if (withWeb) {
    mkdirSync(join(root, 'web'), { recursive: true });
    if (withNodeModules) mkdirSync(join(root, 'web', 'node_modules'), { recursive: true });
  }
  writeFileSync(callLog, '');

  writeFileSync(join(root, 'settings.gradle'), "include ':app'\n");
  writeFileSync(join(root, 'local.properties'), `${localProperties}devServerPort=${port}\n`);
  writeFileSync(
    join(root, 'app', 'build.gradle'),
    'android {\n    buildTypes {\n        debug {\n        }\n    }\n}\n' +
      (aarVersion
        ? `dependencies {\n    implementation "dev.atakreactive:bridge-5.6.0:${aarVersion}"\n}\n`
        : '') +
      gradleExtra,
  );
  if (withWeb) {
    writeFileSync(
      join(root, 'web', 'package.json'),
      JSON.stringify({ name: 'w', scripts: { build: 'echo webbuild', dev: 'vite' } }),
    );
  }

  const stub = (name: string, body: string) => {
    const p = join(stubbin, name);
    writeFileSync(p, `#!/bin/sh\necho "${name} $*" >> "$CALLLOG"\n${body}\n`, { mode: 0o755 });
  };
  stub('adb', `
case "$1" in
  version) echo "Android Debug Bridge version 1.0.41" ;;
  devices) printf '%s\\n' "$ADB_DEVICES" ;;
  reverse) [ "$2" = "--list" ] && printf '%s\\n' "$ADB_REVERSE_LIST" ;;
esac
exit 0`);
  // npx exits immediately so the CLI's vite.on('exit') path runs and the test ends.
  stub('npx', 'exit 0');
  stub('npm', 'exit 0');

  writeFileSync(join(root, 'gradlew'), '#!/bin/sh\necho "gradlew $*" >> "$CALLLOG"\nexit 0\n', { mode: 0o755 });

  return {
    root,
    callLog,
    port,
    calls: () =>
      readFileSync(callLog, 'utf-8').split('\n').map((l) => l.trim()).filter(Boolean),
    addApk(buildType, name, mtimeMs, flavor = 'civ') {
      const dir = join(root, 'app', 'build', 'outputs', 'apk', flavor, buildType);
      mkdirSync(dir, { recursive: true });
      const p = join(dir, name);
      writeFileSync(p, 'apk');
      utimesSync(p, mtimeMs / 1000, mtimeMs / 1000);
    },
  };
}

export interface RunResult {
  status: number;
  stdout: string;
  stderr: string;
  out: string;
}

export function runCli(fx: Fixture, args: string[], opts: FixtureOpts = {}): RunResult {
  if (!existsSync(CLI_ENTRY)) {
    throw new Error(`CLI not built at ${CLI_ENTRY} — run "npm run build" first.`);
  }
  const r = spawnSync(process.execPath, [CLI_ENTRY, ...args], {
    cwd: fx.root,
    encoding: 'utf-8',
    timeout: 30_000,
    env: {
      ...process.env,
      PATH: `${join(fx.root, '.stubbin')}:${process.env.PATH}`,
      CALLLOG: fx.callLog,
      ADB_DEVICES: opts.devices ?? 'List of devices attached\nemulator-5554\tdevice',
      ADB_REVERSE_LIST: opts.reverseList ?? '',
      ATAK_REACTIVE_NO_UPDATE_CHECK: '1',
      // process.env is spread above; a developer's exported ANDROID_SERIAL would
      // otherwise change what these tests assert.
      ANDROID_SERIAL: '',
      ...opts.env,
    },
  });
  return {
    status: r.status ?? -1,
    stdout: r.stdout ?? '',
    stderr: r.stderr ?? '',
    out: (r.stdout ?? '') + (r.stderr ?? ''),
  };
}
