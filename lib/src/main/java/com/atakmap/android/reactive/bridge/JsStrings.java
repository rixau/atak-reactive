package com.atakmap.android.reactive.bridge;

/**
 * Builds JS string literals for scripts passed to evaluateJavascript. No
 * Android dependencies, so it can be unit tested on the JVM.
 */
final class JsStrings {

    private JsStrings() {}

    /**
     * {@code value} as a double-quoted JS string literal that evaluates back to
     * exactly {@code value}, whatever it contains: quotes, backslashes, control
     * characters and U+2028/U+2029 are escaped, so the text cannot end the
     * literal early and run as script. null is quoted as {@code "null"}.
     */
    static String quote(String value) {
        String s = String.valueOf(value);
        StringBuilder out = new StringBuilder(s.length() + 2);
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\'': out.append("\\'"); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (c < 0x20 || c == 0x7f || c == ' ' || c == ' ') {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        out.append('"');
        return out.toString();
    }
}
