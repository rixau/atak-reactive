package com.atakmap.android.reactive.bridge;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Follows each back press handed to the page until the page says whether it
 * used it.
 *
 * ATAK needs the answer to a back press at once, so the press is claimed on the
 * strength of a flag the page set earlier. That flag can be out of date: the
 * page may have closed its last handler for the press before (#118), or be hung
 * and never run a handler again (#117). So each press carries an ID and the page
 * answers it:
 * <ul>
 *   <li>not used: the press is claimed once with {@link #takeUnused(int)} and
 *       Java does what it would have done with the flag off;</li>
 *   <li>no answer for {@link #UNRESPONSIVE_AFTER_MS}: {@link #isUnresponsive(long)}
 *       is true until the answer comes, and the next press closes the panel.</li>
 * </ul>
 * An SDK from before the answers existed never sends one, so presses are only
 * followed once the page has declared that it answers.
 *
 * Presses are made on the UI thread and answered on the JavaBridge thread, so an
 * answer counts from when it arrives, however busy the UI thread is. IDs are
 * never reused, so an answer to a press that has been dropped is ignored. Kept
 * free of Android and ATAK types so it can be unit tested on the JVM.
 */
public final class BackPressTracker {

    /**
     * How long a press may go unanswered before the page counts as unresponsive.
     *
     * A working page answers within milliseconds, and the slow case to allow for
     * is a synchronous bridge call or a heavy render, which takes well under a
     * second or two. Any longer than this and a user facing a hung page has given
     * up on the back button. Guessing wrong is cheap: the first press is never
     * taken back, so a slow page still gets it, and only another press made after
     * the wait closes the panel.
     */
    public static final long UNRESPONSIVE_AFTER_MS = 3000;

    /** What a press can be offered to. */
    public interface Page {
        /** Whether the page says it has a useBackHandler mounted. */
        boolean hasHandler();

        /** Send the press, then call {@link #delivered} once it has been handed over. */
        void send(int id);

        /** Go back in history; false when there is nowhere to go back to. */
        boolean goBack();

        /** The press is being refused because the page looks hung. */
        void onUnresponsive();
    }

    /** Handed over, but not yet run in the page: its wait has not started. */
    private static final long NOT_DELIVERED = -1;

    private boolean pageAnswers = false;
    private int lastId = 0;
    /** Presses up to this ID are no longer acted on, only waited for. */
    private int abandonedUpTo = 0;
    /** Unanswered presses, by ID, with when each reached the page. */
    private final Map<Integer, Long> unanswered = new HashMap<>();
    /** Answered "not used", and not yet acted on. */
    private final Set<Integer> unused = new HashSet<>();

    /**
     * A page has loaded and will answer its presses. Presses made to the page
     * before it will never be answered, so they are dropped.
     */
    synchronized void pageDeclared() {
        clear();
        pageAnswers = true;
    }

    /**
     * Decide what becomes of a back press. UI thread.
     *
     * @return true if it was used or sent to the page; false when the host should
     *         close the panel
     */
    public boolean handle(Page page, long now) {
        if (isUnresponsive(now)) {
            page.onUnresponsive();
            abandon();
            return false;
        }
        if (page.hasHandler()) {
            page.send(press());
            return true;
        }
        return page.goBack();
    }

    /** A press is about to be sent to the page. Returns the ID to send with it. */
    synchronized int press() {
        lastId++;
        if (pageAnswers) unanswered.put(lastId, NOT_DELIVERED);
        return lastId;
    }

    /** The press has been handed to the WebView; its wait starts now. */
    public synchronized void delivered(int id, long now) {
        if (unanswered.containsKey(id)) unanswered.put(id, now);
    }

    /**
     * The page's answer. A repeated answer, or one to a dropped press, does nothing.
     *
     * @return true if the page did not use the press, so the caller must get
     *         {@link #takeUnused(int)} run on the UI thread
     */
    synchronized boolean answer(int id, boolean handled) {
        if (unanswered.remove(id) == null) return false;
        if (handled || id <= abandonedUpTo) return false;
        unused.add(id);
        return true;
    }

    /**
     * Claim an unused press just before acting on it. False if it was dropped
     * since the page answered, e.g. because the panel has closed.
     */
    synchronized boolean takeUnused(int id) {
        return unused.remove(id);
    }

    /** Whether a press has been waiting so long that the page looks hung. */
    synchronized boolean isUnresponsive(long now) {
        for (long deliveredAt : unanswered.values()) {
            if (deliveredAt != NOT_DELIVERED && now - deliveredAt >= UNRESPONSIVE_AFTER_MS) {
                return true;
            }
        }
        return false;
    }

    /**
     * The host is closing the panel because the page is unresponsive. A late
     * answer to an earlier press still shows that the page has recovered, but
     * must not go back or close anything on top of that.
     */
    synchronized void abandon() {
        abandonedUpTo = lastId;
        unused.clear();
    }

    /** Drop every press: the page, or the panel showing it, has gone. */
    public synchronized void clear() {
        unanswered.clear();
        unused.clear();
    }
}
