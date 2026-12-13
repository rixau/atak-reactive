package com.atakmap.android.reactive.bridge;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GpsFixTest {

    private static final String GPS = GpsFix.HOW_GPS;
    private static final String NO_GPS = GpsFix.HOW_NO_GPS;

    @Test
    public void recoveredWhilePausedClearsTheLoss() {
        // The case from review: lost before the pause, back during it.
        assertFalse(GpsFix.lostAfterResume(true, NO_GPS, GPS));
    }

    @Test
    public void lostWhilePausedIsReported() {
        assertTrue(GpsFix.lostAfterResume(false, GPS, NO_GPS));
    }

    @Test
    public void lostAndRecoveredWhilePausedIsNotReported() {
        assertFalse(GpsFix.lostAfterResume(false, GPS, GPS));
    }

    @Test
    public void stillLostStaysLost() {
        assertTrue(GpsFix.lostAfterResume(true, NO_GPS, NO_GPS));
    }

    @Test
    public void noFixThroughoutWithoutALossEventStaysNotLost() {
        // Navigation that started without GPS never got onGpsStatusChanged;
        // resuming must not invent a loss the listener would not have seen.
        assertFalse(GpsFix.lostAfterResume(false, NO_GPS, NO_GPS));
    }

    @Test
    public void unknownSelfMarkerKeepsWhatWasReported() {
        assertTrue(GpsFix.lostAfterResume(true, null, null));
        assertFalse(GpsFix.lostAfterResume(false, GPS, null));
    }
}
