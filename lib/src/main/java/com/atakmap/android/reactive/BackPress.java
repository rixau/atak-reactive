package com.atakmap.android.reactive;

import android.os.SystemClock;
import android.webkit.WebView;

import com.atakmap.android.reactive.bridge.AtakBridge;
import com.atakmap.android.reactive.bridge.BackPressTracker;
import com.atakmap.android.reactive.bridge.BridgeEventEmitter;
import com.atakmap.coremap.log.Log;

/**
 * Back-press handling shared by ReactiveDropDown and ReactiveWebView. UI thread only.
 */
final class BackPress {

    private static final String TAG = "BackPress";

    private BackPress() {
    }

    /**
     * Offer a back press to the page: a mounted useBackHandler first, then the
     * WebView's own history (router navigation).
     *
     * A press sent to the page is claimed before the page has seen it. If the page
     * answers that it had no use for it, the bridge runs the host's
     * {@link AtakBridge#setOnBackPressUnused} action, which carries on from
     * {@link #goBack}.
     *
     * @return true if the press was used; false when there is nowhere left to go
     *         back to, or the page has stopped responding, and the host should
     *         close the panel
     */
    static boolean handle(WebView webView, AtakBridge bridge, BridgeEventEmitter emitter) {
        if (webView == null || isPlaceholder(webView.getUrl())) return false;

        if (bridge == null || emitter == null) return goBack(webView);

        BackPressTracker presses = bridge.getBackPresses();
        return presses.handle(new BackPressTracker.Page() {
            @Override
            public boolean hasHandler() {
                return bridge.isBackHandlerEnabled();
            }

            @Override
            public void send(int id) {
                emitter.emit("backPressed", "{\"id\":" + id + "}");
                // Queued behind the emit, so a busy UI thread is not held
                // against the page.
                webView.post(() -> presses.delivered(id, SystemClock.uptimeMillis()));
            }

            @Override
            public boolean goBack() {
                return BackPress.goBack(webView);
            }

            @Override
            public void onUnresponsive() {
                Log.w(TAG, "The page has not answered an earlier back press; closing the panel");
            }
        }, SystemClock.uptimeMillis());
    }

    /**
     * Go back in the WebView's own history.
     *
     * @return false when there is nowhere to go back to
     */
    static boolean goBack(WebView webView) {
        // The dev loading and error screens are not the app. Nothing on them can
        // use a back press, and history behind them leads nowhere useful.
        if (isPlaceholder(webView.getUrl())) return false;
        // Covers an external page the app navigated to as well: back returns to
        // the app rather than closing the panel.
        if (webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        return false;
    }

    /** about:blank before the first load, or one of the data: loading/error screens. */
    static boolean isPlaceholder(String url) {
        return url == null || url.equals("about:blank") || url.startsWith("data:");
    }

    /** Whether the URL is the app itself, as loaded by the container. */
    static boolean isAppUrl(String url, String prodUrl, String devUrl) {
        if (url == null) return false;
        // A ReactiveWebView asset path may carry a hash route; the page may have
        // moved to another route since, so compare up to the fragment.
        int hash = prodUrl.indexOf('#');
        String prodBase = hash >= 0 ? prodUrl.substring(0, hash) : prodUrl;
        return url.startsWith(prodBase) || url.startsWith(devUrl);
    }
}
