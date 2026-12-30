import { readdirSync, existsSync } from 'fs';
import { join, dirname } from 'path';
import { fileURLToPath } from 'url';

/** Helpers for the contract tests, which compare the SDK with the Java source in lib/. */

const here = dirname(fileURLToPath(import.meta.url));
export const libSrc = join(here, '..', '..', '..', 'lib', 'src');
export const sdkSrc = join(here, '..');

// The SDK publishes standalone; lib/ only exists in the monorepo checkout.
export const hasLib = existsSync(libSrc);

export function javaSources(dir: string): string[] {
  return readdirSync(dir, { recursive: true })
    .map(String)
    .filter((f) => f.endsWith('.java'))
    .map((f) => join(dir, f));
}

/**
 * Comments must not count as code: a deleted emitter or method that survives only
 * in a comment would otherwise keep a contract test green — the exact regression
 * class these tests exist to catch.
 */
export function stripJavaComments(src: string): string {
  return src.replace(/\/\*[\s\S]*?\*\//g, '').replace(/\/\/[^\n]*/g, '');
}
