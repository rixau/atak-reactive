package com.atakmap.android.reactive.bridge;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

public class BackPressTrackerTest {

    private static final long LIMIT = BackPressTracker.UNRESPONSIVE_AFTER_MS;

    private static BackPressTracker answeringPage() {
        BackPressTracker presses = new BackPressTracker();
        presses.pageDeclared();
        return presses;
    }

    private static int pressAt(BackPressTracker presses, long now) {
        int id = presses.press();
        presses.delivered(id, now);
        return id;
    }

    @Test
    public void anUnusedPressIsClaimedOnce() {
        BackPressTracker presses = answeringPage();
        int id = pressAt(presses, 0);
        assertTrue(presses.answer(id, false));
        assertTrue(presses.takeUnused(id));
        assertFalse(presses.takeUnused(id));
    }

    @Test
    public void aHandledPressNeedsNothingMore() {
        BackPressTracker presses = answeringPage();
        int id = pressAt(presses, 0);
        assertFalse(presses.answer(id, true));
        assertFalse(presses.takeUnused(id));
        assertFalse(presses.isUnresponsive(LIMIT * 10));
    }

    @Test
    public void aRepeatedAnswerIsIgnored() {
        BackPressTracker presses = answeringPage();
        int id = pressAt(presses, 0);
        assertTrue(presses.answer(id, false));
        assertFalse(presses.answer(id, false));
        assertTrue(presses.takeUnused(id));
        assertFalse(presses.answer(id, false));
        assertFalse(presses.takeUnused(id));
    }

    @Test
    public void anAnswerToAPressThatWasNeverMadeIsIgnored() {
        BackPressTracker presses = answeringPage();
        assertFalse(presses.answer(1, false));
        assertFalse(presses.takeUnused(1));
    }

    @Test
    public void quickPressesAreAnsweredSeparately() {
        BackPressTracker presses = answeringPage();
        int first = pressAt(presses, 0);
        int second = pressAt(presses, 1);
        assertNotEquals(first, second);
        assertFalse(presses.answer(first, true));
        assertTrue(presses.answer(second, false));
        assertFalse(presses.takeUnused(first));
        assertTrue(presses.takeUnused(second));
    }

    @Test
    public void unresponsiveOnceThePressHasWaitedLongEnough() {
        BackPressTracker presses = answeringPage();
        pressAt(presses, 1000);
        // A later press does not restart the wait.
        pressAt(presses, 1000 + LIMIT - 1);
        assertFalse(presses.isUnresponsive(1000 + LIMIT - 1));
        assertTrue(presses.isUnresponsive(1000 + LIMIT));
    }

    @Test
    public void theWaitStartsWhenThePressReachesThePage() {
        BackPressTracker presses = answeringPage();
        int id = presses.press();
        assertFalse(presses.isUnresponsive(LIMIT * 10));
        presses.delivered(id, LIMIT * 10);
        assertFalse(presses.isUnresponsive(LIMIT * 11 - 1));
        assertTrue(presses.isUnresponsive(LIMIT * 11));
    }

    @Test
    public void anAnswerThatBeatsTheDeliveryNoteIsNotWaitedForAgain() {
        BackPressTracker presses = answeringPage();
        int id = presses.press();
        presses.answer(id, true);
        presses.delivered(id, 0);
        assertFalse(presses.isUnresponsive(LIMIT));
    }

    @Test
    public void aSlowPageThatAnswersIsResponsiveAgain() {
        BackPressTracker presses = answeringPage();
        int id = pressAt(presses, 0);
        assertTrue(presses.isUnresponsive(LIMIT));
        presses.answer(id, true);
        assertFalse(presses.isUnresponsive(LIMIT));
    }

    @Test
    public void aLateAnswerDoesNotActOnTopOfTheHostClosing() {
        BackPressTracker presses = answeringPage();
        int answeredEarlier = pressAt(presses, 0);
        int late = pressAt(presses, 0);
        assertTrue(presses.answer(answeredEarlier, false));
        assertTrue(presses.isUnresponsive(LIMIT));
        presses.abandon();

        assertFalse(presses.takeUnused(answeredEarlier));
        // Still hung as far as anyone knows, until the page answers.
        assertTrue(presses.isUnresponsive(LIMIT));
        assertFalse(presses.answer(late, false));
        assertFalse(presses.takeUnused(late));
        assertFalse(presses.isUnresponsive(LIMIT));

        // The recovered page's next press works as usual.
        int next = pressAt(presses, LIMIT);
        assertTrue(presses.answer(next, false));
        assertTrue(presses.takeUnused(next));
    }

    /** An SDK from before the answers never sends one; that is not a hang. */
    @Test
    public void aPageThatDoesNotAnswerIsNeverUnresponsive() {
        BackPressTracker presses = new BackPressTracker();
        int id = pressAt(presses, 0);
        assertFalse(presses.isUnresponsive(LIMIT * 10));
        assertFalse(presses.answer(id, false));
    }

    @Test
    public void clearDropsWaitingAndUnusedPresses() {
        BackPressTracker presses = answeringPage();
        int unused = pressAt(presses, 0);
        int waiting = pressAt(presses, 0);
        assertTrue(presses.answer(unused, false));
        presses.clear();

        assertFalse(presses.takeUnused(unused));
        assertFalse(presses.isUnresponsive(LIMIT));
        assertFalse(presses.answer(waiting, false));
        assertFalse(presses.takeUnused(waiting));

        // The same page is shown again: it still answers, and no ID comes back.
        int next = pressAt(presses, LIMIT);
        assertNotEquals(unused, next);
        assertNotEquals(waiting, next);
        assertTrue(presses.isUnresponsive(LIMIT * 2));
    }

    @Test
    public void aNewPageDropsThePreviousPagesPresses() {
        BackPressTracker presses = answeringPage();
        int old = pressAt(presses, 0);
        presses.pageDeclared();
        assertFalse(presses.isUnresponsive(LIMIT));
        assertFalse(presses.answer(old, false));
    }

    /** Answers race the panel closing: each press is claimed at most once, and none after. */
    @Test
    public void answersRacingAClear() throws Exception {
        for (int round = 0; round < 200; round++) {
            BackPressTracker presses = answeringPage();
            int id = pressAt(presses, 0);
            AtomicInteger claimed = new AtomicInteger();
            CountDownLatch start = new CountDownLatch(1);
            Runnable answer = () -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    return;
                }
                if (presses.answer(id, false) && presses.takeUnused(id)) claimed.incrementAndGet();
            };
            Thread a = new Thread(answer);
            Thread b = new Thread(answer);
            a.start();
            b.start();
            start.countDown();
            presses.clear();
            a.join();
            b.join();
            assertTrue(claimed.get() <= 1);
            assertFalse(presses.takeUnused(id));
        }
    }
}
