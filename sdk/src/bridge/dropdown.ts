import type { NativeBridge } from '../types';
import { mockBridge } from '../mock';

function getBridge(): NativeBridge {
  return window._atak ?? mockBridge;
}

export type DropdownDimension = 'third' | 'half' | 'full';

/**
 * Resize the dropdown panel. The resize is queued. `getDropdownSize()` returns the
 * requested size straight away; `useDropdownSize()` and the `dropDownSizeChanged`
 * event report the size once ATAK has applied it. A no-op inside a ReactiveWebView,
 * where `getDropdownSize()` always returns 0.5 x 1.0.
 */
export function setDropdownSize(
  width: DropdownDimension,
  height: DropdownDimension,
): void {
  getBridge().setDropdownSize(width, height);
}

export function getDropdownSize(): { width: number; height: number } {
  const raw = getBridge().getDropdownSize();
  return JSON.parse(raw) as { width: number; height: number };
}

/**
 * Show or hide ATAK's nav buttons. The change is queued, so `getNavVisible()` straight
 * afterwards can return the old value. `useNavVisible()` and the `navVisible` event
 * report the change once it is applied.
 */
export function setNavVisible(visible: boolean): void {
  getBridge().setNavVisible(visible);
}

export function getNavVisible(): boolean {
  return getBridge().getNavVisible() === 'true';
}

/** Close the panel. A no-op inside a ReactiveWebView, whose host owns the panel. */
export function closeDropdown(): void {
  // Optional: absent on bridges at or below 0.4.0.
  getBridge().closeDropdown?.();
}

/** Internal: tells Java whether back presses should go to useBackHandler. */
export function setBackHandlerEnabled(enabled: boolean): void {
  getBridge().setBackHandlerEnabled?.(enabled);
}

/**
 * Internal: tells Java that this page answers its back presses, so that silence
 * means it is hung. Optional: absent on bridges at or below 0.6.0.
 */
export function enableBackPressAnswers(): void {
  getBridge().enableBackPressAnswers?.();
}

/** Internal: tells Java whether a back press sent to the page was used. */
export function answerBackPress(id: number, handled: boolean): void {
  getBridge().answerBackPress?.(id, handled);
}
