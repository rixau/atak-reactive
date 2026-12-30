package com.atakmap.android.reactive;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import com.atakmap.coremap.log.Log;

import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Applies a {@link NavigationPolicy} to a WebView, for ReactiveDropDown and
 * ReactiveWebView. In dev mode it blocks nothing and logs what a release build would.
 *
 * Three layers, because WebView has no single callback that sees every load:
 * <ul>
 *   <li>{@link #overrideUrlLoading}: links, scripts and redirects in the main page. Not
 *       called for POST, nor for an iframe loading http(s).</li>
 *   <li>The Content-Security-Policy that {@link #secure} puts on the app's pages:
 *       their iframes and forms.</li>
 *   <li>{@link #intercept}: whatever is left, such as a POST or an iframe on a page from
 *       an allowed origin, which does not carry our policy.</li>
 * </ul>
 */
final class NavigationLock {

    private final String tag;
    private final Context context;
    private final boolean devMode;
    /** Volatile: requests are intercepted on a WebView thread. */
    private volatile NavigationPolicy policy;

    /**
     * @param context what outside links are opened from
     * @param appUrl  where the app is loaded from: the assets, or the dev server
     */
    NavigationLock(String tag, Context context, String appUrl, boolean devMode) {
        this.tag = tag;
        this.context = context;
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
    boolean overrideUrlLoading(String url, boolean mainFrame, boolean gesture) {
        NavigationPolicy.Action action = policy.decide(url, mainFrame, gesture);
        if (action == NavigationPolicy.Action.ALLOW) return false;
        if (devMode) {
            warnDev(url, action == NavigationPolicy.Action.OPEN_OUTSIDE
                    ? "open this in another app" : "block this");
            return false;
        }
        if (action == NavigationPolicy.Action.OPEN_OUTSIDE) {
            openOutside(url);
        } else {
            warnBlocked(url);
        }
        return true;
    }

    /** For shouldInterceptRequest: the response that stops the load, or null to carry on. */
    WebResourceResponse intercept(WebResourceRequest request) {
        String url = request.getUrl().toString();
        Map<String, String> headers = request.getRequestHeaders();
        if (headers == null) headers = Collections.emptyMap();
        if (!policy.refusesRequest(url, request.isForMainFrame(), headers.get("Accept"),
                headers.get("Upgrade-Insecure-Requests"))) {
            return null;
        }
        if (devMode) {
            // overrideUrlLoading() has already reported a GET in the main page.
            if (!request.isForMainFrame() || !"GET".equals(request.getMethod())) {
                warnDev(url, "block this");
            }
            return null;
        }
        warnBlocked(url);
        // No Content: the WebView stays on the page it has.
        return new WebResourceResponse("text/plain", "utf-8", 204, "No Content",
                Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
    }

    /** Add the policy to a response from the asset loader, and return it. */
    WebResourceResponse secure(WebResourceResponse response) {
        String csp = policy.contentSecurityPolicy();
        // No data is the asset loader's 404.
        if (devMode || csp == null || response.getData() == null) return response;
        Map<String, String> headers = new HashMap<>();
        if (response.getResponseHeaders() != null) headers.putAll(response.getResponseHeaders());
        headers.put("Content-Security-Policy", csp);
        response.setResponseHeaders(headers);
        return response;
    }

    private void openOutside(String url) {
        try {
            context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            // No app for it, or one that refuses to be started from here.
            Log.w(tag, "Could not open " + NavigationPolicy.describe(url)
                    + " in another app", e);
        }
    }

    private void warnBlocked(String url) {
        Log.w(tag, "Blocked " + NavigationPolicy.describe(url) + " (not one of the plugin's "
                + "own pages; see setAllowedOrigins)");
    }

    private void warnDev(String url, String whatReleaseDoes) {
        Log.w(tag, "A release build would " + whatReleaseDoes + ": "
                + NavigationPolicy.describe(url) + " (see setAllowedOrigins)");
    }
}
