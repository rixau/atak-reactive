import { describe, it, expect } from 'vitest';
import { readFileSync } from 'fs';
import { basename, join } from 'path';
import ts from 'typescript';
import { mockBridge } from '../mock';
import { hasLib, javaSources, libSrc, sdkSrc, stripJavaComments } from './javaSources';

/**
 * NativeBridge, AtakBridge and the browser mock must declare the same methods.
 *
 * A method that is on NativeBridge but not in Java is `undefined` inside the
 * WebView, and one called with the wrong number of arguments is not found there
 * either. Neither side's compiler can see the other, so without this the first
 * sign of drift is a failure on a device.
 */

interface Method {
  params: number;
  optional: boolean;
}

/** Methods of NativeBridge, read from the type declaration itself. */
function declaredMethods(): Map<string, Method> {
  const file = join(sdkSrc, 'types', 'bridge.ts');
  const source = ts.createSourceFile(file, readFileSync(file, 'utf-8'), ts.ScriptTarget.Latest);
  const bridge = source.statements.find(
    (s): s is ts.InterfaceDeclaration =>
      ts.isInterfaceDeclaration(s) && s.name.text === 'NativeBridge',
  );
  if (!bridge) throw new Error('could not locate NativeBridge in types/bridge.ts');

  const methods = new Map<string, Method>();
  for (const member of bridge.members) {
    if (!ts.isMethodSignature(member) || !ts.isIdentifier(member.name)) {
      throw new Error('NativeBridge has a member that is not a plain method; teach this test to read it');
    }
    methods.set(member.name.text, {
      params: member.parameters.length,
      optional: member.questionToken !== undefined,
    });
  }
  return methods;
}

/** @JavascriptInterface methods of AtakBridge, with their parameter counts. */
function javaMethods(): Map<string, number> {
  const files = javaSources(libSrc).filter((f) => basename(f) === 'AtakBridge.java');
  if (files.length !== 1) throw new Error(`expected one AtakBridge.java in lib/, found ${files.length}`);
  const src = stripJavaComments(readFileSync(files[0]!, 'utf-8'));

  const methods = new Map<string, number>();
  for (const m of src.matchAll(/@JavascriptInterface\s+public\s+[\w.]+\s+(\w+)\s*\(([^)]*)\)/g)) {
    const params = m[2]!.trim();
    methods.set(m[1]!, params === '' ? 0 : params.split(',').length);
  }

  // Every annotation must have been read, so an unusual signature or an overload
  // fails here with its cause, not as a missing method.
  const annotated = src.match(/@JavascriptInterface\b/g)?.length ?? 0;
  if (methods.size !== annotated) {
    throw new Error(
      `AtakBridge has ${annotated} @JavascriptInterface annotations but ${methods.size} distinct ` +
        `methods were read; an overload, or a signature this test cannot parse`,
    );
  }
  return methods;
}

const declared = declaredMethods();

describe.skipIf(!hasLib)('NativeBridge ↔ AtakBridge.java', () => {
  const java = hasLib ? javaMethods() : new Map<string, number>();

  it('every NativeBridge method exists in AtakBridge', () => {
    expect(declared.size).toBeGreaterThan(0);

    const missing = [...declared.keys()].filter((name) => !java.has(name));
    expect(
      missing,
      `Declared on NativeBridge but not a @JavascriptInterface method of AtakBridge, ` +
        `so undefined on a device: ${missing.join(', ')}`,
    ).toEqual([]);
  });

  it('every @JavascriptInterface method is declared on NativeBridge', () => {
    const undeclared = [...java.keys()].filter((name) => !declared.has(name));
    expect(
      undeclared,
      `In AtakBridge but absent from NativeBridge, so the SDK cannot call it: ${undeclared.join(', ')}`,
    ).toEqual([]);
  });

  it('both sides take the same number of parameters', () => {
    const different = [...declared]
      .filter(([name, method]) => java.has(name) && java.get(name) !== method.params)
      .map(([name, method]) => `${name} (NativeBridge ${method.params}, Java ${java.get(name)})`);
    expect(different, `Parameter counts differ: ${different.join(', ')}`).toEqual([]);
  });
});

describe('NativeBridge ↔ mock.ts', () => {
  it('the mock implements every non-optional NativeBridge method', () => {
    const mock = mockBridge as unknown as Record<string, unknown>;
    const missing = [...declared]
      .filter(([name, method]) => !method.optional && typeof mock[name] !== 'function')
      .map(([name]) => name);
    expect(
      missing,
      `Declared on NativeBridge but not in mock.ts, so calling it in a browser throws: ${missing.join(', ')}`,
    ).toEqual([]);
  });
});
