package com.atakmap.android.reactive;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides which documents may load in a view that has the bridge attached: every
 * page and frame in the WebView can call it, whatever its origin. Shared by
 * ReactiveDropDown and ReactiveWebView through {@link NavigationLock}. Plain Java, so
 * it can be unit-tested on the JVM. Immutable, so it can be read from any thread.
 */
final class NavigationPolicy {

    enum Action {
        /** Load it in the WebView. */
        ALLOW,
        /** Hand it to another app. */
        OPEN_OUTSIDE,
        /** Do nothing. */
        REFUSE
    }

    /** In place of a list of origins, turns the lock off. */
    static final String ANY_ORIGIN = "*";

    /**
     * No IPv6 literals or underscores: Chromium ignores a Content-Security-Policy
     * source with either, so iframes would stay blocked. A wildcard is not an origin.
     */
    private static final Pattern ORIGIN = Pattern.compile(
            "https?://[a-z0-9-]+(?:\\.[a-z0-9-]+)*(?::([1-9][0-9]{0,4}))?",
            Pattern.CASE_INSENSITIVE);

    /** The app's own origin first, then the ones the plugin added. */
    private final Set<String> origins;
    private final boolean unlocked;

    private NavigationPolicy(Set<String> origins, boolean unlocked) {
        this.origins = origins;
        this.unlocked = unlocked;
    }

    /** Only the origin of the app's own URL may load. */
    static NavigationPolicy forApp(String appUrl) {
        return new NavigationPolicy(Collections.singleton(originOf(appUrl)), false);
    }

    /**
     * The same app with these extra origins, replacing any added before.
     *
     * @throws IllegalArgumentException if one is not an origin or {@code "*"}
     */
    NavigationPolicy withAllowedOrigins(String... allowed) {
        if (allowed == null) {
            throw new IllegalArgumentException("Allowed origins must not be null");
        }
        Set<String> all = new LinkedHashSet<>();
        all.add(origins.iterator().next());
        boolean any = false;
        for (String origin : allowed) {
            if (ANY_ORIGIN.equals(origin)) {
                any = true;
            } else {
                all.add(parseAllowedOrigin(origin));
            }
        }
        return new NavigationPolicy(Collections.unmodifiableSet(all), any);
    }

    /**
     * What to do with a navigation.
     *
     * @param mainFrame false for an iframe
     * @param gesture   whether the user caused it, e.g. by tapping a link
     */
    Action decide(String url, boolean mainFrame, boolean gesture) {
        if (unlocked) return Action.ALLOW;
        String origin = originOf(url);
        if (origin != null && origins.contains(origin)) return Action.ALLOW;

        String scheme = schemeOf(url);
        // The content of these frames was written by the page that made them, which
        // has the bridge already. They inherit its Content-Security-Policy, so they
        // cannot frame another site either.
        if (!mainFrame && (scheme.equals("data") || scheme.equals("blob")
                || scheme.equals("about"))) {
            return Action.ALLOW;
        }
        if (gesture && (scheme.equals("http") || scheme.equals("https")
                || scheme.equals("mailto") || scheme.equals("tel"))) {
            return Action.OPEN_OUTSIDE;
        }
        return Action.REFUSE;
    }

    /**
     * Whether a request is for a page or frame that must not load. Other requests
     * (fetch, images, scripts, tiles) are never refused.
     *
     * @param accept          the request's Accept header, or null
     * @param upgradeInsecure its Upgrade-Insecure-Requests header, or null. WebView does
     *                        not say that a request is for an iframe, but Chromium
     *                        sends this header only when loading a document.
     */
    boolean refusesRequest(String url, boolean mainFrame, String accept,
            String upgradeInsecure) {
        boolean document = mainFrame || ("1".equals(upgradeInsecure)
                && accept != null && accept.startsWith("text/html"));
        return document && decide(url, mainFrame, false) != Action.ALLOW;
    }

    /**
     * The Content-Security-Policy for the app's own pages, or null for none. It covers
     * what WebView does not ask about: iframes, including ones that redirect, and form
     * posts. It names nothing else, so it restricts nothing else, and a policy the page
     * sets itself still applies as well.
     */
    String contentSecurityPolicy() {
        if (unlocked) return null;
        StringBuilder sources = new StringBuilder();
        for (String origin : origins) sources.append(' ').append(origin);
        return "frame-src" + sources + " data: blob:; form-action" + sources;
    }

    /** A URL fit for the log: no user name, password, query or fragment. */
    static String describe(String url) {
        if (url == null) return "null";
        int host = url.indexOf("://") + 3;
        if (host > 2) {
            int at = url.lastIndexOf('@', authorityEnd(url, host));
            if (at >= host) url = url.substring(0, host) + url.substring(at + 1);
        }
        int end = 0;
        while (end < url.length() && end < 100 && "?#,".indexOf(url.charAt(end)) < 0) end++;
        return end < url.length() ? url.substring(0, end) + "..." : url;
    }

    private static String parseAllowedOrigin(String value) {
        Matcher m = value == null ? null : ORIGIN.matcher(value);
        if (m == null || !m.matches()
                || (m.group(1) != null && Integer.parseInt(m.group(1)) > 65535)) {
            throw new IllegalArgumentException("Not an origin: " + value + ". Use http or https, "
                    + "a host and optionally a port, with nothing after it, such as "
                    + "\"https://maps.example.com\" or \"http://10.0.0.5:8080\", or \"*\" to "
                    + "allow every site. Wildcards, IPv6 addresses and underscores are not "
                    + "supported.");
        }
        return originOf(value);
    }

    /**
     * scheme://host[:port] in lower case without a default port, or null when the URL is
     * not http(s) or carries a user name. Not java.net.URI, which rejects URLs that
     * Chromium loads, such as ones with a | in the query.
     */
    private static String originOf(String url) {
        String scheme = schemeOf(url);
        if (!scheme.equals("http") && !scheme.equals("https")) return null;
        int start = scheme.length() + 3;
        if (!url.startsWith("://", scheme.length())) return null;
        String authority = url.substring(start, authorityEnd(url, start))
                .toLowerCase(Locale.ROOT);
        if (authority.isEmpty() || authority.indexOf('@') >= 0) return null;
        String defaultPort = scheme.equals("https") ? ":443" : ":80";
        if (authority.endsWith(defaultPort)) {
            authority = authority.substring(0, authority.length() - defaultPort.length());
        }
        return scheme + "://" + authority;
    }

    private static int authorityEnd(String url, int start) {
        int end = start;
        while (end < url.length() && "/\\?#".indexOf(url.charAt(end)) < 0) end++;
        return end;
    }

    private static String schemeOf(String url) {
        int colon = url == null ? -1 : url.indexOf(':');
        return colon < 0 ? "" : url.substring(0, colon).toLowerCase(Locale.ROOT);
    }
}
