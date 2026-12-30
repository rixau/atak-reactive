package com.atakmap.android.reactive;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Applies a {@link NavigationPolicy} to one view: what to stop, what to open outside
 * and what to log. In dev mode it blocks nothing and logs what a release build would.
 * {@link LockedWebViewClient} connects it to the WebView. Plain Java, so it can be
 * unit-tested on the JVM.
 *
 * Three layers, because WebView has no single callback that sees every load:
 * <ul>
 *   <li>{@link #overridesUrl}: links, scripts and redirects in the main page. Not
 *       called for POST, nor for an iframe loading http(s).</li>
 *   <li>The Content-Security-Policy that {@link #secureHeaders} puts on the app's pages:
 *       their iframes and forms.</li>
 *   <li>{@link #blocksRequest}: whatever is left, such as a POST or an iframe on a page
 *       from an allowed origin, which does not carry our policy.</li>
 * </ul>
 */
final class NavigationLock {

    /** The Android side. */
    interface Host {
        /** Open the URL in another app, if there is one for it. */
        void openOutside(String url);

        /** Called from any thread. */
        void warn(String message);
    }

    private final Host host;
    private final boolean devMode;
    /** Volatile: requests are intercepted on a WebView thread. */
    private volatile NavigationPolicy policy;

    /** @param appUrl where the app is loaded from: the assets, or the dev server */
    NavigationLock(Host host, String appUrl, boolean devMode) {
        this.host = host;
        this.devMode = devMode;
        this.policy = NavigationPolicy.forApp(appUrl);
    }

    /**
     * @param pageLoaded whether the app has been loaded: its iframes are governed by a
     *                   header it was served with, so a change would only half apply
     */
    void setAllowedOrigins(boolean pageLoaded, String... origins) {
        NavigationPolicy changed = policy.withAllowedOrigins(origins);
        if (pageLoaded) {
            throw new IllegalStateException("setAllowedOrigins() was called after the page "
                    + "loaded. Call it right after creating the view.");
        }
        policy = changed;
    }

    /** For shouldOverrideUrlLoading: true to stop the WebView loading the URL. */
    boolean overridesUrl(String url, boolean mainFrame, boolean gesture) {
        NavigationPolicy.Action action = policy.decide(url, mainFrame, gesture);
        if (action == NavigationPolicy.Action.ALLOW) return false;
        if (devMode) {
            warnDev(url, action == NavigationPolicy.Action.OPEN_OUTSIDE
                    ? "open this in another app" : "block this");
            return false;
        }
        if (action == NavigationPolicy.Action.OPEN_OUTSIDE) {
            host.openOutside(url);
        } else {
            warnBlocked(url);
        }
        return true;
    }

    /**
     * For shouldInterceptRequest: true to answer the request with nothing.
     *
     * @param headers the request's headers, or null
     */
    boolean blocksRequest(String url, boolean mainFrame, String method,
            Map<String, String> headers) {
        if (headers == null) headers = Collections.emptyMap();
        if (!policy.refusesRequest(url, mainFrame, headers.get("Accept"),
                headers.get("Upgrade-Insecure-Requests"))) {
            return false;
        }
        if (devMode) {
            // overridesUrl() has already reported a GET in the main page.
            if (!mainFrame || !"GET".equals(method)) warnDev(url, "block this");
            return false;
        }
        warnBlocked(url);
        return true;
    }

    /**
     * The headers for one of the app's own responses, with the policy added.
     *
     * @param headers the ones it has, or null
     * @return the headers to set, or null to leave the response as it is
     */
    Map<String, String> secureHeaders(Map<String, String> headers) {
        String csp = policy.contentSecurityPolicy();
        if (devMode || csp == null) return null;
        Map<String, String> secured = new HashMap<>();
        if (headers != null) secured.putAll(headers);
        secured.put("Content-Security-Policy", csp);
        return secured;
    }

    private void warnBlocked(String url) {
        host.warn("Blocked " + NavigationPolicy.describe(url) + " (not one of the plugin's "
                + "own pages; see setAllowedOrigins)");
    }

    private void warnDev(String url, String whatReleaseDoes) {
        host.warn("A release build would " + whatReleaseDoes + ": "
                + NavigationPolicy.describe(url) + " (see setAllowedOrigins)");
    }
}
