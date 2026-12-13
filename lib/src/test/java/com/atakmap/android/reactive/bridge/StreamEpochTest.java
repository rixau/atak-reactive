package com.atakmap.android.reactive.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

public class StreamEpochTest {

    @Test
    public void closedUntilOpened() {
        StreamEpoch epoch = new StreamEpoch();
        assertFalse(epoch.isOpen());
        assertEquals(StreamEpoch.CLOSED, epoch.token());
        assertFalse(epoch.isCurrent(StreamEpoch.CLOSED));
    }

    @Test
    public void tokenIsCurrentWhileOpen() {
        StreamEpoch epoch = new StreamEpoch();
        epoch.open();
        int token = epoch.token();
        assertTrue(epoch.isCurrent(token));
        // Opening again (a repeated resume) does not invalidate it.
        epoch.open();
        assertTrue(epoch.isCurrent(token));
    }

    @Test
    public void closeMakesEarlierTokensStale() {
        StreamEpoch epoch = new StreamEpoch();
        epoch.open();
        int token = epoch.token();
        epoch.close();
        assertFalse(epoch.isCurrent(token));
        assertEquals(StreamEpoch.CLOSED, epoch.token());
    }

    @Test
    public void tokenFromBeforePauseStaysStaleAfterResume() {
        // A callback that started before the pause and finishes after the
        // resume must not add its change on top of the bridgeResumed snapshot.
        StreamEpoch epoch = new StreamEpoch();
        epoch.open();
        int beforePause = epoch.token();
        epoch.close();
        epoch.open();
        assertFalse(epoch.isCurrent(beforePause));
        assertTrue(epoch.isCurrent(epoch.token()));
    }

    @Test
    public void repeatedCloseIsHarmless() {
        StreamEpoch epoch = new StreamEpoch();
        epoch.open();
        epoch.close();
        epoch.close();
        epoch.open();
        int token = epoch.token();
        assertTrue(epoch.isCurrent(token));
        epoch.close();
        assertFalse(epoch.isCurrent(token));
    }

    @Test
    public void nothingTakesEffectAfterCloseReturns() throws Exception {
        // Mirrors the relay: producers check the token and add to a batch
        // under the epoch's lock; close() clears the batch under the same
        // lock. Once close() has returned, the batch must stay empty.
        StreamEpoch epoch = new StreamEpoch();
        epoch.open();
        List<Integer> batch = new ArrayList<>();
        AtomicBoolean stop = new AtomicBoolean();
        CountDownLatch running = new CountDownLatch(4);
        List<Thread> producers = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            Thread th = new Thread(() -> {
                running.countDown();
                while (!stop.get()) {
                    int token = epoch.token();
                    if (token == StreamEpoch.CLOSED) continue;
                    synchronized (epoch) {
                        if (!epoch.isCurrent(token)) continue;
                        batch.add(token);
                    }
                }
            });
            producers.add(th);
            th.start();
        }
        running.await();
        Thread.sleep(20);
        synchronized (epoch) {
            epoch.close();
            batch.clear();
        }
        epoch.open(); // resume: tokens from before must still be refused
        Thread.sleep(20);
        stop.set(true);
        for (Thread th : producers) th.join();

        assertFalse("producers kept running after the resume", batch.isEmpty());
        for (int token : batch) {
            assertEquals("only changes from after the resume", 1, token);
        }
    }
}
