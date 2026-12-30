package com.atakmap.android.reactive;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class DevServerConnectionTest {

    private static final String DEV_URL = "http://localhost:5173";

    /** A task waiting for the fake clock. */
    private static final class Task {
        final Runnable run;
        final long at;

        Task(Runnable run, long at) {
            this.run = run;
            this.at = at;
        }
    }

    /** One clock for the UI and background threads, so every interleaving is chosen. */
    private static final class Panel implements DevServerConnection.Host {
        final List<String> loads = new ArrayList<>();
        final List<Task> tasks = new ArrayList<>();
        final DevServerConnection connection =
                new DevServerConnection(this, DEV_URL, this::probe, this::later);
        boolean up;
        int probes;
        long now;
        /** Whether data: pages finish as soon as they are loaded. */
        boolean finishPlaceholders = true;
        String lastPlaceholder;
        /** Something that happens on the UI thread while a check waits for its answer. */
        Runnable duringProbe;
        DevServerConnection.Check lastCheck;

        private boolean probe(DevServerConnection.Check check) {
            probes++;
            lastCheck = check;
            if (duringProbe != null) duringProbe.run();
            return up;
        }

        private void later(Runnable task, long delayMs) {
            tasks.add(new Task(task, now + delayMs));
        }

        @Override
        public void loadPlaceholder(String url) {
            lastPlaceholder = url;
            loads.add(url.contains("Dev server not running") ? "error" : "loading");
            if (finishPlaceholders) later(() -> connection.onPageFinished(url), 0);
        }

        void finishPlaceholder() {
            connection.onPageFinished(lastPlaceholder);
        }

        @Override
        public void loadApp() {
            loads.add("app");
        }

        @Override
        public void post(Runnable task, long delayMs) {
            later(task, delayMs);
        }

        @Override
        public void log(String message) {
        }

        @Override
        public void warn(String message) {
        }

        /** Run everything due in the next ms milliseconds, in order. */
        void advance(long ms) {
            long end = now + ms;
            while (true) {
                Task due = null;
                for (Task t : tasks) {
                    if (t.at <= end && (due == null || t.at < due.at)) due = t;
                }
                if (due == null) break;
                tasks.remove(due);
                now = Math.max(now, due.at);
                due.run.run();
            }
            now = end;
        }

        void failLoad() {
            connection.onLoadFailed();
            // WebView reports the page that failed as finished too.
            connection.onPageFinished(DEV_URL + "/");
        }

        void assertLoads(String... expected) {
            assertEquals(Arrays.asList(expected), loads);
        }
    }

    // --- opening ---

    @Test
    public void opensTheAppWhenTheServerIsUp() {
        Panel p = new Panel();
        p.up = true;
        p.connection.open();
        p.advance(10_000);
        p.assertLoads("loading", "app");
        assertEquals("no checks once the app is loaded", 1, p.probes);
    }

    @Test
    public void appWaitsForTheLoadingPageToFinish() {
        Panel p = new Panel();
        p.up = true;
        p.finishPlaceholders = false;
        p.connection.open();
        p.advance(100);
        p.assertLoads("loading");

        // The previous page finishing late is not the loading page finishing.
        p.connection.onPageFinished(DEV_URL + "/");
        p.assertLoads("loading");

        p.finishPlaceholder();
        p.assertLoads("loading", "app");
        p.advance(10_000);
        p.assertLoads("loading", "app");
    }

    @Test
    public void aLoadingPageThatNeverFinishesDoesNotBlockTheApp() {
        Panel p = new Panel();
        p.up = true;
        p.finishPlaceholders = false;
        p.connection.open();
        p.advance(10_000);
        p.assertLoads("loading", "loading", "loading", "app");
    }

    @Test
    public void onlyTheLatestAttemptAtAPlaceholderCounts() {
        Panel p = new Panel();
        p.up = true;
        p.finishPlaceholders = false;
        p.connection.open();
        String first = p.lastPlaceholder;
        p.advance(DevServerConnection.PLACEHOLDER_TIMEOUT_MS);
        p.assertLoads("loading", "loading");

        // The first attempt was only slow. The second is still loading.
        p.connection.onPageFinished(first);
        p.assertLoads("loading", "loading");

        p.finishPlaceholder();
        p.assertLoads("loading", "loading", "app");
        p.advance(20_000);
        p.assertLoads("loading", "loading", "app");
    }

    @Test
    public void theErrorPageFinishingLateIsNotTheLoadingPageFinishing() {
        Panel p = new Panel();
        p.connection.open();
        p.advance(100);
        String error = p.lastPlaceholder;
        p.connection.pause();

        p.up = true;
        p.finishPlaceholders = false;
        p.connection.open();
        p.advance(100);
        p.connection.onPageFinished(error);
        p.assertLoads("loading", "error", "loading");
        p.finishPlaceholder();
        p.assertLoads("loading", "error", "loading", "app");
    }

    @Test
    public void aFailureUnderTheLoadingPageIsLeftToTheCheck() {
        Panel p = new Panel();
        p.up = true;
        p.connection.open();
        p.connection.onPageFinished(p.lastPlaceholder);
        // The previous page's own reload failing, before the check has a result.
        p.failLoad();
        p.assertLoads("loading");
        p.advance(10_000);
        p.assertLoads("loading", "app");
    }

    @Test
    public void reopeningWhileTheLoadingPageLoadsDoesNotLoadItTwice() {
        Panel p = new Panel();
        p.up = true;
        p.finishPlaceholders = false;
        p.connection.open();
        p.connection.open();
        p.advance(100);
        p.finishPlaceholder();
        p.advance(10_000);
        p.assertLoads("loading", "app");
    }

    @Test
    public void everyReopenReachesTheApp() {
        Panel p = new Panel();
        p.up = true;
        for (int i = 0; i < 3; i++) {
            p.connection.open();
            p.advance(5_000);
            p.connection.pause();
        }
        p.assertLoads("loading", "app", "loading", "app", "loading", "app");
    }

    // --- server down ---

    @Test
    public void staysOnTheErrorPageWhileTheServerIsDown() {
        Panel p = new Panel();
        p.connection.open();
        p.advance(20_000);
        p.assertLoads("loading", "error");
        assertTrue("kept checking: " + p.probes, p.probes >= 10);
    }

    @Test
    public void errorPageShowsTheAddressTried() {
        Panel p = new Panel();
        p.connection.open();
        p.advance(100);
        assertTrue(p.lastPlaceholder.contains(DEV_URL));
    }

    @Test
    public void loadsTheAppOnceWhenTheServerComesUp() {
        Panel p = new Panel();
        p.connection.open();
        p.advance(5_000);
        p.up = true;
        p.advance(20_000);
        p.assertLoads("loading", "error", "app");
    }

    // --- failed loads (#6) ---

    @Test
    public void keepsCheckingAfterEveryFailedReload() {
        Panel p = new Panel();
        p.up = true;
        p.connection.open();
        p.advance(100);
        for (int i = 0; i < 3; i++) {
            p.failLoad();
            p.advance(2_500);
        }
        p.assertLoads("loading", "app", "error", "app", "error", "app", "error", "app");
    }

    @Test
    public void anErrorPageThatIsLostIsLoadedAgain() {
        Panel p = new Panel();
        p.up = true;
        p.connection.open();
        p.advance(100);
        p.up = false;
        p.finishPlaceholders = false;
        p.failLoad();
        p.advance(100);
        p.assertLoads("loading", "app", "error");
        p.advance(DevServerConnection.PLACEHOLDER_TIMEOUT_MS);
        p.assertLoads("loading", "app", "error", "error");
        p.finishPlaceholder();
        p.advance(10_000);
        p.assertLoads("loading", "app", "error", "error");
    }

    @Test
    public void aLateFailureOverTheErrorPageShowsItAgain() {
        Panel p = new Panel();
        p.connection.open();
        p.advance(100);
        p.failLoad();
        p.advance(10_000);
        p.assertLoads("loading", "error", "error");
        p.up = true;
        p.advance(2_500);
        p.assertLoads("loading", "error", "error", "app");
    }

    @Test
    public void aSecondFailureLeavesAnErrorPageThatIsStillLoadingAlone() {
        Panel p = new Panel();
        p.up = true;
        p.connection.open();
        p.advance(100);
        p.up = false;
        p.finishPlaceholders = false;
        p.failLoad();
        p.failLoad();
        p.assertLoads("loading", "app", "error");
    }

    // --- pause, resume, reset ---

    @Test
    public void resumeWithTheAppWaitingForThePlaceholderDoesNotCheckAgain() {
        Panel p = new Panel();
        p.up = true;
        p.finishPlaceholders = false;
        p.connection.open();
        p.advance(100);
        p.connection.pause();
        p.connection.resume();
        p.advance(100);
        assertEquals(1, p.probes);
        p.finishPlaceholder();
        p.advance(10_000);
        p.assertLoads("loading", "app");
        assertEquals(1, p.probes);
    }

    @Test
    public void aSlowCheckIsCancelledByPauseResetAndReopen() {
        for (int i = 0; i < 3; i++) {
            Panel p = new Panel();
            p.up = true;
            int which = i;
            p.duringProbe = () -> {
                p.duringProbe = null;
                assertTrue(p.lastCheck.isWanted());
                if (which == 0) p.connection.pause();
                if (which == 1) p.connection.reset();
                if (which == 2) p.connection.open();
                assertFalse("still wanted: " + which, p.lastCheck.isWanted());
            };
            p.connection.open();
            p.advance(20_000);
            if (which == 2) {
                p.assertLoads("loading", "loading", "app");
                assertEquals(2, p.probes);
            } else {
                p.assertLoads("loading");
                assertEquals(1, p.probes);
            }
        }
    }

    @Test
    public void resumeStartsCheckingAgainAfterAFailedLoad() {
        Panel p = new Panel();
        p.up = true;
        p.connection.open();
        p.advance(100);
        p.up = false;
        p.failLoad();
        p.advance(3_000);
        p.connection.pause();
        int probes = p.probes;
        p.up = true;
        p.advance(20_000);
        assertEquals("no checks while paused", probes, p.probes);

        p.connection.resume();
        p.advance(3_000);
        p.assertLoads("loading", "app", "error", "app");
    }

    @Test
    public void aLoadThatFailsWhilePausedIsPickedUpOnResume() {
        Panel p = new Panel();
        p.up = true;
        p.connection.open();
        p.advance(100);
        p.connection.pause();
        p.failLoad();
        int probes = p.probes;
        p.advance(20_000);
        assertEquals("no checks while paused", probes, p.probes);
        p.connection.resume();
        p.advance(3_000);
        p.assertLoads("loading", "app", "error", "app");
    }

    @Test
    public void pausedBeforeTheFirstResultCarriesOnFromResume() {
        Panel p = new Panel();
        p.up = true;
        p.connection.open();
        p.connection.pause();
        p.advance(10_000);
        p.assertLoads("loading");
        p.connection.resume();
        p.advance(100);
        p.assertLoads("loading", "app");
    }

    @Test
    public void resumeWithTheAppLoadedDoesNothing() {
        Panel p = new Panel();
        p.up = true;
        p.connection.open();
        p.advance(100);
        p.connection.pause();
        p.connection.resume();
        p.advance(10_000);
        p.assertLoads("loading", "app");
        assertEquals(1, p.probes);
    }

    @Test
    public void repeatedResumesDoNotStackUpChecks() {
        Panel p = new Panel();
        p.connection.open();
        p.advance(100);
        for (int i = 0; i < 5; i++) p.connection.resume();
        int probes = p.probes;
        p.advance(DevServerConnection.RETRY_MS);
        assertEquals(probes + 1, p.probes);
    }

    @Test
    public void aResultThatArrivesAfterResetIsDropped() {
        Panel p = new Panel();
        p.up = true;
        p.connection.open();
        // Run the check but not the result it posts.
        for (Task t : new ArrayList<>(p.tasks)) {
            if (t.at == 0) {
                p.tasks.remove(t);
                t.run.run();
            }
        }
        assertEquals(1, p.probes);
        p.connection.reset();
        p.advance(20_000);
        p.assertLoads("loading");
        assertEquals(1, p.probes);
    }

    @Test
    public void resetForgetsALoadThatWasWaiting() {
        Panel p = new Panel();
        p.up = true;
        p.finishPlaceholders = false;
        p.connection.open();
        p.advance(100);
        p.connection.reset();
        p.finishPlaceholder();
        p.advance(20_000);
        p.assertLoads("loading");

        // The rebuilt WebView starts from scratch.
        p.finishPlaceholders = true;
        p.connection.open();
        p.advance(100);
        p.assertLoads("loading", "loading", "app");
    }

    // --- placeholders and back press ---

    @Test
    public void backPressTreatsBothPagesAsPlaceholders() {
        Panel p = new Panel();
        p.connection.open();
        assertTrue(BackPress.isPlaceholder(p.lastPlaceholder));
        p.advance(100);
        assertEquals("error", p.loads.get(p.loads.size() - 1));
        assertTrue(BackPress.isPlaceholder(p.lastPlaceholder));
    }

    // --- the HTTP check (#101) ---

    /** Accepts one connection and answers it with the given bytes, then closes. */
    private static boolean checkAgainst(String response, List<String> request) throws Exception {
        return checkAgainst(response, request, 0);
    }

    private static boolean checkAgainst(String response, List<String> request, long delayMs)
            throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept()) {
                    if (response == null) return;
                    InputStream in = s.getInputStream();
                    StringBuilder got = new StringBuilder();
                    while (got.indexOf("\r\n\r\n") < 0) got.append((char) in.read());
                    request.add(got.toString());
                    Thread.sleep(delayMs);
                    s.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
                } catch (Exception ignored) {
                    // the assertion on the result reports it
                }
            });
            t.start();
            boolean up = DevServerConnection.answersHttp("127.0.0.1", server.getLocalPort(), () -> true);
            t.join(5_000);
            return up;
        }
    }

    private static boolean checkAgainst(String response) throws Exception {
        return checkAgainst(response, Collections.synchronizedList(new ArrayList<>()));
    }

    @Test
    public void anyHttpStatusCountsAsUp() throws Exception {
        assertTrue(checkAgainst("HTTP/1.1 200 OK\r\n\r\n"));
        assertTrue(checkAgainst("HTTP/1.1 403 Forbidden\r\n\r\n"));
        assertTrue(checkAgainst("HTTP/1.0 500 Oops\r\n\r\n"));
    }

    @Test(timeout = 20_000)
    public void aServerThatIsSlowToAnswerIsUp() throws Exception {
        assertTrue(checkAgainst("HTTP/1.1 200 OK\r\n\r\n", new ArrayList<>(), 3_000));
    }

    @Test(timeout = 20_000)
    public void aCancelledCheckStopsWaitingForAnAnswer() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            long start = System.nanoTime();
            long cancelAt = start + 300_000_000L;
            assertFalse(DevServerConnection.answersHttp("127.0.0.1", server.getLocalPort(),
                    () -> System.nanoTime() < cancelAt));
            long tookMs = (System.nanoTime() - start) / 1_000_000L;
            assertTrue("took " + tookMs + " ms", tookMs < 3_000);
        }
    }

    @Test
    public void sendsAHostHeader() throws Exception {
        List<String> request = Collections.synchronizedList(new ArrayList<>());
        assertTrue(checkAgainst("HTTP/1.1 200 OK\r\n\r\n", request));
        assertTrue(request.get(0), request.get(0).startsWith("HEAD / HTTP/1.1\r\n"));
        assertTrue(request.get(0), request.get(0).contains("\r\nHost: 127.0.0.1:"));
    }

    @Test
    public void aConnectionAcceptedThenDroppedIsDown() throws Exception {
        assertFalse(checkAgainst(null));
    }

    @Test
    public void somethingOtherThanHttpIsDown() throws Exception {
        assertFalse(checkAgainst("SSH-2.0-OpenSSH_9.6\r\n"));
        assertFalse(checkAgainst("HTTP/1.1"));
    }

    @Test
    public void nothingListeningIsDown() throws Exception {
        int port;
        try (ServerSocket server = new ServerSocket(0)) {
            port = server.getLocalPort();
        }
        assertFalse(DevServerConnection.answersHttp("127.0.0.1", port, () -> true));
    }

    @Test(timeout = 20_000)
    public void aServerThatNeverAnswersTimesOut() throws Exception {
        // The backlog completes the connection; nothing ever reads or answers.
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            assertFalse(DevServerConnection.answersHttp("127.0.0.1", server.getLocalPort(), () -> true));
        }
    }
}
