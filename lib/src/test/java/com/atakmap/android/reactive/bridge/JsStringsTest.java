package com.atakmap.android.reactive.bridge;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class JsStringsTest {

    @Test
    public void plainNameIsDoubleQuoted() {
        assertEquals("\"exampleBridgePing\"", JsStrings.quote("exampleBridgePing"));
    }

    @Test
    public void quotesAndBackslashesAreEscaped() {
        assertEquals("\"it\\'s \\\"x\\\" \\\\\"", JsStrings.quote("it's \"x\" \\"));
    }

    @Test
    public void injectionAttemptStaysInsideTheLiteral() {
        String name = "x', 0); window._atak.sendCot('<evil/>'); ('";
        // Every quote in the name is escaped, so it cannot close the literal.
        assertEquals("\"x\\', 0); window._atak.sendCot(\\'<evil/>\\'); (\\'\"", JsStrings.quote(name));
    }

    @Test
    public void lineTerminatorsAndControlCharactersAreEscaped() {
        assertEquals("\"a\\nb\\rc\\td\"", JsStrings.quote("a\nb\rc\td"));
        assertEquals("\"\\u0000\\u001f\\u007f\"", JsStrings.quote("\u0000\u001f\u007f"));
        assertEquals("\"\\u2028\\u2029\"", JsStrings.quote("  "));
    }

    @Test
    public void nonAsciiIsKept() {
        assertEquals("\"été 🚀\"", JsStrings.quote("été 🚀"));
    }

    @Test
    public void nullIsQuotedAsTheStringNull() {
        assertEquals("\"null\"", JsStrings.quote(null));
    }
}
