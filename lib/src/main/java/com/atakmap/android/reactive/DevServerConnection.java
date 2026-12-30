package com.atakmap.android.reactive;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

/**
 * Debug builds only: decides what a panel shows while it finds, loses and finds
 * again the Vite dev server. Shared by ReactiveDropDown and ReactiveWebView, which
 * create one only in dev mode. Plain Java, so it can be unit-tested on the JVM.
 *
 * Two rules keep the panel from sticking:
 * <ul>
 *   <li>While the panel is active and not showing the app, a check of the server is
 *       always outstanding. A failed load goes back to the error page and checks
 *       again, however often it happens (#6).</li>
 *   <li>Nothing is loaded over a loading or error page until that page has finished.
 *       With both loads in flight the placeholder can commit last and cancel the
 *       other one (#104).</li>
 * </ul>
 *
 * UI thread only, except where noted.
 */
final class DevServerConnection {

    /** The container's side. */
    interface Host {
        /** Load one of the data: pages into the WebView. */
        void loadPlaceholder(String url);

        /** Load the app from the dev server. */
        void loadApp();

        /** Run on the UI thread. Called from any thread. */
        void post(Runnable task, long delayMs);

        void log(String message);

        void warn(String message);
    }

    /** Whether the dev server is up. Called on a background thread. */
    interface Probe {
        /** May give up and return anything once the check is no longer wanted. */
        boolean isUp(Check check);
    }

    /** A check of the server in progress. */
    interface Check {
        /** False once the check was cancelled. Called from any thread. */
        boolean isWanted();
    }

    /** Runs a task on a background thread after a delay. */
    interface Background {
        void run(Runnable task, long delayMs);
    }

    private enum Page { NONE, LOADING, ERROR, APP }

    static final long RETRY_MS = 2000;
    /** How long a placeholder gets to finish before it is loaded again; doubles each time. */
    static final long PLACEHOLDER_TIMEOUT_MS = 500;
    static final int PLACEHOLDER_ATTEMPTS = 3;

    private static final int CONNECT_TIMEOUT_MS = 500;
    /** Long, because Vite can be up and still slow to answer, e.g. in a plugin's transform. */
    private static final int RESPONSE_TIMEOUT_MS = 10_000;
    /** How soon a check waiting for an answer notices that it was cancelled. */
    private static final int CANCEL_POLL_MS = 250;

    // The dev pages leave the body transparent rather than naming a colour: the
    // WebView is transparent too, so they sit on the configured page background,
    // whether that is a colour or a drawable the page cannot reproduce.
    private static final String PAGE_START =
            "data:text/html;charset=utf-8," +
            "<html><body style='margin:0;background:transparent;display:flex;" +
            "flex-direction:column;align-items:center;justify-content:center;" +
            "height:100vh;font-family:sans-serif;color:%238d99ae'>" +
            "<div style='font-size:13px;letter-spacing:1px;text-transform:uppercase;" +
            "opacity:0.5;margin-bottom:22px'>atak-reactive dev</div>";

    static final String LOADING_HTML = PAGE_START +
            "<div style='font-size:14px'>Connecting to dev server...</div>" +
            "</body></html>";

    private static final String ERROR_TEMPLATE = PAGE_START +
            "<div style='font-size:14px;color:%23f87171'>Dev server not running</div>" +
            "<div style='font-size:13px;margin-top:7px;font-family:monospace;opacity:0.85'>ADDR</div>" +
            "<div style='font-size:12px;margin-top:24px;opacity:0.7'>Run: npx @atak-reactive/cli dev</div>" +
            "</body></html>";

    private final Host host;
    private final Probe probe;
    private final Background background;
    private final String devUrl;
    /**
     * Shows the address that was actually tried. Host and port are both resolved at
     * build time, so when either is wrong the screen otherwise reads as "the server
     * is down" when the plugin was really looking somewhere else.
     */
    private final String errorHtml;

    /** The page last loaded into the WebView. */
    private Page current = Page.NONE;
    /** False while {@link #current} is a placeholder that has not finished loading. */
    private boolean settled = true;
    /** What to load once {@link #current} has settled, or null. */
    private Page next;
    /**
     * The latest attempt at loading a placeholder, also written into its URL. The
     * finish or timeout of an earlier one is ignored: a retry is still loading then,
     * and the app must not be loaded over it.
     */
    private int placeholderId;

    /** Between open()/resume() and pause(); no checks run otherwise. */
    private boolean active;
    /**
     * Cancellation token for checks: bumped by every start and stop, on the UI
     * thread. A result carrying an older one is dropped. Volatile for the
     * background thread.
     */
    private volatile int generation;

    DevServerConnection(Host host, String devHost, int devPort) {
        this(host, "http://" + devHost + ":" + devPort,
                check -> answersHttp(devHost, devPort, check), DevServerConnection::startThread);
    }

    DevServerConnection(Host host, String devUrl, Probe probe, Background background) {
        this.host = host;
        this.devUrl = devUrl;
        this.probe = probe;
        this.background = background;
        this.errorHtml = ERROR_TEMPLATE.replace("ADDR", devUrl);
    }

    /** Show the loading page, then the app or the error page. */
    void open() {
        active = true;
        show(Page.LOADING);
        startChecking(0);
    }

    /** Stop checking until {@link #resume()} or {@link #open()}. */
    void pause() {
        active = false;
        generation++;
    }

    /** Carry on after {@link #pause()}, if the app had not been reached. */
    void resume() {
        if (active) return;
        active = true;
        Page wanted = wanted();
        if (wanted == Page.LOADING) {
            startChecking(0);
        } else if (wanted == Page.ERROR) {
            startChecking(RETRY_MS);
        }
    }

    /** The WebView is gone, for good or to be rebuilt. */
    void reset() {
        pause();
        placeholderId++;
        current = Page.NONE;
        settled = true;
        next = null;
    }

    /** The WebView could not load its main page. */
    void onLoadFailed() {
        // The check already running decides what replaces the loading page.
        if (current == Page.LOADING) return;
        if (current == Page.ERROR) {
            // A late failure can put the browser's own error page over ours. Not
            // settled means the timeout below is about to show ours anyway.
            if (settled) load(Page.ERROR);
            return;
        }
        host.warn("Dev server connection lost");
        load(Page.ERROR);
        if (active) startChecking(RETRY_MS);
    }

    void onPageFinished(String url) {
        if (!settled && url != null && url.startsWith("data:")
                && url.contains(attemptMarker(placeholderId))) {
            settle();
        }
    }

    private void startChecking(long delayMs) {
        check(++generation, delayMs);
    }

    private void check(int token, long delayMs) {
        background.run(() -> {
            if (token != generation) return;
            boolean up = probe.isUp(() -> token == generation);
            host.post(() -> onChecked(token, up), 0);
        }, delayMs);
    }

    private void onChecked(int token, boolean up) {
        // The panel can close, or its WebView go, between the check and this.
        if (token != generation) return;
        boolean errorShown = wanted() == Page.ERROR;
        if (up) {
            host.log(errorShown ? "Dev server came back — reloading " + devUrl
                    : "Dev server reachable, loading from " + devUrl);
            show(Page.APP);
            return;
        }
        if (!errorShown) {
            host.warn("Dev server not running — run: npx @atak-reactive/cli dev");
            show(Page.ERROR);
        }
        check(token, RETRY_MS);
    }

    private Page wanted() {
        return next != null ? next : current;
    }

    /** Load a page now, or once the placeholder still loading has finished. */
    private void show(Page page) {
        if (settled) {
            load(page);
        } else {
            next = page == current ? null : page;
        }
    }

    private void load(Page page) {
        current = page;
        next = null;
        if (page == Page.APP) {
            settled = true;
            host.loadApp();
        } else {
            settled = false;
            loadPlaceholder(1);
        }
    }

    /**
     * A placeholder's load can itself be lost: when the page reloads itself and
     * fails, the browser's own error page usually commits over ours. Load it again
     * if it does not finish, and after a few tries carry on regardless rather than
     * wait for ever.
     */
    private void loadPlaceholder(int attempt) {
        int id = ++placeholderId;
        host.loadPlaceholder((current == Page.LOADING ? LOADING_HTML : errorHtml)
                + attemptMarker(id));
        host.post(() -> {
            if (id != placeholderId || settled) return;
            if (attempt < PLACEHOLDER_ATTEMPTS) {
                loadPlaceholder(attempt + 1);
            } else {
                settle();
            }
        }, PLACEHOLDER_TIMEOUT_MS << (attempt - 1));
    }

    private void settle() {
        settled = true;
        if (next != null) load(next);
    }

    /** An HTML comment, so it changes the URL but not the page. */
    private static String attemptMarker(int id) {
        return "<!--attempt-" + id + "-->";
    }

    private static void startThread(Runnable task, long delayMs) {
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                return;
            }
            task.run();
        }, "atak-reactive-dev-check");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Whether something at the address answers HTTP, with any status. Connecting is
     * not enough: over {@code adb reverse}, adbd accepts the connection on the
     * device whether or not anything is listening on the host, then drops it (#101).
     *
     * A plain socket rather than HttpURLConnection: no proxy, redirects, retries or
     * cleartext policy to get in the way, and one deadline covers the response. Gives up
     * early once the check is cancelled, so slow checks do not pile up.
     */
    static boolean answersHttp(String devHost, int devPort, Check check) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(devHost, devPort), CONNECT_TIMEOUT_MS);
            long deadline = System.nanoTime() + RESPONSE_TIMEOUT_MS * 1_000_000L;
            socket.getOutputStream().write(("HEAD / HTTP/1.1\r\nHost: " + devHost + ":" + devPort
                    + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));

            InputStream in = socket.getInputStream();
            byte[] start = new byte["HTTP/1.1 200".length()];
            int read = 0;
            while (read < start.length) {
                long left = (deadline - System.nanoTime()) / 1_000_000L;
                if (left <= 0 || !check.isWanted()) return false;
                socket.setSoTimeout((int) Math.min(left, CANCEL_POLL_MS));
                int n;
                try {
                    n = in.read(start, read, start.length - read);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                if (n < 0) return false;
                read += n;
            }
            return new String(start, StandardCharsets.US_ASCII).matches("HTTP/1\\.\\d \\d{3}");
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
