import { appendFileSync, existsSync, lstatSync, mkdirSync, readdirSync, readFileSync, writeFileSync, cpSync } from 'fs';
import { join, basename } from 'path';
import {
  CLI_VERSION,
  SUPPORTED_ATAK_VERSIONS,
  findProjectRoot,
  appendIfMissing,
  detectAtakVersion,
  detectInstallType,
  getAarVersion,
  addAarDependency,
  removeSourceInstall,
  findMapComponents,
  deriveIntentAction,
  readPluginImpls,
  readRegisteredActions,
  hasRegistrationInsertPoint,
  isReactiveRegistered,
  isTemplateOwned,
  TEMPLATE_PACKAGE,
  injectReactiveRegistration,
  exec,
  log,
  logStep,
  logDone,
  logError,
} from '../utils.js';

/** Density buckets the icon template ships, see scripts/generate-icons.py. */
const ICON_DENSITIES = ['mdpi', 'hdpi', 'xhdpi', 'xxhdpi', 'xxxhdpi'];

/** Present in the current web build task and nowhere else; marks it as up to date. */
const WEB_BUILD_SWITCH = 'atakReactive.buildWeb';

/**
 * The web build task init wrote before WEB_BUILD_SWITCH existed (the only version
 * ever generated). Matched so a re-run can upgrade it; a task that doesn't match
 * was hand-edited, and init leaves it alone.
 */
const LEGACY_WEB_BUILD_TASK =
  /(?:\/\/ atak-reactive: build web assets before assembling APK\s*\n)?task buildWebAssets\(type: Exec\) \{\s*\n\s*workingDir "\$\{rootDir\}\/web"\s*\n\s*commandLine 'npm', 'run', 'build'\s*\n\}\s*\npreBuild\.dependsOn buildWebAssets[ \t]*\n?/;

/**
 * The web/vite.config.ts init wrote before it had strictPort and devServerPort
 * support. CLI 0.1.x all shipped this one; every release since ships the current
 * template. Only an unedited copy is replaced, so a config someone changed is
 * never lost.
 */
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

/**
 * The rules in templates/proguard-snippet.txt, in order, each found by the annotation
 * it keeps. The @ matters: a rule about the annotation class itself keeps no methods.
 * Checked one by one, so a project set up before a rule existed gets just
 * that one on a re-run.
 */
const PROGUARD_RULES = ['@android.webkit.JavascriptInterface', '@com.atakmap.android.reactive.AsyncBridgeMethod'];

function missingProguardRules(proguard: string): string[] {
  return PROGUARD_RULES.filter((annotation) => !proguard.includes(annotation));
}

/** Config names in the order Vite looks for them; it loads the first one that exists. */
const VITE_CONFIG_NAMES = ['js', 'mjs', 'ts', 'cjs', 'mts', 'cts'].map((ext) => `vite.config.${ext}`);

/** The config Vite would load from web/, or undefined when there is none. */
function findViteConfig(webDir: string): string | undefined {
  return VITE_CONFIG_NAMES.find((name) => existsSync(join(webDir, name)));
}

/** Whether a config mentions both settings, ignoring commented-out lines and `strictPort: false`. */
function hasDevPortSupport(config: string): boolean {
  const code = config.replace(/^\s*(?:\/\/|\/?\*).*$/gm, '');
  return /\bstrictPort\b(?!['"]?\s*:\s*false)/.test(code) && code.includes('devServerPort');
}

/** Printed when a customised Vite config lacks the dev server port support. */
function viteConfigGuidance(name: string): string[] {
  return [
    `Warning: web/${name} has been customised, so init left it alone.`,
    '  It is missing strictPort or devServerPort support. The debug APK only looks for the',
    '  dev server on devServerPort (local.properties, default 5173). Without these settings,',
    '  running vite directly can start on another port, and the panel will not find it.',
    `  Add this to web/${name}:`,
    '',
    "    import { loadEnv } from 'vite';",
    "    import { existsSync, readFileSync } from 'fs';",
    '',
    "    const env = loadEnv('development', process.cwd(), '');",
    "    const props = existsSync('../local.properties') ? readFileSync('../local.properties', 'utf-8') : '';",
    '    const port =',
    '      Number(env.ATAK_DEV_PORT) ||',
    '      Number(/^\\s*devServerPort\\s*=\\s*(\\d+)/m.exec(props)?.[1]) ||',
    '      5173;',
    '',
    '  and set these in its server block, replacing any existing port:',
    '',
    '    server: { port, strictPort: true }',
    '',
  ];
}

/** Files init scaffolds into web/ as is. */
const WEB_TEMPLATE_FILES = [
  'tsconfig.json',
  'vite.config.ts',
  'index.html',
  'src/main.tsx',
  'src/App.tsx',
  'src/vite-env.d.ts',
];

/** What the rest of the scaffold relies on in each file, for when the developer's own is kept. */
const WEB_FILE_NEEDS: Record<string, string> = {
  'vite.config.ts': "base: './' and build.outDir: 'dist-assets/web'",
  'index.html': '<div id="root"></div> and <script type="module" src="/src/main.tsx"></script>',
  'src/main.tsx': 'code that renders App into #root',
  'src/App.tsx': 'a named export: export function App()',
  'src/vite-env.d.ts': '/// <reference types="vite/client" />',
};

/** Whether anything is at path. Unlike existsSync, true for a dangling link, which a copy would write through. */
function isTaken(path: string): boolean {
  return lstatSync(path, { throwIfNoEntry: false }) !== undefined;
}

/** Existing web/ files a scaffold keeps, as template name -> the developer's file name. */
function findKeptWebFiles(webDir: string): Map<string, string> {
  const kept = new Map<string, string>();
  for (const file of WEB_TEMPLATE_FILES) {
    const existing = (file === 'vite.config.ts' && findViteConfig(webDir)) || file;
    if (isTaken(join(webDir, existing))) kept.set(file, existing);
  }
  return kept;
}

/** Without most of these the build passes and the panel is blank, so say so up front. */
function keptWebFilesWarning(kept: Map<string, string>): string[] {
  const needs = [...kept].filter(([file]) => WEB_FILE_NEEDS[file]);
  if (!needs.length) return [];
  return [
    'Warning: init kept files that were already in web/. Check that they have what the',
    '  scaffold needs, or the build can fail, or pass and leave the panel blank:',
    ...needs.map(([file, existing]) => `    web/${existing}: ${WEB_FILE_NEEDS[file]}`),
  ];
}

/** The line in the scaffolded src/main.tsx that needs Vite's types to compile. */
const MAIN_USES_VITE_ENV = 'const isDev = import.meta.env.DEV;';

/** A file's text, or '' if it can't be read (a dangling link, a link to a directory, no permission). */
function readTextIfReadable(path: string): string {
  try {
    return readFileSync(path, 'utf-8');
  } catch {
    return '';
  }
}

/** Whether a TypeScript file under dir references vite/client or declares import.meta.env itself. */
function sourceHasViteTypes(dir: string): boolean {
  let entries;
  try {
    entries = readdirSync(dir, { withFileTypes: true });
  } catch {
    return false;
  }
  return entries.some((entry) => {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) return sourceHasViteTypes(path);
    if (!/\.[cm]?tsx?$/.test(entry.name)) return false;
    return /^\s*(?:\/\/\/\s*<reference\s+types=["']vite\/client["']|(?:declare\s+)?interface\s+ImportMeta\s*\{[^}]*\benv\b)/m
      .test(readTextIfReadable(path));
  });
}

/**
 * Whether web/src already gets Vite's types. Deliberately narrow: a second
 * reference is harmless, while a wrong yes leaves the build broken.
 */
function hasViteTypes(webDir: string): boolean {
  return (
    sourceHasViteTypes(join(webDir, 'src')) ||
    ['tsconfig.json', 'tsconfig.app.json'].some((name) =>
      /"types"\s*:\s*\[[^\]]*"vite\/client"/.test(
        readTextIfReadable(join(webDir, name)).replace(/\/\*[\s\S]*?\*\/|\/\/.*$/gm, ''),
      ),
    )
  );
}

/** Ignore line endings and trailing whitespace, which editors and git change on their own. */
function normalizeText(text: string): string {
  return text.replace(/[ \t\r]+$/gm, '').trimEnd();
}

/**
 * Builds web/ before every APK, unless gradle.properties sets
 * atakReactive.buildWeb=false. That switch has to live in the project: a build
 * server that can't run Node (TAK's third-party signing pipeline runs a plain
 * `./gradlew assembleCivRelease`) can't be handed `-x buildWebAssets`, so such a
 * plugin commits web/dist-assets and turns the npm step off.
 *
 * Inputs and outputs are declared so Gradle skips the task when nothing in web/
 * changed. The release check stops a build with no bundle from signing an APK
 * whose panel is blank.
 */
const WEB_BUILD_TASK = `
// atak-reactive: build the React UI in web/ before assembling the APK.
// To ship a prebuilt, committed web/dist-assets instead (e.g. for a build server
// without Node), set atakReactive.buildWeb=false in gradle.properties.
def atakReactiveBuildWeb = (findProperty('${WEB_BUILD_SWITCH}') ?: 'true').toString() != 'false'
task buildWebAssets(type: Exec) {
    onlyIf { atakReactiveBuildWeb }
    workingDir "\${rootDir}/web"
    commandLine 'npm', 'run', 'build'
    inputs.files(fileTree("\${rootDir}/web") { exclude 'node_modules/**', 'dist-assets/**', 'dist/**' })
    outputs.dir("\${rootDir}/web/dist-assets")
}
preBuild.dependsOn buildWebAssets

// atak-reactive: a release build without the web bundle would sign an APK whose
// panel is blank, so fail it instead.
tasks.matching { it.name ==~ /merge\\w*ReleaseAssets/ }.configureEach {
    doFirst {
        if (!rootProject.file('web/dist-assets/web/index.html').exists()) {
            throw new GradleException("web/dist-assets/web/index.html is missing, so the APK would show a blank panel. " +
                    (atakReactiveBuildWeb ? "The web build produced no bundle; check the buildWebAssets output."
                            : "${WEB_BUILD_SWITCH}=false: build web/ (npx @atak-reactive/cli build) and commit web/dist-assets."))
        }
    }
}
`;

/**
 * True when build.gradle already packages web/dist-assets. Looks for the
 * assets.srcDirs entry itself: the web build task also mentions dist-assets.
 */
function hasAssetsSrcDir(gradle: string): boolean {
  return /assets\.srcDirs?\s*(?:\+=|=)?\s*\[?[^\n]*dist-assets/.test(gradle);
}

/** True when gradle.properties turns the Gradle web build off (a committed bundle). */
function usesPrebuiltWeb(root: string): boolean {
  const props = join(root, 'gradle.properties');
  if (!existsSync(props)) return false;
  return new RegExp(`^\\s*${WEB_BUILD_SWITCH.replace('.', '\\.')}\\s*=\\s*false\\s*$`, 'm')
    .test(readFileSync(props, 'utf-8'));
}

/**
 * Warn when the plugin still hands ATAK the template's implementation class.
 *
 * ATAK's AtakPluginRegistry de-duplicates plugin extensions by implementation
 * class name across every installed plugin — one shared map, keyed on the
 * class string alone — and AtakBroadcast actions are process-wide within ATAK.
 * A project still on the template's package therefore collides with every
 * other unrenamed template-derived plugin on the same device: one of them is
 * silently skipped — it just reads "Not loaded" in ATAK's plugin manager, with
 * no error — and their intent actions cross-fire.
 *
 * `init` deliberately only reports this. Renaming someone's Java package
 * rewrites their source tree, their plugin.xml and their manifest, which is far
 * beyond what adding a React screen to a plugin should do.
 *
 * Returns the lines so the dry-run can report the same thing the real run
 * prints. Both paths hand in the actions the project will actually listen on,
 * decided the same way, so the two cannot disagree about this warning.
 */
function templatePackageWarning(appDir: string, intentActions: string[]): string[] {
  // Two independent hazards, read off two independent strings. plugin.xml can
  // be renamed without the Java package moving (it is a one-line edit, so it
  // tends to happen first), which leaves the intent action still colliding, and
  // gating both on plugin.xml would miss exactly that case.
  const collidingImpls = readPluginImpls(appDir).filter(isTemplateOwned);
  const collidingActions = intentActions.filter(isTemplateOwned);
  if (collidingImpls.length === 0 && collidingActions.length === 0) return [];

  const lines = [
    `Warning: this plugin still uses the ATAK template's package, ${TEMPLATE_PACKAGE}.`,
  ];

  if (collidingImpls.length > 0) {
    lines.push(
      '',
      '  ATAK identifies a plugin by the implementation class named in plugin.xml,',
      '  and de-duplicates across every plugin installed on the device:',
      ...collidingImpls.map((impl) => `    ${impl}`),
      `  Any other plugin built from the template declares the same ${
        collidingImpls.length === 1 ? 'class' : 'classes'
      }, and`,
      '  whichever ATAK scans second is silently skipped: it shows as "Not loaded"',
      '  and will not enable, with nothing logged as an error. Which plugin loses',
      '  is arbitrary and can change between installs.',
    );
  }

  if (collidingActions.length > 0) {
    lines.push(
      '',
      `  The intent ${collidingActions.length === 1 ? 'action' : 'actions'} for your React screen ${
        collidingActions.length === 1 ? 'is' : 'are'
      } namespaced on that package too:`,
      ...collidingActions.map((action) => `    ${action}`),
      "  ATAK's broadcast bus is shared by every loaded plugin, so two unrenamed",
      "  plugins trigger each other's screens.",
    );
  }

  lines.push(
    '',
    '  Rename the Java package before you publish, and update the impl= in',
    '  app/src/main/assets/plugin.xml to match.',
  );
  return lines;
}

/**
 * Drop `ic_reactive_tool` into the host plugin's res/ so it can brand its
 * side-menu entry with the atak-reactive mark if it wants to.
 *
 * Deliberately additive: this writes one new drawable name and nothing else. A
 * host plugin owns its own identity, so we never touch its `ic_launcher` or its
 * manifest, and we skip any density it has already filled in rather than
 * overwriting art someone may have replaced on purpose.
 */
function copyToolIcon(appDir: string): 'copied' | 'present' | 'no-res' {
  const resDir = join(appDir, 'src', 'main', 'res');
  if (!existsSync(resDir)) return 'no-res';

  const templates = join(__dirname, 'templates', 'res');
  let copied = 0;
  for (const density of ICON_DENSITIES) {
    const dest = join(resDir, `drawable-${density}`, 'ic_reactive_tool.png');
    if (existsSync(dest)) continue;
    mkdirSync(join(resDir, `drawable-${density}`), { recursive: true });
    cpSync(join(templates, `drawable-${density}`, 'ic_reactive_tool.png'), dest);
    copied++;
  }
  return copied > 0 ? 'copied' : 'present';
}

/**
 * Ensure the project's .gitignore covers what we generate — and, importantly,
 * `local.properties`, which holds tak.gov Artifactory credentials
 * (takrepo.user / takrepo.password). The ATAK plugin template ships without a
 * .gitignore at all, so without this a `git add .` publishes those credentials.
 *
 * Runs on EVERY init (including "already up to date"), because existing projects
 * scaffolded by older versions still need the protection.
 */
function ensureGitignore(root: string): void {
  logStep('Updating .gitignore...');
  const gitignore = join(root, '.gitignore');
  if (!existsSync(gitignore)) {
    writeFileSync(gitignore, '');
  }
  const added: string[] = [];
  // A plugin that ships a prebuilt bundle commits dist-assets, so don't re-ignore it.
  if (
    !usesPrebuiltWeb(root) &&
    appendIfMissing(gitignore, 'dist-assets', '\n# atak-reactive build output\ndist-assets/\n')
  ) {
    added.push('dist-assets/');
  }
  if (appendIfMissing(gitignore, 'node_modules', '\n# npm\nnode_modules/\n')) {
    added.push('node_modules/');
  }
  if (
    existsSync(join(root, 'local.properties')) ||
    existsSync(join(root, 'template.local.properties'))
  ) {
    if (
      appendIfMissing(
        gitignore,
        'local.properties',
        '\n# local machine config — contains SDK paths and tak.gov credentials\nlocal.properties\n',
      )
    ) {
      added.push('local.properties');
    }
  }
  log(added.length ? `.gitignore updated (${added.join(', ')})` : '.gitignore already up to date');
}


/**
 * Gradle loads gradle.properties into project properties, never local.properties —
 * so `project.properties['devServerPort']` is always null and the resValue silently
 * falls back to its default. Read the file explicitly.
 */
function localPropertyResValue(resName: string, key: string, fallback: string): string {
  return (
    `\n            resValue "string", "${resName}", {` +
    `\n                def v = project.findProperty('${key}')` +
    `\n                if (v == null) {` +
    `\n                    def f = rootProject.file('local.properties')` +
    `\n                    if (f.exists()) {` +
    `\n                        def props = new Properties()` +
    `\n                        f.withInputStream { props.load(it) }` +
    `\n                        v = props.getProperty('${key}')` +
    `\n                    }` +
    `\n                }` +
    `\n                return v ?: '${fallback}'` +
    `\n            }()`
  );
}


/**
 * Patches that must run on EVERY init, including the early-return paths for an
 * existing AAR install. All are idempotent ("already present" guards). A project
 * scaffolded before these settings existed can only acquire them here; otherwise
 * init reports "Already on <version>" and changes nothing.
 */
function applyAlwaysOnPatches(
  root: string,
  buildGradle: string,
  opts: { dryRun?: boolean },
): string[] {
  // Runs ahead of every early return, so under --dry-run nothing here may touch
  // disk. Each branch describes what it would do; the caller prints it.
  const pending: string[] = [];
  if (!existsSync(buildGradle)) return pending;

  // 7. Patch build.gradle — dev server host for wireless debugging
  const gradleForDevHost = readFileSync(buildGradle, 'utf-8');
  if (gradleForDevHost.includes('atak_reactive_dev_host')) {
    if (!opts.dryRun) log('Dev server host resValue already present');
  } else {
    const debugBlockMatch = /buildTypes\s*\{[\s\S]*?debug\s*\{/.exec(gradleForDevHost);
    if (debugBlockMatch) {
      if (opts.dryRun) {
        pending.push('Add dev server host resValue to debug build type');
      } else {
        const insertAfter = debugBlockMatch.index + debugBlockMatch[0].length;
        const devHostLines =
          "\n            // atak-reactive: dev server host (set devServerHost in local.properties for wireless debugging)" +
          localPropertyResValue('atak_reactive_dev_host', 'devServerHost', 'localhost');
        const patched = gradleForDevHost.slice(0, insertAfter) + devHostLines + gradleForDevHost.slice(insertAfter);
        writeFileSync(buildGradle, patched);
        log('Added dev server host resValue to debug build type');
      }
    } else {
      log('Warning: Could not find buildTypes.debug block — add manually if needed for wireless debugging');
    }
  }

  // 7b. Patch build.gradle — dev server port, so each plugin can hold its own
  const gradleForDevPort = readFileSync(buildGradle, 'utf-8');
  if (gradleForDevPort.includes('atak_reactive_dev_port')) {
    if (!opts.dryRun) log('Dev server port resValue already present');
  } else {
    const debugPortMatch = /buildTypes\s*\{[\s\S]*?debug\s*\{/.exec(gradleForDevPort);
    if (debugPortMatch) {
      if (opts.dryRun) {
        pending.push('Add dev server port resValue to debug build type');
      } else {
        const insertAfter = debugPortMatch.index + debugPortMatch[0].length;
        const devPortLines =
          "\n            // atak-reactive: dev server port (set devServerPort in local.properties to run two plugins at once)" +
          localPropertyResValue('atak_reactive_dev_port', 'devServerPort', '5173');
        const patched = gradleForDevPort.slice(0, insertAfter) + devPortLines + gradleForDevPort.slice(insertAfter);
        writeFileSync(buildGradle, patched);
        log('Added dev server port resValue to debug build type');
      }
    } else {
      log('Warning: Could not find buildTypes.debug block — add the dev server port resValue manually');
    }
  }

  // 8. Web build task. Here rather than with the one-time scaffold steps so that
  // projects init set up earlier get the upgraded task too.
  const gradleForWebTask = readFileSync(buildGradle, 'utf-8');
  if (gradleForWebTask.includes(WEB_BUILD_SWITCH)) {
    if (!opts.dryRun) log('Gradle web build task already present');
  } else if (LEGACY_WEB_BUILD_TASK.test(gradleForWebTask)) {
    if (opts.dryRun) {
      pending.push(`Upgrade buildWebAssets Gradle task (${WEB_BUILD_SWITCH} switch, incremental, release check)`);
    } else {
      writeFileSync(buildGradle, gradleForWebTask.replace(LEGACY_WEB_BUILD_TASK, WEB_BUILD_TASK.trimStart()));
      log(`Upgraded buildWebAssets Gradle task (${WEB_BUILD_SWITCH} switch, incremental, release check)`);
    }
  } else if (gradleForWebTask.includes('buildWebAssets')) {
    log('Warning: app/build.gradle has a customised buildWebAssets task, so init left it alone.');
    log(`  To let a build server without Node use a committed bundle, add an onlyIf on ${WEB_BUILD_SWITCH};`);
    log('  see "Building without Node" in the atak-reactive README.');
  } else if (opts.dryRun) {
    pending.push('Add buildWebAssets Gradle task to build.gradle');
  } else {
    writeFileSync(buildGradle, gradleForWebTask.trimEnd() + '\n' + WEB_BUILD_TASK);
    log('Added Gradle task to build web assets before the APK');
  }

  // 9. Vite config. The old template has `port: 5173` and no strictPort, so
  // Vite walks to the next free port while the APK still probes the configured one.
  const viteConfigName = findViteConfig(join(root, 'web'));
  if (viteConfigName) {
    const viteConfig = join(root, 'web', viteConfigName);
    const current = readFileSync(viteConfig, 'utf-8');
    if (viteConfigName === 'vite.config.ts' && normalizeText(current) === normalizeText(LEGACY_VITE_CONFIG)) {
      if (opts.dryRun) {
        pending.push('Update web/vite.config.ts (adds strictPort + devServerPort support)');
      } else {
        const backup = `${viteConfig}.bak`;
        const keepBackup = existsSync(backup);
        if (!keepBackup) writeFileSync(backup, current);
        cpSync(join(__dirname, 'templates', 'web', 'vite.config.ts'), viteConfig);
        log('Updated web/vite.config.ts for strictPort + devServerPort');
        log(
          keepBackup
            ? '  kept the existing web/vite.config.ts.bak (the replaced file was an unedited template)'
            : '  previous version saved as web/vite.config.ts.bak',
        );
      }
    } else if (!hasDevPortSupport(current)) {
      viteConfigGuidance(viteConfigName).forEach((line) => log(line));
    }
  }

  // 9a. Vite's types. init used to scaffold a main.tsx that needs them without the
  // file that loads them, so `npm run build` failed (#132). A web/ without a
  // package.json gets the file from the scaffold instead.
  const webDir = join(root, 'web');
  const mainTsx = join(webDir, 'src', 'main.tsx');
  if (
    existsSync(join(webDir, 'package.json')) &&
    readTextIfReadable(mainTsx).includes(MAIN_USES_VITE_ENV) &&
    !hasViteTypes(webDir)
  ) {
    const viteEnv = join(webDir, 'src', 'vite-env.d.ts');
    if (isTaken(viteEnv)) {
      log("Warning: src/main.tsx uses import.meta.env, but nothing in web/ loads Vite's types,");
      log('  so `npm run build` fails. web/src/vite-env.d.ts exists, so init left it alone. It needs:');
      log('    /// <reference types="vite/client" />');
    } else if (opts.dryRun) {
      pending.push("Add web/src/vite-env.d.ts (Vite's types, which src/main.tsx needs to build)");
    } else {
      cpSync(join(__dirname, 'templates', 'web', 'src', 'vite-env.d.ts'), viteEnv);
      log("Added web/src/vite-env.d.ts (Vite's types, which src/main.tsx needs to build)");
    }
  }

  return pending;
}

export function init(opts: { embedded?: boolean; dryRun?: boolean } = {}): void {
  if (opts.dryRun) {
    console.log('\n  atak-reactive init (dry run)\n');
  } else {
    console.log('\n  atak-reactive init\n');
  }

  // 1. Find project root
  const root = findProjectRoot();
  if (!root) {
    logError('Could not find settings.gradle. Run this from an ATAK plugin project root.');
    process.exit(1);
  }
  log(`Project root: ${root}`);

  const appDir = join(root, 'app');
  const buildGradle = join(appDir, 'build.gradle');
  const proguardFile = join(appDir, 'proguard-gradle.txt');

  if (!existsSync(buildGradle)) {
    logError(`${buildGradle} not found. Is this an ATAK plugin project?`);
    process.exit(1);
  }

  // 2. Detect ATAK version
  const atakVersion = detectAtakVersion(buildGradle);
  if (atakVersion) {
    log(`Detected ATAK version: ${atakVersion}`);
  } else {
    log('Warning: Could not detect ATAK_VERSION from build.gradle');
  }

  if (atakVersion && !SUPPORTED_ATAK_VERSIONS.includes(atakVersion)) {
    logError(
      `ATAK ${atakVersion} is not supported. Supported versions: ${SUPPORTED_ATAK_VERSIONS.join(', ')}`,
    );
    process.exit(1);
  }

  const effectiveAtakVersion = atakVersion ?? '5.6.0';

  // 3. Detect existing installation
  const installType = detectInstallType(appDir, buildGradle);
  const installedVersion = installType === 'aar' ? getAarVersion(buildGradle) : null;

  // Safety fixes apply on every run, before any early return — projects scaffolded
  // by older versions still need them.
  if (!opts.dryRun) {
    ensureGitignore(root);
  }
  const pendingPatches = applyAlwaysOnPatches(root, buildGradle, opts);

  // Already matches the version this CLI provides.
  // NOTE: this means "matches the running CLI", not "matches npm latest" — a stale
  // npx cache can make an old version look current. index.ts warns when that happens.
  if (installType === 'aar' && installedVersion === CLI_VERSION) {
    log(`Already on ${CLI_VERSION} (the version this CLI installs).`);
    if (opts.dryRun && pendingPatches.length) {
      log('');
      log('Would apply:');
      pendingPatches.forEach((p) => log(`  + ${p}`));
      log('');
      log('Run without --dry-run to apply.');
    }
    return;
  }

  // --- Update path: existing AAR install, different version ---
  if (installType === 'aar') {
    log(`Existing AAR installation detected (${installedVersion}).`);
    log(`This CLI installs: ${CLI_VERSION}`);

    if (opts.dryRun) {
      log('');
      log('Would update:');
      log(`  implementation dependency → ${CLI_VERSION}`);
      log(`  @atak-reactive/sdk → ^${CLI_VERSION} in web/package.json`);
      pendingPatches.forEach((p) => log(`  + ${p}`));
      log('');
      log('Run without --dry-run to apply.');
      return;
    }

    // 1. Bump AAR version
    logStep('Updating AAR dependency...');
    const result = addAarDependency(buildGradle, effectiveAtakVersion, CLI_VERSION);
    log(`${installedVersion} → ${CLI_VERSION} (${result})`);

    // 2. Update SDK version in web/package.json
    logStep('Updating SDK dependency...');
    updateWebPackageJson(root);

    // 3. npm install
    logStep('Installing dependencies...');
    const webDir = join(root, 'web');
    const { ok } = exec('npm install', webDir);
    log(ok ? 'npm install complete' : 'Warning: npm install failed');

    logDone(`Updated to ${CLI_VERSION}. Run 'npx @atak-reactive/cli dev' to test.`);
    return;
  }

  // --- Migration path: source-copy install → AAR ---
  if (installType === 'source') {
    log('Existing source-copy installation detected.');
    log('Migrating to AAR dependency...');

    if (opts.dryRun) {
      log('');
      log('Would migrate:');
      log('  1. Remove com/atakmap/android/reactive/ (source files)');
      log(`  2. Add implementation "dev.atakreactive:bridge-${effectiveAtakVersion}:${CLI_VERSION}"`);
      log(`  3. Update @atak-reactive/sdk → ^${CLI_VERSION} in web/package.json`);
      pendingPatches.forEach((p, i) => log(`  ${i + 4}. ${p}`));
      log('');
      log('Run without --dry-run to apply.');
      return;
    }

    // 1. Remove source files
    logStep('Removing source-copy files...');
    const removed = removeSourceInstall(appDir, root);
    log(`Removed ${removed} files`);

    // 2. Add AAR dependency
    logStep('Adding AAR dependency...');
    addAarDependency(buildGradle, effectiveAtakVersion, CLI_VERSION);
    log(`Added implementation "dev.atakreactive:bridge-${effectiveAtakVersion}:${CLI_VERSION}"`);

    // 3. Update SDK version in web/package.json
    logStep('Updating SDK dependency...');
    updateWebPackageJson(root);

    // 4. npm install
    logStep('Installing dependencies...');
    const webDir = join(root, 'web');
    const { ok } = exec('npm install', webDir);
    log(ok ? 'npm install complete' : 'Warning: npm install failed');

    logDone(`Migrated to AAR. Your MapComponent and custom bridges are unchanged.`);
    return;
  }

  // --- Fresh install path ---

  if (opts.dryRun) {
    const gradleRaw = readFileSync(buildGradle, 'utf-8');
    const webDir = join(root, 'web');
    const gitignore = join(root, '.gitignore');

    log('');

    // AAR dependency
    if (gradleRaw.includes('dev.atakreactive')) {
      log('  ✓ AAR dependency already present');
    } else {
      log(`  + Add implementation "dev.atakreactive:bridge-${effectiveAtakVersion}:${CLI_VERSION}" to build.gradle`);
    }

    // Webkit
    if (gradleRaw.includes('androidx.webkit')) {
      log('  ✓ androidx.webkit already present');
    } else {
      log("  + Add implementation 'androidx.webkit:webkit:1.12.1' to build.gradle");
    }

    // Assets srcDir
    if (hasAssetsSrcDir(gradleRaw)) {
      log('  ✓ assets.srcDirs already configured');
    } else {
      log('  + Add assets.srcDirs for web build output to build.gradle');
    }

    // applyAlwaysOnPatches reports its own "+" lines, so the two cannot disagree.
    if (gradleRaw.includes('atak_reactive_dev_host')) {
      log('  ✓ Dev server host resValue already present');
    }
    if (gradleRaw.includes('atak_reactive_dev_port')) {
      log('  ✓ Dev server port resValue already present');
    }
    pendingPatches.forEach((p) => log(`  + ${p}`));

    if (gradleRaw.includes(WEB_BUILD_SWITCH)) {
      log('  ✓ Gradle web build task already present');
    }

    // Proguard
    if (existsSync(proguardFile)) {
      const missing = missingProguardRules(readFileSync(proguardFile, 'utf-8'));
      for (const annotation of PROGUARD_RULES) {
        const name = annotation.split('.').pop();
        log(missing.includes(annotation)
          ? `  + Add ${name} keep rule to proguard-gradle.txt`
          : `  ✓ ${name} keep rule already present`);
      }
    } else {
      log('  ⚠ proguard-gradle.txt not found — will skip');
    }

    // Web folder
    if (existsSync(join(webDir, 'package.json'))) {
      log('  ✓ web/ folder already exists');
    } else {
      log('  + Create web/ folder with React + Vite + TypeScript');
      const kept = findKeptWebFiles(webDir);
      for (const existing of kept.values()) log(`  ✓ web/${existing} already exists, will be kept`);
      keptWebFilesWarning(kept).forEach((line) => log(`  ${line}`));
      log('  + Run npm install in web/');
    }

    // Tool icon
    if (existsSync(join(appDir, 'src', 'main', 'res', 'drawable-mdpi', 'ic_reactive_tool.png'))) {
      log('  ✓ ic_reactive_tool already present');
    } else {
      log('  + Add ic_reactive_tool to res/drawable-* (existing icons untouched)');
    }

    // Gitignore
    const gi = existsSync(gitignore) ? readFileSync(gitignore, 'utf-8') : '';
    const wants: Array<[string, boolean]> = [
      ['dist-assets/', gi.includes('dist-assets')],
      ['node_modules/', gi.includes('node_modules')],
      [
        'local.properties',
        gi.includes('local.properties') ||
          !(
            existsSync(join(root, 'local.properties')) ||
            existsSync(join(root, 'template.local.properties'))
          ),
      ],
    ];
    for (const [entry, present] of wants) {
      if (present) log(`  ✓ .gitignore already has ${entry}`);
      else log(`  + Add ${entry} to .gitignore`);
    }

    // MapComponent registration
    // The actions the project will listen on after a real run, decided by the
    // same three outcomes the real run has — so the warning below matches it.
    let dryRunActions: string[] = [];
    if (!opts.embedded) {
      const mapComponents = findMapComponents(appDir);
      if (mapComponents.length === 0) {
        log('  ⚠ No MapComponent found — manual registration needed');
      } else if (mapComponents.length === 1) {
        const comp = mapComponents[0]!;
        const content = readFileSync(comp.filePath, 'utf-8');
        if (isReactiveRegistered(content)) {
          // Read, not derived: an action already in the file may have been
          // edited by hand, and warning about a string that is not in the
          // project would be worse than saying nothing.
          dryRunActions = readRegisteredActions(comp.filePath);
          log(`  ✓ ReactiveDropDown already registered in ${comp.relativePath}`);
        } else if (!hasRegistrationInsertPoint(content)) {
          log(`  ⚠ Could not find registerDropDownReceiver in ${comp.relativePath} — manual registration needed`);
        } else {
          const action = deriveIntentAction(comp.packageName);
          dryRunActions = [action];
          log(`  + Register ReactiveDropDown in ${comp.relativePath}`);
          log(`    Intent action: ${action}`);
        }
      } else {
        log(`  ⚠ ${mapComponents.length} MapComponents found — manual registration needed`);
      }
    } else {
      log('  - Skipping ReactiveDropDown registration (--embedded mode)');
    }

    // Template package collision
    for (const line of templatePackageWarning(appDir, dryRunActions)) {
      log(line ? `  ${line}` : '');
    }

    log('');
    log('Run without --dry-run to apply.');
    return;
  }

  // 4. Add AAR dependency
  logStep('Adding AAR dependency...');
  addAarDependency(buildGradle, effectiveAtakVersion, CLI_VERSION);
  log(`Added implementation "dev.atakreactive:bridge-${effectiveAtakVersion}:${CLI_VERSION}"`);

  // 5. Patch build.gradle — webkit dependency
  logStep('Patching app/build.gradle...');

  const gradleRaw = readFileSync(buildGradle, 'utf-8');
  if (gradleRaw.includes('androidx.webkit')) {
    log('androidx.webkit dependency already present');
  } else {
    const depsRegex = /dependencies\s*\{[^}]*implementation\s+fileTree/;
    const depsMatch = depsRegex.exec(gradleRaw);
    if (depsMatch) {
      const depsIdx = gradleRaw.indexOf('dependencies', depsMatch.index);
      const braceIdx = gradleRaw.indexOf('{', depsIdx);
      const webkitLine = "\n    implementation 'androidx.webkit:webkit:1.12.1'";
      const patched = gradleRaw.slice(0, braceIdx + 1) + webkitLine + gradleRaw.slice(braceIdx + 1);
      writeFileSync(buildGradle, patched);
      log('Added androidx.webkit dependency');
    } else {
      log('Warning: Could not find project dependencies block — add manually:');
      log("  implementation 'androidx.webkit:webkit:1.12.1'");
    }
  }

  // 6. Patch build.gradle — assets srcDir
  const assetsSrcDir = '            assets.srcDirs += ["${rootDir}/web/dist-assets"]';
  const gradleContent = readFileSync(buildGradle, 'utf-8');
  if (hasAssetsSrcDir(gradleContent)) {
    log('assets.srcDirs already configured');
  } else {
    const mainBlockMatch = gradleContent.match(/sourceSets\s*\{[\s\S]*?main\s*\{/);
    if (mainBlockMatch) {
      const mainIdx = gradleContent.indexOf(mainBlockMatch[0]!);
      const afterMain = mainIdx + mainBlockMatch[0]!.length;
      let braceDepth = 1;
      let insertIdx = afterMain;
      for (let i = afterMain; i < gradleContent.length; i++) {
        if (gradleContent[i] === '{') braceDepth++;
        if (gradleContent[i] === '}') braceDepth--;
        if (braceDepth === 0) {
          insertIdx = i;
          break;
        }
      }
      const patched = gradleContent.slice(0, insertIdx) +
        '\n' + assetsSrcDir + '\n        ' +
        gradleContent.slice(insertIdx);
      writeFileSync(buildGradle, patched);
      log('Added assets.srcDirs for web build output');
    } else {
      log('Warning: Could not find sourceSets.main block — add manually:');
      log(`  ${assetsSrcDir}`);
    }
  }

  // 8. Patch proguard
  logStep('Patching proguard-gradle.txt...');
  if (existsSync(proguardFile)) {
    const snippet = readFileSync(join(__dirname, 'templates', 'proguard-snippet.txt'), 'utf-8');
    const rules = snippet.split(/^(?=\n# atak-reactive:)/m);
    const missing = missingProguardRules(readFileSync(proguardFile, 'utf-8'));
    for (const annotation of missing) {
      appendFileSync(proguardFile, rules.find((rule) => rule.includes(annotation))!);
      log(`Added ${annotation.split('.').pop()} keep rule`);
    }
    if (missing.length === 0) log('Proguard rules already present');
  } else {
    log('Warning: proguard-gradle.txt not found, skipping');
  }

  // 9. Scaffold web/ folder
  const webDir = join(root, 'web');
  let keptWarning: string[] = [];
  if (existsSync(join(webDir, 'package.json'))) {
    log('web/ folder already exists, skipping scaffold');
  } else {
    logStep('Creating web/ folder...');
    const webTemplates = join(__dirname, 'templates', 'web');

    mkdirSync(join(webDir, 'src'), { recursive: true });

    // web/ can exist without a package.json; whatever is in it belongs to the developer.
    const kept = findKeptWebFiles(webDir);
    keptWarning = keptWebFilesWarning(kept);
    for (const file of WEB_TEMPLATE_FILES) {
      if (kept.has(file)) {
        log(`web/${kept.get(file)} already exists, kept`);
      } else {
        cpSync(join(webTemplates, file), join(webDir, file));
      }
    }

    const projectName = basename(root);
    const pkgTemplate = readFileSync(join(webTemplates, 'package.json.tmpl'), 'utf-8');
    writeFileSync(
      join(webDir, 'package.json'),
      pkgTemplate
        .replace(/\{\{name\}\}/g, projectName)
        .replace(/\{\{version\}\}/g, `^${CLI_VERSION}`),
    );

    log('Created web/ with React + Vite + TypeScript');
  }

  // 9b. Tool icon for the side-menu entry
  logStep('Adding tool icon...');
  switch (copyToolIcon(appDir)) {
    case 'copied':
      log('Added ic_reactive_tool to res/drawable-*');
      log('  To use it, pass it to your AbstractPluginTool:');
      log('    context.getResources().getDrawable(R.drawable.ic_reactive_tool, null)');
      break;
    case 'present':
      log('ic_reactive_tool already present');
      break;
    case 'no-res':
      log('Warning: app/src/main/res not found, skipping');
      break;
  }

  // 10. .gitignore — already handled up front (applies to every path, see ensureGitignore)

  // 11. Install npm deps
  logStep('Installing web dependencies...');
  const { ok, output } = exec('npm install', webDir);
  if (ok) {
    log('npm install complete');
  } else {
    log('Warning: npm install failed — run it manually in web/');
    log(output);
  }

  // 12. Auto-register ReactiveDropDown in MapComponent (skip for --embedded)
  let intentAction: string | null = null;
  let registeredActions: string[] = [];

  if (opts.embedded) {
    logStep('Skipping ReactiveDropDown registration (--embedded mode)');
    log('');
    log('  Add ReactiveWebView to your existing DropDownReceiver:');
    log('');
    log('    import com.atakmap.android.reactive.ReactiveWebView;');
    log('');
    log('    ReactiveWebView reactView = new ReactiveWebView(mapView, ctx, "web/index.html");');
    log('    myContainer.addView(reactView);');
    log('    reactView.onResume();');
    log('');
    log('  Then pause it when hidden and destroy it when you are done with it:');
    log('');
    log('    reactView.onPause();   // tab switched away / panel hidden');
    log('    reactView.destroy();   // onDropDownClose() or disposeImpl()');
  } else {
    logStep('Registering ReactiveDropDown...');

    const mapComponents = findMapComponents(appDir);

    if (mapComponents.length === 0) {
      log('Warning: No MapComponent with registerDropDownReceiver found.');
      log('');
      log('Add this to your MapComponent.onCreate():');
      log('');
      log('  import com.atakmap.android.reactive.ReactiveDropDown;');
      log('');
      log('  ReactiveDropDown reactScreen = new ReactiveDropDown(view, context, "web/index.html");');
      log('  DocumentedIntentFilter reactFilter = new DocumentedIntentFilter();');
      log('  reactFilter.addAction("com.yourplugin.SHOW_REACT",');
      log('          "React screen powered by atak-reactive");');
      log('  this.registerDropDownReceiver(reactScreen, reactFilter);');
    } else if (mapComponents.length === 1) {
      const comp = mapComponents[0]!;
      const derivedAction = deriveIntentAction(comp.packageName);
      const result = injectReactiveRegistration(comp.filePath, derivedAction);

      // What the project actually listens on, which is only the derived string
      // when we were the ones who just wrote it. Nothing at all when the
      // injection failed: no action was written, so there is none to warn
      // about or to tell the user to broadcast.
      registeredActions =
        result === 'injected' ? [derivedAction]
        : result === 'already_exists' ? readRegisteredActions(comp.filePath)
        : [];
      intentAction = registeredActions[0] ?? null;

      switch (result) {
        case 'injected':
          log(`Registered in ${comp.relativePath}`);
          log(`  Class: ${comp.className}`);
          log(`  Intent action: ${derivedAction}`);
          log('');
          log('  Added:');
          log('    import com.atakmap.android.reactive.ReactiveDropDown;');
          log(`    ReactiveDropDown reactScreen = new ReactiveDropDown(view, context, "web/index.html");`);
          log(`    reactFilter.addAction("${derivedAction}", ...);`);
          log(`    this.registerDropDownReceiver(reactScreen, reactFilter);`);
          break;
        case 'already_exists':
          log(`ReactiveDropDown already registered in ${comp.relativePath}`);
          break;
        case 'failed':
          log(`Warning: Could not find registerDropDownReceiver call in ${comp.relativePath}`);
          log('Add the registration manually (see README).');
          break;
      }
    } else {
      log(`Found ${mapComponents.length} MapComponents:`);
      for (const comp of mapComponents) {
        log(`  - ${comp.relativePath} (${comp.className})`);
      }
      log('');
      log('Multiple MapComponents found — skipping auto-registration.');
      log('Add this to the one you want:');
      log('');
      log('  import com.atakmap.android.reactive.ReactiveDropDown;');
      log('');
      log('  ReactiveDropDown reactScreen = new ReactiveDropDown(view, context, "web/index.html");');
      log('  DocumentedIntentFilter reactFilter = new DocumentedIntentFilter();');
      log('  reactFilter.addAction("com.yourplugin.SHOW_REACT",');
      log('          "React screen powered by atak-reactive");');
      log('  this.registerDropDownReceiver(reactScreen, reactFilter);');
    }
  }

  const templateWarning = templatePackageWarning(appDir, registeredActions);
  if (templateWarning.length) {
    log('');
    for (const line of templateWarning) log(line);
  }
  if (keptWarning.length) {
    log('');
    for (const line of keptWarning) log(line);
  }

  console.log('');
  if (opts.embedded) {
    logDone('atak-reactive initialized (embedded mode).\n' +
      '\n    Next steps:\n' +
      '    1. Add ReactiveWebView to your existing DropDownReceiver\n' +
      '    2. npx @atak-reactive/cli dev       (start dev server)\n' +
      '    3. Edit web/src/App.tsx              (hot-reload in ATAK)\n');
  } else {
    logDone('atak-reactive initialized.\n' +
      '\n    Next steps:\n' +
      '    1. npx @atak-reactive/cli dev       (start dev server)\n' +
      '    2. Edit web/src/App.tsx              (hot-reload in ATAK)\n' +
      (intentAction
        ? `    3. Trigger: adb shell am broadcast -a ${intentAction}\n`
        : '    3. Trigger the React screen from your plugin UI\n'));
  }
}

function updateWebPackageJson(root: string): void {
  const webPkgPath = join(root, 'web', 'package.json');
  if (existsSync(webPkgPath)) {
    const webPkg = JSON.parse(readFileSync(webPkgPath, 'utf-8'));
    const oldSdk = webPkg.dependencies?.['@atak-reactive/sdk'] ?? 'unknown';
    webPkg.dependencies['@atak-reactive/sdk'] = `^${CLI_VERSION}`;
    webPkg.devDependencies['@atak-reactive/cli'] = `^${CLI_VERSION}`;
    writeFileSync(webPkgPath, JSON.stringify(webPkg, null, 2) + '\n');
    log(`${oldSdk} → ^${CLI_VERSION}`);
  }
}
