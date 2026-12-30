/**
 * The type of a custom bridge method marked `@AsyncBridgeMethod` in Java. It runs in
 * the background, and the promise resolves with its result or rejects with an `Error`
 * whose message is the Java exception's text.
 *
 * ```ts
 * declare global {
 *   interface Window {
 *     _store?: {
 *       load: AsyncBridgeMethod<[id: string]>;
 *       save: AsyncBridgeMethod<[id: string, json: string], void>;
 *     };
 *   }
 * }
 * ```
 */
export type AsyncBridgeMethod<Args extends unknown[] = [], Result = string> = (
  ...args: Args
) => Promise<Result>;
