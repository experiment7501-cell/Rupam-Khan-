package com.jarvis.assistant;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.getcapacitor.BridgeActivity;
import com.getcapacitor.BridgeWebViewClient;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends BridgeActivity {
    private static final int PERMISSION_REQUEST_CODE = 9001;
    private Bitmap transparentVideoPoster;
    private final Handler keepAliveHandler = new Handler(Looper.getMainLooper());
    private volatile boolean isActivityInBackground = false;

    private final Runnable backgroundWebViewKeepAliveRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isActivityInBackground) return;
            if (shouldKeepWebViewAlive()) {
                resumeWebViewAndTimers();
                keepAliveHandler.postDelayed(this, 1600L);
            }
        }
    };

    public static boolean shouldKeepWebViewAlive() {
        if (JarvisVoiceService.isServiceRunning() || JarvisVoiceService.isKeepAliveRequested()) return true;
        if (JarvisScreenShareService.isRunning()) return true;
        JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
        return acc != null && acc.isAccessibilityStreamActive();
    }

    private void resumeWebViewAndTimers() {
        try {
            if (this.bridge != null && this.bridge.getWebView() != null) {
                WebView webView = this.bridge.getWebView();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
                }
                webView.onResume();
                webView.resumeTimers();
            }
        } catch (Exception ignored) {
        }
    }

    private void schedulePostBackgroundKeepAlive() {
        keepAliveHandler.removeCallbacks(backgroundWebViewKeepAliveRunnable);
        resumeWebViewAndTimers();
        // Android ViewRootImpl dispatches onWindowVisibilityChanged(View.GONE) AFTER onStop().
        // Re-assert WebView resume at +40ms, +180ms, +600ms, and then every 1600ms while backgrounded.
        keepAliveHandler.postDelayed(this::resumeWebViewAndTimers, 40L);
        keepAliveHandler.postDelayed(this::resumeWebViewAndTimers, 180L);
        keepAliveHandler.postDelayed(this::resumeWebViewAndTimers, 600L);
        keepAliveHandler.postDelayed(backgroundWebViewKeepAliveRunnable, 1600L);
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(JarvisAndroidAutomationPlugin.class);
        registerPlugin(com.jarvis.assistant.bridge.JarvisPhoneBridgePlugin.class);
        super.onCreate(savedInstanceState);
        com.jarvis.assistant.bridge.JarvisPhoneBridgeClient.getInstance(this).ensureBound();

        try {
            getWindow().setFlags(
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
            );
        } catch (Exception ignored) {
        }

        requestRuntimePermissionsIfNeeded();
        configureWebViewForHandsFree();
    }

    private void requestRuntimePermissionsIfNeeded() {
        List<String> permissionsNeeded = new ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            permissionsNeeded.add(Manifest.permission.RECORD_AUDIO);
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            permissionsNeeded.add(Manifest.permission.CAMERA);
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE)
                != PackageManager.PERMISSION_GRANTED) {
            permissionsNeeded.add(Manifest.permission.CALL_PHONE);
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
                != PackageManager.PERMISSION_GRANTED) {
            permissionsNeeded.add(Manifest.permission.READ_PHONE_STATE);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS)
                        != PackageManager.PERMISSION_GRANTED) {
            permissionsNeeded.add(Manifest.permission.ANSWER_PHONE_CALLS);
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG)
                != PackageManager.PERMISSION_GRANTED) {
            permissionsNeeded.add(Manifest.permission.READ_CALL_LOG);
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) {
            permissionsNeeded.add(Manifest.permission.READ_CONTACTS);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                permissionsNeeded.add(Manifest.permission.POST_NOTIFICATIONS);
            }
        }
        if (!permissionsNeeded.isEmpty()) {
            ActivityCompat.requestPermissions(
                this,
                permissionsNeeded.toArray(new String[0]),
                PERMISSION_REQUEST_CODE
            );
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != PERMISSION_REQUEST_CODE || permissions == null || grantResults == null) {
            return;
        }
        boolean micGranted = false;
        boolean phonePermGranted = false;
        for (int i = 0; i < permissions.length && i < grantResults.length; i++) {
            if (grantResults[i] != PackageManager.PERMISSION_GRANTED) continue;
            if (Manifest.permission.RECORD_AUDIO.equals(permissions[i])) {
                micGranted = true;
            }
            if (Manifest.permission.READ_PHONE_STATE.equals(permissions[i])
                    || Manifest.permission.ANSWER_PHONE_CALLS.equals(permissions[i])
                    || Manifest.permission.READ_CALL_LOG.equals(permissions[i])) {
                phonePermGranted = true;
            }
        }
        if (micGranted || phonePermGranted) {
            com.jarvis.assistant.autopilot.JarvisAutonomousCallService.ensureRunning(this);
        }
        if (micGranted && JarvisVoiceService.isKeepAliveRequested() && !JarvisVoiceService.isServiceRunning()) {
            try {
                Intent startIntent = JarvisVoiceService.buildPendingStartIntent(this);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(startIntent);
                } else {
                    startService(startIntent);
                }
            } catch (Exception ignored) {
            }
        }
    }

    private void configureWebViewForHandsFree() {
        try {
            if (this.bridge == null || this.bridge.getWebView() == null) return;
            WebView webView = this.bridge.getWebView();
            webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
            webView.setVerticalScrollBarEnabled(false);
            webView.setHorizontalScrollBarEnabled(false);
            webView.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
            webView.setVerticalFadingEdgeEnabled(false);
            webView.setHorizontalFadingEdgeEnabled(false);
            // Keep WebView on default window hardware acceleration (LAYER_TYPE_NONE);
            // forcing View.LAYER_TYPE_HARDWARE creates an offscreen FBO that corrupts Chromium's
            // text-insertion/selection handle alpha mask into an opaque square block.
            webView.setLayerType(View.LAYER_TYPE_NONE, null);
            int nightMask = getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            int initialSurface = (nightMask == android.content.res.Configuration.UI_MODE_NIGHT_YES)
                ? android.graphics.Color.parseColor("#191512")
                : android.graphics.Color.parseColor("#F6F2EA");
            webView.setBackgroundColor(initialSurface);
            if (getWindow() != null) {
                getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(initialSurface));
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
            }

            WebSettings settings = webView.getSettings();
            settings.setMediaPlaybackRequiresUserGesture(false);
            settings.setJavaScriptCanOpenWindowsAutomatically(true);
            settings.setDomStorageEnabled(true);
            settings.setDatabaseEnabled(true);
            settings.setCacheMode(WebSettings.LOAD_DEFAULT);
            // Responsive 1:1 device-width viewport scaling; avoid overview shrink gaps on fractional DPR displays
            settings.setUseWideViewPort(false);
            settings.setLoadWithOverviewMode(false);

            final WebChromeClient existingClient = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? webView.getWebChromeClient()
                : null;

            webView.setWebChromeClient(new WebChromeClient() {
                @Override
                public Bitmap getDefaultVideoPoster() {
                    if (transparentVideoPoster == null || transparentVideoPoster.isRecycled()) {
                        transparentVideoPoster = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
                    }
                    return transparentVideoPoster;
                }

                @Override
                public void onPermissionRequest(final PermissionRequest request) {
                    runOnUiThread(() -> {
                        try {
                            request.grant(request.getResources());
                        } catch (Exception ignored) {
                        }
                    });
                }

                @Override
                public void onPermissionRequestCanceled(PermissionRequest request) {
                    if (existingClient != null) {
                        existingClient.onPermissionRequestCanceled(request);
                    } else {
                        super.onPermissionRequestCanceled(request);
                    }
                }

                @Override
                public boolean onShowFileChooser(
                        WebView webViewArg,
                        ValueCallback<Uri[]> filePathCallback,
                        FileChooserParams fileChooserParams
                ) {
                    if (existingClient != null) {
                        return existingClient.onShowFileChooser(webViewArg, filePathCallback, fileChooserParams);
                    }
                    return super.onShowFileChooser(webViewArg, filePathCallback, fileChooserParams);
                }

                @Override
                public void onGeolocationPermissionsShowPrompt(
                        String origin,
                        GeolocationPermissions.Callback callback
                ) {
                    if (existingClient != null) {
                        existingClient.onGeolocationPermissionsShowPrompt(origin, callback);
                    } else {
                        callback.invoke(origin, true, false);
                    }
                }
            });

            // Intercept native Android intent:// and custom app deep-link schemes directly in the OS
            // without ever falling back to Chrome web versions.
            this.bridge.setWebViewClient(new BridgeWebViewClient(this.bridge) {
                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    Uri uri = request != null ? request.getUrl() : null;
                    if (uri != null && handleNativeSchemeUri(uri.toString())) {
                        return true;
                    }
                    return super.shouldOverrideUrlLoading(view, request);
                }

                @Override
                @SuppressWarnings("deprecation")
                public boolean shouldOverrideUrlLoading(WebView view, String url) {
                    if (url != null && handleNativeSchemeUri(url)) {
                        return true;
                    }
                    return super.shouldOverrideUrlLoading(view, url);
                }
            });
        } catch (Exception ignored) {
        }
    }

    private boolean handleNativeSchemeUri(String url) {
        if (url == null) return false;
        String lower = url.trim().toLowerCase();
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("capacitor://") || lower.startsWith("about:")) {
            return false;
        }
        try {
            Intent intent;
            if (lower.startsWith("intent:")) {
                intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                intent.removeExtra("browser_fallback_url");
            } else if (
                lower.startsWith("whatsapp:") ||
                lower.startsWith("vnd.youtube:") ||
                lower.startsWith("spotify:") ||
                lower.startsWith("instagram:") ||
                lower.startsWith("tg:") ||
                lower.startsWith("google.navigation:") ||
                lower.startsWith("geo:") ||
                lower.startsWith("tel:") ||
                lower.startsWith("smsto:") ||
                lower.startsWith("mailto:") ||
                lower.startsWith("market:")
            ) {
                intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            } else {
                return false;
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            return true;
        } catch (Exception ignored) {
            return true;
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        // Never destroy MainActivity on root back press when background voice or screen vision is running
        if (shouldKeepWebViewAlive()) {
            moveTaskToBack(true);
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onPause() {
        isActivityInBackground = true;
        super.onPause();
        if (shouldKeepWebViewAlive()) {
            schedulePostBackgroundKeepAlive();
        }
    }

    @Override
    public void onStop() {
        isActivityInBackground = true;
        super.onStop();
        if (shouldKeepWebViewAlive()) {
            schedulePostBackgroundKeepAlive();
        }
    }

    @Override
    public void onResume() {
        isActivityInBackground = false;
        keepAliveHandler.removeCallbacks(backgroundWebViewKeepAliveRunnable);
        super.onResume();
        resumeWebViewAndTimers();
    }

    @Override
    public void onDestroy() {
        isActivityInBackground = false;
        keepAliveHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
