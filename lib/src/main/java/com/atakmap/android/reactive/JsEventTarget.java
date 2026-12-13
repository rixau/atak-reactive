package com.atakmap.android.reactive;

/**
 * Something a custom bridge can send events to JS through. Implemented by both
 * {@link ReactiveDropDown} and {@link ReactiveWebView}, so one bridge class can
 * be used with either: hold the view as a JsEventTarget and call
 * {@link #emitToJs}.
 */
public interface JsEventTarget {

    /**
     * Send an event to JS through the view's current WebView, delivered to
     * listeners registered with the SDK's {@code on(eventName, ...)}. Safe to
     * call from any thread.
     *
     * While the view is detached from its window (the panel is closed, or
     * covered by another drop-down) the event is dropped, not queued. The page
     * receives {@code bridgeResumed} when the view is attached again, and should
     * re-read any state it keeps from these events then.
     *
     * @param eventName   the event name JS listens for. Any string; it is quoted
     *                    into the script, so it cannot break out of it
     * @param jsonPayload a JSON value (object, array, string literal, number...),
     *                    inserted into the script as-is, so it must be valid JSON
     */
    void emitToJs(String eventName, String jsonPayload);
}
