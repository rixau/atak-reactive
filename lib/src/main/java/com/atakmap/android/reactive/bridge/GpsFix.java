package com.atakmap.android.reactive.bridge;

/**
 * Whether navigation has lost GPS, re-derived after the relay was paused.
 *
 * ATAK keeps no "GPS lost" state to read back: RouteNavigationManager only
 * fires onGpsStatusChanged when LocationMapComponent flips the self marker's
 * {@code how} between {@code m-g} (GPS) and {@code h-e} (no GPS), and that
 * listener is unregistered while the relay is paused. The self marker's
 * {@code how} is the state those events are derived from, so comparing it at
 * pause and at resume gives what the listener would have ended up reporting.
 *
 * Kept free of Android and ATAK types so it can be unit tested on the JVM.
 */
final class GpsFix {

    /** Self marker {@code how} while LocationMapComponent has a GPS fix. */
    static final String HOW_GPS = "m-g";
    /** Self marker {@code how} after LocationMapComponent reported GPS lost. */
    static final String HOW_NO_GPS = "h-e";

    private GpsFix() {
    }

    /**
     * @param cachedLost what the relay last reported, before the pause
     * @param howAtPause the self marker's {@code how} when the relay paused, or null
     * @param howNow     the self marker's {@code how} now, or null if unknown
     * @return whether GPS should be reported lost after resuming
     */
    static boolean lostAfterResume(boolean cachedLost, String howAtPause, String howNow) {
        // A fix now means any loss reported before, or during the pause, is over.
        if (HOW_GPS.equals(howNow)) return false;
        // ATAK only reports a loss on the m-g -> h-e transition; one that
        // happened while the listener was gone is reported now.
        if (HOW_NO_GPS.equals(howNow) && HOW_GPS.equals(howAtPause)) return true;
        // No transition (or nothing known): what was reported still stands.
        return cachedLost;
    }
}
