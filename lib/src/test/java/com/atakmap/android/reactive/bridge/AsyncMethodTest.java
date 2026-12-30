package com.atakmap.android.reactive.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.webkit.JavascriptInterface;

import com.atakmap.android.reactive.AsyncBridgeMethod;

import java.util.Collections;
import java.util.Map;

import org.junit.Test;

public class AsyncMethodTest {

    // --- Which methods count ---

    static class Base {
        @AsyncBridgeMethod(timeoutMillis = 60_000)
        public String inherited() { return "base"; }

        @AsyncBridgeMethod
        public String unmarkedOverride() { return "base"; }
    }

    interface Contract {
        @AsyncBridgeMethod
        String markedOnTheInterface();
    }

    static class Good extends Base implements Contract {
        @AsyncBridgeMethod
        public String load(String id) { return id; }

        @JavascriptInterface
        public String now() { return "now"; }

        /** Not marked, so not reachable, so not an overload. */
        public String load(String id, int times) { return id; }

        @Override
        public String unmarkedOverride() { return "sub"; }

        @Override
        public String markedOnTheInterface() { return ""; }
    }

    /** The compiler adds a second, synthetic get() that returns Object. */
    static class Generic implements java.util.concurrent.Callable<String> {
        @Override
        @AsyncBridgeMethod
        public String call() { return "one"; }
    }

    @Test
    public void onlyMethodsThatCarryTheMarkAreAsync() {
        Map<String, AsyncMethod> found = AsyncMethod.of("_store", new Good());
        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList("load", "inherited")),
                found.keySet());
        assertEquals("_store.load", found.get("load").label);
        assertEquals(30_000, found.get("load").timeoutMillis);
        assertEquals(60_000, found.get("inherited").timeoutMillis);
    }

    @Test
    public void aMethodTheCompilerCopiedIsNotAnOverload() {
        assertEquals(Collections.singleton("call"),
                AsyncMethod.of("_x", new Generic()).keySet());
    }

    // --- Refusals ---

    static class Both {
        @AsyncBridgeMethod @JavascriptInterface public void go() {}
    }

    static class SharedName {
        @AsyncBridgeMethod public void go() {}
        @JavascriptInterface public void go(String s) {}
    }

    static class Overloaded {
        @AsyncBridgeMethod public void go() {}
        @AsyncBridgeMethod public void go(String s) {}
    }

    static class Static {
        @AsyncBridgeMethod public static void go() {}
    }

    static class PackagePrivate {
        @AsyncBridgeMethod void go() {}
    }

    static class Private {
        @AsyncBridgeMethod private void go() {}
    }

    static class Proto {
        @AsyncBridgeMethod public void __proto__() {}
    }

    static class Then {
        @AsyncBridgeMethod public void then() {}
    }

    static class NoTimeout {
        @AsyncBridgeMethod(timeoutMillis = 0) public void go() {}
    }

    static class LongTimeout {
        @AsyncBridgeMethod(timeoutMillis = 600_001) public void go() {}
    }

    static class LongestTimeout {
        @AsyncBridgeMethod(timeoutMillis = 600_000) public void go() {}
    }

    static class TakesObject {
        @AsyncBridgeMethod public void go(Object o) {}
    }

    static class TakesArray {
        @AsyncBridgeMethod public void go(String[] o) {}
    }

    static class TakesChar {
        @AsyncBridgeMethod public void go(char c) {}
    }

    static class ReturnsObject {
        @AsyncBridgeMethod public Map<String, String> go() { return null; }
    }

    private static void assertRefused(Object bridge, String reason) {
        String message = assertThrows(IllegalArgumentException.class,
                () -> AsyncMethod.of("_x", bridge)).getMessage();
        assertTrue(message, message.contains(reason));
        assertTrue(message, message.contains("_x.")
                && message.contains(bridge.getClass().getName()));
    }

    @Test
    public void unusableMethodsAreRefusedWithTheReason() {
        assertRefused(new Both(), "@JavascriptInterface");
        assertRefused(new SharedName(), "@JavascriptInterface");
        assertRefused(new Overloaded(), "overloaded");
        assertRefused(new Static(), "static");
        assertRefused(new PackagePrivate(), "public");
        assertRefused(new Private(), "public");
        assertRefused(new Proto(), "a meaning of its own");
        assertRefused(new Then(), "a meaning of its own");
        assertRefused(new NoTimeout(), "timeoutMillis 0");
        assertRefused(new LongTimeout(), "timeoutMillis 600001");
        assertRefused(new TakesObject(), "takes a java.lang.Object");
        assertRefused(new TakesArray(), "takes a ");
        assertRefused(new TakesChar(), "takes a char");
        assertRefused(new ReturnsObject(), "returns a java.util.Map");
        assertEquals(1, AsyncMethod.of("_x", new LongestTimeout()).size());
    }

    // --- Arguments ---

    static class Args {
        @AsyncBridgeMethod public void primitives(boolean z, byte b, short s, int i, long l,
                float f, double d) {}
        @AsyncBridgeMethod public void boxes(String t, Boolean z, Byte b, Short s, Integer i,
                Long l, Float f, Double d) {}
        @AsyncBridgeMethod public void text(String t) {}
        @AsyncBridgeMethod public void whole(int i) {}
        @AsyncBridgeMethod public void small(byte b) {}
        @AsyncBridgeMethod public void big(long l) {}
        @AsyncBridgeMethod public void single(float f) {}
        @AsyncBridgeMethod public void real(double d) {}
        @AsyncBridgeMethod public void flag(boolean z) {}
        @AsyncBridgeMethod public void none() {}
    }

    private static Object[] args(String method, String json) {
        return AsyncMethod.of("_x", new Args()).get(method).arguments(json);
    }

    @Test
    public void everyArgumentTypeIsConverted() {
        assertArrayEquals(new Object[] {true, (byte) 1, (short) 2, 3, 4L, 5.5f, 6.5},
                args("primitives", "[true,1,2,3,4,5.5,6.5]"));
        assertArrayEquals(new Object[] {"é\"", false, (byte) 1, (short) 2, 3, 4L, 5f, 6.0},
                args("boxes", "[\"é\\\"\",false,1,2,3,4,5,6]"));
        assertArrayEquals(new Object[8], args("boxes", "[null,null,null,null,null,null,null,null]"));
        assertArrayEquals(new Object[0], args("none", "[]"));
    }

    @Test
    public void fractionsAreCutOffForIntegers() {
        assertArrayEquals(new Object[] {3}, args("whole", "[3.9]"));
        assertArrayEquals(new Object[] {-3}, args("whole", "[-3.9]"));
        assertArrayEquals(new Object[] {9007199254740993L}, args("big", "[9007199254740993]"));
    }

    @Test
    public void argumentsThatDoNotFitAreRefused() {
        String[][] bad = {
                {"text", "[]"}, {"text", "[\"a\",\"b\"]"}, {"none", "[null]"},
                {"text", "[{}]"}, {"text", "[[]]"}, {"text", "[1]"},
                {"whole", "[null]"}, {"whole", "[\"1\"]"}, {"whole", "[true]"}, {"whole", "[{}]"},
                {"whole", "[2147483648]"}, {"small", "[128]"}, {"big", "[1e19]"},
                {"single", "[1e300]"}, {"single", "[-1e300]"}, {"real", "[1e999]"},
                {"flag", "[null]"}, {"flag", "[1]"}, {"text", "nonsense"},
        };
        for (String[] c : bad) {
            String message = assertThrows(c[0] + c[1], IllegalArgumentException.class,
                    () -> args(c[0], c[1])).getMessage();
            assertTrue(message, message.startsWith("_x." + c[0]));
        }
    }

    /** Android's parser reads these from a page that skips the SDK; the one here does not. */
    @Test
    public void nonFiniteNumbersFitNothing() {
        for (Class<?> type : new Class<?>[] {int.class, Long.class, float.class, double.class}) {
            assertNull(AsyncMethod.convert(Double.NaN, type));
            assertNull(AsyncMethod.convert(Double.NEGATIVE_INFINITY, type));
        }
    }

    // --- Results ---

    static class Results {
        @AsyncBridgeMethod public void nothing() {}
        @AsyncBridgeMethod public String text() { return "a\"'\\\n\u2028\u2029</script>"; }
        @AsyncBridgeMethod public String noText() { return null; }
        @AsyncBridgeMethod public char letter() { return '"'; }
        @AsyncBridgeMethod public Character boxedLetter() { return 'b'; }
        @AsyncBridgeMethod public boolean flag() { return true; }
        @AsyncBridgeMethod public byte b() { return 1; }
        @AsyncBridgeMethod public short s() { return 2; }
        @AsyncBridgeMethod public int i() { return -3; }
        @AsyncBridgeMethod public long l() { return 4; }
        @AsyncBridgeMethod public float f() { return 0.1f; }
        @AsyncBridgeMethod public double d() { return 1e300; }
        @AsyncBridgeMethod public double nan() { return Double.NaN; }
        @AsyncBridgeMethod public double infinite() { return Double.NEGATIVE_INFINITY; }
        @AsyncBridgeMethod public Integer noNumber() { return null; }
        @AsyncBridgeMethod public String fails() throws java.io.IOException {
            throw new java.io.IOException("no route");
        }
    }

    @Test
    public void everyResultTypeIsAJsLiteral() throws Throwable {
        String[][] expected = {
                {"nothing", "undefined"}, {"noText", "null"}, {"noNumber", "null"},
                {"text", "\"a\\\"\\'\\\\\\n\\u2028\\u2029</script>\""},
                {"letter", "\"\\\"\""}, {"boxedLetter", "\"b\""}, {"flag", "true"},
                {"b", "1"}, {"s", "2"}, {"i", "-3"}, {"l", "4"}, {"f", "0.1"}, {"d", "1.0E300"},
                {"nan", "NaN"}, {"infinite", "-Infinity"},
        };
        Map<String, AsyncMethod> methods = AsyncMethod.of("_x", new Results());
        for (String[] c : expected) {
            assertEquals(c[0], c[1], methods.get(c[0]).invoke(new Object[0]));
        }
    }

    @Test
    public void theMethodsOwnExceptionIsThrown() {
        Throwable t = assertThrows(java.io.IOException.class,
                () -> AsyncMethod.of("_x", new Results()).get("fails").invoke(new Object[0]));
        assertEquals("java.io.IOException: no route", t.toString());
    }
}
