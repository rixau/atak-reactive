package com.atakmap.android.reactive;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.webkit.ConsoleMessage;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import androidx.annotation.RequiresApi;
import androidx.webkit.WebViewAssetLoader;

import com.atakmap.android.maps.MapView;
import com.atakmap.android.reactive.bridge.AtakBridge;
import com.atakmap.android.reactive.bridge.BridgeEventEmitter;
import com.atakmap.android.reactive.bridge.PreferenceValues;
import com.atakmap.coremap.log.Log;

import android.content.SharedPreferences;
import com.atakmap.android.preference.AtakPreferences;

/**
 * A standalone WebView wrapper with the full atak-reactive bridge, designed
 * to be embedded as a child view in any native layout.
 *
 * Same bridge, same SDK, same hooks as ReactiveDropDown — different container.
 * Use this when you want to replace one tab or section of an existing native
 * dropdown with React, rather than taking over the entire panel.
 *
 * Usage:
 * <pre>
 *   // Inside your existing DropDownReceiver layout
 *   ReactiveWebView reactTab = new ReactiveWebView(mapView, pluginContext, "web/index.html");
 *   myTabContainer.addView(reactTab);
 * </pre>
 */
public class ReactiveWebView extends FrameLayout implements JsEventTarget {

    private static final String TAG = "ReactiveWebView";

    private static final String ASSET_BASE = "https://appassets.androidplatform.net/assets/";

    /** The page background until the host sets its own. See setPageBackgroundColor(). */
    public static final int DEFAULT_PAGE_BACKGROUND = 0xFF1a1a2e;

    private final MapView mapView;
    private final String assetPath;
    private final String prodUrl;
    private final String devUrl;
    private final String devHost;
    private final int devPort;
    private final boolean devMode;

    private WebView webView;
    private WebViewAssetLoader assetLoader;
    private AtakBridge bridge;
    /** Volatile so {@link #emitToJs} can read it from any thread. */
    private volatile BridgeEventEmitter eventEmitter;

    /** Custom bridges, re-registered on every WebView this view builds. */
    private final BridgeRegistry customBridges = new BridgeRegistry();
    private SharedPreferences.OnSharedPreferenceChangeListener prefListener;
    /** Volatile so {@link #emitToJs} can read it from any thread. */
    private volatile boolean destroyed = false;
    private boolean loaded = false;
    /**
     * Set once the app URL has been loaded into the current WebView (not just
     * the dev loading or error page). A bridge added after that is only visible
     * to JS from the next page load. UI thread.
     */
    private boolean appPageLoaded = false;
    /**
     * Set when onResume() is called before the deferred WebView initialization has
     * run. Without this, an early onResume() silently no-ops forever and the view
     * stays on about:blank — see the mapView.post(...) block in the constructor.
     */
    private boolean pendingResume = false;
    /** The host's action for a back press the page turned out not to use. UI thread. */
    private Runnable backPressUnusedAction;
    /**
     * The host's last onResume()/onPause() intent, replayed after ATAK detaches and
     * re-attaches this view behind the host's back. See onAttachedToWindow().
     */
    private boolean hostResumed = false;
    /** False until the first onAttachedToWindow(), so the first attach is not a re-attach. */
    private boolean everAttached = false;
    /**
     * Set when the app URL is loaded; once that load commits, history is
     * cleared, so back from the app's first page never lands on about:blank or the
     * dev loading screen. UI thread only.
     */
    private boolean clearHistoryOnLoad = false;

    /**
     * Create a reactive web view.
     *
     * @param mapView       the ATAK MapView
     * @param pluginContext  the plugin's context (for theme/resources)
     * @param assetPath     path to the HTML file relative to assets/ (e.g. "web/index.html")
     */
    public ReactiveWebView(MapView mapView, Context pluginContext, String assetPath) {
        this(mapView, pluginContext, assetPath, isDebugBuild(pluginContext));
    }

    public ReactiveWebView(MapView mapView, Context pluginContext,
            String assetPath, boolean devMode) {
        super(pluginContext);
        this.mapView = mapView;
        this.assetPath = assetPath;
        this.prodUrl = ASSET_BASE + assetPath;
        this.devMode = devMode;
        this.devHost = resolveDevHost(pluginContext);
        this.devPort = resolveDevPort(pluginContext);
        this.devUrl = "http://" + devHost + ":" + devPort;

        // Painted from the first frame, before the WebView exists, so the view
        // never shows white. The WebView itself is transparent; see createWebView().
        setBackgroundColor(DEFAULT_PAGE_BACKGROUND);

        mapView.post(this::createWebView);
    }

    /**
     * Build the WebView and everything hanging off it. Runs once from the
     * constructor and again after a renderer death, which leaves the old view
     * unusable.
     */
    private void createWebView() {
        if (destroyed) return;

        Context appContext = mapView.getContext();

        webView = new WebView(appContext);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/",
                        new WebViewAssetLoader.AssetsPathHandler(getContext()))
                .build();

        // Transparent, so this view's own background (the page background) shows
        // through until the page paints. That is what keeps the white flash away:
        // a WebView paints white by default from the moment it is attached. Set on
        // every build, so a rebuild after onRendererGone() comes back the same.
        webView.setBackgroundColor(Color.TRANSPARENT);

        configureSettings();

        appPageLoaded = false;
        eventEmitter = new BridgeEventEmitter(webView);
        bridge = new AtakBridge(mapView, eventEmitter);
        bridge.setOnBackPressUnused(this::onBackPressUnused);
        // No setDropDown() — dropdown sizing hooks and closeDropdown() will
        // no-op/return defaults
        webView.addJavascriptInterface(bridge, "_atak");

        // Custom bridges, one per name, in the order they were added. The
        // registry has already refused _atak and duplicates, so none of these
        // replaces another.
        for (java.util.Map.Entry<String, Object> extra : customBridges.entries().entrySet()) {
            webView.addJavascriptInterface(extra.getValue(), extra.getKey());
            Log.d(TAG, "Registered bridge: " + extra.getKey());
        }

        webView.setWebViewClient(new EmbeddedWebViewClient());
        webView.setWebChromeClient(new EmbeddedWebChromeClient());
        webView.loadUrl("about:blank");

        addView(webView);

        // Replay an onResume() that arrived before this runnable executed.
        if (pendingResume) {
            pendingResume = false;
            onResume();
        }
    }

    /**
     * The renderer process behind the WebView is gone. The framework is explicit
     * that the view cannot be used again and must be destroyed, so tear it down
     * and build a fresh one; if this view is on screen, reload straight away.
     *
     * Every WebView on the same renderer is asked; the host process is killed
     * unless all of them report the death handled. ATAK itself holds several
     * WebViews with the default client, so on builds where those still answer
     * false this cannot keep ATAK up by itself — it keeps atak-reactive from
     * being the reason.
     */
    private void onRendererGone(boolean crashed) {
        Log.e(TAG, "WebView renderer " + (crashed ? "crashed" : "was killed by the system")
                + " — rebuilding the WebView");
        if (destroyed) return;

        stopDevRetry();
        WebView dead = webView;
        BridgeEventEmitter oldEmitter = eventEmitter;
        AtakBridge oldBridge = bridge;
        webView = null;
        eventEmitter = null;
        bridge = null;
        loaded = false;
        appPageLoaded = false;
        devErrorShowing = false;

        stopPreferenceListener();
        if (oldEmitter != null) {
            oldEmitter.stopListening();
        }
        if (oldBridge != null) {
            oldBridge.dispose();
        }
        if (dead != null) {
            removeView(dead);
            dead.destroy();
        }

        createWebView();
        if (isShown()) {
            onResume();
        }
    }

    /**
     * Add a custom bridge, reachable from JS as {@code window._<name>}: a bridge
     * added as {@code addBridge("platformSim", ...)} is
     * {@code window._platformSim}.
     *
     * Add bridges before the first {@link #onResume()}. WebView only exposes a
     * bridge to pages loaded after it is added, so one added once the page has
     * loaded shows up on the next page load, not the current one.
     *
     * To send events to JS, have the bridge hold this view and call
     * {@link #emitToJs}; see its notes on why not to keep a BridgeEventEmitter.
     *
     * @param name   letters, digits and underscores, starting with a letter.
     *               Must not be {@code "atak"}, which is the built-in bridge, or
     *               a name already used by another bridge on this view.
     * @param bridge object with @JavascriptInterface methods
     * @return this, for chaining
     * @throws IllegalArgumentException if the name is invalid, reserved or
     *         already taken, or the bridge is null
     */
    public ReactiveWebView addBridge(String name, Object bridge) {
        register(name, bridge);
        return this;
    }

    /**
     * Set the colour shown behind the page: from the moment the view is created,
     * through the blank and loading phases, until the page's own CSS paints, and
     * behind any part of the page that is transparent. Match it to the page's root
     * background so the panel does not flash a different colour on load. Defaults to
     * {@link #DEFAULT_PAGE_BACKGROUND}.
     *
     * Call on the UI thread, right after construction or at any time later; the
     * order relative to the deferred WebView creation does not matter.
     *
     * @param color an ARGB colour, e.g. {@code 0xFF000000}
     * @return this, for chaining
     */
    public ReactiveWebView setPageBackgroundColor(int color) {
        setBackgroundColor(color);
        return this;
    }

    /**
     * Like {@link #setPageBackgroundColor(int)}, for a background a single colour
     * cannot express, such as a gradient matching the page's CSS. Pass null for no
     * background, so whatever is behind this view shows through.
     *
     * @param background the drawable to show behind the page, or null
     * @return this, for chaining
     */
    public ReactiveWebView setPageBackground(Drawable background) {
        setBackground(background);
        return this;
    }

    /**
     * Add a custom bridge named after its class: {@code window._className}, the
     * simple name with its first letter lower-cased.
     *
     * @deprecated The derived name ignores the package, so two classes with the
     *             same simple name collide, and it is NOT stable under
     *             minification: in a release build the class is renamed and so
     *             is the JS global. Use {@link #addBridge(String, Object)}.
     * @param bridge object with @JavascriptInterface methods
     * @return this, for chaining
     * @throws IllegalArgumentException if the derived name is reserved or
     *         already taken
     */
    @Deprecated
    public ReactiveWebView addBridge(Object bridge) {
        Log.w(TAG, "Bridge " + (bridge == null ? null : bridge.getClass().getName())
                + " registered under the name derived from its class, "
                + BridgeRegistry.jsName(BridgeRegistry.derivedName(bridge)) + ". That name "
                + "ignores the package and changes when a release build renames the class; "
                + "use addBridge(String, Object) instead.");
        injectBridge(customBridges.addDerived(bridge), bridge);
        return this;
    }

    private void register(String name, Object bridge) {
        injectBridge(customBridges.add(name, bridge), bridge);
    }

    private void injectBridge(String jsName, Object bridge) {
        // Once the WebView exists, register straight away. It is only seen by
        // pages loaded from now on.
        if (webView != null && !destroyed) {
            webView.addJavascriptInterface(bridge, jsName);
            Log.d(TAG, "Registered bridge: " + jsName);
            if (appPageLoaded) {
                Log.w(TAG, "Bridge " + jsName + " was added after the page loaded; JS will "
                        + "only see it from the next page load. Add bridges before the "
                        + "first onResume().");
            }
        }
    }

    /**
     * {@inheritDoc}
     *
     * Custom bridges should hold this view (as a {@link JsEventTarget}) and call
     * this rather than keep a BridgeEventEmitter: the emitter is replaced when
     * the WebView is rebuilt after a renderer death, and one kept from before
     * sends into the destroyed WebView, where events silently vanish. While
     * there is no WebView (mid rebuild, or after destroy) the event is dropped.
     */
    @Override
    public void emitToJs(String eventName, String jsonPayload) {
        BridgeEventEmitter emitter = eventEmitter;
        if (emitter == null || destroyed) {
            Log.d(TAG, "emitToJs(" + eventName + ") dropped: no WebView");
            return;
        }
        emitter.emit(eventName, jsonPayload);
    }

    /**
     * Load the web content and start the bridge. Call when the view becomes
     * visible (e.g. when the tab is selected or the dropdown opens).
     */
    public void onResume() {
        hostResumed = true;
        if (destroyed) return;

        // WebView creation is deferred to mapView.post(...) in the constructor, so a
        // caller that resumes immediately after construction arrives before it exists.
        // Remember the request and replay it once initialization completes.
        if (webView == null) {
            pendingResume = true;
            return;
        }

        if (!loaded) {
            loaded = true;
            loadContent();
        } else if (devErrorShowing) {
            // onPause() stopped the poller and the error screen is still up.
            startDevRetry();
        }

        if (webView != null) {
            webView.onResume();
        }

        if (eventEmitter != null) {
            eventEmitter.startListening();
            startPreferenceListener();
        }
    }

    /**
     * Pause the web view. Call when the view is hidden (e.g. tab switched away).
     */
    public void onPause() {
        hostResumed = false;
        pauseWebView();
    }

    /**
     * Stop the WebView without recording it as the host's wish, so a pause forced by
     * a detach does not suppress the resume when the view comes back.
     */
    private void pauseWebView() {
        stopDevRetry();
        // Cancel a resume that is still queued behind createWebView(). Leaving it set
        // would let the deferred init replay it, reviving a view the host had already
        // paused — and setting hostResumed with it, so every later re-attach would
        // resume it too.
        pendingResume = false;
        if (destroyed) return;

        if (webView != null) {
            webView.onPause();
        }
    }

    /**
     * Destroy the web view and clean up all bridge resources.
     * Safe to call multiple times (subsequent calls are no-ops).
     */
    public void destroy() {
        stopDevRetry();
        if (destroyed) return;
        destroyed = true;

        stopPreferenceListener();

        BridgeEventEmitter emitter = eventEmitter;
        // Null it so emitToJs() from another thread drops events rather than
        // posting into the destroyed WebView.
        eventEmitter = null;
        if (emitter != null) {
            emitter.stopListening();
        }
        if (bridge != null) {
            bridge.dispose();
        }
        if (webView != null) {
            removeView(webView);
            webView.destroy();
        }
    }

    /**
     * Offer a back press to the page: a mounted useBackHandler first, then router
     * history. Call from the host receiver's own onBackButtonPressed(), on the UI
     * thread. Returns false while the view is not on screen (e.g. a React tab that
     * is not selected), so a hidden page never swallows the press:
     * <pre>
     *   protected boolean onBackButtonPressed() {
     *       return reactTab.handleBack();
     *   }
     * </pre>
     *
     * A press goes to the page's useBackHandler before the page can say whether
     * the handler is still there, so true can turn out to be wrong. Set
     * {@link #setOnBackPressUnused} as well, or such a press is lost.
     *
     * @return true if the press was taken; false when there is nowhere left to go
     *         back to or the page has stopped responding, so the host can go back
     *         itself or let ATAK close the panel
     */
    public boolean handleBack() {
        if (destroyed || !isShown()) return false;
        return BackPress.handle(webView, bridge, eventEmitter);
    }

    /**
     * Set what to do with a back press that {@link #handleBack()} returned true
     * for, but that the page then had no use for and that has no router history to
     * go back in. It happens when back is pressed twice quickly and the first press
     * closes the page's last useBackHandler. Do what happens when handleBack()
     * returns false: usually {@code view.setOnBackPressUnused(this::closeDropDown)}
     * in the host receiver.
     *
     * Runs on the UI thread, at most once per press, and never once the view has
     * been hidden, detached or destroyed since the press.
     *
     * @param action the action, or null for none
     * @return this, for chaining
     */
    public ReactiveWebView setOnBackPressUnused(Runnable action) {
        backPressUnusedAction = action;
        return this;
    }

    private void onBackPressUnused() {
        if (destroyed || webView == null || !isShown()) return;
        if (BackPress.goBack(webView)) return;
        if (backPressUnusedAction != null) {
            backPressUnusedAction.run();
        } else {
            Log.w(TAG, "Back press lost: the page did not use it and the host has not "
                    + "called setOnBackPressUnused()");
        }
    }

    /**
     * Returns the AtakBridge for direct access if needed.
     */
    public AtakBridge getBridge() {
        return bridge;
    }

    /**
     * Returns the BridgeEventEmitter for direct access if needed.
     *
     * The emitter belongs to the current WebView and is replaced when the
     * WebView is rebuilt after a renderer death, and it is null until the
     * WebView is first built and after {@link #destroy()}. Do not hand it to a
     * custom bridge to keep; have the bridge call {@link #emitToJs} on this view
     * instead.
     */
    public BridgeEventEmitter getEmitter() {
        return eventEmitter;
    }

    /**
     * Evaluate JavaScript in the WebView. Must be called from UI thread.
     */
    public void evaluateJavascript(String script) {
        if (webView != null && !destroyed) {
            webView.post(() -> webView.evaluateJavascript(script, null));
        }
    }

    /**
     * ATAK parks a panel by pulling its view out of the window and putting the very
     * same instance back later — DropDownManager's retain stack, which every
     * transient drop-down pushes onto, the loadout list behind the ATAK hamburger
     * included. The host is never told, so it will not call onResume() again;
     * restore whatever it last asked for.
     */
    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!everAttached) {
            everAttached = true;
            return;
        }
        if (hostResumed) {
            onResume();
        }
    }

    /**
     * A back press the page has not answered is dropped once this view is hidden,
     * by the host or along with a parent (a tab switch): the answer must not go
     * back or close anything when the view is shown again.
     */
    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE && bridge != null) {
            bridge.getBackPresses().clear();
        }
    }

    /**
     * Deliberately not destroy(). Tearing the WebView down here left a retained panel
     * blank for the rest of the session: the child view was gone and the `destroyed`
     * flag turned every later onResume() into a no-op, so all that came back was this
     * view's own background colour. Hosts own the teardown and call destroy() from
     * their disposeImpl().
     */
    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        pauseWebView();
        // destroy() used to unhook these on the way out. Keep that half: a parked
        // panel has no business holding map, NavView, radial-menu and preference
        // listeners, or pushing evaluateJavascript into a WebView that is off-window.
        // onAttachedToWindow() replays onResume(), which registers them again — both
        // sides are idempotent, so the round trip is safe to repeat.
        // The bridge's producers (map items, CoT, contacts, chat, intents,
        // navigation) are not stopped here: the emitter watches the WebView's own
        // attach state, drops events while it is off-window, and pauses them via
        // AtakBridge.pause(); on re-attach they resume and the page is sent
        // bridgeResumed to re-sync (#88).
        stopPreferenceListener();
        if (eventEmitter != null) {
            eventEmitter.stopListening();
        }
    }

    // --- Private helpers ---

    private void loadContent() {
        if (devMode) {
            webView.loadUrl(LOADING_HTML);

            new Thread(() -> {
                boolean reachable = isDevServerReachable();
                webView.post(() -> {
                    if (destroyed) return;
                    if (reachable) {
                        Log.d(TAG, "Dev server reachable, loading from " + devUrl);
                        stopDevRetry();
                        devErrorShowing = false;
                        clearHistoryOnLoad = true;
                        appPageLoaded = true;
                        webView.loadUrl(devUrlForAsset());
                    } else {
                        Log.w(TAG, "Dev server not running — run: npx @atak-reactive/cli dev");
                        devErrorShowing = true;
                        webView.loadUrl(devServerErrorHtml());
                        startDevRetry();
                    }
                });
            }).start();
        } else {
            clearHistoryOnLoad = true;
            appPageLoaded = true;
            webView.loadUrl(prodUrl);
        }
    }

    private void configureSettings() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowContentAccess(true);
        settings.setBuiltInZoomControls(false);

        if (devMode) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
            WebView.setWebContentsDebuggingEnabled(true);
        }
    }

    private void startPreferenceListener() {
        // onResume() runs on every tab switch and on every re-attach. Registering a
        // second listener would strand the first: the field is the only handle on it,
        // so overwriting it leaves it subscribed with no way to ever unregister.
        if (prefListener != null) return;
        try {
            AtakPreferences prefs = AtakPreferences.getInstance(
                    mapView.getContext());
            prefListener = (sp, key) -> {
                if (key == null || eventEmitter == null) return;
                // Read the stored value as-is rather than through the String
                // getter: this fires for every ATAK preference, and many of them
                // are booleans and numbers.
                eventEmitter.emit("preferenceChanged",
                        PreferenceValues.changedPayload(key, sp.getAll().get(key)));
            };
            prefs.registerListener(prefListener);
        } catch (Exception e) {
            Log.e(TAG, "Error starting preference listener", e);
        }
    }

    private void stopPreferenceListener() {
        if (prefListener != null) {
            try {
                AtakPreferences prefs = AtakPreferences.getInstance(
                        mapView.getContext());
                prefs.unregisterListener(prefListener);
            } catch (Exception e) {
                Log.e(TAG, "Error stopping preference listener", e);
            }
            prefListener = null;
        }
    }

    private static boolean isDebugBuild(Context context) {
        try {
            return (context.getApplicationInfo().flags
                    & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static String resolveDevHost(Context context) {
        try {
            int resId = context.getResources().getIdentifier(
                    "atak_reactive_dev_host", "string", context.getPackageName());
            if (resId != 0) {
                String host = context.getString(resId);
                if (host != null && !host.isEmpty()) {
                    if (!"localhost".equals(host)) {
                        Log.d(TAG, "Dev server host: " + host);
                    }
                    return host;
                }
            }
        } catch (Exception e) {
            // Fall through to default
        }
        Log.d(TAG, "atak_reactive_dev_host resource not detected — using localhost. "
                + "WiFi debugging requires this resValue in your debug build type. See README.");
        return "localhost";
    }

    /**
     * The dev server port, compiled in via the atak_reactive_dev_port resValue so
     * each plugin can hold its own and two can run in dev at the same time. Falls
     * back to 5173 when the resource is absent.
     */
    private static int resolveDevPort(Context context) {
        // Every failure below is logged. A silent fallback here is indistinguishable
        // from "the port really is 5173", which makes a misconfigured or missing
        // resource impossible to diagnose from the device.
        try {
            String pkg = context.getPackageName();
            int resId = context.getResources().getIdentifier(
                    "atak_reactive_dev_port", "string", pkg);
            if (resId == 0) {
                Log.w(TAG, "atak_reactive_dev_port not found in package " + pkg
                        + " — using 5173. Run 'atak-reactive init' to add the resValue.");
                return 5173;
            }
            String raw = context.getString(resId);
            if (raw == null || raw.isEmpty()) {
                Log.w(TAG, "atak_reactive_dev_port is empty — using 5173");
                return 5173;
            }
            int port = Integer.parseInt(raw.trim());
            if (port <= 0 || port >= 65536) {
                Log.w(TAG, "Invalid atak_reactive_dev_port \"" + raw + "\" — using 5173");
                return 5173;
            }
            Log.d(TAG, "Dev server port: " + port + " (from " + pkg + ")");
            return port;
        } catch (Exception e) {
            Log.w(TAG, "Could not read atak_reactive_dev_port — using 5173", e);
            return 5173;
        }
    }

// ---- dev-only: reconnect when the dev server comes back ----
    // The dev URL is otherwise loaded once, when the panel opens, so restarting the
    // server (or restoring a dropped adb tunnel) does nothing until the panel is
    // closed and reopened. Poll while the error screen is showing.
    /**
     * True while the "dev server not running" screen is up. onResume() needs this to
     * decide whether to restart the poller; loadContent() won't, once `loaded` is set.
     */
    private boolean devErrorShowing;

    private volatile boolean devRetryRunning;

    /**
     * Cancellation token. devRetryRunning cannot serve as one: the poller clears it
     * itself on success. Bumped by every start and stop, main thread only.
     */
    private volatile int devRetryGeneration;

    /**
     * Never runs outside dev mode: guarded here, and both callers already sit inside
     * `if (devMode)` blocks. A polling thread in a release build would be a leak.
     */
    private void startDevRetry() {
        if (!devMode || devRetryRunning) return;
        devRetryRunning = true;
        final int generation = ++devRetryGeneration;
        Thread t = new Thread(() -> {
            while (devRetryRunning && generation == devRetryGeneration) {
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (!devRetryRunning || generation != devRetryGeneration) return;
                if (isDevServerReachable()) {
                    devRetryRunning = false;
                    final WebView wv = webView;
                    if (wv != null) {
                        wv.post(() -> {
                            // onPause() or destroy() can land between the probe and
                            // this dispatch; loading a destroyed WebView crashes.
                            if (destroyed || generation != devRetryGeneration) return;
                            // devUrlForAsset, not devUrl, so the hash route survives.
                            String url = devUrlForAsset();
                            Log.d(TAG, "Dev server came back — reloading " + url);
                            clearHistoryOnLoad = true;
                            appPageLoaded = true;
                            wv.loadUrl(url);
                        });
                    }
                    return;
                }
            }
        }, "atak-reactive-dev-retry");
        t.setDaemon(true);
        t.start();
    }

    private void stopDevRetry() {
        devRetryRunning = false;
        devRetryGeneration++;
    }

    /** Dev URL including the hash fragment, for route-based multi-view setups. */
    private String devUrlForAsset() {
        int hashIndex = assetPath.indexOf('#');
        return hashIndex >= 0 ? devUrl + "/" + assetPath.substring(hashIndex) : devUrl;
    }

    private boolean isDevServerReachable() {
        try {
            java.net.Socket socket = new java.net.Socket();
            socket.connect(new java.net.InetSocketAddress(devHost, devPort), 500);
            socket.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // The dev pages leave the body transparent rather than naming a colour: the
    // WebView is transparent too, so they sit on the configured page background,
    // whether that is a colour or a drawable the page cannot reproduce.
    private static final String LOADING_HTML =
            "data:text/html;charset=utf-8," +
            "<html><body style='margin:0;background:transparent;display:flex;" +
            "flex-direction:column;align-items:center;justify-content:center;" +
            "height:100vh;font-family:sans-serif;color:%238d99ae'>" +
            "<div style='font-size:13px;letter-spacing:1px;text-transform:uppercase;" +
            "opacity:0.5;margin-bottom:22px'>atak-reactive dev</div>" +
            "<div style='font-size:14px'>Connecting to dev server...</div>" +
            "</body></html>";

    private static final String DEV_SERVER_ERROR_TEMPLATE =
            "data:text/html;charset=utf-8," +
            "<html><body style='margin:0;background:transparent;display:flex;" +
            "flex-direction:column;align-items:center;justify-content:center;" +
            "height:100vh;font-family:sans-serif;color:%238d99ae'>" +
            "<div style='font-size:13px;letter-spacing:1px;text-transform:uppercase;" +
            "opacity:0.5;margin-bottom:22px'>atak-reactive dev</div>" +
            "<div style='font-size:14px;color:%23f87171'>Dev server not running</div>" +
            "<div style='font-size:13px;margin-top:7px;font-family:monospace;opacity:0.85'>ADDR</div>" +
            "<div style='font-size:12px;margin-top:24px;opacity:0.7'>Run: npx @atak-reactive/cli dev</div>" +
            "</body></html>";

    /**
     * Show the address that was actually tried. Host and port are both resolved at
     * build time, so when either is wrong the screen otherwise reads as "the server
     * is down" when the plugin was really looking somewhere else.
     */
    private String devServerErrorHtml() {
        return DEV_SERVER_ERROR_TEMPLATE.replace("ADDR", devUrl);
    }

    private class EmbeddedWebViewClient extends WebViewClient {
        private boolean devFallbackTriggered = false;

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view,
                WebResourceRequest request) {
            if (assetLoader != null) {
                WebResourceResponse response = assetLoader
                        .shouldInterceptRequest(request.getUrl());
                if (response != null) {
                    return response;
                }
            }
            return super.shouldInterceptRequest(view, request);
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request,
                WebResourceError error) {
            if (devMode && !devFallbackTriggered && request.isForMainFrame()) {
                devFallbackTriggered = true;
                devErrorShowing = true;
                Log.w(TAG, "Dev server connection lost");
                view.loadUrl(devServerErrorHtml());
                startDevRetry();
                return;
            }
            super.onReceivedError(view, request, error);
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            Log.d(TAG, "Loading: " + url);
            // The page they were sent to is gone.
            if (bridge != null) bridge.getBackPresses().clear();
            super.onPageStarted(view, url, favicon);
        }

        /**
         * Runs when the app URL commits, before the page's scripts can push a
         * route. onPageFinished waits for every resource to load, so on a slow
         * load it could wipe routes the user had already navigated to.
         * Gated on the flag, not just the URL: route changes report here too.
         */
        @Override
        public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
            if (clearHistoryOnLoad && BackPress.isAppUrl(url, prodUrl, devUrl)) {
                clearHistoryOnLoad = false;
                view.clearHistory();
            }
            super.doUpdateVisitedHistory(view, url, isReload);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            Log.d(TAG, "Loaded: " + url);
            if (url.equals(prodUrl) || url.startsWith(devUrl)) {
                devFallbackTriggered = false;
                devErrorShowing = false;
            }
            super.onPageFinished(view, url);
        }

        /**
         * Returning true is what stops WebView from killing ATAK. Below API 26
         * the callback does not exist and the host dies regardless.
         */
        @RequiresApi(Build.VERSION_CODES.O)
        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            onRendererGone(detail.didCrash());
            return true;
        }
    }

    private static class EmbeddedWebChromeClient extends WebChromeClient {
        @Override
        public boolean onConsoleMessage(ConsoleMessage msg) {
            String level;
            switch (msg.messageLevel()) {
                case ERROR: level = "ERROR"; break;
                case WARNING: level = "WARN"; break;
                default: level = "LOG";
            }
            Log.d(TAG, "[JS " + level + "] " + msg.message()
                    + " (" + msg.sourceId() + ":" + msg.lineNumber() + ")");
            return true;
        }
    }
}
