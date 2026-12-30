import { describe, it, expect } from 'vitest';
import { createServer } from 'net';
import { readFileSync, writeFileSync, existsSync, lstatSync, mkdirSync, rmSync, symlinkSync } from 'fs';
import { join } from 'path';
import { makeFixture, runCli, testPort, BUILT_CLI_VERSION, type Fixture } from './__testkit.js';

const isWin = process.platform === 'win32';

/** Hold a real port so the CLI's preflight sees it as taken. */
async function withPortHeld<T>(port: number, fn: () => T | Promise<T>): Promise<T> {
  const server = createServer();
  await new Promise<void>((res, rej) => {
    server.once('error', rej);
    server.listen(port, '0.0.0.0', () => res());
  });
  try {
    return await fn();
  } finally {
    await new Promise<void>((res) => server.close(() => res()));
  }
}

/** The web/vite.config.ts that CLI 0.1.x scaffolded. */
const LEGACY_VITE_CONFIG = `import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  base: './',
  build: { outDir: 'dist-assets/web', target: 'chrome80' },
  server: {
    host: true,
    port: 5173,
    watch: { usePolling: true, interval: 500 },
  },
});
`;

const gradleCalls = (fx: Fixture) => fx.calls().filter((c) => c.startsWith('gradlew'));
const adbCalls = (fx: Fixture) => fx.calls().filter((c) => c.startsWith('adb'));

describe.skipIf(isWin)('dev — preflight runs before anything expensive', () => {
  it('aborts with no device, without building or installing', () => {
    const fx = makeFixture();
    const r = runCli(fx, ['dev'], { devices: 'List of devices attached' });

    expect(r.status).toBe(1);
    expect(r.out).toContain('No device or emulator connected');
    // the regression: this used to run a full Gradle build and install first
    expect(gradleCalls(fx)).toHaveLength(0);
    expect(fx.calls().some((c) => c.startsWith('adb install'))).toBe(false);
  });

  it('aborts when more than one device is attached', () => {
    const fx = makeFixture();
    const r = runCli(fx, ['dev'], {
      devices: 'List of devices attached\nemulator-5554\tdevice\nR58M\tdevice',
    });
    expect(r.status).toBe(1);
    expect(r.out).toContain('More than one device');
    expect(gradleCalls(fx)).toHaveLength(0);
  });

  it('aborts when a second device is attached but unusable', () => {
    const fx = makeFixture();
    const r = runCli(fx, ['dev'], {
      devices: 'List of devices attached\nemulator-5554\tdevice\nR58M\tunauthorized',
    });
    expect(r.status).toBe(1);
    expect(r.out).toContain('More than one device');
    expect(r.out).toContain('R58M (unauthorized)');
    expect(gradleCalls(fx)).toHaveLength(0);
    expect(fx.calls().some((c) => c.startsWith('adb install'))).toBe(false);
  });

  it('proceeds past an unusable sibling when ANDROID_SERIAL picks the usable one', () => {
    const fx = makeFixture();
    fx.addApk('debug', 'app-civ-debug.apk', Date.now());
    const r = runCli(fx, ['dev', 'install'], {
      devices: 'List of devices attached\nemulator-5554\tdevice\nR58M\toffline',
      env: { ANDROID_SERIAL: 'emulator-5554' },
    });
    expect(r.status).toBe(0);
    expect(r.out).toContain('Preflight OK — device emulator-5554');
    expect(fx.calls().some((c) => c.startsWith('adb install'))).toBe(true);
  });

  it('names the state when the only device is attached but unusable', () => {
    const fx = makeFixture();
    const r = runCli(fx, ['dev'], {
      devices: 'List of devices attached\nR58M\tunauthorized',
    });
    expect(r.status).toBe(1);
    expect(r.out).toContain('No usable device');
    expect(r.out).toContain('R58M (unauthorized)');
    // not the "nothing connected" message — something is plugged in
    expect(r.out).not.toContain('No device or emulator connected');
    expect(gradleCalls(fx)).toHaveLength(0);
  });

  it('aborts when the device port is already forwarded, leaving the tunnel alone', () => {
    const fx = makeFixture();
    const r = runCli(fx, ['dev'], { reverseList: `host-19 tcp:${fx.port} tcp:${fx.port}` });

    expect(r.status).toBe(1);
    expect(r.out).toContain('already forwarded');
    expect(gradleCalls(fx)).toHaveLength(0);
    // must not re-register (that silently hijacked the other plugin's tunnel)
    expect(fx.calls().some((c) => c.startsWith('adb reverse tcp:'))).toBe(false);
  });

  it('aborts when the host port is taken, without disturbing it', async () => {
    const fx = makeFixture();
    const r = await withPortHeld(fx.port, () => runCli(fx, ['dev']));

    expect(r.status).toBe(1);
    expect(r.out).toContain('already in use');
    expect(gradleCalls(fx)).toHaveLength(0);
  });

  it('rejects an invalid --port before doing anything', () => {
    const fx = makeFixture();
    const r = runCli(fx, ['dev', '--port', 'abc']);
    expect(r.status).toBe(1);
    expect(r.out).toContain('Invalid --port');
    expect(fx.calls()).toHaveLength(0);
  });

  it('aborts when web/node_modules is missing', () => {
    const fx = makeFixture({ withNodeModules: false });
    const r = runCli(fx, ['dev']);
    expect(r.status).toBe(1);
    expect(r.out).toContain('dependencies not installed');
    expect(gradleCalls(fx)).toHaveLength(0);
  });
});

describe.skipIf(isWin)('dev — port propagation', () => {
  it('carries devServerPort from local.properties to Gradle, adb and Vite', () => {
    const fx = makeFixture();
    fx.addApk('debug', 'app-civ-debug.apk', Date.now());
    const r = runCli(fx, ['dev']);
    expect(r.status, r.out).toBe(0);

    expect(gradleCalls(fx).join()).toContain(`-PdevServerPort=${fx.port}`);
    expect(fx.calls()).toContain(`adb reverse tcp:${fx.port} tcp:${fx.port}`);
    expect(fx.calls().some((c) => c.includes('vite') && c.includes(`--port ${fx.port}`))).toBe(true);
    expect(fx.calls().some((c) => c.includes('--strictPort'))).toBe(true);
  });

  it('lets --port override local.properties', () => {
    const fx = makeFixture();
    const override = testPort();
    fx.addApk('debug', 'app-civ-debug.apk', Date.now());
    const r = runCli(fx, ['dev', '--port', String(override)]);
    expect(r.status, r.out).toBe(0);

    expect(gradleCalls(fx).join()).toContain(`-PdevServerPort=${override}`);
    expect(gradleCalls(fx).join()).not.toContain(`-PdevServerPort=${fx.port}`);
    expect(fx.calls()).toContain(`adb reverse tcp:${override} tcp:${override}`);
  });

  it('removes its own tunnel on exit, and only its own', () => {
    const fx = makeFixture();
    fx.addApk('debug', 'app-civ-debug.apk', Date.now());
    const r = runCli(fx, ['dev']);
    expect(r.status, r.out).toBe(0);
    expect(fx.calls()).toContain(`adb reverse --remove tcp:${fx.port}`);
  });
});

describe.skipIf(isWin)('dev — APK selection', () => {
  it('installs the newest APK, not whatever readdir returns first', () => {
    const fx = makeFixture();
    // "aaa" sorts first but is older — readdir order would install the stale one
    fx.addApk('debug', 'aaa-old-debug.apk', Date.now() - 600_000);
    fx.addApk('debug', 'zzz-new-debug.apk', Date.now());
    const r = runCli(fx, ['dev']);
    expect(r.status, r.out).toBe(0);

    const install = fx.calls().find((c) => c.startsWith('adb install'));
    expect(install).toContain('zzz-new-debug.apk');
    expect(install).not.toContain('aaa-old-debug.apk');
  });
});

describe.skipIf(isWin)('dev serve — no build, no install', () => {
  it('opens the tunnel and starts Vite without touching Gradle or the APK', () => {
    const fx = makeFixture();
    const r = runCli(fx, ['dev', 'serve']);
    expect(r.status, r.out).toBe(0);

    expect(gradleCalls(fx)).toHaveLength(0);
    expect(fx.calls().some((c) => c.startsWith('adb install'))).toBe(false);
    expect(fx.calls()).toContain(`adb reverse tcp:${fx.port} tcp:${fx.port}`);
    expect(fx.calls().some((c) => c.includes('vite') && c.includes(`--port ${fx.port}`))).toBe(true);
  });

  it('runs the same preflight as dev', () => {
    const fx = makeFixture();
    const r = runCli(fx, ['dev', 'serve'], { devices: 'List of devices attached' });
    expect(r.status).toBe(1);
    expect(r.out).toContain('No device or emulator connected');
    expect(adbCalls(fx).some((c) => c.startsWith('adb reverse tcp:'))).toBe(false);
  });
});

describe.skipIf(isWin)('build', () => {
  const WEB_TASK = `
task buildWebAssets(type: Exec) {
    workingDir "\${rootDir}/web"
    commandLine 'npm', 'run', 'build'
}
preBuild.dependsOn buildWebAssets
`;

  it('excludes buildWebAssets so web assets are not built twice', () => {
    const fx = makeFixture({ gradleExtra: WEB_TASK });
    runCli(fx, ['build']);
    expect(gradleCalls(fx).join()).toContain('-x buildWebAssets');
  });

  it('does not pass -x when the project has no such task', () => {
    const fx = makeFixture();
    runCli(fx, ['build']);
    expect(gradleCalls(fx).join()).not.toContain('-x buildWebAssets');
  });

  it('reports the newest release APK, not readdir order', () => {
    const fx = makeFixture();
    fx.addApk('release', 'aaa-old-release.apk', Date.now() - 600_000);
    fx.addApk('release', 'zzz-new-release.apk', Date.now());
    const r = runCli(fx, ['build']);
    expect(r.out).toContain('zzz-new-release.apk');
    expect(r.out).not.toContain('aaa-old-release.apk');
  });

  it('aborts when web/node_modules is missing', () => {
    const fx = makeFixture({ withNodeModules: false });
    const r = runCli(fx, ['build']);
    expect(r.status).toBe(1);
    expect(r.out).toContain('dependencies not installed');
    expect(gradleCalls(fx)).toHaveLength(0);
  });
});

describe.skipIf(isWin)('init — generated Gradle and config', () => {
  it('emits a resValue that reads local.properties, not project.properties', () => {
    const fx = makeFixture();
    runCli(fx, ['init']);
    const gradle = readFileSync(join(fx.root, 'app', 'build.gradle'), 'utf-8');

    // Gradle only loads gradle.properties into project properties, so the
    // project.properties[...] form always resolves to the default.
    expect(gradle).not.toContain("project.properties['devServerPort']");
    expect(gradle).not.toContain("project.properties['devServerHost']");
    expect(gradle).toContain('atak_reactive_dev_port');
    expect(gradle).toContain('atak_reactive_dev_host');
    expect(gradle).toContain("rootProject.file('local.properties')");
  });

  it('refreshes a stale vite.config.ts on an existing project, keeping a backup', () => {
    const fx = makeFixture();
    runCli(fx, ['init']);

    // simulate a project scaffolded before strictPort existed
    const cfg = join(fx.root, 'web', 'vite.config.ts');
    writeFileSync(cfg, LEGACY_VITE_CONFIG);
    runCli(fx, ['init']);

    const updated = readFileSync(cfg, 'utf-8');
    expect(updated).toContain('strictPort');
    expect(existsSync(`${cfg}.bak`)).toBe(true);
    expect(readFileSync(`${cfg}.bak`, 'utf-8')).toBe(LEGACY_VITE_CONFIG);
  });

  it('leaves an already-current vite.config.ts alone', () => {
    const fx = makeFixture({ withWeb: false });
    runCli(fx, ['init']);
    const cfg = join(fx.root, 'web', 'vite.config.ts');
    const before = readFileSync(cfg, 'utf-8');
    const r = runCli(fx, ['init']);
    expect(readFileSync(cfg, 'utf-8')).toBe(before);
    expect(existsSync(`${cfg}.bak`)).toBe(false);
    expect(r.out).not.toContain('init left it alone');
  });

  it('prints no kept-files warning for a clean scaffold', () => {
    const fx = makeFixture({ withWeb: false });
    expect(runCli(fx, ['init']).out).not.toContain('init kept files');
  });

  it('recognises the old template despite CRLF endings and trailing whitespace', () => {
    const fx = makeFixture();
    const cfg = join(fx.root, 'web', 'vite.config.ts');
    writeFileSync(cfg, LEGACY_VITE_CONFIG.replace(/\n/g, '  \r\n') + '\r\n');
    runCli(fx, ['init']);
    expect(readFileSync(cfg, 'utf-8')).toContain('strictPort');
  });

  it('keeps an existing vite.config.ts.bak when it upgrades the template', () => {
    const fx = makeFixture();
    const cfg = join(fx.root, 'web', 'vite.config.ts');
    writeFileSync(cfg, LEGACY_VITE_CONFIG);
    writeFileSync(`${cfg}.bak`, '// mine\n');
    const r = runCli(fx, ['init']);
    expect(readFileSync(cfg, 'utf-8')).toContain('strictPort');
    expect(readFileSync(`${cfg}.bak`, 'utf-8')).toBe('// mine\n');
    expect(r.out).toContain('kept the existing web/vite.config.ts.bak');
  });

  it.each(['init', 'init --dry-run'])('leaves a customised vite.config.ts alone and says what to add (%s)', (cmd) => {
    const fx = makeFixture({ aarVersion: BUILT_CLI_VERSION });
    const cfg = join(fx.root, 'web', 'vite.config.ts');
    const custom = LEGACY_VITE_CONFIG.replace("base: './',", "base: './',\n  resolve: { alias: { '@': '/src' } },");
    writeFileSync(cfg, custom);
    const r = runCli(fx, cmd.split(' '));
    expect(readFileSync(cfg, 'utf-8')).toBe(custom);
    expect(existsSync(`${cfg}.bak`)).toBe(false);
    expect(r.out).toContain('init left it alone');
    expect(r.out).toContain('server: { port, strictPort: true }');
    expect(r.out).toContain('devServerPort\\s*=');
    expect(r.out).not.toContain('Update web/vite.config.ts');
  });

  it.each([
    ['a hardcoded port', 'port: 5173, strictPort: true', ''],
    ['strictPort: false', 'port, strictPort: false', 'devServerPort'],
    ['a commented-out strictPort', 'port,\n    // strictPort: true,\n', 'devServerPort'],
  ])('prints the guidance for a config with %s', (_name, server, key) => {
    const fx = makeFixture({ aarVersion: BUILT_CLI_VERSION });
    const cfg = join(fx.root, 'web', 'vite.config.ts');
    writeFileSync(cfg, `const port = read('${key}');\nexport default { server: { ${server} } };\n`);
    expect(runCli(fx, ['init']).out).toContain('init left it alone');
  });

  it.each(['js', 'mjs', 'cjs', 'mts', 'cts'])('checks an existing vite.config.%s on a re-run', (ext) => {
    const fx = makeFixture({ aarVersion: BUILT_CLI_VERSION });
    const cfg = join(fx.root, 'web', `vite.config.${ext}`);
    writeFileSync(cfg, 'export default {};\n');
    const r = runCli(fx, ['init']);
    expect(r.out).toContain(`web/vite.config.${ext} has been customised, so init left it alone`);
    expect(readFileSync(cfg, 'utf-8')).toBe('export default {};\n');
  });

  it('checks the config Vite loads when an old vite.config.ts sits beside a vite.config.js', () => {
    const fx = makeFixture({ aarVersion: BUILT_CLI_VERSION });
    const ts = join(fx.root, 'web', 'vite.config.ts');
    writeFileSync(ts, LEGACY_VITE_CONFIG);
    writeFileSync(join(fx.root, 'web', 'vite.config.js'), 'export default {};\n');
    const r = runCli(fx, ['init']);
    expect(r.out).toContain('web/vite.config.js has been customised, so init left it alone');
    expect(readFileSync(ts, 'utf-8')).toBe(LEGACY_VITE_CONFIG);
    expect(existsSync(`${ts}.bak`)).toBe(false);
  });

  it.each(['js', 'mjs', 'cjs', 'mts', 'cts'])('does not scaffold vite.config.ts next to a vite.config.%s', (ext) => {
    const fx = makeFixture({ withWeb: false });
    mkdirSync(join(fx.root, 'web'));
    writeFileSync(join(fx.root, 'web', `vite.config.${ext}`), 'export default {};\n');
    const r = runCli(fx, ['init']);
    expect(existsSync(join(fx.root, 'web', 'vite.config.ts'))).toBe(false);
    expect(existsSync(join(fx.root, 'web', 'index.html'))).toBe(true);
    expect(r.out).toContain(`web/vite.config.${ext}: base: './'`);
  });

  it('says nothing about a customised config that already has both settings', () => {
    const fx = makeFixture({ withWeb: false });
    runCli(fx, ['init']);
    const cfg = join(fx.root, 'web', 'vite.config.ts');
    const custom = readFileSync(cfg, 'utf-8').replace("base: './',", "base: './',\n    define: { X: 1 },");
    writeFileSync(cfg, custom);
    const r = runCli(fx, ['init']);
    expect(readFileSync(cfg, 'utf-8')).toBe(custom);
    expect(r.out).not.toContain('init left it alone');
  });

  it('keeps files already in a web/ folder that has no package.json', () => {
    const fx = makeFixture({ withWeb: false });
    const mine = ['vite.config.ts', 'index.html', 'src/App.tsx'];
    mkdirSync(join(fx.root, 'web', 'src'), { recursive: true });
    for (const f of mine) writeFileSync(join(fx.root, 'web', f), '// mine\n');

    const dry = runCli(fx, ['init', '--dry-run']);
    const real = runCli(fx, ['init']);

    // The build passes without these and the panel is blank, so both runs must say so.
    for (const out of [dry.out, real.out]) {
      expect(out).toContain("web/vite.config.ts: base: './' and build.outDir: 'dist-assets/web'");
      expect(out).toContain('web/index.html: <div id="root"></div> and <script type="module" src="/src/main.tsx">');
      expect(out).toContain('web/src/App.tsx: a named export');
      expect(out).not.toContain('web/src/main.tsx: ');
    }
    for (const f of mine) {
      expect(dry.out).toContain(`web/${f} already exists, will be kept`);
      expect(readFileSync(join(fx.root, 'web', f), 'utf-8')).toBe('// mine\n');
    }
    expect(existsSync(join(fx.root, 'web', 'src', 'main.tsx'))).toBe(true);
    expect(existsSync(join(fx.root, 'web', 'package.json'))).toBe(true);
  });

  it('is idempotent — re-running does not duplicate the resValues', () => {
    const fx = makeFixture();
    runCli(fx, ['init']);
    runCli(fx, ['init']);
    const gradle = readFileSync(join(fx.root, 'app', 'build.gradle'), 'utf-8');
    expect(gradle.split('atak_reactive_dev_port').length - 1).toBe(1);
    expect(gradle.split('atak_reactive_dev_host').length - 1).toBe(1);
  });
});

describe.skipIf(isWin)('init — R8 keep rules (#120)', () => {
  const OWN = '-keep class com.example.Mine { *; }';
  const JS_RULE = '-keepclassmembers class * {\n    @android.webkit.JavascriptInterface *;\n}\n';
  const ASYNC_RULE = '@com.atakmap.android.reactive.AsyncBridgeMethod <methods>;';

  function project(proguard: string) {
    const fx = makeFixture();
    const file = join(fx.root, 'app', 'proguard-gradle.txt');
    writeFileSync(file, proguard);
    return { fx, read: () => readFileSync(file, 'utf-8') };
  }
  const count = (text: string, part: string) => text.split(part).length - 1;

  it('adds both rules to a new project, once', () => {
    const { fx, read } = project(OWN); // no newline at the end
    expect(runCli(fx, ['init', '--dry-run']).out).toContain('+ Add AsyncBridgeMethod keep rule');
    expect(read()).toBe(OWN);

    runCli(fx, ['init']);
    const first = read();
    expect(first.startsWith(`${OWN}\n`)).toBe(true);
    expect(count(first, '@android.webkit.JavascriptInterface *;')).toBe(1);
    expect(count(first, ASYNC_RULE)).toBe(1);
    expect(first).toContain('-keepattributes RuntimeVisibleAnnotations,AnnotationDefault');

    expect(runCli(fx, ['init']).out).toContain('Proguard rules already present');
    expect(read()).toBe(first);
  });

  it('adds only the async rule to a project set up before it existed', () => {
    const before = `${OWN}\n${JS_RULE}`;
    const { fx, read } = project(before);
    const out = runCli(fx, ['init', '--dry-run']).out;
    expect(out).toContain('✓ JavascriptInterface keep rule already present');
    expect(out).toContain('+ Add AsyncBridgeMethod keep rule');

    runCli(fx, ['init']);
    expect(read().startsWith(before)).toBe(true);
    expect(count(read(), '@android.webkit.JavascriptInterface')).toBe(1);
    expect(count(read(), ASYNC_RULE)).toBe(1);
  });

  it.each([
    '-dontwarn android.webkit.JavascriptInterface\n-dontwarn com.atakmap.android.reactive.AsyncBridgeMethod\n',
    '-keep class android.webkit.JavascriptInterface\n-keep class com.atakmap.android.reactive.AsyncBridgeMethod\n',
  ])('adds both rules when the file only names the annotation classes: %s', (before) => {
    const { fx, read } = project(before);
    runCli(fx, ['init']);
    expect(read().startsWith(before)).toBe(true);
    expect(count(read(), '@android.webkit.JavascriptInterface *;')).toBe(1);
    expect(count(read(), ASYNC_RULE)).toBe(1);
  });

  it("leaves a developer's own async rule alone", () => {
    const own = `${JS_RULE}-keep class * { @com.atakmap.android.reactive.AsyncBridgeMethod *; }\n`;
    const { fx, read } = project(own);
    runCli(fx, ['init']);
    expect(read()).toBe(own);
  });
});

describe.skipIf(isWin)("init — Vite's types for main.tsx (#132)", () => {
  const templateSrc = new URL('./templates/web/src/', import.meta.url);
  const MAIN = readFileSync(new URL('main.tsx', templateSrc), 'utf-8');
  const VITE_ENV = '/// <reference types="vite/client" />\n';

  /** A project scaffolded before init shipped vite-env.d.ts, plus any extra web/ files. */
  function existingProject(files: Record<string, string> = {}) {
    const fx = makeFixture({ aarVersion: BUILT_CLI_VERSION });
    const web = join(fx.root, 'web');
    for (const [name, text] of Object.entries({ 'src/main.tsx': MAIN, ...files })) {
      mkdirSync(join(web, name, '..'), { recursive: true });
      writeFileSync(join(web, name), text);
    }
    return { fx, viteEnv: join(web, 'src', 'vite-env.d.ts') };
  }

  it('scaffolds vite-env.d.ts in a new project', () => {
    const fx = makeFixture({ withWeb: false });
    runCli(fx, ['init']);
    expect(readFileSync(join(fx.root, 'web', 'src', 'vite-env.d.ts'), 'utf-8')).toBe(VITE_ENV);
  });

  it('adds it to an existing project once', () => {
    // node_modules always mentions vite/client; it must not count as the project loading it.
    const { fx, viteEnv } = existingProject({ 'node_modules/vite/types.d.ts': VITE_ENV });
    expect(runCli(fx, ['init']).out).toContain('Added web/src/vite-env.d.ts');
    expect(readFileSync(viteEnv, 'utf-8')).toBe(VITE_ENV);
    expect(runCli(fx, ['init']).out).not.toContain('vite-env.d.ts');
  });

  it('reports it under --dry-run without writing', () => {
    const { fx, viteEnv } = existingProject();
    expect(runCli(fx, ['init', '--dry-run']).out).toContain('+ Add web/src/vite-env.d.ts');
    expect(existsSync(viteEnv)).toBe(false);
  });

  it.each([
    ['another .d.ts references vite/client', { 'src/types/env.d.ts': VITE_ENV }],
    ['tsconfig.app.json lists vite/client', { 'tsconfig.app.json': '{"compilerOptions":{"types":["vite/client"]}}' }],
    ['a .d.ts declares ImportMeta', { 'src/env.d.ts': 'interface ImportMeta { env: { DEV: boolean } }\n' }],
    ['main.tsx does not use import.meta.env', { 'src/main.tsx': 'export {};\n' }],
  ])('adds nothing when %s', (_name, files) => {
    const { fx, viteEnv } = existingProject(files);
    expect(runCli(fx, ['init']).out).not.toContain('vite-env.d.ts');
    expect(existsSync(viteEnv)).toBe(false);
  });

  it.each([
    ['a .d.ts outside src', { 'types/env.d.ts': VITE_ENV }],
    ['tsconfig.node.json', { 'tsconfig.node.json': '{"compilerOptions":{"types":["vite/client"]},"include":["vite.config.ts"]}' }],
    ['a comment', { 'src/a.ts': '// see vite/client\nexport {};\n', 'tsconfig.json': '{\n  // "types": ["vite/client"]\n}' }],
    ['an ImportMeta without env', { 'src/env.d.ts': 'interface ImportMeta { custom: string }\n' }],
  ])('still adds it when vite/client is only in %s', (_name, files) => {
    const { fx, viteEnv } = existingProject(files);
    runCli(fx, ['init']);
    expect(existsSync(viteEnv)).toBe(true);
  });

  it('skips links it cannot read', () => {
    const { fx, viteEnv } = existingProject();
    const src = join(fx.root, 'web', 'src');
    symlinkSync('user@host.123', join(src, '.#main.tsx')); // an Emacs lock
    mkdirSync(join(fx.root, 'shared'));
    symlinkSync(join(fx.root, 'shared'), join(src, 'api.ts'));
    const r = runCli(fx, ['init']);
    expect(r.status, r.out).toBe(0);
    expect(r.out).toContain('Already on');
    expect(existsSync(viteEnv)).toBe(true);
  });

  it.each(['re-run', 'scaffold'])('does not write through a dangling vite-env.d.ts (%s)', (path) => {
    const { fx, viteEnv } = existingProject();
    if (path === 'scaffold') {
      rmSync(join(fx.root, 'web', 'package.json'));
      writeFileSync(join(fx.root, 'app', 'build.gradle'), 'android {\n}\n');
    }
    const target = join(fx.root, 'elsewhere.d.ts');
    symlinkSync(target, viteEnv);
    const r = runCli(fx, ['init']);
    expect(r.status, r.out).toBe(0);
    expect(existsSync(target)).toBe(false);
    expect(lstatSync(viteEnv).isSymbolicLink()).toBe(true);
    expect(r.out).toContain('/// <reference types="vite/client" />');
  });

  it('says what a kept vite-env.d.ts needs when scaffolding around it', () => {
    const fx = makeFixture({ withWeb: false });
    mkdirSync(join(fx.root, 'web', 'src'), { recursive: true });
    writeFileSync(join(fx.root, 'web', 'src', 'vite-env.d.ts'), '// mine\n');
    for (const args of [['init', '--dry-run'], ['init']]) {
      expect(runCli(fx, args).out).toContain('web/src/vite-env.d.ts: /// <reference types="vite/client" />');
    }
  });

  it('leaves an existing vite-env.d.ts alone and says what to add', () => {
    const { fx, viteEnv } = existingProject({ 'src/vite-env.d.ts': '// mine\n' });
    const r = runCli(fx, ['init']);
    expect(readFileSync(viteEnv, 'utf-8')).toBe('// mine\n');
    expect(r.out).toContain('/// <reference types="vite/client" />');
  });
});

describe.skipIf(isWin)('--port forms', () => {
  it('accepts --port=N as well as --port N', () => {
    const fx = makeFixture();
    fx.addApk('debug', 'app-civ-debug.apk', Date.now());
    const p = testPort();
    const r = runCli(fx, ['dev', `--port=${p}`]);
    expect(r.status, r.out).toBe(0);
    expect(gradleCalls(fx).join()).toContain(`-PdevServerPort=${p}`);
    expect(fx.calls()).toContain(`adb reverse tcp:${p} tcp:${p}`);
  });

  it('rejects a malformed --port= value instead of falling back', () => {
    const fx = makeFixture();
    const r = runCli(fx, ['dev', '--port=abc']);
    expect(r.status).toBe(1);
    expect(r.out).toContain('Invalid --port');
    expect(fx.calls()).toHaveLength(0);
  });
});

describe.skipIf(isWin)('init — existing AAR install (the upgrade path)', () => {
  it('still applies the resValues when already on the current version', () => {
    // init short-circuits with "Already on <version>" for a matching AAR install.
    // The dev host/port resValues must still be applied, or a project scaffolded
    // before they existed can never acquire them — and `dev` tells users to run
    // init for exactly that.
    const fx = makeFixture({ aarVersion: BUILT_CLI_VERSION });
    const r = runCli(fx, ['init']);
    expect(r.out).toContain('Already on');

    const gradle = readFileSync(join(fx.root, 'app', 'build.gradle'), 'utf-8');
    expect(gradle).toContain('atak_reactive_dev_port');
    expect(gradle).toContain('atak_reactive_dev_host');
    expect(gradle).toContain("rootProject.file('local.properties')");
  });

  it('still refreshes a stale vite.config.ts on that path', () => {
    const fx = makeFixture({ aarVersion: BUILT_CLI_VERSION });
    const cfg = join(fx.root, 'web', 'vite.config.ts');
    writeFileSync(cfg, LEGACY_VITE_CONFIG);
    runCli(fx, ['init']);
    expect(readFileSync(cfg, 'utf-8')).toContain('strictPort');
    expect(existsSync(`${cfg}.bak`)).toBe(true);
  });
});


describe.skipIf(isWin)('init — web build task', () => {
  // The only task init ever wrote before atakReactive.buildWeb existed.
  const LEGACY_TASK = `
// atak-reactive: build web assets before assembling APK
task buildWebAssets(type: Exec) {
    workingDir "\${rootDir}/web"
    commandLine 'npm', 'run', 'build'
}
preBuild.dependsOn buildWebAssets
`;
  const gradleOf = (fx: Fixture) => readFileSync(join(fx.root, 'app', 'build.gradle'), 'utf-8');
  const count = (text: string, needle: string) => text.split(needle).length - 1;

  it('adds a task that a committed gradle.properties switch can turn off', () => {
    // A build server without Node (TAK's signing pipeline) runs a plain
    // assembleCivRelease and can't be handed -x buildWebAssets.
    const fx = makeFixture();
    runCli(fx, ['init']);
    const gradle = gradleOf(fx);
    expect(gradle).toContain("findProperty('atakReactive.buildWeb')");
    expect(gradle).toContain('onlyIf { atakReactiveBuildWeb }');
    expect(gradle).toContain('preBuild.dependsOn buildWebAssets');
  });

  it('declares inputs and outputs so an unchanged web/ is up to date', () => {
    const fx = makeFixture();
    runCli(fx, ['init']);
    const gradle = gradleOf(fx);
    expect(gradle).toContain("exclude 'node_modules/**', 'dist-assets/**', 'dist/**'");
    expect(gradle).toContain('outputs.dir("${rootDir}/web/dist-assets")');
  });

  it('fails a release build that has no web bundle', () => {
    const fx = makeFixture();
    runCli(fx, ['init']);
    const gradle = gradleOf(fx);
    expect(gradle).toContain('it.name ==~ /merge\\w*ReleaseAssets/');
    expect(gradle).toContain("rootProject.file('web/dist-assets/web/index.html').exists()");
  });

  it('still adds assets.srcDirs on a fresh project', () => {
    // The web build task mentions dist-assets too, and is written first; the
    // srcDirs step must not mistake it for an existing assets.srcDirs entry.
    const fx = makeFixture({ gradleExtra: 'android {\n    sourceSets {\n        main {\n        }\n    }\n}\n' });
    const r = runCli(fx, ['init']);
    expect(gradleOf(fx)).toContain('assets.srcDirs += ["${rootDir}/web/dist-assets"]');
    expect(r.out).not.toContain('assets.srcDirs already configured');
  });

  it('predicts the same under --dry-run', () => {
    const fx = makeFixture({
      withWeb: false,
      gradleExtra: 'android {\n    sourceSets {\n        main {\n        }\n    }\n}\n',
    });
    const r = runCli(fx, ['init', '--dry-run']);
    expect(r.out).toContain('+ Add assets.srcDirs');
  });

  it('upgrades the task an earlier init wrote, in place', () => {
    const fx = makeFixture({ gradleExtra: LEGACY_TASK });
    const r = runCli(fx, ['init']);
    const gradle = gradleOf(fx);
    expect(r.out).toContain('Upgraded buildWebAssets Gradle task');
    expect(count(gradle, 'task buildWebAssets')).toBe(1);
    expect(count(gradle, 'preBuild.dependsOn buildWebAssets')).toBe(1);
    expect(gradle).toContain('atakReactive.buildWeb');
    expect(gradle).not.toContain('build web assets before assembling APK');
  });

  it('upgrades it without its comment line too', () => {
    const fx = makeFixture({ gradleExtra: LEGACY_TASK.replace(/^\/\/.*\n/m, '') });
    runCli(fx, ['init']);
    const gradle = gradleOf(fx);
    expect(count(gradle, 'task buildWebAssets')).toBe(1);
    expect(gradle).toContain('atakReactive.buildWeb');
  });

  it('leaves a hand-edited task alone and says so', () => {
    const custom = LEGACY_TASK.replace("'npm', 'run', 'build'", "'npm', 'run', 'build:prod'");
    const fx = makeFixture({ gradleExtra: custom });
    const r = runCli(fx, ['init']);
    const gradle = gradleOf(fx);
    expect(gradle).toContain("'build:prod'");
    expect(gradle).not.toContain('atakReactive.buildWeb');
    expect(r.out).toContain('customised buildWebAssets task');
  });

  it('is idempotent', () => {
    const fx = makeFixture({ gradleExtra: LEGACY_TASK });
    runCli(fx, ['init']);
    const once = gradleOf(fx);
    const r = runCli(fx, ['init']);
    expect(gradleOf(fx)).toBe(once);
    expect(r.out).toContain('Gradle web build task already present');
  });

  it('reports the upgrade under --dry-run without writing', () => {
    const fx = makeFixture({ gradleExtra: LEGACY_TASK, aarVersion: BUILT_CLI_VERSION });
    const before = gradleOf(fx);
    const r = runCli(fx, ['init', '--dry-run']);
    expect(gradleOf(fx)).toBe(before);
    expect(r.out).toContain('+ Upgrade buildWebAssets Gradle task');
  });

  it('upgrades a project that is otherwise already current', () => {
    // The "Already on <version>" path returns early; the upgrade must not depend
    // on a version bump to reach existing plugins.
    const fx = makeFixture({ gradleExtra: LEGACY_TASK, aarVersion: BUILT_CLI_VERSION });
    runCli(fx, ['init']);
    expect(gradleOf(fx)).toContain('atakReactive.buildWeb');
  });

  it('stops re-ignoring dist-assets once the project ships a prebuilt bundle', () => {
    const fx = makeFixture();
    writeFileSync(join(fx.root, 'gradle.properties'), 'atakReactive.buildWeb=false\n');
    writeFileSync(join(fx.root, '.gitignore'), 'node_modules/\n');
    runCli(fx, ['init']);
    expect(readFileSync(join(fx.root, '.gitignore'), 'utf-8')).not.toContain('dist-assets');
  });

  it('still ignores dist-assets by default', () => {
    const fx = makeFixture();
    runCli(fx, ['init']);
    expect(readFileSync(join(fx.root, '.gitignore'), 'utf-8')).toContain('dist-assets/');
  });
});

describe.skipIf(isWin)('init --dry-run — reports without writing', () => {
  // Moving the always-on patches ahead of the early returns put them ahead of the
  // dry-run guard too, so --dry-run wrote the resValues for real.
  it('does not touch build.gradle on a fresh project', () => {
    const fx = makeFixture({ withWeb: false });
    const gradlePath = join(fx.root, 'app', 'build.gradle');
    const before = readFileSync(gradlePath, 'utf-8');

    const r = runCli(fx, ['init', '--dry-run']);

    expect(readFileSync(gradlePath, 'utf-8')).toBe(before);
    expect(r.out).toContain('+ Add dev server host resValue');
    expect(r.out).toContain('+ Add dev server port resValue');
    // it used to write, then read its own writes back and call them pre-existing
    expect(r.out).not.toContain('Added dev server host resValue');
    expect(r.out).not.toContain('already present');
  });

  it('does not touch build.gradle on the existing-AAR path', () => {
    // This path early-returns on "Already on <version>", which is where the
    // unguarded write was reached first.
    const fx = makeFixture({ aarVersion: BUILT_CLI_VERSION });
    const gradlePath = join(fx.root, 'app', 'build.gradle');
    const before = readFileSync(gradlePath, 'utf-8');

    const r = runCli(fx, ['init', '--dry-run']);

    expect(readFileSync(gradlePath, 'utf-8')).toBe(before);
    expect(r.out).toContain('+ Add dev server port resValue');
  });

  it('does not refresh a stale vite.config.ts or leave a .bak', () => {
    const fx = makeFixture({ aarVersion: BUILT_CLI_VERSION });
    const cfg = join(fx.root, 'web', 'vite.config.ts');
    writeFileSync(cfg, LEGACY_VITE_CONFIG);

    const r = runCli(fx, ['init', '--dry-run']);

    expect(readFileSync(cfg, 'utf-8')).not.toContain('strictPort');
    expect(existsSync(`${cfg}.bak`)).toBe(false);
    expect(r.out).toContain('Update web/vite.config.ts');
  });

  it('reports the always-on patches on the source-migration path', () => {
    // This path early-returned without printing pendingPatches, so the dry run
    // listed only the three migration steps and hid the resValue insertions and
    // vite.config refresh that a real run performs.
    const fx = makeFixture();
    mkdirSync(join(fx.root, 'app', 'src', 'main', 'java', 'com', 'atakmap', 'android', 'reactive'), {
      recursive: true,
    });
    const cfg = join(fx.root, 'web', 'vite.config.ts');
    writeFileSync(cfg, LEGACY_VITE_CONFIG);
    const gradlePath = join(fx.root, 'app', 'build.gradle');
    const before = readFileSync(gradlePath, 'utf-8');

    const r = runCli(fx, ['init', '--dry-run']);

    expect(r.out).toContain('Would migrate:');
    expect(r.out).toContain('Add dev server host resValue');
    expect(r.out).toContain('Add dev server port resValue');
    expect(r.out).toContain('Update web/vite.config.ts');
    // still a dry run
    expect(readFileSync(gradlePath, 'utf-8')).toBe(before);
    expect(readFileSync(cfg, 'utf-8')).not.toContain('strictPort');
    expect(existsSync(`${cfg}.bak`)).toBe(false);
  });

  it('marks the always-on patches as additions on the AAR-update path', () => {
    const fx = makeFixture({ aarVersion: '0.0.1' });
    const r = runCli(fx, ['init', '--dry-run']);
    expect(r.out).toContain('Would update:');
    expect(r.out).toContain('+ Add dev server port resValue');
  });

  it('is a no-op the second time too — the first run must not have changed the report', () => {
    const fx = makeFixture({ withWeb: false });
    const first = runCli(fx, ['init', '--dry-run']);
    const second = runCli(fx, ['init', '--dry-run']);
    expect(second.out).toBe(first.out);
  });
});

describe.skipIf(isWin)('init — template package collision', () => {
  const writeMultiPluginXml = (fx: Fixture, exts: Array<[string, string]>) => {
    const dir = join(fx.root, 'app', 'src', 'main', 'assets');
    mkdirSync(dir, { recursive: true });
    const body = exts
      .map(([type, impl]) => `  <extension type="${type}" impl="${impl}" singleton="true" />`)
      .join('\n');
    writeFileSync(join(dir, 'plugin.xml'), `<plugin>\n${body}\n</plugin>\n`);
  };

  /**
   * A MapComponent in `pkg`, which is what init derives the intent action from.
   * `registeredAction` simulates a project where ReactiveDropDown is already
   * wired up on exactly that action. `body` replaces the generated body
   * outright, for shapes the simple form cannot express (comments, several
   * actions, a registerDropDownReceiver call init cannot inject after).
   */
  const writeMapComponent = (
    fx: Fixture,
    pkg: string,
    registeredAction?: string,
    body?: string,
  ) => {
    const dir = join(fx.root, 'app', 'src', 'main', 'java', ...pkg.split('.'));
    mkdirSync(dir, { recursive: true });
    const existing = registeredAction
      ? `    ReactiveDropDown reactScreen = new ReactiveDropDown(view, context, "web/index.html");\n` +
        `    reactFilter.addAction("${registeredAction}", "React screen");\n`
      : '';
    const onCreate = body ?? `${existing}    this.registerDropDownReceiver(a, b);\n`;
    writeFileSync(
      join(dir, 'PluginMapComponent.java'),
      `package ${pkg};\npublic class PluginMapComponent {\n  public void onCreate() {\n${onCreate}  }\n}\n`,
    );
  };
  const mapComponentPath = (fx: Fixture, pkg: string) =>
    join(fx.root, 'app', 'src', 'main', 'java', ...pkg.split('.'), 'PluginMapComponent.java');

  const TPL = 'com.atakmap.android.plugintemplate';
  const TPL_ACTION = `${TPL}.SHOW_REACT`;
  const CLEAN_IMPL = 'com.acme.recon.plugin.ReconLifecycle';
  const CLEAN_ACTION = 'com.acme.recon.SHOW_REACT';
  // A line that already-registered projects contain, and the summary prints.
  const trigger = (action: string) => `Trigger: adb shell am broadcast -a ${action}`;
  const GENERIC_TRIGGER = 'Trigger the React screen from your plugin UI';

  const writePluginXml = (fx: Fixture, impl: string) => {
    const dir = join(fx.root, 'app', 'src', 'main', 'assets');
    mkdirSync(dir, { recursive: true });
    writeFileSync(
      join(dir, 'plugin.xml'),
      `<plugin>\n  <extension type="gov.tak.api.plugin.IPlugin" impl="${impl}" singleton="true" />\n</plugin>\n`,
    );
  };

  it('warns when plugin.xml still declares the template class', () => {
    const fx = makeFixture();
    writePluginXml(fx, 'com.atakmap.android.plugintemplate.plugin.PluginTemplateLifecycle');
    const r = runCli(fx, ['init']);

    expect(r.out).toContain('com.atakmap.android.plugintemplate');
    expect(r.out).toContain('Not loaded');
    expect(r.out).toContain('plugin.xml');
  });

  it('stays quiet once the plugin has been renamed off the template', () => {
    const fx = makeFixture();
    writePluginXml(fx, 'com.acme.recon.plugin.ReconLifecycle');
    const r = runCli(fx, ['init']);

    expect(r.out).not.toContain('com.atakmap.android.plugintemplate');
    expect(r.out).not.toContain('Not loaded');
  });

  it('warns in --embedded mode too — the collision is not about the dropdown', () => {
    const fx = makeFixture();
    writePluginXml(fx, 'com.atakmap.android.plugintemplate.plugin.PluginTemplateLifecycle');
    const r = runCli(fx, ['init', '--embedded']);

    expect(r.out).toContain('com.atakmap.android.plugintemplate');
    // The intent-action half does not apply when there is no dropdown. Assert on
    // a fragment that sits within one output line: the warning is emitted as
    // separate lines, so anything spanning a wrap can never match and the
    // assertion would pass no matter what the code did.
    expect(r.out).not.toContain('broadcast bus is shared');
  });

  it('warns when a later extension is the template class, not just the first', () => {
    // ATAK de-dupes every extension independently, so a renamed lifecycle does
    // not make a still-template toolbar item safe.
    const fx = makeFixture();
    writeMultiPluginXml(fx, [
      ['gov.tak.api.plugin.IPlugin', 'com.acme.recon.plugin.ReconLifecycle'],
      ['com.atak.plugins.impl.IToolbarItem', 'com.atakmap.android.plugintemplate.plugin.PluginTemplateTool'],
    ]);
    const r = runCli(fx, ['init']);

    expect(r.out).toContain('com.atakmap.android.plugintemplate.plugin.PluginTemplateTool');
  });

  it('warns about the intent action even when plugin.xml has been renamed', () => {
    // Renaming plugin.xml is a one-line edit and tends to happen first; the Java
    // package is the work people defer, and the action is derived from it.
    const fx = makeFixture();
    writePluginXml(fx, 'com.acme.recon.plugin.ReconLifecycle');
    writeMapComponent(fx, 'com.atakmap.android.plugintemplate');
    const r = runCli(fx, ['init']);

    expect(r.out).toContain('com.atakmap.android.plugintemplate.SHOW_REACT');
    expect(r.out).toContain('broadcast bus is shared');
    // plugin.xml is already fixed, so the registry half must not be claimed
    expect(r.out).not.toContain('Not loaded');
  });

  it('says nothing at all about a project that has been fully renamed', () => {
    // The single most important property of the feature: no false positives on
    // a correct project. Without this, dropping the isTemplateOwned guard on
    // the action leaves the whole suite green.
    const fx = makeFixture();
    writePluginXml(fx, 'com.acme.recon.plugin.ReconLifecycle');
    writeMapComponent(fx, 'com.acme.recon');
    const r = runCli(fx, ['init']);

    expect(r.out).not.toContain("still uses the ATAK template's package");
    expect(r.out).not.toContain('broadcast bus is shared');
    expect(r.out).not.toContain('Not loaded');
  });

  it('reports the intent half under --dry-run when the package is the template', () => {
    const fx = makeFixture();
    writePluginXml(fx, 'com.acme.recon.plugin.ReconLifecycle');
    writeMapComponent(fx, 'com.atakmap.android.plugintemplate');
    const r = runCli(fx, ['init', '--dry-run']);

    expect(r.out).toContain('broadcast bus is shared');
    expect(r.out).toContain('com.atakmap.android.plugintemplate.SHOW_REACT');
  });

  it('still warns when the already-registered action is itself the template one', () => {
    // The mirror of the test below. Without this, a readRegisteredAction that
    // always returned null would suppress every warning and stay green.
    const fx = makeFixture();
    writePluginXml(fx, 'com.acme.recon.plugin.ReconLifecycle');
    writeMapComponent(
      fx,
      'com.atakmap.android.plugintemplate',
      'com.atakmap.android.plugintemplate.SHOW_REACT',
    );
    const r = runCli(fx, ['init']);

    expect(r.out).toContain('broadcast bus is shared');
    expect(r.out).toContain('com.atakmap.android.plugintemplate.SHOW_REACT');
  });

  it('uses the action the project actually registered, in both the warning and the summary', () => {
    // Already registered with a hand-edited action: the derived string appears
    // nowhere in the project, so warning about it would be a false positive —
    // and the closing "Trigger" hint must name the real one, not the derived one.
    const fx = makeFixture();
    writePluginXml(fx, CLEAN_IMPL);
    writeMapComponent(fx, TPL, CLEAN_ACTION);
    const r = runCli(fx, ['init']);

    expect(r.out).not.toContain(TPL_ACTION);
    expect(r.out).not.toContain('broadcast bus is shared');
    expect(r.out).toContain(trigger(CLEAN_ACTION));
  });

  it('does the same under --dry-run: reads the registered action rather than deriving', () => {
    const fx = makeFixture();
    writePluginXml(fx, CLEAN_IMPL);
    writeMapComponent(fx, TPL, CLEAN_ACTION);
    const r = runCli(fx, ['init', '--dry-run']);

    expect(r.out).not.toContain(TPL_ACTION);
    expect(r.out).not.toContain('broadcast bus is shared');
  });

  it('ignores a commented-out template action and reads the live one (line comment)', () => {
    // Commenting out the old line is how a hand-edited action usually comes to
    // exist. Java comments must be stripped the way XML comments are for
    // plugin.xml, or the warning names a string the plugin no longer listens on.
    const fx = makeFixture();
    writePluginXml(fx, CLEAN_IMPL);
    writeMapComponent(fx, TPL, undefined,
      `    ReactiveDropDown reactScreen = new ReactiveDropDown(view, context, "web/index.html");\n` +
      `    // reactFilter.addAction("${TPL_ACTION}", "old");\n` +
      `    reactFilter.addAction("${CLEAN_ACTION}", "React screen");\n` +
      `    this.registerDropDownReceiver(a, b);\n`);
    const r = runCli(fx, ['init']);

    expect(r.out).not.toContain(TPL_ACTION);
    expect(r.out).not.toContain('broadcast bus is shared');
    expect(r.out).toContain(trigger(CLEAN_ACTION));
  });

  it('ignores a commented-out template action (block comment)', () => {
    const fx = makeFixture();
    writePluginXml(fx, CLEAN_IMPL);
    writeMapComponent(fx, TPL, undefined,
      `    ReactiveDropDown reactScreen = new ReactiveDropDown(view, context, "web/index.html");\n` +
      `    /* reactFilter.addAction("${TPL_ACTION}", "old");\n       reactFilter.addAction("${TPL}.OTHER", "older"); */\n` +
      `    reactFilter.addAction("${CLEAN_ACTION}", "React screen");\n` +
      `    this.registerDropDownReceiver(a, b);\n`);
    const r = runCli(fx, ['init']);

    expect(r.out).not.toContain(TPL_ACTION);
    expect(r.out).toContain(trigger(CLEAN_ACTION));
  });

  it('does not mistake // inside a string literal for a comment', () => {
    // A naive stripper would delete from the URL's // to end of line, hiding the
    // template action that follows it on the same line — a false negative.
    const fx = makeFixture();
    writePluginXml(fx, CLEAN_IMPL);
    writeMapComponent(fx, TPL, undefined,
      `    ReactiveDropDown reactScreen = new ReactiveDropDown(view, context, "web/index.html");\n` +
      `    String docs = "http://example.invalid/x"; reactFilter.addAction("${TPL_ACTION}", "o");\n` +
      `    this.registerDropDownReceiver(a, b);\n`);
    const r = runCli(fx, ['init']);

    expect(r.out).toContain('broadcast bus is shared');
    expect(r.out).toContain(TPL_ACTION);
  });

  it('checks every registered action, not just the first', () => {
    // The same "first only" fault that was fixed for plugin.xml impls.
    const fx = makeFixture();
    writePluginXml(fx, CLEAN_IMPL);
    writeMapComponent(fx, TPL, undefined,
      `    ReactiveDropDown reactScreen = new ReactiveDropDown(view, context, "web/index.html");\n` +
      `    reactFilter.addAction("${CLEAN_ACTION}", "React screen");\n` +
      `    reactFilter.addAction("${TPL_ACTION}", "legacy");\n` +
      `    this.registerDropDownReceiver(a, b);\n`);
    const r = runCli(fx, ['init']);

    expect(r.out).toContain('broadcast bus is shared');
    expect(r.out).toContain(TPL_ACTION);
  });

  it('writes exactly the derived action into the MapComponent and reports that same string', () => {
    // Pins the assumption behind the 'injected' arm: the derived string is what
    // we wrote, unchanged. Read the file back rather than trusting the log.
    const fx = makeFixture();
    writePluginXml(fx, CLEAN_IMPL);
    writeMapComponent(fx, 'com.acme.recon');
    const r = runCli(fx, ['init']);

    const src = readFileSync(mapComponentPath(fx, 'com.acme.recon'), 'utf-8');
    expect(src).toContain(`reactFilter.addAction("${CLEAN_ACTION}",`);
    expect(r.out).toContain(`Intent action: ${CLEAN_ACTION}`);
    expect(r.out).toContain(trigger(CLEAN_ACTION));
  });

  it('gives no action when injection fails — no intent warning, generic trigger hint', () => {
    // registerDropDownReceiver without `this.` is a call the injector cannot
    // insert after. Nothing was written, so there is no action to warn about
    // or to tell the user to broadcast.
    const fx = makeFixture();
    writePluginXml(fx, 'com.atakmap.android.plugintemplate.plugin.PluginTemplateLifecycle');
    writeMapComponent(fx, TPL, undefined, `    registerDropDownReceiver(a, b);\n`);
    const r = runCli(fx, ['init']);

    expect(r.out).toContain('Could not find registerDropDownReceiver');
    expect(r.out).toContain('Not loaded');
    expect(r.out).not.toContain('broadcast bus is shared');
    expect(r.out).not.toContain('broadcast -a');
    expect(r.out).toContain(GENERIC_TRIGGER);
  });

  it('predicts a failed injection under --dry-run instead of promising a registration', () => {
    // Dry-run and the real run must agree. Before, dry-run never tested the
    // insertion point, so it printed "+ Register" and an intent warning for a
    // project the real run would refuse.
    const fx = makeFixture();
    writePluginXml(fx, 'com.atakmap.android.plugintemplate.plugin.PluginTemplateLifecycle');
    writeMapComponent(fx, TPL, undefined, `    registerDropDownReceiver(a, b);\n`);
    const r = runCli(fx, ['init', '--dry-run']);

    expect(r.out).toContain('Could not find registerDropDownReceiver');
    expect(r.out).not.toContain('+ Register ReactiveDropDown');
    expect(r.out).not.toContain('broadcast bus is shared');
    expect(r.out).toContain('Not loaded');
  });

  it('treats a dropdown registered through a renamed filter as registered (real run)', () => {
    // The reader only recognises `reactFilter.addAction("…")`, so here it finds
    // nothing and the intent half is skipped rather than guessed. But the
    // project IS registered, and must not be offered a second registration.
    const fx = makeFixture();
    writePluginXml(fx, CLEAN_IMPL);
    writeMapComponent(fx, TPL, undefined,
      `    ReactiveDropDown reactScreen = new ReactiveDropDown(view, context, "web/index.html");\n` +
      `    DocumentedIntentFilter f = new DocumentedIntentFilter();\n` +
      `    f.addAction("${TPL_ACTION}", "React screen");\n` +
      `    this.registerDropDownReceiver(reactScreen, f);\n`);
    const r = runCli(fx, ['init']);

    expect(r.out).toContain('already registered');
    expect(r.out).not.toContain('Registered in');
    expect(r.out).not.toContain('broadcast bus is shared');
    expect(r.out).toContain(GENERIC_TRIGGER);
  });

  it('predicts the same for a renamed filter under --dry-run', () => {
    // Kills the mutant that keys "already registered" on the reactFilter
    // variable instead of the class: that would promise a fresh registration
    // and warn about a derived action the real run never writes.
    const fx = makeFixture();
    writePluginXml(fx, CLEAN_IMPL);
    writeMapComponent(fx, TPL, undefined,
      `    ReactiveDropDown reactScreen = new ReactiveDropDown(view, context, "web/index.html");\n` +
      `    DocumentedIntentFilter f = new DocumentedIntentFilter();\n` +
      `    f.addAction("${TPL_ACTION}", "React screen");\n` +
      `    this.registerDropDownReceiver(reactScreen, f);\n`);
    const r = runCli(fx, ['init', '--dry-run']);

    expect(r.out).toContain('already registered');
    expect(r.out).not.toContain('+ Register ReactiveDropDown');
    expect(r.out).not.toContain(TPL_ACTION);
    expect(r.out).not.toContain('broadcast bus is shared');
  });

  it('lists every colliding class and pluralises accordingly', () => {
    const fx = makeFixture();
    writeMultiPluginXml(fx, [
      ['gov.tak.api.plugin.IPlugin', `${TPL}.plugin.PluginTemplateLifecycle`],
      ['com.atak.plugins.impl.IToolbarItem', `${TPL}.plugin.PluginTemplateTool`],
    ]);
    const r = runCli(fx, ['init']);

    expect(r.out).toContain(`${TPL}.plugin.PluginTemplateLifecycle`);
    expect(r.out).toContain(`${TPL}.plugin.PluginTemplateTool`);
    expect(r.out).toContain('declares the same classes');
  });

  it('does not claim intents collide when no MapComponent was found', () => {
    const fx = makeFixture();
    writePluginXml(fx, 'com.atakmap.android.plugintemplate.plugin.PluginTemplateLifecycle');
    const r = runCli(fx, ['init']);

    expect(r.out).toContain('Not loaded');
    expect(r.out).not.toContain('broadcast bus is shared');
  });

  it('reports it under --dry-run without writing anything', () => {
    const fx = makeFixture();
    writePluginXml(fx, 'com.atakmap.android.plugintemplate.plugin.PluginTemplateLifecycle');
    const r = runCli(fx, ['init', '--dry-run']);

    expect(r.out).toContain('com.atakmap.android.plugintemplate');
    expect(existsSync(join(fx.root, 'web', 'src', 'App.tsx'))).toBe(false);
  });

  it('does not trip over a project with no plugin.xml at all', () => {
    const fx = makeFixture();
    const r = runCli(fx, ['init']);

    expect(r.status).toBe(0);
    expect(r.out).not.toContain('com.atakmap.android.plugintemplate');
  });
});

describe.skipIf(isWin)('init — tool icon', () => {
  const resDir = (fx: Fixture) => join(fx.root, 'app', 'src', 'main', 'res');
  const toolIcon = (fx: Fixture, density: string) =>
    join(resDir(fx), `drawable-${density}`, 'ic_reactive_tool.png');

  it('copies the full density set into an existing res/', () => {
    const fx = makeFixture();
    mkdirSync(resDir(fx), { recursive: true });
    runCli(fx, ['init']);

    for (const density of ['mdpi', 'hdpi', 'xhdpi', 'xxhdpi', 'xxxhdpi']) {
      expect(existsSync(toolIcon(fx, density))).toBe(true);
    }
  });

  it('leaves the host plugin its own identity — no launcher icon, no manifest edit', () => {
    const fx = makeFixture();
    mkdirSync(join(resDir(fx), 'drawable'), { recursive: true });
    const launcher = join(resDir(fx), 'drawable', 'ic_launcher.png');
    writeFileSync(launcher, 'theirs');
    const manifest = join(fx.root, 'app', 'src', 'main', 'AndroidManifest.xml');
    writeFileSync(manifest, '<manifest android:icon="@drawable/ic_launcher" />\n');

    runCli(fx, ['init']);

    expect(readFileSync(launcher, 'utf-8')).toBe('theirs');
    expect(readFileSync(manifest, 'utf-8')).toContain('@drawable/ic_launcher');
  });

  it('never overwrites an icon someone has already replaced', () => {
    const fx = makeFixture();
    mkdirSync(join(resDir(fx), 'drawable-xhdpi'), { recursive: true });
    writeFileSync(toolIcon(fx, 'xhdpi'), 'custom');

    runCli(fx, ['init']);

    expect(readFileSync(toolIcon(fx, 'xhdpi'), 'utf-8')).toBe('custom');
    // the densities it had not filled in are still copied
    expect(existsSync(toolIcon(fx, 'mdpi'))).toBe(true);
  });

  it('skips quietly when the project has no res/ at all', () => {
    const fx = makeFixture();
    const r = runCli(fx, ['init']);
    expect(r.out).toContain('res not found');
    expect(existsSync(resDir(fx))).toBe(false);
  });

  it('reports the copy under --dry-run without writing it', () => {
    const fx = makeFixture();
    mkdirSync(resDir(fx), { recursive: true });
    const r = runCli(fx, ['init', '--dry-run']);

    expect(r.out).toContain('+ Add ic_reactive_tool');
    expect(existsSync(toolIcon(fx, 'mdpi'))).toBe(false);
  });
});


describe.skipIf(isWin)('dev install — build and install, no server', () => {
  it('builds and installs but never opens a tunnel or starts Vite', () => {
    const fx = makeFixture();
    fx.addApk('debug', 'app-civ-debug.apk', Date.now());
    const r = runCli(fx, ['dev', 'install']);
    expect(r.status, r.out).toBe(0);

    expect(gradleCalls(fx).join()).toContain('assembleCivDebug');
    expect(fx.calls().some((c) => c.startsWith('adb install'))).toBe(true);
    expect(fx.calls().some((c) => c.startsWith('adb reverse tcp:'))).toBe(false);
    expect(fx.calls().some((c) => c.includes('vite'))).toBe(false);
  });

  it('does not fail when the port is busy — it needs no port', async () => {
    const fx = makeFixture();
    fx.addApk('debug', 'app-civ-debug.apk', Date.now());
    const r = await withPortHeld(fx.port, () => runCli(fx, ['dev', 'install']));
    expect(r.status).toBe(0);
    expect(fx.calls().some((c) => c.startsWith('adb install'))).toBe(true);
  });

  it('still passes the resolved port to Gradle so the APK bakes it', () => {
    const fx = makeFixture();
    fx.addApk('debug', 'app-civ-debug.apk', Date.now());
    const r = runCli(fx, ['dev', 'install']);
    expect(r.status, r.out).toBe(0);
    expect(gradleCalls(fx).join()).toContain(`-PdevServerPort=${fx.port}`);
  });
});

describe.skipIf(isWin)('dev — subcommand routing', () => {
  it('rejects an unknown dev subcommand', () => {
    const fx = makeFixture();
    const r = runCli(fx, ['dev', 'bogus']);
    expect(r.status).toBe(1);
    expect(r.out).toContain('unknown "dev bogus"');
    expect(fx.calls()).toHaveLength(0);
  });

  it('treats a flag after dev as the full cycle, not a subcommand', () => {
    const fx = makeFixture();
    fx.addApk('debug', 'app-civ-debug.apk', Date.now());
    const p = testPort();
    const r = runCli(fx, ['dev', '--port', String(p)]);
    expect(r.status, r.out).toBe(0);
    expect(gradleCalls(fx).join()).toContain(`-PdevServerPort=${p}`);
    expect(fx.calls()).toContain(`adb reverse tcp:${p} tcp:${p}`);
  });
});

describe.skipIf(isWin)('build — web asset verification', () => {
  /** Minimal zip (no compression) so the check can be exercised without Gradle. */
  function writeZip(path: string, names: string[]): void {
    const locals: Buffer[] = [];
    const central: Buffer[] = [];
    let offset = 0;
    for (const name of names) {
      const n = Buffer.from(name, 'utf8');
      const lh = Buffer.alloc(30);
      lh.writeUInt32LE(0x04034b50, 0);
      lh.writeUInt16LE(n.length, 26);
      locals.push(lh, n);
      const ch = Buffer.alloc(46);
      ch.writeUInt32LE(0x02014b50, 0);
      ch.writeUInt16LE(n.length, 28);
      ch.writeUInt32LE(offset, 42);
      central.push(ch, n);
      offset += 30 + n.length;
    }
    const cd = Buffer.concat(central);
    const eocd = Buffer.alloc(22);
    eocd.writeUInt32LE(0x06054b50, 0);
    eocd.writeUInt16LE(names.length, 8);
    eocd.writeUInt16LE(names.length, 10);
    eocd.writeUInt32LE(cd.length, 12);
    eocd.writeUInt32LE(offset, 16);
    writeFileSync(path, Buffer.concat([...locals, cd, eocd]));
  }

  const releaseApk = (fx: Fixture) =>
    join(fx.root, 'app', 'build', 'outputs', 'apk', 'civ', 'release', 'app-release.apk');

  function prepareRelease(fx: Fixture, names: string[]): void {
    fx.addApk('release', 'app-release.apk', Date.now());
    writeZip(releaseApk(fx), names);
  }

  it('fails when the web assets did not make it into the APK', () => {
    const fx = makeFixture();
    prepareRelease(fx, ['AndroidManifest.xml', 'classes.dex']);
    const r = runCli(fx, ['build']);

    expect(r.status).toBe(1);
    expect(r.out).toContain('Web assets are missing');
    // the failure this guards: dev works off Vite, release ships a blank panel
    expect(r.out).toContain('blank panel');
  });

  it('passes and reports the count when they are bundled', () => {
    const fx = makeFixture();
    prepareRelease(fx, [
      'AndroidManifest.xml',
      'assets/web/index.html',
      'assets/web/assets/index-abc.js',
    ]);
    const r = runCli(fx, ['build']);

    expect(r.status).toBe(0);
    expect(r.out).toContain('Web assets bundled (2 files)');
    expect(r.out).toContain('Release APK:');
  });

  it('warns rather than failing when the APK cannot be read as a zip', () => {
    const fx = makeFixture();
    fx.addApk('release', 'app-release.apk', Date.now());
    writeFileSync(releaseApk(fx), 'not a zip');
    const r = runCli(fx, ['build']);

    expect(r.status).toBe(0);
    expect(r.out).toContain('could not read the APK');
  });
});
