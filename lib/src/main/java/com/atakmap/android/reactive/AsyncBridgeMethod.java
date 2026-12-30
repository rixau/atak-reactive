package com.atakmap.android.reactive;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a custom bridge method that may take a while, such as a network request or
 * a large file read. The page's call returns a promise at once and the method runs
 * on a background thread, so the page keeps rendering and taking input:
 * <pre>
 *   &#64;AsyncBridgeMethod(timeoutMillis = 60_000)
 *   public String load(String id) throws IOException { return slowRequest(id); }
 * </pre>
 * <pre>
 *   const data = JSON.parse(await window._store.load(id));
 * </pre>
 *
 * Use it instead of {@code @JavascriptInterface}, not with it. The method must be
 * public, not static, and the only marked method of its name. It takes
 * {@code String}, {@code boolean}, the numeric primitives and their boxes, and
 * returns those, {@code char} or {@code void}; pass anything else as JSON. Return a
 * {@code long} that can exceed 2^53 as a String: JavaScript would round it. The mark
 * is not inherited: an override needs its own, and one on an interface method does
 * nothing. addBridge refuses a bridge that breaks these rules.
 *
 * If the method throws, the promise rejects with an Error whose message is the
 * exception's {@code toString()}.
 *
 * A plugin's async methods share 4 threads, so calls can run at the same time, and
 * four that are stuck hold up the rest. A timeout interrupts the thread, which does
 * not stop a blocking socket read: give network calls their own timeouts.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface AsyncBridgeMethod {

    /**
     * How long the call may take, counted from when the page makes it, before the
     * promise rejects and the thread is interrupted. From 1 to 600,000 (10 minutes).
     */
    long timeoutMillis() default 30_000;
}
