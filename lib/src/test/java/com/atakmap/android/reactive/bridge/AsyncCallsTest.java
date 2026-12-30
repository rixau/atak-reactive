package com.atakmap.android.reactive.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.atakmap.android.reactive.AsyncBridgeMethod;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Test;

/** The main thread and its clock are the test's: nothing is delivered until it runs them. */
public class AsyncCallsTest {

    private static final class FakeHost implements AsyncCalls.Host {
        private static final class Task {
            final Runnable run;
            final long at;

            Task(Runnable run, long at) {
                this.run = run;
                this.at = at;
            }
        }

        final List<Task> tasks = new ArrayList<>();
        final List<String> scripts = new ArrayList<>();
        final List<String> warnings = Collections.synchronizedList(new ArrayList<>());
        long now = 0;

        @Override
        public synchronized void post(Runnable task, long delayMs) {
            tasks.add(new Task(task, now + delayMs));
            notifyAll();
        }

        @Override
        public synchronized void cancel(Runnable task) {
            tasks.removeIf(t -> t.run == task);
        }

        @Override
        public void evaluate(String script) {
            scripts.add(script);
        }

        @Override
        public void warn(String message) {
            warnings.add(message);
        }

        private synchronized Runnable next() {
            for (Task t : tasks) {
                if (t.at <= now) {
                    tasks.remove(t);
                    return t.run;
                }
            }
            return null;
        }

        /** Runs what is due after {@code ms} more. */
        void advance(long ms) {
            synchronized (this) {
                now += ms;
            }
            for (Runnable r = next(); r != null; r = next()) r.run();
        }

        /** Waits until a background thread has posted a result. */
        synchronized void awaitPosted(int count) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (tasks.stream().filter(t -> t.at <= now).count() < count) {
                long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (left <= 0) throw new AssertionError("no result within 10 s");
                wait(left);
            }
        }
    }

    /** Each call to work() waits until the test releases it by name. */
    static class Slow {
        final Map<String, CountDownLatch> gates = new ConcurrentHashMap<>();
        final Map<String, CountDownLatch> started = new ConcurrentHashMap<>();
        final CountDownLatch interrupted = new CountDownLatch(1);

        private static CountDownLatch latch(Map<String, CountDownLatch> map, String name) {
            return map.computeIfAbsent(name, n -> new CountDownLatch(1));
        }

        @AsyncBridgeMethod(timeoutMillis = 1000)
        public String work(String name) throws InterruptedException {
            latch(started, name).countDown();
            try {
                latch(gates, name).await();
            } catch (InterruptedException e) {
                interrupted.countDown();
                throw e;
            }
            return name;
        }

        /** Like a blocking socket read: an interrupt does not end it. */
        @AsyncBridgeMethod(timeoutMillis = 1000)
        public String stubborn(String name) {
            latch(started, name).countDown();
            while (true) {
                try {
                    latch(gates, name).await();
                    return name;
                } catch (InterruptedException e) {
                    interrupted.countDown();
                }
            }
        }

        @AsyncBridgeMethod
        public void fails(String secret) {
            throw new IllegalStateException("can't \"read\" " + secret);
        }

        void release(String name) {
            latch(gates, name).countDown();
        }

        void awaitStarted(String name) throws InterruptedException {
            assertTrue(name + " started", latch(started, name).await(10, TimeUnit.SECONDS));
        }
    }

    private final Slow slow = new Slow();
    private final FakeHost host = new FakeHost();
    private final ThreadPoolExecutor pool = AsyncCalls.newPool();
    private final AsyncCalls calls = calls(host);

    private AsyncCalls calls(FakeHost on) {
        AsyncCalls c = new AsyncCalls(on, pool);
        c.setMethods(Collections.singletonMap("_slow", AsyncMethod.of("_slow", slow)));
        return c;
    }

    @After
    public void stopThreads() {
        pool.shutdownNow();
        for (CountDownLatch gate : slow.gates.values()) gate.countDown();
    }

    private String start(int id, String method, String arg) {
        return calls.call("page1", id, "_slow", method, "[\"" + arg + "\"]");
    }

    private static String settled(String token, int id, boolean ok, String literal) {
        return "window.__atakAsync && window.__atakAsync.settle(\"" + token + "\", " + id + ", "
                + ok + ", " + literal + ")";
    }

    @Test
    public void aPageIsToldTheAsyncMethods() {
        String names = calls.startPage("page1");
        assertTrue(names, names.startsWith("{\"_slow\":["));
        for (String name : Arrays.asList("work", "stubborn", "fails")) {
            assertTrue(names, names.contains("\"" + name + "\""));
        }
        assertFalse(names, names.contains("release"));
    }

    @Test
    public void callsSettleInTheOrderTheyFinish() throws Exception {
        calls.startPage("page1");
        assertEquals("", start(1, "work", "a"));
        assertEquals("", start(2, "work", "b"));
        slow.release("b");
        host.awaitPosted(1);
        slow.release("a");
        host.awaitPosted(2);
        assertEquals("nothing is delivered off the main thread",
                Collections.emptyList(), host.scripts);
        host.advance(0);
        assertEquals(Arrays.asList(settled("page1", 2, true, "\"b\""),
                settled("page1", 1, true, "\"a\"")), host.scripts);
        assertTrue("the timeouts are cancelled", host.tasks.isEmpty());
    }

    @Test
    public void anExceptionRejectsWithItsTextAndIsLoggedWithoutIt() throws Exception {
        calls.startPage("page1");
        start(1, "fails", "secret");
        finishThreads(); // It is logged after it is posted.
        host.advance(0);
        assertEquals(Collections.singletonList(settled("page1", 1, false,
                "\"java.lang.IllegalStateException: can\\'t \\\"read\\\" secret\"")), host.scripts);
        assertEquals(Collections.singletonList(
                "_slow.fails threw java.lang.IllegalStateException"), host.warnings);
    }

    @Test
    public void aTimeoutRejectsInterruptsAndDropsTheLateResult() throws Exception {
        calls.startPage("page1");
        start(1, "stubborn", "a");
        slow.awaitStarted("a");
        host.advance(999);
        assertEquals(Collections.emptyList(), host.scripts);
        host.advance(1);
        List<String> rejected = Collections.singletonList(settled("page1", 1, false,
                "\"_slow.stubborn timed out after 1000 ms\""));
        assertEquals(rejected, host.scripts);
        assertEquals(1, host.warnings.size());
        assertTrue("interrupted", slow.interrupted.await(10, TimeUnit.SECONDS));

        slow.release("a");
        finishThreads();
        host.advance(0);
        assertEquals("the late result is dropped", rejected, host.scripts);
    }

    /**
     * Waits until every thread is completely done, logging included. Nothing can be
     * started after it. The pool's own task counts miss a task that is just starting.
     */
    private void finishThreads() throws InterruptedException {
        pool.shutdown();
        assertTrue("threads finished", pool.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    public void theTimeoutCountsTheWaitForAThread() throws Exception {
        calls.startPage("page1");
        for (int i = 1; i <= AsyncCalls.THREADS; i++) {
            start(i, "stubborn", "busy" + i);
            slow.awaitStarted("busy" + i);
        }
        start(9, "work", "waiting");
        assertEquals(1, pool.getQueue().size());
        host.advance(1000);
        assertTrue(host.scripts.contains(settled("page1", 9, false,
                "\"_slow.work timed out after 1000 ms\"")));
        assertEquals("it gives its place in the queue back", 0, pool.getQueue().size());
        for (int i = 1; i <= AsyncCalls.THREADS; i++) slow.release("busy" + i);
        finishThreads();
        assertFalse("it never runs", slow.started.containsKey("waiting"));
    }

    @Test
    public void aPageCanHave64CallsPending() throws Exception {
        calls.startPage("page1");
        for (int i = 1; i <= 64; i++) assertEquals("", start(i, "work", "a"));
        assertEquals("_slow.work: 64 async calls are already pending", start(65, "work", "a"));
        slow.release("a");
        host.awaitPosted(64);
        assertEquals("room again once they settle", "", start(66, "work", "a"));
    }

    @Test
    public void aFullQueueRefusesAtOnce() {
        // The pool is the plugin's, so other panels' calls fill it too.
        int accepted = 0;
        for (int panel = 0; panel < 5; panel++) {
            AsyncCalls other = calls(new FakeHost());
            other.startPage("other");
            for (int i = 1; i <= 64 && accepted < 4 + 256; i++, accepted++) {
                assertEquals("", other.call("other", i, "_slow", "stubborn", "[\"x\"]"));
            }
        }
        calls.startPage("page1");
        String refused = "_slow.work: too many async calls are waiting for a thread";
        assertEquals(refused, start(1, "work", "a"));
        assertTrue("a refused call has no timeout", host.tasks.isEmpty());
    }

    @Test
    public void aReloadCancelsTheOldPagesCalls() throws Exception {
        calls.startPage("page1");
        start(1, "work", "running");
        slow.awaitStarted("running");
        calls.startPage("page2");
        assertTrue("interrupted", slow.interrupted.await(10, TimeUnit.SECONDS));
        finishThreads();
        host.advance(5000);
        assertEquals("neither a result nor a timeout", Collections.emptyList(), host.scripts);
        assertEquals("a cancelled call is not a failure", Collections.emptyList(), host.warnings);
        assertEquals("This page is no longer current", start(2, "work", "a"));
    }

    @Test
    public void aLateResultNeverReachesTheNewPage() throws Exception {
        calls.startPage("page1");
        // Ignores the interrupt and finishes after the reload.
        start(1, "stubborn", "late");
        slow.awaitStarted("late");
        // Has finished, but the main thread has not delivered it yet.
        start(2, "work", "posted");
        slow.release("posted");
        host.awaitPosted(1);

        calls.startPage("page2");
        calls.call("page2", 1, "_slow", "work", "[\"new\"]");
        slow.release("late");
        slow.release("new");
        finishThreads();
        host.advance(5000);
        assertEquals(Collections.singletonList(settled("page2", 1, true, "\"new\"")), host.scripts);
    }

    @Test
    public void disposeCancelsEverything() throws Exception {
        calls.startPage("page1");
        start(1, "work", "running");
        slow.awaitStarted("running");
        start(2, "work", "posted");
        slow.release("posted");
        host.awaitPosted(1);

        calls.dispose();
        assertTrue("interrupted", slow.interrupted.await(10, TimeUnit.SECONDS));
        finishThreads();
        host.advance(5000);
        assertEquals("the WebView is destroyed", Collections.emptyList(), host.scripts);
        assertEquals("{}", calls.startPage("page2"));
        assertEquals("This page is no longer current",
                calls.call("page2", 1, "_slow", "work", "[\"a\"]"));
    }

    @Test
    public void aCallThatFinishesAtOnceStillSettles() {
        ThreadPoolExecutor inline = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>()) {
            @Override
            public void execute(Runnable task) {
                task.run();
            }
        };
        AsyncCalls c = new AsyncCalls(host, inline);
        c.setMethods(Collections.singletonMap("_slow", AsyncMethod.of("_slow", slow)));
        c.startPage("page1");
        slow.release("a");
        assertEquals("", c.call("page1", 1, "_slow", "work", "[\"a\"]"));
        host.advance(0);
        assertEquals(Collections.singletonList(settled("page1", 1, true, "\"a\"")), host.scripts);
        assertTrue("no timeout is left behind", host.tasks.isEmpty());
    }

    @Test
    public void aReloadWhileACallIsBeingReadRefusesIt() throws Exception {
        // Looking the bridge up is the last step before the call is started.
        Map<String, Map<String, AsyncMethod>> methods =
                new java.util.HashMap<String, Map<String, AsyncMethod>>() {
            @Override
            public Map<String, AsyncMethod> get(Object bridge) {
                calls.startPage("page2");
                return super.get(bridge);
            }
        };
        methods.put("_slow", AsyncMethod.of("_slow", slow));
        calls.setMethods(methods);
        calls.startPage("page1");
        assertEquals("This page is no longer current", start(1, "work", "a"));
        finishThreads();
        assertFalse("it never runs", slow.started.containsKey("a"));
        assertTrue(host.tasks.isEmpty());
    }

    /** After a renderer crash the view disposes its bridge and builds another. */
    @Test
    public void aRebuiltWebViewGetsOnlyItsOwnResults() throws Exception {
        calls.startPage("page1");
        start(1, "stubborn", "late");
        slow.awaitStarted("late");
        calls.dispose();

        FakeHost newHost = new FakeHost();
        AsyncCalls rebuilt = calls(newHost);
        rebuilt.startPage("page2");
        rebuilt.call("page2", 1, "_slow", "work", "[\"new\"]");
        slow.release("late");
        slow.release("new");
        finishThreads();
        host.advance(5000);
        newHost.advance(5000);
        assertEquals(Collections.emptyList(), host.scripts);
        assertEquals(Collections.singletonList(settled("page2", 1, true, "\"new\"")),
                newHost.scripts);
    }

    @Test
    public void theRestOfThePoolSurvivesAnInterrupt() throws Exception {
        // Every thread has an interrupted call behind it, then runs another.
        calls.startPage("page1");
        for (int i = 1; i <= AsyncCalls.THREADS; i++) {
            start(i, "stubborn", "s" + i);
            slow.awaitStarted("s" + i);
        }
        calls.startPage("page2");
        for (int i = 1; i <= AsyncCalls.THREADS; i++) slow.release("s" + i);
        for (int i = 1; i <= AsyncCalls.THREADS; i++) {
            calls.call("page2", i, "_slow", "work", "[\"next\"]");
        }
        slow.awaitStarted("next");
        slow.release("next");
        host.awaitPosted(AsyncCalls.THREADS);
        host.advance(0);
        for (String script : host.scripts) assertTrue(script, script.contains(", true, \"next\")"));
        assertEquals(AsyncCalls.THREADS, host.scripts.size());
    }

    @Test
    public void aBridgeAddedLaterIsCallableFromTheNextPage() {
        calls.startPage("page1");
        calls.setMethods(Collections.singletonMap("_late", AsyncMethod.of("_late", slow)));
        assertEquals("_late.work is not an async method",
                calls.call("page1", 1, "_late", "work", "[\"a\"]"));
        assertTrue(calls.startPage("page2").contains("_late"));
        assertEquals("", calls.call("page2", 1, "_late", "work", "[\"a\"]"));
    }

    @Test
    public void whatThePageGetsWrongIsRefusedAtOnce() {
        assertEquals("This page is no longer current", start(1, "work", "a"));
        calls.startPage("page1");
        assertEquals("_slow.release is not an async method", start(1, "release", "a"));
        assertEquals("_nope.work is not an async method",
                calls.call("page1", 1, "_nope", "work", "[\"a\"]"));
        assertEquals("_slow.work takes 1 argument(s), got 0",
                calls.call("page1", 1, "_slow", "work", "[]"));
        assertTrue(host.tasks.isEmpty());
    }
}
