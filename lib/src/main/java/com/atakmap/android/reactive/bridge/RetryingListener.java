package com.atakmap.android.reactive.bridge;

/**
 * One listener on an ATAK component that may not exist yet. Follows
 * {@link ListenerState} like every other producer, and while the listener is
 * wanted but its component is missing, keeps trying until it is there or the
 * listener is no longer wanted.
 *
 * Kept free of Android and ATAK types so it can be unit tested on the JVM.
 */
final class RetryingListener {

    interface Target {
        /**
         * Register the listener. False if the component is not available yet.
         *
         * @param isRetry false for the first attempt after each start or resume
         */
        boolean register(boolean isRetry);

        /** Undo a {@link #register} that returned true. */
        void unregister();
    }

    interface RetryTimer {
        /** Run {@code retry} once, a little later. */
        void schedule(Runnable retry);

        void cancel(Runnable retry);
    }

    private final Target target;
    private final RetryTimer timer;
    private final Runnable retry = this::retry;
    /** Demand and host pause. Guarded by {@code this}. */
    private final ListenerState state = new ListenerState();
    private boolean registered = false;

    RetryingListener(Target target, RetryTimer timer) {
        this.target = target;
        this.timer = timer;
    }

    synchronized void start() {
        apply(state.setWanted(true));
    }

    synchronized void stop() {
        apply(state.setWanted(false));
    }

    synchronized void pause() {
        apply(state.pause());
    }

    synchronized void resume() {
        apply(state.resume());
    }

    synchronized void dispose() {
        apply(state.dispose());
    }

    private void apply(ListenerState.Change change) {
        switch (change) {
            case START:
                tryRegister(false);
                break;
            case STOP:
                timer.cancel(retry);
                if (registered) {
                    registered = false;
                    target.unregister();
                }
                break;
            default:
                break;
        }
    }

    /** A retry already running when the listener was stopped must not register. */
    private synchronized void retry() {
        if (state.isActive() && !registered) tryRegister(true);
    }

    private void tryRegister(boolean isRetry) {
        registered = target.register(isRetry);
        if (!registered) timer.schedule(retry);
    }
}
