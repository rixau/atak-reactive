package com.atakmap.android.reactive.bridge;

/**
 * Lets a producer tell whether work begun on another thread still belongs to
 * the current listening period.
 *
 * ATAK calls item listeners on whichever thread changed the item (for CoT,
 * its CotDispatcher thread), and a callback can be mid-flight when the
 * producer stops on the main thread. Such a callback takes a {@link #token()}
 * when it starts and checks {@link #isCurrent(int)} before each effect: once
 * {@link #close()} has run, no token taken earlier is current again, even
 * after the next {@link #open()}. So nothing from before a pause can land after
 * it, or after the resume that follows.
 *
 * The producer synchronizes on this object to make a check and the effect it
 * guards atomic with respect to {@link #close()}. Kept free of Android and ATAK
 * types so it can be unit tested on the JVM.
 */
final class StreamEpoch {

    /** Returned by {@link #token()} while closed; never current. */
    static final int CLOSED = -1;

    private boolean open = false;
    private int epoch = 0;

    /** Start a listening period. Tokens taken from now on are current. */
    synchronized void open() {
        open = true;
    }

    /** End the listening period. Every token taken before is stale from now on. */
    synchronized void close() {
        if (!open) return;
        open = false;
        epoch = epoch == Integer.MAX_VALUE ? 0 : epoch + 1;
    }

    synchronized boolean isOpen() {
        return open;
    }

    /** Taken when a callback starts; {@link #CLOSED} if not listening. */
    synchronized int token() {
        return open ? epoch : CLOSED;
    }

    /** Whether work started with {@code token} may still take effect. */
    synchronized boolean isCurrent(int token) {
        return open && token != CLOSED && token == epoch;
    }
}
