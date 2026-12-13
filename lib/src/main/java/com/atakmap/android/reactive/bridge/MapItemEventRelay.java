package com.atakmap.android.reactive.bridge;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.atakmap.android.maps.MapEvent;
import com.atakmap.android.maps.MapEventDispatcher;
import com.atakmap.android.maps.MapGroup;
import com.atakmap.android.maps.MapItem;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.Polyline;
import com.atakmap.android.maps.PointMapItem;
import com.atakmap.android.maps.Shape;
import com.atakmap.coremap.log.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class MapItemEventRelay {

    private static final String TAG = "MapItemEventRelay";
    private static final long DEBOUNCE_MS = 100;
    /**
     * Hard ceiling on how long a batch may be held. The debounce below is
     * trailing-edge, so without a deadline a stream of changes arriving more
     * often than DEBOUNCE_MS would reschedule the flush forever and nothing
     * would ever reach the WebView. That is not a corner case: a busy map, or
     * CoT traffic for a few hundred tracks, updates far faster than every
     * 100 ms.
     *
     * Under such a feed the debounce never fires, so this value alone sets the
     * delivery cadence and a change waits a uniform 0 to MAX_FLUSH_DELAY_MS to
     * reach the page. Measured end to end (see example/PERF.md, "Marker to
     * pixels"), mean latency is about half this number, and batch cadence
     * tracks it almost exactly. Shortening it therefore buys latency in
     * proportion, at a cost in batch count; 300 rather than 500 measured as
     * roughly a third less latency for one to two points of renderer CPU, with
     * no measurable change on ATAK's side at 500 markers.
     */
    private static final long MAX_FLUSH_DELAY_MS = 300;

    private final MapView mapView;
    private final BridgeEventEmitter emitter;
    private final Handler debounceHandler = new Handler(Looper.getMainLooper());

    private final Map<String, PointMapItem.OnPointChangedListener> pointListeners = new ConcurrentHashMap<>();
    private final Map<String, WeakReference<PointMapItem>> pointItems = new ConcurrentHashMap<>();

    private final Map<String, Polyline.OnPointsChangedListener> shapeListeners = new ConcurrentHashMap<>();
    private final Map<String, WeakReference<Polyline>> shapeItems = new ConcurrentHashMap<>();

    /**
     * Guards {@link #pending} and {@link #oldestPendingAt}, and is the lock for
     * the listening period it tracks. Item listeners fire on whichever thread
     * changed the item — for CoT traffic that is ATAK's CotDispatcher thread,
     * not the UI thread — while flush() swaps the batch out on the main looper.
     * Without this lock a change can land in a batch that has already been
     * emitted and never reach the WebView, and a JSONArray being appended to
     * while it is serialized can throw.
     *
     * A callback takes a token when it starts and only touches the batch, or
     * keeps a listener it attached, if the token is still current. A callback
     * that was mid-flight when the relay paused therefore cannot refill the
     * batch after stopListening() cleared it, or leave a point listener behind
     * after removeAllPointListeners(); a stale change cannot then flush after
     * the page's bridgeResumed snapshot (#88). ATAK's own listener calls are
     * never made while holding it: ATAK holds its listener-set lock while it
     * calls the listeners, which take this one.
     */
    private final StreamEpoch pendingLock = new StreamEpoch();
    private PendingMapItemBatch pending = new PendingMapItemBatch();
    /** When the oldest un-flushed change landed, or 0 if nothing is pending. */
    private long oldestPendingAt = 0;

    private MapEventDispatcher.MapEventDispatchListener itemAddedListener;
    private MapEventDispatcher.MapEventDispatchListener itemRemovedListener;
    private MapEventDispatcher.MapEventDispatchListener itemRefreshListener;

    /** Page demand and host pause. Guarded by {@code this}. */
    private final ListenerState state = new ListenerState();
    private boolean listening = false;

    public MapItemEventRelay(MapView mapView, BridgeEventEmitter emitter) {
        this.mapView = mapView;
        this.emitter = emitter;
    }

    public synchronized void start() {
        apply(state.acquire());
    }

    public synchronized void stop() {
        apply(state.release());
    }

    /**
     * Stop listening while the host is detached, keeping the page's stream
     * requests. Nothing is sent while paused; the SDK re-fetches a snapshot on
     * bridgeResumed, so changes made in the meantime are not replayed as diffs.
     */
    public synchronized void pause() {
        apply(state.pause());
    }

    /** Listen again if the page still wants the stream. */
    public synchronized void resume() {
        apply(state.resume());
    }

    private void apply(ListenerState.Change change) {
        switch (change) {
            case START:
                startListening();
                attachPointListenersForExisting();
                break;
            case STOP:
                stopListening();
                removeAllPointListeners();
                break;
            default:
                break;
        }
    }

    private void startListening() {
        if (listening) return;
        listening = true;
        pendingLock.open();

        MapEventDispatcher dispatcher = mapView.getMapEventDispatcher();

        itemAddedListener = event -> {
            MapItem item = event.getItem();
            if (item == null) return;
            onItemAdded(item);
        };
        dispatcher.addMapEventListener(MapEvent.ITEM_ADDED, itemAddedListener);

        itemRemovedListener = event -> {
            MapItem item = event.getItem();
            if (item == null) return;
            onItemRemoved(item);
        };
        dispatcher.addMapEventListener(MapEvent.ITEM_REMOVED, itemRemovedListener);

        itemRefreshListener = event -> {
            MapItem item = event.getItem();
            if (item == null) return;
            onItemUpdated(item);
        };
        dispatcher.addMapEventListener(MapEvent.ITEM_REFRESH, itemRefreshListener);

        Log.d(TAG, "Started listening for map item events");
    }

    private void stopListening() {
        if (!listening) return;
        listening = false;

        // Close the period first: from here on, callbacks that are already
        // running drop their change, and the batch stays empty.
        synchronized (pendingLock) {
            pendingLock.close();
            debounceHandler.removeCallbacksAndMessages(null);
            pending = new PendingMapItemBatch();
            oldestPendingAt = 0;
        }

        MapEventDispatcher dispatcher = mapView.getMapEventDispatcher();

        if (itemAddedListener != null) {
            dispatcher.removeMapEventListener(MapEvent.ITEM_ADDED, itemAddedListener);
        }
        if (itemRemovedListener != null) {
            dispatcher.removeMapEventListener(MapEvent.ITEM_REMOVED, itemRemovedListener);
        }
        if (itemRefreshListener != null) {
            dispatcher.removeMapEventListener(MapEvent.ITEM_REFRESH, itemRefreshListener);
        }

        Log.d(TAG, "Stopped listening for map item events");
    }

    private void onItemAdded(MapItem item) {
        int token = pendingLock.token();
        if (token == StreamEpoch.CLOSED) return;
        try {
            JSONObject serialized = MapItemSerializer.serialize(item);
            synchronized (pendingLock) {
                if (!pendingLock.isCurrent(token)) return;
                pending.add(item.getUID(), serialized);
                scheduleFlush();
            }

            if (item instanceof PointMapItem) {
                attachPointListener((PointMapItem) item, token);
            }
            if (item instanceof Polyline) {
                attachShapeListener((Polyline) item, token);
            }
        } catch (JSONException e) {
            Log.e(TAG, "Error serializing added item", e);
        }
    }

    private void onItemRemoved(MapItem item) {
        int token = pendingLock.token();
        String uid = item.getUID();

        PointMapItem.OnPointChangedListener listener = pointListeners.remove(uid);
        WeakReference<PointMapItem> ref = pointItems.remove(uid);
        if (listener != null && ref != null) {
            PointMapItem pmi = ref.get();
            if (pmi != null) {
                pmi.removeOnPointChangedListener(listener);
            }
        }

        Polyline.OnPointsChangedListener shapeListener = shapeListeners.remove(uid);
        WeakReference<Polyline> shapeRef = shapeItems.remove(uid);
        if (shapeListener != null && shapeRef != null) {
            Polyline poly = shapeRef.get();
            if (poly != null) {
                poly.removeOnPointsChangedListener(shapeListener);
            }
        }

        synchronized (pendingLock) {
            if (!pendingLock.isCurrent(token)) return;
            pending.remove(uid);
            scheduleFlush();
        }
    }

    private void onItemUpdated(MapItem item) {
        // An item that is off the map has been removed, or is about to be.
        // Reporting it as updated would make the store re-create it.
        if (item.getGroup() == null) return;
        int token = pendingLock.token();
        if (token == StreamEpoch.CLOSED) return;
        try {
            JSONObject serialized = MapItemSerializer.serialize(item);
            synchronized (pendingLock) {
                if (!pendingLock.isCurrent(token)) return;
                pending.update(item.getUID(), serialized);
                scheduleFlush();
            }
        } catch (JSONException e) {
            Log.e(TAG, "Error serializing updated item", e);
        }
    }

    /**
     * Attach a listener for {@code item}'s position. {@code token} is the
     * listening period the caller started in: if the relay stopped meanwhile,
     * removeAllPointListeners() may already have run without seeing this
     * listener, so it is taken off again here instead of being left firing.
     */
    private void attachPointListener(PointMapItem item, int token) {
        String uid = item.getUID();
        if (pointListeners.containsKey(uid)) return;

        PointMapItem.OnPointChangedListener listener = changedItem -> {
            onItemUpdated((MapItem) changedItem);
        };

        pointListeners.put(uid, listener);
        pointItems.put(uid, new WeakReference<>(item));
        item.addOnPointChangedListener(listener);
        if (!pendingLock.isCurrent(token)) {
            item.removeOnPointChangedListener(listener);
            if (pointListeners.remove(uid, listener)) {
                pointItems.remove(uid);
            }
        }
    }

    /** Like {@link #attachPointListener(PointMapItem, int)}, for a shape's points. */
    private void attachShapeListener(Polyline polyline, int token) {
        String uid = polyline.getUID();
        if (shapeListeners.containsKey(uid)) return;

        Polyline.OnPointsChangedListener listener = changedPolyline -> {
            onItemUpdated((MapItem) changedPolyline);
        };

        shapeListeners.put(uid, listener);
        shapeItems.put(uid, new WeakReference<>(polyline));
        polyline.addOnPointsChangedListener(listener);
        if (!pendingLock.isCurrent(token)) {
            polyline.removeOnPointsChangedListener(listener);
            if (shapeListeners.remove(uid, listener)) {
                shapeItems.remove(uid);
            }
        }
    }

    private void attachPointListenersForExisting() {
        MapGroup root = mapView.getRootGroup();
        if (root == null) return;
        final int token = pendingLock.token();
        if (token == StreamEpoch.CLOSED) return;
        root.deepForEachItem(new MapGroup.MapItemsCallback() {
            @Override
            public boolean onItemFunction(MapItem item) {
                if (item instanceof PointMapItem) {
                    attachPointListener((PointMapItem) item, token);
                }
                if (item instanceof Polyline) {
                    attachShapeListener((Polyline) item, token);
                }
                return false;
            }
        });
    }

    private void removeAllPointListeners() {
        for (Map.Entry<String, PointMapItem.OnPointChangedListener> entry : pointListeners.entrySet()) {
            WeakReference<PointMapItem> ref = pointItems.get(entry.getKey());
            if (ref != null) {
                PointMapItem item = ref.get();
                if (item != null) {
                    item.removeOnPointChangedListener(entry.getValue());
                }
            }
        }
        pointListeners.clear();
        pointItems.clear();

        for (Map.Entry<String, Polyline.OnPointsChangedListener> entry : shapeListeners.entrySet()) {
            WeakReference<Polyline> ref = shapeItems.get(entry.getKey());
            if (ref != null) {
                Polyline poly = ref.get();
                if (poly != null) {
                    poly.removeOnPointsChangedListener(entry.getValue());
                }
            }
        }
        shapeListeners.clear();
        shapeItems.clear();
    }

    private final Runnable flushRunnable = this::flush;
    private final Runnable deadlineRunnable = this::flush;

    /** Caller must hold {@link #pendingLock}. */
    private void scheduleFlush() {
        // Coalesce rapid changes, but guarantee delivery even when the UI
        // thread never goes idle. Two separate callbacks:
        //
        //  - flushRunnable is the trailing-edge debounce, cancelled and
        //    re-posted on every change. On a quiet map it delivers DEBOUNCE_MS
        //    after the last one.
        //  - deadlineRunnable is posted once when a batch opens and is never
        //    cancelled. Without it, a change stream faster than the looper can
        //    drain starves the debounce forever: every change cancels the
        //    pending flush before it reaches the front of the queue, so
        //    lowering the delay does not help — the callback has to survive.
        if (oldestPendingAt == 0) {
            oldestPendingAt = SystemClock.uptimeMillis();
            debounceHandler.postDelayed(deadlineRunnable, MAX_FLUSH_DELAY_MS);
        }
        debounceHandler.removeCallbacks(flushRunnable);
        debounceHandler.postDelayed(flushRunnable, DEBOUNCE_MS);
    }

    private void flush() {
        PendingMapItemBatch update;
        synchronized (pendingLock) {
            debounceHandler.removeCallbacks(flushRunnable);
            debounceHandler.removeCallbacks(deadlineRunnable);
            update = pending;
            pending = new PendingMapItemBatch();
            oldestPendingAt = 0;
            // Stopped since this flush was queued: the batch is not wanted.
            if (!pendingLock.isOpen()) return;
        }
        // Serialize and emit outside the lock: nothing else can reach this
        // batch any more, and the listeners should not wait on the WebView.

        if (update.isEmpty()) {
            return;
        }

        emitter.emitMapItemsChanged(
                update.addedArray(), update.removedArray(), update.updatedArray());
    }

    public synchronized void dispose() {
        state.dispose();
        stopListening();
        removeAllPointListeners();
    }
}
