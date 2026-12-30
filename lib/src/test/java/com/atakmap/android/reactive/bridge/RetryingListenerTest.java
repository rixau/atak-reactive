package com.atakmap.android.reactive.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class RetryingListenerTest {

    /** Stands in for the ATAK component. */
    private static class FakeTarget implements RetryingListener.Target {
        boolean available = true;
        int attempts = 0;
        int firstAttempts = 0;
        /** Registrations not yet undone; anything but 0 or 1 is a bug. */
        int live = 0;

        @Override
        public boolean register(boolean isRetry) {
            attempts++;
            if (!isRetry) firstAttempts++;
            if (!available) return false;
            live++;
            return true;
        }

        @Override
        public void unregister() {
            live--;
        }
    }

    private static class FakeTimer implements RetryingListener.RetryTimer {
        Runnable pending = null;

        @Override
        public void schedule(Runnable retry) {
            assertNull("one retry at a time", pending);
            pending = retry;
        }

        @Override
        public void cancel(Runnable retry) {
            if (pending == retry) pending = null;
        }

        void fire() {
            Runnable r = pending;
            pending = null;
            r.run();
        }
    }

    private final FakeTarget target = new FakeTarget();
    private final FakeTimer timer = new FakeTimer();
    private final RetryingListener listener = new RetryingListener(target, timer);

    @Test
    public void startedWhileDetachedRegistersOnFirstAttach() {
        // How AtakBridge starts it: a new WebView is not attached yet.
        listener.pause();
        listener.start();
        assertEquals(0, target.live);
        listener.resume();
        assertEquals(1, target.live);
        assertNull(timer.pending);
    }

    @Test
    public void unregistersWhileDetachedAndNeverRegistersTwice() {
        listener.start();
        listener.start();
        for (int i = 0; i < 5; i++) {
            listener.pause();
            listener.pause();
            assertEquals(0, target.live);
            listener.resume();
            listener.resume();
            assertEquals(1, target.live);
        }
    }

    @Test
    public void retriesUntilTheComponentExists() {
        target.available = false;
        listener.start();
        timer.fire();
        assertEquals(2, target.attempts);
        assertEquals("only the first is not a retry", 1, target.firstAttempts);
        assertEquals(0, target.live);

        target.available = true;
        timer.fire();
        assertEquals(1, target.live);
        assertNull("no retry once registered", timer.pending);

        listener.stop();
        assertEquals(0, target.live);
    }

    @Test
    public void detachingStopsRetryingAndReattachingStartsAgain() {
        target.available = false;
        listener.start();
        listener.pause();
        assertNull(timer.pending);
        assertEquals("nothing was registered, so nothing to undo", 0, target.live);

        target.available = true;
        listener.resume();
        assertEquals(1, target.live);
    }

    @Test
    public void aRetryAlreadyRunningDoesNotRegisterAfterDetachOrReattach() {
        target.available = false;
        listener.start();
        Runnable late = timer.pending;
        target.available = true;

        listener.pause();
        late.run();
        assertEquals(0, target.live);

        listener.resume();
        late.run();
        assertEquals(1, target.live);
    }

    @Test
    public void disposeUnregistersForGood() {
        listener.start();
        listener.dispose();
        assertEquals(0, target.live);
        listener.resume();
        listener.start();
        assertEquals(0, target.live);
    }

    @Test
    public void disposeCancelsARetry() {
        target.available = false;
        listener.start();
        Runnable late = timer.pending;
        listener.dispose();
        assertNull(timer.pending);
        target.available = true;
        late.run();
        assertEquals(0, target.live);
    }
}
