package com.atakmap.android.reactive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

public class NavigationLockTest {

    private static final String APP = "https://appassets.androidplatform.net/assets/web/index.html";
    private static final String DEV = "http://localhost:5173";
    private static final String SITE = "https://maps.example.com";
    private static final String CSP = "Content-Security-Policy";
    private static final Map<String, String> DOCUMENT = documentHeaders();

    private final List<String> opened = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private final NavigationLock.Host host = new NavigationLock.Host() {
        @Override
        public void openOutside(String url) {
            opened.add(url);
        }

        @Override
        public void warn(String message) {
            warnings.add(message);
        }
    };
    private final NavigationLock release = new NavigationLock(host, APP, false);
    private final NavigationLock dev = new NavigationLock(host, DEV, true);

    private static Map<String, String> documentHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Accept", "text/html,*/*;q=0.8");
        headers.put("Upgrade-Insecure-Requests", "1");
        return headers;
    }

    private void assertWarned(String... starts) {
        assertEquals(warnings.toString(), starts.length, warnings.size());
        for (int i = 0; i < starts.length; i++) {
            assertTrue(warnings.get(i), warnings.get(i).startsWith(starts[i]));
        }
    }

    @Test
    public void aTappedOutsideLinkOpensInAnotherApp() {
        assertTrue(release.overridesUrl(SITE + "/a?b", true, true));
        assertEquals(Collections.singletonList(SITE + "/a?b"), opened);
        assertWarned();
    }

    @Test
    public void anUntappedNavigationIsStoppedAndLogged() {
        assertTrue(release.overridesUrl(SITE + "/a?secret", true, false));
        assertTrue(opened.isEmpty());
        assertWarned("Blocked " + SITE + "/a...");
    }

    @Test
    public void theAppsOwnPagesAreLeftAlone() {
        assertFalse(release.overridesUrl(APP, true, false));
        assertFalse(release.blocksRequest(APP, true, "GET", DOCUMENT));
        assertFalse(dev.overridesUrl(DEV + "/#/a", true, false));
        assertFalse(dev.blocksRequest(DEV + "/", true, "GET", DOCUMENT));
        assertWarned();
    }

    @Test
    public void documentRequestsToOtherSitesAreBlockedAndLogged() {
        assertTrue(release.blocksRequest(SITE + "/a", true, "POST", null));
        assertTrue(release.blocksRequest(SITE + "/b", false, "GET", DOCUMENT));
        assertWarned("Blocked " + SITE + "/a", "Blocked " + SITE + "/b");
    }

    @Test
    public void ordinaryRequestsAreNotBlocked() {
        assertFalse(release.blocksRequest(SITE + "/a", false, "GET", null));
        assertFalse(release.blocksRequest(SITE + "/a", false, "POST",
                Collections.singletonMap("Accept", "*/*")));
        assertWarned();
    }

    @Test
    public void theAppsResponsesGetTheHeaderAndKeepTheirOwn() {
        Map<String, String> headers =
                release.secureHeaders(Collections.singletonMap("Cache-Control", "no-store"));
        assertEquals("no-store", headers.get("Cache-Control"));
        assertTrue(headers.get(CSP), headers.get(CSP).startsWith("frame-src https://appassets"));
        assertEquals(Collections.singleton(CSP), release.secureHeaders(null).keySet());
    }

    @Test
    public void allowedOriginsApplyToEveryLayer() {
        release.setAllowedOrigins(false, SITE);
        assertFalse(release.overridesUrl(SITE + "/a", true, true));
        assertFalse(release.blocksRequest(SITE + "/a", true, "POST", DOCUMENT));
        assertTrue(release.secureHeaders(null).get(CSP).contains(SITE));
        assertWarned();

        release.setAllowedOrigins(false, "*");
        assertNull(release.secureHeaders(null));
    }

    @Test
    public void aLateCallThrowsAndChangesNothing() {
        try {
            release.setAllowedOrigins(true, SITE);
            fail("accepted after the page loaded");
        } catch (IllegalStateException expected) {
            // as documented
        }
        assertTrue(release.overridesUrl(SITE, true, false));
        assertFalse(release.secureHeaders(null).get(CSP).contains(SITE));
    }

    @Test
    public void devModeBlocksNothingAndSaysWhatReleaseWould() {
        assertFalse(dev.overridesUrl(SITE + "/a", true, true));
        assertFalse(dev.overridesUrl(SITE + "/b", true, false));
        assertFalse(dev.blocksRequest(SITE + "/c", true, "POST", DOCUMENT));
        assertFalse(dev.blocksRequest(SITE + "/d", false, "GET", DOCUMENT));
        // Already reported by overridesUrl().
        assertFalse(dev.blocksRequest(SITE + "/b", true, "GET", DOCUMENT));
        assertNull(dev.secureHeaders(null));
        assertTrue(opened.isEmpty());
        assertWarned("A release build would open this in another app: " + SITE + "/a",
                "A release build would block this: " + SITE + "/b",
                "A release build would block this: " + SITE + "/c",
                "A release build would block this: " + SITE + "/d");
    }
}
