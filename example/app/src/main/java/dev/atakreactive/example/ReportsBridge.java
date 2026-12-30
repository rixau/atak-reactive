package dev.atakreactive.example;

import com.atakmap.android.reactive.AsyncBridgeMethod;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * A custom bridge with a slow method, registered as {@code window._reports} in both
 * views. The page's side is web/src/bridges/reports.ts.
 */
public class ReportsBridge {

    /** Stands in for a slow request. Runs in the background; the page gets a promise. */
    @AsyncBridgeMethod(timeoutMillis = 15_000)
    public String load(String id, int seconds) throws InterruptedException, JSONException {
        Thread.sleep(seconds * 1000L);
        return new JSONObject().put("id", id).put("seconds", seconds).toString();
    }
}
