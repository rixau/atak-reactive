package dev.atakreactive.example;

import android.webkit.JavascriptInterface;

import com.atakmap.android.reactive.AsyncBridgeMethod;
import com.atakmap.android.reactive.JsEventTarget;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * A minimal custom bridge, registered as {@code window._example}. The Test page
 * uses it to check that a custom bridge keeps its explicit name (including in
 * the minified release build), that calls reach it, and that events it sends
 * through {@link JsEventTarget#emitToJs} arrive in JS.
 *
 * It holds the view, not a BridgeEventEmitter: the emitter is replaced when the
 * WebView is rebuilt, the view is not.
 */
public class ExampleBridge {

    public static final String PING_EVENT = "exampleBridgePing";

    private final JsEventTarget view;
    private final OtherSite otherSite = new OtherSite();

    public ExampleBridge(JsEventTarget view) {
        this.view = view;
    }

    @JavascriptInterface
    public String echo(String value) {
        return value;
    }

    /** Emits {@link #PING_EVENT} with {@code {"token": token}}. */
    @JavascriptInterface
    public void ping(String token) {
        pingAs(PING_EVENT, token);
    }

    /**
     * Emits {@code eventName} with {@code {"token": token}}. The Test page uses a
     * name with quotes in it to check that the name cannot break the script.
     */
    @JavascriptInterface
    public void pingAs(String eventName, String token) {
        try {
            view.emitToJs(eventName, new JSONObject().put("token", token).toString());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    // For the async method checks (web/src/pages/asyncBridge.ts).

    @AsyncBridgeMethod
    public String join(String text, int whole, double part, Boolean flag) {
        return text + "|" + whole + "|" + part + "|" + flag;
    }

    @AsyncBridgeMethod
    public void fail(String message) {
        throw new IllegalStateException(message);
    }

    @AsyncBridgeMethod(timeoutMillis = 300)
    public void tooSlow() throws InterruptedException {
        Thread.sleep(10_000);
    }

    /** Starts {@link OtherSite} for the navigation lock tests and returns its port. */
    @JavascriptInterface
    public int startOtherSite() {
        return otherSite.start();
    }

    @JavascriptInterface
    public String otherSiteHits() {
        return otherSite.hits();
    }

    @JavascriptInterface
    public void stopOtherSite() {
        otherSite.stop();
    }
}
