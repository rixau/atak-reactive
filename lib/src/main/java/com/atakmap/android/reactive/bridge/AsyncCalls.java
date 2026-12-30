package com.atakmap.android.reactive.bridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The page's calls to {@link com.atakmap.android.reactive.AsyncBridgeMethod}s: runs
 * them on the plugin's threads and settles each promise once, with the result, the
 * exception or a timeout. One per WebView, owned by {@link AtakBridge}.
 *
 * The SDK starts each page load with a new token. That cancels the calls of the page
 * before it, and a result that was already on its way is dropped here or, if the page
 * changes at the last moment, by the token check in the SDK.
 *
 * Calls arrive on the JavaBridge thread, finish on the plugin's threads and are timed
 * and delivered on the main thread. Free of Android types so it can be unit tested on
 * the JVM.
 */
final class AsyncCalls {

    static final int THREADS = 4;
    static final int QUEUE = 256;
    static final int MAX_PENDING = 64;

    /** The Android side. All but {@link #evaluate} may be called from any thread. */
    interface Host {
        /** Run on the main thread, whether or not the WebView is attached. */
        void post(Runnable task, long delayMs);

        void cancel(Runnable task);

        /** Main thread. */
        void evaluate(String script);

        void warn(String message);
    }

    /** One pool per plugin: each plugin loads its own copy of this class. */
    private static final ThreadPoolExecutor POOL = newPool();

    private final Host host;
    private final ThreadPoolExecutor pool;
    /** JS name to its async methods. A copy that is replaced, never changed. */
    private volatile Map<String, Map<String, AsyncMethod>> methods = Collections.emptyMap();
    /** Replaced with this locked. Null before the first page, and after dispose(). */
    private volatile Page page;
    private boolean disposed = false;

    AsyncCalls(Host host) {
        this(host, POOL);
    }

    AsyncCalls(Host host, ThreadPoolExecutor pool) {
        this.host = host;
        this.pool = pool;
    }

    static ThreadPoolExecutor newPool() {
        AtomicInteger count = new AtomicInteger();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(THREADS, THREADS, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(QUEUE), task -> {
                    Thread t = new Thread(task, "atak-reactive-async-" + count.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /** Used from the next page on, as a bridge added now is not visible to this one. */
    void setMethods(Map<String, Map<String, AsyncMethod>> methods) {
        this.methods = methods;
    }

    /** @return JSON: the names of the async methods, by the bridge's JS name */
    synchronized String startPage(String token) {
        cancelAll();
        if (disposed) return "{}";
        page = new Page(token, methods);
        JSONObject names = new JSONObject();
        try {
            for (Map.Entry<String, Map<String, AsyncMethod>> bridge : page.methods.entrySet()) {
                names.put(bridge.getKey(), new JSONArray(bridge.getValue().keySet()));
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return names.toString();
    }

    /** @return "" if the call was started, else why not */
    String call(String token, int id, String bridge, String name, String argsJson) {
        Page p = page;
        if (p == null || !p.token.equals(token)) return "This page is no longer current";
        Map<String, AsyncMethod> named = p.methods.get(bridge);
        AsyncMethod method = named == null ? null : named.get(name);
        if (method == null) return bridge + "." + name + " is not an async method";
        Object[] args;
        try {
            args = method.arguments(argsJson);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }

        synchronized (this) {
            if (page != p) return "This page is no longer current";
            if (p.pending.size() >= MAX_PENDING) {
                return method.label + ": " + MAX_PENDING + " async calls are already pending";
            }
            Call call = new Call(p, id, method, args);
            // Before it starts: a call that is not pending yet can't settle.
            p.pending.put(id, call);
            host.post(call.timeout, method.timeoutMillis);
            try {
                pool.execute(call.task);
            } catch (RejectedExecutionException e) {
                p.pending.remove(id);
                host.cancel(call.timeout);
                return method.label + ": too many async calls are waiting for a thread";
            }
            return "";
        }
    }

    synchronized void dispose() {
        disposed = true;
        cancelAll();
    }

    private synchronized void cancelAll() {
        if (page == null) return;
        for (Call call : new ArrayList<>(page.pending.values())) call.stop();
        page = null;
    }

    private static final class Page {
        final String token;
        final Map<String, Map<String, AsyncMethod>> methods;
        /** By the page's call ID. Guarded by the AsyncCalls. */
        final Map<Integer, Call> pending = new HashMap<>();

        Page(String token, Map<String, Map<String, AsyncMethod>> methods) {
            this.token = token;
            this.methods = methods;
        }
    }

    private final class Call {
        private final Page from;
        private final int id;
        private final AsyncMethod method;
        private final Object[] args;
        /** A FutureTask so that a late interrupt can't reach the thread's next call. */
        final FutureTask<Void> task = new FutureTask<>(this::run, null);
        final Runnable timeout = this::timeOut;

        Call(Page from, int id, AsyncMethod method, Object[] args) {
            this.from = from;
            this.id = id;
            this.method = method;
            this.args = args;
        }

        private void run() {
            try {
                settle(true, method.invoke(args));
            } catch (Throwable t) {
                if (settle(false, JsStrings.quote(describe(t)))) {
                    // Not its message, which can hold arguments.
                    host.warn(method.label + " threw " + t.getClass().getName());
                }
            }
        }

        private void timeOut() {
            String message = method.label + " timed out after " + method.timeoutMillis + " ms";
            if (settle(false, JsStrings.quote(message))) {
                host.warn(message);
                stop();
            }
        }

        /** Interrupts the call, or takes it out of the queue. */
        void stop() {
            host.cancel(timeout);
            task.cancel(true);
            pool.remove(task);
        }

        /** @return false if the call has already settled, or its page has gone */
        private boolean settle(boolean ok, String literal) {
            // Built while the call is still pending: if a huge result runs out of memory
            // here, run() can still reject the promise.
            String script = "window.__atakAsync && window.__atakAsync.settle("
                    + JsStrings.quote(from.token) + ", " + id + ", " + ok + ", " + literal + ")";
            synchronized (AsyncCalls.this) {
                if (page != from || from.pending.get(id) != this) return false;
                from.pending.remove(id);
            }
            host.cancel(timeout);
            host.post(() -> {
                if (page == from) host.evaluate(script);
            }, 0);
            return true;
        }
    }

    private static String describe(Throwable t) {
        try {
            return t.toString();
        } catch (Throwable broken) {
            return t.getClass().getName();
        }
    }
}
