package com.atakmap.android.reactive.bridge;

import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;

import com.atakmap.android.maps.MapGroup;
import com.atakmap.android.maps.MapItem;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.Marker;
import com.atakmap.android.maps.PointMapItem;
import com.atakmap.android.preference.AtakPreferences;
import com.atakmap.coremap.log.Log;
import com.atakmap.coremap.maps.coords.GeoPoint;

import com.atakmap.android.dropdown.DropDownReceiver;
import com.atakmap.android.navigation.views.NavView;

import com.atakmap.coremap.conversions.CoordinateFormat;
import com.atakmap.coremap.conversions.CoordinateFormatUtilities;

import com.atakmap.android.reactive.ReactiveDropDown;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public class AtakBridge {

    private static final String TAG = "AtakBridge";

    private final MapView mapView;
    private final BridgeEventEmitter emitter;
    private final MarkerManager markerManager;
    private final ShapeManager shapeManager;
    private final RouteManager routeManager;
    private final NavigationRelay navigationRelay;
    private final MapItemEventRelay relay;
    private final CotBridge cotBridge;
    private final IntentBridge intentBridge;
    private final MapGroupBridge mapGroupBridge;
    private final ContactBridge contactBridge;
    private final ChatBridge chatBridge;
    private final GeofenceBridge geofenceBridge;
    private final BackPressTracker backPresses = new BackPressTracker();
    private volatile Runnable onBackPressUnused;
    private final AsyncCalls asyncCalls;
    private ReactiveDropDown dropDown;

    /**
     * Pause state for the producers, driven by the WebView's attach state.
     * Guarded by {@link #lifecycleLock}.
     */
    private final Object lifecycleLock = new Object();
    private boolean paused = false;
    private boolean disposed = false;
    private final BridgeEventEmitter.HostStateListener hostStateListener = attached -> {
        // A press belongs to the panel as it was when back was pressed.
        backPresses.clear();
        if (attached) {
            resume();
        } else {
            pause();
        }
    };

    public AtakBridge(MapView mapView, BridgeEventEmitter emitter) {
        this.mapView = mapView;
        this.emitter = emitter;
        this.markerManager = new MarkerManager(mapView);
        this.shapeManager = new ShapeManager(mapView);
        this.routeManager = new RouteManager(mapView);
        this.navigationRelay = new NavigationRelay(mapView, emitter);
        this.relay = new MapItemEventRelay(mapView, emitter);
        this.cotBridge = new CotBridge(emitter);
        this.intentBridge = new IntentBridge(emitter);
        this.mapGroupBridge = new MapGroupBridge(mapView);
        this.contactBridge = new ContactBridge(emitter);
        this.chatBridge = new ChatBridge(mapView, emitter);
        this.geofenceBridge = new GeofenceBridge(mapView, emitter);
        this.asyncCalls = new AsyncCalls(new AsyncCallsHost(emitter));

        // Paused exactly while the WebView is off-window. A new WebView starts
        // out detached, so the bridge starts paused and the first attach is a
        // resume like any other: producers start then, and the page gets
        // bridgeResumed. Anything the page did before that — a page can load
        // while its view is detached — is covered by the re-sync.
        emitter.addHostStateListener(hostStateListener);
        if (!emitter.isHostAttached()) {
            pause();
        }
        this.navigationRelay.start();
        this.geofenceBridge.start();

        // Name the loaded bridge and where its class came from. An APK can contain
        // two copies of these classes (an AAR plus a source build); in debug the
        // classloader silently picks one and every artifact on disk still looks
        // correct. This line is the cheapest way to see which copy actually won.
        Log.i(TAG, "atak-reactive bridge " + BridgeInfo.BRIDGE_VERSION
                + " (built against ATAK " + BridgeInfo.ATAK_VERSION + ") loaded from "
                + describeClassSource());
    }

    /** Path of the artifact this class was actually loaded from, or a reason it is unknown. */
    private static String describeClassSource() {
        try {
            java.security.CodeSource cs =
                    AtakBridge.class.getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                return cs.getLocation().toString();
            }
            return "unknown location";
        } catch (Throwable t) {
            return "unavailable (" + t.getClass().getSimpleName() + ")";
        }
    }

    @JavascriptInterface
    public String getSelfLocation() {
        try {
            PointMapItem self = mapView.getSelfMarker();
            if (self == null) return "null";

            GeoPoint point = self.getPoint();
            JSONObject json = new JSONObject();
            json.put("lat", point.getLatitude());
            json.put("lng", point.getLongitude());
            json.put("alt", point.getAltitude());
            json.put("bearing", self.getMetaDouble("Speed.heading", 0));
            json.put("speed", self.getMetaDouble("Speed.value", 0));
            return json.toString();
        } catch (JSONException e) {
            Log.e(TAG, "Error getting self location", e);
            return "null";
        }
    }

    @JavascriptInterface
    public String getMapCenter() {
        try {
            GeoPoint center = mapView.getCenterPoint().get();
            JSONObject json = new JSONObject();
            json.put("lat", center.getLatitude());
            json.put("lng", center.getLongitude());
            return json.toString();
        } catch (Exception e) {
            Log.e(TAG, "Error getting map center", e);
            return "null";
        }
    }

    @JavascriptInterface
    public String addMarker(String optionsJson) {
        try {
            JSONObject opts = new JSONObject(optionsJson);
            return markerManager.addMarker(opts);
        } catch (JSONException e) {
            Log.e(TAG, "Error adding marker", e);
            return "null";
        }
    }

    @JavascriptInterface
    public String setMarkerIcon(String uid, String optionsJson) {
        try {
            JSONObject opts = new JSONObject(optionsJson);
            return String.valueOf(markerManager.setMarkerIcon(uid, opts));
        } catch (JSONException e) {
            Log.e(TAG, "Error setting marker icon", e);
            return "false";
        }
    }

    @JavascriptInterface
    public String updateMarker(String uid, String optionsJson) {
        try {
            JSONObject opts = new JSONObject(optionsJson);
            return String.valueOf(markerManager.updateMarker(uid, opts));
        } catch (JSONException e) {
            Log.e(TAG, "Error updating marker", e);
            return "false";
        }
    }

    @JavascriptInterface
    public String removeMarker(String uid) {
        return String.valueOf(markerManager.removeMarker(uid));
    }

    @JavascriptInterface
    public void panTo(double lat, double lng, double zoom) {
        mapView.post(() -> {
            GeoPoint point = new GeoPoint(lat, lng);
            if (zoom > 0) {
                mapView.getMapController().panTo(point, true);
                mapView.getMapController().zoomTo(zoom, true);
            } else {
                mapView.getMapController().panTo(point, true);
            }
        });
    }

    @JavascriptInterface
    public String getPreference(String key) {
        try {
            AtakPreferences prefs = AtakPreferences.getInstance(
                    mapView.getContext());
            // getAll() rather than the String getter: a boolean or numeric
            // preference would otherwise throw and read back as null.
            String value = PreferenceValues.toBridgeString(prefs.getAll().get(key));
            // A Java null crosses @JavascriptInterface as undefined, which the
            // SDK does not map to null; "null" is what it expects for absent.
            return value == null ? "null" : value;
        } catch (Exception e) {
            Log.e(TAG, "Error getting preference: " + key, e);
            return "null";
        }
    }

    @JavascriptInterface
    public String setPreference(String key, String value) {
        try {
            AtakPreferences.getInstance(mapView.getContext()).set(key, value);
            return "true";
        } catch (Exception e) {
            Log.e(TAG, "Error setting preference: " + key, e);
            return "false";
        }
    }

    @JavascriptInterface
    public String removePreference(String key) {
        try {
            AtakPreferences.getInstance(mapView.getContext()).remove(key);
            return "true";
        } catch (Exception e) {
            Log.e(TAG, "Error removing preference: " + key, e);
            return "false";
        }
    }

    // --- Async custom bridge methods ---

    /** The custom bridges' async methods, by JS name. The page sees them from its next load. */
    public void setAsyncMethods(Map<String, Map<String, AsyncMethod>> methods) {
        asyncCalls.setMethods(methods);
    }

    /**
     * Internal, for the SDK. A page has loaded: cancels the calls of the one before it.
     *
     * @return JSON: the names of the async methods, by bridge ({@code {"_store":["load"]}})
     */
    @JavascriptInterface
    public String startAsyncPage(String token) {
        return asyncCalls.startPage(token);
    }

    /**
     * Internal, for the SDK. Starts a call, settled through {@code window.__atakAsync}.
     *
     * @param argsJson a JSON array
     * @return "" if it was started, else why not
     */
    @JavascriptInterface
    public String callAsync(String token, int id, String bridge, String method, String argsJson) {
        return asyncCalls.call(token, id, bridge, method, argsJson);
    }

    private static final class AsyncCallsHost implements AsyncCalls.Host {
        /** Not View.post(), which holds everything back while the WebView is detached. */
        private final Handler main = new Handler(Looper.getMainLooper());
        private final BridgeEventEmitter emitter;

        AsyncCallsHost(BridgeEventEmitter emitter) {
            this.emitter = emitter;
        }

        @Override
        public void post(Runnable task, long delayMs) {
            main.postDelayed(task, delayMs);
        }

        @Override
        public void cancel(Runnable task) {
            main.removeCallbacks(task);
        }

        @Override
        public void evaluate(String script) {
            emitter.evaluate(script);
        }

        @Override
        public void warn(String message) {
            Log.w(TAG, message);
        }
    }

    // --- Dropdown sizing ---

    public void setDropDown(ReactiveDropDown dropDown) {
        this.dropDown = dropDown;
    }

    @JavascriptInterface
    public void setDropdownSize(String width, String height) {
        if (dropDown == null) return;
        double w = parseSizeFraction(width);
        double h = parseSizeFraction(height);
        if (w < 0 || h < 0) return;
        // The resize runs later on the UI thread, so record the request now: a
        // getDropdownSize() in the same JS tick would otherwise read the old size.
        // ATAK calls onDropDownSizeChanged from inside callResize, which then
        // replaces this with the size it applied and emits dropDownSizeChanged.
        dropDown.recordRequestedSize(w, h);
        mapView.post(() -> dropDown.callResize(w, h));
    }

    @JavascriptInterface
    public String getDropdownSize() {
        if (dropDown == null) return "{\"width\":0.5,\"height\":1.0}";
        try {
            double[] size = dropDown.getDropDownSize();
            JSONObject json = new JSONObject();
            json.put("width", size[0]);
            json.put("height", size[1]);
            return json.toString();
        } catch (JSONException e) {
            return "{\"width\":0.5,\"height\":1.0}";
        }
    }

    /**
     * Close the panel from JS. A no-op in a ReactiveWebView, which has no dropdown
     * of its own — the host owns that panel.
     */
    @JavascriptInterface
    public void closeDropdown() {
        final ReactiveDropDown dd = dropDown;
        if (dd == null) return;
        mapView.post(() -> {
            if (!dd.isClosed()) dd.closeDropDown();
        });
    }

    // --- Back button ---

    /**
     * True while the page has at least one useBackHandler mounted. Written from the
     * JavaBridge thread, read on the UI thread when ATAK delivers a back press:
     * that call must answer immediately, so it cannot ask the page and wait. The
     * page says afterwards whether it used the press; see BackPressTracker.
     */
    private volatile boolean backHandlerEnabled = false;

    @JavascriptInterface
    public void setBackHandlerEnabled(boolean enabled) {
        backHandlerEnabled = enabled;
    }

    public boolean isBackHandlerEnabled() {
        return backHandlerEnabled;
    }

    /**
     * Called once by each page as its SDK loads: it will answer every
     * {@code backPressed} that has an {@code id}. An older SDK never calls this,
     * and its silence is not taken for a hang.
     */
    @JavascriptInterface
    public void enableBackPressAnswers() {
        backPresses.pageDeclared();
    }

    /** Whether the page used the back press with this ID. */
    @JavascriptInterface
    public void answerBackPress(int id, boolean handled) {
        if (!backPresses.answer(id, handled)) return;
        mapView.post(() -> {
            Runnable action = onBackPressUnused;
            if (backPresses.takeUnused(id) && action != null) action.run();
        });
    }

    /**
     * What to do, on the UI thread, with a back press that was sent to the page
     * and that the page turned out to have no use for. Set by the hosting view.
     */
    public void setOnBackPressUnused(Runnable action) {
        onBackPressUnused = action;
    }

    public BackPressTracker getBackPresses() {
        return backPresses;
    }

    // --- Nav visibility ---

    @JavascriptInterface
    public void setNavVisible(boolean visible) {
        mapView.post(() -> {
            try {
                // toggleButtons(boolean) sets the state directly. The previous
                // read-then-broadcast-a-toggle could invert the result if anything
                // changed visibility between the read and the broadcast landing.
                NavView nav = NavView.getInstance();
                if (nav != null) {
                    nav.toggleButtons(visible);
                }
            } catch (Exception e) {
                Log.e(TAG, "Error setting nav visibility", e);
            }
        });
    }

    @JavascriptInterface
    public String getNavVisible() {
        try {
            NavView nav = NavView.getInstance();
            if (nav == null) return "true";
            return String.valueOf(nav.buttonsVisible());
        } catch (Exception e) {
            return "true";
        }
    }

    private static double parseSizeFraction(String name) {
        if (name == null) return -1;
        switch (name) {
            case "third": return DropDownReceiver.THIRD_WIDTH;
            case "half":  return DropDownReceiver.HALF_WIDTH;
            case "full":  return DropDownReceiver.FULL_WIDTH;
            default:      return -1;
        }
    }

    @JavascriptInterface
    public void subscribe(String eventName) {
        emitter.subscribe(eventName);
    }

    @JavascriptInterface
    public void unsubscribe(String eventName) {
        emitter.unsubscribe(eventName);
    }

    @JavascriptInterface
    public String getMapItemsSnapshot() {
        try {
            JSONArray result = new JSONArray();
            MapGroup root = mapView.getRootGroup();
            if (root == null) return "[]";
            root.deepForEachItem(new MapGroup.MapItemsCallback() {
                @Override
                public boolean onItemFunction(MapItem item) {
                    try {
                        result.put(MapItemSerializer.serialize(item));
                    } catch (JSONException e) {
                        Log.e(TAG, "Error serializing item in snapshot", e);
                    }
                    return false;
                }
            });
            return result.toString();
        } catch (Exception e) {
            Log.e(TAG, "Error getting map items snapshot", e);
            return "[]";
        }
    }

    @JavascriptInterface
    public String getMapItem(String uid) {
        try {
            MapItem item = mapView.getRootGroup().deepFindUID(uid);
            if (item == null) return "null";
            return MapItemSerializer.serialize(item).toString();
        } catch (JSONException e) {
            Log.e(TAG, "Error getting map item: " + uid, e);
            return "null";
        }
    }

    @JavascriptInterface
    public String getMapGroups() {
        try {
            MapGroup root = mapView.getRootGroup();
            JSONArray result = new JSONArray();
            for (MapGroup child : root.getChildGroups()) {
                result.put(serializeGroup(child));
            }
            return result.toString();
        } catch (JSONException e) {
            Log.e(TAG, "Error getting map groups", e);
            return "[]";
        }
    }

    @JavascriptInterface
    public String getPluginMarkers() {
        try {
            JSONArray result = new JSONArray();
            List<String> uids = markerManager.getMarkerUids();
            for (String uid : uids) {
                MapItem item = mapView.getRootGroup().deepFindUID(uid);
                if (item != null) {
                    result.put(MapItemSerializer.serialize(item));
                }
            }
            return result.toString();
        } catch (JSONException e) {
            Log.e(TAG, "Error getting plugin markers", e);
            return "[]";
        }
    }

    @JavascriptInterface
    public String setItemMeta(String uid, String key, String value) {
        MapItem item = mapView.getRootGroup().deepFindUID(uid);
        if (item == null) return "false";
        mapView.post(() -> {
            item.setMetaString(key, value);
            item.refresh(mapView.getMapEventDispatcher(), null, getClass());
        });
        return "true";
    }

    @JavascriptInterface
    public String setItemMetaDouble(String uid, String key, double value) {
        MapItem item = mapView.getRootGroup().deepFindUID(uid);
        if (item == null) return "false";
        mapView.post(() -> {
            item.setMetaDouble(key, value);
            item.refresh(mapView.getMapEventDispatcher(), null, getClass());
        });
        return "true";
    }

    @JavascriptInterface
    public String setItemMetaBool(String uid, String key, boolean value) {
        MapItem item = mapView.getRootGroup().deepFindUID(uid);
        if (item == null) return "false";
        mapView.post(() -> {
            item.setMetaBoolean(key, value);
            item.refresh(mapView.getMapEventDispatcher(), null, getClass());
        });
        return "true";
    }

    @JavascriptInterface
    public String getItemMeta(String uid, String key) {
        MapItem item = mapView.getRootGroup().deepFindUID(uid);
        if (item == null) return "null";
        String value = item.getMetaString(key, null);
        return value != null ? value : "null";
    }

    @JavascriptInterface
    public void startMapItemStream() {
        relay.start();
    }

    @JavascriptInterface
    public void stopMapItemStream() {
        relay.stop();
    }

    @JavascriptInterface
    public String toMGRS(double lat, double lng) {
        try {
            GeoPoint point = new GeoPoint(lat, lng);
            return CoordinateFormatUtilities.formatToString(point, CoordinateFormat.MGRS);
        } catch (Exception e) {
            Log.e(TAG, "Error converting to MGRS", e);
            return "";
        }
    }

    @JavascriptInterface
    public String toUTM(double lat, double lng) {
        try {
            GeoPoint point = new GeoPoint(lat, lng);
            return CoordinateFormatUtilities.formatToString(point, CoordinateFormat.UTM);
        } catch (Exception e) {
            Log.e(TAG, "Error converting to UTM", e);
            return "";
        }
    }

    @JavascriptInterface
    public String fromMGRS(String mgrs) {
        try {
            GeoPoint point = CoordinateFormatUtilities.convert(mgrs, CoordinateFormat.MGRS);
            if (point == null) return "null";
            JSONObject json = new JSONObject();
            json.put("lat", point.getLatitude());
            json.put("lng", point.getLongitude());
            return json.toString();
        } catch (Exception e) {
            Log.e(TAG, "Error converting from MGRS", e);
            return "null";
        }
    }

    @JavascriptInterface
    public String fromUTM(String utm) {
        try {
            GeoPoint point = CoordinateFormatUtilities.convert(utm, CoordinateFormat.UTM);
            if (point == null) return "null";
            JSONObject json = new JSONObject();
            json.put("lat", point.getLatitude());
            json.put("lng", point.getLongitude());
            return json.toString();
        } catch (Exception e) {
            Log.e(TAG, "Error converting from UTM", e);
            return "null";
        }
    }

    @JavascriptInterface
    public String getCoordinateFormat() {
        try {
            AtakPreferences prefs = AtakPreferences.getInstance(
                    mapView.getContext());
            return prefs.get("coordinateFormat", "dd");
        } catch (Exception e) {
            return "dd";
        }
    }

    @JavascriptInterface
    public String formatCoordinate(double lat, double lng) {
        try {
            GeoPoint point = new GeoPoint(lat, lng);
            String format = getCoordinateFormat();
            CoordinateFormat cf;
            switch (format) {
                case "mgrs": cf = CoordinateFormat.MGRS; break;
                case "utm": cf = CoordinateFormat.UTM; break;
                case "dm": cf = CoordinateFormat.DM; break;
                case "dms": cf = CoordinateFormat.DMS; break;
                default: cf = CoordinateFormat.DD; break;
            }
            return CoordinateFormatUtilities.formatToString(point, cf);
        } catch (Exception e) {
            return String.format("%.6f, %.6f", lat, lng);
        }
    }

    @JavascriptInterface
    public String distanceTo(double lat1, double lng1, double lat2, double lng2) {
        try {
            GeoPoint p1 = new GeoPoint(lat1, lng1);
            GeoPoint p2 = new GeoPoint(lat2, lng2);
            double distance = p1.distanceTo(p2);
            double bearing = p1.bearingTo(p2);
            JSONObject json = new JSONObject();
            json.put("distance", distance);
            json.put("bearing", bearing);
            return json.toString();
        } catch (Exception e) {
            Log.e(TAG, "Error calculating distance", e);
            return "null";
        }
    }

    private JSONObject serializeGroup(MapGroup group) throws JSONException {
        JSONObject json = new JSONObject();
        json.put("name", group.getFriendlyName());
        json.put("itemCount", group.getItemCount());

        JSONArray children = new JSONArray();
        for (MapGroup child : group.getChildGroups()) {
            children.put(serializeGroup(child));
        }
        json.put("childGroups", children);

        return json;
    }

    // --- CoT delegation ---

    @JavascriptInterface
    public void startCotStream() {
        cotBridge.startCotStream();
    }

    @JavascriptInterface
    public void stopCotStream() {
        cotBridge.stopCotStream();
    }

    @JavascriptInterface
    public String sendCot(String cotJson, String dispatch) {
        return cotBridge.sendCot(cotJson, dispatch);
    }

    @JavascriptInterface
    public String sendCotToContacts(String cotJson, String contactUidsJson) {
        return cotBridge.sendCotToContacts(cotJson, contactUidsJson);
    }

    // --- Map group delegation ---

    @JavascriptInterface
    public String createMapGroup(String name, String parentName) {
        return String.valueOf(mapGroupBridge.createMapGroup(name, parentName));
    }

    @JavascriptInterface
    public String removeMapGroup(String name) {
        return String.valueOf(mapGroupBridge.removeMapGroup(name));
    }

    @JavascriptInterface
    public String setGroupVisible(String name, String visible) {
        return String.valueOf(mapGroupBridge.setGroupVisible(name,
                Boolean.parseBoolean(visible)));
    }

    // --- Intent delegation ---

    @JavascriptInterface
    public void registerAction(String action) {
        intentBridge.registerAction(action);
    }

    @JavascriptInterface
    public void unregisterAction(String action) {
        intentBridge.unregisterAction(action);
    }

    @JavascriptInterface
    public void sendBroadcast(String action, String extrasJson) {
        intentBridge.sendBroadcast(action, extrasJson);
    }

    // --- Shape delegation ---

    @JavascriptInterface
    public String addShape(String optionsJson) {
        try {
            JSONObject opts = new JSONObject(optionsJson);
            return shapeManager.addShape(opts);
        } catch (JSONException e) {
            Log.e(TAG, "Error adding shape", e);
            return "null";
        }
    }

    @JavascriptInterface
    public String addCircle(String optionsJson) {
        try {
            JSONObject opts = new JSONObject(optionsJson);
            return shapeManager.addCircle(opts);
        } catch (JSONException e) {
            Log.e(TAG, "Error adding circle", e);
            return "null";
        }
    }

    @JavascriptInterface
    public String addEllipse(String optionsJson) {
        try {
            JSONObject opts = new JSONObject(optionsJson);
            return shapeManager.addEllipse(opts);
        } catch (JSONException e) {
            Log.e(TAG, "Error adding ellipse", e);
            return "null";
        }
    }

    @JavascriptInterface
    public String addRectangle(String optionsJson) {
        try {
            JSONObject opts = new JSONObject(optionsJson);
            return shapeManager.addRectangle(opts);
        } catch (JSONException e) {
            Log.e(TAG, "Error adding rectangle", e);
            return "null";
        }
    }

    @JavascriptInterface
    public String updateShape(String uid, String optionsJson) {
        try {
            JSONObject opts = new JSONObject(optionsJson);
            return String.valueOf(shapeManager.updateShape(uid, opts));
        } catch (JSONException e) {
            Log.e(TAG, "Error updating shape", e);
            return "false";
        }
    }

    @JavascriptInterface
    public String removeShape(String uid) {
        return String.valueOf(shapeManager.removeShape(uid));
    }

    @JavascriptInterface
    public String getPluginShapes() {
        try {
            JSONArray result = new JSONArray();
            List<String> uids = shapeManager.getManagedUids();
            for (String uid : uids) {
                MapItem item = mapView.getRootGroup().deepFindUID(uid);
                if (item != null) {
                    result.put(MapItemSerializer.serialize(item));
                }
            }
            return result.toString();
        } catch (JSONException e) {
            Log.e(TAG, "Error getting plugin shapes", e);
            return "[]";
        }
    }

    // --- Route delegation ---

    @JavascriptInterface
    public String addRoute(String optionsJson) {
        try {
            JSONObject opts = new JSONObject(optionsJson);
            return routeManager.addRoute(opts);
        } catch (JSONException e) {
            Log.e(TAG, "Error adding route", e);
            return "null";
        }
    }

    @JavascriptInterface
    public String updateRoute(String uid, String optionsJson) {
        try {
            JSONObject opts = new JSONObject(optionsJson);
            return String.valueOf(routeManager.updateRoute(uid, opts));
        } catch (JSONException e) {
            Log.e(TAG, "Error updating route", e);
            return "false";
        }
    }

    @JavascriptInterface
    public String addWaypoint(String routeUid, String optionsJson) {
        try {
            JSONObject opts = new JSONObject(optionsJson);
            return String.valueOf(routeManager.addWaypoint(routeUid, opts));
        } catch (JSONException e) {
            Log.e(TAG, "Error adding waypoint", e);
            return "false";
        }
    }

    @JavascriptInterface
    public String removeWaypoint(String routeUid, String waypointUid) {
        return String.valueOf(routeManager.removeWaypoint(routeUid, waypointUid));
    }

    @JavascriptInterface
    public String removeRoute(String uid) {
        return String.valueOf(routeManager.removeRoute(uid));
    }

    @JavascriptInterface
    public String getPluginRoutes() {
        try {
            JSONArray result = new JSONArray();
            List<String> uids = routeManager.getManagedUids();
            for (String uid : uids) {
                MapItem item = mapView.getRootGroup().deepFindUID(uid);
                if (item != null) {
                    result.put(MapItemSerializer.serialize(item));
                }
            }
            return result.toString();
        } catch (JSONException e) {
            Log.e(TAG, "Error getting plugin routes", e);
            return "[]";
        }
    }

    // --- Navigation delegation ---

    @JavascriptInterface
    public String startNavigation(String routeUid, String optionsJson) {
        try {
            JSONObject opts = new JSONObject(optionsJson);
            return String.valueOf(routeManager.startNavigation(routeUid, opts));
        } catch (JSONException e) {
            Log.e(TAG, "Error starting navigation", e);
            return "false";
        }
    }

    @JavascriptInterface
    public String stopNavigation() {
        return String.valueOf(routeManager.stopNavigation());
    }

    @JavascriptInterface
    public String getNavigationState() {
        return navigationRelay.getNavigationState();
    }

    // --- Contact delegation ---

    @JavascriptInterface
    public void subscribeContacts() {
        contactBridge.start();
    }

    @JavascriptInterface
    public void unsubscribeContacts() {
        contactBridge.stop();
    }

    // --- Chat delegation ---

    @JavascriptInterface
    public void subscribeChat() {
        chatBridge.start();
    }

    @JavascriptInterface
    public void unsubscribeChat() {
        chatBridge.stop();
    }

    @JavascriptInterface
    public void sendChatMessage(String conversationId, String text) {
        chatBridge.sendMessage(conversationId, text);
    }

    @JavascriptInterface
    public String getChatHistory(String conversationId, int limit) {
        return chatBridge.getHistory(conversationId, limit);
    }

    @JavascriptInterface
    public String getConversations() {
        return chatBridge.getConversations();
    }

    @JavascriptInterface
    public void openConversation(String contactUid) {
        chatBridge.openConversation(contactUid);
    }

    // --- Geofence delegation ---

    @JavascriptInterface
    public String createGeofence(String optionsJson) {
        return geofenceBridge.createGeofence(optionsJson);
    }

    @JavascriptInterface
    public void removeGeofence(String shapeUid) {
        geofenceBridge.removeGeofence(shapeUid);
    }

    @JavascriptInterface
    public void dismissGeofenceAlert(String fenceUid, String itemUid) {
        geofenceBridge.dismissGeofenceAlert(fenceUid, itemUid);
    }

    /**
     * The version of this bridge, from version.txt via the :bridge BuildConfig.
     * Resolves to "unknown" in source-include builds — see BridgeInfo.
     *
     * The SDK compares this against its own build-time version and warns on a
     * mismatch. It was hardcoded to "0.0.0", so every correctly matched install
     * reported a mismatch and no real mismatch could be detected.
     */
    @JavascriptInterface
    public String getBridgeVersion() {
        return BridgeInfo.BRIDGE_VERSION;
    }

    /**
     * The ATAK version this bridge was compiled against. The AAR is published
     * per-ATAK-version, so a bridge-5.4.0 artifact in a 5.6.0 project is a real
     * failure mode that the version alone cannot describe.
     */
    @JavascriptInterface
    public String getBridgeAtakVersion() {
        return BridgeInfo.ATAK_VERSION;
    }

    /**
     * Stop every producer's ATAK listeners while the host view is detached from
     * its window (panel closed, or a retained panel covered by another
     * drop-down). The page's subscriptions stay registered and nothing is sent
     * to it. Called on the main thread when the WebView detaches; idempotent,
     * and a no-op after {@link #dispose()}.
     */
    public void pause() {
        synchronized (lifecycleLock) {
            if (disposed || paused) return;
            paused = true;
            relay.pause();
            cotBridge.pause();
            contactBridge.pause();
            chatBridge.pause();
            intentBridge.pause();
            navigationRelay.pause();
            geofenceBridge.pause();
        }
        Log.d(TAG, "Producers paused (host detached)");
    }

    /**
     * Restart whatever the page still has subscribed, then tell it with
     * {@code bridgeResumed} so its stores re-fetch current state. Producers
     * come first so nothing that changes during the re-fetch is missed;
     * duplicates are harmless, gaps are not. Contacts and navigation state
     * are sent by their producers as they start. Called on the main thread
     * when the WebView attaches; idempotent, and a no-op after
     * {@link #dispose()}.
     */
    public void resume() {
        synchronized (lifecycleLock) {
            if (disposed || !paused) return;
            paused = false;
            relay.resume();
            cotBridge.resume();
            contactBridge.resume();
            chatBridge.resume();
            intentBridge.resume();
            navigationRelay.resume();
            geofenceBridge.resume();
        }
        Log.d(TAG, "Producers resumed (host attached)");
        emitter.emit("bridgeResumed", "{}");
    }

    /** True while the producers are paused because the host is detached. */
    public boolean isPaused() {
        synchronized (lifecycleLock) {
            return paused;
        }
    }

    public void dispose() {
        synchronized (lifecycleLock) {
            disposed = true;
        }
        emitter.removeHostStateListener(hostStateListener);
        backPresses.clear();
        asyncCalls.dispose();
        markerManager.removeAll();
        shapeManager.removeAll();
        routeManager.removeAll();
        navigationRelay.dispose();
        contactBridge.dispose();
        chatBridge.dispose();
        geofenceBridge.dispose();
        relay.dispose();
        cotBridge.dispose();
        intentBridge.dispose();
        mapGroupBridge.dispose();
    }
}
