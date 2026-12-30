package com.atakmap.android.reactive;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.annotation.RequiresApi;
import androidx.webkit.WebViewAssetLoader;

import com.atakmap.coremap.log.Log;

import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.Map;

/**
 * Serves the bundled assets and applies the {@link NavigationLock}. The clients of
 * ReactiveDropDown and ReactiveWebView extend it, so neither can go without the lock.
 */
class LockedWebViewClient extends WebViewClient {

    private final NavigationLock lock;
    private final WebViewAssetLoader assetLoader;

    LockedWebViewClient(NavigationLock lock, WebViewAssetLoader assetLoader) {
        this.lock = lock;
        this.assetLoader = assetLoader;
    }

    @RequiresApi(Build.VERSION_CODES.N)
    @Override
    public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        return lock.overridesUrl(request.getUrl().toString(), request.isForMainFrame(),
                request.hasGesture());
    }

    /**
     * What Android 5 and 6 call. It does not say whether the user tapped, so outside
     * links are refused there, nor which frame it is for, so data: and blob: get the
     * benefit of the doubt.
     */
    @Override
    public boolean shouldOverrideUrlLoading(WebView view, String url) {
        return lock.overridesUrl(url, false, false);
    }

    @Override
    public WebResourceResponse shouldInterceptRequest(WebView view,
            WebResourceRequest request) {
        if (lock.blocksRequest(request.getUrl().toString(), request.isForMainFrame(),
                request.getMethod(), request.getRequestHeaders())) {
            // No Content: the WebView stays on the page it has.
            return new WebResourceResponse("text/plain", "utf-8", 204, "No Content",
                    Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
        }
        WebResourceResponse response = assetLoader.shouldInterceptRequest(request.getUrl());
        if (response == null) return super.shouldInterceptRequest(view, request);
        // No data is the asset loader's 404.
        if (response.getData() != null) {
            Map<String, String> headers = lock.secureHeaders(response.getResponseHeaders());
            if (headers != null) response.setResponseHeaders(headers);
        }
        return response;
    }

    /** @param context what outside links are opened from */
    static NavigationLock.Host host(String tag, Context context) {
        return new NavigationLock.Host() {
            @Override
            public void openOutside(String url) {
                try {
                    context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                            .addCategory(Intent.CATEGORY_BROWSABLE)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (RuntimeException e) {
                    // No app for it, or one that refuses to be started from here.
                    Log.w(tag, "Could not open " + NavigationPolicy.describe(url)
                            + " in another app", e);
                }
            }

            @Override
            public void warn(String message) {
                Log.w(tag, message);
            }
        };
    }
}
