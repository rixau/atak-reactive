// The page's side of ReportsBridge.java. Everything about the bridge stays in this
// file: components import the functions and never see window._reports or JSON.
import '@atak-reactive/sdk'; // makes the async methods callable
import type { AsyncBridgeMethod } from '@atak-reactive/sdk';

export interface Report {
  id: string;
  seconds: number;
}

declare global {
  interface Window {
    _reports?: {
      load: AsyncBridgeMethod<[id: string, seconds: number]>;
    };
  }
}

/** Takes `seconds` to load. Rejects if it fails, or outside ATAK. */
export async function loadReport(id: string, seconds: number): Promise<Report> {
  if (!window._reports) throw new Error('Reports are only available inside ATAK');
  return JSON.parse(await window._reports.load(id, seconds)) as Report;
}
