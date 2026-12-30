package com.atakmap.android.reactive;

import static com.atakmap.android.reactive.NavigationPolicy.Action.ALLOW;
import static com.atakmap.android.reactive.NavigationPolicy.Action.OPEN_OUTSIDE;
import static com.atakmap.android.reactive.NavigationPolicy.Action.REFUSE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class NavigationPolicyTest {

    private static final String ASSETS = "https://appassets.androidplatform.net";
    private static final String APP = ASSETS + "/assets/web/index.html";
    private static final String SITE = "https://maps.example.com";
    /** What Chromium sends as Accept when it loads a page or a frame. */
    private static final String ACCEPT_DOCUMENT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";

    private final NavigationPolicy locked = NavigationPolicy.forApp(APP + "#/embedded");
    private final NavigationPolicy opened = locked.withAllowedOrigins(SITE, "http://10.0.0.5:8080");

    private static void assertDecision(NavigationPolicy policy, String url,
            NavigationPolicy.Action tapped, NavigationPolicy.Action scripted) {
        assertEquals(url + " tapped", tapped, policy.decide(url, true, true));
        assertEquals(url + " scripted", scripted, policy.decide(url, true, false));
    }

    @Test
    public void theAssetOriginLoads() {
        for (String url : new String[] {APP, APP + "#/route", APP + "?a=b|c", ASSETS,
                ASSETS + "/", ASSETS + ":443/assets/web/other.html",
                "HTTPS://AppAssets.AndroidPlatform.net/assets/web/index.html"}) {
            assertDecision(locked, url, ALLOW, ALLOW);
            assertEquals(url, ALLOW, locked.decide(url, false, false));
        }
    }

    @Test
    public void originsThatOnlyLookLikeTheAssetOriginDoNot() {
        for (String url : new String[] {
                "https://appassets.androidplatform.net.evil.example/assets/",
                "https://appassets.androidplatform.net@evil.example/assets/",
                "https://appassets.androidplatform.net:8443/assets/",
                "https://appassets.androidplatform.network/",
                "https://evil.example/https://appassets.androidplatform.net/",
                "https://evil.example\\@appassets.androidplatform.net/",
                "https://evil.example?appassets.androidplatform.net",
                "http://appassets.androidplatform.net/assets/web/index.html"}) {
            assertDecision(locked, url, OPEN_OUTSIDE, REFUSE);
        }
    }

    @Test
    public void onlyTappedLinksOpenOutside() {
        for (String url : new String[] {SITE + "/a", "http://example.com",
                "mailto:someone@example.com", "tel:5550100", "TEL:5550100"}) {
            assertDecision(locked, url, OPEN_OUTSIDE, REFUSE);
        }
    }

    @Test
    public void otherSchemesAreRefusedEvenWhenTapped() {
        for (String url : new String[] {"data:text/html,x", "javascript:alert(1)",
                "file:///data/local/tmp/x.html", "content://media/x", "about:blank",
                "intent://x#Intent;scheme=http;end", "market://details?id=x", "sms:5550100",
                "blob:" + ASSETS + "/0-0", "ws://example.com", "httpsx://example.com",
                "", "no-scheme", null}) {
            assertDecision(locked, url, REFUSE, REFUSE);
        }
    }

    @Test
    public void framesTheAppWroteLoadButOtherOriginsDoNot() {
        for (String url : new String[] {"data:text/html,x", "blob:" + ASSETS + "/0-0",
                "about:blank", "about:srcdoc"}) {
            assertEquals(url, ALLOW, locked.decide(url, false, false));
        }
        for (String url : new String[] {SITE + "/a", "file:///x", "content://x", "intent://x"}) {
            assertEquals(url, REFUSE, locked.decide(url, false, false));
        }
        assertEquals(OPEN_OUTSIDE, locked.decide("mailto:a@example.com", false, true));
    }

    @Test
    public void allowedOriginsLoadAsPagesAndFrames() {
        assertDecision(opened, SITE + "/a?b#c", ALLOW, ALLOW);
        assertEquals(ALLOW, opened.decide(SITE + ":443/a", false, false));
        assertDecision(opened, "http://10.0.0.5:8080/", ALLOW, ALLOW);
        assertDecision(opened, APP, ALLOW, ALLOW);

        assertDecision(opened, "http://10.0.0.5/", OPEN_OUTSIDE, REFUSE);
        assertDecision(opened, "http://maps.example.com/", OPEN_OUTSIDE, REFUSE);
        assertDecision(opened, "https://a.maps.example.com/", OPEN_OUTSIDE, REFUSE);
        assertDecision(opened, "data:text/html,x", REFUSE, REFUSE);
    }

    @Test
    public void allowedOriginsAreNormalised() {
        NavigationPolicy policy = locked.withAllowedOrigins("HTTPS://Maps.Example.com:443");
        assertEquals(ALLOW, policy.decide(SITE + "/a", true, false));
        assertTrue(policy.contentSecurityPolicy().contains(" " + SITE + " "));
    }

    @Test
    public void anotherCallReplacesTheList() {
        NavigationPolicy policy = opened.withAllowedOrigins("https://other.example");
        assertEquals(REFUSE, policy.decide(SITE, true, false));
        assertEquals(ALLOW, policy.decide("https://other.example/", true, false));
        assertEquals(ALLOW, policy.decide(APP, true, false));
        assertEquals(REFUSE, opened.withAllowedOrigins().decide(SITE, true, false));
        assertEquals(REFUSE, locked.withAllowedOrigins("*").withAllowedOrigins()
                .decide(SITE, true, false));
    }

    @Test
    public void starTurnsTheLockOff() {
        NavigationPolicy policy = locked.withAllowedOrigins(SITE, "*");
        for (String url : new String[] {"http://example.com", "data:text/html,x",
                "intent://x", "mailto:a@example.com"}) {
            assertDecision(policy, url, ALLOW, ALLOW);
        }
        assertFalse(policy.refusesRequest("http://example.com", true, null, null));
        assertNull(policy.contentSecurityPolicy());
    }

    @Test
    public void malformedOriginsAreRejected() {
        for (String origin : new String[] {null, "", " ", "maps.example.com", "https://",
                "https:maps.example.com", SITE + "/", SITE + "/tiles", SITE + "?a", SITE + "#a",
                " " + SITE, SITE + " ", SITE + "\n", "https://*.example.com", "https://*",
                "https://user@maps.example.com", SITE + ":", SITE + ":0", SITE + ":65536",
                SITE + ":80a", SITE + ":99999",
                SITE + ":0443", "http://10.0.0.5:08080", "http://my_host.localhost:18137", "https://a..b", "https://[::1]:8080", "ftp://example.com",
                "file://", "data:", "null", SITE + "; script-src *", SITE + "," + SITE}) {
            try {
                locked.withAllowedOrigins("https://ok.example", origin);
            } catch (IllegalArgumentException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("Not an origin: " + origin));
                continue;
            }
            fail("accepted " + origin);
        }
        try {
            locked.withAllowedOrigins((String[]) null);
            fail("accepted a null array");
        } catch (IllegalArgumentException expected) {
            // as documented
        }
    }

    @Test
    public void documentRequestsToOtherOriginsAreRefused() {
        String url = SITE + "/a";
        assertTrue("main page", locked.refusesRequest(url, true, null, null));
        assertTrue("frame", locked.refusesRequest(url, false, ACCEPT_DOCUMENT, "1"));

        assertFalse(locked.refusesRequest(APP, true, ACCEPT_DOCUMENT, "1"));
        assertFalse(locked.refusesRequest(APP, false, ACCEPT_DOCUMENT, "1"));
        assertFalse(opened.refusesRequest(url, true, ACCEPT_DOCUMENT, "1"));
        assertFalse(opened.refusesRequest(url, false, ACCEPT_DOCUMENT, "1"));
    }

    @Test
    public void ordinaryRequestsAreNeverRefused() {
        for (String accept : new String[] {null, "*/*", "image/avif,image/webp,*/*;q=0.8",
                "text/css,*/*;q=0.1", "text/html", ACCEPT_DOCUMENT}) {
            assertFalse(accept, locked.refusesRequest(SITE + "/a", false, accept, null));
        }
        assertFalse(locked.refusesRequest(SITE + "/a", false, "*/*", "1"));
    }

    @Test
    public void theHeaderCoversFramesAndFormsAndNothingElse() {
        assertEquals("frame-src " + ASSETS + " data: blob:; form-action " + ASSETS,
                locked.contentSecurityPolicy());
        String origins = ASSETS + " " + SITE + " http://10.0.0.5:8080";
        assertEquals("frame-src " + origins + " data: blob:; form-action " + origins,
                opened.contentSecurityPolicy());
    }

    @Test
    public void theLogLeavesOutQueriesAndContent() {
        assertEquals("https://a.example/b...",
                NavigationPolicy.describe("https://a.example/b?token=secret#x"));
        assertEquals("https://a.example/b",
                NavigationPolicy.describe("https://user:p@ss@a.example/b"));
        assertEquals("https://a.example...",
                NavigationPolicy.describe("https://user:secret@a.example?x@y"));
        assertEquals("https://a.example/@b", NavigationPolicy.describe("https://a.example/@b"));
        assertEquals("mailto:a@example.com", NavigationPolicy.describe("mailto:a@example.com"));
        assertEquals("data:text/html...", NavigationPolicy.describe("data:text/html,<b>x</b>"));
        assertEquals("tel:5550100", NavigationPolicy.describe("tel:5550100"));
        assertEquals("null", NavigationPolicy.describe(null));
    }
}
