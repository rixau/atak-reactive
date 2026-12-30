package dev.atakreactive.example;

import android.content.Context;
import android.content.Intent;

import com.atakmap.android.dropdown.DropDownMapComponent;
import com.atakmap.android.ipc.AtakBroadcast.DocumentedIntentFilter;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.reactive.ReactiveDropDown;
import com.atakmap.coremap.log.Log;

public class ReactiveExampleComponent extends DropDownMapComponent {

    private static final String TAG = "ReactiveExample";
    public static final String SHOW_REACT = "dev.atakreactive.example.SHOW_REACT";
    public static final String SHOW_MIXED = "dev.atakreactive.example.SHOW_MIXED";

    private ReactiveDropDown reactiveDropDown;
    private MixedExampleReceiver mixedReceiver;
    private NativeChurnReceiver churnReceiver;
    private NativeListReceiver nativeListReceiver;
    private BenchReceiver benchReceiver;
    private PrefTestReceiver prefTestReceiver;

    @Override
    public void onCreate(final Context context, Intent intent,
            final MapView view) {
        context.setTheme(R.style.ATAKPluginTheme);
        super.onCreate(context, intent, view);

        reactiveDropDown = new ReactiveDropDown(view, context, "web/index.html");
        // window._example, checked by the Test page.
        reactiveDropDown.addBridge("example", new ExampleBridge(reactiveDropDown));
        // window._reports, for the slow call demo.
        reactiveDropDown.addBridge("reports", new ReportsBridge());
        DocumentedIntentFilter filter = new DocumentedIntentFilter();
        filter.addAction(SHOW_REACT, "React example screen");
        registerDropDownReceiver(reactiveDropDown, filter);

        mixedReceiver = new MixedExampleReceiver(view, context);
        DocumentedIntentFilter mixedFilter = new DocumentedIntentFilter();
        mixedFilter.addAction(SHOW_MIXED, "Mixed native + React example");
        registerDropDownReceiver(mixedReceiver, mixedFilter);

        // Benchmark-only: lets scripts put a marker load on the map that does
        // not depend on any panel being open. See NativeChurnReceiver. Built in
        // only with -Pbenchmarks=true, since the receiver is system-exported.
        if (BuildConfig.BENCHMARKS) {
            churnReceiver = new NativeChurnReceiver(view);
            churnReceiver.register(view.getContext().getApplicationContext());
        }

        // Benchmark-only: the native counterpart of the Map Items page, and an
        // adb-reachable way to open either panel. See BenchReceiver.
        nativeListReceiver = new NativeListReceiver(view, context);
        DocumentedIntentFilter nativeFilter = new DocumentedIntentFilter();
        nativeFilter.addAction(NativeListReceiver.SHOW, "Benchmark: plain native list");
        registerDropDownReceiver(nativeListReceiver, nativeFilter);
        if (BuildConfig.BENCHMARKS) {
            benchReceiver = new BenchReceiver(reactiveDropDown, nativeListReceiver);
            benchReceiver.register(view.getContext().getApplicationContext());
        }

        // Integration-test only: writes non-string preferences for the Test
        // page, which cannot write them itself. See PrefTestReceiver.
        prefTestReceiver = new PrefTestReceiver(view.getContext());
        prefTestReceiver.register();

        Log.d(TAG, "Reactive example component initialized");
    }

    @Override
    protected void onDestroyImpl(Context context, MapView view) {
        if (churnReceiver != null) {
            churnReceiver.unregister(view.getContext().getApplicationContext());
        }
        if (benchReceiver != null) {
            benchReceiver.unregister(view.getContext().getApplicationContext());
        }
        if (prefTestReceiver != null) {
            prefTestReceiver.unregister();
        }
        super.onDestroyImpl(context, view);
    }
}
