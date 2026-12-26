package com.jarvis.assistant;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import com.jarvis.assistant.automation.AccessibilityHealthState;
import com.jarvis.assistant.automation.AccessibilityServiceHealth;
import com.jarvis.assistant.context.ContextPrivacyFilter;
import com.jarvis.assistant.context.JarvisContextEngine;
import com.jarvis.assistant.context.RawScreenCapture;
import com.jarvis.assistant.context.ScreenTextItem;
import com.jarvis.assistant.vision.ScreenVisionGate;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Native Android AccessibilityService powering:
 * 1. Real-time Screen Vision: zero-popup API 30+ screen capture + full interactive UI tree
 *    inspection with exact pixel coordinates and bounding boxes so JARVIS sees before clicking.
 * 2. High-precision UI Automation: scored text/desc/id targeting, element-index click,
 *    coordinate tap, long-press, swipe/scroll, typing with clipboard fallback, and global nav.
 * 3. Hands-free multi-step flows for WhatsApp (by phone OR in-app contact search),
 *    Instagram DMs, and YouTube ad-aware video auto-play.
 */
public class JarvisAccessibilityService extends AccessibilityService {
    private static volatile JarvisAccessibilityService instance;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService screenshotExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "JarvisAccScreenshotWorker");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.setDaemon(true);
        return t;
    });
    private static final int MAX_INSPECT_DEPTH = 25;
    private static final int MAX_INSPECT_NODES = 300;
    private static final long EVENT_THROTTLE_MS = 200L;

    private final ExecutorService eventWorkerExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "JarvisAccEventWorker");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.setDaemon(true);
        return t;
    });
    private final ByteArrayOutputStream reusableScreenshotOut = new ByteArrayOutputStream(40 * 1024);
    private volatile long lastAccessibilityEventAtMs = 0L;
    private volatile boolean eventWorkerBusy = false;
    private volatile long lastWhatsAppEventAttemptMs = 0L;
    private volatile long lastTelegramEventAttemptMs = 0L;
    private volatile String lastStoryAppPackage = "";
    private long screenshotStartedAtMs = 0L;

    public static class ActionOutcome {
        public final boolean success;
        public final String message;
        public final String status;
        public final String matchedContact;
        public final String matchStage;
        public final List<String> candidates;

        public ActionOutcome(boolean success, String message) {
            this(success, message, success ? "sent" : "error", "", "", null);
        }

        public ActionOutcome(
            boolean success,
            String message,
            @Nullable String status,
            @Nullable String matchedContact,
            @Nullable String matchStage,
            @Nullable List<String> candidates
        ) {
            this.success = success;
            this.message = message != null ? message : "";
            this.status = status != null ? status : (success ? "sent" : "error");
            this.matchedContact = matchedContact != null ? matchedContact : "";
            this.matchStage = matchStage != null ? matchStage : "";
            this.candidates = candidates != null
                ? Collections.unmodifiableList(new ArrayList<>(candidates))
                : Collections.emptyList();
        }
    }

    public static class InspectedElement {
        public final int index;
        public final String text;
        public final String desc;
        public final String id;
        public final String role;
        public final boolean clickable;
        public final boolean editable;
        public final boolean scrollable;
        public final boolean checked;
        public final boolean focused;
        public final boolean password;
        public final int left;
        public final int top;
        public final int right;
        public final int bottom;
        public final int cx;
        public final int cy;

        public InspectedElement(
            int index,
            String text,
            String desc,
            String id,
            String role,
            boolean clickable,
            boolean editable,
            boolean scrollable,
            boolean checked,
            boolean focused,
            Rect bounds
        ) {
            this(index, text, desc, id, role, clickable, editable, scrollable, checked, focused, false, bounds);
        }

        public InspectedElement(
            int index,
            String text,
            String desc,
            String id,
            String role,
            boolean clickable,
            boolean editable,
            boolean scrollable,
            boolean checked,
            boolean focused,
            boolean password,
            Rect bounds
        ) {
            this.index = index;
            this.text = text;
            this.desc = desc;
            this.id = id;
            this.role = role;
            this.clickable = clickable;
            this.editable = editable;
            this.scrollable = scrollable;
            this.checked = checked;
            this.focused = focused;
            this.password = password;
            this.left = bounds.left;
            this.top = bounds.top;
            this.right = bounds.right;
            this.bottom = bounds.bottom;
            this.cx = bounds.centerX();
            this.cy = bounds.centerY();
        }
    }

    public static class ScreenSnapshot {
        public final String packageName;
        public final int screenWidth;
        public final int screenHeight;
        public final List<InspectedElement> elements;
        public final long capturedAtMs;

        public ScreenSnapshot(
            String packageName,
            int screenWidth,
            int screenHeight,
            List<InspectedElement> elements,
            long capturedAtMs
        ) {
            this.packageName = packageName;
            this.screenWidth = screenWidth;
            this.screenHeight = screenHeight;
            this.elements = elements;
            this.capturedAtMs = capturedAtMs;
        }
    }

    public interface ScreenshotCallback {
        void onResult(@Nullable String base64Jpeg, int screenWidth, int screenHeight, @Nullable String error);
    }

    public interface StreamFrameCallback {
        void onFrame(String base64Jpeg, int screenWidth, int screenHeight, String packageName, long timestampMs);
    }

    // Cached UI inspection snapshot for click_index targeting
    private volatile ScreenSnapshot lastSnapshot;

    // API 30+ Accessibility Screenshot throttle & cache
    private volatile String cachedScreenshotBase64;
    private volatile long lastScreenshotAtMs = 0L;
    private volatile boolean screenshotInFlight = false;

    // Continuous Accessibility Screen Vision stream state
    private volatile boolean streamActive = false;
    private volatile long streamIntervalMs = 1500L;
    private volatile StreamFrameCallback streamCallback;
    private final Runnable streamTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!streamActive) return;
            if (ScreenVisionGate.isPaused()) {
                mainHandler.postDelayed(streamTickRunnable, 280L);
                return;
            }
            captureScreenshotBase64((b64, w, h, err) -> {
                if (!streamActive) return;
                if (b64 != null && !b64.isEmpty() && !ScreenVisionGate.isPaused()) {
                    StreamFrameCallback cb = streamCallback;
                    if (cb != null) {
                        cb.onFrame(b64, w, h, getForegroundPackageName(), System.currentTimeMillis());
                    }
                }
                if (streamActive) {
                    mainHandler.postDelayed(streamTickRunnable, streamIntervalMs);
                }
            });
        }
    };

    // Armed WhatsApp auto-send / video-call state (direct phone chat OR in-app contact search fallback)
    private volatile boolean whatsAppAutoSendArmed = false;
    private volatile long whatsAppAutoSendExpiresAt = 0L;
    private volatile String whatsAppExpectedMessage = "";
    private volatile String whatsAppFallbackContact = "";
    private volatile String whatsAppCallMode = ""; // "" = send message, "video" = auto-tap Video Call
    private volatile int whatsAppSearchStage = 0; // 0 = direct/idle, 1 = need search click, 2 = typed search, 3 = chat opened
    private volatile boolean whatsAppTypedMessage = false;
    private volatile int whatsAppTypeAttemptCount = 0;
    private volatile int whatsAppSendAttemptCount = 0;
    private volatile long whatsAppTypedAtMs = 0L;
    private volatile long whatsAppSendClickedAtMs = 0L;
    private volatile boolean whatsAppVideoButtonClicked = false;
    private volatile boolean whatsAppCallMenuOpened = false;
    private volatile long whatsAppLastStepAtMs = 0L;
    private volatile long whatsAppVideoClickedAtMs = 0L;
    private final Runnable whatsAppSendPollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!whatsAppAutoSendArmed) return;
            if (System.currentTimeMillis() > whatsAppAutoSendExpiresAt) {
                whatsAppAutoSendArmed = false;
                whatsAppCallMode = "";
                return;
            }
            if (tryAdvanceWhatsAppFlow()) {
                whatsAppAutoSendArmed = false;
                whatsAppCallMode = "";
                return;
            }
            mainHandler.postDelayed(this, 180L);
        }
    };

    // Armed YouTube ad-aware, mini-player-safe, verified track-switching state
    private volatile boolean youTubeAutoPlayArmed = false;
    private volatile boolean youTubeAutoPlayConfirmed = false;
    private volatile boolean youTubeAutoPlayFinished = false;
    private volatile boolean youTubeBackAttempted = false;
    private volatile boolean youTubeSearchTypedAttempted = false;
    private volatile boolean youTubeCandidateTapped = false;
    private volatile long youTubeTappedAtMs = 0L;
    private volatile long youTubeAutoPlayExpiresAt = 0L;
    private volatile String youTubeTargetQuery = "";
    private volatile String youTubePreviousTitle = "";
    private volatile boolean youTubeAllowReplay = false;
    private volatile String youTubeLastPickedTitle = "";
    private final Runnable youTubePlayPollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!youTubeAutoPlayArmed) return;
            if (System.currentTimeMillis() > youTubeAutoPlayExpiresAt) {
                youTubeAutoPlayArmed = false;
                youTubeAutoPlayFinished = true;
                return;
            }
            if (tryClickYouTubeFirstVideo()) {
                youTubeAutoPlayArmed = false;
                youTubeAutoPlayFinished = true;
                return;
            }
            mainHandler.postDelayed(this, 200L);
        }
    };

    // Armed Instagram DM auto-send state
    private volatile boolean instagramAutoSendArmed = false;
    private volatile long instagramAutoSendExpiresAt = 0L;
    private volatile String instagramTargetMessage = "";
    private volatile String instagramTargetRecipient = "";
    private volatile int instagramSearchStage = 0; // 0 = profile/thread, 1 = open DM inbox, 2 = search recipient, 3 = pick thread
    private volatile boolean instagramTypedAlready = false;
    private final Runnable instagramSendPollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!instagramAutoSendArmed) return;
            if (System.currentTimeMillis() > instagramAutoSendExpiresAt) {
                instagramAutoSendArmed = false;
                return;
            }
            if (tryAdvanceInstagramDmFlow()) {
                instagramAutoSendArmed = false;
                return;
            }
            mainHandler.postDelayed(this, 200L);
        }
    };

    private static final String[] TELEGRAM_PACKAGES = new String[]{
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.thunderdog.challegram",
        "org.telegram.plus"
    };

    private static final String[] FACEBOOK_PACKAGES = new String[]{
        "com.facebook.katana",
        "com.facebook.lite"
    };

    // Armed Telegram auto-send state (open chat, tg://resolve profile/chat, visible chat/contact list, or in-app search)
    private volatile boolean telegramAutoSendArmed = false;
    private volatile long telegramAutoSendExpiresAt = 0L;
    private volatile String telegramExpectedMessage = "";
    private volatile String telegramFallbackContact = "";
    private volatile List<String> telegramCandidateNames = Collections.emptyList();
    private volatile int telegramCandidateSearchIdx = 0;
    private volatile int telegramSearchStage = 0; // 0 = direct/open chat, 1 = check visible list then search, 2 = pick result, 3 = chat opened
    private volatile int telegramTypeAttemptCount = 0;
    private volatile int telegramSendAttemptCount = 0;
    private volatile long telegramTypedAtMs = 0L;
    private volatile long telegramSendClickedAtMs = 0L;
    private volatile long telegramLastStepAtMs = 0L;
    private final Runnable telegramSendPollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!telegramAutoSendArmed) return;
            if (System.currentTimeMillis() > telegramAutoSendExpiresAt) {
                telegramAutoSendArmed = false;
                return;
            }
            if (tryAdvanceTelegramFlow()) {
                telegramAutoSendArmed = false;
                return;
            }
            mainHandler.postDelayed(this, 180L);
        }
    };

    public static JarvisAccessibilityService getInstance() {
        return instance;
    }

    public static boolean isConnected() {
        return instance != null && AccessibilityServiceHealth.isBound();
    }

    public static boolean isConnected(@Nullable Context ctx) {
        return AccessibilityServiceHealth.inspectHealthState(ctx) == AccessibilityHealthState.ACTIVE;
    }

    public static boolean canTakeNativeAccessibilityScreenshot() {
        return instance != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
    }

    public static boolean armWhatsAppAutoSend() {
        return armWhatsAppAutoSend("", "");
    }

    public static boolean armWhatsAppAutoSend(String expectedMessage, String fallbackContactName) {
        JarvisAccessibilityService svc = instance;
        if (svc == null) return false;
        svc.armWhatsAppAutoSendInternal(
            expectedMessage != null ? expectedMessage : "",
            fallbackContactName != null ? fallbackContactName : ""
        );
        return true;
    }

    public static boolean armWhatsAppVideoCall(String contactName, boolean directPhoneMode) {
        JarvisAccessibilityService svc = instance;
        if (svc == null) return false;
        svc.armWhatsAppVideoCallInternal(contactName != null ? contactName : "", directPhoneMode);
        return true;
    }

    public static boolean armYouTubeAutoPlay() {
        return armYouTubeAutoPlay("", "", false);
    }

    public static boolean armYouTubeAutoPlay(
        @Nullable String query,
        @Nullable String previousTitle,
        boolean allowReplay
    ) {
        JarvisAccessibilityService svc = instance;
        if (svc == null) return false;
        svc.armYouTubeAutoPlayInternal(
            query != null ? query : "",
            previousTitle != null ? previousTitle : "",
            allowReplay
        );
        return true;
    }

    public static boolean isYouTubeAutoPlayConfirmed() {
        JarvisAccessibilityService svc = instance;
        return svc != null && svc.youTubeAutoPlayConfirmed;
    }

    public static boolean isYouTubeAutoPlayFinished() {
        JarvisAccessibilityService svc = instance;
        return svc == null || svc.youTubeAutoPlayFinished;
    }

    public static String getLastYouTubePickedTitle() {
        JarvisAccessibilityService svc = instance;
        return svc != null && svc.youTubeLastPickedTitle != null ? svc.youTubeLastPickedTitle : "";
    }

    public static boolean armInstagramAutoSend(String message) {
        return armInstagramAutoSend(message, "");
    }

    public static boolean armInstagramAutoSend(String message, String recipientName) {
        JarvisAccessibilityService svc = instance;
        if (svc == null) return false;
        svc.armInstagramAutoSendInternal(
            message != null ? message : "",
            recipientName != null ? recipientName : ""
        );
        return true;
    }

    public static boolean armTelegramAutoSend(String expectedMessage, String fallbackContactName) {
        return armTelegramAutoSend(expectedMessage, fallbackContactName, null);
    }

    public static boolean armTelegramAutoSend(
        String expectedMessage,
        String fallbackContactName,
        @Nullable List<String> candidateNames
    ) {
        JarvisAccessibilityService svc = instance;
        if (svc == null) return false;
        svc.armTelegramAutoSendInternal(
            expectedMessage != null ? expectedMessage : "",
            fallbackContactName != null ? fallbackContactName : "",
            candidateNames
        );
        return true;
    }

    private void armWhatsAppAutoSendInternal(String expectedMessage, String fallbackContactName) {
        whatsAppCallMode = "";
        whatsAppAutoSendArmed = true;
        whatsAppExpectedMessage = expectedMessage.trim();
        whatsAppFallbackContact = fallbackContactName.trim();
        whatsAppTypedMessage = false;
        whatsAppTypeAttemptCount = 0;
        whatsAppSendAttemptCount = 0;
        whatsAppTypedAtMs = 0L;
        whatsAppSendClickedAtMs = 0L;
        whatsAppVideoButtonClicked = false;
        whatsAppCallMenuOpened = false;
        whatsAppLastStepAtMs = 0L;
        whatsAppVideoClickedAtMs = 0L;
        whatsAppSearchStage = whatsAppFallbackContact.isEmpty() ? 0 : 1;
        whatsAppAutoSendExpiresAt = System.currentTimeMillis() + (whatsAppFallbackContact.isEmpty() ? 12000L : 18500L);
        mainHandler.removeCallbacks(whatsAppSendPollRunnable);
        mainHandler.postDelayed(whatsAppSendPollRunnable, whatsAppFallbackContact.isEmpty() ? 280L : 480L);
    }

    private void armWhatsAppVideoCallInternal(String contactName, boolean directPhoneMode) {
        whatsAppCallMode = "video";
        whatsAppAutoSendArmed = true;
        whatsAppExpectedMessage = "";
        whatsAppFallbackContact = contactName.trim();
        whatsAppTypedMessage = false;
        whatsAppTypeAttemptCount = 0;
        whatsAppSendAttemptCount = 0;
        whatsAppTypedAtMs = 0L;
        whatsAppSendClickedAtMs = 0L;
        whatsAppVideoButtonClicked = false;
        whatsAppCallMenuOpened = false;
        whatsAppLastStepAtMs = 0L;
        whatsAppVideoClickedAtMs = 0L;
        boolean useSearch = !directPhoneMode && !whatsAppFallbackContact.isEmpty();
        whatsAppSearchStage = useSearch ? 1 : 0;
        whatsAppAutoSendExpiresAt = System.currentTimeMillis() + (useSearch ? 14000L : 9500L);
        mainHandler.removeCallbacks(whatsAppSendPollRunnable);
        mainHandler.postDelayed(whatsAppSendPollRunnable, useSearch ? 450L : 280L);
    }

    private void armYouTubeAutoPlayInternal(String query, String previousTitle, boolean allowReplay) {
        youTubeTargetQuery = query != null ? query.trim() : "";
        youTubePreviousTitle = previousTitle != null ? previousTitle.trim() : "";
        youTubeAllowReplay = allowReplay;
        youTubeLastPickedTitle = "";
        youTubeAutoPlayConfirmed = false;
        youTubeAutoPlayFinished = false;
        youTubeBackAttempted = false;
        youTubeSearchTypedAttempted = false;
        youTubeCandidateTapped = false;
        youTubeTappedAtMs = 0L;
        youTubeAutoPlayArmed = true;
        youTubeAutoPlayExpiresAt = System.currentTimeMillis() + 5000L;
        mainHandler.removeCallbacks(youTubePlayPollRunnable);
        mainHandler.postDelayed(youTubePlayPollRunnable, 350L);
    }

    private void armInstagramAutoSendInternal(String message, String recipientName) {
        instagramAutoSendArmed = true;
        instagramTargetMessage = message.trim();
        instagramTargetRecipient = recipientName != null ? recipientName.trim() : "";
        instagramSearchStage = instagramTargetRecipient.isEmpty() ? 0 : 1;
        instagramAutoSendExpiresAt = System.currentTimeMillis() + (instagramTargetRecipient.isEmpty() ? 10500L : 16500L);
        instagramTypedAlready = false;
        mainHandler.removeCallbacks(instagramSendPollRunnable);
        mainHandler.postDelayed(instagramSendPollRunnable, 450L);
    }

    private void armTelegramAutoSendInternal(String expectedMessage, String fallbackContactName) {
        armTelegramAutoSendInternal(expectedMessage, fallbackContactName, null);
    }

    private void armTelegramAutoSendInternal(
        String expectedMessage,
        String fallbackContactName,
        @Nullable List<String> candidateNames
    ) {
        telegramAutoSendArmed = true;
        telegramExpectedMessage = expectedMessage.trim();
        telegramFallbackContact = fallbackContactName.trim();
        telegramCandidateNames = buildJavaTelegramCandidates(telegramFallbackContact, candidateNames);
        telegramCandidateSearchIdx = 0;
        telegramTypeAttemptCount = 0;
        telegramSendAttemptCount = 0;
        telegramTypedAtMs = 0L;
        telegramSendClickedAtMs = 0L;
        telegramLastStepAtMs = 0L;
        telegramSearchStage = telegramFallbackContact.isEmpty() ? 0 : 1;
        telegramAutoSendExpiresAt = System.currentTimeMillis() + (telegramFallbackContact.isEmpty() ? 10500L : 18500L);
        mainHandler.removeCallbacks(telegramSendPollRunnable);
        mainHandler.postDelayed(telegramSendPollRunnable, telegramFallbackContact.isEmpty() ? 280L : 450L);
    }

    @Override
    public void onCreate() {
        try {
            super.onCreate();
        } catch (Throwable t) {
            AccessibilityServiceHealth.recordCrashDiagnostic(this, "onCreate", t);
        }
    }

    private android.content.BroadcastReceiver screenOffOverlayReceiver;

    @Override
    protected void onServiceConnected() {
        try {
            super.onServiceConnected();
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.ensureInitialized(getApplicationContext());
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                com.jarvis.assistant.diagnostics.FlightDomain.SYSTEM_HEALTH,
                com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                "A11Y_CONNECTED",
                "JarvisAccessibilityService connected in single app process"
            );
            instance = this;
            AccessibilityServiceHealth.markBound(true);
            AccessibilityServiceHealth.clearDiagnostic(this);
            JarvisContextEngine.onAccessibilityBound(getApplicationContext(), true);
            com.jarvis.assistant.overlay.SystemOverlayMicroPillController.attachService(this);
            if (screenOffOverlayReceiver == null) {
                screenOffOverlayReceiver = new android.content.BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        if (Intent.ACTION_SCREEN_OFF.equals(intent != null ? intent.getAction() : null)) {
                            com.jarvis.assistant.overlay.SystemOverlayMicroPillController.onScreenOff();
                            com.jarvis.assistant.diagnostics.MainThreadWatchdog.setScreenInteractive(false);
                            com.jarvis.assistant.diagnostics.OwnProcessLogcatCollector.setScreenInteractive(false);
                        }
                    }
                };
                android.content.IntentFilter filter = new android.content.IntentFilter(Intent.ACTION_SCREEN_OFF);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(screenOffOverlayReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    registerReceiver(screenOffOverlayReceiver, filter);
                }
            }
        } catch (Throwable t) {
            AccessibilityServiceHealth.recordCrashDiagnostic(this, "onServiceConnected", t);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        try {
            // Phase 1 Unified Context Engine: non-blocking O(1) signal; tree walk runs debounced (400 ms) off main thread.
            try {
                if (event != null) {
                    int evtType = event.getEventType();
                    CharSequence evtPkgSeq = event.getPackageName();
                    String evtPkg = evtPkgSeq != null ? evtPkgSeq.toString() : "";
                    boolean isTextChanged = evtType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED;
                    boolean isEditableSource = isTextChanged;
                    if (!isEditableSource && evtType == AccessibilityEvent.TYPE_VIEW_FOCUSED) {
                        CharSequence clsSeq = event.getClassName();
                        if (clsSeq != null && clsSeq.toString().toLowerCase(Locale.ROOT).contains("edittext")) {
                            isEditableSource = true;
                        }
                    }
                    JarvisContextEngine.onAccessibilityEventSignal(
                        getApplicationContext(),
                        evtType,
                        evtPkg,
                        isEditableSource,
                        isTextChanged,
                        this::captureLightweightContextScreen
                    );
                    // Strict YouTube-only auto-ad-skip lock: 0ms early-return for Chrome, Brave & every other app
                    if ("com.google.android.youtube".equals(evtPkg)) {
                        com.jarvis.assistant.youtube.YouTubeSmartController.handleAccessibilityEventForAutoAdSkip(
                            getApplicationContext(),
                            evtPkg,
                            this::getRootInActiveWindow,
                            System.currentTimeMillis()
                        );
                    }
                }
            } catch (Throwable ignored) {
                // Never interfere with Accessibility event pipeline
            }

            if (!whatsAppAutoSendArmed && !youTubeAutoPlayArmed && !instagramAutoSendArmed && !telegramAutoSendArmed) {
                return;
            }
            long now = System.currentTimeMillis();
            if ((now - lastAccessibilityEventAtMs) < EVENT_THROTTLE_MS) {
                return;
            }
            lastAccessibilityEventAtMs = now;

            if (whatsAppAutoSendArmed && now > whatsAppAutoSendExpiresAt) {
                whatsAppAutoSendArmed = false;
                whatsAppCallMode = "";
                mainHandler.removeCallbacks(whatsAppSendPollRunnable);
            }
            if (telegramAutoSendArmed && now > telegramAutoSendExpiresAt) {
                telegramAutoSendArmed = false;
                mainHandler.removeCallbacks(telegramSendPollRunnable);
            }
            if (youTubeAutoPlayArmed && now > youTubeAutoPlayExpiresAt) {
                youTubeAutoPlayArmed = false;
                mainHandler.removeCallbacks(youTubePlayPollRunnable);
            }
            if (instagramAutoSendArmed && now > instagramAutoSendExpiresAt) {
                instagramAutoSendArmed = false;
                mainHandler.removeCallbacks(instagramSendPollRunnable);
            }

            CharSequence pkgSeq = event != null ? event.getPackageName() : null;
            final String pkgStr = pkgSeq != null ? pkgSeq.toString() : "";
            if (pkgStr.isEmpty()) return;

            final boolean runWhatsApp = whatsAppAutoSendArmed
                && (whatsAppSearchStage == 0 || "video".equals(whatsAppCallMode))
                && (now - lastWhatsAppEventAttemptMs) >= EVENT_THROTTLE_MS
                && ("com.whatsapp".equals(pkgStr) || "com.whatsapp.w4b".equals(pkgStr));

            final boolean runTelegram = telegramAutoSendArmed
                && telegramSearchStage == 0
                && (now - lastTelegramEventAttemptMs) >= EVENT_THROTTLE_MS
                && isTelegramPackage(pkgStr);

            if (!runWhatsApp && !runTelegram) return;
            if (eventWorkerBusy || eventWorkerExecutor.isShutdown()) return;

            if (runWhatsApp) lastWhatsAppEventAttemptMs = now;
            if (runTelegram) lastTelegramEventAttemptMs = now;
            eventWorkerBusy = true;

            eventWorkerExecutor.execute(() -> {
                try {
                    if (runWhatsApp && whatsAppAutoSendArmed) {
                        if (tryAdvanceWhatsAppFlow()) {
                            whatsAppAutoSendArmed = false;
                            whatsAppCallMode = "";
                            mainHandler.removeCallbacks(whatsAppSendPollRunnable);
                        }
                    }
                    if (runTelegram && telegramAutoSendArmed) {
                        if (tryAdvanceTelegramFlow()) {
                            telegramAutoSendArmed = false;
                            mainHandler.removeCallbacks(telegramSendPollRunnable);
                        }
                    }
                } catch (Throwable t) {
                    AccessibilityServiceHealth.recordCrashDiagnostic(this, "onAccessibilityEventWorker", t);
                } finally {
                    eventWorkerBusy = false;
                }
            });
        } catch (Throwable t) {
            AccessibilityServiceHealth.recordCrashDiagnostic(this, "onAccessibilityEvent", t);
        }
    }

    // =========================================================================
    // Native Screen Vision: Screenshot Capture + Continuous Stream + UI Map
    // =========================================================================

    public boolean isAccessibilityStreamActive() {
        return streamActive;
    }

    public boolean startAccessibilityScreenStream(long intervalMs, StreamFrameCallback callback) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return false;
        }
        streamCallback = callback;
        streamIntervalMs = Math.max(1200L, Math.min(5000L, intervalMs));
        streamActive = true;
        ScreenVisionGate.setScreenVisionStreamActive(true);
        mainHandler.removeCallbacks(streamTickRunnable);
        mainHandler.postDelayed(streamTickRunnable, 120L);
        return true;
    }

    public void stopAccessibilityScreenStream() {
        streamActive = false;
        streamCallback = null;
        mainHandler.removeCallbacks(streamTickRunnable);
        ScreenVisionGate.setScreenVisionStreamActive(JarvisScreenShareService.isRunning());
    }

    public String getForegroundPackageName() {
        String selfPkg = getPackageName();
        try {
            List<AccessibilityWindowInfo> winList = getWindows();
            if (winList != null && !winList.isEmpty()) {
                String fallbackAppPkg = "";
                for (AccessibilityWindowInfo win : winList) {
                    if (win == null) continue;
                    if (win.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
                        continue;
                    }
                    if (win.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) {
                        continue;
                    }
                    AccessibilityNodeInfo root = win.getRoot();
                    if (root == null) continue;
                    String pkg = "";
                    try {
                        CharSequence seq = root.getPackageName();
                        pkg = seq != null ? seq.toString() : "";
                    } finally {
                        safeRecycle(root);
                    }
                    if (pkg.isEmpty()) continue;
                    if (selfPkg != null && selfPkg.equals(pkg)
                        && !com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks.isAppCurrentlyInForeground()) {
                        continue;
                    }
                    if (win.isActive() || win.isFocused()) {
                        return pkg;
                    }
                    if (fallbackAppPkg.isEmpty()) {
                        fallbackAppPkg = pkg;
                    }
                }
                if (!fallbackAppPkg.isEmpty()) {
                    return fallbackAppPkg;
                }
            }
        } catch (Throwable ignored) {
            // Fall through to rootInActiveWindow when getWindows() is unavailable
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return "";
        try {
            CharSequence pkg = root.getPackageName();
            return pkg != null ? pkg.toString() : "";
        } finally {
            safeRecycle(root);
        }
    }

    /**
     * Bounded, privacy-aware lightweight screen capture invoked strictly on
     * `JarvisContextEngine`'s background daemon thread (never on the main thread).
     */
    @Nullable
    private RawScreenCapture captureLightweightContextScreen() {
        if (ScreenVisionGate.isPaused()) {
            return null;
        }
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
        } catch (Throwable ignored) {
            return null;
        }
        if (root == null) return null;

        long now = System.currentTimeMillis();
        try {
            CharSequence pkgSeq = root.getPackageName();
            String pkg = pkgSeq != null ? pkgSeq.toString() : "";
            if (pkg.isEmpty()) return null;

            // Strict privacy shield: skip walking child nodes inside banking/UPI/auth apps
            if (ContextPrivacyFilter.isSensitivePackageOrApp(pkg, "")) {
                return new RawScreenCapture(
                    pkg,
                    "",
                    Collections.emptyList(),
                    "",
                    false,
                    false,
                    now
                );
            }

            int[] size = getRealScreenSize();
            int sw = Math.max(1, size[0]);
            int sh = Math.max(1, size[1]);
            boolean isMessaging = ContextPrivacyFilter.isMessagingAppPackage(pkg);

            List<ScreenTextItem> snippets = new ArrayList<>(22);
            String[] chatHeaderHolder = new String[]{""};
            boolean[] flags = new boolean[]{false, false}; // [0]=hasFocusedEditable, [1]=hasBottomComposer
            int[] visited = new int[]{0};
            Rect scratch = new Rect();

            collectLightweightContextNodes(
                root,
                root,
                sw,
                sh,
                isMessaging,
                snippets,
                chatHeaderHolder,
                flags,
                0,
                visited,
                scratch
            );

            boolean openThread = isMessaging && (flags[1] || flags[0] || !chatHeaderHolder[0].isEmpty());
            return new RawScreenCapture(
                pkg,
                "",
                snippets,
                chatHeaderHolder[0],
                flags[0],
                openThread,
                now
            );
        } catch (Throwable ignored) {
            return null;
        } finally {
            safeRecycle(root);
        }
    }

    private void collectLightweightContextNodes(
        AccessibilityNodeInfo node,
        AccessibilityNodeInfo root,
        int sw,
        int sh,
        boolean isMessaging,
        List<ScreenTextItem> snippets,
        String[] chatHeaderHolder,
        boolean[] flags,
        int depth,
        int[] visited,
        Rect scratch
    ) {
        if (node == null || depth > 14 || visited[0] >= 90) {
            return;
        }
        visited[0]++;

        try {
            if (node.isVisibleToUser()) {
                node.getBoundsInScreen(scratch);
                boolean onScreen =
                    scratch.width() >= 4 &&
                    scratch.height() >= 4 &&
                    scratch.right > 0 &&
                    scratch.bottom > 0 &&
                    scratch.left < sw &&
                    scratch.top < sh;

                if (onScreen) {
                    boolean editable = node.isEditable();
                    boolean focused = node.isFocused();
                    boolean isPassword = node.isPassword();
                    String shortId = extractShortId(node.getViewIdResourceName());
                    String shortIdLower = shortId.toLowerCase(Locale.ROOT);

                    if (editable && focused) {
                        flags[0] = true;
                    }
                    if (isMessaging && editable && scratch.top >= (int) (sh * 0.45f)) {
                        flags[1] = true;
                    }
                    if (isMessaging && !flags[1] && (
                        "entry".equals(shortIdLower) ||
                        "send".equals(shortIdLower) ||
                        "voice_note_btn".equals(shortIdLower) ||
                        shortIdLower.contains("composer_edittext") ||
                        shortIdLower.contains("compose_message") ||
                        shortIdLower.contains("message_edit_text")
                    )) {
                        flags[1] = true;
                    }

                    String txt = isPassword ? "" : cleanSnippet(node.getText(), 90);
                    String desc = isPassword ? "" : cleanSnippet(node.getContentDescription(), 90);

                    if (isMessaging && chatHeaderHolder[0].isEmpty() && !isPassword && !editable) {
                        boolean isKnownHeaderId =
                            "conversation_contact_name".equals(shortIdLower) ||
                            "header_title".equals(shortIdLower) ||
                            "thread_title".equals(shortIdLower) ||
                            "chat_title".equals(shortIdLower) ||
                            "peer_name".equals(shortIdLower) ||
                            "recipient_name".equals(shortIdLower) ||
                            "action_bar_title".equals(shortIdLower) ||
                            "toolbar_title".equals(shortIdLower) ||
                            "contact_name".equals(shortIdLower);
                        boolean inTopHeaderBand = scratch.top >= 0 && scratch.bottom <= (int) (sh * 0.16f);
                        if (isKnownHeaderId || inTopHeaderBand) {
                            String candidate = !txt.isEmpty() ? txt : (isKnownHeaderId ? desc : "");
                            if (isLikelyChatThreadHeaderTitle(candidate)) {
                                chatHeaderHolder[0] = candidate;
                            }
                        }
                    }

                    if (snippets.size() < 22) {
                        if (isPassword) {
                            snippets.add(new ScreenTextItem("", true, shortId, ""));
                        } else {
                            String chosen = !txt.isEmpty() ? txt : desc;
                            if (!chosen.isEmpty() && !(editable && isEditableNodeEffectivelyEmpty(node))) {
                                snippets.add(new ScreenTextItem(chosen, false, shortId, desc));
                            }
                        }
                    }
                }
            }

            int childCount = node.getChildCount();
            for (int i = 0; i < childCount && visited[0] < 90; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child == null) continue;
                try {
                    collectLightweightContextNodes(
                        child,
                        root,
                        sw,
                        sh,
                        isMessaging,
                        snippets,
                        chatHeaderHolder,
                        flags,
                        depth + 1,
                        visited,
                        scratch
                    );
                } finally {
                    safeRecycleIfNotRoot(child, root);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean isLikelyChatThreadHeaderTitle(@Nullable String raw) {
        if (raw == null) return false;
        String clean = raw.trim();
        if (clean.length() < 2 || clean.length() > 60) return false;
        String lower = clean.toLowerCase(Locale.ROOT);
        if (lower.equals("whatsapp") ||
            lower.equals("whatsapp business") ||
            lower.equals("instagram") ||
            lower.equals("telegram") ||
            lower.equals("messages") ||
            lower.equals("messenger") ||
            lower.equals("chats") ||
            lower.equals("direct") ||
            lower.equals("inbox") ||
            lower.equals("search") ||
            lower.equals("ask meta ai or search") ||
            lower.equals("calls") ||
            lower.equals("updates") ||
            lower.equals("status") ||
            lower.equals("communities") ||
            lower.equals("unread") ||
            lower.equals("all") ||
            lower.equals("groups") ||
            lower.equals("online") ||
            lower.equals("typing...") ||
            lower.equals("back") ||
            lower.equals("navigate up") ||
            lower.equals("more options") ||
            lower.equals("video call") ||
            lower.equals("voice call") ||
            lower.equals("audio call") ||
            lower.startsWith("last seen") ||
            lower.startsWith("active ")) {
            return false;
        }
        return true;
    }

    public int[] getRealScreenSize() {
        try {
            WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    android.view.WindowMetrics windowMetrics = wm.getMaximumWindowMetrics();
                    if (windowMetrics != null && windowMetrics.getBounds() != null) {
                        int mw = windowMetrics.getBounds().width();
                        int mh = windowMetrics.getBounds().height();
                        if (mw > 0 && mh > 0) {
                            return new int[]{mw, mh};
                        }
                    }
                }
                DisplayMetrics dm = new DisplayMetrics();
                if (wm.getDefaultDisplay() != null) {
                    wm.getDefaultDisplay().getRealMetrics(dm);
                    if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                        return new int[]{dm.widthPixels, dm.heightPixels};
                    }
                }
            }
        } catch (Exception ignored) {
        }
        DisplayMetrics fallback = getResources().getDisplayMetrics();
        return new int[]{Math.max(1, fallback.widthPixels), Math.max(1, fallback.heightPixels)};
    }

    public float getScreenDensity() {
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            if (dm != null && dm.density > 0f) {
                return dm.density;
            }
        } catch (Exception ignored) {
        }
        return 2.0f;
    }

    public void captureScreenshotBase64(@NonNull ScreenshotCallback callback) {
        captureScreenshotBase64(false, callback);
    }

    public void captureScreenshotBase64(boolean forceFresh, @NonNull ScreenshotCallback callback) {
        int[] screen = getRealScreenSize();
        int sw = screen[0];
        int sh = screen[1];

        if (!forceFresh && ScreenVisionGate.isPaused()) {
            callback.onResult(null, sw, sh, "Screen vision paused for automation");
            return;
        }

        // 1. If MediaProjection service already has a fresh frame (<1.8s), return it instantly
        String mpFrame = JarvisScreenShareService.getLatestFrameBase64(forceFresh ? 650L : 1800L);
        if (mpFrame != null && !mpFrame.isEmpty()) {
            callback.onResult(mpFrame, sw, sh, null);
            return;
        }

        // 2. Android 11+ (API 30+) zero-popup AccessibilityService.takeScreenshot()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            callback.onResult(null, sw, sh, "Accessibility screenshot requires Android 11+. Start Native Screen Share instead.");
            return;
        }

        long now = System.currentTimeMillis();
        long elapsedSinceLast = now - lastScreenshotAtMs;
        // Respect Android's 1-second takeScreenshot rate limit (minimum 1100ms guard):
        // - If !forceFresh, return fresh cache immediately.
        // - If forceFresh, wait out the remaining throttle on screenshotExecutor before capturing.
        if (!forceFresh && cachedScreenshotBase64 != null && elapsedSinceLast < 1100L) {
            callback.onResult(cachedScreenshotBase64, sw, sh, null);
            return;
        }

        if (screenshotInFlight && (now - screenshotStartedAtMs) < 3500L) {
            if (!forceFresh && cachedScreenshotBase64 != null) {
                callback.onResult(cachedScreenshotBase64, sw, sh, null);
            } else {
                screenshotExecutor.execute(() -> {
                    sleepQuietly(380L);
                    captureScreenshotBase64(forceFresh, callback);
                });
            }
            return;
        }

        if (elapsedSinceLast >= 0L && elapsedSinceLast < 1100L) {
            long waitMs = Math.min(1150L, 1120L - elapsedSinceLast);
            screenshotExecutor.execute(() -> {
                sleepQuietly(waitMs);
                captureScreenshotBase64(forceFresh, callback);
            });
            return;
        }

        captureScreenshotApi30(now, sw, sh, forceFresh, true, callback);
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private void captureScreenshotApi30(
        long now,
        int sw,
        int sh,
        boolean forceFresh,
        boolean allowRetryOnThrottle,
        @NonNull ScreenshotCallback callback
    ) {
        screenshotInFlight = true;
        screenshotStartedAtMs = now;
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                new TakeScreenshotCallback() {
                    @Override
                    public void onSuccess(@NonNull ScreenshotResult screenshotResult) {
                        screenshotInFlight = false;
                        HardwareBuffer hwBuffer = null;
                        Bitmap hwBitmap = null;
                        Bitmap softBitmap = null;
                        Bitmap scaledBitmap = null;
                        try {
                            hwBuffer = screenshotResult.getHardwareBuffer();
                            ColorSpace cs = screenshotResult.getColorSpace();
                            hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, cs);
                            if (hwBitmap == null) {
                                callback.onResult(forceFresh ? null : cachedScreenshotBase64, sw, sh, "Failed to wrap screen buffer");
                                return;
                            }
                            softBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false);
                            if (softBitmap == null) {
                                callback.onResult(forceFresh ? null : cachedScreenshotBase64, sw, sh, "Failed to copy screen bitmap");
                                return;
                            }
                            if (com.jarvis.assistant.automation.AndroidVisionSomEngine.Companion.isBitmapLikelyRedactedOrBlack(softBitmap)) {
                                com.jarvis.assistant.vision.VisionFrameArbitrator.reportSecureWindowBlackout(
                                    "Redacted/black FLAG_SECURE frame detected"
                                );
                                callback.onResult(null, sw, sh, "PRIVACY_SHIELD_SECURE_WINDOW");
                                return;
                            }

                            int bw = softBitmap.getWidth();
                            int bh = softBitmap.getHeight();
                            int maxDim = Math.max(bw, bh);
                            Bitmap encodeTarget = softBitmap;
                            if (maxDim > 720) {
                                float ratio = 720f / maxDim;
                                int nw = Math.max(160, Math.round(bw * ratio));
                                int nh = Math.max(160, Math.round(bh * ratio));
                                scaledBitmap = Bitmap.createScaledBitmap(softBitmap, nw, nh, true);
                                encodeTarget = scaledBitmap;
                            }

                            ByteArrayOutputStream jpegOut = new ByteArrayOutputStream(16_384);
                            encodeTarget.compress(Bitmap.CompressFormat.JPEG, 64, jpegOut);
                            String b64 = Base64.encodeToString(jpegOut.toByteArray(), Base64.NO_WRAP);

                            cachedScreenshotBase64 = b64;
                            lastScreenshotAtMs = System.currentTimeMillis();
                            callback.onResult(b64, sw, sh, null);
                        } catch (Throwable t) {
                            callback.onResult(forceFresh ? null : cachedScreenshotBase64, sw, sh, "Screenshot encode error: " + t.getMessage());
                        } finally {
                            if (scaledBitmap != null && !scaledBitmap.isRecycled()) scaledBitmap.recycle();
                            if (softBitmap != null && !softBitmap.isRecycled()) softBitmap.recycle();
                            if (hwBitmap != null && !hwBitmap.isRecycled()) hwBitmap.recycle();
                            if (hwBuffer != null) {
                                try {
                                    hwBuffer.close();
                                } catch (Exception ignored) {
                                }
                            }
                        }
                    }

                    @Override
                    public void onFailure(int errorCode) {
                        screenshotInFlight = false;
                        lastScreenshotAtMs = System.currentTimeMillis();
                        if (errorCode == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) {
                            com.jarvis.assistant.vision.VisionFrameArbitrator.reportSecureWindowBlackout(
                                "FLAG_SECURE window detected"
                            );
                            callback.onResult(null, sw, sh, "PRIVACY_SHIELD_SECURE_WINDOW");
                            return;
                        }
                        if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && allowRetryOnThrottle) {
                            screenshotExecutor.execute(() -> {
                                sleepQuietly(1120L);
                                captureScreenshotApi30(System.currentTimeMillis(), sw, sh, forceFresh, false, callback);
                            });
                            return;
                        }
                        if (!forceFresh && cachedScreenshotBase64 != null) {
                            callback.onResult(cachedScreenshotBase64, sw, sh, null);
                        } else {
                            callback.onResult(null, sw, sh, "Screenshot failed (code " + errorCode + ")");
                        }
                    }
                }
            );
        } catch (Throwable t) {
            screenshotInFlight = false;
            callback.onResult(forceFresh ? null : cachedScreenshotBase64, sw, sh, "takeScreenshot exception: " + t.getMessage());
        }
    }

    /**
     * Walks the live Android Accessibility tree and returns every visible, meaningful
     * UI element with its exact screen bounds and center (cx, cy) pixel coordinates.
     */
    public ScreenSnapshot inspectCurrentScreen() {
        int[] size = getRealScreenSize();
        int sw = size[0];
        int sh = size[1];
        List<InspectedElement> elements = new ArrayList<>();
        String pkg = "";

        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
        } catch (Throwable t) {
            AccessibilityServiceHealth.recordCrashDiagnostic(this, "inspectCurrentScreen.getRoot", t);
        }
        if (root != null) {
            try {
                CharSequence p = root.getPackageName();
                pkg = p != null ? p.toString() : "";
                int[] visitedCount = new int[]{0};
                collectVisibleElements(root, sw, sh, elements, 0, visitedCount, new Rect());
            } catch (Throwable t) {
                AccessibilityServiceHealth.recordCrashDiagnostic(this, "inspectCurrentScreen", t);
            } finally {
                safeRecycle(root);
            }
        }

        ScreenSnapshot snapshot = new ScreenSnapshot(
            pkg,
            sw,
            sh,
            Collections.unmodifiableList(elements),
            System.currentTimeMillis()
        );
        lastSnapshot = snapshot;
        return snapshot;
    }

    private void collectVisibleElements(
        AccessibilityNodeInfo node,
        int sw,
        int sh,
        List<InspectedElement> out,
        int depth,
        int[] visitedCount,
        Rect scratchBounds
    ) {
        if (node == null || out.size() >= 65 || depth > MAX_INSPECT_DEPTH || visitedCount[0] >= MAX_INSPECT_NODES) {
            return;
        }
        visitedCount[0]++;

        try {
            if (node.isVisibleToUser()) {
                node.getBoundsInScreen(scratchBounds);
                boolean onScreen =
                    scratchBounds.width() >= 8 &&
                    scratchBounds.height() >= 8 &&
                    scratchBounds.right > 0 &&
                    scratchBounds.bottom > 0 &&
                    scratchBounds.left < sw &&
                    scratchBounds.top < sh;

                if (onScreen) {
                    boolean clickable = node.isClickable();
                    boolean editable = node.isEditable();
                    boolean scrollable = node.isScrollable();
                    boolean isPassword = node.isPassword();
                    String rawTxt = isPassword ? "" : cleanSnippet(node.getText(), 90);
                    String desc = cleanSnippet(node.getContentDescription(), 90);
                    String shortId = extractShortId(node.getViewIdResourceName());
                    String shortIdLower = shortId.toLowerCase(Locale.ROOT);
                    // Never expose WhatsApp's send_container wrapper (its real child — voice_note_btn or send — is exposed directly)
                    boolean skipWrapper = "send_container".equals(shortIdLower);
                    // Do not expose placeholder hint text (e.g. "Message") as filled text on empty editable boxes
                    String txt = rawTxt;
                    if (!isPassword && editable && isEditableNodeEffectivelyEmpty(node)) {
                        txt = "";
                        if (desc.isEmpty()) {
                            String hintLabel = getEditableHintLabel(node);
                            desc = !hintLabel.isEmpty() ? "[empty input: " + hintLabel + "]" : "[empty input]";
                        }
                    } else if (shortIdLower.contains("voice_note") || shortIdLower.contains("audio_record")) {
                        if (desc.isEmpty()) {
                            desc = "Voice note mic (NOT text send)";
                        }
                    }
                    boolean meaningful = !skipWrapper && (clickable || editable || isPassword || !txt.isEmpty() || !desc.isEmpty());

                    if (meaningful && (!txt.isEmpty() || !desc.isEmpty() || editable || isPassword || (clickable && !shortId.isEmpty()))) {
                        // Avoid duplicate identical bounds + labels from wrapper containers
                        boolean duplicate = false;
                        int cx = scratchBounds.centerX();
                        int cy = scratchBounds.centerY();
                        for (int i = Math.max(0, out.size() - 6); i < out.size(); i++) {
                            InspectedElement prev = out.get(i);
                            if (Math.abs(prev.cx - cx) <= 6 &&
                                Math.abs(prev.cy - cy) <= 6 &&
                                prev.text.equals(txt) &&
                                prev.desc.equals(desc)) {
                                duplicate = true;
                                break;
                            }
                        }
                        if (!duplicate) {
                            out.add(new InspectedElement(
                                out.size() + 1,
                                txt,
                                desc,
                                shortId,
                                extractShortClass(node.getClassName()),
                                clickable,
                                editable,
                                scrollable,
                                node.isChecked(),
                                node.isFocused(),
                                isPassword,
                                scratchBounds
                            ));
                        }
                    }
                }
            }

            int childCount = node.getChildCount();
            for (int i = 0; i < childCount && out.size() < 65 && visitedCount[0] < MAX_INSPECT_NODES; i++) {
                AccessibilityNodeInfo child = null;
                try {
                    child = node.getChild(i);
                } catch (Throwable ignored) {
                }
                if (child != null) {
                    try {
                        collectVisibleElements(child, sw, sh, out, depth + 1, visitedCount, scratchBounds);
                    } finally {
                        safeRecycle(child);
                    }
                }
            }
        } catch (Throwable ignored) {
            // Stale/recycled node or cross-window SecurityException — skip node cleanly without crashing service.
        }
    }

    // =========================================================================
    // Precision Click / Tap / Long-Press / Swipe / Type / Search
    // =========================================================================

    public ActionOutcome clickByElementIndex(int index) {
        ScreenSnapshot snap = lastSnapshot;
        if (snap == null || (System.currentTimeMillis() - snap.capturedAtMs) > 35000L) {
            snap = inspectCurrentScreen();
        }
        if (index < 1 || index > snap.elements.size()) {
            return new ActionOutcome(false, "Element index #" + index + " is out of range (1-" + snap.elements.size() + ").");
        }
        InspectedElement target = snap.elements.get(index - 1);
        String label = !target.text.isEmpty() ? target.text : (!target.desc.isEmpty() ? target.desc : target.id);
        boolean tapped = trySemanticClickAtBounds(target.cx, target.cy, target.id, label);
        if (!tapped) {
            tapped = dispatchTapGesture(target.cx, target.cy, 65L);
        }
        return new ActionOutcome(
            tapped,
            tapped
                ? "Tapped element #" + index + " (\"" + label + "\") at (" + target.cx + ", " + target.cy + ")"
                : "Failed to tap element #" + index
        );
    }

    private boolean trySemanticClickAtBounds(int cx, int cy, @Nullable String shortId, @Nullable String label) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        try {
            if (shortId != null && !shortId.isEmpty()) {
                AccessibilityNodeInfo byId = findNodeByViewIdSuffix(root, ":id/" + shortId);
                if (byId != null) {
                    try {
                        Rect r = new Rect();
                        byId.getBoundsInScreen(r);
                        if (r.contains(cx, cy) && performClickOnNodeOrParent(byId)) {
                            return true;
                        }
                    } finally {
                        safeRecycleIfNotRoot(byId, root);
                    }
                }
            }
            if (label != null && !label.isEmpty()) {
                AccessibilityNodeInfo byLabel = findNodeByExactOrDesc(
                    root,
                    new String[]{label.trim().toLowerCase(Locale.ROOT)}
                );
                if (byLabel != null) {
                    try {
                        Rect r = new Rect();
                        byLabel.getBoundsInScreen(r);
                        if (r.contains(cx, cy) && performClickOnNodeOrParent(byLabel)) {
                            return true;
                        }
                    } finally {
                        safeRecycleIfNotRoot(byLabel, root);
                    }
                }
            }
            return false;
        } catch (Exception ignored) {
            return false;
        } finally {
            safeRecycle(root);
        }
    }

    public ActionOutcome tapAtCoordinates(float rawX, float rawY, boolean normalized1000) {
        int[] size = getRealScreenSize();
        int sw = size[0];
        int sh = size[1];
        float px = normalized1000 ? (rawX / 1000f) * sw : rawX;
        float py = normalized1000 ? (rawY / 1000f) * sh : rawY;
        float clampedX = Math.max(4f, Math.min(sw - 4f, px));
        float clampedY = Math.max(4f, Math.min(sh - 4f, py));
        boolean ok = dispatchTapGesture(clampedX, clampedY, 65L);
        return new ActionOutcome(
            ok,
            ok
                ? "Tapped screen at (" + Math.round(clampedX) + ", " + Math.round(clampedY) + ")"
                : "Coordinate tap failed"
        );
    }

    public ActionOutcome longPressAtCoordinates(float rawX, float rawY, boolean normalized1000) {
        int[] size = getRealScreenSize();
        int sw = size[0];
        int sh = size[1];
        float px = normalized1000 ? (rawX / 1000f) * sw : rawX;
        float py = normalized1000 ? (rawY / 1000f) * sh : rawY;
        float clampedX = Math.max(4f, Math.min(sw - 4f, px));
        float clampedY = Math.max(4f, Math.min(sh - 4f, py));
        boolean ok = dispatchTapGesture(clampedX, clampedY, 680L);
        return new ActionOutcome(
            ok,
            ok
                ? "Long-pressed at (" + Math.round(clampedX) + ", " + Math.round(clampedY) + ")"
                : "Long-press failed"
        );
    }

    public ActionOutcome longPressByText(String targetText) {
        if (targetText == null || targetText.trim().isEmpty()) {
            return new ActionOutcome(false, "Provide target label or coordinates for long_press.");
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return new ActionOutcome(false, "Active screen window is unavailable.");
        }
        int[] size = getRealScreenSize();
        BestMatch best = new BestMatch();
        try {
            scoreClickableCandidates(root, targetText.trim().toLowerCase(Locale.ROOT), size[0], size[1], best, 0, new Rect(), true);
            if (best.node != null && best.score > 0 && best.bounds != null) {
                boolean ok = dispatchTapGesture(best.bounds.centerX(), best.bounds.centerY(), 680L);
                if (!ok) {
                    ok = best.node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK);
                }
                String matchedName = !best.label.isEmpty() ? best.label : targetText.trim();
                return new ActionOutcome(ok, ok ? "Long-pressed \"" + matchedName + "\"" : "Long-press failed");
            }
            return new ActionOutcome(false, "Could not find \"" + targetText.trim() + "\" to long-press.");
        } finally {
            if (best.node != null && best.node != root) {
                safeRecycle(best.node);
            }
            safeRecycle(root);
        }
    }

    public ActionOutcome clickByTextDetailed(String targetText) {
        if (targetText == null || targetText.trim().isEmpty()) {
            return new ActionOutcome(false, "No target label provided to click.");
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return new ActionOutcome(false, "Active screen window is unavailable.");
        }

        int[] size = getRealScreenSize();
        int sw = size[0];
        int sh = size[1];
        String needle = targetText.trim().toLowerCase(Locale.ROOT);
        CharSequence rootPkgSeq = root.getPackageName();
        String rootPkg = rootPkgSeq != null ? rootPkgSeq.toString() : "";

        BestMatch best = new BestMatch();
        try {
            // Ironclad WhatsApp & Telegram Send guards: never let click("Send") match voice/video-note mic buttons
            if (isWhatsAppPackage(rootPkg) && isSendButtonIntent(needle)) {
                return clickWhatsAppSendButtonOutcome(root, rootPkg);
            }
            if (isTelegramPackage(rootPkg) && isSendButtonIntent(needle)) {
                return clickTelegramSendButtonOutcome(root, rootPkg);
            }

            scoreClickableCandidates(root, needle, sw, sh, best, 0, new Rect(), true);

            if (best.node != null && best.score > 0) {
                Rect r = best.bounds;
                boolean clicked = performClickOnNodeOrParent(best.node);
                if (!clicked && r != null && r.width() > 4 && r.height() > 4) {
                    clicked = dispatchTapGesture(r.centerX(), r.centerY(), 65L);
                }
                if (clicked) {
                    String matchedName = !best.label.isEmpty() ? best.label : targetText.trim();
                    String coordInfo = r != null ? " at (" + r.centerX() + ", " + r.centerY() + ")" : "";
                    return new ActionOutcome(true, "Clicked \"" + matchedName + "\"" + coordInfo);
                }
            }

            // Build helpful hint of visible clickable labels so AI doesn't guess blindly next
            ScreenSnapshot snap = inspectCurrentScreen();
            StringBuilder visible = new StringBuilder();
            int shown = 0;
            for (InspectedElement el : snap.elements) {
                if (!el.clickable && !el.editable) continue;
                String lbl = !el.text.isEmpty() ? el.text : el.desc;
                if (lbl.isEmpty()) continue;
                if (shown > 0) visible.append(", ");
                visible.append('"').append(lbl).append('"');
                shown++;
                if (shown >= 10) break;
            }
            String hint = shown > 0 ? " Visible buttons: " + visible : "";
            return new ActionOutcome(false, "Could not find \"" + targetText.trim() + "\" on screen." + hint);
        } finally {
            if (best.node != null && best.node != root) {
                safeRecycle(best.node);
            }
            safeRecycle(root);
        }
    }

    public boolean clickByText(String targetText) {
        return clickByTextDetailed(targetText).success;
    }

    private static class BestMatch {
        AccessibilityNodeInfo node = null;
        boolean ownsNode = false;
        int score = 0;
        String label = "";
        Rect bounds = null;
    }

    private void scoreClickableCandidates(
        AccessibilityNodeInfo node,
        String needle,
        int sw,
        int sh,
        BestMatch best,
        int depth,
        Rect scratchBounds,
        boolean isRoot
    ) {
        if (node == null || depth > 28) return;
        if (node.isVisibleToUser()) {
            node.getBoundsInScreen(scratchBounds);
            boolean onScreen =
                scratchBounds.width() >= 8 &&
                scratchBounds.height() >= 8 &&
                scratchBounds.right > 0 &&
                scratchBounds.bottom > 0 &&
                scratchBounds.left < sw &&
                scratchBounds.top < sh;

            if (onScreen) {
                String txt = node.getText() != null ? node.getText().toString().trim() : "";
                String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
                String shortId = extractShortId(node.getViewIdResourceName());
                String txtL = txt.toLowerCase(Locale.ROOT);
                String descL = desc.toLowerCase(Locale.ROOT);
                String idL = shortId.toLowerCase(Locale.ROOT);

                // Never let a "send" click target a voice-note / mic / record button
                // (e.g. WhatsApp's "Voice message. Hold to record, release to send")
                boolean blockedVoiceSendTrap = isSendButtonIntent(needle) && isVoiceOrMediaActionNode(node);

                int score = 0;
                String matchedLabel = !txt.isEmpty() ? txt : desc;

                if (!blockedVoiceSendTrap) {
                    if (txtL.equals(needle) || descL.equals(needle)) {
                        score = 130;
                    } else if (idL.equals(needle)) {
                        score = 95;
                        if (matchedLabel.isEmpty()) matchedLabel = shortId;
                    } else if ((!txtL.isEmpty() && txtL.startsWith(needle)) || (!descL.isEmpty() && descL.startsWith(needle))) {
                        score = 85;
                    } else if (containsWord(txtL, needle) || containsWord(descL, needle)) {
                        score = 72;
                    } else if ((!txtL.isEmpty() && txtL.contains(needle)) || (!descL.isEmpty() && descL.contains(needle))) {
                        score = 52;
                    } else if (!idL.isEmpty() && idL.contains(needle)) {
                        score = 35;
                        if (matchedLabel.isEmpty()) matchedLabel = shortId;
                    }
                }

                if (score > 0) {
                    if (node.isClickable()) score += 25;
                    else if (hasClickableAncestor(node, 4)) score += 15;
                    if (node.isEnabled()) score += 8;

                    // Prefer tighter interactive widgets over full-screen layout wrappers
                    if (scratchBounds.width() < (int) (sw * 0.96f) || scratchBounds.height() < (int) (sh * 0.85f)) {
                        score += 6;
                    }
                    // Slight preference for shorter label when both contain the needle
                    if (matchedLabel.length() <= needle.length() + 12) {
                        score += 8;
                    }

                    if (score > best.score) {
                        if (best.node != null && best.ownsNode) {
                            safeRecycle(best.node);
                        }
                        best.score = score;
                        best.node = node;
                        best.ownsNode = !isRoot;
                        best.label = cleanSnippet(matchedLabel, 50);
                        best.bounds = new Rect(scratchBounds);
                    }
                }
            }
        }

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                scoreClickableCandidates(child, needle, sw, sh, best, depth + 1, scratchBounds, false);
                if (best.node != child) {
                    safeRecycle(child);
                }
            }
        }
    }

    private boolean hasClickableAncestor(AccessibilityNodeInfo node, int maxDepth) {
        AccessibilityNodeInfo cur = node.getParent();
        int d = 0;
        while (cur != null && d < maxDepth) {
            boolean ok = cur.isClickable() && cur.isEnabled();
            if (ok) {
                safeRecycle(cur);
                return true;
            }
            AccessibilityNodeInfo next = cur.getParent();
            safeRecycle(cur);
            cur = next;
            d++;
        }
        if (cur != null) {
            safeRecycle(cur);
        }
        return false;
    }

    private boolean containsWord(String haystack, String needle) {
        if (haystack.isEmpty() || needle.isEmpty()) return false;
        int idx = haystack.indexOf(needle);
        if (idx < 0) return false;
        boolean leftOk = idx == 0 || !Character.isLetterOrDigit(haystack.charAt(idx - 1));
        int end = idx + needle.length();
        boolean rightOk = end >= haystack.length() || !Character.isLetterOrDigit(haystack.charAt(end));
        return leftOk && rightOk;
    }

    public boolean dispatchTapGesture(float x, float y, long durationMs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false;
        try {
            Path path = new Path();
            path.moveTo(x, y);
            GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0L, Math.max(40L, durationMs));
            return dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(), null, null);
        } catch (Exception ignored) {
            return false;
        }
    }

    // =========================================================================
    // WhatsApp Multi-Step Auto-Send (Phone Direct + In-App Contact Search)
    // =========================================================================

    private boolean tryAdvanceWhatsAppFlow() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        try {
            CharSequence rootPkg = root.getPackageName();
            if (rootPkg == null) return false;
            String pkg = rootPkg.toString();
            if (!"com.whatsapp".equals(pkg) && !"com.whatsapp.w4b".equals(pkg)) {
                return false;
            }

            long now = System.currentTimeMillis();

            // Stage 1..2: In-app contact search when no phone number was available
            if (whatsAppSearchStage == 1 && !whatsAppFallbackContact.isEmpty()) {
                // Check if search bar is already open
                AccessibilityNodeInfo searchEdit = findNodeByViewIdSuffix(root, ":id/search_src_text");
                if (searchEdit == null) {
                    searchEdit = findNodeByViewIdSuffix(root, ":id/search_input");
                }
                if (searchEdit != null && searchEdit.isVisibleToUser()) {
                    try {
                        if (setTextOnNodeWithFallback(searchEdit, whatsAppFallbackContact)) {
                            whatsAppSearchStage = 2;
                            whatsAppLastStepAtMs = now;
                        }
                    } finally {
                        safeRecycleIfNotRoot(searchEdit, root);
                    }
                    return false;
                }
                safeRecycleIfNotRoot(searchEdit, root);

                // Click Search icon on WhatsApp chats header
                AccessibilityNodeInfo searchBtn = findNodeByViewIdSuffix(root, ":id/menuitem_search");
                if (searchBtn == null) {
                    searchBtn = findNodeByExactOrDesc(root, new String[]{"search", "ask meta ai or search"});
                }
                if (searchBtn != null) {
                    try {
                        if ((now - whatsAppLastStepAtMs) >= 400L && performClickOnNodeOrParent(searchBtn)) {
                            whatsAppLastStepAtMs = now;
                        }
                    } finally {
                        safeRecycleIfNotRoot(searchBtn, root);
                    }
                    return false;
                }

                // If WhatsApp resumed inside an existing chat screen (for BOTH text messaging & video call):
                // either it's already the target contact's chat (jump to Stage 3), or back out to Chats list.
                AccessibilityNodeInfo titleNode = findNodeByViewIdSuffix(root, ":id/conversation_contact_name");
                if (titleNode != null) {
                    try {
                        if (titleNode.isVisibleToUser()) {
                            String titleText = titleNode.getText() != null
                                ? titleNode.getText().toString().trim().toLowerCase(Locale.ROOT)
                                : "";
                            String targetLower = whatsAppFallbackContact.toLowerCase(Locale.ROOT);
                            if (!titleText.isEmpty() && (titleText.equals(targetLower) || titleText.contains(targetLower))) {
                                whatsAppSearchStage = 3;
                                whatsAppLastStepAtMs = now;
                                return false;
                            }
                        }
                    } finally {
                        safeRecycleIfNotRoot(titleNode, root);
                    }
                }
                AccessibilityNodeInfo entryVisible = findNodeByViewIdSuffix(root, ":id/entry");
                boolean insideOtherChat = entryVisible != null && entryVisible.isVisibleToUser();
                safeRecycleIfNotRoot(entryVisible, root);
                if (insideOtherChat && (now - whatsAppLastStepAtMs) >= 650L) {
                    whatsAppLastStepAtMs = now;
                    AccessibilityNodeInfo backBtn = findNodeByViewIdSuffix(root, ":id/back");
                    boolean backedOut = false;
                    if (backBtn != null) {
                        try {
                            backedOut = performClickOnNodeOrParent(backBtn);
                        } finally {
                            safeRecycleIfNotRoot(backBtn, root);
                        }
                    }
                    if (!backedOut) {
                        performGlobalAction(GLOBAL_ACTION_BACK);
                    }
                }
                return false;
            }

            if (whatsAppSearchStage == 2 && !whatsAppFallbackContact.isEmpty()) {
                // Click matching contact/group chat row (avoiding left profile avatar)
                if ((now - whatsAppLastStepAtMs) < 420L) {
                    return false;
                }
                String needle = whatsAppFallbackContact.toLowerCase(Locale.ROOT);
                AccessibilityNodeInfo chatRow = findWhatsAppContactRow(root, pkg, needle);
                if (chatRow != null) {
                    try {
                        if (clickWhatsAppContactRowSafely(chatRow)) {
                            whatsAppSearchStage = 3;
                            whatsAppLastStepAtMs = now;
                        }
                    } finally {
                        safeRecycleIfNotRoot(chatRow, root);
                    }
                }
                return false;
            }

            // Video Call Mode: tap Video Call button and auto-confirm any WhatsApp dialog
            if ("video".equals(whatsAppCallMode)) {
                return tryAdvanceWhatsAppVideoCall(root, pkg);
            }

            // Direct chat or Stage 3 (chat opened): locate genuine WhatsApp message composer first
            AccessibilityNodeInfo entryBox = findWhatsAppComposerEntry(root, pkg);
            if (entryBox == null) {
                // If we accidentally landed on Contact Info / Profile screen (no composer), click "Message" to enter chat
                if ((now - whatsAppLastStepAtMs) >= 480L && tryEnterChatFromWhatsAppProfile(root, pkg)) {
                    whatsAppLastStepAtMs = now;
                    return false;
                }
                // If still transitioning on Chats/Search list after tapping a row, retry tapping the matching row
                if (whatsAppSearchStage == 3 && !whatsAppFallbackContact.isEmpty()
                        && isWhatsAppChatOrSearchList(root)
                        && (now - whatsAppLastStepAtMs) >= 1100L) {
                    AccessibilityNodeInfo retryRow = findWhatsAppContactRow(root, pkg, whatsAppFallbackContact.toLowerCase(Locale.ROOT));
                    if (retryRow != null) {
                        try {
                            if (clickWhatsAppContactRowSafely(retryRow)) {
                                whatsAppLastStepAtMs = now;
                            }
                        } finally {
                            safeRecycleIfNotRoot(retryRow, root);
                        }
                    }
                }
                // GOLDEN INVARIANT: Never attempt to click Send when no chat composer is visible
                return false;
            }

            try {
                // Extract ONLY real non-hint text (never treat placeholder "Message" as typed text!)
                String realText = getEffectiveEditableText(entryBox);

                // Post-send verification: if we already tapped verified Send and the box is now empty, we are 100% done!
                if (whatsAppSendClickedAtMs > 0L) {
                    if (realText.isEmpty()) {
                        return true;
                    }
                    if ((now - whatsAppSendClickedAtMs) < 950L) {
                        return false; // Wait for WhatsApp to clear the composer
                    }
                    // Send click didn't clear the box within 950ms — allow a retry if under cap
                    if (whatsAppSendAttemptCount >= 3) {
                        return false;
                    }
                    whatsAppSendClickedAtMs = 0L;
                }

                // Step A: If composer is empty, type the expected message using multi-strategy non-blocking retries.
                // NEVER fall through to click Send while the composer is empty!
                if (realText.isEmpty()) {
                    if (whatsAppExpectedMessage.isEmpty()) {
                        return false;
                    }
                    if (whatsAppTypedAtMs > 0L && (now - whatsAppTypedAtMs) < 380L) {
                        return false; // Wait for previous typing strategy to settle in WhatsApp's UI
                    }
                    if (whatsAppTypeAttemptCount >= 6) {
                        return false;
                    }
                    int attempt = whatsAppTypeAttemptCount++;
                    whatsAppTypedAtMs = now;
                    whatsAppTypedMessage = true;

                    if (attempt == 0) {
                        // Strategy 1: Semantic focus + ACTION_SET_TEXT
                        setTextViaActionOnly(entryBox, whatsAppExpectedMessage);
                    } else if (attempt == 1) {
                        // Strategy 2: Physical tap on composer center to wake OEM EditText focus, then next tick sets text
                        Rect entryRect = new Rect();
                        entryBox.getBoundsInScreen(entryRect);
                        if (entryRect.width() > 12 && entryRect.height() > 12) {
                            dispatchTapGesture(entryRect.centerX(), entryRect.centerY(), 55L);
                        } else {
                            entryBox.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                        }
                    } else if (attempt == 2) {
                        // Strategy 3: Retry ACTION_SET_TEXT now that touch focus is active
                        setTextViaActionOnly(entryBox, whatsAppExpectedMessage);
                    } else if (attempt == 3) {
                        // Strategy 4: Clipboard + ACTION_PASTE fallback
                        pasteTextIntoNode(entryBox, whatsAppExpectedMessage);
                    } else if (attempt == 4) {
                        // Strategy 5: Touch tap + focus again before final paste
                        Rect entryRect = new Rect();
                        entryBox.getBoundsInScreen(entryRect);
                        if (entryRect.width() > 12 && entryRect.height() > 12) {
                            dispatchTapGesture(entryRect.centerX(), entryRect.centerY(), 55L);
                        }
                    } else {
                        // Strategy 6: Final clipboard paste attempt
                        pasteTextIntoNode(entryBox, whatsAppExpectedMessage);
                    }
                    return false; // Always wait for next tick to verify text landed & Mic swapped -> Send
                }

                // Step B: Composer genuinely contains real non-hint text!
                // Wait >= 240ms after typing so WhatsApp finishes animating Voice Note -> Send button swap.
                if (whatsAppTypedAtMs > 0L && (now - whatsAppTypedAtMs) < 240L) {
                    return false;
                }

                // Step C: Click ONLY a verified genuine Send button (NEVER voice_note_btn or send_container!)
                if (clickWhatsAppSendButtonVerified(root, pkg, entryBox)) {
                    whatsAppSendClickedAtMs = now;
                    whatsAppSendAttemptCount++;
                    return false; // Verify composer cleared on next poll tick
                }
                return false;
            } finally {
                safeRecycleIfNotRoot(entryBox, root);
            }
        } catch (Exception ignored) {
            return false;
        } finally {
            safeRecycle(root);
        }
    }

    private boolean tryAdvanceWhatsAppVideoCall(AccessibilityNodeInfo root, String pkg) {
        long now = System.currentTimeMillis();

        // 1. If WhatsApp already transitioned into the live outgoing/ringing video call screen, disarm cleanly
        if (isWhatsAppActiveCallScreen(root, pkg)) {
            return true;
        }

        // 2. If WhatsApp shows an in-app "Start video call?" confirmation dialog, auto-tap "Call" immediately
        if (tryConfirmWhatsAppVideoDialog(root, pkg)) {
            whatsAppLastStepAtMs = now;
            return true;
        }

        AccessibilityNodeInfo entryBox = findNodeByViewIdSuffix(root, ":id/entry");
        boolean inChatScreen = entryBox != null && entryBox.isVisibleToUser();
        safeRecycleIfNotRoot(entryBox, root);

        // 3. Guard: wait long enough (2600ms) after tapping Video Call so delayed "Start video call?"
        // dialogs or camera/mic prompts are never skipped by premature disarming.
        if (whatsAppVideoButtonClicked
                && !inChatScreen
                && !isWhatsAppChatOrSearchList(root)
                && !hasWhatsAppConfirmationDialog(root)
                && (now - whatsAppVideoClickedAtMs) >= 2_600L) {
            return true;
        }

        // Guard: if still on WhatsApp Chats/Search list (transitioning after tapping a row), do not tap toolbar icons
        if (!inChatScreen && isWhatsAppChatOrSearchList(root)) {
            if (whatsAppSearchStage == 3 && !whatsAppFallbackContact.isEmpty() && (now - whatsAppLastStepAtMs) >= 1100L) {
                AccessibilityNodeInfo retryRow = findWhatsAppContactRow(root, pkg, whatsAppFallbackContact.toLowerCase(Locale.ROOT));
                if (retryRow != null) {
                    try {
                        if (performClickOnNodeOrParent(retryRow)) {
                            whatsAppLastStepAtMs = now;
                        }
                    } finally {
                        safeRecycleIfNotRoot(retryRow, root);
                    }
                }
            }
            return false;
        }

        // Rate-limit clicks so overlapping accessibility events and polling never double-tap
        if ((now - whatsAppLastStepAtMs) < 480L) {
            return false;
        }
        if (whatsAppVideoButtonClicked && (now - whatsAppVideoClickedAtMs) < 1400L) {
            return false;
        }

        // 4. Locate and tap the Video Call button (Chat toolbar, Contact Profile, or Call menu sheet)
        if (clickWhatsAppVideoCallButton(root, pkg, inChatScreen)) {
            whatsAppVideoButtonClicked = true;
            whatsAppVideoClickedAtMs = now;
            whatsAppLastStepAtMs = now;
            return false;
        }

        return false;
    }

    private boolean hasWhatsAppConfirmationDialog(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo cancelBtn = findNodeByExactOrDesc(root, new String[]{"cancel", "not now", "रद्द करें", "বাতিল"});
        if (cancelBtn != null) {
            safeRecycleIfNotRoot(cancelBtn, root);
            return true;
        }
        AccessibilityNodeInfo dialogBtn2 = findNodeByViewIdSuffix(root, "android:id/button2");
        if (dialogBtn2 != null) {
            safeRecycleIfNotRoot(dialogBtn2, root);
            return true;
        }
        return false;
    }

    private boolean isWhatsAppChatOrSearchList(AccessibilityNodeInfo root) {
        String[] listIds = new String[]{
            ":id/search_src_text",
            ":id/search_input",
            ":id/menuitem_search",
            ":id/conversations_row_contact_name"
        };
        for (String suffix : listIds) {
            AccessibilityNodeInfo found = findNodeByViewIdSuffix(root, suffix);
            if (found != null) {
                safeRecycleIfNotRoot(found, root);
                return true;
            }
        }
        return false;
    }

    private boolean isWhatsAppActiveCallScreen(AccessibilityNodeInfo root, String pkg) {
        AccessibilityNodeInfo entryBox = findNodeByViewIdSuffix(root, ":id/entry");
        boolean inChat = entryBox != null && entryBox.isVisibleToUser();
        safeRecycleIfNotRoot(entryBox, root);
        if (inChat) {
            return false;
        }
        String[] callScreenIds = new String[]{
            pkg + ":id/end_call_btn",
            pkg + ":id/call_end_button",
            pkg + ":id/voip_call_screen",
            pkg + ":id/mute_btn",
            pkg + ":id/toggle_video_btn",
            pkg + ":id/call_status",
            pkg + ":id/call_duration"
        };
        for (String viewId : callScreenIds) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(viewId);
            if (nodes != null) {
                boolean matched = false;
                for (AccessibilityNodeInfo n : nodes) {
                    if (n != null && n.isVisibleToUser()) {
                        matched = true;
                        break;
                    }
                }
                recycleNodeList(nodes, null, root);
                if (matched) return true;
            }
        }
        AccessibilityNodeInfo callStatusNode = findNodeByExactOrDesc(
            root,
            new String[]{"end call", "leave call", "calling…", "calling...", "ringing"}
        );
        if (callStatusNode != null) {
            safeRecycleIfNotRoot(callStatusNode, root);
            return true;
        }
        return false;
    }

    private boolean tryConfirmWhatsAppVideoDialog(AccessibilityNodeInfo root, String pkg) {
        // Check if this window actually looks like a WhatsApp confirmation dialog (Cancel button or video-call modal)
        boolean hasCancel = hasWhatsAppConfirmationDialog(root);
        if (!hasCancel && !whatsAppVideoButtonClicked) {
            return false;
        }

        // If we haven't clicked the video button yet, require explicit "video" cue before confirming a dialog
        if (!whatsAppVideoButtonClicked && !treeContainsAnyKeyword(root, new String[]{"video call", "start video", "वीडियो कॉल", "ভিডিও কল"})) {
            return false;
        }

        String[] positiveIds = new String[]{
            "android:id/button1",
            pkg + ":id/ok_btn",
            pkg + ":id/call_btn",
            pkg + ":id/positive_button",
            pkg + ":id/confirm_button",
            pkg + ":id/dialog_positive_button"
        };
        for (String viewId : positiveIds) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(viewId);
            if (nodes != null) {
                boolean clicked = false;
                for (AccessibilityNodeInfo n : nodes) {
                    if (n != null && n.isVisibleToUser() && n.isEnabled()) {
                        String txt = n.getText() != null ? n.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
                        if (txt.isEmpty() || txt.contains("call") || txt.contains("start") || txt.contains("continue") || txt.contains("कॉल") || txt.contains("কল")) {
                            if (performClickOnNodeOrParent(n)) {
                                clicked = true;
                                break;
                            }
                        }
                    }
                }
                recycleNodeList(nodes, null, root);
                if (clicked) return true;
            }
        }

        if (hasCancel) {
            AccessibilityNodeInfo confirmBtn = findNodeByExactOrDesc(root, new String[]{
                "call", "video call", "start", "start video call", "continue", "कॉल करें", "कॉल", "কল করুন"
            });
            if (confirmBtn != null) {
                try {
                    if (confirmBtn.isEnabled()) {
                        CharSequence cls = confirmBtn.getClassName();
                        String clsStr = cls != null ? cls.toString() : "";
                        if (clsStr.endsWith("Button") || confirmBtn.isClickable()) {
                            return performClickOnNodeOrParent(confirmBtn);
                        }
                    }
                } finally {
                    safeRecycleIfNotRoot(confirmBtn, root);
                }
            }
        }
        return false;
    }

    private boolean treeContainsAnyKeyword(AccessibilityNodeInfo node, String[] keywords) {
        if (node == null) return false;
        if (node.isVisibleToUser()) {
            String txt = node.getText() != null ? node.getText().toString().toLowerCase(Locale.ROOT) : "";
            String desc = node.getContentDescription() != null ? node.getContentDescription().toString().toLowerCase(Locale.ROOT) : "";
            for (String kw : keywords) {
                if (txt.contains(kw) || desc.contains(kw)) {
                    return true;
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean found = treeContainsAnyKeyword(child, keywords);
                safeRecycle(child);
                if (found) return true;
            }
        }
        return false;
    }

    private boolean clickWhatsAppVideoCallButton(AccessibilityNodeInfo root, String pkg, boolean inChatScreen) {
        int[] size = getRealScreenSize();
        int sw = size[0];
        int sh = size[1];

        // Pass 1: Known WhatsApp Video Call resource IDs (chat toolbar or contact profile screen)
        String[] videoCallIds = new String[]{
            pkg + ":id/video_call",
            pkg + ":id/menuitem_video_call",
            pkg + ":id/action_video_call",
            pkg + ":id/call_video",
            pkg + ":id/video_call_btn",
            pkg + ":id/video_call_button"
        };
        for (String viewId : videoCallIds) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(viewId);
            if (nodes != null) {
                boolean clicked = false;
                for (AccessibilityNodeInfo node : nodes) {
                    if (node != null && node.isVisibleToUser() && node.isEnabled()) {
                        String desc = node.getContentDescription() != null
                            ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT)
                            : "";
                        if (desc.contains("voice") || desc.contains("audio")) {
                            continue;
                        }
                        if (performClickOnNodeOrParent(node)) {
                            clicked = true;
                            break;
                        }
                        Rect r = new Rect();
                        node.getBoundsInScreen(r);
                        if (r.width() > 12 && r.height() > 12 && dispatchTapGesture(r.centerX(), r.centerY(), 60L)) {
                            clicked = true;
                            break;
                        }
                    }
                }
                recycleNodeList(nodes, null, root);
                if (clicked) return true;
            }
        }

        // Pass 2: Explicit "Video call" contentDescription or button label
        // When inside a chat (and no call sheet is open), restrict to the top toolbar so chat messages are never clicked.
        int maxAllowedTopPx = (inChatScreen && !whatsAppCallMenuOpened) ? (int) (sh * 0.28f) : (int) (sh * 0.92f);
        AccessibilityNodeInfo videoNode = findWhatsAppVideoCallNode(root, maxAllowedTopPx, !inChatScreen);
        if (videoNode != null) {
            try {
                if (performClickOnNodeOrParent(videoNode)) return true;
                Rect r = new Rect();
                videoNode.getBoundsInScreen(r);
                if (r.width() > 12 && r.height() > 12 && dispatchTapGesture(r.centerX(), r.centerY(), 60L)) {
                    return true;
                }
            } finally {
                safeRecycleIfNotRoot(videoNode, root);
            }
        }

        // Pass 3: Unified top-bar Call menu icon (some WhatsApp builds group Voice & Video under one Call sheet)
        if (inChatScreen && !whatsAppCallMenuOpened) {
            AccessibilityNodeInfo callMenuNode = findWhatsAppUnifiedCallMenuButton(root, pkg, sw, sh);
            if (callMenuNode != null) {
                try {
                    boolean clicked = performClickOnNodeOrParent(callMenuNode);
                    if (!clicked) {
                        Rect r = new Rect();
                        callMenuNode.getBoundsInScreen(r);
                        if (r.width() > 12 && r.height() > 12) {
                            clicked = dispatchTapGesture(r.centerX(), r.centerY(), 60L);
                        }
                    }
                    if (clicked) {
                        whatsAppCallMenuOpened = true;
                        whatsAppLastStepAtMs = System.currentTimeMillis();
                    }
                } finally {
                    safeRecycleIfNotRoot(callMenuNode, root);
                }
            }
        }
        return false;
    }

    private AccessibilityNodeInfo findWhatsAppVideoCallNode(
        AccessibilityNodeInfo node,
        int maxTopPx,
        boolean allowShortVideoLabel
    ) {
        if (node == null) return null;
        if (node.isVisibleToUser() && node.isEnabled()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.top >= 0 && r.top <= maxTopPx && r.width() > 12 && r.height() > 12) {
                String desc = node.getContentDescription() != null
                    ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT)
                    : "";
                String txt = node.getText() != null
                    ? node.getText().toString().trim().toLowerCase(Locale.ROOT)
                    : "";
                String combined = (!desc.isEmpty() ? desc : txt);
                if (!combined.isEmpty()
                    && combined.length() <= 45
                    && !combined.contains("voice")
                    && !combined.contains("audio")
                    && !combined.contains("missed")
                    && !combined.contains("ended")) {
                    boolean matchesVideoCall = combined.contains("video call")
                        || combined.contains("start video")
                        || combined.contains("वीडियो कॉल")
                        || combined.contains("ভিডিও কল")
                        || (allowShortVideoLabel && "video".equals(combined));
                    if (matchesVideoCall) {
                        return node;
                    }
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findWhatsAppVideoCallNode(child, maxTopPx, allowShortVideoLabel);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findWhatsAppUnifiedCallMenuButton(
        AccessibilityNodeInfo root,
        String pkg,
        int sw,
        int sh
    ) {
        int maxTopPx = (int) (sh * 0.25f);
        int minCenterX = (int) (sw * 0.45f);
        String[] callMenuIds = new String[]{
            pkg + ":id/menuitem_call",
            pkg + ":id/call_btn"
        };
        for (String viewId : callMenuIds) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(viewId);
            if (nodes != null) {
                AccessibilityNodeInfo matched = null;
                for (AccessibilityNodeInfo n : nodes) {
                    if (n != null && n.isVisibleToUser() && n.isEnabled()) {
                        Rect r = new Rect();
                        n.getBoundsInScreen(r);
                        if (r.top <= maxTopPx && r.centerX() >= minCenterX) {
                            matched = n;
                            break;
                        }
                    }
                }
                recycleNodeList(nodes, matched, root);
                if (matched != null) return matched;
            }
        }
        return findToolbarNodeByExactDesc(root, new String[]{"call"}, maxTopPx, minCenterX);
    }

    private AccessibilityNodeInfo findToolbarNodeByExactDesc(
        AccessibilityNodeInfo node,
        String[] targets,
        int maxTopPx,
        int minCenterX
    ) {
        if (node == null) return null;
        if (node.isVisibleToUser() && node.isEnabled()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.top <= maxTopPx && r.centerX() >= minCenterX) {
                String desc = node.getContentDescription() != null
                    ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT)
                    : "";
                for (String t : targets) {
                    if (t.equals(desc)) {
                        return node;
                    }
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findToolbarNodeByExactDesc(child, targets, maxTopPx, minCenterX);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findWhatsAppContactRow(AccessibilityNodeInfo root, String pkg, String needleLower) {
        String[] rowIds = new String[]{
            pkg + ":id/conversations_row_contact_name",
            pkg + ":id/contactpicker_row_name",
            pkg + ":id/result_list"
        };
        AccessibilityNodeInfo partialMatch = null;
        for (String id : rowIds) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(id);
            if (nodes != null) {
                AccessibilityNodeInfo exactMatch = null;
                for (AccessibilityNodeInfo n : nodes) {
                    if (n != null && n.isVisibleToUser()) {
                        String t = n.getText() != null ? n.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
                        if (!t.isEmpty()) {
                            if (t.equals(needleLower)) {
                                exactMatch = n;
                                break;
                            }
                            if (partialMatch == null && (t.contains(needleLower) || needleLower.contains(t))) {
                                partialMatch = n;
                            }
                        }
                    }
                }
                if (exactMatch != null) {
                    if (partialMatch != null && partialMatch != exactMatch) {
                        safeRecycleIfNotRoot(partialMatch, root);
                    }
                    recycleNodeList(nodes, exactMatch, root);
                    return exactMatch;
                }
                recycleNodeList(nodes, partialMatch, root);
            }
        }
        return partialMatch;
    }

    public static boolean isWhatsAppChatCurrentlyOpen() {
        JarvisAccessibilityService svc = instance;
        if (svc == null) return false;
        AccessibilityNodeInfo root = svc.getRootInActiveWindow();
        if (root == null) return false;
        try {
            CharSequence p = root.getPackageName();
            String pkg = p != null ? p.toString() : "";
            if (!isWhatsAppPackage(pkg)) return false;
            AccessibilityNodeInfo entry = svc.findWhatsAppComposerEntry(root, pkg);
            if (entry != null) {
                svc.safeRecycleIfNotRoot(entry, root);
                return true;
            }
            return false;
        } catch (Exception ignored) {
            return false;
        } finally {
            svc.safeRecycle(root);
        }
    }

    private static boolean isWhatsAppPackage(@Nullable String pkg) {
        return "com.whatsapp".equals(pkg) || "com.whatsapp.w4b".equals(pkg);
    }

    private static boolean isTelegramPackage(@Nullable String pkg) {
        if (pkg == null) return false;
        return "org.telegram.messenger".equals(pkg)
            || "org.telegram.messenger.web".equals(pkg)
            || "org.thunderdog.challegram".equals(pkg)
            || "org.telegram.plus".equals(pkg);
    }

    private static boolean isFacebookPackage(@Nullable String pkg) {
        if (pkg == null) return false;
        return "com.facebook.katana".equalsIgnoreCase(pkg)
            || "com.facebook.lite".equalsIgnoreCase(pkg);
    }

    public static boolean isFacebookChatCurrentlyOpen() {
        JarvisAccessibilityService svc = instance;
        if (svc == null) return false;
        AccessibilityNodeInfo root = svc.getRootInActiveWindow();
        if (root == null) return false;
        try {
            CharSequence p = root.getPackageName();
            String pkg = p != null ? p.toString() : "";
            if (!isFacebookPackage(pkg)) return false;
            AccessibilityNodeInfo entry = svc.findFacebookComposerEntry(root, pkg);
            if (entry != null) {
                svc.safeRecycleIfNotRoot(entry, root);
                return true;
            }
            return false;
        } catch (Exception ignored) {
            return false;
        } finally {
            svc.safeRecycle(root);
        }
    }

    public static boolean isFacebookChatOpenForRecipient(
        @Nullable String recipient,
        @Nullable List<String> candidateNames
    ) {
        JarvisAccessibilityService svc = instance;
        if (svc == null) return false;
        AccessibilityNodeInfo root = svc.getRootInActiveWindow();
        if (root == null) return false;
        try {
            CharSequence p = root.getPackageName();
            String pkg = p != null ? p.toString() : "";
            if (!isFacebookPackage(pkg)) return false;
            AccessibilityNodeInfo entry = svc.findFacebookComposerEntry(root, pkg);
            if (entry == null) return false;
            svc.safeRecycleIfNotRoot(entry, root);
            if (recipient == null || recipient.trim().isEmpty()) {
                return true;
            }
            List<String> candidates = buildJavaTelegramCandidates(recipient.trim(), candidateNames);
            return svc.findMatchingFacebookHeaderTitle(root, recipient.trim(), candidates) != null;
        } catch (Exception ignored) {
            return false;
        } finally {
            svc.safeRecycle(root);
        }
    }

    public static boolean isTelegramChatCurrentlyOpen() {
        JarvisAccessibilityService svc = instance;
        if (svc == null) return false;
        AccessibilityNodeInfo root = svc.getRootInActiveWindow();
        if (root == null) return false;
        try {
            CharSequence p = root.getPackageName();
            String pkg = p != null ? p.toString() : "";
            if (!isTelegramPackage(pkg)) return false;
            AccessibilityNodeInfo entry = svc.findTelegramComposerEntry(root, pkg);
            if (entry != null) {
                svc.safeRecycleIfNotRoot(entry, root);
                return true;
            }
            return false;
        } catch (Exception ignored) {
            return false;
        } finally {
            svc.safeRecycle(root);
        }
    }

    public static boolean isTelegramChatOpenForRecipient(@Nullable String recipient) {
        return isTelegramChatOpenForRecipient(recipient, null);
    }

    public static boolean isTelegramChatOpenForRecipient(
        @Nullable String recipient,
        @Nullable List<String> candidateNames
    ) {
        JarvisAccessibilityService svc = instance;
        if (svc == null) return false;
        AccessibilityNodeInfo root = svc.getRootInActiveWindow();
        if (root == null) return false;
        try {
            CharSequence p = root.getPackageName();
            String pkg = p != null ? p.toString() : "";
            if (!isTelegramPackage(pkg)) return false;
            AccessibilityNodeInfo entry = svc.findTelegramComposerEntry(root, pkg);
            if (entry == null) return false;
            svc.safeRecycleIfNotRoot(entry, root);
            if (recipient == null || recipient.trim().isEmpty()) {
                return true;
            }
            List<String> candidates = buildJavaTelegramCandidates(recipient.trim(), candidateNames);
            return svc.isTelegramChatHeaderMatching(root, recipient.trim(), candidates);
        } catch (Exception ignored) {
            return false;
        } finally {
            svc.safeRecycle(root);
        }
    }

    private static boolean isSendButtonIntent(@Nullable String needleLower) {
        if (needleLower == null) return false;
        String n = needleLower.trim().toLowerCase(Locale.ROOT);
        return "send".equals(n)
            || "send message".equals(n)
            || "send reply".equals(n)
            || "send button".equals(n)
            || "reply".equals(n)
            || "bhejein".equals(n)
            || "bhejo".equals(n)
            || "भेजें".equals(n)
            || "भेजो".equals(n)
            || "পাঠান".equals(n)
            || "পাঠাও".equals(n)
            || "enviar".equals(n)
            || "envoyer".equals(n)
            || "senden".equals(n)
            || "kirim".equals(n)
            || "إرسال".equals(n)
            || "بھیجیں".equals(n)
            || "पाठवा".equals(n)
            || "அனுப்பு".equals(n)
            || "పంపు".equals(n);
    }

    /**
     * Strictly detects voice-note / video-note / microphone / attachment / camera / emoji buttons
     * (including WhatsApp's send_container wrapper and "Hold to record, release to send" voice note button)
     * so text-send logic NEVER accidentally triggers voice recording on any phone or locale.
     */
    private boolean isVoiceOrMediaActionNode(@Nullable AccessibilityNodeInfo node) {
        if (node == null) return false;
        String shortId = extractShortId(node.getViewIdResourceName()).toLowerCase(Locale.ROOT);
        if (!shortId.isEmpty()) {
            if (shortId.equals("send_container")
                || shortId.contains("voice")
                || shortId.contains("audio")
                || shortId.contains("record")
                || shortId.contains("mic")
                || shortId.contains("ptt")
                || shortId.contains("camera")
                || shortId.contains("attach")
                || shortId.contains("emoji")
                || shortId.contains("sticker")
                || shortId.contains("gif")
                || shortId.contains("payment")
                || shortId.contains("video_note")) {
                return true;
            }
        }
        String desc = node.getContentDescription() != null
            ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT)
            : "";
        String txt = node.getText() != null
            ? node.getText().toString().trim().toLowerCase(Locale.ROOT)
            : "";
        if (containsVoiceOrMediaKeyword(desc) || containsVoiceOrMediaKeyword(txt)) {
            return true;
        }
        // Inspect direct children of small button wrappers (e.g. FrameLayout wrapping voice_note_btn)
        int childCount = Math.min(node.getChildCount(), 4);
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try {
                    if (child.isVisibleToUser()) {
                        String cId = extractShortId(child.getViewIdResourceName()).toLowerCase(Locale.ROOT);
                        String cDesc = child.getContentDescription() != null
                            ? child.getContentDescription().toString().trim().toLowerCase(Locale.ROOT)
                            : "";
                        if (cId.contains("voice") || cId.contains("record") || cId.contains("mic")
                            || cId.contains("ptt") || cId.contains("video_note")
                            || containsVoiceOrMediaKeyword(cDesc)) {
                            return true;
                        }
                    }
                } finally {
                    safeRecycle(child);
                }
            }
        }
        return false;
    }

    private static boolean containsVoiceOrMediaKeyword(String s) {
        if (s == null || s.isEmpty()) return false;
        return s.contains("voice")
            || s.contains("record")
            || s.contains("hold to")
            || s.contains("release to")
            || s.contains("microphone")
            || s.equals("mic")
            || s.contains(" mic")
            || s.contains("mic ")
            || s.contains("audio")
            || s.contains("video message")
            || s.contains("video note")
            || s.contains("switch to video")
            || s.contains("switch to voice")
            || s.contains("camera")
            || s.contains("attach")
            || s.contains("emoji")
            || s.contains("sticker")
            || s.contains("वॉइस")
            || s.contains("ध्वनि")
            || s.contains("रिकॉर्ड")
            || s.contains("ऑडियो")
            || s.contains("ভয়েস")
            || s.contains("রেকর্ড")
            || s.contains("অডিও")
            || s.contains("ভিডিও নোট")
            || s.contains("رسالة صوتية")
            || s.contains("nota de voz")
            || s.contains("mensaje de voz");
    }

    private static boolean isKnownEmptyComposerPlaceholder(String textLower) {
        if (textLower == null || textLower.isEmpty()) return true;
        String clean = textLower.replace("…", "").replace("...", "").trim();
        return clean.equals("message")
            || clean.equals("type a message")
            || clean.equals("write a message")
            || clean.equals("add a caption")
            || clean.equals("add a comment")
            || clean.equals("comment")
            || clean.equals("leave a comment")
            || clean.equals("broadcast")
            || clean.equals("channel message")
            || clean.equals("message (disappearing)")
            || clean.equals("reply")
            || clean.equals("type a reply")
            || clean.equals("send a message")
            || clean.equals("संदेश")
            || clean.equals("मैसेज")
            || clean.equals("मैसेज लिखें")
            || clean.equals("বার্তা")
            || clean.equals("মেসেজ")
            || clean.equals("মেসেজ লিখুন")
            || clean.equals("mensaje")
            || clean.equals("escribir un mensaje")
            || clean.equals("nachricht")
            || clean.equals("پیغام")
            || clean.equals("رسالة")
            || clean.equals("pesan")
            || clean.equals("ketik pesan");
    }

    private String getEditableHintLabel(@Nullable AccessibilityNodeInfo node) {
        if (node == null) return "";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.getHintText() != null) {
            return cleanSnippet(node.getHintText(), 40);
        }
        CharSequence raw = node.getText();
        return raw != null ? cleanSnippet(raw, 40) : "";
    }

    /**
     * Returns ONLY genuine user-typed text inside an editable node, returning "" whenever the node
     * is empty or merely showing its placeholder hint (e.g. WhatsApp's "Message" hint).
     */
    private String getEffectiveEditableText(@Nullable AccessibilityNodeInfo node) {
        if (node == null) return "";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                if (node.isShowingHintText()) {
                    return "";
                }
            } catch (Exception ignored) {
            }
        }
        CharSequence rawSeq = node.getText();
        if (rawSeq == null) return "";
        String raw = rawSeq.toString().trim();
        if (raw.isEmpty()) return "";

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                CharSequence hintSeq = node.getHintText();
                if (hintSeq != null) {
                    String hint = hintSeq.toString().trim();
                    if (!hint.isEmpty() && raw.equalsIgnoreCase(hint)) {
                        return "";
                    }
                }
            } catch (Exception ignored) {
            }
        }

        // Guard against Android builds/custom EditTexts that expose placeholder hint in getText()
        if (isKnownEmptyComposerPlaceholder(raw.toLowerCase(Locale.ROOT))) {
            // Only treat it as genuine text if the user literally asked to send that exact word
            if ((!whatsAppExpectedMessage.isEmpty() && raw.equalsIgnoreCase(whatsAppExpectedMessage.trim()))
                || (!telegramExpectedMessage.isEmpty() && raw.equalsIgnoreCase(telegramExpectedMessage.trim()))) {
                return raw;
            }
            return "";
        }
        return raw;
    }

    private boolean isEditableNodeEffectivelyEmpty(@Nullable AccessibilityNodeInfo node) {
        return getEffectiveEditableText(node).isEmpty();
    }

    /**
     * Finds the genuine WhatsApp chat composer EditText (never the top Search bar).
     */
    @Nullable
    private AccessibilityNodeInfo findWhatsAppComposerEntry(AccessibilityNodeInfo root, String pkg) {
        String[] entryIds = new String[]{
            pkg + ":id/entry",
            pkg + ":id/caption",
            pkg + ":id/message_entry"
        };
        for (String viewId : entryIds) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(viewId);
            if (nodes != null) {
                AccessibilityNodeInfo match = null;
                for (AccessibilityNodeInfo n : nodes) {
                    if (n != null && n.isVisibleToUser() && n.isEnabled()) {
                        Rect r = new Rect();
                        n.getBoundsInScreen(r);
                        if (r.width() > 24 && r.height() > 16) {
                            match = n;
                            break;
                        }
                    }
                }
                recycleNodeList(nodes, match, root);
                if (match != null) return match;
            }
        }

        // Fallback if WhatsApp renames :id/entry in a future build: editable field in lower portion, excluding search bars
        int[] size = getRealScreenSize();
        int minComposerY = (int) (size[1] * 0.25f);
        return findWhatsAppComposerFallbackRecursive(root, minComposerY);
    }

    @Nullable
    private AccessibilityNodeInfo findWhatsAppComposerFallbackRecursive(AccessibilityNodeInfo node, int minComposerY) {
        if (node == null) return null;
        if (node.isVisibleToUser() && node.isEditable() && node.isEnabled()) {
            String id = extractShortId(node.getViewIdResourceName()).toLowerCase(Locale.ROOT);
            if (!id.contains("search")) {
                Rect r = new Rect();
                node.getBoundsInScreen(r);
                if (r.top >= minComposerY && r.width() > 40 && r.height() > 16) {
                    String desc = node.getContentDescription() != null
                        ? node.getContentDescription().toString().toLowerCase(Locale.ROOT)
                        : "";
                    if (!desc.contains("search")) {
                        return node;
                    }
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findWhatsAppComposerFallbackRecursive(child, minComposerY);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private boolean isWhatsAppSearchField(@Nullable AccessibilityNodeInfo node) {
        if (node == null) return false;
        String id = extractShortId(node.getViewIdResourceName()).toLowerCase(Locale.ROOT);
        if (id.contains("search")) return true;
        String desc = node.getContentDescription() != null
            ? node.getContentDescription().toString().toLowerCase(Locale.ROOT)
            : "";
        if (desc.contains("search")) return true;
        String hint = getEditableHintLabel(node).toLowerCase(Locale.ROOT);
        return hint.contains("search") || hint.contains("meta ai");
    }

    private boolean isWhatsAppChatComposer(@Nullable AccessibilityNodeInfo node, @Nullable String pkg) {
        if (node == null || !isWhatsAppPackage(pkg)) return false;
        if (isWhatsAppSearchField(node)) return false;
        String id = extractShortId(node.getViewIdResourceName()).toLowerCase(Locale.ROOT);
        if (id.equals("entry") || id.equals("caption") || id.equals("message_entry")) {
            return true;
        }
        if (node.isEditable()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            int[] size = getRealScreenSize();
            return r.top >= (int) (size[1] * 0.25f);
        }
        return false;
    }

    /**
     * Clicks a WhatsApp contact row safely on the contact name/row body (never on the left profile photo avatar).
     */
    private boolean clickWhatsAppContactRowSafely(AccessibilityNodeInfo chatRow) {
        if (chatRow == null) return false;
        if (performClickOnNodeOrParent(chatRow)) {
            return true;
        }
        Rect r = new Rect();
        chatRow.getBoundsInScreen(r);
        if (r.width() > 20 && r.height() > 16) {
            // Bias slightly right of the left edge to avoid profile avatar popups
            float safeX = r.left + r.width() * 0.60f;
            float safeY = r.centerY();
            return dispatchTapGesture(safeX, safeY, 60L);
        }
        return false;
    }

    /**
     * If WhatsApp accidentally opened a Contact Info / Profile screen instead of the Chat conversation,
     * locate and tap the Contact Info "Message" action button to enter the chat cleanly.
     */
    private boolean tryEnterChatFromWhatsAppProfile(AccessibilityNodeInfo root, String pkg) {
        if (isWhatsAppChatOrSearchList(root)) {
            return false;
        }
        String[] profileMessageIds = new String[]{
            pkg + ":id/action_message",
            pkg + ":id/contact_info_message",
            pkg + ":id/message_button",
            pkg + ":id/chat_btn"
        };
        for (String viewId : profileMessageIds) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(viewId);
            if (nodes != null) {
                boolean clicked = false;
                for (AccessibilityNodeInfo n : nodes) {
                    if (n != null && n.isVisibleToUser() && n.isEnabled()) {
                        if (performClickOnNodeOrParent(n)) {
                            clicked = true;
                            break;
                        }
                    }
                }
                recycleNodeList(nodes, null, root);
                if (clicked) return true;
            }
        }

        // Only look for a Profile "Message" button if Profile markers (Audio/Video/Search/Mute/Encryption) exist
        if (treeContainsAnyKeyword(root, new String[]{"encryption", "mute notifications", "media, links", "block", "audio", "video"})) {
            AccessibilityNodeInfo msgBtn = findNodeByExactOrDesc(root, new String[]{
                "message", "chat", "संदेश", "मैसेज", "মেসেজ", "বার্তা"
            });
            if (msgBtn != null) {
                try {
                    if (!msgBtn.isEditable() && performClickOnNodeOrParent(msgBtn)) {
                        return true;
                    }
                } finally {
                    safeRecycleIfNotRoot(msgBtn, root);
                }
            }
        }
        return false;
    }

    /**
     * Checks whether WhatsApp's voice-note/mic button is currently visible at or overlapping the candidate bounds.
     * When true, WhatsApp is STILL in Voice Note mode and clicking that spot would activate voice recording!
     */
    private boolean isVoiceNoteButtonVisibleAtBounds(
        AccessibilityNodeInfo root,
        String pkg,
        @Nullable Rect candidateBounds
    ) {
        String[] voiceIds = new String[]{
            pkg + ":id/voice_note_btn",
            pkg + ":id/voice_note_button",
            pkg + ":id/audio_record_btn"
        };
        for (String viewId : voiceIds) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(viewId);
            if (nodes != null) {
                boolean visibleConflict = false;
                for (AccessibilityNodeInfo n : nodes) {
                    if (n != null && n.isVisibleToUser()) {
                        Rect vr = new Rect();
                        n.getBoundsInScreen(vr);
                        if (vr.width() > 8 && vr.height() > 8) {
                            if (candidateBounds == null || Rect.intersects(vr, candidateBounds)) {
                                visibleConflict = true;
                                break;
                            }
                        }
                    }
                }
                recycleNodeList(nodes, null, root);
                if (visibleConflict) return true;
            }
        }
        return false;
    }

    private boolean isAlignedWithComposer(@Nullable Rect candidateRect, @Nullable Rect entryRect, int screenHeight) {
        if (candidateRect == null || candidateRect.width() <= 12 || candidateRect.height() <= 12) {
            return false;
        }
        // Never click top app toolbar buttons
        int topToolbarGuard = (int) (screenHeight * 0.22f);
        if (candidateRect.top < topToolbarGuard) {
            return false;
        }
        if (entryRect != null && entryRect.width() > 20 && entryRect.height() > 16) {
            int maxVerticalDelta = Math.max(entryRect.height() * 2, (int) (screenHeight * 0.14f));
            if (Math.abs(candidateRect.centerY() - entryRect.centerY()) > maxVerticalDelta) {
                return false;
            }
        }
        return true;
    }

    private ActionOutcome clickWhatsAppSendButtonOutcome(AccessibilityNodeInfo root, String pkg) {
        AccessibilityNodeInfo entryBox = findWhatsAppComposerEntry(root, pkg);
        if (entryBox == null) {
            return new ActionOutcome(false, "WhatsApp chat message box is not visible on screen yet.");
        }
        try {
            String realText = getEffectiveEditableText(entryBox);
            if (realText.isEmpty()) {
                return new ActionOutcome(
                    false,
                    "WhatsApp message box is empty — blocked clicking Send so the voice-note microphone button is not pressed. Type the reply first."
                );
            }
            if (clickWhatsAppSendButtonVerified(root, pkg, entryBox)) {
                return new ActionOutcome(true, "Clicked verified WhatsApp Send button.");
            }
            return new ActionOutcome(
                false,
                "WhatsApp Send button is not ready yet (voice-note button protected)."
            );
        } finally {
            safeRecycleIfNotRoot(entryBox, root);
        }
    }

    private boolean clickWhatsAppSendButtonVerified(
        AccessibilityNodeInfo root,
        String pkg,
        @Nullable AccessibilityNodeInfo preFoundEntry
    ) {
        AccessibilityNodeInfo entryBox = preFoundEntry;
        boolean ownsEntry = false;
        if (entryBox == null) {
            entryBox = findWhatsAppComposerEntry(root, pkg);
            ownsEntry = (entryBox != null);
        }
        if (entryBox == null) {
            return false;
        }

        try {
            // HARD INVARIANT #1: Composer MUST contain genuine non-hint text before Send can EVER be clicked.
            if (isEditableNodeEffectivelyEmpty(entryBox)) {
                return false;
            }

            Rect entryRect = new Rect();
            entryBox.getBoundsInScreen(entryRect);
            int[] size = getRealScreenSize();
            int sh = size[1];

            // Pass 1 (Primary, language-independent): ONLY exact `:id/send` (NEVER `:id/send_container`!)
            List<AccessibilityNodeInfo> bySendId = root.findAccessibilityNodeInfosByViewId(pkg + ":id/send");
            if (bySendId != null) {
                boolean clicked = false;
                for (AccessibilityNodeInfo node : bySendId) {
                    if (node == null || !node.isVisibleToUser() || !node.isEnabled()) continue;
                    if (isVoiceOrMediaActionNode(node)) continue;
                    Rect r = new Rect();
                    node.getBoundsInScreen(r);
                    if (!isAlignedWithComposer(r, entryRect, sh)) continue;
                    // HARD INVARIANT #2: Never tap if voice_note_btn is still visibly occupying this spot!
                    if (isVoiceNoteButtonVisibleAtBounds(root, pkg, r)) continue;

                    if (node.isClickable() && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        clicked = true;
                        break;
                    }
                    if (performClickOnNodeOrParent(node)) {
                        clicked = true;
                        break;
                    }
                    if (dispatchTapGesture(r.centerX(), r.centerY(), 55L)) {
                        clicked = true;
                        break;
                    }
                }
                recycleNodeList(bySendId, null, root);
                if (clicked) return true;
            }

            // Pass 2 (Fallback if WhatsApp renames :id/send): Exact multilingual Send button aligned with composer
            AccessibilityNodeInfo sendDescNode = findWhatsAppSendNodeByDescription(root, entryRect, sh);
            if (sendDescNode != null) {
                try {
                    Rect r = new Rect();
                    sendDescNode.getBoundsInScreen(r);
                    if (!isVoiceOrMediaActionNode(sendDescNode) && !isVoiceNoteButtonVisibleAtBounds(root, pkg, r)) {
                        if (sendDescNode.isClickable() && sendDescNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            return true;
                        }
                        if (performClickOnNodeOrParent(sendDescNode)) {
                            return true;
                        }
                        if (r.width() > 12 && r.height() > 12) {
                            return dispatchTapGesture(r.centerX(), r.centerY(), 55L);
                        }
                    }
                } finally {
                    safeRecycleIfNotRoot(sendDescNode, root);
                }
            }
            return false;
        } finally {
            if (ownsEntry) {
                safeRecycleIfNotRoot(entryBox, root);
            }
        }
    }

    private AccessibilityNodeInfo findWhatsAppSendNodeByDescription(
        AccessibilityNodeInfo node,
        @Nullable Rect entryRect,
        int screenHeight
    ) {
        if (node == null) return null;
        if (node.isVisibleToUser() && node.isEnabled() && !node.isEditable() && !isVoiceOrMediaActionNode(node)) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (isAlignedWithComposer(r, entryRect, screenHeight)) {
                CharSequence desc = node.getContentDescription();
                if (desc != null) {
                    String d = desc.toString().trim().toLowerCase(Locale.ROOT);
                    if ("send".equals(d)
                        || "send message".equals(d)
                        || "bhejein".equals(d)
                        || "भेजें".equals(d)
                        || "পাঠান".equals(d)
                        || "enviar".equals(d)
                        || "envoyer".equals(d)
                        || "senden".equals(d)
                        || "kirim".equals(d)
                        || "إرسال".equals(d)
                        || "بھیجیں".equals(d)
                        || "पाठवा".equals(d)
                        || "அனுப்பு".equals(d)
                        || "పంపు".equals(d)) {
                        return node;
                    }
                }
                String resId = node.getViewIdResourceName();
                if (resId != null && resId.toLowerCase(Locale.ROOT).endsWith(":id/send")) {
                    return node;
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findWhatsAppSendNodeByDescription(child, entryRect, screenHeight);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    // =========================================================================
    // Telegram Native Multi-Step Auto-Send, Open-Chat Reply & Notification Reply
    // =========================================================================

    private boolean isTelegramSearchField(@Nullable AccessibilityNodeInfo node) {
        if (node == null) return false;
        String id = extractShortId(node.getViewIdResourceName()).toLowerCase(Locale.ROOT);
        if (id.contains("search")) return true;
        String desc = node.getContentDescription() != null
            ? node.getContentDescription().toString().toLowerCase(Locale.ROOT)
            : "";
        if (desc.contains("search")) return true;
        String hint = getEditableHintLabel(node).toLowerCase(Locale.ROOT);
        if (hint.contains("search") || hint.contains("खोज") || hint.contains("সার্চ")) {
            return true;
        }
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        int[] size = getRealScreenSize();
        return r.top < (int) (size[1] * 0.22f) && r.bottom < (int) (size[1] * 0.28f);
    }

    private boolean isTelegramChatComposer(@Nullable AccessibilityNodeInfo node, @Nullable String pkg) {
        if (node == null || !isTelegramPackage(pkg) || !node.isEditable()) return false;
        if (isTelegramSearchField(node)) return false;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        int[] size = getRealScreenSize();
        return r.top >= (int) (size[1] * 0.25f) && r.width() > 40 && r.height() > 16;
    }

    @Nullable
    private AccessibilityNodeInfo findTelegramComposerEntry(AccessibilityNodeInfo root, String pkg) {
        if (root == null) return null;
        String[] candidateIds = new String[]{
            pkg + ":id/chat_input",
            pkg + ":id/input",
            pkg + ":id/message_input",
            pkg + ":id/edit_text"
        };
        for (String viewId : candidateIds) {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(viewId);
            if (nodes != null) {
                AccessibilityNodeInfo match = null;
                for (AccessibilityNodeInfo n : nodes) {
                    if (n != null && n.isVisibleToUser() && n.isEditable() && n.isEnabled() && !isTelegramSearchField(n)) {
                        Rect r = new Rect();
                        n.getBoundsInScreen(r);
                        if (r.width() > 40 && r.height() > 16) {
                            match = n;
                            break;
                        }
                    }
                }
                recycleNodeList(nodes, match, root);
                if (match != null) return match;
            }
        }
        int[] size = getRealScreenSize();
        int minComposerY = (int) (size[1] * 0.25f);
        return findTelegramComposerRecursive(root, minComposerY);
    }

    @Nullable
    private AccessibilityNodeInfo findTelegramComposerRecursive(AccessibilityNodeInfo node, int minComposerY) {
        if (node == null) return null;
        AccessibilityNodeInfo bestMatch = null;
        int bestTop = -1;
        if (node.isVisibleToUser() && node.isEditable() && node.isEnabled() && !isTelegramSearchField(node)) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.top >= minComposerY && r.width() > 40 && r.height() > 16) {
                bestMatch = node;
                bestTop = r.top;
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo sub = findTelegramComposerRecursive(child, minComposerY);
                if (sub != null) {
                    Rect sr = new Rect();
                    sub.getBoundsInScreen(sr);
                    if (bestMatch == null || sr.top > bestTop) {
                        safeRecycleIfNotRoot(bestMatch, node);
                        bestMatch = sub;
                        bestTop = sr.top;
                    } else if (sub != child) {
                        safeRecycle(sub);
                    }
                }
                if (bestMatch != child) {
                    safeRecycle(child);
                }
            }
        }
        return bestMatch;
    }

    @Nullable
    private AccessibilityNodeInfo findTelegramSearchInput(AccessibilityNodeInfo root) {
        if (root == null) return null;
        int[] size = getRealScreenSize();
        int maxTopY = (int) (size[1] * 0.24f);
        return findTelegramSearchInputRecursive(root, maxTopY);
    }

    @Nullable
    private AccessibilityNodeInfo findTelegramSearchInputRecursive(AccessibilityNodeInfo node, int maxTopY) {
        if (node == null) return null;
        if (node.isVisibleToUser() && node.isEditable() && node.isEnabled()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.top <= maxTopY || isTelegramSearchField(node)) {
                return node;
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findTelegramSearchInputRecursive(child, maxTopY);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private boolean isTelegramNonSendComposerAction(@Nullable AccessibilityNodeInfo node) {
        if (node == null) return false;
        String shortId = extractShortId(node.getViewIdResourceName()).toLowerCase(Locale.ROOT);
        if (shortId.contains("emoji") || shortId.contains("sticker") || shortId.contains("gif")
            || shortId.contains("attach") || shortId.contains("bot") || shortId.contains("gift")
            || shortId.contains("schedule") || shortId.contains("command") || shortId.contains("timer")
            || shortId.contains("mic") || shortId.contains("voice") || shortId.contains("video")) {
            return true;
        }
        String desc = node.getContentDescription() != null
            ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT)
            : "";
        return desc.contains("emoji")
            || desc.contains("sticker")
            || desc.contains("attach")
            || desc.contains("media")
            || desc.contains("bot command")
            || desc.contains("gift")
            || desc.contains("scheduled")
            || desc.contains("silent")
            || desc.contains("clear");
    }

    @Nullable
    private AccessibilityNodeInfo findTelegramSendByLabelOrId(
        AccessibilityNodeInfo node,
        @Nullable Rect entryRect,
        int screenHeight
    ) {
        if (node == null) return null;
        if (node.isVisibleToUser() && node.isEnabled() && !node.isEditable()
            && !isVoiceOrMediaActionNode(node) && !isTelegramNonSendComposerAction(node)) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (isAlignedWithComposer(r, entryRect, screenHeight)) {
                CharSequence desc = node.getContentDescription();
                if (desc != null) {
                    String d = desc.toString().trim().toLowerCase(Locale.ROOT);
                    if ("send".equals(d)
                        || "send message".equals(d)
                        || "bhejein".equals(d)
                        || "भेजें".equals(d)
                        || "পাঠান".equals(d)
                        || "enviar".equals(d)
                        || "envoyer".equals(d)
                        || "senden".equals(d)
                        || "kirim".equals(d)
                        || "إرسال".equals(d)
                        || "بھیجیں".equals(d)
                        || "पाठवा".equals(d)
                        || "அனுப்பு".equals(d)
                        || "పంపు".equals(d)
                        || (d.startsWith("send") && !d.contains("voice") && !d.contains("video") && !d.contains("audio"))) {
                        return node;
                    }
                }
                String resId = node.getViewIdResourceName();
                if (resId != null) {
                    String lowerId = resId.toLowerCase(Locale.ROOT);
                    if (lowerId.endsWith(":id/send") || lowerId.endsWith(":id/send_button") || lowerId.endsWith(":id/btn_send")) {
                        return node;
                    }
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findTelegramSendByLabelOrId(child, entryRect, screenHeight);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    @Nullable
    private AccessibilityNodeInfo findTelegramRightAlignedSendFallback(
        AccessibilityNodeInfo node,
        Rect entryRect,
        int screenWidth,
        int screenHeight
    ) {
        if (node == null) return null;
        if (node.isVisibleToUser() && node.isEnabled() && !node.isEditable() && node.isClickable()
            && !isVoiceOrMediaActionNode(node) && !isTelegramNonSendComposerAction(node)) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            int maxHeight = Math.max(entryRect.height() * 2 + 24, (int) (screenHeight * 0.12f));
            if (isAlignedWithComposer(r, entryRect, screenHeight)
                && r.left >= entryRect.right - 28
                && r.right >= (int) (screenWidth * 0.78f)
                && r.width() <= (int) (screenWidth * 0.25f)
                && r.height() <= maxHeight) {
                return node;
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findTelegramRightAlignedSendFallback(child, entryRect, screenWidth, screenHeight);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private boolean clickTelegramSendButtonVerified(
        AccessibilityNodeInfo root,
        String pkg,
        @Nullable AccessibilityNodeInfo preFoundEntry
    ) {
        AccessibilityNodeInfo entryBox = preFoundEntry;
        boolean ownsEntry = false;
        if (entryBox == null) {
            entryBox = findTelegramComposerEntry(root, pkg);
            ownsEntry = (entryBox != null);
        }
        if (entryBox == null) {
            return false;
        }
        try {
            // HARD INVARIANT: Composer must contain real non-hint text before Send is clicked
            if (isEditableNodeEffectivelyEmpty(entryBox)) {
                return false;
            }
            Rect entryRect = new Rect();
            entryBox.getBoundsInScreen(entryRect);
            int[] size = getRealScreenSize();
            int sw = size[0];
            int sh = size[1];

            // Pass 1: Explicit Telegram / Telegram X Send contentDescription or ID
            AccessibilityNodeInfo sendBtn = findTelegramSendByLabelOrId(root, entryRect, sh);
            if (sendBtn != null) {
                try {
                    Rect r = new Rect();
                    sendBtn.getBoundsInScreen(r);
                    if (!isVoiceOrMediaActionNode(sendBtn) && !isTelegramNonSendComposerAction(sendBtn)) {
                        if (sendBtn.isClickable() && sendBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            return true;
                        }
                        if (performClickOnNodeOrParent(sendBtn)) {
                            return true;
                        }
                        if (r.width() > 10 && r.height() > 10) {
                            return dispatchTapGesture(r.centerX(), r.centerY(), 55L);
                        }
                    }
                } finally {
                    safeRecycleIfNotRoot(sendBtn, root);
                }
            }

            // Pass 2: Unlabeled right-aligned send icon directly beside non-empty Telegram composer
            AccessibilityNodeInfo rightBtn = findTelegramRightAlignedSendFallback(root, entryRect, sw, sh);
            if (rightBtn != null) {
                try {
                    Rect r = new Rect();
                    rightBtn.getBoundsInScreen(r);
                    if (rightBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true;
                    }
                    if (performClickOnNodeOrParent(rightBtn)) {
                        return true;
                    }
                    if (r.width() > 10 && r.height() > 10) {
                        return dispatchTapGesture(r.centerX(), r.centerY(), 55L);
                    }
                } finally {
                    safeRecycleIfNotRoot(rightBtn, root);
                }
            }
            return false;
        } finally {
            if (ownsEntry) {
                safeRecycleIfNotRoot(entryBox, root);
            }
        }
    }

    private ActionOutcome clickTelegramSendButtonOutcome(AccessibilityNodeInfo root, String pkg) {
        AccessibilityNodeInfo entryBox = findTelegramComposerEntry(root, pkg);
        if (entryBox == null) {
            return new ActionOutcome(false, "Telegram chat message box is not visible on screen yet.");
        }
        try {
            if (getEffectiveEditableText(entryBox).isEmpty()) {
                return new ActionOutcome(
                    false,
                    "Telegram message box is empty — blocked clicking Send so voice/video recording is not triggered. Type the reply first."
                );
            }
            if (clickTelegramSendButtonVerified(root, pkg, entryBox)) {
                return new ActionOutcome(true, "Clicked verified Telegram Send button.");
            }
            return new ActionOutcome(false, "Telegram Send button could not be activated yet.");
        } finally {
            safeRecycleIfNotRoot(entryBox, root);
        }
    }

    private static List<String> buildJavaTelegramCandidates(
        String rawName,
        @Nullable List<String> extraCandidates
    ) {
        List<String> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (rawName != null && !rawName.trim().isEmpty()) {
            String clean = rawName.trim().replaceAll("^@+", "").trim();
            if (!clean.isEmpty()) {
                seen.add(clean.toLowerCase(Locale.ROOT));
                result.add(clean);
            }
        }
        if (extraCandidates != null) {
            for (String c : extraCandidates) {
                if (c == null) continue;
                String clean = c.trim().replaceAll("^@+", "").trim();
                if (!clean.isEmpty() && seen.add(clean.toLowerCase(Locale.ROOT))) {
                    result.add(clean);
                }
            }
        }
        if (!result.isEmpty()) {
            String base = result.get(0).toLowerCase(Locale.ROOT);
            String[] variants = new String[]{
                base.replace("abhat", "ovat").replace("abha", "ova"),
                base.replace("bh", "v"),
                base.replace("bh", "b"),
                base.replace("v", "bh"),
                base.replace("sh", "s"),
                base.replace("oo", "u"),
                base.replace("ee", "i")
            };
            for (String v : variants) {
                String cleanV = v.trim();
                if (cleanV.length() >= 3 && seen.add(cleanV)) {
                    result.add(cleanV);
                }
            }
        }
        return Collections.unmodifiableList(result);
    }

    private static String buildTelegramPhoneticKey(String raw) {
        if (raw == null) return "";
        String s = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (s.isEmpty()) return "";
        s = s.replaceAll("chh?", "c")
             .replaceAll("ksh", "ks")
             .replaceAll("sh", "s")
             .replaceAll("ph", "f")
             .replaceAll("bh", "b")
             .replaceAll("[vw]", "b")
             .replaceAll("th", "t")
             .replaceAll("dh", "d")
             .replaceAll("kh", "k")
             .replaceAll("gh", "g")
             .replaceAll("ee+", "i")
             .replaceAll("oo+", "u")
             .replaceAll("[aou]+", "a")
             .replaceAll("[eiy]+", "i");
        StringBuilder sb = new StringBuilder(s.length());
        char prev = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch != prev) {
                sb.append(ch);
                prev = ch;
            }
        }
        return sb.toString();
    }

    private static int computeEditDistance(String a, String b) {
        int m = a.length();
        int n = b.length();
        if (Math.abs(m - n) > 3) return 4;
        int[] dp = new int[n + 1];
        for (int j = 0; j <= n; j++) dp[j] = j;
        for (int i = 1; i <= m; i++) {
            int prev = dp[0];
            dp[0] = i;
            for (int j = 1; j <= n; j++) {
                int temp = dp[j];
                int cost = (a.charAt(i - 1) == b.charAt(j - 1)) ? 0 : 1;
                dp[j] = Math.min(Math.min(dp[j] + 1, dp[j - 1] + 1), prev + cost);
                prev = temp;
            }
        }
        return dp[n];
    }

    private static String extractPrimaryTelegramRowTitle(String rawCombined) {
        if (rawCombined == null) return "";
        String trimmed = rawCombined.trim();
        if (trimmed.isEmpty()) return "";
        int newlineIdx = trimmed.indexOf('\n');
        if (newlineIdx > 0) {
            trimmed = trimmed.substring(0, newlineIdx).trim();
        }
        int commaIdx = trimmed.indexOf(',');
        if (commaIdx > 0) {
            trimmed = trimmed.substring(0, commaIdx).trim();
        }
        int bulletIdx = trimmed.indexOf('•');
        if (bulletIdx > 0) {
            trimmed = trimmed.substring(0, bulletIdx).trim();
        }
        // Strip trailing timestamp / presence suffixes if concatenated
        trimmed = trimmed.replaceAll("\\s+\\d{1,2}:\\d{2}(\\s*[aApP][mM])?.*$", "").trim();
        trimmed = trimmed.replaceAll("(?i)\\s+(?:last seen.*|online|typing\\.{0,3}|yesterday)$", "").trim();
        return trimmed;
    }

    private static boolean isTelegramNonPersonRow(@Nullable String lowerTitle) {
        if (lowerTitle == null || lowerTitle.isEmpty()) return true;
        if (isTelegramSectionHeader(lowerTitle)) return true;
        return lowerTitle.equals("saved messages")
            || lowerTitle.equals("telegram")
            || lowerTitle.equals("archived chats")
            || lowerTitle.equals("replies")
            || lowerTitle.equals("new group")
            || lowerTitle.equals("new secret chat")
            || lowerTitle.equals("new channel")
            || lowerTitle.equals("invite friends")
            || lowerTitle.equals("telegram features")
            || lowerTitle.equals("people nearby")
            || lowerTitle.startsWith("add contact")
            || lowerTitle.startsWith("search for ")
            || lowerTitle.startsWith("no results")
            || lowerTitle.startsWith("nothing found");
    }

    private static boolean telegramTokensMatch(@Nullable String a, @Nullable String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
        if (a.equals(b)) return true;
        if (b.length() >= 3 && a.startsWith(b)) return true;
        if (a.length() >= 3 && b.startsWith(a)) return true;
        String pa = buildTelegramPhoneticKey(a);
        String pb = buildTelegramPhoneticKey(b);
        if (!pa.isEmpty() && pa.equals(pb)) return true;
        if (pa.length() >= 4 && pb.length() >= 4 && computeEditDistance(pa, pb) <= 1) return true;
        return Math.min(a.length(), b.length()) >= 4 && computeEditDistance(a, b) <= 1;
    }

    private static int scoreTelegramContactMatch(
        String rawRowText,
        String primaryNeedle,
        @Nullable List<String> candidates
    ) {
        String title = extractPrimaryTelegramRowTitle(rawRowText).toLowerCase(Locale.ROOT).trim();
        if (isTelegramNonPersonRow(title)) return 0;

        List<String> pool = (candidates != null && !candidates.isEmpty())
            ? candidates
            : buildJavaTelegramCandidates(primaryNeedle, null);

        String normTitleAll = title.replaceAll("[^\\p{L}\\p{N}\\s]", " ").replaceAll("\\s+", " ").trim();
        if (normTitleAll.isEmpty()) return 0;
        String[] titleTokens = normTitleAll.split("\\s+");
        String titlePhonetic = buildTelegramPhoneticKey(normTitleAll);

        int bestScore = 0;
        for (int cIdx = 0; cIdx < pool.size(); cIdx++) {
            String cand = pool.get(cIdx).toLowerCase(Locale.ROOT).replaceAll("^@+", "").trim();
            if (cand.isEmpty()) continue;
            int rankPenalty = Math.min(8, cIdx * 2);

            if (title.equals(cand) || normTitleAll.equals(cand)) {
                bestScore = Math.max(bestScore, 135 - rankPenalty);
                continue;
            }

            String normCandAll = cand.replaceAll("[^\\p{L}\\p{N}\\s]", " ").replaceAll("\\s+", " ").trim();
            String[] candTokens = normCandAll.isEmpty() ? new String[0] : normCandAll.split("\\s+");

            int score = 0;
            if (normTitleAll.startsWith(normCandAll + " ")) {
                score = Math.max(score, 124 - rankPenalty);
            } else if (normTitleAll.contains(" " + normCandAll + " ") || normTitleAll.endsWith(" " + normCandAll)) {
                score = Math.max(score, 108 - rankPenalty);
            }

            String candPhonetic = buildTelegramPhoneticKey(normCandAll);
            if (!candPhonetic.isEmpty() && !titlePhonetic.isEmpty()) {
                if (titlePhonetic.equals(candPhonetic)) {
                    score = Math.max(score, 120 - rankPenalty);
                } else if (candPhonetic.length() >= 4 && titlePhonetic.length() >= 4
                        && computeEditDistance(titlePhonetic, candPhonetic) <= 1) {
                    score = Math.max(score, 102 - rankPenalty);
                }
            }

            if (candTokens.length == 1 && titleTokens.length > 0) {
                String cFirst = candTokens[0];
                String cFirstPhon = buildTelegramPhoneticKey(cFirst);
                for (int tIdx = 0; tIdx < titleTokens.length; tIdx++) {
                    String tTok = titleTokens[tIdx];
                    if (tTok.isEmpty()) continue;
                    int posBonus = (tIdx == 0) ? 6 : 0;
                    if (tTok.equals(cFirst)) {
                        score = Math.max(score, 114 + posBonus - rankPenalty);
                    } else if (cFirst.length() >= 3 && tTok.startsWith(cFirst)) {
                        score = Math.max(score, 100 + posBonus - rankPenalty);
                    } else {
                        String tPhon = buildTelegramPhoneticKey(tTok);
                        if (!tPhon.isEmpty() && tPhon.equals(cFirstPhon)) {
                            score = Math.max(score, 110 + posBonus - rankPenalty);
                        } else if (cFirstPhon.length() >= 4 && tPhon.length() >= 4
                                && computeEditDistance(tPhon, cFirstPhon) <= 1) {
                            score = Math.max(score, 94 + posBonus - rankPenalty);
                        } else if (cFirst.length() >= 4 && tTok.length() >= 4
                                && computeEditDistance(tTok, cFirst) <= 1) {
                            score = Math.max(score, 92 + posBonus - rankPenalty);
                        }
                    }
                }
            } else if (candTokens.length >= 2 && titleTokens.length > 0) {
                // Multi-word name coverage: prevent "Rahul Singh" passing for "Rahul Kumar"
                int matchedTokens = 0;
                for (String cTok : candTokens) {
                    if (cTok.isEmpty()) continue;
                    for (String tTok : titleTokens) {
                        if (telegramTokensMatch(tTok, cTok)) {
                            matchedTokens++;
                            break;
                        }
                    }
                }
                if (matchedTokens == candTokens.length) {
                    score = Math.max(score, 122 - rankPenalty);
                } else if (matchedTokens > 0) {
                    score = Math.min(score == 0 ? 78 : score, 78);
                }
            }

            if (score > bestScore) {
                bestScore = score;
            }
        }
        return bestScore;
    }

    private boolean isTelegramChatHeaderMatching(AccessibilityNodeInfo root, String needleRaw) {
        return isTelegramChatHeaderMatching(root, needleRaw, telegramCandidateNames);
    }

    private boolean isTelegramChatHeaderMatching(
        AccessibilityNodeInfo root,
        String needleRaw,
        @Nullable List<String> candidates
    ) {
        String resolved = findMatchingTelegramHeaderTitle(root, needleRaw, candidates);
        return resolved != null;
    }

    @Nullable
    private String findMatchingTelegramHeaderTitle(
        AccessibilityNodeInfo root,
        String needleRaw,
        @Nullable List<String> candidates
    ) {
        String needle = needleRaw != null ? needleRaw.toLowerCase(Locale.ROOT).replaceAll("^@+", "").trim() : "";
        if (root == null || needle.isEmpty()) return null;
        int[] size = getRealScreenSize();
        int maxHeaderY = (int) (size[1] * 0.20f);
        return findMatchingTelegramHeaderTitleRecursive(root, needle, candidates, 0, maxHeaderY);
    }

    @Nullable
    private String findMatchingTelegramHeaderTitleRecursive(
        AccessibilityNodeInfo node,
        String needle,
        @Nullable List<String> candidates,
        int minTop,
        int maxBottom
    ) {
        if (node == null) return null;
        if (node.isVisibleToUser() && !node.isEditable()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.top >= minTop && r.bottom <= maxBottom) {
                String txt = node.getText() != null ? node.getText().toString().trim() : "";
                String desc = node.getContentDescription() != null
                    ? node.getContentDescription().toString().trim()
                    : "";
                if (!txt.isEmpty() && scoreTelegramContactMatch(txt, needle, candidates) >= 86) {
                    return extractPrimaryTelegramRowTitle(txt);
                }
                if (!desc.isEmpty() && scoreTelegramContactMatch(desc, needle, candidates) >= 86) {
                    return extractPrimaryTelegramRowTitle(desc);
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                String found = findMatchingTelegramHeaderTitleRecursive(child, needle, candidates, minTop, maxBottom);
                safeRecycle(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private boolean treeRegionContainsKeyword(
        AccessibilityNodeInfo node,
        String[] keywords,
        int minTop,
        int maxBottom
    ) {
        if (node == null) return false;
        if (node.isVisibleToUser()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.top >= minTop && r.bottom <= maxBottom) {
                String txt = node.getText() != null ? node.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
                String desc = node.getContentDescription() != null
                    ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT)
                    : "";
                for (String kw : keywords) {
                    if (!kw.isEmpty() && (txt.contains(kw) || desc.contains(kw))) {
                        return true;
                    }
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean found = treeRegionContainsKeyword(child, keywords, minTop, maxBottom);
                safeRecycle(child);
                if (found) return true;
            }
        }
        return false;
    }

    private static boolean isTelegramSectionHeader(@Nullable String lower) {
        if (lower == null || lower.isEmpty()) return true;
        return lower.equals("chats and contacts")
            || lower.equals("global search")
            || lower.equals("recent")
            || lower.equals("contacts")
            || lower.equals("messages")
            || lower.equals("search")
            || lower.equals("clear all")
            || lower.equals("show more")
            || lower.equals("all chats")
            || lower.equals("unread")
            || lower.equals("personal")
            || lower.equals("ग्लोबल सर्च")
            || lower.equals("संपर्क")
            || lower.equals("সার্চ")
            || lower.equals("গ্লোবাল সার্চ")
            || lower.equals("যোগাযোগ");
    }

    private static class TelegramRowCandidate {
        final String displayTitle;
        final String normTitle;
        final String rawCombined;
        final int score;
        final int effectiveScore;
        final int scrollPass;
        final Rect bounds;

        TelegramRowCandidate(
            String displayTitle,
            String rawCombined,
            int score,
            int effectiveScore,
            int scrollPass,
            Rect bounds
        ) {
            this.displayTitle = displayTitle;
            this.normTitle = displayTitle.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
            this.rawCombined = rawCombined;
            this.score = score;
            this.effectiveScore = effectiveScore;
            this.scrollPass = scrollPass;
            this.bounds = bounds;
        }
    }

    @Nullable
    private String extractFirstTelegramRowTextChild(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 4) return null;
        String fallbackShort = null;
        if (node.isVisibleToUser()) {
            CharSequence t = node.getText();
            CharSequence d = node.getContentDescription();
            String candidate = t != null && !t.toString().trim().isEmpty()
                ? t.toString().trim()
                : (d != null ? d.toString().trim() : "");
            if (!candidate.isEmpty()
                && !candidate.matches("^\\d{1,2}:\\d{2}(\\s*[aApP][mM])?$")
                && !candidate.matches("^\\d+$")) {
                // Skip 1-2 uppercase letter circular avatar initials (e.g., "RK") in favor of actual name child
                boolean looksLikeAvatarInitials = candidate.length() <= 2
                    && candidate.equals(candidate.toUpperCase(Locale.ROOT))
                    && Character.isLetter(candidate.charAt(0));
                if (!looksLikeAvatarInitials) {
                    return candidate;
                }
                fallbackShort = candidate;
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                String found = extractFirstTelegramRowTextChild(child, depth + 1);
                safeRecycle(child);
                if (found != null) return found;
            }
        }
        return fallbackShort;
    }

    private boolean isTelegramRowAlreadyTracked(
        List<TelegramRowCandidate> screenRows,
        String normTitle,
        Rect r
    ) {
        for (TelegramRowCandidate existing : screenRows) {
            if (Math.abs(existing.bounds.centerY() - r.centerY()) < 44) {
                return true;
            }
            if (!normTitle.isEmpty() && existing.normTitle.equals(normTitle)
                    && Math.abs(existing.bounds.top - r.top) < 80) {
                return true;
            }
        }
        return false;
    }

    private void collectTelegramViewportRows(
        AccessibilityNodeInfo node,
        String needleLower,
        @Nullable List<String> candidates,
        int sw,
        int sh,
        int minTop,
        int maxBottom,
        int globalHeaderY,
        int messagesHeaderY,
        boolean searchMode,
        boolean explicitHandleQuery,
        int scrollPass,
        List<TelegramRowCandidate> scoredOut,
        List<String> allVisibleTitlesOut,
        int depth
    ) {
        if (node == null || depth > 22) return;
        if (depth > 0 && node.isVisibleToUser() && !node.isEditable()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.top >= minTop && r.bottom <= maxBottom
                    && r.height() >= 44 && r.height() <= (int) (sh * 0.24f)
                    && r.width() >= (int) (sw * 0.42f)) {
                String txt = node.getText() != null ? node.getText().toString().trim() : "";
                String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
                String combined = !desc.isEmpty() ? desc : txt;
                if (combined.isEmpty() && node.isClickable() && r.height() >= 64) {
                    String firstChild = extractFirstTelegramRowTextChild(node, 0);
                    if (firstChild != null) {
                        combined = firstChild;
                    }
                }
                String title = extractPrimaryTelegramRowTitle(combined);
                String lowerTitle = title.toLowerCase(Locale.ROOT).trim();
                if (!lowerTitle.isEmpty() && !isTelegramNonPersonRow(lowerTitle)) {
                    if (allVisibleTitlesOut.size() < 24 && !allVisibleTitlesOut.contains(lowerTitle)) {
                        allVisibleTitlesOut.add(lowerTitle);
                    }
                    if (!searchMode || r.top < messagesHeaderY) {
                        boolean belowGlobal = searchMode && r.top >= globalHeaderY;
                        boolean exactHandleInGlobal = false;
                        if (belowGlobal && explicitHandleQuery) {
                            String combinedLower = combined.toLowerCase(Locale.ROOT);
                            exactHandleInGlobal = combinedLower.contains("@" + needleLower)
                                || lowerTitle.equals(needleLower);
                        }
                        if (!belowGlobal || exactHandleInGlobal) {
                            int contactScore = scoreTelegramContactMatch(title, needleLower, candidates);
                            if (exactHandleInGlobal) {
                                contactScore = Math.max(contactScore, 132);
                            }
                            if (contactScore >= 86 && !isTelegramRowAlreadyTracked(scoredOut, lowerTitle, r)) {
                                int effScore = contactScore + (searchMode && !belowGlobal ? 12 : 0);
                                scoredOut.add(new TelegramRowCandidate(
                                    title,
                                    combined,
                                    contactScore,
                                    effScore,
                                    scrollPass,
                                    r
                                ));
                            }
                        }
                    }
                }
                // Stop descending inside a clickable Telegram row card only when a non-empty title was extracted
                if (node.isClickable() && r.height() >= 64 && !lowerTitle.isEmpty()) {
                    return;
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectTelegramViewportRows(
                    child,
                    needleLower,
                    candidates,
                    sw,
                    sh,
                    minTop,
                    maxBottom,
                    globalHeaderY,
                    messagesHeaderY,
                    searchMode,
                    explicitHandleQuery,
                    scrollPass,
                    scoredOut,
                    allVisibleTitlesOut,
                    depth + 1
                );
                safeRecycle(child);
            }
        }
    }

    private List<TelegramRowCandidate> extractScreenTelegramCandidates(
        AccessibilityNodeInfo root,
        String needleLower,
        @Nullable List<String> candidates,
        boolean searchMode,
        boolean explicitHandleQuery,
        int scrollPass,
        int sw,
        int sh,
        @Nullable StringBuilder outSignature
    ) {
        List<TelegramRowCandidate> screenRows = new ArrayList<>();
        List<String> visibleTitles = new ArrayList<>();
        int minTop = (int) (sh * (searchMode ? 0.16f : 0.14f));
        int maxBottom = (int) (sh * 0.90f);
        int globalHeaderY = searchMode
            ? findSectionHeaderTopY(root, new String[]{"global search", "ग्लोबल सर्च", "গ্লোবাল সার্চ"}, sh)
            : sh;
        int messagesHeaderY = searchMode
            ? findSectionHeaderTopY(root, new String[]{"messages", "संदेश", "মেসেজ"}, sh)
            : sh;
        if (searchMode && messagesHeaderY > minTop + 60 && messagesHeaderY < maxBottom) {
            maxBottom = messagesHeaderY - 4;
        }
        collectTelegramViewportRows(
            root,
            needleLower,
            candidates,
            sw,
            sh,
            minTop,
            maxBottom,
            globalHeaderY,
            messagesHeaderY,
            searchMode,
            explicitHandleQuery,
            scrollPass,
            screenRows,
            visibleTitles,
            0
        );
        if (outSignature != null) {
            for (int i = 0; i < Math.min(4, visibleTitles.size()); i++) {
                if (i > 0) outSignature.append('|');
                outSignature.append(visibleTitles.get(i));
            }
            if (visibleTitles.size() > 4) {
                outSignature.append('|').append(visibleTitles.get(visibleTitles.size() - 1));
            }
        }
        return screenRows;
    }

    /**
     * Scans visible Telegram chat/contact rows on the current screen BEFORE opening Search.
     * Enforces exact match / unambiguous threshold (never blindly selects random rows).
     */
    @Nullable
    private AccessibilityNodeInfo findVisibleTelegramChatOrContactRow(
        AccessibilityNodeInfo root,
        String needleLower,
        @Nullable List<String> candidates,
        int sw,
        int sh
    ) {
        if (root == null || needleLower.isEmpty()) return null;
        int minTop = (int) (sh * 0.14f);
        int maxBottom = (int) (sh * 0.90f);
        BestMatch match = new BestMatch();
        findTelegramRowRecursive(root, needleLower, candidates, sw, minTop, maxBottom, sh, sh, false, match, 0);
        if (match.node != null && match.score >= 86) {
            return match.node;
        }
        if (match.node != null) {
            safeRecycleIfNotRoot(match.node, root);
        }
        return null;
    }

    @Nullable
    private AccessibilityNodeInfo findTelegramSearchResultRow(
        AccessibilityNodeInfo root,
        String needleLower,
        int sw,
        int sh
    ) {
        return findTelegramSearchResultRow(root, needleLower, telegramCandidateNames, false, sw, sh);
    }

    @Nullable
    private AccessibilityNodeInfo findTelegramSearchResultRow(
        AccessibilityNodeInfo root,
        String needleLower,
        @Nullable List<String> candidates,
        boolean allowTopFallback,
        int sw,
        int sh
    ) {
        if (root == null) return null;
        int minTop = (int) (sh * 0.16f);
        int maxBottom = (int) (sh * 0.88f);
        int globalHeaderY = findSectionHeaderTopY(
            root,
            new String[]{"global search", "ग्लोबल सर्च", "গ্লোবাল সার্চ"},
            sh
        );
        int messagesHeaderY = findSectionHeaderTopY(
            root,
            new String[]{"messages", "संदेश", "মেসেজ"},
            sh
        );
        if (messagesHeaderY > minTop + 80 && messagesHeaderY < maxBottom) {
            maxBottom = messagesHeaderY - 6;
        }
        BestMatch match = new BestMatch();
        findTelegramRowRecursive(
            root,
            needleLower,
            candidates,
            sw,
            minTop,
            maxBottom,
            globalHeaderY,
            messagesHeaderY,
            false,
            match,
            0
        );
        if (match.node != null && match.score >= 86) {
            return match.node;
        }
        if (match.node != null) {
            safeRecycleIfNotRoot(match.node, root);
        }
        return null;
    }

    private void findTelegramRowRecursive(
        AccessibilityNodeInfo node,
        String needleLower,
        @Nullable List<String> candidates,
        int sw,
        int minTop,
        int maxBottom,
        int globalHeaderY,
        int messagesHeaderY,
        boolean allowTopFallback,
        BestMatch best,
        int depth
    ) {
        if (node == null || depth > 22) return;
        if (depth > 0 && node.isVisibleToUser() && !node.isEditable()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.top >= minTop && r.bottom <= maxBottom && r.height() >= 42 && r.width() >= (int) (sw * 0.35f)) {
                String txt = node.getText() != null ? node.getText().toString().trim() : "";
                String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
                String combined = (!desc.isEmpty() ? desc : txt).trim();
                if (combined.isEmpty() && node.isClickable() && r.height() >= 64) {
                    String firstChild = extractFirstTelegramRowTextChild(node, 0);
                    if (firstChild != null) combined = firstChild;
                }
                String title = extractPrimaryTelegramRowTitle(combined);
                String lower = title.toLowerCase(Locale.ROOT);
                if (!lower.isEmpty() && !isTelegramNonPersonRow(lower) && !lower.equals(needleLower + " ")) {
                    boolean isPersonalSection = r.top < globalHeaderY;
                    if (isPersonalSection && r.top < messagesHeaderY) {
                        int contactScore = scoreTelegramContactMatch(title, needleLower, candidates);
                        if (contactScore >= 86) {
                            int score = contactScore + 18;
                            if (score > best.score) {
                                if (best.node != null && best.node != node) {
                                    safeRecycle(best.node);
                                }
                                best.score = score;
                                best.node = node;
                                best.bounds = r;
                                best.label = title;
                            }
                        }
                    }
                }
                if (node.isClickable() && r.height() >= 64) {
                    return;
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                findTelegramRowRecursive(
                    child,
                    needleLower,
                    candidates,
                    sw,
                    minTop,
                    maxBottom,
                    globalHeaderY,
                    messagesHeaderY,
                    false,
                    best,
                    depth + 1
                );
                if (best.node != child) {
                    safeRecycle(child);
                }
            }
        }
    }

    private boolean clickTelegramRowSafely(AccessibilityNodeInfo row) {
        if (row == null) return false;
        if (performClickOnNodeOrParent(row)) return true;
        Rect r = new Rect();
        row.getBoundsInScreen(r);
        if (r.width() > 24 && r.height() > 20) {
            return dispatchBlockingTap(r.left + r.width() * 0.50f, r.centerY(), 55L);
        }
        return false;
    }

    private boolean tryEnterChatFromTelegramProfile(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo msgBtn = findNodeByExactOrDesc(root, new String[]{
            "send message", "message", "start messaging", "chat", "संदेश", "मैसेज", "মেসেজ"
        });
        if (msgBtn != null) {
            try {
                if (!msgBtn.isEditable() && msgBtn.isVisibleToUser() && performClickOnNodeOrParent(msgBtn)) {
                    return true;
                }
            } finally {
                safeRecycleIfNotRoot(msgBtn, root);
            }
        }
        return false;
    }

    private void navigateTelegramBackOnce(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo backBtn = findNodeByExactOrDesc(root, new String[]{
            "go back", "back", "navigate up", "close", "वापस जाएं", "পিছনে যান"
        });
        boolean backedOut = false;
        if (backBtn != null) {
            try {
                Rect r = new Rect();
                backBtn.getBoundsInScreen(r);
                int[] sz = getRealScreenSize();
                if (r.top <= (int) (sz[1] * 0.22f)) {
                    backedOut = performClickOnNodeOrParent(backBtn);
                }
            } finally {
                safeRecycleIfNotRoot(backBtn, root);
            }
        }
        if (!backedOut) {
            performGlobalAction(GLOBAL_ACTION_BACK);
        }
    }

    private boolean scrollTelegramListDown(AccessibilityNodeInfo root, int sw, int sh) {
        AccessibilityNodeInfo scrollable = findLargestScrollableNode(root);
        if (scrollable != null) {
            try {
                if (scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                    return true;
                }
            } finally {
                safeRecycleIfNotRoot(scrollable, root);
            }
        }
        return dispatchBlockingSwipe(sw * 0.50f, sh * 0.74f, sw * 0.50f, sh * 0.28f, 260L);
    }

    private void resetTelegramListToTop(AccessibilityNodeInfo root, int sw, int sh) {
        for (int i = 0; i < 4; i++) {
            AccessibilityNodeInfo curRoot = (i == 0) ? root : getRootInActiveWindow();
            if (curRoot == null) break;
            boolean scrolled = false;
            try {
                AccessibilityNodeInfo scrollable = findLargestScrollableNode(curRoot);
                if (scrollable != null) {
                    try {
                        scrolled = scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
                    } finally {
                        safeRecycleIfNotRoot(scrollable, curRoot);
                    }
                }
            } finally {
                if (i > 0) safeRecycle(curRoot);
            }
            if (!scrolled) break;
            sleepQuietly(180L);
        }
    }

    private boolean isTelegramContactsScreen(AccessibilityNodeInfo root, int sh) {
        int topBandMax = (int) (sh * 0.18f);
        if (treeRegionContainsKeyword(root, new String[]{"contacts", "संपर्क", "যোগাযোগ"}, 0, topBandMax)) {
            return true;
        }
        return treeRegionContainsKeyword(root, new String[]{"invite friends", "find people nearby", "new contact"}, (int) (sh * 0.14f), (int) (sh * 0.52f));
    }

    @Nullable
    private AccessibilityNodeInfo findTelegramNavMenuButton(AccessibilityNodeInfo node, int sw, int sh) {
        AccessibilityNodeInfo named = findNodeByExactOrDesc(node, new String[]{
            "open navigation menu", "navigation drawer", "open drawer", "menu", "नेविगेशन मेन्यू"
        });
        if (named != null) {
            Rect nr = new Rect();
            named.getBoundsInScreen(nr);
            if (nr.left < (int) (sw * 0.26f) && nr.top < (int) (sh * 0.18f)) {
                return named;
            }
            safeRecycleIfNotRoot(named, node);
        }
        return findTelegramTopLeftMenuFallback(node, sw, sh, 0);
    }

    @Nullable
    private AccessibilityNodeInfo findTelegramTopLeftMenuFallback(
        AccessibilityNodeInfo node,
        int sw,
        int sh,
        int depth
    ) {
        if (node == null || depth > 12) return null;
        if (depth > 0 && node.isVisibleToUser() && node.isClickable() && !node.isEditable()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.left >= 0 && r.right <= (int) (sw * 0.24f)
                    && r.top >= 0 && r.bottom <= (int) (sh * 0.18f)
                    && r.width() >= 36 && r.height() >= 36) {
                return node;
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findTelegramTopLeftMenuFallback(child, sw, sh, depth + 1);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private boolean openTelegramContactsSection(String pkg, int sw, int sh) {
        for (int attempt = 0; attempt < 2; attempt++) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return false;
            try {
                if (!isTelegramPackage(root.getPackageName() != null ? root.getPackageName().toString() : "")) {
                    return false;
                }
                if (isTelegramContactsScreen(root, sh)) {
                    return true;
                }
                // Check if bottom navigation bar already has a Contacts tab
                AccessibilityNodeInfo bottomTab = findNodeByExactOrDesc(root, new String[]{"contacts", "संपर्क", "যোগাযোগ"});
                if (bottomTab != null) {
                    Rect br = new Rect();
                    bottomTab.getBoundsInScreen(br);
                    boolean isBottomTab = br.top >= (int) (sh * 0.84f);
                    boolean isDrawerItem = br.left < (int) (sw * 0.72f) && br.top >= (int) (sh * 0.20f) && br.top <= (int) (sh * 0.75f);
                    if (isBottomTab || isDrawerItem) {
                        boolean tapped = performClickOnNodeOrParent(bottomTab)
                            || dispatchBlockingTap(br.centerX(), br.centerY(), 55L);
                        safeRecycleIfNotRoot(bottomTab, root);
                        if (tapped) {
                            sleepQuietly(520L);
                            AccessibilityNodeInfo checkRoot = getRootInActiveWindow();
                            if (checkRoot != null) {
                                try {
                                    if (isTelegramContactsScreen(checkRoot, sh)) return true;
                                } finally {
                                    safeRecycle(checkRoot);
                                }
                            }
                            return true;
                        }
                    } else {
                        safeRecycleIfNotRoot(bottomTab, root);
                    }
                }

                // Open hamburger Navigation Drawer on top-left
                AccessibilityNodeInfo menuBtn = findTelegramNavMenuButton(root, sw, sh);
                boolean openedDrawer = false;
                if (menuBtn != null) {
                    Rect mr = new Rect();
                    menuBtn.getBoundsInScreen(mr);
                    openedDrawer = performClickOnNodeOrParent(menuBtn)
                        || dispatchBlockingTap(mr.centerX(), mr.centerY(), 55L);
                    safeRecycleIfNotRoot(menuBtn, root);
                }
                if (!openedDrawer) {
                    openedDrawer = dispatchBlockingSwipe(sw * 0.04f, sh * 0.45f, sw * 0.65f, sh * 0.45f, 220L);
                }
                if (openedDrawer) {
                    sleepQuietly(480L);
                    AccessibilityNodeInfo drawerRoot = getRootInActiveWindow();
                    if (drawerRoot != null) {
                        try {
                            AccessibilityNodeInfo contactsItem = findNodeByExactOrDesc(
                                drawerRoot,
                                new String[]{"contacts", "संपर्क", "যোগাযোগ"}
                            );
                            if (contactsItem != null) {
                                Rect cr = new Rect();
                                contactsItem.getBoundsInScreen(cr);
                                boolean clicked = performClickOnNodeOrParent(contactsItem)
                                    || dispatchBlockingTap(cr.centerX(), cr.centerY(), 55L);
                                safeRecycleIfNotRoot(contactsItem, drawerRoot);
                                if (clicked) {
                                    sleepQuietly(550L);
                                    return true;
                                }
                            }
                        } finally {
                            safeRecycle(drawerRoot);
                        }
                    }
                }
            } finally {
                safeRecycle(root);
            }
            sleepQuietly(300L);
        }
        return false;
    }

    private static List<TelegramRowCandidate> dedupeAndRankCandidates(
        List<TelegramRowCandidate> all,
        boolean preferRecency
    ) {
        List<TelegramRowCandidate> unique = new ArrayList<>();
        for (TelegramRowCandidate c : all) {
            TelegramRowCandidate existing = null;
            int existingIdx = -1;
            for (int i = 0; i < unique.size(); i++) {
                if (unique.get(i).normTitle.equals(c.normTitle)) {
                    existing = unique.get(i);
                    existingIdx = i;
                    break;
                }
            }
            if (existing == null) {
                unique.add(c);
            } else if (c.score > existing.score) {
                unique.set(existingIdx, c);
            }
        }
        Collections.sort(unique, (a, b) -> {
            if (preferRecency) {
                // In Main Chats: strong exact match (>=128) still wins over partial, else earliest/recent wins
                boolean aExact = a.score >= 128;
                boolean bExact = b.score >= 128;
                if (aExact != bExact) return aExact ? -1 : 1;
                if (Math.abs(a.score - b.score) >= 14) {
                    return Integer.compare(b.score, a.score);
                }
                if (a.scrollPass != b.scrollPass) {
                    return Integer.compare(a.scrollPass, b.scrollPass);
                }
                return Integer.compare(a.bounds.top, b.bounds.top);
            } else {
                if (a.effectiveScore != b.effectiveScore) {
                    return Integer.compare(b.effectiveScore, a.effectiveScore);
                }
                if (a.score != b.score) {
                    return Integer.compare(b.score, a.score);
                }
                return Integer.compare(a.bounds.top, b.bounds.top);
            }
        });
        return unique;
    }

    private static boolean hasAmbiguousTopTie(List<TelegramRowCandidate> ranked) {
        if (ranked.size() < 2) return false;
        TelegramRowCandidate first = ranked.get(0);
        TelegramRowCandidate second = ranked.get(1);
        if (first.normTitle.equals(second.normTitle)) return false;
        // Clear exact win over partial match never considered ambiguous
        if (first.score >= 128 && second.score < 120) return false;
        return Math.abs(first.effectiveScore - second.effectiveScore) <= 6;
    }

    private boolean clickTelegramCandidateAndEnterChat(
        TelegramRowCandidate picked,
        String expectedNeedle,
        List<String> candidates,
        boolean allowDirectResolve
    ) {
        if (!dispatchBlockingTap(picked.bounds.centerX(), picked.bounds.centerY(), 55L)) {
            return false;
        }
        sleepQuietly(480L);
        return true;
    }

    /**
     * Gate 4: Mandatory Pre-Send Header Lock & Verified Type/Send.
     * Verifies the opened chat top header matches the intended contact and has a writable composer
     * before typing or clicking Send. Backs out cleanly if mismatched or read-only.
     */
    private ActionOutcome verifyTelegramHeaderAndSend(
        String pkg,
        String cleanRecipient,
        @Nullable String expectedDisplayTitle,
        List<String> candidates,
        String message,
        String matchStage,
        boolean autoSend,
        boolean resolvedViaPhoneOrHandle
    ) {
        List<String> verifyPool = new ArrayList<>(candidates);
        if (expectedDisplayTitle != null && !expectedDisplayTitle.trim().isEmpty()) {
            verifyPool.add(expectedDisplayTitle.trim());
        }
        String verifyNeedle = !cleanRecipient.isEmpty()
            ? cleanRecipient
            : (expectedDisplayTitle != null ? expectedDisplayTitle.trim() : "");

        String verifiedHeader = expectedDisplayTitle != null && !expectedDisplayTitle.isEmpty()
            ? expectedDisplayTitle
            : cleanRecipient;
        boolean sawComposer = false;
        boolean headerMatched = false;

        for (int waitIdx = 0; waitIdx < 6; waitIdx++) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                sleepQuietly(260L);
                continue;
            }
            try {
                String curPkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
                if (!isTelegramPackage(curPkg)) {
                    sleepQuietly(280L);
                    continue;
                }
                AccessibilityNodeInfo entry = findTelegramComposerEntry(root, curPkg);
                if (entry == null) {
                    if (tryEnterChatFromTelegramProfile(root)) {
                        sleepQuietly(480L);
                        continue;
                    }
                    int[] sz = getRealScreenSize();
                    boolean readOnlyChannel = treeRegionContainsKeyword(
                        root,
                        new String[]{"mute", "unmute", "subscribe", "join", "म्यूट", "সাবস্ক্রাইব"},
                        (int) (sz[1] * 0.84f),
                        sz[1]
                    );
                    if (readOnlyChannel && waitIdx >= 2) {
                        navigateTelegramBackOnce(root);
                        return new ActionOutcome(
                            false,
                            "That Telegram chat is a read-only broadcast channel and cannot receive messages.",
                            "channel_readonly",
                            verifiedHeader,
                            matchStage,
                            null
                        );
                    }
                    sleepQuietly(260L);
                    continue;
                }
                safeRecycleIfNotRoot(entry, root);
                sawComposer = true;

                String foundHeader = findMatchingTelegramHeaderTitle(root, verifyNeedle, verifyPool);
                if (foundHeader != null && !foundHeader.isEmpty()) {
                    verifiedHeader = foundHeader;
                    headerMatched = true;
                    break;
                }
                if (resolvedViaPhoneOrHandle) {
                    // Phone-number tg://resolve opens saved display name which may differ from raw digits
                    headerMatched = true;
                    break;
                }
                // Wait one more brief tick in case header title animation is still settling
                if (waitIdx >= 2) {
                    break;
                }
            } finally {
                safeRecycle(root);
            }
            sleepQuietly(240L);
        }

        if (!sawComposer) {
            return new ActionOutcome(
                false,
                "Could not open the Telegram chat composer for \"" + cleanRecipient + "\". Stopped safely without sending.",
                "not_found",
                "",
                matchStage,
                null
            );
        }
        if (!headerMatched) {
            AccessibilityNodeInfo mismatchRoot = getRootInActiveWindow();
            if (mismatchRoot != null) {
                try {
                    navigateTelegramBackOnce(mismatchRoot);
                } finally {
                    safeRecycle(mismatchRoot);
                }
            }
            return new ActionOutcome(
                false,
                "Safety stop: Opened Telegram chat header did not match \"" + cleanRecipient + "\". No message was sent.",
                "header_mismatch",
                "",
                matchStage,
                null
            );
        }

        if (!autoSend) {
            return new ActionOutcome(
                true,
                "Opened verified Telegram chat with " + verifiedHeader + ".",
                "opened",
                verifiedHeader,
                matchStage,
                null
            );
        }

        ActionOutcome sendOutcome = sendTelegramInOpenChat(message);
        if (sendOutcome.success) {
            return new ActionOutcome(
                true,
                "Sent Telegram message to " + verifiedHeader + ".",
                "sent",
                verifiedHeader,
                matchStage,
                null
            );
        }
        return new ActionOutcome(
            false,
            sendOutcome.message,
            "error",
            verifiedHeader,
            matchStage,
            null
        );
    }

    /**
     * Strict 4-Gate Verified Telegram Resolution & Send Pipeline (MUST run off main thread):
     *   Gate 0: Check active open Telegram chat header first
     *   Gate 1: Scan & scroll up to 4 screens of Main Chats (prefer recent Main Chat match)
     *   Gate 2: Open Telegram Contacts (drawer/tab) & scroll up to 5 screens (ambiguity -> stop & ask)
     *   Gate 3: Safe Personal Search strictly ABOVE Global Search & Messages dividers (no blind tap; not_found -> stop)
     *   Gate 4: Mandatory pre-send chat header lock & writable composer check before typing & sending
     */
    public ActionOutcome sendTelegramVerified(
        String rawRecipient,
        @Nullable List<String> extraCandidates,
        String message,
        boolean autoSend,
        boolean isPhoneLookup,
        boolean isExplicitHandle
    ) {
        String cleanRecipient = rawRecipient != null ? rawRecipient.trim().replaceAll("^@+", "").trim() : "";
        String cleanMessage = message != null ? message.trim() : "";
        if (cleanMessage.isEmpty()) {
            return new ActionOutcome(false, "Please provide the message text to send on Telegram.", "error", "", "", null);
        }
        if (!waitForPackageForeground(TELEGRAM_PACKAGES, 4800L)) {
            return new ActionOutcome(false, "Telegram did not come to foreground in time.", "error", "", "", null);
        }
        sleepQuietly(420L);

        List<String> candidates = buildJavaTelegramCandidates(cleanRecipient, extraCandidates);
        String needleLower = cleanRecipient.toLowerCase(Locale.ROOT);
        int[] screenSize = getRealScreenSize();
        int sw = screenSize[0];
        int sh = screenSize[1];
        String activePkg = getForegroundPackageName();

        // If launched directly via tg://resolve?domain=... or tg://resolve?phone=...
        if (isExplicitHandle || isPhoneLookup) {
            sleepQuietly(480L);
            AccessibilityNodeInfo checkRoot = getRootInActiveWindow();
            boolean inChatNow = false;
            if (checkRoot != null) {
                try {
                    String p = checkRoot.getPackageName() != null ? checkRoot.getPackageName().toString() : activePkg;
                    AccessibilityNodeInfo comp = findTelegramComposerEntry(checkRoot, p);
                    inChatNow = comp != null;
                    safeRecycleIfNotRoot(comp, checkRoot);
                } finally {
                    safeRecycle(checkRoot);
                }
            }
            if (inChatNow || isPhoneLookup) {
                return verifyTelegramHeaderAndSend(
                    activePkg,
                    cleanRecipient,
                    cleanRecipient,
                    candidates,
                    cleanMessage,
                    isPhoneLookup ? "direct_phone_resolve" : "direct_handle_resolve",
                    autoSend,
                    isPhoneLookup
                );
            }
        }

        // -----------------------------------------------------------------
        // GATE 0: Check currently open chat or clean out of wrong chat / search
        // -----------------------------------------------------------------
        for (int cleanStep = 0; cleanStep < 4; cleanStep++) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                sleepQuietly(220L);
                continue;
            }
            try {
                String pkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
                if (!isTelegramPackage(pkg)) break;
                activePkg = pkg;

                AccessibilityNodeInfo searchEdit = findTelegramSearchInput(root);
                if (searchEdit != null) {
                    safeRecycleIfNotRoot(searchEdit, root);
                    navigateTelegramBackOnce(root);
                    sleepQuietly(320L);
                    continue;
                }

                AccessibilityNodeInfo composer = findTelegramComposerEntry(root, pkg);
                if (composer != null) {
                    safeRecycleIfNotRoot(composer, root);
                    String activeHeader = findMatchingTelegramHeaderTitle(root, cleanRecipient, candidates);
                    if (activeHeader != null) {
                        if (!autoSend) {
                            return new ActionOutcome(true, "Opened Telegram chat with " + activeHeader + ".", "opened", activeHeader, "active_chat_header", null);
                        }
                        ActionOutcome sent = sendTelegramInOpenChat(cleanMessage);
                        return new ActionOutcome(
                            sent.success,
                            sent.success ? ("Sent Telegram message to " + activeHeader + ".") : sent.message,
                            sent.success ? "sent" : "error",
                            activeHeader,
                            "active_chat_header",
                            null
                        );
                    }
                    // Wrong chat is open -> navigate back cleanly to Main Chats
                    navigateTelegramBackOnce(root);
                    sleepQuietly(380L);
                    continue;
                }

                if (isTelegramContactsScreen(root, sh)) {
                    navigateTelegramBackOnce(root);
                    sleepQuietly(360L);
                    continue;
                }
                break;
            } finally {
                safeRecycle(root);
            }
        }

        // -----------------------------------------------------------------
        // GATE 1: Main Chats Scan & Multi-Screen Scroll (up to 4 screens, Recency Priority)
        // -----------------------------------------------------------------
        List<TelegramRowCandidate> mainChatPool = new ArrayList<>();
        String prevSig = "";
        int sameSigCount = 0;

        for (int scrollPass = 0; scrollPass < 4; scrollPass++) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) break;
            boolean shouldScroll = false;
            TelegramRowCandidate immediateWinner = null;
            try {
                String pkg = root.getPackageName() != null ? root.getPackageName().toString() : activePkg;
                if (!isTelegramPackage(pkg)) break;
                activePkg = pkg;
                StringBuilder sig = new StringBuilder();
                List<TelegramRowCandidate> pageHits = extractScreenTelegramCandidates(
                    root, needleLower, candidates, false, isExplicitHandle, scrollPass, sw, sh, sig
                );
                mainChatPool.addAll(pageHits);

                // In Main Chats, earliest/most-recent confident match (>= 88) wins immediately while visible
                if (!pageHits.isEmpty()) {
                    List<TelegramRowCandidate> rankedPage = dedupeAndRankCandidates(pageHits, true);
                    TelegramRowCandidate top = rankedPage.get(0);
                    if (top.score >= 88) {
                        immediateWinner = top;
                    }
                }
                String curSig = sig.toString();
                if (!curSig.isEmpty() && curSig.equals(prevSig)) {
                    sameSigCount++;
                } else {
                    sameSigCount = 0;
                    prevSig = curSig;
                }
                if (immediateWinner == null && scrollPass < 3 && sameSigCount == 0) {
                    shouldScroll = scrollTelegramListDown(root, sw, sh);
                }
            } finally {
                safeRecycle(root);
            }
            if (immediateWinner != null) {
                clickTelegramCandidateAndEnterChat(immediateWinner, cleanRecipient, candidates, false);
                return verifyTelegramHeaderAndSend(
                    activePkg,
                    cleanRecipient,
                    immediateWinner.displayTitle,
                    candidates,
                    cleanMessage,
                    immediateWinner.scrollPass == 0 ? "main_chats_recent" : "main_chats_scrolled",
                    autoSend,
                    false
                );
            }
            if (!shouldScroll) break;
            sleepQuietly(360L);
        }

        if (!mainChatPool.isEmpty()) {
            List<TelegramRowCandidate> rankedMain = dedupeAndRankCandidates(mainChatPool, true);
            TelegramRowCandidate chosenMain = rankedMain.get(0);
            TelegramRowCandidate visibleMain = null;
            AccessibilityNodeInfo curMainRoot = getRootInActiveWindow();
            if (curMainRoot != null) {
                try {
                    List<TelegramRowCandidate> curHits = extractScreenTelegramCandidates(
                        curMainRoot, needleLower, candidates, false, isExplicitHandle, 0, sw, sh, null
                    );
                    for (TelegramRowCandidate ch : curHits) {
                        if (ch.normTitle.equals(chosenMain.normTitle)) {
                            visibleMain = ch;
                            break;
                        }
                    }
                    if (visibleMain == null) {
                        resetTelegramListToTop(curMainRoot, sw, sh);
                    }
                } finally {
                    safeRecycle(curMainRoot);
                }
            }
            if (visibleMain == null) {
                for (int seek = 0; seek < 4 && visibleMain == null; seek++) {
                    AccessibilityNodeInfo seekRoot = getRootInActiveWindow();
                    if (seekRoot == null) break;
                    try {
                        List<TelegramRowCandidate> seekHits = extractScreenTelegramCandidates(
                            seekRoot, needleLower, candidates, false, isExplicitHandle, seek, sw, sh, null
                        );
                        for (TelegramRowCandidate ch : seekHits) {
                            if (ch.normTitle.equals(chosenMain.normTitle)) {
                                visibleMain = ch;
                                break;
                            }
                        }
                        if (visibleMain == null && seek < 3) {
                            scrollTelegramListDown(seekRoot, sw, sh);
                        }
                    } finally {
                        safeRecycle(seekRoot);
                    }
                    if (visibleMain == null) sleepQuietly(300L);
                }
            }
            if (visibleMain != null) {
                clickTelegramCandidateAndEnterChat(visibleMain, cleanRecipient, candidates, false);
                return verifyTelegramHeaderAndSend(
                    activePkg, cleanRecipient, visibleMain.displayTitle, candidates, cleanMessage, "main_chats_recent", autoSend, false
                );
            }
        } else {
            AccessibilityNodeInfo resetRoot = getRootInActiveWindow();
            if (resetRoot != null) {
                try {
                    resetTelegramListToTop(resetRoot, sw, sh);
                } finally {
                    safeRecycle(resetRoot);
                }
            }
        }

        // -----------------------------------------------------------------
        // GATE 2: Navigate to Telegram Contacts & Scan/Scroll up to 5 Screens
        // -----------------------------------------------------------------
        if (openTelegramContactsSection(activePkg, sw, sh)) {
            List<TelegramRowCandidate> contactsPool = new ArrayList<>();
            prevSig = "";
            sameSigCount = 0;

            for (int scrollPass = 0; scrollPass < 5; scrollPass++) {
                AccessibilityNodeInfo root = getRootInActiveWindow();
                if (root == null) break;
                boolean shouldScroll = false;
                try {
                    StringBuilder sig = new StringBuilder();
                    List<TelegramRowCandidate> pageHits = extractScreenTelegramCandidates(
                        root, needleLower, candidates, false, isExplicitHandle, scrollPass, sw, sh, sig
                    );
                    contactsPool.addAll(pageHits);
                    String curSig = sig.toString();
                    if (!curSig.isEmpty() && curSig.equals(prevSig)) {
                        sameSigCount++;
                    } else {
                        sameSigCount = 0;
                        prevSig = curSig;
                    }
                    if (scrollPass < 4 && sameSigCount == 0) {
                        shouldScroll = scrollTelegramListDown(root, sw, sh);
                    }
                } finally {
                    safeRecycle(root);
                }
                if (!shouldScroll) break;
                sleepQuietly(340L);
            }

            List<TelegramRowCandidate> rankedContacts = dedupeAndRankCandidates(contactsPool, false);
            if (!rankedContacts.isEmpty()) {
                if (hasAmbiguousTopTie(rankedContacts)) {
                    List<String> ambiguousNames = new ArrayList<>();
                    for (int i = 0; i < Math.min(4, rankedContacts.size()); i++) {
                        ambiguousNames.add(rankedContacts.get(i).displayTitle);
                    }
                    AccessibilityNodeInfo backRoot = getRootInActiveWindow();
                    if (backRoot != null) {
                        try {
                            navigateTelegramBackOnce(backRoot);
                        } finally {
                            safeRecycle(backRoot);
                        }
                    }
                    return new ActionOutcome(
                        false,
                        "Multiple matching Telegram contacts found (" + String.join(", ", ambiguousNames)
                            + "). Please tell me the exact full name so I don't message the wrong person.",
                        "ambiguous",
                        "",
                        "telegram_contacts",
                        ambiguousNames
                    );
                }

                TelegramRowCandidate chosen = rankedContacts.get(0);
                // Re-locate chosen contact on current screen or scroll up back to it
                AccessibilityNodeInfo hitRoot = getRootInActiveWindow();
                TelegramRowCandidate visibleTarget = null;
                if (hitRoot != null) {
                    try {
                        List<TelegramRowCandidate> curHits = extractScreenTelegramCandidates(
                            hitRoot, needleLower, candidates, false, isExplicitHandle, 0, sw, sh, null
                        );
                        for (TelegramRowCandidate ch : curHits) {
                            if (ch.normTitle.equals(chosen.normTitle)) {
                                visibleTarget = ch;
                                break;
                            }
                        }
                        if (visibleTarget == null) {
                            resetTelegramListToTop(hitRoot, sw, sh);
                        }
                    } finally {
                        safeRecycle(hitRoot);
                    }
                }
                if (visibleTarget == null) {
                    for (int seek = 0; seek < 5 && visibleTarget == null; seek++) {
                        AccessibilityNodeInfo seekRoot = getRootInActiveWindow();
                        if (seekRoot == null) break;
                        try {
                            List<TelegramRowCandidate> seekHits = extractScreenTelegramCandidates(
                                seekRoot, needleLower, candidates, false, isExplicitHandle, seek, sw, sh, null
                            );
                            for (TelegramRowCandidate ch : seekHits) {
                                if (ch.normTitle.equals(chosen.normTitle)) {
                                    visibleTarget = ch;
                                    break;
                                }
                            }
                            if (visibleTarget == null && seek < 4) {
                                scrollTelegramListDown(seekRoot, sw, sh);
                            }
                        } finally {
                            safeRecycle(seekRoot);
                        }
                        if (visibleTarget == null) sleepQuietly(300L);
                    }
                }
                if (visibleTarget != null) {
                    clickTelegramCandidateAndEnterChat(visibleTarget, cleanRecipient, candidates, false);
                    return verifyTelegramHeaderAndSend(
                        activePkg,
                        cleanRecipient,
                        visibleTarget.displayTitle,
                        candidates,
                        cleanMessage,
                        "telegram_contacts",
                        autoSend,
                        false
                    );
                }
            }

            // Back out of Contacts cleanly back to Main Chats before Gate 3
            AccessibilityNodeInfo leaveRoot = getRootInActiveWindow();
            if (leaveRoot != null) {
                try {
                    if (isTelegramContactsScreen(leaveRoot, sh)) {
                        navigateTelegramBackOnce(leaveRoot);
                        sleepQuietly(380L);
                    }
                } finally {
                    safeRecycle(leaveRoot);
                }
            }
        }

        // -----------------------------------------------------------------
        // GATE 3: Safe Personal Search Fallback (Strictly ABOVE Global Search & Messages)
        // -----------------------------------------------------------------
        boolean searchOpened = false;
        for (int openTry = 0; openTry < 2 && !searchOpened; openTry++) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) break;
            try {
                AccessibilityNodeInfo alreadyEdit = findTelegramSearchInput(root);
                if (alreadyEdit != null) {
                    safeRecycleIfNotRoot(alreadyEdit, root);
                    searchOpened = true;
                    break;
                }
                AccessibilityNodeInfo searchBtn = findSearchTriggerNode(root);
                if (searchBtn != null) {
                    searchOpened = performClickOnNodeOrParent(searchBtn);
                    safeRecycleIfNotRoot(searchBtn, root);
                }
            } finally {
                safeRecycle(root);
            }
            if (searchOpened) sleepQuietly(360L);
        }

        if (searchOpened) {
            List<String> queriesToTry = new ArrayList<>();
            queriesToTry.add(cleanRecipient);
            for (String cand : candidates) {
                if (!cand.equalsIgnoreCase(cleanRecipient) && !queriesToTry.contains(cand)) {
                    queriesToTry.add(cand);
                    if (queriesToTry.size() >= 3) break;
                }
            }

            for (int qIdx = 0; qIdx < queriesToTry.size(); qIdx++) {
                String qStr = queriesToTry.get(qIdx);
                AccessibilityNodeInfo typeRoot = getRootInActiveWindow();
                if (typeRoot == null) break;
                boolean typed = false;
                try {
                    AccessibilityNodeInfo searchInput = findTelegramSearchInput(typeRoot);
                    if (searchInput != null) {
                        typed = setTextOnNodeWithFallback(searchInput, qStr);
                        safeRecycleIfNotRoot(searchInput, typeRoot);
                    }
                } finally {
                    safeRecycle(typeRoot);
                }
                if (!typed) continue;
                sleepQuietly(680L);

                AccessibilityNodeInfo resRoot = getRootInActiveWindow();
                if (resRoot == null) continue;
                List<TelegramRowCandidate> personalHits;
                try {
                    personalHits = extractScreenTelegramCandidates(
                        resRoot, needleLower, candidates, true, isExplicitHandle, qIdx, sw, sh, null
                    );
                } finally {
                    safeRecycle(resRoot);
                }
                if (!personalHits.isEmpty()) {
                    List<TelegramRowCandidate> rankedSearch = dedupeAndRankCandidates(personalHits, false);
                    if (hasAmbiguousTopTie(rankedSearch)) {
                        List<String> ambiguousNames = new ArrayList<>();
                        for (int i = 0; i < Math.min(4, rankedSearch.size()); i++) {
                            ambiguousNames.add(rankedSearch.get(i).displayTitle);
                        }
                        AccessibilityNodeInfo closeRoot = getRootInActiveWindow();
                        if (closeRoot != null) {
                            try {
                                navigateTelegramBackOnce(closeRoot);
                            } finally {
                                safeRecycle(closeRoot);
                            }
                        }
                        return new ActionOutcome(
                            false,
                            "Multiple matching personal Telegram results found (" + String.join(", ", ambiguousNames)
                                + "). Please clarify the exact full name before I send.",
                            "ambiguous",
                            "",
                            "telegram_personal_search",
                            ambiguousNames
                        );
                    }

                    TelegramRowCandidate hit = rankedSearch.get(0);
                    clickTelegramCandidateAndEnterChat(hit, cleanRecipient, candidates, false);
                    return verifyTelegramHeaderAndSend(
                        activePkg,
                        cleanRecipient,
                        hit.displayTitle,
                        candidates,
                        cleanMessage,
                        qIdx == 0 ? "telegram_personal_search" : "telegram_personal_search_phonetic",
                        autoSend,
                        false
                    );
                }
            }

            // Close search cleanly so user isn't left stranded inside an empty search box
            AccessibilityNodeInfo closeSearchRoot = getRootInActiveWindow();
            if (closeSearchRoot != null) {
                try {
                    navigateTelegramBackOnce(closeSearchRoot);
                } finally {
                    safeRecycle(closeSearchRoot);
                }
            }
        }

        // ZERO BLIND FALLBACK: Stop safely without ever texting a stranger from Global Search
        return new ActionOutcome(
            false,
            "Could not find a verified Telegram chat or contact for \"" + cleanRecipient
                + "\" in your Main Chats, Telegram Contacts, or Personal Search. No message was sent.",
            "not_found",
            "",
            "not_found",
            null
        );
    }

    private boolean tryAdvanceTelegramFlow() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        try {
            CharSequence rootPkg = root.getPackageName();
            if (rootPkg == null) return false;
            String pkg = rootPkg.toString();
            if (!isTelegramPackage(pkg)) return false;

            long now = System.currentTimeMillis();
            int[] screenSize = getRealScreenSize();
            int sw = screenSize[0];
            int sh = screenSize[1];
            final List<String> activeCandidates = telegramCandidateNames;

            // Legacy poll path (only used as fallback if triggered for open-chat / notification resolve)
            if (telegramSearchStage == 1 && !telegramFallbackContact.isEmpty()) {
                AccessibilityNodeInfo searchEdit = findTelegramSearchInput(root);
                if (searchEdit != null) {
                    try {
                        int idx = telegramCandidateSearchIdx;
                        String queryToType = (!activeCandidates.isEmpty()
                            && idx >= 0
                            && idx < activeCandidates.size())
                            ? activeCandidates.get(idx)
                            : telegramFallbackContact;
                        if (setTextOnNodeWithFallback(searchEdit, queryToType)) {
                            telegramSearchStage = 2;
                            telegramLastStepAtMs = now;
                        }
                    } finally {
                        safeRecycleIfNotRoot(searchEdit, root);
                    }
                    return false;
                }

                AccessibilityNodeInfo openComposer = findTelegramComposerEntry(root, pkg);
                boolean insideChat = openComposer != null;
                safeRecycleIfNotRoot(openComposer, root);

                if (insideChat) {
                    if (isTelegramChatHeaderMatching(root, telegramFallbackContact, activeCandidates)) {
                        telegramSearchStage = 3;
                        telegramLastStepAtMs = now;
                        return false;
                    }
                    if ((now - telegramLastStepAtMs) >= 620L) {
                        telegramLastStepAtMs = now;
                        navigateTelegramBackOnce(root);
                    }
                    return false;
                }

                String needle = telegramFallbackContact.toLowerCase(Locale.ROOT).replaceAll("^@+", "").trim();
                AccessibilityNodeInfo visibleRow = findVisibleTelegramChatOrContactRow(
                    root,
                    needle,
                    activeCandidates,
                    sw,
                    sh
                );
                if (visibleRow != null) {
                    try {
                        if (clickTelegramRowSafely(visibleRow)) {
                            telegramSearchStage = 3;
                            telegramLastStepAtMs = now;
                            return false;
                        }
                    } finally {
                        safeRecycleIfNotRoot(visibleRow, root);
                    }
                }

                AccessibilityNodeInfo searchBtn = findSearchTriggerNode(root);
                if (searchBtn != null) {
                    try {
                        if ((now - telegramLastStepAtMs) >= 420L && performClickOnNodeOrParent(searchBtn)) {
                            telegramLastStepAtMs = now;
                        }
                    } finally {
                        safeRecycleIfNotRoot(searchBtn, root);
                    }
                }
                return false;
            }

            if (telegramSearchStage == 2 && !telegramFallbackContact.isEmpty()) {
                if ((now - telegramLastStepAtMs) < 520L) {
                    return false;
                }
                String needle = telegramFallbackContact.toLowerCase(Locale.ROOT).replaceAll("^@+", "").trim();
                int nextIdx = telegramCandidateSearchIdx + 1;
                boolean hasMorePhoneticAliases =
                    !activeCandidates.isEmpty()
                    && nextIdx >= 0
                    && nextIdx < Math.min(3, activeCandidates.size());

                // STRICT: never allow blind top-row fallback in Search
                AccessibilityNodeInfo row = findTelegramSearchResultRow(
                    root,
                    needle,
                    activeCandidates,
                    false,
                    sw,
                    sh
                );
                if (row != null) {
                    try {
                        if (clickTelegramRowSafely(row)) {
                            telegramSearchStage = 3;
                            telegramLastStepAtMs = now;
                        }
                    } finally {
                        safeRecycleIfNotRoot(row, root);
                    }
                    return false;
                }

                if (hasMorePhoneticAliases && (now - telegramLastStepAtMs) >= 920L) {
                    AccessibilityNodeInfo searchEdit = findTelegramSearchInput(root);
                    if (searchEdit != null) {
                        try {
                            telegramCandidateSearchIdx = nextIdx;
                            String altQuery = activeCandidates.get(nextIdx);
                            if (setTextOnNodeWithFallback(searchEdit, altQuery)) {
                                telegramLastStepAtMs = now;
                            }
                        } finally {
                            safeRecycleIfNotRoot(searchEdit, root);
                        }
                    }
                }
                return false;
            }

            AccessibilityNodeInfo entryBox = findTelegramComposerEntry(root, pkg);
            if (entryBox == null) {
                if ((now - telegramLastStepAtMs) >= 480L && tryEnterChatFromTelegramProfile(root)) {
                    telegramLastStepAtMs = now;
                    return false;
                }
                return false;
            }

            // Enforce Gate 4 Header Verification before typing even in legacy fallback mode
            if (!telegramFallbackContact.isEmpty()
                    && !isTelegramChatHeaderMatching(root, telegramFallbackContact, activeCandidates)) {
                safeRecycleIfNotRoot(entryBox, root);
                navigateTelegramBackOnce(root);
                return true;
            }

            try {
                String realText = getEffectiveEditableText(entryBox);
                if (telegramSendClickedAtMs > 0L) {
                    if (realText.isEmpty()) {
                        return true;
                    }
                    if ((now - telegramSendClickedAtMs) < 950L) {
                        return false;
                    }
                    if (telegramSendAttemptCount >= 3) {
                        return false;
                    }
                    telegramSendClickedAtMs = 0L;
                }

                if (realText.isEmpty()) {
                    if (telegramExpectedMessage.isEmpty()) {
                        return false;
                    }
                    if (telegramTypedAtMs > 0L && (now - telegramTypedAtMs) < 380L) {
                        return false;
                    }
                    if (telegramTypeAttemptCount >= 6) {
                        return false;
                    }
                    int attempt = telegramTypeAttemptCount++;
                    telegramTypedAtMs = now;

                    if (attempt == 0) {
                        setTextViaActionOnly(entryBox, telegramExpectedMessage);
                    } else if (attempt == 1) {
                        Rect er = new Rect();
                        entryBox.getBoundsInScreen(er);
                        if (er.width() > 12 && er.height() > 12) {
                            dispatchTapGesture(er.centerX(), er.centerY(), 55L);
                        } else {
                            entryBox.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                        }
                    } else if (attempt == 2) {
                        setTextViaActionOnly(entryBox, telegramExpectedMessage);
                    } else if (attempt == 3) {
                        pasteTextIntoNode(entryBox, telegramExpectedMessage);
                    } else if (attempt == 4) {
                        Rect er = new Rect();
                        entryBox.getBoundsInScreen(er);
                        if (er.width() > 12 && er.height() > 12) {
                            dispatchTapGesture(er.centerX(), er.centerY(), 55L);
                        }
                    } else {
                        pasteTextIntoNode(entryBox, telegramExpectedMessage);
                    }
                    return false;
                }

                if (telegramTypedAtMs > 0L && (now - telegramTypedAtMs) < 260L) {
                    return false;
                }
                if (clickTelegramSendButtonVerified(root, pkg, entryBox)) {
                    telegramSendClickedAtMs = now;
                    telegramSendAttemptCount++;
                    return false;
                }
                return false;
            } finally {
                safeRecycleIfNotRoot(entryBox, root);
            }
        } catch (Exception ignored) {
            return false;
        } finally {
            safeRecycle(root);
        }
    }

    /**
     * Replies synchronously inside the currently open Telegram Android chat (MUST run off main thread).
     */
    public ActionOutcome sendTelegramInOpenChat(String message) {
        if (message == null || message.trim().isEmpty()) {
            return new ActionOutcome(false, "Please provide the reply text for Telegram.");
        }
        String cleanMsg = message.trim();
        for (int attempt = 0; attempt < 3; attempt++) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                sleepQuietly(220L);
                continue;
            }
            try {
                String pkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
                if (!isTelegramPackage(pkg)) {
                    return new ActionOutcome(false, "Telegram chat is not currently active on screen.");
                }
                AccessibilityNodeInfo entry = findTelegramComposerEntry(root, pkg);
                if (entry == null) {
                    sleepQuietly(260L);
                    continue;
                }
                boolean typedOk;
                try {
                    typedOk = setTextOnNodeWithFallback(entry, cleanMsg);
                } finally {
                    safeRecycleIfNotRoot(entry, root);
                }
                if (!typedOk) {
                    sleepQuietly(200L);
                    continue;
                }

                sleepQuietly(300L);
                for (int sendTry = 0; sendTry < 3; sendTry++) {
                    AccessibilityNodeInfo freshRoot = getRootInActiveWindow();
                    if (freshRoot != null) {
                        try {
                            String freshPkg = freshRoot.getPackageName() != null ? freshRoot.getPackageName().toString() : pkg;
                            if (isTelegramPackage(freshPkg)) {
                                AccessibilityNodeInfo freshEntry = findTelegramComposerEntry(freshRoot, freshPkg);
                                if (freshEntry != null) {
                                    try {
                                        if (isEditableNodeEffectivelyEmpty(freshEntry)) {
                                            pasteTextIntoNode(freshEntry, cleanMsg);
                                            sleepQuietly(240L);
                                        } else if (clickTelegramSendButtonVerified(freshRoot, freshPkg, freshEntry)) {
                                            sleepQuietly(240L);
                                            boolean verifiedCleared = false;
                                            AccessibilityNodeInfo postRoot = getRootInActiveWindow();
                                            if (postRoot != null) {
                                                try {
                                                    String postPkg = postRoot.getPackageName() != null ? postRoot.getPackageName().toString() : freshPkg;
                                                    AccessibilityNodeInfo postEntry = findTelegramComposerEntry(postRoot, postPkg);
                                                    if (postEntry != null) {
                                                        try {
                                                            verifiedCleared = isEditableNodeEffectivelyEmpty(postEntry);
                                                        } finally {
                                                            safeRecycleIfNotRoot(postEntry, postRoot);
                                                        }
                                                    } else {
                                                        verifiedCleared = true;
                                                    }
                                                } finally {
                                                    safeRecycle(postRoot);
                                                }
                                            }
                                            if (verifiedCleared) {
                                                return new ActionOutcome(true, "Sent Telegram reply: \"" + cleanMsg + "\"");
                                            }
                                        }
                                    } finally {
                                        safeRecycleIfNotRoot(freshEntry, freshRoot);
                                    }
                                }
                            }
                        } finally {
                            safeRecycle(freshRoot);
                        }
                    }
                    sleepQuietly(240L);
                }
            } finally {
                safeRecycle(root);
            }
        }
        return new ActionOutcome(false, "Could not locate or activate the Telegram Send button inside the open chat.");
    }

    /**
     * Replies hands-free to an active Telegram notification in the Android Notification Shade.
     * Supports inline RemoteInput reply AND automatic tap-to-open-chat fallback (MUST run off main thread).
     */
    public ActionOutcome replyToTelegramNotification(@Nullable String senderFilter, String message) {
        if (message == null || message.trim().isEmpty()) {
            return new ActionOutcome(false, "Please provide the reply text for the Telegram notification.");
        }
        String cleanMsg = message.trim();
        String senderLower = senderFilter != null ? senderFilter.trim().replaceAll("^@+", "").toLowerCase(Locale.ROOT) : "";

        if (!performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)) {
            return new ActionOutcome(false, "Could not open the Android Notification Shade.");
        }
        sleepQuietly(760L);

        int[] screenSize = getRealScreenSize();
        int sw = screenSize[0];
        int sh = screenSize[1];

        for (int pass = 0; pass < 2; pass++) {
            List<AccessibilityNodeInfo> roots = collectInteractiveRoots();
            AccessibilityNodeInfo bestCard = null;
            try {
                bestCard = findTelegramNotificationCardInRoots(roots, senderLower, sw, sh);
                if (bestCard == null) {
                    break;
                }

                // If grouped notification contains multiple senders, narrow to the tightest child row matching senderFilter
                AccessibilityNodeInfo actionScope = bestCard;
                boolean ownsScope = false;
                if (!senderLower.isEmpty()) {
                    AccessibilityNodeInfo narrowed = findTightestSenderSubCard(bestCard, senderLower, sw);
                    if (narrowed != null && narrowed != bestCard) {
                        actionScope = narrowed;
                        ownsScope = true;
                    }
                }

                try {
                    // Step A: Look for inline "Reply" button inside this Telegram notification card
                    AccessibilityNodeInfo replyBtn = findNotificationActionButton(actionScope, new String[]{
                        "reply", "उत्तर दें", "উত্তর দিন"
                    });
                    if (replyBtn != null) {
                        boolean clickedReply = performClickOnNodeOrParent(replyBtn);
                        safeRecycleIfNotRoot(replyBtn, actionScope);
                        if (clickedReply) {
                            if (ownsScope) {
                                safeRecycleIfNotRoot(actionScope, bestCard);
                                ownsScope = false;
                            }
                            safeRecycleIfNotRoot(bestCard, null);
                            bestCard = null;
                            recycleNodeList(roots, null, null);
                            roots.clear();
                            sleepQuietly(480L);

                            List<AccessibilityNodeInfo> replyRoots = collectInteractiveRoots();
                            try {
                                AccessibilityNodeInfo remoteInput = findNotificationRemoteInputField(replyRoots);
                                if (remoteInput != null) {
                                    Rect riRect = new Rect();
                                    remoteInput.getBoundsInScreen(riRect);
                                    boolean typed = setTextOnNodeWithFallback(remoteInput, cleanMsg);
                                    safeRecycle(remoteInput);
                                    if (typed) {
                                        sleepQuietly(260L);
                                        List<AccessibilityNodeInfo> sendRoots = collectInteractiveRoots();
                                        try {
                                            AccessibilityNodeInfo sendBtn = findNotificationReplySendButton(sendRoots, riRect, sw, sh);
                                            if (sendBtn != null) {
                                                Rect sbRect = new Rect();
                                                sendBtn.getBoundsInScreen(sbRect);
                                                boolean sent = performClickOnNodeOrParent(sendBtn)
                                                    || (sbRect.width() > 8 && dispatchBlockingTap(sbRect.centerX(), sbRect.centerY(), 55L));
                                                safeRecycle(sendBtn);
                                                if (sent) {
                                                    sleepQuietly(260L);
                                                    performGlobalAction(GLOBAL_ACTION_BACK);
                                                    String targetNote = !senderLower.isEmpty() ? " to " + senderFilter.trim() : "";
                                                    return new ActionOutcome(true, "Replied on Telegram notification" + targetNote + ": \"" + cleanMsg + "\"");
                                                }
                                            }
                                        } finally {
                                            recycleNodeList(sendRoots, null, null);
                                        }
                                    }
                                }
                            } finally {
                                recycleNodeList(replyRoots, null, null);
                            }
                        }
                    }

                    // Step B: If collapsed notification doesn't show "Reply" yet, expand it once
                    if (pass == 0) {
                        AccessibilityNodeInfo expandBtn = findNotificationExpandButton(actionScope);
                        if (expandBtn == null && ownsScope) {
                            expandBtn = findNotificationExpandButton(bestCard);
                        }
                        if (expandBtn != null) {
                            boolean expanded = performClickOnNodeOrParent(expandBtn);
                            safeRecycle(expandBtn);
                            if (expanded) {
                                sleepQuietly(420L);
                                continue;
                            }
                        }
                    }

                    // Step C: Fallback — arm Telegram auto-send and tap notification card to open that chat directly
                    armTelegramAutoSendInternal(cleanMsg, "");
                    Rect cardRect = new Rect();
                    actionScope.getBoundsInScreen(cardRect);
                    boolean tappedCard = performClickOnNodeOrParent(actionScope)
                        || (cardRect.width() > 30 && cardRect.height() > 24 && dispatchBlockingTap(cardRect.centerX(), cardRect.centerY(), 60L));
                    if (tappedCard) {
                        if (ownsScope) {
                            safeRecycleIfNotRoot(actionScope, bestCard);
                            ownsScope = false;
                        }
                        safeRecycleIfNotRoot(bestCard, null);
                        bestCard = null;
                        recycleNodeList(roots, null, null);
                        roots.clear();
                        if (waitForPackageForeground(TELEGRAM_PACKAGES, 4500L)) {
                            sleepQuietly(480L);
                            ActionOutcome openOutcome = sendTelegramInOpenChat(cleanMsg);
                            if (openOutcome.success) {
                                telegramAutoSendArmed = false;
                                return new ActionOutcome(true, "Opened Telegram notification chat and sent reply: \"" + cleanMsg + "\"");
                            }
                            return new ActionOutcome(true, "Opened Telegram notification chat and sending reply automatically.");
                        }
                    }
                    break;
                } finally {
                    if (ownsScope) {
                        safeRecycleIfNotRoot(actionScope, bestCard);
                    }
                }
            } finally {
                if (bestCard != null && !roots.contains(bestCard)) {
                    safeRecycle(bestCard);
                }
                recycleNodeList(roots, null, null);
            }
        }

        performGlobalAction(GLOBAL_ACTION_BACK);
        if (!senderLower.isEmpty()) {
            return new ActionOutcome(false, "No active Telegram notification from \"" + senderFilter.trim() + "\" found.");
        }
        return new ActionOutcome(false, "No active Telegram notification found in the notification shade.");
    }

    @Nullable
    private AccessibilityNodeInfo findTightestSenderSubCard(
        AccessibilityNodeInfo parent,
        String senderLower,
        int sw
    ) {
        if (parent == null || senderLower.isEmpty()) return null;
        int childCount = parent.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = parent.getChild(i);
            if (child != null) {
                if (child.isVisibleToUser()) {
                    Rect r = new Rect();
                    child.getBoundsInScreen(r);
                    if (r.width() >= (int) (sw * 0.45f) && r.height() >= 56
                        && treeContainsAnyKeyword(child, new String[]{senderLower})) {
                        AccessibilityNodeInfo deeper = findTightestSenderSubCard(child, senderLower, sw);
                        if (deeper != null) {
                            if (deeper != child) safeRecycle(child);
                            return deeper;
                        }
                        if (findNotificationActionButton(child, new String[]{"reply", "उत्तर दें", "উত্তর দিন"}) != null
                            || child.isClickable()) {
                            return child;
                        }
                    }
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    @Nullable
    private AccessibilityNodeInfo findTelegramNotificationCardInRoots(
        List<AccessibilityNodeInfo> roots,
        String senderLower,
        int sw,
        int sh
    ) {
        AccessibilityNodeInfo anyTelegramCard = null;
        for (AccessibilityNodeInfo root : roots) {
            if (root == null) continue;
            String rootPkg = root.getPackageName() != null ? root.getPackageName().toString().toLowerCase(Locale.ROOT) : "";
            if (!rootPkg.isEmpty() && !rootPkg.contains("systemui") && !rootPkg.contains("notification") && !rootPkg.contains("android")) {
                continue;
            }
            List<AccessibilityNodeInfo> matches = new ArrayList<>();
            collectTelegramNotificationCandidates(root, sw, sh, matches, 0);
            for (AccessibilityNodeInfo card : matches) {
                if (!senderLower.isEmpty()) {
                    if (treeContainsAnyKeyword(card, new String[]{senderLower})) {
                        for (AccessibilityNodeInfo other : matches) {
                            if (other != card) safeRecycleIfNotRoot(other, root);
                        }
                        if (anyTelegramCard != null) {
                            safeRecycle(anyTelegramCard);
                        }
                        return card;
                    }
                    safeRecycleIfNotRoot(card, root);
                } else if (anyTelegramCard == null) {
                    anyTelegramCard = card;
                } else {
                    safeRecycleIfNotRoot(card, root);
                }
            }
        }
        if (!senderLower.isEmpty() && anyTelegramCard != null) {
            safeRecycle(anyTelegramCard);
            return null;
        }
        return anyTelegramCard;
    }

    private void collectTelegramNotificationCandidates(
        AccessibilityNodeInfo node,
        int sw,
        int sh,
        List<AccessibilityNodeInfo> out,
        int depth
    ) {
        if (node == null || depth > 14) return;
        if (node.isVisibleToUser()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            boolean reasonableCardSize = r.width() >= (int) (sw * 0.55f)
                && r.height() >= 68
                && r.height() <= (int) (sh * 0.65f);
            if (reasonableCardSize) {
                String resId = extractShortId(node.getViewIdResourceName()).toLowerCase(Locale.ROOT);
                String ownDesc = node.getContentDescription() != null ? node.getContentDescription().toString().toLowerCase(Locale.ROOT) : "";
                boolean isRowContainer = resId.contains("notification") || resId.contains("expandable") || ownDesc.contains("telegram") || node.isClickable();
                if (isRowContainer && hasTelegramAppMarkerShallow(node, 0) && !treeContainsAnyKeyword(node, new String[]{"clear all"})) {
                    out.add(node);
                    return;
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                int before = out.size();
                collectTelegramNotificationCandidates(child, sw, sh, out, depth + 1);
                if (out.size() == before || out.get(out.size() - 1) != child) {
                    safeRecycle(child);
                }
            }
        }
    }

    private boolean hasTelegramAppMarkerShallow(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 5) return false;
        if (node.isVisibleToUser()) {
            String txt = node.getText() != null ? node.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
            String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT) : "";
            if (txt.equals("telegram") || txt.equals("telegram x") || txt.equals("plus messenger")
                || desc.contains("telegram")) {
                return true;
            }
        }
        int childCount = Math.min(node.getChildCount(), 10);
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean hit = hasTelegramAppMarkerShallow(child, depth + 1);
                safeRecycle(child);
                if (hit) return true;
            }
        }
        return false;
    }

    @Nullable
    private AccessibilityNodeInfo findNotificationActionButton(AccessibilityNodeInfo node, String[] labels) {
        if (node == null) return null;
        if (node.isVisibleToUser() && node.isEnabled() && !node.isEditable()) {
            String txt = node.getText() != null ? node.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
            String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT) : "";
            for (String lbl : labels) {
                if (txt.equals(lbl) || desc.equals(lbl) || txt.startsWith(lbl + " ") || desc.startsWith(lbl + " ")) {
                    return node;
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findNotificationActionButton(child, labels);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    @Nullable
    private AccessibilityNodeInfo findNotificationExpandButton(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isVisibleToUser() && node.isEnabled() && !node.isEditable()) {
            String resId = extractShortId(node.getViewIdResourceName()).toLowerCase(Locale.ROOT);
            String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT) : "";
            if ((resId.contains("expand_button") || desc.equals("expand") || desc.contains("expand notification"))
                && !desc.contains("collapse")) {
                return node;
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findNotificationExpandButton(child);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    @Nullable
    private AccessibilityNodeInfo findNotificationRemoteInputField(List<AccessibilityNodeInfo> roots) {
        for (AccessibilityNodeInfo root : roots) {
            if (root == null) continue;
            String pkg = root.getPackageName() != null ? root.getPackageName().toString().toLowerCase(Locale.ROOT) : "";
            if (!pkg.isEmpty() && !pkg.contains("systemui") && !pkg.contains("notification") && !pkg.contains("android")) {
                continue;
            }
            AccessibilityNodeInfo edit = findFirstEditableNode(root);
            if (edit != null) {
                return edit;
            }
        }
        return null;
    }

    @Nullable
    private AccessibilityNodeInfo findNotificationReplySendButton(
        List<AccessibilityNodeInfo> roots,
        Rect remoteInputRect,
        int sw,
        int sh
    ) {
        for (AccessibilityNodeInfo root : roots) {
            if (root == null) continue;
            String pkg = root.getPackageName() != null ? root.getPackageName().toString().toLowerCase(Locale.ROOT) : "";
            if (!pkg.isEmpty() && !pkg.contains("systemui") && !pkg.contains("notification") && !pkg.contains("android")) {
                continue;
            }
            AccessibilityNodeInfo match = findNotificationReplySendRecursive(root, remoteInputRect, sw, sh);
            if (match != null) {
                return match;
            }
        }
        return null;
    }

    @Nullable
    private AccessibilityNodeInfo findNotificationReplySendRecursive(
        AccessibilityNodeInfo node,
        Rect remoteInputRect,
        int sw,
        int sh
    ) {
        if (node == null) return null;
        if (node.isVisibleToUser() && node.isEnabled() && !node.isEditable() && !isVoiceOrMediaActionNode(node)) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            int maxDy = Math.max(remoteInputRect.height() * 2 + 24, (int) (sh * 0.12f));
            if (Math.abs(r.centerY() - remoteInputRect.centerY()) <= maxDy) {
                String resId = extractShortId(node.getViewIdResourceName()).toLowerCase(Locale.ROOT);
                String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT) : "";
                String txt = node.getText() != null ? node.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
                if (resId.contains("remote_input_send")
                    || resId.equals("send")
                    || desc.equals("send")
                    || desc.equals("send reply")
                    || txt.equals("send")) {
                    return node;
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findNotificationReplySendRecursive(child, remoteInputRect, sw, sh);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    // =========================================================================
    // YouTube Ad-Aware First Video Auto-Play (No Blind Coordinate Taps!)
    // =========================================================================

    private boolean tryClickYouTubeFirstVideo() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        try {
            CharSequence rootPkg = root.getPackageName();
            if (rootPkg == null || !"com.google.android.youtube".equals(rootPkg.toString())) {
                return false;
            }
            int[] size = getRealScreenSize();
            int sw = size[0];
            int sh = size[1];
            float density = getScreenDensity();
            int minTopPx = (int) (sh * 0.12f);
            int maxTopPx = (int) (sh * 0.84f);
            int minCardWidthPx = Math.max(Math.round(96f * density), (int) (sw * 0.28f));
            int minCardHeightPx = Math.max(Math.round(56f * density), (int) (sh * 0.08f));

            boolean watchPageVisible = isYouTubeFullWatchPageVisible(root, sh);
            boolean adSkipVisible = hasYouTubeAdIndicator(root);

            // Step 1: After tapping a candidate card, verify transition to Watch-Page (even if an ad plays first).
            if (youTubeCandidateTapped) {
                String observedTitle = watchPageVisible ? youTubeLastPickedTitle : "";
                boolean switched = com.jarvis.assistant.youtube.YouTubeSmartController.verifyYouTubeSwitchOutcome(
                    youTubePreviousTitle,
                    observedTitle,
                    watchPageVisible,
                    adSkipVisible
                );
                if (switched) {
                    youTubeAutoPlayConfirmed = true;
                    return true;
                }
                if ((System.currentTimeMillis() - youTubeTappedAtMs) >= 2200L) {
                    youTubeAutoPlayConfirmed = false;
                    youTubeAutoPlayArmed = false;
                    youTubeAutoPlayFinished = true;
                    return false;
                }
                return false;
            }

            // Step 2: Check whether YouTube is stuck on the previous full Watch-Page instead of Search Results.
            // Prefer tapping Collapse/Minimize or Search FIRST before GLOBAL_ACTION_BACK so YouTube never exits to Home.
            if (watchPageVisible && !youTubeSearchTypedAttempted) {
                if (!youTubeBackAttempted) {
                    youTubeBackAttempted = true;
                    AccessibilityNodeInfo collapseBtn = findNodeByViewIdSuffix(root, ":id/player_collapse_button");
                    if (collapseBtn == null) {
                        collapseBtn = findNodeByExactOrDesc(root, new String[]{"collapse", "minimize", "minimize player", "collapse video"});
                    }
                    if (collapseBtn != null) {
                        try {
                            if (performClickOnNodeOrParent(collapseBtn)) {
                                return false;
                            }
                        } finally {
                            safeRecycleIfNotRoot(collapseBtn, root);
                        }
                    }
                    if (tryTypeAndSubmitYouTubeSearch(root, youTubeTargetQuery)) {
                        youTubeSearchTypedAttempted = true;
                        return false;
                    }
                    performGlobalAction(GLOBAL_ACTION_BACK);
                    return false;
                }
                if (tryTypeAndSubmitYouTubeSearch(root, youTubeTargetQuery)) {
                    youTubeSearchTypedAttempted = true;
                    return false;
                }
            }

            // Step 3: Score search-result cards (token match first; Devanagari/Bengali fallback if needed).
            AccessibilityNodeInfo[] bestNodes = new AccessibilityNodeInfo[2]; // [0]=token match, [1]=non-Latin fallback
            String[] bestTitles = new String[]{"", ""};
            findBestYouTubeVideoCandidates(
                root,
                root,
                minCardWidthPx,
                minCardHeightPx,
                minTopPx,
                maxTopPx,
                sh,
                bestNodes,
                bestTitles
            );

            AccessibilityNodeInfo chosen = bestNodes[0] != null ? bestNodes[0] : bestNodes[1];
            String chosenTitle = bestNodes[0] != null ? bestTitles[0] : bestTitles[1];
            AccessibilityNodeInfo unused = bestNodes[0] != null ? bestNodes[1] : null;
            if (unused != null) {
                safeRecycleIfNotRoot(unused, root);
            }

            if (chosen != null) {
                try {
                    boolean clicked = performClickOnNodeOrParent(chosen);
                    if (!clicked) {
                        Rect r = new Rect();
                        chosen.getBoundsInScreen(r);
                        if (r.width() >= minCardWidthPx && r.height() >= minCardHeightPx) {
                            clicked = dispatchTapGesture(r.centerX(), r.centerY(), 60L);
                        }
                    }
                    if (clicked) {
                        youTubeCandidateTapped = true;
                        youTubeTappedAtMs = System.currentTimeMillis();
                        youTubeLastPickedTitle = chosenTitle != null ? chosenTitle.trim() : "";
                        // Do not report done yet — wait 1 poll tick to verify Watch-Page switch!
                        return false;
                    }
                } finally {
                    safeRecycleIfNotRoot(chosen, root);
                }
            }

            // Step 4: If no matching cards appeared yet and we haven't explicitly typed into Search, do it once.
            if (!youTubeSearchTypedAttempted && !youTubeTargetQuery.isEmpty()) {
                if (tryTypeAndSubmitYouTubeSearch(root, youTubeTargetQuery)) {
                    youTubeSearchTypedAttempted = true;
                }
            }
            return false;
        } catch (Exception ignored) {
            return false;
        } finally {
            safeRecycle(root);
        }
    }

    private boolean isYouTubeFullWatchPageVisible(AccessibilityNodeInfo root, int screenHeight) {
        AccessibilityNodeInfo watchPlayer = findNodeByViewIdSuffix(root, ":id/watch_player");
        if (watchPlayer == null) {
            watchPlayer = findNodeByViewIdSuffix(root, ":id/player_view");
        }
        if (watchPlayer == null) {
            watchPlayer = findNodeByViewIdSuffix(root, ":id/next_gen_watch_layout");
        }
        if (watchPlayer == null) return false;
        try {
            Rect r = new Rect();
            watchPlayer.getBoundsInScreen(r);
            return watchPlayer.isVisibleToUser() && r.height() >= (int) (screenHeight * 0.22f);
        } finally {
            safeRecycleIfNotRoot(watchPlayer, root);
        }
    }

    private boolean hasYouTubeAdIndicator(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo skipBtn = findNodeByViewIdSuffix(root, ":id/skip_ad_button");
        if (skipBtn == null) {
            skipBtn = findNodeByViewIdSuffix(root, ":id/skip_ad_button_text");
        }
        if (skipBtn != null) {
            boolean visible = skipBtn.isVisibleToUser();
            safeRecycleIfNotRoot(skipBtn, root);
            if (visible) return true;
        }
        AccessibilityNodeInfo adBadge = findNodeByExactOrDesc(root, new String[]{"sponsored", "ad", "skip ad"});
        if (adBadge != null) {
            boolean visible = adBadge.isVisibleToUser();
            safeRecycleIfNotRoot(adBadge, root);
            return visible;
        }
        return false;
    }

    private boolean tryTypeAndSubmitYouTubeSearch(AccessibilityNodeInfo root, String query) {
        if (query == null || query.trim().isEmpty()) return false;
        AccessibilityNodeInfo edit = findNodeByViewIdSuffix(root, ":id/search_edit_text");
        if (edit == null) {
            edit = findFirstEditableNode(root);
        }
        if (edit == null) {
            AccessibilityNodeInfo searchBtn = findNodeByViewIdSuffix(root, ":id/menu_item_1");
            if (searchBtn == null) {
                searchBtn = findNodeByExactOrDesc(root, new String[]{"search", "search youtube"});
            }
            if (searchBtn != null) {
                try {
                    return performClickOnNodeOrParent(searchBtn);
                } finally {
                    safeRecycleIfNotRoot(searchBtn, root);
                }
            }
            return false;
        }
        try {
            boolean typed = setTextOnNodeWithFallback(edit, query.trim());
            if (typed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                edit.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
            }
            return typed;
        } finally {
            safeRecycleIfNotRoot(edit, root);
        }
    }

    private void findBestYouTubeVideoCandidates(
        AccessibilityNodeInfo node,
        AccessibilityNodeInfo root,
        int minCardWidthPx,
        int minCardHeightPx,
        int minTopPx,
        int maxTopPx,
        int screenHeight,
        AccessibilityNodeInfo[] bestNodes,
        String[] bestTitles
    ) {
        if (node == null) return;
        if (bestNodes[0] != null) return;
        if (node.isVisibleToUser() && node.isClickable()) {
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            if (bounds.top >= minTopPx &&
                bounds.top <= maxTopPx &&
                bounds.height() >= minCardHeightPx &&
                bounds.width() >= minCardWidthPx) {
                CharSequence desc = node.getContentDescription();
                CharSequence txt = node.getText();
                String viewId = node.getViewIdResourceName();
                String combined = ((desc != null ? desc.toString() : "") + " " + (txt != null ? txt.toString() : "")).trim();
                com.jarvis.assistant.youtube.YouTubeSmartController.YouTubeCardMatchKind kind =
                    com.jarvis.assistant.youtube.YouTubeSmartController.evaluateYouTubeCardCandidate(
                        combined,
                        viewId,
                        bounds.top,
                        screenHeight,
                        youTubeTargetQuery,
                        youTubePreviousTitle,
                        youTubeAllowReplay
                    );
                if (kind == com.jarvis.assistant.youtube.YouTubeSmartController.YouTubeCardMatchKind.ELIGIBLE_TOKEN_MATCH) {
                    bestNodes[0] = AccessibilityNodeInfo.obtain(node);
                    bestTitles[0] = combined;
                    return;
                } else if (kind == com.jarvis.assistant.youtube.YouTubeSmartController.YouTubeCardMatchKind.ELIGIBLE_NON_LATIN_FALLBACK &&
                    bestNodes[1] == null) {
                    bestNodes[1] = AccessibilityNodeInfo.obtain(node);
                    bestTitles[1] = combined;
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                findBestYouTubeVideoCandidates(
                    child,
                    root,
                    minCardWidthPx,
                    minCardHeightPx,
                    minTopPx,
                    maxTopPx,
                    screenHeight,
                    bestNodes,
                    bestTitles
                );
                safeRecycle(child);
                if (bestNodes[0] != null) return;
            }
        }
    }

    // =========================================================================
    // Instagram DM Multi-Step Auto-Send
    // =========================================================================

    private boolean tryAdvanceInstagramDmFlow() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        try {
            CharSequence rootPkg = root.getPackageName();
            if (rootPkg == null || !"com.instagram.android".equals(rootPkg.toString())) {
                return false;
            }

            // 0. Display-name recipient search flow (when user gives a full name with spaces instead of @handle)
            if (instagramSearchStage == 1 && !instagramTargetRecipient.isEmpty()) {
                AccessibilityNodeInfo dmBtn = findNodeByViewIdSuffix(root, ":id/action_bar_inbox_button");
                if (dmBtn == null) {
                    dmBtn = findNodeByExactOrDesc(root, new String[]{
                        "messages", "messenger", "direct", "no unread messages", "unread messages"
                    });
                }
                if (dmBtn != null && performClickOnNodeOrParent(dmBtn)) {
                    instagramSearchStage = 2;
                    return false;
                }
            }
            if (instagramSearchStage == 2 && !instagramTargetRecipient.isEmpty()) {
                AccessibilityNodeInfo searchBox = findNodeByViewIdSuffix(root, ":id/search_edit_text");
                if (searchBox == null) {
                    searchBox = findFirstEditableNode(root);
                }
                if (searchBox == null) {
                    AccessibilityNodeInfo searchTrigger = findNodeByExactOrDesc(root, new String[]{"search", "ask meta ai or search"});
                    if (searchTrigger != null && performClickOnNodeOrParent(searchTrigger)) {
                        return false;
                    }
                } else if (setTextOnNodeWithFallback(searchBox, instagramTargetRecipient)) {
                    instagramSearchStage = 3;
                    return false;
                }
            }
            if (instagramSearchStage == 3 && !instagramTargetRecipient.isEmpty()) {
                String qLower = instagramTargetRecipient.toLowerCase(Locale.ROOT);
                AccessibilityNodeInfo match = findNodeContainingTextBelowTop(root, qLower, (int) (getRealScreenSize()[1] * 0.16f));
                if (match != null && performClickOnNodeOrParent(match)) {
                    instagramSearchStage = 0;
                    return false;
                }
            }

            // 1. Inside DM thread composer: type message and click exact Send button
            AccessibilityNodeInfo input = findNodeByViewIdSuffix(root, ":id/row_thread_composer_edittext");
            if ((input == null || !input.isVisibleToUser()) && instagramSearchStage == 0) {
                input = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (input == null || !input.isEditable()) {
                    input = findFirstEditableNode(root);
                }
            }

            if (input != null && input.isVisibleToUser()) {
                if (!instagramTypedAlready && !instagramTargetMessage.isEmpty()) {
                    if (setTextOnNodeWithFallback(input, instagramTargetMessage)) {
                        instagramTypedAlready = true;
                        return false; // Let Instagram render Send button before clicking
                    }
                }
                if (instagramTypedAlready || instagramTargetMessage.isEmpty()) {
                    AccessibilityNodeInfo sendBtn = findNodeByViewIdSuffix(root, ":id/row_thread_composer_button_send");
                    if (sendBtn == null) {
                        sendBtn = findNodeByExactOrDesc(root, new String[]{"send", "bhejein", "भेजें"});
                    }
                    if (sendBtn != null && sendBtn != input && performClickOnNodeOrParent(sendBtn)) {
                        return true;
                    }
                    if (triggerSubmitOnNode(root, input)) {
                        return true;
                    }
                }
                return false;
            }

            // 2. On Instagram profile screen: click "Message" button to open the DM thread
            AccessibilityNodeInfo messageBtn = findNodeByExactOrDesc(root, new String[]{"message", "संदेश"});
            if (messageBtn != null && performClickOnNodeOrParent(messageBtn)) {
                return false; // Next poll types & sends inside the thread
            }
            return false;
        } catch (Exception ignored) {
            return false;
        } finally {
            safeRecycle(root);
        }
    }

    @Nullable
    private AccessibilityNodeInfo findNodeContainingTextBelowTop(
        @Nullable AccessibilityNodeInfo node,
        String lowerQuery,
        int minTopY
    ) {
        if (node == null || lowerQuery == null || lowerQuery.isEmpty()) return null;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (!r.isEmpty() && r.top >= minTopY && node.isVisibleToUser() && !node.isEditable()) {
            CharSequence t = node.getText();
            CharSequence d = node.getContentDescription();
            String combined = ((t != null ? t.toString() : "") + " " + (d != null ? d.toString() : ""))
                .trim()
                .toLowerCase(Locale.ROOT);
            if (!combined.isEmpty() && combined.contains(lowerQuery)) {
                return node;
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo matched = findNodeContainingTextBelowTop(child, lowerQuery, minTopY);
                if (matched != null) {
                    if (matched != child) safeRecycle(child);
                    return matched;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    // =========================================================================
    // Swipe / Type / Search / Global Navigation
    // =========================================================================

    public boolean performSwipe(String direction, int rawCount) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return false;
        }
        final int count = Math.max(1, Math.min(5, rawCount));
        final String dir = direction != null ? direction.trim().toLowerCase(Locale.ROOT) : "up";

        for (int i = 0; i < count; i++) {
            final long delayMs = i * 420L;
            mainHandler.postDelayed(() -> dispatchSingleSwipe(dir), delayMs);
        }
        return true;
    }

    private void dispatchSingleSwipe(String dir) {
        // 1. Try semantic Accessibility scrollable node action first on non-Reel/Shorts standard scrollable lists
        if (trySemanticScrollIfAppropriate(dir)) {
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return;
        try {
            int[] size = getRealScreenSize();
            float w = size[0];
            float h = size[1];

            float startX = w * 0.50f;
            float startY = h * 0.76f;
            float endX = w * 0.50f;
            float endY = h * 0.24f;
            long durationMs = 300L;

            switch (dir) {
                case "down":
                    startX = w * 0.50f;
                    startY = h * 0.26f;
                    endX = w * 0.50f;
                    endY = h * 0.76f;
                    break;
                case "left":
                    startX = w * 0.82f;
                    startY = h * 0.50f;
                    endX = w * 0.18f;
                    endY = h * 0.50f;
                    durationMs = 260L;
                    break;
                case "right":
                    startX = w * 0.18f;
                    startY = h * 0.50f;
                    endX = w * 0.82f;
                    endY = h * 0.50f;
                    durationMs = 260L;
                    break;
                case "up":
                default:
                    startX = w * 0.50f;
                    startY = h * 0.76f;
                    endX = w * 0.50f;
                    endY = h * 0.24f;
                    break;
            }

            Path path = new Path();
            path.moveTo(startX, startY);
            path.lineTo(endX, endY);
            GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0L, durationMs);
            GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(stroke)
                .build();
            dispatchGesture(gesture, null, null);
        } catch (Exception ignored) {
        }
    }

    private boolean trySemanticScrollIfAppropriate(String dir) {
        // Keep physical swipe gesture for short-video/reel apps where gesture velocity triggers pager snapping
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        try {
            CharSequence pkgSeq = root.getPackageName();
            String pkg = pkgSeq != null ? pkgSeq.toString() : "";
            if ("com.instagram.android".equals(pkg)
                    || "com.google.android.youtube".equals(pkg)
                    || "com.zhiliaoapp.musically".equals(pkg)
                    || "com.ss.android.ugc.trill".equals(pkg)
                    || (("left".equals(dir) || "right".equals(dir))
                        && ("com.whatsapp".equals(pkg) || "com.whatsapp.w4b".equals(pkg)))) {
                return false;
            }
            int action = ("down".equals(dir) || "right".equals(dir))
                ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
            AccessibilityNodeInfo scrollable = findLargestScrollableNode(root);
            if (scrollable != null) {
                try {
                    return scrollable.performAction(action);
                } finally {
                    safeRecycleIfNotRoot(scrollable, root);
                }
            }
            return false;
        } catch (Exception ignored) {
            return false;
        } finally {
            safeRecycle(root);
        }
    }

    private AccessibilityNodeInfo findLargestScrollableNode(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isVisibleToUser() && node.isScrollable()) {
            return node;
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findLargestScrollableNode(child);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    public boolean typeText(String text, boolean submit) {
        return typeTextDetailed(text, submit, null).success;
    }

    public boolean typeText(String text, boolean submit, @Nullable String targetFieldHint) {
        return typeTextDetailed(text, submit, targetFieldHint).success;
    }

    public ActionOutcome typeTextDetailed(String text, boolean submit, @Nullable String targetFieldHint) {
        if (text == null) {
            return new ActionOutcome(false, "No text provided to type.");
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return new ActionOutcome(false, "Active screen window is unavailable.");
        }

        String pkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
        boolean isWhatsApp = isWhatsAppPackage(pkg);
        boolean isTelegram = isTelegramPackage(pkg);
        boolean isFacebook = isFacebookPackage(pkg);
        String hintLower = targetFieldHint != null ? targetFieldHint.trim().toLowerCase(Locale.ROOT) : "";
        boolean explicitlySearching = hintLower.contains("search");
        boolean typedIntoWhatsAppComposer = false;
        boolean typedIntoTelegramComposer = false;
        boolean typedIntoFacebookComposer = false;
        boolean typed = false;

        try {
            AccessibilityNodeInfo target = null;
            if (isWhatsApp && !explicitlySearching) {
                // Inside WhatsApp chat, prioritize the genuine chat composer (:id/entry) so replies never miss
                target = findWhatsAppComposerEntry(root, pkg);
            } else if (isTelegram && !explicitlySearching) {
                // Inside Telegram chat, prioritize bottom composer (never top Search field)
                target = findTelegramComposerEntry(root, pkg);
            } else if (isFacebook && !explicitlySearching) {
                // Inside Main Facebook in-app chat, prioritize genuine chat composer (never feed comment/search)
                target = findFacebookComposerEntry(root, pkg);
            }
            if (target == null && !hintLower.isEmpty()) {
                target = findMatchingEditableNode(root, hintLower);
            }
            if (target == null) {
                AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (focused != null && focused.isEditable() && focused.isVisibleToUser()) {
                    target = focused;
                } else {
                    safeRecycleIfNotRoot(focused, root);
                }
            }
            if (target == null) {
                target = findFirstEditableNode(root);
            }
            if (target == null) {
                return new ActionOutcome(false, "No editable input box found on screen.");
            }

            try {
                typedIntoWhatsAppComposer = isWhatsAppChatComposer(target, pkg);
                typedIntoTelegramComposer = isTelegramChatComposer(target, pkg);
                typedIntoFacebookComposer = isFacebookChatComposer(target, pkg);
                typed = setTextOnNodeWithFallback(target, text);
            } finally {
                safeRecycleIfNotRoot(target, root);
            }
        } finally {
            safeRecycle(root);
        }

        if (!typed) {
            return new ActionOutcome(false, "Failed to enter text into the input box.");
        }
        if (!submit) {
            return new ActionOutcome(true, "Typed \"" + text + "\"");
        }

        // Off-main-thread verified submit on a FRESH accessibility tree (never stale pre-type root!)
        boolean offMainThread = Looper.myLooper() != Looper.getMainLooper();
        if (typedIntoWhatsAppComposer) {
            if (offMainThread) {
                sleepQuietly(280L); // Allow WhatsApp to finish swapping Voice Note -> Send button
            }
            for (int attempt = 0; attempt < 3; attempt++) {
                AccessibilityNodeInfo freshRoot = getRootInActiveWindow();
                if (freshRoot != null) {
                    try {
                        String freshPkg = freshRoot.getPackageName() != null ? freshRoot.getPackageName().toString() : pkg;
                        if (isWhatsAppPackage(freshPkg)) {
                            AccessibilityNodeInfo freshEntry = findWhatsAppComposerEntry(freshRoot, freshPkg);
                            if (freshEntry != null) {
                                try {
                                    // If WhatsApp dropped the text on first attempt, re-apply via clipboard paste
                                    if (isEditableNodeEffectivelyEmpty(freshEntry) && attempt == 0) {
                                        pasteTextIntoNode(freshEntry, text);
                                    } else if (!isEditableNodeEffectivelyEmpty(freshEntry)) {
                                        if (clickWhatsAppSendButtonVerified(freshRoot, freshPkg, freshEntry)) {
                                            if (!offMainThread) {
                                                return new ActionOutcome(true, "Typed and sent WhatsApp message: \"" + text + "\"");
                                            }
                                            sleepQuietly(220L);
                                            boolean verifiedCleared = false;
                                            AccessibilityNodeInfo postRoot = getRootInActiveWindow();
                                            if (postRoot != null) {
                                                try {
                                                    String postPkg = postRoot.getPackageName() != null ? postRoot.getPackageName().toString() : freshPkg;
                                                    AccessibilityNodeInfo postEntry = findWhatsAppComposerEntry(postRoot, postPkg);
                                                    if (postEntry != null) {
                                                        try {
                                                            verifiedCleared = isEditableNodeEffectivelyEmpty(postEntry);
                                                        } finally {
                                                            safeRecycleIfNotRoot(postEntry, postRoot);
                                                        }
                                                    } else {
                                                        verifiedCleared = true;
                                                    }
                                                } finally {
                                                    safeRecycle(postRoot);
                                                }
                                            }
                                            if (verifiedCleared) {
                                                return new ActionOutcome(true, "Typed and sent WhatsApp message: \"" + text + "\"");
                                            }
                                        }
                                    }
                                } finally {
                                    safeRecycleIfNotRoot(freshEntry, freshRoot);
                                }
                            }
                        }
                    } finally {
                        safeRecycle(freshRoot);
                    }
                }
                if (!offMainThread) break;
                sleepQuietly(260L);
            }
            return new ActionOutcome(
                false,
                "Typed \"" + text + "\" in WhatsApp, but Send could not be confirmed (voice-note button protected)."
            );
        }

        if (typedIntoTelegramComposer) {
            if (offMainThread) {
                sleepQuietly(280L); // Allow Telegram to finish swapping Mic/Video-note -> Send button
            }
            for (int attempt = 0; attempt < 3; attempt++) {
                AccessibilityNodeInfo freshRoot = getRootInActiveWindow();
                if (freshRoot != null) {
                    try {
                        String freshPkg = freshRoot.getPackageName() != null ? freshRoot.getPackageName().toString() : pkg;
                        if (isTelegramPackage(freshPkg)) {
                            AccessibilityNodeInfo freshEntry = findTelegramComposerEntry(freshRoot, freshPkg);
                            if (freshEntry != null) {
                                try {
                                    if (isEditableNodeEffectivelyEmpty(freshEntry) && attempt == 0) {
                                        pasteTextIntoNode(freshEntry, text);
                                    } else if (!isEditableNodeEffectivelyEmpty(freshEntry)) {
                                        if (clickTelegramSendButtonVerified(freshRoot, freshPkg, freshEntry)) {
                                            if (!offMainThread) {
                                                return new ActionOutcome(true, "Typed and sent Telegram message: \"" + text + "\"");
                                            }
                                            sleepQuietly(220L);
                                            boolean verifiedCleared = false;
                                            AccessibilityNodeInfo postRoot = getRootInActiveWindow();
                                            if (postRoot != null) {
                                                try {
                                                    String postPkg = postRoot.getPackageName() != null ? postRoot.getPackageName().toString() : freshPkg;
                                                    AccessibilityNodeInfo postEntry = findTelegramComposerEntry(postRoot, postPkg);
                                                    if (postEntry != null) {
                                                        try {
                                                            verifiedCleared = isEditableNodeEffectivelyEmpty(postEntry);
                                                        } finally {
                                                            safeRecycleIfNotRoot(postEntry, postRoot);
                                                        }
                                                    } else {
                                                        verifiedCleared = true;
                                                    }
                                                } finally {
                                                    safeRecycle(postRoot);
                                                }
                                            }
                                            if (verifiedCleared) {
                                                return new ActionOutcome(true, "Typed and sent Telegram message: \"" + text + "\"");
                                            }
                                        }
                                    }
                                } finally {
                                    safeRecycleIfNotRoot(freshEntry, freshRoot);
                                }
                            }
                        }
                    } finally {
                        safeRecycle(freshRoot);
                    }
                }
                if (!offMainThread) break;
                sleepQuietly(260L);
            }
            return new ActionOutcome(
                false,
                "Typed \"" + text + "\" in Telegram, but Send could not be confirmed (voice/video button protected)."
            );
        }

        if (typedIntoFacebookComposer) {
            if (offMainThread) {
                sleepQuietly(280L); // Allow Facebook composer to swap Thumbs-Up / Mic -> Send button
            }
            for (int attempt = 0; attempt < 3; attempt++) {
                AccessibilityNodeInfo freshRoot = getRootInActiveWindow();
                if (freshRoot != null) {
                    try {
                        String freshPkg = freshRoot.getPackageName() != null ? freshRoot.getPackageName().toString() : pkg;
                        if (isFacebookPackage(freshPkg)) {
                            AccessibilityNodeInfo freshEntry = findFacebookComposerEntry(freshRoot, freshPkg);
                            if (freshEntry != null) {
                                try {
                                    if (isEditableNodeEffectivelyEmpty(freshEntry) && attempt == 0) {
                                        pasteTextIntoNode(freshEntry, text);
                                    } else if (!isEditableNodeEffectivelyEmpty(freshEntry)) {
                                        if (clickFacebookSendButtonVerified(freshRoot, freshPkg, freshEntry)) {
                                            if (!offMainThread) {
                                                return new ActionOutcome(true, "Typed and sent Facebook message: \"" + text + "\"");
                                            }
                                            sleepQuietly(240L);
                                            boolean verifiedCleared = false;
                                            AccessibilityNodeInfo postRoot = getRootInActiveWindow();
                                            if (postRoot != null) {
                                                try {
                                                    String postPkg = postRoot.getPackageName() != null ? postRoot.getPackageName().toString() : freshPkg;
                                                    AccessibilityNodeInfo postEntry = findFacebookComposerEntry(postRoot, postPkg);
                                                    if (postEntry != null) {
                                                        try {
                                                            verifiedCleared = isEditableNodeEffectivelyEmpty(postEntry);
                                                        } finally {
                                                            safeRecycleIfNotRoot(postEntry, postRoot);
                                                        }
                                                    } else {
                                                        verifiedCleared = true;
                                                    }
                                                } finally {
                                                    safeRecycle(postRoot);
                                                }
                                            }
                                            if (verifiedCleared) {
                                                return new ActionOutcome(true, "Typed and sent Facebook message: \"" + text + "\"");
                                            }
                                        }
                                    }
                                } finally {
                                    safeRecycleIfNotRoot(freshEntry, freshRoot);
                                }
                            }
                        }
                    } finally {
                        safeRecycle(freshRoot);
                    }
                }
                if (!offMainThread) break;
                sleepQuietly(260L);
            }
            return new ActionOutcome(
                false,
                "Typed \"" + text + "\" in Facebook chat, but Send could not be confirmed (thumbs-up/mic protected)."
            );
        }

        // Standard apps (Search bars, Instagram, browsers, etc.): wait briefly and submit on a FRESH tree
        if (offMainThread) {
            sleepQuietly(180L);
        }
        AccessibilityNodeInfo freshRoot = getRootInActiveWindow();
        if (freshRoot != null) {
            try {
                AccessibilityNodeInfo freshFocused = freshRoot.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                try {
                    triggerSubmitOnNode(freshRoot, freshFocused);
                } finally {
                    safeRecycleIfNotRoot(freshFocused, freshRoot);
                }
            } finally {
                safeRecycle(freshRoot);
            }
        }
        return new ActionOutcome(true, "Typed \"" + text + "\"");
    }

    private boolean setTextViaActionOnly(@Nullable AccessibilityNodeInfo node, String text) {
        if (node == null) return false;
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    }

    private boolean pasteTextIntoNode(@Nullable AccessibilityNodeInfo node, String text) {
        if (node == null) return false;
        try {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return false;
            cm.setPrimaryClip(ClipData.newPlainText("jarvis_input", text));
            String existing = getEffectiveEditableText(node);
            if (!existing.isEmpty()) {
                Bundle sel = new Bundle();
                sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0);
                sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existing.length());
                node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
            }
            return node.performAction(AccessibilityNodeInfo.ACTION_PASTE);
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean verifyNodeHasTypedText(@Nullable AccessibilityNodeInfo node, String expectedText) {
        if (node == null || expectedText == null || expectedText.trim().isEmpty()) return false;
        try {
            node.refresh();
        } catch (Exception ignored) {
        }
        String current = getEffectiveEditableText(node);
        if (current.isEmpty()) return false;
        String exp = expectedText.trim();
        return current.equals(exp) || current.contains(exp) || exp.startsWith(current);
    }

    private boolean setTextOnNodeWithFallback(AccessibilityNodeInfo node, String text) {
        if (node == null) return false;
        boolean offMainThread = Looper.myLooper() != Looper.getMainLooper();

        // Strategy 1: Semantic focus + ACTION_SET_TEXT
        boolean setOk = setTextViaActionOnly(node, text);
        if (offMainThread) {
            sleepQuietly(75L);
        }
        if (setOk && (!offMainThread || text.trim().isEmpty() || verifyNodeHasTypedText(node, text))) {
            return true;
        }

        // Strategy 2 (Off main thread): Physical tap on input center to wake OEM EditText focus, then retry ACTION_SET_TEXT
        if (offMainThread) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.width() > 16 && r.height() > 14) {
                dispatchBlockingTap(r.centerX(), r.centerY(), 50L);
                sleepQuietly(150L);
                try {
                    node.refresh();
                } catch (Exception ignored) {
                }
                if (setTextViaActionOnly(node, text)) {
                    sleepQuietly(75L);
                    if (text.trim().isEmpty() || verifyNodeHasTypedText(node, text)) {
                        return true;
                    }
                }
            }
        }

        // Strategy 3: Clipboard + ACTION_PASTE fallback for custom EditTexts / WebViews
        boolean pasted = pasteTextIntoNode(node, text);
        if (offMainThread && pasted) {
            sleepQuietly(75L);
            if (text.trim().isEmpty() || verifyNodeHasTypedText(node, text)) {
                return true;
            }
        }
        if (offMainThread && !text.trim().isEmpty()) {
            return verifyNodeHasTypedText(node, text);
        }
        return setOk || pasted;
    }

    public boolean pressEnterOrSubmit() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        try {
            String pkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
            AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            try {
                // Inside WhatsApp or Telegram chat composer, Enter inserts a newline by default — tap verified Send instead!
                if (isWhatsAppPackage(pkg) && (isWhatsAppChatComposer(focused, pkg) || !isWhatsAppSearchField(focused))) {
                    AccessibilityNodeInfo entry = findWhatsAppComposerEntry(root, pkg);
                    if (entry != null) {
                        try {
                            return clickWhatsAppSendButtonVerified(root, pkg, entry);
                        } finally {
                            safeRecycleIfNotRoot(entry, root);
                        }
                    }
                }
                if (isTelegramPackage(pkg) && (isTelegramChatComposer(focused, pkg) || !isTelegramSearchField(focused))) {
                    AccessibilityNodeInfo entry = findTelegramComposerEntry(root, pkg);
                    if (entry != null) {
                        try {
                            return clickTelegramSendButtonVerified(root, pkg, entry);
                        } finally {
                            safeRecycleIfNotRoot(entry, root);
                        }
                    }
                }
                if (isFacebookPackage(pkg) && (isFacebookChatComposer(focused, pkg) || !isFacebookSearchField(focused))) {
                    AccessibilityNodeInfo entry = findFacebookComposerEntry(root, pkg);
                    if (entry != null) {
                        try {
                            return clickFacebookSendButtonVerified(root, pkg, entry);
                        } finally {
                            safeRecycleIfNotRoot(entry, root);
                        }
                    }
                }
                return triggerSubmitOnNode(root, focused);
            } finally {
                safeRecycleIfNotRoot(focused, root);
            }
        } finally {
            safeRecycle(root);
        }
    }

    public boolean searchOnScreen(String query) {
        if (query == null || query.trim().isEmpty()) return false;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;

        try {
            AccessibilityNodeInfo editable = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (editable != null && editable.isEditable() && editable.isVisibleToUser()) {
                return typeText(query.trim(), true);
            }

            AccessibilityNodeInfo searchBtn = findSearchTriggerNode(root);
            if (searchBtn != null && performClickOnNodeOrParent(searchBtn)) {
                final String trimmedQuery = query.trim();
                mainHandler.postDelayed(() -> typeText(trimmedQuery, true), 480L);
                return true;
            }

            return typeText(query.trim(), true);
        } finally {
            safeRecycle(root);
        }
    }

    public boolean performGlobalNav(String navCommand) {
        if (navCommand == null) return false;
        switch (navCommand.trim().toLowerCase(Locale.ROOT)) {
            case "back":
                return performGlobalAction(GLOBAL_ACTION_BACK);
            case "home":
                return performGlobalAction(GLOBAL_ACTION_HOME);
            case "recents":
                return performGlobalAction(GLOBAL_ACTION_RECENTS);
            case "notifications":
            case "notification_shade":
                return performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
            case "quick_settings":
                return performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS);
            case "split_screen":
            case "toggle_split_screen":
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    return performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN);
                }
                return false;
            case "power_dialog":
                return performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
            case "lock_screen":
            case "lock":
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    return performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
                }
                return false;
            case "screenshot":
            case "take_screenshot":
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    return performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT);
                }
                return false;
            default:
                return false;
        }
    }

    public boolean hasVisibleImeWindow() {
        try {
            List<android.view.accessibility.AccessibilityWindowInfo> windows = getWindows();
            if (windows == null) return false;
            for (android.view.accessibility.AccessibilityWindowInfo win : windows) {
                if (win != null && win.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public ActionOutcome performEditingCommand(String command) {
        String cmd = command != null ? command.trim().toLowerCase(Locale.ROOT) : "";
        if ("dismiss_keyboard".equals(cmd) || "hide_keyboard".equals(cmd) || "close_keyboard".equals(cmd)) {
            if (hasVisibleImeWindow()) {
                boolean ok = performGlobalAction(GLOBAL_ACTION_BACK);
                return new ActionOutcome(ok, ok ? "Dismissed on-screen keyboard" : "Could not dismiss keyboard");
            }
            return new ActionOutcome(true, "On-screen keyboard is already hidden");
        }

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return new ActionOutcome(false, "Active screen window is unavailable.");
        }
        AccessibilityNodeInfo target = null;
        try {
            target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (target == null || !target.isEditable() || !target.isVisibleToUser()) {
                safeRecycleIfNotRoot(target, root);
                target = findFirstEditableNode(root);
            }
            if (target == null) {
                return new ActionOutcome(false, "No active text input field found for \"" + cmd + "\".");
            }

            String existing = getEffectiveEditableText(target);
            switch (cmd) {
                case "select_all": {
                    Bundle sel = new Bundle();
                    sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0);
                    sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existing.length());
                    boolean ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
                    return new ActionOutcome(ok, ok ? "Selected all text" : "Select all failed");
                }
                case "copy":
                case "cut": {
                    int selStart = target.getTextSelectionStart();
                    int selEnd = target.getTextSelectionEnd();
                    if ((selStart < 0 || selEnd <= selStart) && !existing.isEmpty()) {
                        Bundle sel = new Bundle();
                        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0);
                        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existing.length());
                        target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
                    }
                    boolean ok = target.performAction("cut".equals(cmd)
                        ? AccessibilityNodeInfo.ACTION_CUT
                        : AccessibilityNodeInfo.ACTION_COPY);
                    return new ActionOutcome(ok, ok ? ("cut".equals(cmd) ? "Cut text" : "Copied text") : "Failed to " + cmd + " text");
                }
                case "paste": {
                    target.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                    boolean ok = target.performAction(AccessibilityNodeInfo.ACTION_PASTE);
                    return new ActionOutcome(ok, ok ? "Pasted clipboard text" : "Paste failed");
                }
                case "clear_text":
                case "clear": {
                    Bundle args = new Bundle();
                    args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "");
                    boolean ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                    return new ActionOutcome(ok, ok ? "Cleared input field" : "Failed to clear text");
                }
                case "backspace":
                case "delete_char": {
                    if (existing.isEmpty()) {
                        return new ActionOutcome(true, "Input field is already empty");
                    }
                    String trimmed = existing.substring(0, existing.length() - 1);
                    Bundle args = new Bundle();
                    args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, trimmed);
                    boolean ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                    return new ActionOutcome(ok, ok ? "Deleted last character" : "Backspace failed");
                }
                default:
                    return new ActionOutcome(false, "Unsupported editing command: " + cmd);
            }
        } finally {
            safeRecycleIfNotRoot(target, root);
            safeRecycle(root);
        }
    }

    public ActionOutcome scrollBoundary(boolean toTop) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        boolean semanticScrolled = false;
        if (root != null) {
            try {
                AccessibilityNodeInfo scrollable = findLargestScrollableNode(root);
                if (scrollable != null) {
                    try {
                        int action = toTop
                            ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                            : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
                        for (int i = 0; i < 4; i++) {
                            if (!scrollable.performAction(action)) break;
                            semanticScrolled = true;
                        }
                    } finally {
                        safeRecycleIfNotRoot(scrollable, root);
                    }
                }
            } finally {
                safeRecycle(root);
            }
        }
        boolean ok = semanticScrolled || performSwipe(toTop ? "down" : "up", 4);
        return new ActionOutcome(
            ok,
            ok
                ? (toTop ? "Scrolled to top of screen" : "Scrolled to bottom of screen")
                : (toTop ? "Could not scroll to top" : "Could not scroll to bottom")
        );
    }

    public ActionOutcome doubleTapAtCoordinates(float rawX, float rawY, boolean normalized1000) {
        int[] size = getRealScreenSize();
        int sw = size[0];
        int sh = size[1];
        float px = normalized1000 ? (rawX / 1000f) * sw : rawX;
        float py = normalized1000 ? (rawY / 1000f) * sh : rawY;
        float clampedX = Math.max(4f, Math.min(sw - 4f, px));
        float clampedY = Math.max(4f, Math.min(sh - 4f, py));
        boolean ok = dispatchDoubleTapGesture(clampedX, clampedY);
        return new ActionOutcome(
            ok,
            ok
                ? "Double-tapped at (" + Math.round(clampedX) + ", " + Math.round(clampedY) + ")"
                : "Double-tap failed"
        );
    }

    private boolean dispatchDoubleTapGesture(float x, float y) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false;
        try {
            Path p1 = new Path();
            p1.moveTo(x, y);
            Path p2 = new Path();
            p2.moveTo(x, y);
            GestureDescription.StrokeDescription s1 = new GestureDescription.StrokeDescription(p1, 0L, 45L);
            GestureDescription.StrokeDescription s2 = new GestureDescription.StrokeDescription(p2, 115L, 45L);
            GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(s1)
                .addStroke(s2)
                .build();
            return dispatchGesture(gesture, null, null);
        } catch (Exception ignored) {
            return false;
        }
    }

    public ActionOutcome dragCoordinates(
        float rawStartX,
        float rawStartY,
        float rawEndX,
        float rawEndY,
        boolean normalized1000
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return new ActionOutcome(false, "Gesture drag requires Android 7.0+");
        }
        int[] size = getRealScreenSize();
        int sw = size[0];
        int sh = size[1];
        float sx = normalized1000 ? (rawStartX / 1000f) * sw : rawStartX;
        float sy = normalized1000 ? (rawStartY / 1000f) * sh : rawStartY;
        float ex = normalized1000 ? (rawEndX / 1000f) * sw : rawEndX;
        float ey = normalized1000 ? (rawEndY / 1000f) * sh : rawEndY;
        sx = Math.max(4f, Math.min(sw - 4f, sx));
        sy = Math.max(4f, Math.min(sh - 4f, sy));
        ex = Math.max(4f, Math.min(sw - 4f, ex));
        ey = Math.max(4f, Math.min(sh - 4f, ey));
        try {
            Path path = new Path();
            path.moveTo(sx, sy);
            path.lineTo(ex, ey);
            GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0L, 360L);
            GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(stroke)
                .build();
            boolean ok = dispatchGesture(gesture, null, null);
            return new ActionOutcome(
                ok,
                ok
                    ? "Dragged from (" + Math.round(sx) + ", " + Math.round(sy) + ") to (" + Math.round(ex) + ", " + Math.round(ey) + ")"
                    : "Drag gesture failed"
            );
        } catch (Exception e) {
            return new ActionOutcome(false, "Drag error: " + e.getMessage());
        }
    }

    public ActionOutcome pinchZoomGesture(boolean zoomIn) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return new ActionOutcome(false, "Pinch zoom requires Android 7.0+");
        }
        int[] size = getRealScreenSize();
        float cx = size[0] * 0.5f;
        float cy = size[1] * 0.5f;
        float nearOffset = Math.min(size[0], size[1]) * 0.08f;
        float farOffset = Math.min(size[0], size[1]) * 0.30f;

        float f1StartX = cx - (zoomIn ? nearOffset : farOffset);
        float f1StartY = cy - (zoomIn ? nearOffset : farOffset);
        float f1EndX = cx - (zoomIn ? farOffset : nearOffset);
        float f1EndY = cy - (zoomIn ? farOffset : nearOffset);

        float f2StartX = cx + (zoomIn ? nearOffset : farOffset);
        float f2StartY = cy + (zoomIn ? nearOffset : farOffset);
        float f2EndX = cx + (zoomIn ? farOffset : nearOffset);
        float f2EndY = cy + (zoomIn ? farOffset : nearOffset);

        try {
            Path p1 = new Path();
            p1.moveTo(f1StartX, f1StartY);
            p1.lineTo(f1EndX, f1EndY);

            Path p2 = new Path();
            p2.moveTo(f2StartX, f2StartY);
            p2.lineTo(f2EndX, f2EndY);

            GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p1, 0L, 320L))
                .addStroke(new GestureDescription.StrokeDescription(p2, 0L, 320L))
                .build();
            boolean ok = dispatchGesture(gesture, null, null);
            return new ActionOutcome(ok, ok ? (zoomIn ? "Zoomed in on screen" : "Zoomed out on screen") : "Pinch gesture failed");
        } catch (Exception e) {
            return new ActionOutcome(false, "Pinch gesture error: " + e.getMessage());
        }
    }

    /**
     * Opens the Android Quick Settings shade, finds the requested Quick Settings tile across OEM skins
     * (Stock Android, MIUI/HyperOS, Samsung OneUI, ColorOS/OxygenOS, FuntouchOS, Hello UI), toggles it,
     * and collapses the shade back cleanly.
     */
    public ActionOutcome toggleQuickSettingsTile(String rawTileQuery) {
        String query = rawTileQuery != null ? rawTileQuery.trim().toLowerCase(Locale.ROOT) : "";
        if (query.isEmpty()) {
            return new ActionOutcome(false, "Missing Quick Settings tile name to toggle.");
        }
        String[] synonyms = resolveQuickTileSynonyms(query);

        if (!performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)) {
            return new ActionOutcome(false, "Could not open Android Quick Settings shade.");
        }

        try {
            Thread.sleep(680L);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }

        boolean toggled = false;
        String matchedTileLabel = rawTileQuery.trim();

        for (int pass = 0; pass < 2 && !toggled; pass++) {
            for (String candidate : synonyms) {
                ActionOutcome res = clickByTextDetailed(candidate);
                if (res.success) {
                    toggled = true;
                    matchedTileLabel = candidate;
                    break;
                }
            }
            if (!toggled && pass == 0) {
                // Expand full Quick Settings grid (second swipe down) in case tile is below the first row
                performSwipe("down", 1);
                try {
                    Thread.sleep(520L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        try {
            Thread.sleep(360L);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        performGlobalAction(GLOBAL_ACTION_BACK);

        return new ActionOutcome(
            toggled,
            toggled
                ? "Toggled Quick Settings tile: " + matchedTileLabel
                : "Opened Quick Settings shade, but could not locate tile \"" + rawTileQuery.trim() + "\"."
        );
    }

    private String[] resolveQuickTileSynonyms(String q) {
        if (q.contains("wifi") || q.contains("wi-fi") || q.contains("internet")) {
            return new String[]{"wi-fi", "wifi", "internet", "wlan"};
        }
        if (q.contains("bluetooth") || q.equals("bt")) {
            return new String[]{"bluetooth"};
        }
        if (q.contains("hotspot") || q.contains("tether")) {
            return new String[]{"hotspot", "personal hotspot", "mobile hotspot", "wi-fi hotspot"};
        }
        if (q.contains("mobile data") || q.equals("data") || q.contains("cellular")) {
            return new String[]{"mobile data", "cellular data", "internet", "data"};
        }
        if (q.contains("airplane") || q.contains("flight")) {
            return new String[]{"airplane mode", "aeroplane mode", "flight mode", "airplane"};
        }
        if (q.contains("rotate") || q.contains("orientation") || q.contains("portrait")) {
            return new String[]{"auto-rotate", "auto rotate", "portrait", "landscape"};
        }
        if (q.contains("dark") || q.contains("night")) {
            return new String[]{"dark theme", "dark mode", "night mode"};
        }
        if (q.contains("battery") || q.contains("power") || q.contains("saver")) {
            return new String[]{"battery saver", "power saving", "ultra battery saver"};
        }
        if (q.contains("location") || q.contains("gps")) {
            return new String[]{"location", "gps"};
        }
        if (q.contains("dnd") || q.contains("disturb")) {
            return new String[]{"do not disturb", "dnd"};
        }
        if (q.contains("torch") || q.contains("flash")) {
            return new String[]{"flashlight", "torch"};
        }
        return new String[]{q};
    }

    /**
     * Opens the Android Notification Shade, extracts visible notification titles & messages,
     * and collapses the shade back so JARVIS can read notifications aloud hands-free.
     */
    public ActionOutcome readActiveNotificationsFromShade() {
        if (!performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)) {
            return new ActionOutcome(false, "Could not open Android Notification Shade.");
        }
        try {
            Thread.sleep(680L);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }

        ScreenSnapshot snap = inspectCurrentScreen();
        List<String> lines = new ArrayList<>();
        for (InspectedElement el : snap.elements) {
            String txt = !el.text.isEmpty() ? el.text : el.desc;
            if (txt.isEmpty() || txt.length() < 2) continue;
            String lower = txt.toLowerCase(Locale.ROOT);
            if (lower.equals("clear all") || lower.equals("manage") || lower.equals("history")
                    || lower.equals("silent") || lower.equals("alerting") || lower.equals("notifications")) {
                continue;
            }
            if (!lines.contains(txt)) {
                lines.add(txt);
                if (lines.size() >= 18) break;
            }
        }

        performGlobalAction(GLOBAL_ACTION_BACK);
        if (lines.isEmpty()) {
            return new ActionOutcome(true, "No unread notifications visible in the notification shade.");
        }
        StringBuilder sb = new StringBuilder("Active notifications: ");
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append(" | ");
            sb.append(lines.get(i));
        }
        return new ActionOutcome(true, sb.toString());
    }

    public ActionOutcome clearAllNotificationsFromShade() {
        if (!performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)) {
            return new ActionOutcome(false, "Could not open Android Notification Shade.");
        }
        try {
            Thread.sleep(650L);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }

        String[] clearLabels = new String[]{
            "clear all", "clear", "dismiss all", "clear notifications", "delete all", "सभी साफ़ करें", "সব মুছুন"
        };
        boolean cleared = false;
        for (String lbl : clearLabels) {
            if (clickByTextDetailed(lbl).success) {
                cleared = true;
                break;
            }
        }
        if (!cleared) {
            performGlobalAction(GLOBAL_ACTION_BACK);
        }
        return new ActionOutcome(
            true,
            cleared ? "Cleared all notifications." : "Checked notification shade (no clearable notifications found)."
        );
    }

    // =========================================================================
    // OEM-Aware Background Recent Apps Closer & JARVIS-Safe Clear All Engine
    // =========================================================================

    private static class RecentsCard {
        final String label;
        final String normalizedLabel;
        final Rect bounds;
        final boolean isJarvis;

        RecentsCard(String label, Rect bounds, boolean isJarvis) {
            this.label = label;
            this.normalizedLabel = label.toLowerCase(Locale.ROOT);
            this.bounds = bounds;
            this.isJarvis = isJarvis;
        }
    }

    /**
     * Closes a specific recent/background app via Android Recents Accessibility dismissal,
     * with an automatic fallback to Android App Info -> Force Stop when the app is not in Recents
     * or resists swipe dismissal. Strictly refuses to close JARVIS itself.
     * MUST be called from a background worker thread (never the main UI thread).
     */
    public ActionOutcome closeRecentApp(@Nullable String requestedAppName, @Nullable String resolvedPackageName) {
        String displayName = requestedAppName != null && !requestedAppName.trim().isEmpty()
            ? requestedAppName.trim()
            : (resolvedPackageName != null ? resolvedPackageName.trim() : "");
        String targetLower = displayName.toLowerCase(Locale.ROOT);
        String targetPkgLower = resolvedPackageName != null ? resolvedPackageName.trim().toLowerCase(Locale.ROOT) : "";
        String selfPkgLower = getPackageName().toLowerCase(Locale.ROOT);

        if (targetLower.isEmpty() && targetPkgLower.isEmpty()) {
            return new ActionOutcome(false, "Please specify which app to close.");
        }
        if (targetLower.contains("jarvis") || (!targetPkgLower.isEmpty() && targetPkgLower.equals(selfPkgLower))) {
            return new ActionOutcome(false, "I kept JARVIS running so I can stay listening for you.");
        }

        boolean wasJarvisForeground = selfPkgLower.equals(getForegroundPackageName().toLowerCase(Locale.ROOT));
        int[] screenSize = getRealScreenSize();
        int sw = screenSize[0];
        int sh = screenSize[1];

        // Stage 1: Open Android Recents & locate/dismiss the target app card
        if (performGlobalAction(GLOBAL_ACTION_RECENTS)) {
            sleepQuietly(680L);

            boolean dismissedInRecents = false;
            boolean isGridLayout = false;

            // Scan initial view, then swipe through Recents up to 6 times (left/right or up/down)
            for (int sweep = 0; sweep <= 6; sweep++) {
                List<RecentsCard> cards = collectVisibleRecentsCards(sw, sh);
                if (cards.isEmpty() && isRecentsEmptyVisible()) {
                    break;
                }
                if (!cards.isEmpty()) {
                    isGridLayout = detectTwoColumnRecentsGrid(cards, sw);
                }

                RecentsCard match = findMatchingRecentsCard(cards, targetLower, targetPkgLower);
                if (match != null && !match.isJarvis) {
                    boolean swiped = dispatchCardDismissSwipe(match, sw, sh, isGridLayout);
                    if (swiped) {
                        sleepQuietly(480L);
                        // Verify removal; retry one firmer swipe if OEM animation resisted
                        List<RecentsCard> afterCards = collectVisibleRecentsCards(sw, sh);
                        RecentsCard stillThere = findMatchingRecentsCard(afterCards, targetLower, targetPkgLower);
                        if (stillThere != null && !stillThere.isJarvis) {
                            dispatchCardDismissSwipe(stillThere, sw, sh, isGridLayout);
                            sleepQuietly(460L);
                        }
                        dismissedInRecents = true;
                        break;
                    }
                }

                if (sweep < 6) {
                    // Browse Recents cards (direction 0..3 goes forward, 4..5 checks opposite side)
                    if (isGridLayout) {
                        dispatchBlockingSwipe(sw * 0.50f, sh * 0.72f, sw * 0.50f, sh * 0.28f, 260L);
                    } else if (sweep < 4) {
                        dispatchBlockingSwipe(sw * 0.24f, sh * 0.50f, sw * 0.80f, sh * 0.50f, 240L);
                    } else {
                        dispatchBlockingSwipe(sw * 0.80f, sh * 0.50f, sw * 0.24f, sh * 0.50f, 240L);
                    }
                    sleepQuietly(380L);
                }
            }

            if (dismissedInRecents) {
                returnFromRecentsSafely(wasJarvisForeground);
                return new ActionOutcome(true, "Closed " + displayName + " from recent apps.");
            }
            returnFromRecentsSafely(wasJarvisForeground);
        }

        // Stage 2 Fallback: Open App Info Settings and perform Accessibility Force Stop
        if (!targetPkgLower.isEmpty()) {
            ActionOutcome forceStopOutcome = forceStopPackageViaAppInfo(resolvedPackageName, displayName, wasJarvisForeground);
            if (forceStopOutcome.success) {
                return forceStopOutcome;
            }
        }

        return new ActionOutcome(
            false,
            displayName + " was not found in recent apps and could not be force-stopped automatically."
        );
    }

    /**
     * Dismisses all recent apps EXCEPT JARVIS itself via card-by-card Accessibility Recents gestures,
     * preserving JARVIS's background voice service and active window across Samsung OneUI, Xiaomi MIUI/HyperOS,
     * Oppo/Realme/OnePlus ColorOS/OxygenOS, Vivo FuntouchOS, Motorola, and Pixel/Stock Android.
     * MUST be called from a background worker thread (never the main UI thread).
     */
    public ActionOutcome clearAllRecentAppsKeepingJarvis() {
        String selfPkgLower = getPackageName().toLowerCase(Locale.ROOT);
        boolean wasJarvisForeground = selfPkgLower.equals(getForegroundPackageName().toLowerCase(Locale.ROOT));
        int[] screenSize = getRealScreenSize();
        int sw = screenSize[0];
        int sh = screenSize[1];

        if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) {
            return new ActionOutcome(false, "Could not open Android Recents screen. Make sure JARVIS Accessibility is enabled.");
        }
        sleepQuietly(700L);

        Set<String> closedNames = new LinkedHashSet<>();
        int closedCount = 0;
        int consecutiveMisses = 0;
        int browseDirectionToggle = 0;
        final int maxDismissals = 18;

        for (int step = 0; step < maxDismissals; step++) {
            if (isRecentsEmptyVisible()) {
                break;
            }
            List<RecentsCard> cards = collectVisibleRecentsCards(sw, sh);
            if (cards.isEmpty()) {
                consecutiveMisses++;
                if (consecutiveMisses >= 2) {
                    break;
                }
                sleepQuietly(350L);
                continue;
            }

            boolean isGridLayout = detectTwoColumnRecentsGrid(cards, sw);
            RecentsCard target = pickBestNonJarvisCard(cards, sw, sh);

            if (target != null) {
                consecutiveMisses = 0;
                boolean ok = dispatchCardDismissSwipe(target, sw, sh, isGridLayout);
                if (ok) {
                    closedCount++;
                    if (!target.label.isEmpty() && !"Recent app".equalsIgnoreCase(target.label)) {
                        closedNames.add(target.label);
                    }
                    sleepQuietly(430L);
                } else {
                    consecutiveMisses++;
                    if (consecutiveMisses >= 2) break;
                }
            } else {
                // Only JARVIS's card is centered/visible right now — scroll past JARVIS to check for remaining apps
                consecutiveMisses++;
                if (consecutiveMisses > 3) {
                    break;
                }
                if (isGridLayout) {
                    dispatchBlockingSwipe(sw * 0.50f, sh * 0.72f, sw * 0.50f, sh * 0.30f, 250L);
                } else if (browseDirectionToggle < 2) {
                    dispatchBlockingSwipe(sw * 0.22f, sh * 0.50f, sw * 0.80f, sh * 0.50f, 240L);
                } else {
                    dispatchBlockingSwipe(sw * 0.80f, sh * 0.50f, sw * 0.22f, sh * 0.50f, 240L);
                }
                browseDirectionToggle++;
                sleepQuietly(420L);
            }
        }

        returnFromRecentsSafely(wasJarvisForeground);

        if (closedCount == 0) {
            return new ActionOutcome(true, "No other recent apps were open — JARVIS is still running.");
        }
        if (!closedNames.isEmpty()) {
            StringBuilder joined = new StringBuilder();
            int shown = 0;
            for (String name : closedNames) {
                if (shown >= 5) break;
                if (shown > 0) joined.append(", ");
                joined.append(name);
                shown++;
            }
            if (closedNames.size() > shown) {
                joined.append(" and more");
            }
            return new ActionOutcome(
                true,
                "Closed " + closedCount + " recent app" + (closedCount == 1 ? "" : "s")
                    + " (" + joined + ") while keeping JARVIS running."
            );
        }
        return new ActionOutcome(
            true,
            "Closed " + closedCount + " recent app" + (closedCount == 1 ? "" : "s")
                + " while keeping JARVIS running."
        );
    }

    private ActionOutcome forceStopPackageViaAppInfo(String packageName, String displayName, boolean returnToJarvis) {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.parse("package:" + packageName));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(intent);
        } catch (Exception e) {
            return new ActionOutcome(false, "Could not open App Info for " + displayName + ".");
        }

        sleepQuietly(1050L);

        String[] forceStopLabels = new String[]{
            "force stop", "stop", "फ़ोर्स स्टॉप", "ज़बरन रोकें", "ফোর্স স্টপ"
        };

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            returnFromRecentsSafely(returnToJarvis);
            return new ActionOutcome(false, "Could not inspect App Info screen for " + displayName + ".");
        }

        boolean foundDisabledForceStop = false;
        boolean clickedForceStop = false;
        try {
            AccessibilityNodeInfo forceStopNode = findForceStopNode(root, forceStopLabels);
            if (forceStopNode != null) {
                if (!forceStopNode.isEnabled()) {
                    foundDisabledForceStop = true;
                } else {
                    clickedForceStop = performClickOnNodeOrParent(forceStopNode);
                }
                safeRecycleIfNotRoot(forceStopNode, root);
            }
        } finally {
            safeRecycle(root);
        }

        if (foundDisabledForceStop) {
            returnFromRecentsSafely(returnToJarvis);
            return new ActionOutcome(true, displayName + " is already stopped.");
        }

        if (clickedForceStop) {
            sleepQuietly(520L);
            String[] confirmLabels = new String[]{
                "ok", "force stop", "stop", "ठीक है", "ओके", "হ্যাঁ", "ওকে"
            };
            for (String lbl : confirmLabels) {
                if (clickByTextDetailed(lbl).success) {
                    sleepQuietly(380L);
                    returnFromRecentsSafely(returnToJarvis);
                    return new ActionOutcome(true, "Force-stopped " + displayName + " cleanly.");
                }
            }
        }

        returnFromRecentsSafely(returnToJarvis);
        return new ActionOutcome(false, "Could not confirm Force Stop for " + displayName + ".");
    }

    private AccessibilityNodeInfo findForceStopNode(AccessibilityNodeInfo node, String[] labels) {
        if (node == null) return null;
        if (node.isVisibleToUser()) {
            String txt = node.getText() != null ? node.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
            String desc = node.getContentDescription() != null
                ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT)
                : "";
            for (String lbl : labels) {
                if (txt.equals(lbl) || desc.equals(lbl) || txt.contains(lbl)) {
                    return node;
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo found = findForceStopNode(child, labels);
                if (found != null) {
                    if (found != child) safeRecycle(child);
                    return found;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private void returnFromRecentsSafely(boolean returnToJarvis) {
        if (returnToJarvis) {
            try {
                Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    startActivity(launch);
                    return;
                }
            } catch (Exception ignored) {
            }
        }
        performGlobalAction(GLOBAL_ACTION_HOME);
    }

    private boolean isRecentsEmptyVisible() {
        List<AccessibilityNodeInfo> roots = collectInteractiveRoots();
        try {
            for (AccessibilityNodeInfo root : roots) {
                if (containsEmptyRecentsText(root)) {
                    return true;
                }
            }
            return false;
        } finally {
            for (AccessibilityNodeInfo r : roots) safeRecycle(r);
        }
    }

    private boolean containsEmptyRecentsText(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.isVisibleToUser()) {
            String txt = node.getText() != null ? node.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
            String desc = node.getContentDescription() != null
                ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT)
                : "";
            String combined = txt + " " + desc;
            if (combined.contains("no recent") || combined.contains("no recently used") || combined.contains("recently used apps empty")) {
                return true;
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean match = containsEmptyRecentsText(child);
                safeRecycle(child);
                if (match) return true;
            }
        }
        return false;
    }

    private List<AccessibilityNodeInfo> collectInteractiveRoots() {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo win : windows) {
                    if (win == null) continue;
                    int type = win.getType();
                    if (type == AccessibilityWindowInfo.TYPE_APPLICATION || type == AccessibilityWindowInfo.TYPE_SYSTEM) {
                        AccessibilityNodeInfo r = win.getRoot();
                        if (r != null) roots.add(r);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (roots.isEmpty()) {
            AccessibilityNodeInfo active = getRootInActiveWindow();
            if (active != null) roots.add(active);
        }
        return roots;
    }

    private List<RecentsCard> collectVisibleRecentsCards(int sw, int sh) {
        List<RecentsCard> cards = new ArrayList<>();
        List<AccessibilityNodeInfo> roots = collectInteractiveRoots();
        String selfPkgLower = getPackageName().toLowerCase(Locale.ROOT);
        try {
            for (AccessibilityNodeInfo root : roots) {
                collectRecentsCardsRecursive(root, sw, sh, selfPkgLower, cards, 0);
            }
        } finally {
            for (AccessibilityNodeInfo r : roots) safeRecycle(r);
        }

        // Deduplicate heavily overlapping card rectangles (keep the one with richer label)
        List<RecentsCard> deduped = new ArrayList<>();
        for (RecentsCard candidate : cards) {
            boolean merged = false;
            for (int i = 0; i < deduped.size(); i++) {
                RecentsCard existing = deduped.get(i);
                int dx = Math.abs(existing.bounds.centerX() - candidate.bounds.centerX());
                int dy = Math.abs(existing.bounds.centerY() - candidate.bounds.centerY());
                if (dx < sw * 0.14f && dy < sh * 0.14f) {
                    if (candidate.label.length() > existing.label.length() || candidate.isJarvis) {
                        deduped.set(i, new RecentsCard(
                            candidate.label.isEmpty() ? existing.label : candidate.label,
                            existing.bounds.width() * existing.bounds.height() >= candidate.bounds.width() * candidate.bounds.height()
                                ? existing.bounds : candidate.bounds,
                            existing.isJarvis || candidate.isJarvis
                        ));
                    }
                    merged = true;
                    break;
                }
            }
            if (!merged) {
                deduped.add(candidate);
            }
        }
        return deduped;
    }

    private void collectRecentsCardsRecursive(
        AccessibilityNodeInfo node,
        int sw,
        int sh,
        String selfPkgLower,
        List<RecentsCard> out,
        int depth
    ) {
        if (node == null || depth > 14 || !node.isVisibleToUser()) return;

        Rect rect = new Rect();
        node.getBoundsInScreen(rect);
        int w = rect.width();
        int h = rect.height();

        boolean sizeLooksLikeCard =
            w >= sw * 0.25f && w <= sw * 0.94f
                && h >= sh * 0.22f && h <= sh * 0.84f
                && rect.centerX() >= sw * 0.05f && rect.centerX() <= sw * 0.95f
                && rect.centerY() >= sh * 0.14f && rect.centerY() <= sh * 0.85f;

        if (sizeLooksLikeCard) {
            String resId = node.getViewIdResourceName() != null
                ? node.getViewIdResourceName().toLowerCase(Locale.ROOT)
                : "";
            String cls = node.getClassName() != null
                ? node.getClassName().toString().toLowerCase(Locale.ROOT)
                : "";
            String rawDesc = node.getContentDescription() != null
                ? node.getContentDescription().toString().trim()
                : "";
            String rawText = node.getText() != null
                ? node.getText().toString().trim()
                : "";

            boolean idOrClassLooksLikeTask =
                resId.contains("task")
                    || resId.contains("snapshot")
                    || resId.contains("recent")
                    || resId.contains("card")
                    || cls.contains("taskview")
                    || cls.contains("recents");

            String bestLabel = cleanRecentsCardLabel(!rawDesc.isEmpty() ? rawDesc : rawText);
            if (bestLabel.isEmpty() && idOrClassLooksLikeTask) {
                bestLabel = extractDescendantCardLabel(node, 0);
            }

            boolean isSystemUtility = isRecentsUtilityButtonLabel(bestLabel);
            if (!isSystemUtility && (idOrClassLooksLikeTask || (!bestLabel.isEmpty() && node.isClickable()))) {
                String labelLower = bestLabel.toLowerCase(Locale.ROOT);
                boolean isJarvis =
                    labelLower.contains("jarvis")
                        || labelLower.contains(selfPkgLower)
                        || descendantContainsKeyword(node, "jarvis", 0);
                out.add(new RecentsCard(bestLabel.isEmpty() ? "Recent app" : bestLabel, rect, isJarvis));
                // Do not descend into children of an already matched task card
                return;
            }
        }

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectRecentsCardsRecursive(child, sw, sh, selfPkgLower, out, depth + 1);
                safeRecycle(child);
            }
        }
    }

    private String extractDescendantCardLabel(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 5) return "";
        String desc = node.getContentDescription() != null ? cleanRecentsCardLabel(node.getContentDescription().toString()) : "";
        if (!desc.isEmpty() && !isRecentsUtilityButtonLabel(desc)) return desc;
        String txt = node.getText() != null ? cleanRecentsCardLabel(node.getText().toString()) : "";
        if (!txt.isEmpty() && !isRecentsUtilityButtonLabel(txt)) return txt;

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                String found = extractDescendantCardLabel(child, depth + 1);
                safeRecycle(child);
                if (!found.isEmpty()) return found;
            }
        }
        return "";
    }

    private boolean descendantContainsKeyword(AccessibilityNodeInfo node, String keywordLower, int depth) {
        if (node == null || depth > 5) return false;
        CharSequence t = node.getText();
        CharSequence d = node.getContentDescription();
        if (t != null && t.toString().toLowerCase(Locale.ROOT).contains(keywordLower)) return true;
        if (d != null && d.toString().toLowerCase(Locale.ROOT).contains(keywordLower)) return true;
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean matched = descendantContainsKeyword(child, keywordLower, depth + 1);
                safeRecycle(child);
                if (matched) return true;
            }
        }
        return false;
    }

    private String cleanRecentsCardLabel(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replaceAll("\\s+", " ").trim();
        // Strip common OEM accessibility suffixes like ", recent app", " unlocked", " app icon"
        cleaned = cleaned.replaceAll("(?i)[,\\s]*(recent\\s*app|unlocked|locked|app\\s*icon|close|dismiss)$", "").trim();
        return cleaned;
    }

    private boolean isRecentsUtilityButtonLabel(String label) {
        if (label == null || label.isEmpty()) return false;
        String lower = label.toLowerCase(Locale.ROOT);
        return lower.equals("clear all")
            || lower.equals("close all")
            || lower.equals("screenshot")
            || lower.equals("select")
            || lower.equals("split screen")
            || lower.equals("floating windows")
            || lower.equals("app info")
            || lower.equals("search")
            || lower.contains("clear all")
            || lower.contains("close all");
    }

    private boolean detectTwoColumnRecentsGrid(List<RecentsCard> cards, int sw) {
        if (cards.size() < 2) return false;
        int narrowCards = 0;
        for (RecentsCard c : cards) {
            if (c.bounds.width() < sw * 0.50f) narrowCards++;
        }
        return narrowCards >= 2;
    }

    private RecentsCard findMatchingRecentsCard(
        List<RecentsCard> cards,
        String targetLower,
        String targetPkgLower
    ) {
        String compactTarget = targetLower.replace(" ", "");
        String pkgTail = "";
        if (!targetPkgLower.isEmpty()) {
            int dot = targetPkgLower.lastIndexOf('.');
            pkgTail = dot >= 0 ? targetPkgLower.substring(dot + 1) : targetPkgLower;
        }
        for (RecentsCard card : cards) {
            if (card.isJarvis) continue;
            String lbl = card.normalizedLabel;
            String compactLbl = lbl.replace(" ", "");
            if (lbl.equals(targetLower)
                    || (!targetLower.isEmpty() && lbl.contains(targetLower))
                    || (!compactTarget.isEmpty() && compactTarget.length() >= 3 && compactLbl.contains(compactTarget))
                    || (!pkgTail.isEmpty() && pkgTail.length() >= 4 && lbl.contains(pkgTail))) {
                return card;
            }
        }
        return null;
    }

    private RecentsCard pickBestNonJarvisCard(List<RecentsCard> cards, int sw, int sh) {
        RecentsCard best = null;
        float bestDist = Float.MAX_VALUE;
        float screenCx = sw * 0.50f;
        float screenCy = sh * 0.48f;
        for (RecentsCard card : cards) {
            if (card.isJarvis) continue;
            float dx = card.bounds.centerX() - screenCx;
            float dy = card.bounds.centerY() - screenCy;
            float dist = dx * dx + dy * dy;
            if (dist < bestDist) {
                bestDist = dist;
                best = card;
            }
        }
        return best;
    }

    private boolean dispatchCardDismissSwipe(RecentsCard card, int sw, int sh, boolean isGridLayout) {
        float cx = Math.max(sw * 0.12f, Math.min(sw * 0.88f, card.bounds.centerX()));
        float cy = Math.max(sh * 0.22f, Math.min(sh * 0.78f, card.bounds.centerY()));

        if (isGridLayout) {
            // Xiaomi MIUI / HyperOS 2-column vertical Recents grid dismisses sideways toward nearest edge
            boolean onLeftSide = cx < sw * 0.50f;
            float endX = onLeftSide ? sw * 0.02f : sw * 0.98f;
            return dispatchBlockingSwipe(cx, cy, endX, cy, 210L);
        }

        // Standard Android horizontal Recents carousel (OneUI, Pixel, Motorola, ColorOS, OxygenOS, Vivo)
        float startY = Math.min(sh * 0.78f, cy + card.bounds.height() * 0.14f);
        float endY = Math.max(24f, sh * 0.04f);
        return dispatchBlockingSwipe(cx, startY, cx, endY, 210L);
    }

    private boolean dispatchBlockingSwipe(float startX, float startY, float endX, float endY, long durationMs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false;
        try {
            Path path = new Path();
            path.moveTo(startX, startY);
            path.lineTo(endX, endY);
            GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0L, Math.max(120L, durationMs));
            GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(stroke)
                .build();

            final CountDownLatch latch = new CountDownLatch(1);
            final boolean[] completed = new boolean[]{false};
            boolean accepted = dispatchGesture(gesture, new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription gestureDescription) {
                    completed[0] = true;
                    latch.countDown();
                }

                @Override
                public void onCancelled(GestureDescription gestureDescription) {
                    completed[0] = false;
                    latch.countDown();
                }
            }, mainHandler);

            if (!accepted) return false;
            latch.await(durationMs + 700L, TimeUnit.MILLISECONDS);
            return completed[0];
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean dispatchBlockingTap(float x, float y, long durationMs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false;
        try {
            Path path = new Path();
            path.moveTo(x, y);
            // Tiny 1.5px sub-touch-slop micro-slop ensures OEM InputDispatchers & EGL video surfaces
            // emit clean ACTION_DOWN -> ACTION_MOVE -> ACTION_UP tap sequences rather than dropping 0px strokes.
            path.lineTo(x + 1.5f, y + 1.5f);
            long safeDuration = Math.max(50L, Math.min(120L, durationMs));
            GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0L, safeDuration);
            GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(stroke)
                .build();

            final CountDownLatch latch = new CountDownLatch(1);
            final boolean[] completed = new boolean[]{false};
            boolean accepted = dispatchGesture(gesture, new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription gestureDescription) {
                    completed[0] = true;
                    latch.countDown();
                }

                @Override
                public void onCancelled(GestureDescription gestureDescription) {
                    completed[0] = false;
                    latch.countDown();
                }
            }, mainHandler);

            if (!accepted) return false;
            latch.await(safeDuration + 700L, TimeUnit.MILLISECONDS);
            return completed[0];
        } catch (Exception ignored) {
            return false;
        }
    }

    // =========================================================================
    // Autonomous WhatsApp Status, Instagram Stories & Precision Story Skipping
    // =========================================================================

    private static final class StoryItemCandidate {
        final String label;
        final String normalized;
        final Rect bounds;
        final boolean unseen;

        StoryItemCandidate(String label, Rect bounds, boolean unseen) {
            this.label = label;
            this.normalized = label.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\u0900-\\u097f\\u0980-\\u09ff]+", " ").trim();
            this.bounds = bounds;
            this.unseen = unseen;
        }
    }

    private boolean waitForPackageForeground(String[] allowedPackages, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String fg = getForegroundPackageName();
            for (String pkg : allowedPackages) {
                if (pkg.equalsIgnoreCase(fg)) return true;
            }
            sleepQuietly(180L);
        }
        String fg = getForegroundPackageName();
        for (String pkg : allowedPackages) {
            if (pkg.equalsIgnoreCase(fg)) return true;
        }
        return false;
    }

    private String normalizePersonQuery(@Nullable String raw) {
        if (raw == null) return "";
        return raw
            .trim()
            .replaceAll("^@+", "")
            .toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9\\u0900-\\u097f\\u0980-\\u09ff]+", " ")
            .trim();
    }

    private boolean matchesPersonQuery(StoryItemCandidate item, String normalizedQuery) {
        if (normalizedQuery.isEmpty()) return true;
        String hay = item.normalized;
        if (hay.isEmpty()) return false;
        if (hay.equals(normalizedQuery) || hay.contains(normalizedQuery)) return true;
        String compactQuery = normalizedQuery.replace(" ", "");
        String compactHay = hay.replace(" ", "");
        if (compactQuery.length() >= 3 && compactHay.contains(compactQuery)) return true;
        String[] tokens = normalizedQuery.split("\\s+");
        int matched = 0;
        for (String tok : tokens) {
            if (tok.length() >= 2 && hay.contains(tok)) matched++;
        }
        return tokens.length > 0 && matched == tokens.length;
    }

    private boolean hasOverlappingCandidate(List<StoryItemCandidate> existing, Rect bounds) {
        int cx = bounds.centerX();
        int cy = bounds.centerY();
        for (StoryItemCandidate c : existing) {
            if (Math.abs(c.bounds.centerX() - cx) < 36 && Math.abs(c.bounds.centerY() - cy) < 36) {
                return true;
            }
        }
        return false;
    }

    private String collectNodeCombinedLabel(AccessibilityNodeInfo node) {
        if (node == null) return "";
        StringBuilder sb = new StringBuilder();
        appendNodeLabelsRecursive(node, sb, 0);
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    public String getLastStoryAppPackage() {
        return lastStoryAppPackage != null ? lastStoryAppPackage : "";
    }

    public boolean isStoryCapablePackage(@Nullable String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String lower = pkg.toLowerCase(Locale.ROOT);
        return lower.equals("com.instagram.android")
            || lower.equals("com.whatsapp")
            || lower.equals("com.whatsapp.w4b")
            || lower.equals("com.facebook.katana")
            || lower.equals("com.facebook.lite")
            || lower.equals("com.snapchat.android");
    }

    @Nullable
    private AccessibilityNodeInfo getTargetPackageRootWindow(@Nullable String[] allowedPackages) {
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null && !windows.isEmpty()) {
                AccessibilityNodeInfo fallbackAppRoot = null;
                for (AccessibilityWindowInfo win : windows) {
                    if (win == null) continue;
                    AccessibilityNodeInfo root = win.getRoot();
                    if (root == null) continue;
                    String pkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
                    if (allowedPackages != null) {
                        for (String allowed : allowedPackages) {
                            if (allowed != null && allowed.equalsIgnoreCase(pkg)) {
                                if (fallbackAppRoot != null && fallbackAppRoot != root) {
                                    safeRecycle(fallbackAppRoot);
                                }
                                return root;
                            }
                        }
                    }
                    String selfPkgCheck = getPackageName();
                    boolean isOverlayOrSystem = (selfPkgCheck != null && selfPkgCheck.equalsIgnoreCase(pkg))
                        || "com.android.systemui".equalsIgnoreCase(pkg);
                    if (!isOverlayOrSystem && win.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && fallbackAppRoot == null) {
                        fallbackAppRoot = root;
                    } else {
                        safeRecycle(root);
                    }
                }
                if (fallbackAppRoot != null) {
                    return fallbackAppRoot;
                }
            }
        } catch (Exception ignored) {
        }
        return getRootInActiveWindow();
    }

    private boolean hasClickableAncestorWithin(@Nullable AccessibilityNodeInfo node, int maxHops) {
        AccessibilityNodeInfo curr = node != null ? node.getParent() : null;
        int hops = 0;
        while (curr != null && hops < maxHops) {
            boolean clickable = curr.isClickable();
            if (clickable) {
                safeRecycle(curr);
                return true;
            }
            AccessibilityNodeInfo next = curr.getParent();
            safeRecycle(curr);
            curr = next;
            hops++;
        }
        if (curr != null) {
            safeRecycle(curr);
        }
        return false;
    }

    private void appendNodeLabelsRecursive(AccessibilityNodeInfo node, StringBuilder sb, int depth) {
        if (node == null || depth > 15 || sb.length() > 260) return;
        CharSequence txt = node.getText();
        CharSequence desc = node.getContentDescription();
        if (txt != null && txt.length() > 0) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(txt);
        }
        if (desc != null && desc.length() > 0 && (txt == null || !desc.toString().equals(txt.toString()))) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(desc);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            CharSequence hint = node.getHintText();
            if (hint != null && hint.length() > 0 && sb.indexOf(hint.toString()) < 0) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(hint);
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            CharSequence stateDesc = node.getStateDescription();
            if (stateDesc != null && stateDesc.length() > 0 && sb.indexOf(stateDesc.toString()) < 0) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(stateDesc);
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                appendNodeLabelsRecursive(child, sb, depth + 1);
                safeRecycle(child);
            }
        }
    }

    @Nullable
    private ActionOutcome detectAndHandleStoryScreenBlocker(
        @Nullable AccessibilityNodeInfo root,
        String appDisplayName,
        int sh
    ) {
        if (root == null) return null;
        String pkg = root.getPackageName() != null ? root.getPackageName().toString().toLowerCase(Locale.ROOT) : "";
        boolean isOemSecurityPkg = pkg.contains("securitycenter")
            || pkg.contains("safecenter")
            || pkg.contains("applock")
            || pkg.contains("biometrics");

        boolean hasNormalNav = treeRegionContainsKeyword(
            root,
            new String[]{
                "chats", "updates", "communities", "calls", "my status",
                "home", "reels", "notifications", "create story", "your story"
            },
            0,
            sh
        );

        boolean hasAppLockText = treeRegionContainsKeyword(
            root,
            new String[]{
                "whatsapp locked", "touch the fingerprint sensor", "unlock whatsapp",
                "verify your identity", "enter your pin", "enter passcode", "use fingerprint",
                "app lock", "privacy password", "enter privacy password", "unlock with fingerprint"
            },
            0,
            sh
        );

        if (isOemSecurityPkg || (hasAppLockText && !hasNormalNav)) {
            return new ActionOutcome(
                false,
                appDisplayName + " is locked by App Lock or biometric protection on screen. Please unlock it first.",
                "app_lock",
                "",
                "blocker_app_lock",
                null
            );
        }

        boolean hasLoginPrompt = !hasNormalNav && treeRegionContainsKeyword(
            root,
            new String[]{
                "agree and continue", "enter your phone number", "log in to instagram",
                "log into facebook", "create new account", "welcome to whatsapp"
            },
            0,
            sh
        );
        if (hasLoginPrompt) {
            return new ActionOutcome(
                false,
                appDisplayName + " is currently on a login or account setup screen. Please sign in first.",
                "login_required",
                "",
                "blocker_login_required",
                null
            );
        }

        // Auto-dismiss non-destructive modal popups ("Not now", "Skip", "Later", "Dismiss")
        AccessibilityNodeInfo dismissBtn = findNodeByExactOrDesc(
            root,
            new String[]{"not now", "dismiss", "skip", "later", "no thanks", "अभी नहीं", "बाद में"}
        );
        if (dismissBtn != null) {
            Rect r = new Rect();
            dismissBtn.getBoundsInScreen(r);
            if (r.top > sh * 0.18f && r.bottom < sh * 0.90f) {
                performClickOnNodeOrParent(dismissBtn);
                safeRecycleIfNotRoot(dismissBtn, root);
                sleepQuietly(420L);
                return null;
            }
            safeRecycleIfNotRoot(dismissBtn, root);
        }
        return null;
    }

    private String collectVisibleTopLabelsDiagnostic(@Nullable AccessibilityNodeInfo root, int sh) {
        if (root == null) return "";
        List<String> labels = new ArrayList<>();
        collectVisibleTopLabelsRecursive(root, sh, labels, 0);
        if (labels.isEmpty()) return "no_labels_exposed";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(8, labels.size()); i++) {
            if (i > 0) sb.append(" | ");
            sb.append(labels.get(i));
        }
        return sb.toString();
    }

    private void collectVisibleTopLabelsRecursive(
        AccessibilityNodeInfo node,
        int sh,
        List<String> out,
        int depth
    ) {
        if (node == null || depth > 18 || out.size() >= 10) return;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (!r.isEmpty() && r.top >= 0 && r.top <= (int) (sh * 0.75f)) {
            String txt = node.getText() != null ? node.getText().toString().trim() : "";
            String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
            String combined = !txt.isEmpty() ? txt : desc;
            if (!combined.isEmpty() && combined.length() <= 48 && !out.contains(combined)) {
                out.add(combined);
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectVisibleTopLabelsRecursive(child, sh, out, depth + 1);
                safeRecycle(child);
            }
        }
    }

    private boolean isOnWhatsAppUpdatesScreen(@Nullable AccessibilityNodeInfo root, int sh) {
        if (root == null) return false;
        if (treeRegionContainsKeyword(
            root,
            new String[]{
                "my status", "add status", "tap to add status", "recent updates",
                "viewed updates", "channels", "find channels", "explore",
                "मेरा स्टेटस", "स्टेटस जोड़ें", "चैनल", "আমার স্ট্যাটাস", "চ্যানেল"
            },
            (int) (sh * 0.06f),
            (int) (sh * 0.88f)
        )) {
            return true;
        }
        AccessibilityNodeInfo tab = findWhatsAppUpdatesTabNode(root, sh);
        if (tab != null) {
            boolean selected = tab.isSelected();
            safeRecycleIfNotRoot(tab, root);
            if (selected) return true;
        }
        return false;
    }

    private void ensureWhatsAppUpdatesScrolledToTop(String[] waPkgs, int sw, int sh) {
        for (int pass = 0; pass < 2; pass++) {
            AccessibilityNodeInfo root = getTargetPackageRootWindow(waPkgs);
            if (root == null) return;
            boolean hasTopStatusHeader = false;
            int channelsY = sh;
            try {
                hasTopStatusHeader = treeRegionContainsKeyword(
                    root,
                    new String[]{
                        "my status", "add status", "tap to add", "recent updates",
                        "मेरा स्टेटस", "स्टेटस जोड़ें", "আমার স্ট্যাটাস"
                    },
                    (int) (sh * 0.08f),
                    (int) (sh * 0.54f)
                );
                channelsY = findSectionHeaderTopY(
                    root,
                    new String[]{"channels", "find channels", "चैनल", "চ্যানেল"},
                    sh
                );
                if (hasTopStatusHeader && channelsY > (int) (sh * 0.34f)) {
                    return;
                }
                AccessibilityNodeInfo scrollable = findLargestScrollableNode(root);
                if (scrollable != null) {
                    try {
                        scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
                    } finally {
                        safeRecycleIfNotRoot(scrollable, root);
                    }
                }
            } finally {
                safeRecycle(root);
            }
            // Pull downward from upper-middle to bottom to bring the top Status section back into view
            dispatchBlockingSwipe(sw * 0.50f, sh * 0.28f, sw * 0.50f, sh * 0.78f, 230L);
            sleepQuietly(420L);
        }
    }

    public ActionOutcome tapStoryCoordinateAndVerify(
        @Nullable String appHint,
        int x,
        int y,
        @Nullable String labelHint
    ) {
        int[] size = getRealScreenSize();
        int sw = size[0];
        int sh = size[1];
        int safeX = Math.max(12, Math.min(sw - 12, x));
        int safeY = Math.max(12, Math.min(sh - 12, y));
        String app = appHint != null ? appHint.trim().toLowerCase(Locale.ROOT) : "";

        String[] targetPkgs;
        if (app.contains("instagram") || app.equals("ig")) {
            targetPkgs = new String[]{"com.instagram.android"};
        } else if (app.contains("facebook") || app.equals("fb")) {
            targetPkgs = FACEBOOK_PACKAGES;
        } else {
            targetPkgs = new String[]{"com.whatsapp", "com.whatsapp.w4b"};
        }

        Rect tapBounds = new Rect(safeX - 24, safeY - 24, safeX + 24, safeY + 24);
        boolean tapped = clickBoundsOrMatchingNode(tapBounds, labelHint);
        sleepQuietly(520L);

        boolean enteredViewer = false;
        AccessibilityNodeInfo verifyRoot = getTargetPackageRootWindow(targetPkgs);
        if (verifyRoot != null) {
            try {
                if (app.contains("instagram") || app.equals("ig")) {
                    enteredViewer = isInsideInstagramStoryViewer(verifyRoot, sh);
                } else if (app.contains("facebook") || app.equals("fb")) {
                    enteredViewer = isInsideFacebookStoryViewer(verifyRoot, sh);
                } else {
                    enteredViewer = isInsideWhatsAppStatusViewer(verifyRoot, sh);
                }
            } finally {
                safeRecycle(verifyRoot);
            }
        }

        if (!enteredViewer) {
            tapped = dispatchBlockingTap(safeX, safeY, 70L) || tapped;
            sleepQuietly(520L);
            AccessibilityNodeInfo verifyRoot2 = getTargetPackageRootWindow(targetPkgs);
            if (verifyRoot2 != null) {
                try {
                    if (app.contains("instagram") || app.equals("ig")) {
                        enteredViewer = isInsideInstagramStoryViewer(verifyRoot2, sh);
                    } else if (app.contains("facebook") || app.equals("fb")) {
                        enteredViewer = isInsideFacebookStoryViewer(verifyRoot2, sh);
                    } else {
                        enteredViewer = isInsideWhatsAppStatusViewer(verifyRoot2, sh);
                    }
                } finally {
                    safeRecycle(verifyRoot2);
                }
            }
        }

        String cleanName = labelHint != null ? cleanSnippet(labelHint, 36) : "";
        String appTitle = app.contains("instagram")
            ? "Instagram story"
            : (app.contains("facebook") ? "Facebook story" : "WhatsApp status");
        if (enteredViewer) {
            return new ActionOutcome(
                true,
                cleanName.isEmpty()
                    ? "Opened " + appTitle + "."
                    : "Opened " + cleanName + "'s " + appTitle + ".",
                "viewer_open",
                cleanName,
                "hybrid_vision_tap",
                null
            );
        }
        return new ActionOutcome(
            false,
            tapped
                ? "Tapped located " + appTitle + " coordinate, awaiting visual confirmation."
                : "Could not tap the located " + appTitle + " on screen.",
            tapped ? "needs_visual_verify" : "tap_failed",
            cleanName,
            "hybrid_vision_tap",
            null
        );
    }

    private void waitForUiSettleAndTree(String[] pkgNames, long maxWaitMs) {
        long deadline = SystemClock.uptimeMillis() + Math.max(300L, Math.min(4000L, maxWaitMs));
        while (SystemClock.uptimeMillis() < deadline) {
            AccessibilityNodeInfo root = getTargetPackageRootWindow(pkgNames);
            if (root != null) {
                try {
                    if (root.getChildCount() > 0) {
                        sleepQuietly(280L);
                        return;
                    }
                } finally {
                    safeRecycle(root);
                }
            }
            sleepQuietly(300L);
        }
    }

    private boolean isInsideWhatsAppStatusViewer(@Nullable AccessibilityNodeInfo root, int sh) {
        if (root == null) return false;
        AccessibilityNodeInfo updatesTab = findWhatsAppUpdatesTabNode(root, sh);
        if (updatesTab != null) {
            safeRecycleIfNotRoot(updatesTab, root);
            return false;
        }
        if (treeRegionContainsKeyword(
            root,
            new String[]{"my status", "add status", "find channels", "viewed updates", "recent updates"},
            0,
            sh
        )) {
            return false;
        }
        // Reject if we accidentally entered a normal chat conversation instead of status viewer
        AccessibilityNodeInfo chatEntry = findNodeByViewIdSuffix(root, ":id/entry");
        if (chatEntry != null) {
            safeRecycleIfNotRoot(chatEntry, root);
            return false;
        }
        String[] viewerIds = new String[]{
            ":id/status_progress",
            ":id/playback_controls",
            ":id/status_playback",
            ":id/status_reply",
            ":id/reply_btn",
            ":id/status_like",
            ":id/status_header",
            ":id/status_container"
        };
        for (String idSuffix : viewerIds) {
            AccessibilityNodeInfo matched = findNodeByViewIdSuffix(root, idSuffix);
            if (matched != null) {
                safeRecycleIfNotRoot(matched, root);
                return true;
            }
        }
        AccessibilityNodeInfo replyBtn = findNodeByExactOrDesc(
            root,
            new String[]{"reply", "type a reply", "send a reply", "answer", "like", "heart"}
        );
        if (replyBtn != null) {
            Rect rr = new Rect();
            replyBtn.getBoundsInScreen(rr);
            safeRecycleIfNotRoot(replyBtn, root);
            if (rr.centerY() >= sh * 0.72f) return true;
        }
        AccessibilityNodeInfo topNav = findNodeByExactOrDesc(
            root,
            new String[]{"navigate up", "back", "more options", "mute", "pause"}
        );
        if (topNav != null) {
            Rect tr = new Rect();
            topNav.getBoundsInScreen(tr);
            safeRecycleIfNotRoot(topNav, root);
            if (tr.centerY() <= sh * 0.18f && !treeRegionContainsKeyword(
                root,
                new String[]{"chats", "communities", "calls", "type a message", "message"},
                (int) (sh * 0.78f),
                sh
            )) {
                return true;
            }
        }
        return false;
    }

    private boolean isInsideInstagramStoryViewer(@Nullable AccessibilityNodeInfo root, int sh) {
        if (root == null) return false;
        AccessibilityNodeInfo homeTab = findInstagramHomeTabNode(root, sh);
        if (homeTab != null) {
            safeRecycleIfNotRoot(homeTab, root);
            return false;
        }
        AccessibilityNodeInfo reelViewer = findNodeByViewIdSuffix(root, ":id/reel_viewer_root");
        if (reelViewer != null) {
            safeRecycleIfNotRoot(reelViewer, root);
            return true;
        }
        AccessibilityNodeInfo progressBar = findNodeByViewIdSuffix(root, ":id/reel_viewer_progress_bar");
        if (progressBar != null) {
            safeRecycleIfNotRoot(progressBar, root);
            return true;
        }
        AccessibilityNodeInfo composer = findNodeByViewIdSuffix(root, ":id/reel_viewer_message_composer");
        if (composer != null) {
            safeRecycleIfNotRoot(composer, root);
            return true;
        }
        AccessibilityNodeInfo sendMsg = findNodeByExactOrDesc(root, new String[]{"send message", "more options", "close story"});
        if (sendMsg != null) {
            safeRecycleIfNotRoot(sendMsg, root);
            return true;
        }
        return false;
    }

    private boolean clickBoundsOrMatchingNode(Rect bounds, @Nullable String labelHint) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            try {
                AccessibilityNodeInfo hit = findBestClickableNodeAtBounds(root, bounds, labelHint);
                if (hit != null) {
                    boolean clicked = performClickOnNodeOrParent(hit);
                    safeRecycleIfNotRoot(hit, root);
                    if (clicked) {
                        return true;
                    }
                }
            } finally {
                safeRecycle(root);
            }
        }
        return dispatchBlockingTap(bounds.centerX(), bounds.centerY(), 65L);
    }

    @Nullable
    private AccessibilityNodeInfo findBestClickableNodeAtBounds(
        AccessibilityNodeInfo node,
        Rect targetBounds,
        @Nullable String labelHint
    ) {
        if (node == null) return null;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (!r.isEmpty() && node.isClickable()
                && Math.abs(r.centerX() - targetBounds.centerX()) <= 36
                && Math.abs(r.centerY() - targetBounds.centerY()) <= 36) {
            return node;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo m = findBestClickableNodeAtBounds(child, targetBounds, labelHint);
                if (m != null) {
                    if (m != child) safeRecycle(child);
                    return m;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    /**
     * Autonomously opens WhatsApp -> Updates/Status tab -> skips "My status" & "Channels" ->
     * opens either the requested contact's status or the first friend's status (unseen first, then viewed).
     * MUST be called from a background worker thread.
     */
    public ActionOutcome openWhatsAppStatus(@Nullable String contactName) {
        String[] waPkgs = new String[]{"com.whatsapp", "com.whatsapp.w4b"};
        if (!waitForPackageForeground(waPkgs, 3800L)) {
            return new ActionOutcome(false, "WhatsApp did not open in time. Please try again.", "app_not_foreground", "", "", null);
        }
        String fgWa = getForegroundPackageName();
        if (isWhatsAppPackage(fgWa)) {
            lastStoryAppPackage = fgWa;
        }
        waitForUiSettleAndTree(waPkgs, 2100L);

        int[] size = getRealScreenSize();
        int sw = size[0];
        int sh = size[1];
        String targetQuery = normalizePersonQuery(contactName);

        // Pre-check screen blocker (App Lock / Login / Modal Popup) and check if already inside Status viewer
        AccessibilityNodeInfo initialRoot = getTargetPackageRootWindow(waPkgs);
        if (initialRoot != null) {
            boolean alreadyViewing = false;
            ActionOutcome blocker = null;
            try {
                blocker = detectAndHandleStoryScreenBlocker(initialRoot, "WhatsApp", sh);
                if (blocker == null) {
                    alreadyViewing = isInsideWhatsAppStatusViewer(initialRoot, sh);
                }
            } finally {
                safeRecycle(initialRoot);
            }
            if (blocker != null) {
                return blocker;
            }
            if (alreadyViewing) {
                if (targetQuery.isEmpty()) {
                    return new ActionOutcome(true, "WhatsApp status is already playing.", "viewer_open", "", "already_open", null);
                }
                performGlobalAction(GLOBAL_ACTION_BACK);
                waitForUiSettleAndTree(waPkgs, 1200L);
            }
        }

        // 1. Ensure Updates / Status tab is visible and active via node localization (never blind coords)
        boolean onUpdatesScreen = false;
        boolean tappedUpdatesTab = false;
        for (int attempt = 0; attempt < 4; attempt++) {
            AccessibilityNodeInfo root = getTargetPackageRootWindow(waPkgs);
            if (root != null) {
                try {
                    ActionOutcome blocker = detectAndHandleStoryScreenBlocker(root, "WhatsApp", sh);
                    if (blocker != null) {
                        return blocker;
                    }
                    if (isOnWhatsAppUpdatesScreen(root, sh)) {
                        onUpdatesScreen = true;
                        break;
                    }
                    AccessibilityNodeInfo tab = findWhatsAppUpdatesTabNode(root, sh);
                    if (tab != null) {
                        Rect r = new Rect();
                        tab.getBoundsInScreen(r);
                        boolean clicked = performClickOnNodeOrParent(tab);
                        if (!clicked && !r.isEmpty()) {
                            clicked = dispatchBlockingTap(r.centerX(), r.centerY(), 65L);
                        }
                        safeRecycleIfNotRoot(tab, root);
                        if (clicked) {
                            tappedUpdatesTab = true;
                            waitForUiSettleAndTree(waPkgs, 1500L);
                            break;
                        }
                    }
                } finally {
                    safeRecycle(root);
                }
            }
            if (attempt < 3) {
                performGlobalAction(GLOBAL_ACTION_BACK);
                sleepQuietly(320L);
            }
        }

        // Verify arrival on Updates screen; if neither tab nor Updates screen resolved in nodes, escalate to Vision
        AccessibilityNodeInfo verifyTabRoot = getTargetPackageRootWindow(waPkgs);
        if (verifyTabRoot != null) {
            try {
                onUpdatesScreen = isOnWhatsAppUpdatesScreen(verifyTabRoot, sh);
                if (!onUpdatesScreen) {
                    AccessibilityNodeInfo tab2 = findWhatsAppUpdatesTabNode(verifyTabRoot, sh);
                    if (tab2 != null) {
                        Rect r = new Rect();
                        tab2.getBoundsInScreen(r);
                        if (!performClickOnNodeOrParent(tab2) && !r.isEmpty()) {
                            dispatchBlockingTap(r.centerX(), r.centerY(), 65L);
                        }
                        safeRecycleIfNotRoot(tab2, verifyTabRoot);
                        waitForUiSettleAndTree(waPkgs, 1200L);
                        AccessibilityNodeInfo recheck = getTargetPackageRootWindow(waPkgs);
                        if (recheck != null) {
                            try {
                                onUpdatesScreen = isOnWhatsAppUpdatesScreen(recheck, sh);
                            } finally {
                                safeRecycle(recheck);
                            }
                        }
                    }
                }
            } finally {
                safeRecycle(verifyTabRoot);
            }
        }

        if (!tappedUpdatesTab && !onUpdatesScreen) {
            return new ActionOutcome(
                false,
                "Could not confirm WhatsApp Updates tab via accessibility nodes; escalating to visual check.",
                "needs_visual_check",
                contactName != null ? contactName : "",
                "updates_tab_unverified",
                null
            );
        }

        // Reset Updates tab scroll position to the top so Status section is not hidden above Channels
        ensureWhatsAppUpdatesScrolledToTop(waPkgs, sw, sh);

        int maxScanRounds = targetQuery.isEmpty() ? 2 : 5;
        boolean expandedViewedOnce = false;
        boolean swipedTrayHorizontally = false;
        int trayMetaLastY = 0;
        String lastDiagLabels = "";

        for (int round = 0; round < maxScanRounds; round++) {
            List<StoryItemCandidate> candidates = new ArrayList<>();
            int[] trayMeta = new int[]{0, 0}; // [hasHorizontalTray, trayCenterY]
            AccessibilityNodeInfo root = getTargetPackageRootWindow(waPkgs);
            if (root != null) {
                try {
                    collectWhatsAppStatusCandidates(root, sw, sh, candidates, trayMeta);
                    if (candidates.isEmpty() && targetQuery.isEmpty()) {
                        // Multi-layout safety net: anchor directly off "My status" / "Add status" bounds
                        // to locate friend portrait/avatar cards to its right even on obfuscated Compose layouts.
                        collectWhatsAppCardsRelativeToSelfSlot(root, sw, sh, candidates, trayMeta);
                    }
                    if (candidates.isEmpty()) {
                        lastDiagLabels = collectVisibleTopLabelsDiagnostic(root, sh);
                    }
                } finally {
                    safeRecycle(root);
                }
            }

            // If only unseen statuses were checked and none found (or user wants a specific person not in unseen),
            // expand "Viewed updates" / "Seen updates" header once so viewed statuses become available too.
            boolean hasUnseenCandidate = false;
            for (StoryItemCandidate c : candidates) {
                if (c.unseen) {
                    hasUnseenCandidate = true;
                    break;
                }
            }

            if ((!hasUnseenCandidate || candidates.isEmpty()) && !expandedViewedOnce) {
                AccessibilityNodeInfo expRoot = getTargetPackageRootWindow(waPkgs);
                if (expRoot != null) {
                    try {
                        AccessibilityNodeInfo viewedToggle = findNodeByExactOrDesc(
                            expRoot,
                            new String[]{
                                "viewed updates", "seen updates", "देखे गए अपडेट", "দেখা আপডেট"
                            }
                        );
                        if (viewedToggle != null) {
                            Rect vr = new Rect();
                            viewedToggle.getBoundsInScreen(vr);
                            boolean expanded = performClickOnNodeOrParent(viewedToggle);
                            if (!expanded && !vr.isEmpty()) {
                                expanded = dispatchBlockingTap(vr.centerX(), vr.centerY(), 65L);
                            }
                            safeRecycleIfNotRoot(viewedToggle, expRoot);
                            expandedViewedOnce = true;
                            if (expanded) {
                                sleepQuietly(480L);
                                AccessibilityNodeInfo reRoot = getTargetPackageRootWindow(waPkgs);
                                if (reRoot != null) {
                                    try {
                                        candidates.clear();
                                        collectWhatsAppStatusCandidates(reRoot, sw, sh, candidates, trayMeta);
                                        if (candidates.isEmpty() && targetQuery.isEmpty()) {
                                            collectWhatsAppCardsRelativeToSelfSlot(reRoot, sw, sh, candidates, trayMeta);
                                        }
                                    } finally {
                                        safeRecycle(reRoot);
                                    }
                                }
                            }
                        }
                    } finally {
                        safeRecycle(expRoot);
                    }
                }
            }

            List<StoryItemCandidate> orderedPicks = new ArrayList<>();
            if (!targetQuery.isEmpty()) {
                for (StoryItemCandidate c : candidates) {
                    if (matchesPersonQuery(c, targetQuery)) {
                        orderedPicks.add(c);
                    }
                }
            } else if (!candidates.isEmpty()) {
                // Confirmed preference: open first unseen friend status, or viewed status if all are seen
                for (StoryItemCandidate c : candidates) {
                    if (c.unseen) orderedPicks.add(c);
                }
                for (StoryItemCandidate c : candidates) {
                    if (!c.unseen) orderedPicks.add(c);
                }
            }

            int maxTapTries = Math.min(orderedPicks.size(), 3);
            for (int tryIdx = 0; tryIdx < maxTapTries; tryIdx++) {
                StoryItemCandidate picked = orderedPicks.get(tryIdx);
                clickBoundsOrMatchingNode(picked.bounds, picked.label);
                sleepQuietly(580L);
                AccessibilityNodeInfo verifyRoot = getTargetPackageRootWindow(waPkgs);
                boolean enteredViewer = false;
                if (verifyRoot != null) {
                    try {
                        enteredViewer = isInsideWhatsAppStatusViewer(verifyRoot, sh);
                    } finally {
                        safeRecycle(verifyRoot);
                    }
                }
                if (!enteredViewer) {
                    // Direct coordinate tap in upper-center of card (avoids overlapping text badges)
                    int tapY = picked.bounds.top + Math.max(24, (int) (picked.bounds.height() * 0.44f));
                    dispatchBlockingTap(picked.bounds.centerX(), tapY, 70L);
                    sleepQuietly(600L);
                    AccessibilityNodeInfo verifyRoot2 = getTargetPackageRootWindow(waPkgs);
                    if (verifyRoot2 != null) {
                        try {
                            enteredViewer = isInsideWhatsAppStatusViewer(verifyRoot2, sh);
                        } finally {
                            safeRecycle(verifyRoot2);
                        }
                    }
                }
                if (enteredViewer) {
                    String cleanName = cleanSnippet(picked.label, 40);
                    if (cleanName.startsWith("Friend status")) {
                        cleanName = "";
                    }
                    return new ActionOutcome(
                        true,
                        cleanName.isEmpty()
                            ? "Opened WhatsApp status."
                            : "Opened " + cleanName + "'s WhatsApp status.",
                        "viewer_open",
                        cleanName,
                        picked.unseen ? "unseen_status" : "viewed_status",
                        null
                    );
                }
            }

            // Scroll ONLY when appropriate:
            // - For generic "open status" (empty targetQuery), NEVER blindly swipe the horizontal tray
            //   left past friend statuses before Vision grounding sees the screen! Only ensure we are at top.
            // - For a specific contact search, swipe the horizontal tray or vertical list to find them.
            if (round < maxScanRounds - 1) {
                if (!targetQuery.isEmpty()) {
                    if (trayMeta[0] == 1 && trayMeta[1] > 0) {
                        trayMetaLastY = trayMeta[1];
                        dispatchBlockingSwipe(sw * 0.85f, trayMeta[1], sw * 0.18f, trayMeta[1], 240L);
                        swipedTrayHorizontally = true;
                    } else {
                        dispatchBlockingSwipe(sw * 0.50f, sh * 0.64f, sw * 0.50f, sh * 0.34f, 250L);
                    }
                } else {
                    ensureWhatsAppUpdatesScrolledToTop(waPkgs, sw, sh);
                }
                sleepQuietly(480L);
            }
        }

        if (swipedTrayHorizontally && trayMetaLastY > 0) {
            // Rewind tray back toward start so Vision fallback sees the primary status cards too
            dispatchBlockingSwipe(sw * 0.18f, trayMetaLastY, sw * 0.88f, trayMetaLastY, 220L);
            sleepQuietly(360L);
        }

        if (!targetQuery.isEmpty()) {
            return new ActionOutcome(
                false,
                "Opened WhatsApp Updates, but could not find a status from " + contactName + " in the accessibility tree.",
                "needs_visual_check",
                contactName != null ? contactName : "",
                lastDiagLabels,
                null
            );
        }
        return new ActionOutcome(
            false,
            "Opened WhatsApp Updates tab, but no friends' statuses were detected in the accessibility tree.",
            "needs_visual_check",
            "",
            lastDiagLabels,
            null
        );
    }

    private AccessibilityNodeInfo findWhatsAppUpdatesTabNode(AccessibilityNodeInfo root, int sh) {
        if (root == null) return null;
        String[] tabLabels = new String[]{
            "updates", "status", "अपडेट", "स्टेटस", "আপডেট", "স্ট্যাটাস"
        };
        return findTabNodeRecursive(root, tabLabels, sh, true);
    }

    private AccessibilityNodeInfo findTabNodeRecursive(
        AccessibilityNodeInfo node,
        String[] labels,
        int sh,
        boolean allowTopBar
    ) {
        if (node == null) return null;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        boolean inNavBand = r.centerY() >= sh * 0.80f || (allowTopBar && r.centerY() <= sh * 0.25f);
        if (inNavBand && !r.isEmpty() && r.width() > 0 && r.height() > 0) {
            String txt = node.getText() != null ? node.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
            String desc = node.getContentDescription() != null
                ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT)
                : "";
            String resId = node.getViewIdResourceName() != null
                ? node.getViewIdResourceName().toLowerCase(Locale.ROOT)
                : "";
            if (resId.contains("updates_tab") || resId.contains("status_tab") || resId.endsWith(":id/feed_tab")) {
                return node;
            }
            for (String lbl : labels) {
                if (txt.equals(lbl)
                        || desc.equals(lbl)
                        || desc.startsWith(lbl + ",")
                        || desc.startsWith(lbl + " ")
                        || desc.contains(" " + lbl + " ")
                        || txt.startsWith(lbl + " ")) {
                    return node;
                }
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findTabNodeRecursive(child, labels, sh, allowTopBar);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private void collectWhatsAppStatusCandidates(
        AccessibilityNodeInfo root,
        int sw,
        int sh,
        List<StoryItemCandidate> out,
        int[] trayMeta
    ) {
        // Locate "Channels" section Y boundary so we NEVER click WhatsApp Channels instead of Statuses.
        // Guard >= 30% screen height so small top chips/pills never clamp out the Status section.
        int channelsTopY = findSectionHeaderTopY(root, new String[]{"channels", "find channels", "चैनल", "চ্যানেল"}, sh);
        int viewedTopY = findSectionHeaderTopY(root, new String[]{"viewed updates", "seen updates", "देखे गए अपडेट", "দেখা আপডেট"}, sh);
        int maxAllowedCenterY = channelsTopY >= (int) (sh * 0.30f) ? channelsTopY - 4 : (int) (sh * 0.85f);

        collectWhatsAppStatusNodesRecursive(root, sw, sh, maxAllowedCenterY, viewedTopY, out, trayMeta, 0);

        // Sort nicely: top band left-to-right (horizontal cards), else top-to-bottom
        Collections.sort(out, (a, b) -> {
            if (Math.abs(a.bounds.centerY() - b.bounds.centerY()) < sh * 0.08f) {
                return Integer.compare(a.bounds.centerX(), b.bounds.centerX());
            }
            return Integer.compare(a.bounds.top, b.bounds.top);
        });
    }

    private int findSectionHeaderTopY(AccessibilityNodeInfo node, String[] headers, int sh) {
        if (node == null) return sh;
        int bestY = sh;
        String txt = node.getText() != null ? node.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
        String desc = node.getContentDescription() != null
            ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT)
            : "";
        for (String h : headers) {
            if (txt.equals(h) || desc.equals(h)) {
                Rect r = new Rect();
                node.getBoundsInScreen(r);
                if (!r.isEmpty() && r.top > sh * 0.16f && r.top < bestY) {
                    bestY = r.top;
                }
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                int y = findSectionHeaderTopY(child, headers, sh);
                if (y < bestY) bestY = y;
                safeRecycle(child);
            }
        }
        return bestY;
    }

    private boolean hasHorizontallyLaidOutChildren(AccessibilityNodeInfo node, int sw) {
        if (node == null) return false;
        int count = node.getChildCount();
        if (count < 2) return false;
        int firstLeft = Integer.MAX_VALUE;
        int secondRight = 0;
        int distinctColumns = 0;
        int prevCenterX = -1;
        for (int i = 0; i < Math.min(count, 6); i++) {
            AccessibilityNodeInfo c = node.getChild(i);
            if (c == null) continue;
            Rect cr = new Rect();
            c.getBoundsInScreen(cr);
            safeRecycle(c);
            if (!cr.isEmpty() && cr.width() >= sw * 0.12f && cr.width() <= sw * 0.48f) {
                if (cr.left < firstLeft) firstLeft = cr.left;
                if (cr.right > secondRight) secondRight = cr.right;
                if (prevCenterX < 0 || Math.abs(cr.centerX() - prevCenterX) >= sw * 0.14f) {
                    distinctColumns++;
                    prevCenterX = cr.centerX();
                }
            }
        }
        return distinctColumns >= 2 && (secondRight - firstLeft) >= sw * 0.35f;
    }

    private void collectWhatsAppStatusNodesRecursive(
        AccessibilityNodeInfo node,
        int sw,
        int sh,
        int maxAllowedCenterY,
        int viewedSectionTopY,
        List<StoryItemCandidate> out,
        int[] trayMeta,
        int depth
    ) {
        if (node == null || depth > 28 || out.size() >= 32) return;

        Rect r = new Rect();
        node.getBoundsInScreen(r);
        boolean validBounds = !r.isEmpty() && r.width() > 0 && r.height() > 0 && r.right > 0 && r.bottom > 0 && r.left < sw && r.top < sh;

        String resId = node.getViewIdResourceName() != null
            ? node.getViewIdResourceName().toLowerCase(Locale.ROOT)
            : "";
        CharSequence clsSeq = node.getClassName();
        String clsName = clsSeq != null ? clsSeq.toString() : "";

        boolean isCarouselContainer = clsName.contains("RecyclerView")
            || clsName.contains("HorizontalScrollView")
            || clsName.contains("ListView")
            || resId.contains("status_list")
            || resId.contains("updates_list")
            || resId.contains("status_tray");

        boolean looksLikeHorizontalStatusRow = validBounds
            && r.top >= sh * 0.09f && r.centerY() < maxAllowedCenterY
            && r.width() >= sw * 0.68f && r.height() >= sh * 0.07f && r.height() <= sh * 0.44f
            && node.getChildCount() >= 2
            && hasHorizontallyLaidOutChildren(node, sw);

        // Detect horizontal status tray (RecyclerView, HorizontalScrollView, OR Jetpack Compose ViewGroup/LazyRow)
        if (validBounds
                && (isCarouselContainer || resId.contains("recycler") || looksLikeHorizontalStatusRow)
                && r.top >= sh * 0.09f && r.centerY() < maxAllowedCenterY
                && r.width() >= sw * 0.68f && r.height() >= sh * 0.07f && r.height() <= sh * 0.44f) {
            trayMeta[0] = 1;
            trayMeta[1] = r.centerY();

            // Modern WhatsApp portrait-card & circular-avatar carousel support (including Compose/obfuscated nodes):
            // Inspect direct children of the horizontal status carousel if they are portrait/square cards
            int childCount = node.getChildCount();
            if (childCount >= 2 && hasHorizontallyLaidOutChildren(node, sw)) {
                for (int i = 0; i < childCount; i++) {
                    AccessibilityNodeInfo card = node.getChild(i);
                    if (card == null) continue;
                    try {
                        Rect cr = new Rect();
                        card.getBoundsInScreen(cr);
                        if (!cr.isEmpty() && cr.width() >= sw * 0.13f && cr.width() <= sw * 0.48f
                                && cr.height() >= sh * 0.065f && cr.height() <= sh * 0.42f
                                && cr.centerY() < maxAllowedCenterY && cr.right > 16 && cr.left < sw - 16) {
                            String cardResId = card.getViewIdResourceName() != null
                                ? card.getViewIdResourceName().toLowerCase(Locale.ROOT)
                                : "";
                            String cardLabel = collectNodeCombinedLabel(card);
                            String cardLower = cardLabel.toLowerCase(Locale.ROOT).trim();
                            boolean isSelfCard = cardResId.contains("my_status")
                                || cardResId.contains("add_status")
                                || cardLower.contains("my status")
                                || cardLower.contains("add status")
                                || cardLower.contains("tap to add")
                                || cardLower.contains("मेरा स्टेटस")
                                || cardLower.contains("स्टेटस जोड़ें")
                                || cardLower.contains("আমার স্ট্যাটাস")
                                || (i == 0 && cr.left < sw * 0.14f
                                    && (cardLabel.isEmpty() || isExcludedWhatsAppStatusLabel(cardLabel, cardResId)));
                            boolean isChannelOrChrome = cardResId.contains("channel")
                                || cardLower.contains("follow")
                                || cardLower.contains("explore")
                                || cardLower.contains("find channels")
                                || cardLower.equals("channels");
                            if (!isSelfCard && !isChannelOrChrome) {
                                if (!isExcludedWhatsAppStatusLabel(cardLabel, cardResId)) {
                                    if (!hasOverlappingCandidate(out, cr)) {
                                        boolean unseen = !cardLower.contains("viewed")
                                            && !cardLower.contains("seen")
                                            && !cardLower.contains("देखे गए")
                                            && !cardLower.contains("দেখা")
                                            && cr.centerY() < viewedSectionTopY;
                                        out.add(new StoryItemCandidate(cardLabel, new Rect(cr), unseen));
                                    }
                                } else if (i >= 1 && (cardLabel.isEmpty() || cardLower.equals("status"))
                                        && (card.isClickable() || hasClickableDescendant(card, 3))) {
                                    // Compose portrait status card with sparse or generic accessibility label
                                    if (!hasOverlappingCandidate(out, cr)) {
                                        out.add(new StoryItemCandidate("Friend status " + i, new Rect(cr), true));
                                    }
                                }
                            }
                        }
                    } finally {
                        safeRecycle(card);
                    }
                }
                if (!out.isEmpty()) {
                    return;
                }
            }
        }

        if (validBounds && r.top < maxAllowedCenterY && !isCarouselContainer) {
            boolean inValidBand = r.top >= (int) (sh * 0.08f) && r.centerY() < maxAllowedCenterY && r.bottom <= (int) (sh * 0.88f);
            boolean isHorizontalCard = r.width() >= (int) (sw * 0.12f)
                && r.width() <= (int) (sw * 0.48f)
                && r.height() >= (int) (sh * 0.055f)
                && r.height() <= (int) (sh * 0.40f);
            boolean isVerticalStatusRow = r.width() >= (int) (sw * 0.50f)
                && r.height() >= (int) (sh * 0.045f)
                && r.height() <= (int) (sh * 0.17f)
                && !hasHorizontallyLaidOutChildren(node, sw);

            boolean interactiveOrLabeled = node.isClickable()
                || hasClickableAncestorWithin(node, 2)
                || resId.contains("status")
                || resId.contains("contact");

            if (inValidBand && interactiveOrLabeled && (isHorizontalCard || isVerticalStatusRow)) {
                String label = collectNodeCombinedLabel(node);
                if (!isExcludedWhatsAppStatusLabel(label, resId)) {
                    if (!hasOverlappingCandidate(out, r)) {
                        String lower = label.toLowerCase(Locale.ROOT);
                        boolean unseen = !lower.contains("viewed")
                            && !lower.contains("seen")
                            && !lower.contains("देखे गए")
                            && !lower.contains("দেখা")
                            && r.centerY() < viewedSectionTopY;
                        out.add(new StoryItemCandidate(label, new Rect(r), unseen));
                        if (isHorizontalCard && trayMeta[0] == 0) {
                            trayMeta[0] = 1;
                            trayMeta[1] = r.centerY();
                        }
                        return;
                    }
                }
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectWhatsAppStatusNodesRecursive(child, sw, sh, maxAllowedCenterY, viewedSectionTopY, out, trayMeta, depth + 1);
                safeRecycle(child);
            }
        }
    }

    private boolean hasClickableDescendant(AccessibilityNodeInfo node, int maxDepth) {
        if (node == null || maxDepth < 0) return false;
        if (node.isClickable()) return true;
        if (maxDepth == 0) return false;
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean found = hasClickableDescendant(child, maxDepth - 1);
                safeRecycle(child);
                if (found) return true;
            }
        }
        return false;
    }

    /**
     * Geometry-relative fallback for WhatsApp 2025/2026 portrait-card and circular-avatar trays:
     * Locates the "My status" / "Add status" self card and collects sibling friend cards directly
     * to its right in the exact same horizontal band, even when friend cards omit accessibility text.
     */
    private void collectWhatsAppCardsRelativeToSelfSlot(
        AccessibilityNodeInfo root,
        int sw,
        int sh,
        List<StoryItemCandidate> out,
        int[] trayMeta
    ) {
        if (root == null) return;
        Rect selfRect = findWhatsAppSelfStatusCardBounds(root, sw, sh);
        if (selfRect == null || selfRect.isEmpty()) return;

        // Only applies to horizontal trays where "My status" occupies the left portion of the row
        if (selfRect.width() > sw * 0.52f || selfRect.left > sw * 0.35f) return;

        int bandTop = Math.max((int) (sh * 0.08f), selfRect.top - (int) (sh * 0.04f));
        int bandBottom = Math.min((int) (sh * 0.72f), selfRect.bottom + (int) (sh * 0.04f));
        int minLeft = selfRect.right - 12;
        trayMeta[0] = 1;
        trayMeta[1] = selfRect.centerY();

        collectWhatsAppSiblingCardsInBand(root, sw, sh, minLeft, bandTop, bandBottom, selfRect, out, 0);
        Collections.sort(out, (a, b) -> Integer.compare(a.bounds.centerX(), b.bounds.centerX()));
    }

    @Nullable
    private Rect findWhatsAppSelfStatusCardBounds(AccessibilityNodeInfo node, int sw, int sh) {
        if (node == null) return null;
        String label = collectNodeCombinedLabel(node).toLowerCase(Locale.ROOT);
        String resId = node.getViewIdResourceName() != null
            ? node.getViewIdResourceName().toLowerCase(Locale.ROOT)
            : "";
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        boolean isSelfText = resId.contains("my_status")
            || resId.contains("add_status")
            || label.contains("my status")
            || label.contains("add status")
            || label.contains("tap to add")
            || label.contains("मेरा स्टेटस")
            || label.contains("स्टेटस जोड़ें")
            || label.contains("আমার স্ট্যাটাস");
        if (isSelfText && !r.isEmpty() && r.top >= sh * 0.08f && r.bottom <= sh * 0.65f
                && r.width() >= sw * 0.14f && r.width() <= sw * 0.48f
                && r.height() >= sh * 0.06f && r.height() <= sh * 0.42f) {
            return r;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                Rect found = findWhatsAppSelfStatusCardBounds(child, sw, sh);
                safeRecycle(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private void collectWhatsAppSiblingCardsInBand(
        AccessibilityNodeInfo node,
        int sw,
        int sh,
        int minLeft,
        int bandTop,
        int bandBottom,
        Rect selfRect,
        List<StoryItemCandidate> out,
        int depth
    ) {
        if (node == null || depth > 28 || out.size() >= 12) return;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (!r.isEmpty()
                && r.left >= minLeft
                && r.right <= sw + 40
                && r.top >= bandTop
                && r.bottom <= bandBottom
                && r.width() >= sw * 0.13f && r.width() <= sw * 0.48f
                && r.height() >= Math.max((int) (sh * 0.055f), (int) (selfRect.height() * 0.55f))
                && r.height() <= Math.min((int) (sh * 0.42f), (int) (selfRect.height() * 1.45f))
                && (node.isClickable() || hasClickableDescendant(node, 2) || hasClickableAncestorWithin(node, 2))) {
            String resId = node.getViewIdResourceName() != null
                ? node.getViewIdResourceName().toLowerCase(Locale.ROOT)
                : "";
            String label = collectNodeCombinedLabel(node);
            String lower = label.toLowerCase(Locale.ROOT);
            if (!resId.contains("channel") && !lower.contains("follow") && !lower.contains("explore")) {
                if (!hasOverlappingCandidate(out, r)) {
                    String safeLabel = label.isEmpty() ? ("Friend status " + (out.size() + 1)) : label;
                    boolean unseen = !lower.contains("viewed") && !lower.contains("seen");
                    out.add(new StoryItemCandidate(safeLabel, new Rect(r), unseen));
                    return;
                }
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectWhatsAppSiblingCardsInBand(child, sw, sh, minLeft, bandTop, bandBottom, selfRect, out, depth + 1);
                safeRecycle(child);
            }
        }
    }

    private boolean isExcludedWhatsAppStatusLabel(String rawLabel, String resId) {
        if (resId.contains("my_status") || resId.contains("add_status") || resId.contains("fab")
                || resId.contains("channel") || resId.contains("camera") || resId.contains("search")) {
            return true;
        }
        String lower = rawLabel.toLowerCase(Locale.ROOT).trim();
        if (lower.isEmpty()) return true;
        return lower.contains("my status")
            || lower.contains("add status")
            || lower.contains("tap to add")
            || lower.contains("disappears after 24 hours")
            || lower.contains("share status updates")
            || lower.contains("मेरा स्टेटस")
            || lower.contains("स्टेटस जोड़ें")
            || lower.contains("আমার স্ট্যাটাস")
            || lower.equals("status")
            || lower.equals("updates")
            || lower.equals("recent updates")
            || lower.equals("viewed updates")
            || lower.equals("seen updates")
            || lower.equals("muted updates")
            || lower.equals("channels")
            || lower.equals("explore")
            || lower.equals("follow")
            || lower.contains("find channels")
            || lower.contains("stay updated on topics")
            || lower.contains("see all")
            || lower.contains("meta ai")
            || lower.equals("camera")
            || lower.equals("search")
            || lower.equals("more options")
            || lower.equals("new text status")
            || lower.equals("new status")
            || lower.equals("chats")
            || lower.equals("communities")
            || lower.equals("calls");
    }

    /**
     * Autonomously opens Instagram -> Home tab top feed -> skips "Your story" ->
     * opens either the requested user's story or the first friend's story (unseen first, then viewed).
     * MUST be called from a background worker thread.
     */
    public ActionOutcome openInstagramStories(@Nullable String targetUser) {
        String[] igPkgs = new String[]{"com.instagram.android"};
        if (!waitForPackageForeground(igPkgs, 3800L)) {
            return new ActionOutcome(false, "Instagram did not open in time. Please try again.", "app_not_foreground", "", "", null);
        }
        lastStoryAppPackage = "com.instagram.android";
        waitForUiSettleAndTree(igPkgs, 2100L);

        int[] size = getRealScreenSize();
        int sw = size[0];
        int sh = size[1];
        String targetQuery = normalizePersonQuery(targetUser);

        // Pre-check screen blocker (App Lock / Login / Modal Popup) and check if already inside Story viewer
        AccessibilityNodeInfo initialRoot = getTargetPackageRootWindow(igPkgs);
        if (initialRoot != null) {
            boolean alreadyViewing = false;
            ActionOutcome blocker = null;
            try {
                blocker = detectAndHandleStoryScreenBlocker(initialRoot, "Instagram", sh);
                if (blocker == null) {
                    alreadyViewing = isInsideInstagramStoryViewer(initialRoot, sh);
                }
            } finally {
                safeRecycle(initialRoot);
            }
            if (blocker != null) {
                return blocker;
            }
            if (alreadyViewing) {
                if (targetQuery.isEmpty()) {
                    return new ActionOutcome(true, "Instagram story is already playing.", "viewer_open", "", "already_open", null);
                }
                performGlobalAction(GLOBAL_ACTION_BACK);
                waitForUiSettleAndTree(igPkgs, 1200L);
            }
        }

        // 1. Ensure we are on Home tab via node lookup (never blind coordinates)
        boolean navigatedHome = false;
        for (int backAttempt = 0; backAttempt < 4; backAttempt++) {
            AccessibilityNodeInfo root = getTargetPackageRootWindow(igPkgs);
            boolean hasHomeTab = false;
            if (root != null) {
                try {
                    ActionOutcome blocker = detectAndHandleStoryScreenBlocker(root, "Instagram", sh);
                    if (blocker != null) {
                        return blocker;
                    }
                    AccessibilityNodeInfo homeTab = findInstagramHomeTabNode(root, sh);
                    if (homeTab != null) {
                        hasHomeTab = true;
                        Rect r = new Rect();
                        homeTab.getBoundsInScreen(r);
                        boolean clicked = performClickOnNodeOrParent(homeTab);
                        if (!clicked && !r.isEmpty()) {
                            clicked = dispatchBlockingTap(r.centerX(), r.centerY(), 65L);
                        }
                        safeRecycleIfNotRoot(homeTab, root);
                        navigatedHome = clicked || hasHomeTab;
                    }
                } finally {
                    safeRecycle(root);
                }
            }
            if (navigatedHome) {
                waitForUiSettleAndTree(igPkgs, 1500L);
                break;
            }
            if (backAttempt < 3) {
                performGlobalAction(GLOBAL_ACTION_BACK);
                sleepQuietly(320L);
            }
        }

        // 2. Check if story tray is visible; if scrolled down feed, tap Home tab again + gentle scroll-to-top
        List<StoryItemCandidate> initialCheck = new ArrayList<>();
        int[] trayMeta = new int[]{0, (int) (sh * 0.18f)};
        AccessibilityNodeInfo checkRoot = getTargetPackageRootWindow(igPkgs);
        if (checkRoot != null) {
            try {
                collectInstagramStoryCandidates(checkRoot, sw, sh, initialCheck, trayMeta);
            } finally {
                safeRecycle(checkRoot);
            }
        }
        if (initialCheck.isEmpty()) {
            boolean retappedHome = false;
            AccessibilityNodeInfo root2 = getTargetPackageRootWindow(igPkgs);
            if (root2 != null) {
                try {
                    AccessibilityNodeInfo homeTab = findInstagramHomeTabNode(root2, sh);
                    if (homeTab != null) {
                        Rect r = new Rect();
                        homeTab.getBoundsInScreen(r);
                        retappedHome = performClickOnNodeOrParent(homeTab);
                        if (!retappedHome && !r.isEmpty()) {
                            retappedHome = dispatchBlockingTap(r.centerX(), r.centerY(), 65L);
                        }
                        safeRecycleIfNotRoot(homeTab, root2);
                    }
                } finally {
                    safeRecycle(root2);
                }
            }
            if (!navigatedHome && !retappedHome) {
                return new ActionOutcome(
                    false,
                    "Could not locate Instagram Home tab in accessibility tree; escalating to visual check.",
                    "needs_visual_check",
                    targetUser != null ? targetUser : "",
                    "home_tab_unverified",
                    null
                );
            }
            waitForUiSettleAndTree(igPkgs, 1200L);
            List<StoryItemCandidate> afterHomeTap = new ArrayList<>();
            AccessibilityNodeInfo checkRoot2 = getTargetPackageRootWindow(igPkgs);
            if (checkRoot2 != null) {
                try {
                    collectInstagramStoryCandidates(checkRoot2, sw, sh, afterHomeTap, trayMeta);
                } finally {
                    safeRecycle(checkRoot2);
                }
            }
            if (afterHomeTap.isEmpty()) {
                dispatchBlockingSwipe(sw * 0.50f, sh * 0.34f, sw * 0.50f, sh * 0.78f, 240L);
                sleepQuietly(480L);
            }
        }

        int maxScanRounds = targetQuery.isEmpty() ? 3 : 5;
        String lastDiagLabels = "";

        for (int round = 0; round < maxScanRounds; round++) {
            List<StoryItemCandidate> candidates = new ArrayList<>();
            AccessibilityNodeInfo root = getTargetPackageRootWindow(igPkgs);
            if (root != null) {
                try {
                    collectInstagramStoryCandidates(root, sw, sh, candidates, trayMeta);
                    if (candidates.isEmpty()) {
                        lastDiagLabels = collectVisibleTopLabelsDiagnostic(root, sh);
                    }
                } finally {
                    safeRecycle(root);
                }
            }

            StoryItemCandidate picked = null;
            if (!targetQuery.isEmpty()) {
                for (StoryItemCandidate c : candidates) {
                    if (matchesPersonQuery(c, targetQuery)) {
                        picked = c;
                        break;
                    }
                }
            } else if (!candidates.isEmpty()) {
                for (StoryItemCandidate c : candidates) {
                    if (c.unseen) {
                        picked = c;
                        break;
                    }
                }
                if (picked == null) {
                    picked = candidates.get(0);
                }
            }

            if (picked != null) {
                clickBoundsOrMatchingNode(picked.bounds, picked.label);
                sleepQuietly(540L);
                AccessibilityNodeInfo verifyRoot = getTargetPackageRootWindow(igPkgs);
                boolean enteredViewer = false;
                if (verifyRoot != null) {
                    try {
                        enteredViewer = isInsideInstagramStoryViewer(verifyRoot, sh);
                    } finally {
                        safeRecycle(verifyRoot);
                    }
                }
                if (!enteredViewer) {
                    dispatchBlockingTap(picked.bounds.centerX(), picked.bounds.centerY(), 70L);
                    sleepQuietly(540L);
                    AccessibilityNodeInfo verifyRoot2 = getTargetPackageRootWindow(igPkgs);
                    if (verifyRoot2 != null) {
                        try {
                            enteredViewer = isInsideInstagramStoryViewer(verifyRoot2, sh);
                        } finally {
                            safeRecycle(verifyRoot2);
                        }
                    }
                }
                if (enteredViewer) {
                    String cleanName = cleanInstagramStoryDisplayName(picked.label);
                    return new ActionOutcome(
                        true,
                        cleanName.isEmpty()
                            ? "Opened Instagram story."
                            : "Opened " + cleanName + "'s Instagram story.",
                        "viewer_open",
                        cleanName,
                        picked.unseen ? "unseen_story" : "viewed_story",
                        null
                    );
                }
            }

            // Scroll the horizontal story tray left ONLY when searching for a specific user;
            // when opening the first friend story, never swipe unseen stories off-screen before Vision checks!
            if (round < maxScanRounds - 1 && !targetQuery.isEmpty()) {
                float swipeY = trayMeta[1] > 0 ? trayMeta[1] : sh * 0.18f;
                dispatchBlockingSwipe(sw * 0.85f, swipeY, sw * 0.16f, swipeY, 230L);
                sleepQuietly(460L);
            } else if (round < maxScanRounds - 1 && targetQuery.isEmpty()) {
                break;
            }
        }

        // Pro fallback for named Instagram username: open profile directly & tap story avatar ring
        if (targetUser != null && !targetUser.trim().isEmpty()) {
            String handle = targetUser.trim().replaceAll("^@+", "");
            if (!handle.contains(" ")) {
                try {
                    Intent profileIntent = new Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("http://instagram.com/_u/" + Uri.encode(handle))
                    );
                    profileIntent.setPackage("com.instagram.android");
                    profileIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(profileIntent);
                    sleepQuietly(1350L);

                    AccessibilityNodeInfo profileRoot = getTargetPackageRootWindow(igPkgs);
                    if (profileRoot != null) {
                        try {
                            AccessibilityNodeInfo avatar = findNodeByViewIdSuffix(
                                profileRoot,
                                ":id/row_profile_header_imageview"
                            );
                            if (avatar == null) {
                                avatar = findNodeByViewIdSuffix(profileRoot, ":id/profile_header_avatar");
                            }
                            if (avatar != null) {
                                Rect r = new Rect();
                                avatar.getBoundsInScreen(r);
                                boolean clicked = performClickOnNodeOrParent(avatar);
                                safeRecycleIfNotRoot(avatar, profileRoot);
                                if (clicked || (!r.isEmpty() && dispatchBlockingTap(r.centerX(), r.centerY(), 65L))) {
                                    sleepQuietly(480L);
                                    return new ActionOutcome(
                                        true,
                                        "Opened @" + handle + "'s Instagram story.",
                                        "viewer_open",
                                        handle,
                                        "profile_avatar_story",
                                        null
                                    );
                                }
                            }
                        } finally {
                            safeRecycle(profileRoot);
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            return new ActionOutcome(
                false,
                "Opened Instagram Home stories tray, but could not find an active story from " + targetUser + " in the accessibility tree.",
                "needs_visual_check",
                targetUser,
                lastDiagLabels,
                null
            );
        }

        return new ActionOutcome(
            false,
            "Opened Instagram Home feed, but could not locate a friend's story in the accessibility tree.",
            "needs_visual_check",
            "",
            lastDiagLabels,
            null
        );
    }

    private AccessibilityNodeInfo findInstagramHomeTabNode(AccessibilityNodeInfo root, int sh) {
        String[] labels = new String[]{"home", "home tab", "होम", "হোম"};
        return findTabNodeRecursive(root, labels, sh, false);
    }

    private void collectInstagramStoryCandidates(
        AccessibilityNodeInfo root,
        int sw,
        int sh,
        List<StoryItemCandidate> out,
        int[] trayMeta
    ) {
        AccessibilityNodeInfo tray = findNodeByViewIdSuffix(root, ":id/reel_tray_recycler_view");
        if (tray == null) {
            tray = findNodeByViewIdSuffix(root, ":id/stories_tray_recycler_view");
        }
        if (tray == null) {
            tray = findTopHorizontalTrayNode(root, sw, sh);
        }
        AccessibilityNodeInfo searchRoot = tray != null ? tray : root;
        if (tray != null) {
            Rect tr = new Rect();
            tray.getBoundsInScreen(tr);
            if (!tr.isEmpty()) {
                trayMeta[0] = 1;
                trayMeta[1] = tr.centerY();
            }
        }
        collectInstagramStoryNodesRecursive(searchRoot, sw, sh, tray != null, out, trayMeta, 0);
        if (tray != null && tray != root) {
            safeRecycle(tray);
        }
        Collections.sort(out, (a, b) -> Integer.compare(a.bounds.centerX(), b.bounds.centerX()));
    }

    @Nullable
    private AccessibilityNodeInfo findTopHorizontalTrayNode(AccessibilityNodeInfo node, int sw, int sh) {
        if (node == null) return null;
        CharSequence cls = node.getClassName();
        String clsStr = cls != null ? cls.toString() : "";
        boolean isScrollTray = clsStr.contains("RecyclerView") || clsStr.contains("HorizontalScrollView");
        if (isScrollTray) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (!r.isEmpty()
                    && r.top >= (int) (sh * 0.05f)
                    && r.bottom <= (int) (sh * 0.40f)
                    && r.width() >= (int) (sw * 0.75f)
                    && r.height() >= (int) (sh * 0.07f)
                    && r.height() <= (int) (sh * 0.30f)) {
                return node;
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findTopHorizontalTrayNode(child, sw, sh);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private void collectInstagramStoryNodesRecursive(
        AccessibilityNodeInfo node,
        int sw,
        int sh,
        boolean insideKnownTray,
        List<StoryItemCandidate> out,
        int[] trayMeta,
        int depth
    ) {
        if (node == null || depth > 28 || out.size() >= 24) return;

        Rect r = new Rect();
        node.getBoundsInScreen(r);
        boolean validBounds = !r.isEmpty() && r.width() > 0 && r.height() > 0 && r.right > 0 && r.bottom > 0 && r.left < sw && r.top < sh;

        if (validBounds && (insideKnownTray || r.top <= sh * 0.44f)) {
            String desc = node.getContentDescription() != null
                ? node.getContentDescription().toString().trim()
                : "";
            String descLower = desc.toLowerCase(Locale.ROOT);
            String resId = node.getViewIdResourceName() != null
                ? node.getViewIdResourceName().toLowerCase(Locale.ROOT)
                : "";

            boolean inTopStoryBand = r.top >= (int) (sh * 0.05f) && r.bottom <= (int) (sh * 0.44f);
            boolean goodAvatarSize = r.width() >= (int) (sw * 0.09f)
                && r.width() <= (int) (sw * 0.42f)
                && r.height() >= (int) (sh * 0.040f)
                && r.height() <= (int) (sh * 0.28f);

            boolean looksLikeStoryItem = inTopStoryBand && goodAvatarSize
                && (descLower.contains("story")
                    || descLower.contains("स्टोरी")
                    || descLower.contains("স্টোরি")
                    || descLower.contains("unseen")
                    || descLower.contains("seen")
                    || resId.contains("outer_container")
                    || resId.contains("avatar_image_view")
                    || resId.contains("reel_ring")
                    || (insideKnownTray && (node.isClickable() || hasClickableAncestorWithin(node, 2))));

            if (looksLikeStoryItem) {
                String label = !desc.isEmpty() ? desc : collectNodeCombinedLabel(node);
                if (!isExcludedInstagramStoryLabel(label)) {
                    if (!hasOverlappingCandidate(out, r)) {
                        String lower = label.toLowerCase(Locale.ROOT);
                        boolean unseen = lower.contains("unseen")
                            || (!lower.contains(", seen") && !lower.endsWith("seen") && !lower.endsWith("seen."));
                        out.add(new StoryItemCandidate(label, new Rect(r), unseen));
                        trayMeta[0] = 1;
                        trayMeta[1] = r.centerY();
                        return;
                    }
                }
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectInstagramStoryNodesRecursive(child, sw, sh, insideKnownTray, out, trayMeta, depth + 1);
                safeRecycle(child);
            }
        }
    }

    private boolean isExcludedInstagramStoryLabel(String rawLabel) {
        String lower = rawLabel.toLowerCase(Locale.ROOT).trim();
        if (lower.isEmpty()) return true;
        return lower.contains("your story")
            || lower.contains("add to your story")
            || lower.contains("add to story")
            || lower.contains("your note")
            || lower.contains("आपकी स्टोरी")
            || lower.contains("আপনার স্টোরি")
            || lower.equals("instagram")
            || lower.equals("notifications")
            || lower.equals("activity")
            || lower.equals("messages")
            || lower.equals("direct")
            || lower.equals("direct messages")
            || lower.equals("messenger")
            || lower.equals("camera")
            || lower.equals("create")
            || lower.equals("home")
            || lower.equals("search");
    }

    private String cleanInstagramStoryDisplayName(String raw) {
        if (raw == null) return "";
        String cleaned = raw.trim();
        int apo = cleaned.toLowerCase(Locale.ROOT).indexOf("'s story");
        if (apo > 0) {
            cleaned = cleaned.substring(0, apo).trim();
        }
        int comma = cleaned.indexOf(',');
        if (comma > 0) {
            cleaned = cleaned.substring(0, comma).trim();
        }
        return cleanSnippet(cleaned, 36);
    }

    // =========================================================================
    // Autonomous Facebook Stories & Verified Main-Facebook In-App Chat
    // =========================================================================

    private AccessibilityNodeInfo findFacebookHomeTabNode(AccessibilityNodeInfo root, int sh) {
        String[] labels = new String[]{"home", "news feed", "feed", "home tab", "होम", "হোম"};
        return findTabNodeRecursive(root, labels, sh, true);
    }

    private boolean isInsideFacebookStoryViewer(@Nullable AccessibilityNodeInfo root, int sh) {
        if (root == null) return false;
        AccessibilityNodeInfo homeTab = findFacebookHomeTabNode(root, sh);
        if (homeTab != null) {
            safeRecycleIfNotRoot(homeTab, root);
            // Make sure we're truly on main Facebook feed toolbar (check Notifications/Menu tab too so false match is impossible)
            if (treeRegionContainsKeyword(root, new String[]{"notifications", "menu", "create story", "what's on your mind"}, 0, sh)) {
                return false;
            }
        }
        String[] storyIds = new String[]{
            ":id/story_viewer",
            ":id/stories_viewer",
            ":id/story_progress",
            ":id/story_bucket",
            ":id/story_reply_composer",
            ":id/story_feedback"
        };
        for (String id : storyIds) {
            AccessibilityNodeInfo hit = findNodeByViewIdSuffix(root, id);
            if (hit != null) {
                safeRecycleIfNotRoot(hit, root);
                return true;
            }
        }
        AccessibilityNodeInfo closeBtn = findNodeByExactOrDesc(root, new String[]{
            "close story", "close stories", "mute story", "unmute story", "pause story", "play story"
        });
        if (closeBtn != null) {
            safeRecycleIfNotRoot(closeBtn, root);
            return true;
        }
        AccessibilityNodeInfo replyBox = findNodeByExactOrDesc(root, new String[]{
            "send message", "send a message", "reply to story", "reply"
        });
        if (replyBox != null) {
            Rect rr = new Rect();
            replyBox.getBoundsInScreen(rr);
            safeRecycleIfNotRoot(replyBox, root);
            if (rr.centerY() >= sh * 0.78f && !treeRegionContainsKeyword(root, new String[]{"what's on your mind", "write a comment"}, 0, sh)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Autonomously opens Main Facebook (or Facebook Lite) -> Home feed -> top Stories tray ->
     * skips "Create story" / "Add to story" -> plays requested friend's story or first friend's story (unseen first, then viewed).
     * MUST be called from a background worker thread.
     */
    public ActionOutcome openFacebookStories(@Nullable String targetUser) {
        if (!waitForPackageForeground(FACEBOOK_PACKAGES, 4200L)) {
            return new ActionOutcome(false, "Facebook did not open in time. Please try again.", "app_not_foreground", "", "", null);
        }
        String fgPkg = getForegroundPackageName();
        if (isFacebookPackage(fgPkg)) {
            lastStoryAppPackage = fgPkg;
        }
        sleepQuietly(520L);

        int[] size = getRealScreenSize();
        int sw = size[0];
        int sh = size[1];
        String targetQuery = normalizePersonQuery(targetUser);

        // Pre-check screen blocker (App Lock / Login / Modal Popup) and check if already inside Facebook Story Viewer
        AccessibilityNodeInfo initialRoot = getTargetPackageRootWindow(FACEBOOK_PACKAGES);
        if (initialRoot != null) {
            boolean alreadyViewing = false;
            ActionOutcome blocker = null;
            try {
                blocker = detectAndHandleStoryScreenBlocker(initialRoot, "Facebook", sh);
                if (blocker == null) {
                    alreadyViewing = isInsideFacebookStoryViewer(initialRoot, sh);
                }
            } finally {
                safeRecycle(initialRoot);
            }
            if (blocker != null) {
                return blocker;
            }
            if (alreadyViewing) {
                if (targetQuery.isEmpty()) {
                    return new ActionOutcome(true, "Facebook story is already playing.", "viewer_open", "", "already_open", null);
                }
                performGlobalAction(GLOBAL_ACTION_BACK);
                sleepQuietly(500L);
            }
        }

        // Step 1: Return to Facebook Home Feed tab (back out of Chats, Notifications, Profile, or Reels up to 4 times)
        boolean navigatedHome = false;
        for (int backAttempt = 0; backAttempt < 4; backAttempt++) {
            AccessibilityNodeInfo root = getTargetPackageRootWindow(FACEBOOK_PACKAGES);
            if (root != null) {
                try {
                    ActionOutcome blocker = detectAndHandleStoryScreenBlocker(root, "Facebook", sh);
                    if (blocker != null) {
                        return blocker;
                    }
                    String curPkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
                    if (isFacebookPackage(curPkg)) {
                        AccessibilityNodeInfo homeTab = findFacebookHomeTabNode(root, sh);
                        if (homeTab != null) {
                            Rect r = new Rect();
                            homeTab.getBoundsInScreen(r);
                            boolean clicked = performClickOnNodeOrParent(homeTab);
                            if (!clicked && !r.isEmpty()) {
                                clicked = dispatchBlockingTap(r.centerX(), r.centerY(), 65L);
                            }
                            safeRecycleIfNotRoot(homeTab, root);
                            if (clicked) {
                                navigatedHome = true;
                                sleepQuietly(580L);
                                break;
                            }
                        }
                    }
                } finally {
                    safeRecycle(root);
                }
            }
            if (backAttempt < 3) {
                performGlobalAction(GLOBAL_ACTION_BACK);
                sleepQuietly(480L);
            }
        }

        // Step 2: Ensure Home feed is scrolled to top so the Stories tray is visible
        int[] trayMeta = new int[]{0, (int) (sh * 0.30f)};
        List<StoryItemCandidate> initialCheck = new ArrayList<>();
        AccessibilityNodeInfo checkRoot = getTargetPackageRootWindow(FACEBOOK_PACKAGES);
        if (checkRoot != null) {
            try {
                collectFacebookStoryCandidates(checkRoot, sw, sh, initialCheck, trayMeta);
            } finally {
                safeRecycle(checkRoot);
            }
        }
        if (initialCheck.isEmpty()) {
            // Scroll News Feed upward semantically first (avoids triggering pull-to-refresh)
            for (int scrollUp = 0; scrollUp < 2; scrollUp++) {
                AccessibilityNodeInfo sRoot = getTargetPackageRootWindow(FACEBOOK_PACKAGES);
                if (sRoot == null) break;
                try {
                    AccessibilityNodeInfo scrollable = findLargestScrollableNode(sRoot);
                    if (scrollable != null) {
                        try {
                            scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
                        } finally {
                            safeRecycleIfNotRoot(scrollable, sRoot);
                        }
                    }
                } finally {
                    safeRecycle(sRoot);
                }
                sleepQuietly(420L);
            }
            List<StoryItemCandidate> afterScroll = new ArrayList<>();
            AccessibilityNodeInfo checkRoot2 = getTargetPackageRootWindow(FACEBOOK_PACKAGES);
            if (checkRoot2 != null) {
                try {
                    collectFacebookStoryCandidates(checkRoot2, sw, sh, afterScroll, trayMeta);
                } finally {
                    safeRecycle(checkRoot2);
                }
            }
            if (afterScroll.isEmpty() && navigatedHome) {
                AccessibilityNodeInfo hRoot = getTargetPackageRootWindow(FACEBOOK_PACKAGES);
                if (hRoot != null) {
                    try {
                        AccessibilityNodeInfo homeTab = findFacebookHomeTabNode(hRoot, sh);
                        if (homeTab != null) {
                            performClickOnNodeOrParent(homeTab);
                            safeRecycleIfNotRoot(homeTab, hRoot);
                        }
                    } finally {
                        safeRecycle(hRoot);
                    }
                }
                sleepQuietly(560L);
            }
        }

        // Step 3: Scan top Stories tray (skipping "Create story" / "Add to story")
        int maxScanRounds = targetQuery.isEmpty() ? 3 : 5;
        String lastDiagLabels = "";
        for (int round = 0; round < maxScanRounds; round++) {
            List<StoryItemCandidate> candidates = new ArrayList<>();
            AccessibilityNodeInfo root = getTargetPackageRootWindow(FACEBOOK_PACKAGES);
            if (root != null) {
                try {
                    collectFacebookStoryCandidates(root, sw, sh, candidates, trayMeta);
                    if (candidates.isEmpty()) {
                        lastDiagLabels = collectVisibleTopLabelsDiagnostic(root, sh);
                    }
                } finally {
                    safeRecycle(root);
                }
            }

            StoryItemCandidate picked = null;
            if (!targetQuery.isEmpty()) {
                for (StoryItemCandidate c : candidates) {
                    if (matchesPersonQuery(c, targetQuery)) {
                        picked = c;
                        break;
                    }
                }
            } else if (!candidates.isEmpty()) {
                for (StoryItemCandidate c : candidates) {
                    if (c.unseen) {
                        picked = c;
                        break;
                    }
                }
                if (picked == null) {
                    picked = candidates.get(0);
                }
            }

            if (picked != null) {
                clickBoundsOrMatchingNode(picked.bounds, picked.label);
                sleepQuietly(560L);
                boolean enteredViewer = false;
                AccessibilityNodeInfo verifyRoot = getTargetPackageRootWindow(FACEBOOK_PACKAGES);
                if (verifyRoot != null) {
                    try {
                        enteredViewer = isInsideFacebookStoryViewer(verifyRoot, sh);
                    } finally {
                        safeRecycle(verifyRoot);
                    }
                }
                if (!enteredViewer) {
                    dispatchBlockingTap(picked.bounds.centerX(), picked.bounds.centerY(), 70L);
                    sleepQuietly(560L);
                    AccessibilityNodeInfo verifyRoot2 = getTargetPackageRootWindow(FACEBOOK_PACKAGES);
                    if (verifyRoot2 != null) {
                        try {
                            enteredViewer = isInsideFacebookStoryViewer(verifyRoot2, sh);
                        } finally {
                            safeRecycle(verifyRoot2);
                        }
                    }
                }
                if (enteredViewer) {
                    String cleanName = cleanFacebookStoryDisplayName(picked.label);
                    return new ActionOutcome(
                        true,
                        cleanName.isEmpty()
                            ? "Opened Facebook story."
                            : "Opened " + cleanName + "'s Facebook story.",
                        "viewer_open",
                        cleanName,
                        picked.unseen ? "unseen_story" : "viewed_story",
                        null
                    );
                }
            }

            if (round < maxScanRounds - 1 && !targetQuery.isEmpty()) {
                float swipeY = trayMeta[1] > 0 ? trayMeta[1] : sh * 0.30f;
                dispatchBlockingSwipe(sw * 0.85f, swipeY, sw * 0.16f, swipeY, 240L);
                sleepQuietly(480L);
            } else if (round < maxScanRounds - 1 && targetQuery.isEmpty()) {
                break;
            }
        }

        // Step 4: Named friend fallback via Facebook In-App Search -> Profile -> "View story"
        if (targetUser != null && !targetQuery.isEmpty()) {
            ActionOutcome searchStoryOutcome = tryOpenNamedFacebookProfileStory(targetUser.trim(), targetQuery, sw, sh);
            if (searchStoryOutcome != null) {
                return searchStoryOutcome;
            }
            return new ActionOutcome(
                false,
                "Opened Facebook Home stories tray, but could not find an active story from " + targetUser.trim() + " in the accessibility tree.",
                "needs_visual_check",
                targetUser.trim(),
                lastDiagLabels,
                null
            );
        }

        return new ActionOutcome(
            false,
            "Opened Facebook Home feed, but no friend's story was detected in the accessibility tree.",
            "needs_visual_check",
            "",
            lastDiagLabels,
            null
        );
    }

    @Nullable
    private ActionOutcome tryOpenNamedFacebookProfileStory(String rawName, String targetQuery, int sw, int sh) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return null;
        boolean searchOpened = false;
        try {
            AccessibilityNodeInfo searchBtn = findNodeByExactOrDesc(root, new String[]{
                "search facebook", "search", "खोजें", "সার্চ"
            });
            if (searchBtn == null) {
                searchBtn = findSearchTriggerNode(root);
            }
            if (searchBtn != null) {
                searchOpened = performClickOnNodeOrParent(searchBtn);
                safeRecycleIfNotRoot(searchBtn, root);
            }
        } finally {
            safeRecycle(root);
        }
        if (!searchOpened) return null;
        sleepQuietly(520L);

        AccessibilityNodeInfo searchRoot = getRootInActiveWindow();
        if (searchRoot == null) return null;
        boolean typedSearch = false;
        try {
            AccessibilityNodeInfo searchInput = findTelegramSearchInput(searchRoot);
            if (searchInput == null) {
                searchInput = findFirstEditableNode(searchRoot);
            }
            if (searchInput != null) {
                typedSearch = setTextOnNodeWithFallback(searchInput, rawName);
                if (typedSearch) {
                    sleepQuietly(180L);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        searchInput.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
                    }
                }
                safeRecycleIfNotRoot(searchInput, searchRoot);
            }
        } finally {
            safeRecycle(searchRoot);
        }
        if (!typedSearch) return null;
        sleepQuietly(1150L);

        // Prefer "People" filter tab if visible
        AccessibilityNodeInfo resRoot = getRootInActiveWindow();
        if (resRoot != null) {
            try {
                AccessibilityNodeInfo peopleTab = findNodeByExactOrDesc(resRoot, new String[]{"people", "लोग", "ব্যক্তি"});
                if (peopleTab != null) {
                    performClickOnNodeOrParent(peopleTab);
                    safeRecycleIfNotRoot(peopleTab, resRoot);
                    sleepQuietly(850L);
                }
            } finally {
                safeRecycle(resRoot);
            }
        }

        List<String> cands = buildJavaTelegramCandidates(rawName, null);
        List<TelegramRowCandidate> hits = extractScreenFacebookChatCandidates(targetQuery, cands, 0, sw, sh, false);
        if (hits.isEmpty()) {
            performGlobalAction(GLOBAL_ACTION_BACK);
            return null;
        }
        List<TelegramRowCandidate> ranked = dedupeAndRankCandidates(hits, false);
        if (hasAmbiguousTopTie(ranked)) {
            performGlobalAction(GLOBAL_ACTION_BACK);
            return new ActionOutcome(
                false,
                "Multiple Facebook profiles match \"" + rawName + "\". Tell me the exact full name to open their story."
            );
        }

        TelegramRowCandidate profileHit = ranked.get(0);
        if (!dispatchBlockingTap(profileHit.bounds.centerX(), profileHit.bounds.centerY(), 60L)) {
            return null;
        }
        sleepQuietly(1200L);

        AccessibilityNodeInfo profRoot = getRootInActiveWindow();
        if (profRoot == null) return null;
        try {
            AccessibilityNodeInfo viewStoryBtn = findNodeByExactOrDesc(profRoot, new String[]{
                "view story", "see story", "watch story", "स्टोरी देखें", "স্টোরি দেখুন"
            });
            if (viewStoryBtn != null) {
                boolean opened = performClickOnNodeOrParent(viewStoryBtn);
                safeRecycleIfNotRoot(viewStoryBtn, profRoot);
                if (opened) {
                    sleepQuietly(520L);
                    return new ActionOutcome(true, "Opened " + profileHit.displayTitle + "'s Facebook story.");
                }
            }
            // Also check profile picture if contentDescription mentions story ("has a story" / "view story")
            AccessibilityNodeInfo picWithStory = findFacebookProfileStoryAvatar(profRoot, sw, sh);
            if (picWithStory != null) {
                boolean opened = performClickOnNodeOrParent(picWithStory);
                safeRecycleIfNotRoot(picWithStory, profRoot);
                if (opened) {
                    sleepQuietly(520L);
                    return new ActionOutcome(true, "Opened " + profileHit.displayTitle + "'s Facebook story.");
                }
            }
        } finally {
            safeRecycle(profRoot);
        }
        return null;
    }

    @Nullable
    private AccessibilityNodeInfo findFacebookProfileStoryAvatar(AccessibilityNodeInfo node, int sw, int sh) {
        if (node == null) return null;
        if (node.isVisibleToUser()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.top >= (int) (sh * 0.08f) && r.bottom <= (int) (sh * 0.52f)) {
                String desc = node.getContentDescription() != null
                    ? node.getContentDescription().toString().toLowerCase(Locale.ROOT)
                    : "";
                if (desc.contains("view story") || desc.contains("has a story") || desc.contains("unseen story")) {
                    return node;
                }
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo m = findFacebookProfileStoryAvatar(child, sw, sh);
                if (m != null) {
                    if (m != child) safeRecycle(child);
                    return m;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private void collectFacebookStoryCandidates(
        AccessibilityNodeInfo root,
        int sw,
        int sh,
        List<StoryItemCandidate> out,
        int[] trayMeta
    ) {
        AccessibilityNodeInfo tray = findTopFacebookStoryTrayContainer(root, sw, sh);
        AccessibilityNodeInfo searchRoot = tray != null ? tray : root;
        if (tray != null) {
            Rect tr = new Rect();
            tray.getBoundsInScreen(tr);
            if (!tr.isEmpty()) {
                trayMeta[0] = 1;
                trayMeta[1] = tr.centerY();
            }
        }
        collectFacebookStoryNodesRecursive(searchRoot, sw, sh, tray != null, out, trayMeta, 0);
        if (tray != null && tray != root) {
            safeRecycle(tray);
        }
        Collections.sort(out, (a, b) -> Integer.compare(a.bounds.centerX(), b.bounds.centerX()));
    }

    @Nullable
    private AccessibilityNodeInfo findTopFacebookStoryTrayContainer(AccessibilityNodeInfo node, int sw, int sh) {
        if (node == null) return null;
        CharSequence cls = node.getClassName();
        String clsStr = cls != null ? cls.toString() : "";
        boolean isScrollTray = clsStr.contains("RecyclerView") || clsStr.contains("HorizontalScrollView");
        if (isScrollTray) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (!r.isEmpty()
                    && r.top >= (int) (sh * 0.08f)
                    && r.bottom <= (int) (sh * 0.64f)
                    && r.width() >= (int) (sw * 0.75f)
                    && r.height() >= (int) (sh * 0.09f)
                    && r.height() <= (int) (sh * 0.40f)) {
                return node;
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findTopFacebookStoryTrayContainer(child, sw, sh);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private void collectFacebookStoryNodesRecursive(
        AccessibilityNodeInfo node,
        int sw,
        int sh,
        boolean insideKnownTray,
        List<StoryItemCandidate> out,
        int[] trayMeta,
        int depth
    ) {
        if (node == null || depth > 28 || out.size() >= 24) return;

        Rect r = new Rect();
        node.getBoundsInScreen(r);
        boolean validBounds = !r.isEmpty() && r.width() > 0 && r.height() > 0 && r.right > 0 && r.bottom > 0 && r.left < sw && r.top < sh;

        if (validBounds && (insideKnownTray || r.top <= sh * 0.58f)) {
            String desc = node.getContentDescription() != null
                ? node.getContentDescription().toString().trim()
                : "";
            String descLower = desc.toLowerCase(Locale.ROOT);
            String resId = node.getViewIdResourceName() != null
                ? node.getViewIdResourceName().toLowerCase(Locale.ROOT)
                : "";

            boolean inStoryBand = r.top >= (int) (sh * 0.08f) && r.bottom <= (int) (sh * 0.62f);
            boolean goodCardSize = r.width() >= (int) (sw * 0.12f)
                && r.width() <= (int) (sw * 0.46f)
                && r.height() >= (int) (sh * 0.08f)
                && r.height() <= (int) (sh * 0.38f);

            boolean looksLikeStoryCard = inStoryBand && goodCardSize
                && (descLower.contains("story")
                    || descLower.contains("unseen")
                    || descLower.contains("unread")
                    || descLower.contains("स्टोरी")
                    || descLower.contains("স্টোরি")
                    || resId.contains("story")
                    || (insideKnownTray && (node.isClickable() || hasClickableAncestorWithin(node, 2))));

            if (looksLikeStoryCard) {
                String label = !desc.isEmpty() ? desc : collectNodeCombinedLabel(node);
                if (!isExcludedFacebookStoryLabel(label)) {
                    if (!hasOverlappingCandidate(out, r)) {
                        String lower = label.toLowerCase(Locale.ROOT);
                        boolean unseen = lower.contains("unseen")
                            || lower.contains("unread")
                            || lower.contains("new story")
                            || (!lower.contains("viewed") && !lower.contains("seen all"));
                        out.add(new StoryItemCandidate(label, new Rect(r), unseen));
                        trayMeta[0] = 1;
                        trayMeta[1] = r.centerY();
                        return;
                    }
                }
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectFacebookStoryNodesRecursive(child, sw, sh, insideKnownTray, out, trayMeta, depth + 1);
                safeRecycle(child);
            }
        }
    }

    private boolean isExcludedFacebookStoryLabel(String rawLabel) {
        String lower = rawLabel.toLowerCase(Locale.ROOT).trim();
        if (lower.isEmpty()) return true;
        return lower.contains("create story")
            || lower.contains("create a story")
            || lower.contains("add to story")
            || lower.contains("add story")
            || lower.contains("your story")
            || lower.contains("स्टोरी बनाएं")
            || lower.contains("স্টোরি তৈরি করুন")
            || lower.equals("stories")
            || lower.equals("reels")
            || lower.equals("music")
            || lower.equals("selfie")
            || lower.equals("boomerang")
            || lower.equals("text")
            || lower.equals("home")
            || lower.equals("friends")
            || lower.equals("video")
            || lower.equals("watch")
            || lower.equals("marketplace")
            || lower.equals("groups")
            || lower.equals("notifications")
            || lower.equals("menu")
            || lower.equals("search")
            || lower.equals("photo")
            || lower.equals("live")
            || lower.contains("what's on your mind");
    }

    private String cleanFacebookStoryDisplayName(String raw) {
        if (raw == null) return "";
        String cleaned = raw.trim();
        int apo = cleaned.toLowerCase(Locale.ROOT).indexOf("'s story");
        if (apo > 0) {
            cleaned = cleaned.substring(0, apo).trim();
        }
        int comma = cleaned.indexOf(',');
        if (comma > 0) {
            cleaned = cleaned.substring(0, comma).trim();
        }
        cleaned = cleaned.replaceAll("(?i)\\s+(?:unseen|unread|seen|viewed|new story).*$", "").trim();
        return cleanSnippet(cleaned, 36);
    }

    // -------------------------------------------------------------------------
    // Verified Main-Facebook In-App Chat Messaging & Replying (Strictly NO Messenger App)
    // -------------------------------------------------------------------------

    private boolean isFacebookSearchField(@Nullable AccessibilityNodeInfo node) {
        if (node == null) return false;
        String shortId = extractShortId(node.getViewIdResourceName()).toLowerCase(Locale.ROOT);
        if (shortId.contains("search")) return true;
        String hint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.getHintText() != null
            ? node.getHintText().toString().toLowerCase(Locale.ROOT)
            : "";
        String desc = node.getContentDescription() != null
            ? node.getContentDescription().toString().toLowerCase(Locale.ROOT)
            : "";
        String txt = node.getText() != null
            ? node.getText().toString().toLowerCase(Locale.ROOT)
            : "";
        String combined = hint + " " + desc + " " + txt;
        return combined.contains("search")
            || combined.contains("what's on your mind")
            || combined.contains("write a comment")
            || combined.contains("comment as")
            || combined.contains("add a comment")
            || combined.contains("create post");
    }

    private boolean isFacebookChatComposer(@Nullable AccessibilityNodeInfo node, String pkg) {
        if (node == null || !isFacebookPackage(pkg) || !node.isEditable()) return false;
        if (isFacebookSearchField(node)) return false;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        int[] sz = getRealScreenSize();
        return r.top >= (int) (sz[1] * 0.40f) && r.width() > 40 && r.height() > 16;
    }

    @Nullable
    private AccessibilityNodeInfo findFacebookComposerEntry(AccessibilityNodeInfo root, String pkg) {
        if (root == null || !isFacebookPackage(pkg)) return null;
        AccessibilityNodeInfo rootCheck = root;
        int[] sz = getRealScreenSize();
        int sh = sz[1];
        // Never mistake a public Feed comment box or "What's on your mind?" feed box for a private chat composer
        if (treeRegionContainsKeyword(rootCheck, new String[]{"what's on your mind", "write a comment", "most relevant", "all comments"}, 0, sh)) {
            return null;
        }
        return findFacebookComposerRecursive(rootCheck, (int) (sh * 0.42f));
    }

    @Nullable
    private AccessibilityNodeInfo findFacebookComposerRecursive(AccessibilityNodeInfo node, int minComposerY) {
        if (node == null) return null;
        AccessibilityNodeInfo bestMatch = null;
        int bestTop = -1;
        if (node.isVisibleToUser() && node.isEditable() && node.isEnabled() && !isFacebookSearchField(node)) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.top >= minComposerY && r.width() > 40 && r.height() > 16) {
                bestMatch = node;
                bestTop = r.top;
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo sub = findFacebookComposerRecursive(child, minComposerY);
                if (sub != null) {
                    Rect sr = new Rect();
                    sub.getBoundsInScreen(sr);
                    if (bestMatch == null || sr.top > bestTop) {
                        safeRecycleIfNotRoot(bestMatch, node);
                        bestMatch = sub;
                        bestTop = sr.top;
                    } else if (sub != child) {
                        safeRecycle(sub);
                    }
                }
                if (bestMatch != child) {
                    safeRecycle(child);
                }
            }
        }
        return bestMatch;
    }

    private boolean isFacebookNonSendComposerAction(@Nullable AccessibilityNodeInfo node) {
        if (node == null) return false;
        String shortId = extractShortId(node.getViewIdResourceName()).toLowerCase(Locale.ROOT);
        if (shortId.contains("like")
                || shortId.contains("thumb")
                || shortId.contains("emoji")
                || shortId.contains("sticker")
                || shortId.contains("gif")
                || shortId.contains("attach")
                || shortId.contains("camera")
                || shortId.contains("photo")
                || shortId.contains("gallery")
                || shortId.contains("mic")
                || shortId.contains("voice")
                || shortId.contains("audio")
                || shortId.contains("plus")
                || shortId.contains("more")
                || shortId.contains("poll")) {
            return true;
        }
        String desc = node.getContentDescription() != null
            ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT)
            : "";
        String txt = node.getText() != null
            ? node.getText().toString().trim().toLowerCase(Locale.ROOT)
            : "";
        String combined = desc + " " + txt;
        return combined.contains("like")
            || combined.contains("thumb")
            || combined.contains("emoji")
            || combined.contains("sticker")
            || combined.contains("gif")
            || combined.contains("camera")
            || combined.contains("photo")
            || combined.contains("gallery")
            || combined.contains("location")
            || combined.contains("more actions")
            || combined.contains("voice")
            || combined.contains("record");
    }

    @Nullable
    private AccessibilityNodeInfo findFacebookSendByLabelOrId(
        AccessibilityNodeInfo node,
        @Nullable Rect entryRect,
        int screenHeight
    ) {
        if (node == null) return null;
        if (node.isVisibleToUser() && node.isEnabled() && !node.isEditable()
                && !isVoiceOrMediaActionNode(node) && !isFacebookNonSendComposerAction(node)) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (isAlignedWithComposer(r, entryRect, screenHeight)) {
                String d = node.getContentDescription() != null
                    ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT)
                    : "";
                String t = node.getText() != null
                    ? node.getText().toString().trim().toLowerCase(Locale.ROOT)
                    : "";
                if ("send".equals(d) || "send".equals(t)
                        || "send message".equals(d) || "send message".equals(t)
                        || "bhejein".equals(d) || "भेजें".equals(d) || "পাঠান".equals(d)
                        || (d.startsWith("send") && !d.contains("voice") && !d.contains("like") && !d.contains("thumb"))) {
                    return node;
                }
                String resId = node.getViewIdResourceName();
                if (resId != null) {
                    String lowerId = resId.toLowerCase(Locale.ROOT);
                    if (lowerId.endsWith(":id/send") || lowerId.endsWith(":id/send_button") || lowerId.endsWith(":id/composer_send_button")) {
                        return node;
                    }
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findFacebookSendByLabelOrId(child, entryRect, screenHeight);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    @Nullable
    private AccessibilityNodeInfo findFacebookRightAlignedSendFallback(
        AccessibilityNodeInfo node,
        Rect entryRect,
        int screenWidth,
        int screenHeight
    ) {
        if (node == null) return null;
        if (node.isVisibleToUser() && node.isEnabled() && !node.isEditable() && node.isClickable()
                && !isVoiceOrMediaActionNode(node) && !isFacebookNonSendComposerAction(node)) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            int maxHeight = Math.max(entryRect.height() * 2 + 24, (int) (screenHeight * 0.12f));
            if (isAlignedWithComposer(r, entryRect, screenHeight)
                    && r.left >= entryRect.right - 28
                    && r.right >= (int) (screenWidth * 0.78f)
                    && r.width() <= (int) (screenWidth * 0.24f)
                    && r.height() <= maxHeight) {
                return node;
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findFacebookRightAlignedSendFallback(child, entryRect, screenWidth, screenHeight);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private boolean clickFacebookSendButtonVerified(
        AccessibilityNodeInfo root,
        String pkg,
        @Nullable AccessibilityNodeInfo preFoundEntry
    ) {
        AccessibilityNodeInfo entryBox = preFoundEntry;
        boolean ownsEntry = false;
        if (entryBox == null) {
            entryBox = findFacebookComposerEntry(root, pkg);
            ownsEntry = (entryBox != null);
        }
        if (entryBox == null) {
            return false;
        }
        try {
            // HARD INVARIANT: Never click Send when composer is empty (prevents accidental Like/Thumbs-up/Voice)
            if (isEditableNodeEffectivelyEmpty(entryBox)) {
                return false;
            }
            Rect entryRect = new Rect();
            entryBox.getBoundsInScreen(entryRect);
            int[] size = getRealScreenSize();
            int sw = size[0];
            int sh = size[1];

            AccessibilityNodeInfo sendBtn = findFacebookSendByLabelOrId(root, entryRect, sh);
            if (sendBtn != null) {
                try {
                    Rect r = new Rect();
                    sendBtn.getBoundsInScreen(r);
                    if (!isVoiceOrMediaActionNode(sendBtn) && !isFacebookNonSendComposerAction(sendBtn)) {
                        if (sendBtn.isClickable() && sendBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            return true;
                        }
                        if (performClickOnNodeOrParent(sendBtn)) {
                            return true;
                        }
                        if (r.width() > 10 && r.height() > 10) {
                            return dispatchBlockingTap(r.centerX(), r.centerY(), 55L);
                        }
                    }
                } finally {
                    safeRecycleIfNotRoot(sendBtn, root);
                }
            }

            AccessibilityNodeInfo rightBtn = findFacebookRightAlignedSendFallback(root, entryRect, sw, sh);
            if (rightBtn != null) {
                try {
                    Rect r = new Rect();
                    rightBtn.getBoundsInScreen(r);
                    if (rightBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true;
                    }
                    if (performClickOnNodeOrParent(rightBtn)) {
                        return true;
                    }
                    if (r.width() > 10 && r.height() > 10) {
                        return dispatchBlockingTap(r.centerX(), r.centerY(), 55L);
                    }
                } finally {
                    safeRecycleIfNotRoot(rightBtn, root);
                }
            }
            return false;
        } finally {
            if (ownsEntry) {
                safeRecycleIfNotRoot(entryBox, root);
            }
        }
    }

    @Nullable
    private String findMatchingFacebookHeaderTitle(
        AccessibilityNodeInfo root,
        String needleRaw,
        @Nullable List<String> candidates
    ) {
        String needle = needleRaw != null ? needleRaw.toLowerCase(Locale.ROOT).replaceAll("^@+", "").trim() : "";
        if (root == null || needle.isEmpty()) return null;
        int[] size = getRealScreenSize();
        int maxHeaderY = (int) (size[1] * 0.22f);
        return findMatchingFacebookHeaderTitleRecursive(root, needle, candidates, 0, maxHeaderY);
    }

    @Nullable
    private String findMatchingFacebookHeaderTitleRecursive(
        AccessibilityNodeInfo node,
        String needle,
        @Nullable List<String> candidates,
        int minTop,
        int maxBottom
    ) {
        if (node == null) return null;
        if (node.isVisibleToUser() && !node.isEditable()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.top >= minTop && r.bottom <= maxBottom) {
                String txt = node.getText() != null ? node.getText().toString().trim() : "";
                String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
                String tLower = txt.toLowerCase(Locale.ROOT);
                String dLower = desc.toLowerCase(Locale.ROOT);
                if (!txt.isEmpty() && !isFacebookNonPersonTitle(tLower) && scoreTelegramContactMatch(txt, needle, candidates) >= 86) {
                    return extractPrimaryTelegramRowTitle(txt);
                }
                if (!desc.isEmpty() && !isFacebookNonPersonTitle(dLower) && scoreTelegramContactMatch(desc, needle, candidates) >= 86) {
                    return extractPrimaryTelegramRowTitle(desc);
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                String found = findMatchingFacebookHeaderTitleRecursive(child, needle, candidates, minTop, maxBottom);
                safeRecycle(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean isFacebookNonPersonTitle(@Nullable String lower) {
        if (lower == null || lower.isEmpty()) return true;
        return lower.equals("chats")
            || lower.equals("messages")
            || lower.equals("messaging")
            || lower.equals("messenger")
            || lower.equals("facebook")
            || lower.equals("facebook lite")
            || lower.equals("active now")
            || lower.equals("people")
            || lower.equals("requests")
            || lower.equals("message requests")
            || lower.equals("marketplace")
            || lower.equals("communities")
            || lower.equals("notifications")
            || lower.equals("menu")
            || lower.equals("home")
            || lower.equals("search")
            || lower.equals("new message")
            || lower.equals("see all")
            || lower.equals("recent")
            || lower.equals("more")
            || lower.startsWith("search for ");
    }

    public ActionOutcome sendFacebookInOpenChat(String message) {
        if (message == null || message.trim().isEmpty()) {
            return new ActionOutcome(false, "Please provide the reply text for Facebook.");
        }
        String cleanMsg = message.trim();
        for (int attempt = 0; attempt < 3; attempt++) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                sleepQuietly(220L);
                continue;
            }
            try {
                String pkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
                if (!isFacebookPackage(pkg)) {
                    return new ActionOutcome(false, "Facebook in-app chat is not currently active on screen.");
                }
                AccessibilityNodeInfo entry = findFacebookComposerEntry(root, pkg);
                if (entry == null) {
                    sleepQuietly(260L);
                    continue;
                }
                boolean typedOk;
                try {
                    typedOk = setTextOnNodeWithFallback(entry, cleanMsg);
                } finally {
                    safeRecycleIfNotRoot(entry, root);
                }
                if (!typedOk) {
                    sleepQuietly(220L);
                    continue;
                }

                sleepQuietly(320L);
                for (int sendTry = 0; sendTry < 3; sendTry++) {
                    AccessibilityNodeInfo freshRoot = getRootInActiveWindow();
                    if (freshRoot != null) {
                        try {
                            String freshPkg = freshRoot.getPackageName() != null ? freshRoot.getPackageName().toString() : pkg;
                            if (isFacebookPackage(freshPkg)) {
                                AccessibilityNodeInfo freshEntry = findFacebookComposerEntry(freshRoot, freshPkg);
                                if (freshEntry != null) {
                                    try {
                                        if (isEditableNodeEffectivelyEmpty(freshEntry)) {
                                            pasteTextIntoNode(freshEntry, cleanMsg);
                                            sleepQuietly(240L);
                                        } else if (clickFacebookSendButtonVerified(freshRoot, freshPkg, freshEntry)) {
                                            sleepQuietly(260L);
                                            boolean verifiedCleared = false;
                                            AccessibilityNodeInfo postRoot = getRootInActiveWindow();
                                            if (postRoot != null) {
                                                try {
                                                    String postPkg = postRoot.getPackageName() != null ? postRoot.getPackageName().toString() : freshPkg;
                                                    AccessibilityNodeInfo postEntry = findFacebookComposerEntry(postRoot, postPkg);
                                                    if (postEntry != null) {
                                                        try {
                                                            verifiedCleared = isEditableNodeEffectivelyEmpty(postEntry);
                                                        } finally {
                                                            safeRecycleIfNotRoot(postEntry, postRoot);
                                                        }
                                                    } else {
                                                        verifiedCleared = true;
                                                    }
                                                } finally {
                                                    safeRecycle(postRoot);
                                                }
                                            }
                                            if (verifiedCleared) {
                                                return new ActionOutcome(true, "Sent Facebook reply: \"" + cleanMsg + "\"");
                                            }
                                        }
                                    } finally {
                                        safeRecycleIfNotRoot(freshEntry, freshRoot);
                                    }
                                }
                            }
                        } finally {
                            safeRecycle(freshRoot);
                        }
                    }
                    sleepQuietly(240L);
                }
            } finally {
                safeRecycle(root);
            }
        }
        return new ActionOutcome(false, "Could not locate or confirm the Send button inside Facebook in-app chat.");
    }

    public ActionOutcome replyToFacebookNotification(@Nullable String senderFilter, String message) {
        if (message == null || message.trim().isEmpty()) {
            return new ActionOutcome(false, "Please provide the reply text for the Facebook notification.");
        }
        String cleanMsg = message.trim();
        String senderLower = senderFilter != null ? senderFilter.trim().replaceAll("^@+", "").toLowerCase(Locale.ROOT) : "";

        if (!performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)) {
            return new ActionOutcome(false, "Could not open the Android Notification Shade.");
        }
        sleepQuietly(760L);

        int[] size = getRealScreenSize();
        int sw = size[0];
        int sh = size[1];

        for (int pass = 0; pass < 2; pass++) {
            List<AccessibilityNodeInfo> roots = collectInteractiveRoots();
            AccessibilityNodeInfo bestCard = null;
            try {
                for (AccessibilityNodeInfo r : roots) {
                    if (r == null) continue;
                    String pkg = r.getPackageName() != null ? r.getPackageName().toString().toLowerCase(Locale.ROOT) : "";
                    if (!pkg.isEmpty() && !pkg.contains("systemui") && !pkg.contains("notification") && !pkg.contains("android")) {
                        continue;
                    }
                    AccessibilityNodeInfo found = findFacebookNotificationCard(r, senderLower, sw, sh);
                    if (found != null) {
                        bestCard = found;
                        break;
                    }
                }
                if (bestCard == null) break;

                AccessibilityNodeInfo replyBtn = findNotificationActionButton(bestCard, new String[]{
                    "reply", "उत्तर दें", "উত্তর দিন"
                });
                if (replyBtn != null) {
                    boolean clickedReply = performClickOnNodeOrParent(replyBtn);
                    safeRecycleIfNotRoot(replyBtn, bestCard);
                    if (clickedReply) {
                        safeRecycle(bestCard);
                        bestCard = null;
                        recycleNodeList(roots, null, null);
                        roots.clear();
                        sleepQuietly(480L);

                        List<AccessibilityNodeInfo> replyRoots = collectInteractiveRoots();
                        try {
                            AccessibilityNodeInfo remoteInput = findNotificationRemoteInputField(replyRoots);
                            if (remoteInput != null) {
                                Rect riRect = new Rect();
                                remoteInput.getBoundsInScreen(riRect);
                                boolean typed = setTextOnNodeWithFallback(remoteInput, cleanMsg);
                                safeRecycle(remoteInput);
                                if (typed) {
                                    sleepQuietly(260L);
                                    List<AccessibilityNodeInfo> sendRoots = collectInteractiveRoots();
                                    try {
                                        AccessibilityNodeInfo sendBtn = findNotificationReplySendButton(sendRoots, riRect, sw, sh);
                                        if (sendBtn != null) {
                                            Rect sbRect = new Rect();
                                            sendBtn.getBoundsInScreen(sbRect);
                                            boolean sent = performClickOnNodeOrParent(sendBtn)
                                                || (sbRect.width() > 8 && dispatchBlockingTap(sbRect.centerX(), sbRect.centerY(), 55L));
                                            safeRecycle(sendBtn);
                                            if (sent) {
                                                sleepQuietly(260L);
                                                performGlobalAction(GLOBAL_ACTION_BACK);
                                                String targetNote = !senderLower.isEmpty() ? " to " + senderFilter.trim() : "";
                                                return new ActionOutcome(true, "Replied on Facebook notification" + targetNote + ": \"" + cleanMsg + "\"");
                                            }
                                        }
                                    } finally {
                                        recycleNodeList(sendRoots, null, null);
                                    }
                                }
                            }
                        } finally {
                            recycleNodeList(replyRoots, null, null);
                        }
                    }
                }

                if (pass == 0) {
                    AccessibilityNodeInfo expandBtn = findNotificationExpandButton(bestCard);
                    if (expandBtn != null) {
                        boolean expanded = performClickOnNodeOrParent(expandBtn);
                        safeRecycle(expandBtn);
                        if (expanded) {
                            sleepQuietly(420L);
                            continue;
                        }
                    }
                }
                break;
            } finally {
                if (bestCard != null && !roots.contains(bestCard)) {
                    safeRecycle(bestCard);
                }
                recycleNodeList(roots, null, null);
            }
        }

        performGlobalAction(GLOBAL_ACTION_BACK);
        return new ActionOutcome(
            false,
            !senderLower.isEmpty()
                ? "No active inline Facebook notification from \"" + senderFilter.trim() + "\" found."
                : "No active inline Facebook notification found."
        );
    }

    @Nullable
    private AccessibilityNodeInfo findFacebookNotificationCard(
        AccessibilityNodeInfo node,
        String senderLower,
        int sw,
        int sh
    ) {
        if (node == null) return null;
        if (node.isVisibleToUser()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.width() >= (int) (sw * 0.55f) && r.height() >= 68 && r.height() <= (int) (sh * 0.65f)) {
                boolean hasFbMarker = treeRegionContainsKeyword(node, new String[]{"facebook"}, r.top, r.bottom);
                if (hasFbMarker && (senderLower.isEmpty() || treeContainsAnyKeyword(node, new String[]{senderLower}))) {
                    if (findNotificationActionButton(node, new String[]{"reply", "उत्तर दें", "উত্তর দিন"}) != null) {
                        return node;
                    }
                }
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo m = findFacebookNotificationCard(child, senderLower, sw, sh);
                if (m != null) {
                    if (m != child) safeRecycle(child);
                    return m;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    @Nullable
    private AccessibilityNodeInfo findFacebookChatsTriggerNode(AccessibilityNodeInfo root, int sw, int sh) {
        AccessibilityNodeInfo named = findNodeByExactOrDesc(root, new String[]{
            "messaging", "messages", "chats", "messenger", "चैट", "মেসেজ"
        });
        if (named != null) {
            Rect nr = new Rect();
            named.getBoundsInScreen(nr);
            if (nr.top <= (int) (sh * 0.24f) && nr.left >= (int) (sw * 0.36f)) {
                return named;
            }
            safeRecycleIfNotRoot(named, root);
        }
        return null;
    }

    private boolean isFacebookChatsScreen(@Nullable AccessibilityNodeInfo root, int sw, int sh) {
        if (root == null) return false;
        int topMax = (int) (sh * 0.22f);
        boolean hasChatsTitle = treeRegionContainsKeyword(root, new String[]{"chats", "messages", "new message"}, 0, topMax);
        boolean hasFeedComposer = treeRegionContainsKeyword(root, new String[]{"what's on your mind", "create story"}, 0, (int) (sh * 0.60f));
        return hasChatsTitle && !hasFeedComposer;
    }

    private boolean openFacebookInAppChatsList(int sw, int sh) {
        for (int step = 0; step < 3; step++) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                sleepQuietly(260L);
                continue;
            }
            boolean triggered = false;
            try {
                String pkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
                if (!isFacebookPackage(pkg)) return false;
                if (isFacebookChatsScreen(root, sw, sh)) return true;

                AccessibilityNodeInfo chatsBtn = findFacebookChatsTriggerNode(root, sw, sh);
                if (chatsBtn != null) {
                    Rect r = new Rect();
                    chatsBtn.getBoundsInScreen(r);
                    triggered = performClickOnNodeOrParent(chatsBtn)
                        || (!r.isEmpty() && dispatchBlockingTap(r.centerX(), r.centerY(), 60L));
                    safeRecycleIfNotRoot(chatsBtn, root);
                }
            } finally {
                safeRecycle(root);
            }
            if (triggered) {
                sleepQuietly(850L);
                String nowPkg = getForegroundPackageName();
                if (!isFacebookPackage(nowPkg)) {
                    // Guardrail: If Facebook tried to bounce into standalone Messenger app (com.facebook.orca), abort & back right into main Facebook app
                    performGlobalAction(GLOBAL_ACTION_BACK);
                    sleepQuietly(620L);
                    return false;
                }
                AccessibilityNodeInfo postRoot = getRootInActiveWindow();
                if (postRoot != null) {
                    try {
                        if (isFacebookChatsScreen(postRoot, sw, sh)) return true;
                    } finally {
                        safeRecycle(postRoot);
                    }
                }
                return true;
            }
            if (step < 2) {
                performGlobalAction(GLOBAL_ACTION_BACK);
                sleepQuietly(460L);
            }
        }
        return false;
    }

    private List<TelegramRowCandidate> extractScreenFacebookChatCandidates(
        String needleLower,
        List<String> candidates,
        int scrollPass,
        int sw,
        int sh,
        boolean searchMode
    ) {
        List<TelegramRowCandidate> out = new ArrayList<>();
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return out;
        try {
            int minTop = (int) (sh * 0.14f);
            int maxBottom = (int) (sh * 0.90f);
            collectFacebookChatViewportRows(root, needleLower, candidates, sw, sh, minTop, maxBottom, searchMode, scrollPass, out, 0);
        } finally {
            safeRecycle(root);
        }
        return out;
    }

    private void collectFacebookChatViewportRows(
        AccessibilityNodeInfo node,
        String needleLower,
        List<String> candidates,
        int sw,
        int sh,
        int minTop,
        int maxBottom,
        boolean searchMode,
        int scrollPass,
        List<TelegramRowCandidate> scoredOut,
        int depth
    ) {
        if (node == null || depth > 22) return;
        if (depth > 0 && node.isVisibleToUser() && !node.isEditable()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.top >= minTop && r.bottom <= maxBottom
                    && r.height() >= 44 && r.height() <= (int) (sh * 0.24f)
                    && r.width() >= (int) (sw * 0.40f)) {
                String txt = node.getText() != null ? node.getText().toString().trim() : "";
                String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
                String combined = !desc.isEmpty() ? desc : txt;
                if (combined.isEmpty() && node.isClickable() && r.height() >= 60) {
                    String childFirst = extractFirstTelegramRowTextChild(node, 0);
                    if (childFirst != null) combined = childFirst;
                }
                String title = extractPrimaryTelegramRowTitle(combined);
                String lowerTitle = title.toLowerCase(Locale.ROOT).trim();
                if (!lowerTitle.isEmpty() && !isFacebookNonPersonTitle(lowerTitle) && !isTelegramNonPersonRow(lowerTitle)) {
                    int contactScore = scoreTelegramContactMatch(title, needleLower, candidates);
                    if (contactScore >= 86 && !isTelegramRowAlreadyTracked(scoredOut, lowerTitle, r)) {
                        int effScore = contactScore + (searchMode ? 4 : 0);
                        scoredOut.add(new TelegramRowCandidate(title, combined, contactScore, effScore, scrollPass, r));
                        return;
                    }
                }
                if (node.isClickable() && r.height() >= 64) {
                    return;
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectFacebookChatViewportRows(child, needleLower, candidates, sw, sh, minTop, maxBottom, searchMode, scrollPass, scoredOut, depth + 1);
                safeRecycle(child);
            }
        }
    }

    /**
     * Gate 4/5: Verify open Facebook in-app chat composer + top header match before typing or sending.
     * Enforces strictly main Facebook package (com.facebook.katana / com.facebook.lite).
     */
    private ActionOutcome verifyFacebookHeaderAndSend(
        String cleanRecipient,
        @Nullable String expectedDisplayTitle,
        List<String> candidates,
        String message,
        String matchStage,
        boolean autoSend
    ) {
        List<String> verifyPool = new ArrayList<>(candidates);
        if (expectedDisplayTitle != null && !expectedDisplayTitle.trim().isEmpty()) {
            verifyPool.add(expectedDisplayTitle.trim());
        }
        String verifyNeedle = !cleanRecipient.isEmpty()
            ? cleanRecipient
            : (expectedDisplayTitle != null ? expectedDisplayTitle.trim() : "");

        String verifiedHeader = expectedDisplayTitle != null && !expectedDisplayTitle.isEmpty()
            ? expectedDisplayTitle
            : cleanRecipient;
        boolean sawComposer = false;
        boolean headerMatched = false;

        for (int waitIdx = 0; waitIdx < 6; waitIdx++) {
            String curFg = getForegroundPackageName();
            if (!isFacebookPackage(curFg)) {
                if (curFg.toLowerCase(Locale.ROOT).contains("orca")) {
                    // Guardrail: never send through standalone Messenger app
                    performGlobalAction(GLOBAL_ACTION_BACK);
                    sleepQuietly(520L);
                    return new ActionOutcome(
                        false,
                        "Facebook tried to switch to standalone Messenger, so I stopped safely inside the main Facebook app.",
                        "messenger_redirect_blocked",
                        "",
                        matchStage,
                        null
                    );
                }
                sleepQuietly(280L);
                continue;
            }

            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                sleepQuietly(260L);
                continue;
            }
            try {
                String pkg = root.getPackageName() != null ? root.getPackageName().toString() : curFg;
                AccessibilityNodeInfo entry = findFacebookComposerEntry(root, pkg);
                if (entry == null) {
                    // If tapping search/profile opened Facebook Profile screen, click in-app "Message" button once
                    AccessibilityNodeInfo msgBtn = findNodeByExactOrDesc(root, new String[]{
                        "message", "send message", "संदेश", "মেসেজ"
                    });
                    if (msgBtn != null && !msgBtn.isEditable()) {
                        boolean clicked = performClickOnNodeOrParent(msgBtn);
                        safeRecycleIfNotRoot(msgBtn, root);
                        if (clicked) {
                            sleepQuietly(680L);
                            continue;
                        }
                    } else if (msgBtn != null) {
                        safeRecycleIfNotRoot(msgBtn, root);
                    }
                    sleepQuietly(280L);
                    continue;
                }
                safeRecycleIfNotRoot(entry, root);
                sawComposer = true;

                String foundHeader = findMatchingFacebookHeaderTitle(root, verifyNeedle, verifyPool);
                if (foundHeader != null && !foundHeader.isEmpty()) {
                    verifiedHeader = foundHeader;
                    headerMatched = true;
                    break;
                }
                if (waitIdx >= 2) break;
            } finally {
                safeRecycle(root);
            }
            sleepQuietly(260L);
        }

        if (!sawComposer) {
            return new ActionOutcome(
                false,
                "Could not open Facebook's in-app chat box for \"" + cleanRecipient + "\". Stopped safely without sending.",
                "not_found",
                "",
                matchStage,
                null
            );
        }
        if (!headerMatched) {
            AccessibilityNodeInfo mismatchRoot = getRootInActiveWindow();
            if (mismatchRoot != null) {
                try {
                    navigateTelegramBackOnce(mismatchRoot);
                } finally {
                    safeRecycle(mismatchRoot);
                }
            }
            return new ActionOutcome(
                false,
                "Safety stop: Opened Facebook chat header did not match \"" + cleanRecipient + "\". No message was sent.",
                "header_mismatch",
                "",
                matchStage,
                null
            );
        }

        if (!autoSend) {
            return new ActionOutcome(
                true,
                "Opened verified Facebook chat with " + verifiedHeader + ".",
                "opened",
                verifiedHeader,
                matchStage,
                null
            );
        }

        ActionOutcome sendOutcome = sendFacebookInOpenChat(message);
        if (sendOutcome.success) {
            return new ActionOutcome(
                true,
                "Sent Facebook message to " + verifiedHeader + ".",
                "sent",
                verifiedHeader,
                matchStage,
                null
            );
        }
        return new ActionOutcome(
            false,
            sendOutcome.message,
            "error",
            verifiedHeader,
            matchStage,
            null
        );
    }

    /**
     * Strict 4-Gate Verified Main-Facebook In-App Chat Resolution & Send Pipeline.
     * Strictly stays inside com.facebook.katana / com.facebook.lite (NEVER Messenger app).
     * Stops safely without sending if contact is ambiguous or not found.
     * MUST run off the main thread.
     */
    public ActionOutcome sendFacebookVerified(
        String rawRecipient,
        @Nullable List<String> extraCandidates,
        String message,
        boolean autoSend
    ) {
        String cleanRecipient = rawRecipient != null ? rawRecipient.trim().replaceAll("^@+", "").trim() : "";
        String cleanMessage = message != null ? message.trim() : "";
        if (cleanMessage.isEmpty()) {
            return new ActionOutcome(false, "Please provide the message text to send on Facebook.", "error", "", "", null);
        }
        if (!waitForPackageForeground(FACEBOOK_PACKAGES, 4800L)) {
            return new ActionOutcome(false, "Facebook did not come to foreground in time.", "error", "", "", null);
        }
        sleepQuietly(480L);

        List<String> candidates = buildJavaTelegramCandidates(cleanRecipient, extraCandidates);
        String needleLower = cleanRecipient.toLowerCase(Locale.ROOT);
        int[] screenSize = getRealScreenSize();
        int sw = screenSize[0];
        int sh = screenSize[1];

        // GATE 0: Inspect active screen — reply directly if matching open in-app chat, else clean back
        for (int cleanStep = 0; cleanStep < 4; cleanStep++) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                sleepQuietly(220L);
                continue;
            }
            try {
                String pkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
                if (!isFacebookPackage(pkg)) break;

                AccessibilityNodeInfo composer = findFacebookComposerEntry(root, pkg);
                if (composer != null) {
                    safeRecycleIfNotRoot(composer, root);
                    if (cleanRecipient.isEmpty()) {
                        ActionOutcome sent = sendFacebookInOpenChat(cleanMessage);
                        return new ActionOutcome(
                            sent.success,
                            sent.message,
                            sent.success ? "sent" : "error",
                            "",
                            "active_chat_header",
                            null
                        );
                    }
                    String activeHeader = findMatchingFacebookHeaderTitle(root, cleanRecipient, candidates);
                    if (activeHeader != null) {
                        if (!autoSend) {
                            return new ActionOutcome(true, "Opened Facebook chat with " + activeHeader + ".", "opened", activeHeader, "active_chat_header", null);
                        }
                        ActionOutcome sent = sendFacebookInOpenChat(cleanMessage);
                        return new ActionOutcome(
                            sent.success,
                            sent.success ? ("Sent Facebook message to " + activeHeader + ".") : sent.message,
                            sent.success ? "sent" : "error",
                            activeHeader,
                            "active_chat_header",
                            null
                        );
                    }
                    navigateTelegramBackOnce(root);
                    sleepQuietly(380L);
                    continue;
                }
                break;
            } finally {
                safeRecycle(root);
            }
        }

        if (cleanRecipient.isEmpty()) {
            return new ActionOutcome(
                false,
                "No open Facebook in-app chat detected on screen. Please tell me the contact name to message on Facebook.",
                "not_found",
                "",
                "active_chat_header",
                null
            );
        }

        // GATE 1: Open Main Facebook in-app Chats view & scan/scroll recent chats
        boolean chatsOpened = openFacebookInAppChatsList(sw, sh);
        if (chatsOpened) {
            List<TelegramRowCandidate> recentPool = new ArrayList<>();
            for (int pass = 0; pass < 4; pass++) {
                List<TelegramRowCandidate> pageHits = extractScreenFacebookChatCandidates(needleLower, candidates, pass, sw, sh, false);
                recentPool.addAll(pageHits);
                if (!recentPool.isEmpty()) {
                    List<TelegramRowCandidate> rankedNow = dedupeAndRankCandidates(recentPool, true);
                    if (hasAmbiguousTopTie(rankedNow)) {
                        List<String> ambig = new ArrayList<>();
                        for (int i = 0; i < Math.min(4, rankedNow.size()); i++) ambig.add(rankedNow.get(i).displayTitle);
                        return new ActionOutcome(
                            false,
                            "Multiple matching Facebook contacts found (" + String.join(", ", ambig) + "). Please clarify the exact name before I send.",
                            "ambiguous",
                            "",
                            "facebook_inapp_chats",
                            ambig
                        );
                    }
                    TelegramRowCandidate top = rankedNow.get(0);
                    if (top.score >= 100 && dispatchBlockingTap(top.bounds.centerX(), top.bounds.centerY(), 60L)) {
                        sleepQuietly(580L);
                        return verifyFacebookHeaderAndSend(cleanRecipient, top.displayTitle, candidates, cleanMessage, "facebook_inapp_chats", autoSend);
                    }
                }
                if (pass < 3) {
                    AccessibilityNodeInfo sRoot = getRootInActiveWindow();
                    boolean scrolled = false;
                    if (sRoot != null) {
                        try {
                            scrolled = scrollTelegramListDown(sRoot, sw, sh);
                        } finally {
                            safeRecycle(sRoot);
                        }
                    }
                    if (!scrolled) break;
                    sleepQuietly(380L);
                }
            }

            // Pick best accumulated match if confident and unambiguous
            if (!recentPool.isEmpty()) {
                List<TelegramRowCandidate> rankedRecent = dedupeAndRankCandidates(recentPool, true);
                if (hasAmbiguousTopTie(rankedRecent)) {
                    List<String> ambig = new ArrayList<>();
                    for (int i = 0; i < Math.min(4, rankedRecent.size()); i++) ambig.add(rankedRecent.get(i).displayTitle);
                    return new ActionOutcome(
                        false,
                        "Multiple matching Facebook contacts found (" + String.join(", ", ambig) + "). Please clarify the exact name before I send.",
                        "ambiguous",
                        "",
                        "facebook_inapp_chats",
                        ambig
                    );
                }
            }

            // GATE 2: In-app Chats Search bar inside Facebook Chats screen
            AccessibilityNodeInfo chatSearchRoot = getRootInActiveWindow();
            boolean chatSearchTyped = false;
            if (chatSearchRoot != null) {
                try {
                    AccessibilityNodeInfo searchNode = findFirstEditableNode(chatSearchRoot);
                    if (searchNode == null) {
                        AccessibilityNodeInfo searchTrigger = findSearchTriggerNode(chatSearchRoot);
                        if (searchTrigger != null) {
                            performClickOnNodeOrParent(searchTrigger);
                            safeRecycleIfNotRoot(searchTrigger, chatSearchRoot);
                            sleepQuietly(380L);
                        }
                    } else {
                        safeRecycleIfNotRoot(searchNode, chatSearchRoot);
                    }
                } finally {
                    safeRecycle(chatSearchRoot);
                }
                AccessibilityNodeInfo inputRoot = getRootInActiveWindow();
                if (inputRoot != null) {
                    try {
                        AccessibilityNodeInfo edit = findTelegramSearchInput(inputRoot);
                        if (edit == null) edit = findFirstEditableNode(inputRoot);
                        if (edit != null) {
                            chatSearchTyped = setTextOnNodeWithFallback(edit, cleanRecipient);
                            safeRecycleIfNotRoot(edit, inputRoot);
                        }
                    } finally {
                        safeRecycle(inputRoot);
                    }
                }
            }
            if (chatSearchTyped) {
                sleepQuietly(720L);
                List<TelegramRowCandidate> searchHits = extractScreenFacebookChatCandidates(needleLower, candidates, 0, sw, sh, true);
                if (!searchHits.isEmpty()) {
                    List<TelegramRowCandidate> rankedSearch = dedupeAndRankCandidates(searchHits, false);
                    if (hasAmbiguousTopTie(rankedSearch)) {
                        List<String> ambig = new ArrayList<>();
                        for (int i = 0; i < Math.min(4, rankedSearch.size()); i++) ambig.add(rankedSearch.get(i).displayTitle);
                        return new ActionOutcome(
                            false,
                            "Multiple matching Facebook contacts found (" + String.join(", ", ambig) + "). Please clarify the exact full name before I send.",
                            "ambiguous",
                            "",
                            "facebook_inapp_chat_search",
                            ambig
                        );
                    }
                    TelegramRowCandidate hit = rankedSearch.get(0);
                    if (dispatchBlockingTap(hit.bounds.centerX(), hit.bounds.centerY(), 60L)) {
                        sleepQuietly(580L);
                        return verifyFacebookHeaderAndSend(cleanRecipient, hit.displayTitle, candidates, cleanMessage, "facebook_inapp_chat_search", autoSend);
                    }
                }
            }
        }

        // GATE 3: Fallback — Facebook Main In-App People Search -> Profile -> In-app "Message" button
        for (int b = 0; b < 3; b++) {
            AccessibilityNodeInfo backCheck = getRootInActiveWindow();
            if (backCheck == null) break;
            try {
                AccessibilityNodeInfo homeTab = findFacebookHomeTabNode(backCheck, sh);
                if (homeTab != null) {
                    safeRecycleIfNotRoot(homeTab, backCheck);
                    break;
                }
            } finally {
                safeRecycle(backCheck);
            }
            performGlobalAction(GLOBAL_ACTION_BACK);
            sleepQuietly(420L);
        }

        AccessibilityNodeInfo searchBtnRoot = getRootInActiveWindow();
        boolean fbSearchOpened = false;
        if (searchBtnRoot != null) {
            try {
                AccessibilityNodeInfo searchBtn = findNodeByExactOrDesc(searchBtnRoot, new String[]{"search facebook", "search", "खोजें", "সার্চ"});
                if (searchBtn == null) searchBtn = findSearchTriggerNode(searchBtnRoot);
                if (searchBtn != null) {
                    fbSearchOpened = performClickOnNodeOrParent(searchBtn);
                    safeRecycleIfNotRoot(searchBtn, searchBtnRoot);
                }
            } finally {
                safeRecycle(searchBtnRoot);
            }
        }
        if (fbSearchOpened) {
            sleepQuietly(520L);
            AccessibilityNodeInfo typeRoot = getRootInActiveWindow();
            boolean typedPeople = false;
            if (typeRoot != null) {
                try {
                    AccessibilityNodeInfo searchEdit = findTelegramSearchInput(typeRoot);
                    if (searchEdit == null) searchEdit = findFirstEditableNode(typeRoot);
                    if (searchEdit != null) {
                        typedPeople = setTextOnNodeWithFallback(searchEdit, cleanRecipient);
                        if (typedPeople) {
                            sleepQuietly(180L);
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                searchEdit.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
                            }
                        }
                        safeRecycleIfNotRoot(searchEdit, typeRoot);
                    }
                } finally {
                    safeRecycle(typeRoot);
                }
            }
            if (typedPeople) {
                sleepQuietly(1100L);
                AccessibilityNodeInfo peopleTabRoot = getRootInActiveWindow();
                if (peopleTabRoot != null) {
                    try {
                        AccessibilityNodeInfo peopleTab = findNodeByExactOrDesc(peopleTabRoot, new String[]{"people", "लोग", "ব্যক্তি"});
                        if (peopleTab != null) {
                            performClickOnNodeOrParent(peopleTab);
                            safeRecycleIfNotRoot(peopleTab, peopleTabRoot);
                            sleepQuietly(850L);
                        }
                    } finally {
                        safeRecycle(peopleTabRoot);
                    }
                }
                List<TelegramRowCandidate> peopleHits = extractScreenFacebookChatCandidates(needleLower, candidates, 0, sw, sh, true);
                if (!peopleHits.isEmpty()) {
                    List<TelegramRowCandidate> rankedPeople = dedupeAndRankCandidates(peopleHits, false);
                    if (hasAmbiguousTopTie(rankedPeople)) {
                        List<String> ambig = new ArrayList<>();
                        for (int i = 0; i < Math.min(4, rankedPeople.size()); i++) ambig.add(rankedPeople.get(i).displayTitle);
                        return new ActionOutcome(
                            false,
                            "Multiple matching Facebook people found (" + String.join(", ", ambig) + "). Please specify the exact full name before I send.",
                            "ambiguous",
                            "",
                            "facebook_people_search",
                            ambig
                        );
                    }
                    TelegramRowCandidate profileHit = rankedPeople.get(0);
                    if (dispatchBlockingTap(profileHit.bounds.centerX(), profileHit.bounds.centerY(), 60L)) {
                        sleepQuietly(1050L);
                        return verifyFacebookHeaderAndSend(cleanRecipient, profileHit.displayTitle, candidates, cleanMessage, "facebook_people_search", autoSend);
                    }
                }
            }
            performGlobalAction(GLOBAL_ACTION_BACK);
        }

        return new ActionOutcome(
            false,
            "Could not find a verified Facebook contact for \"" + cleanRecipient + "\" inside the main Facebook app. Stopped safely without sending.",
            "not_found",
            "",
            "not_found",
            null
        );
    }

    public ActionOutcome controlStoryOrStatus(@Nullable String rawAction, int rawCount) {
        return controlStoryOrStatus(rawAction, rawCount, null);
    }

    /**
     * Precision story/status playback controller for WhatsApp Status, Instagram Stories,
     * Facebook Stories, and Snapchat Stories.
     * - Verifies foreground app & whether viewer is open (never blindly taps JARVIS UI)
     * - Auto-opens story/status when user asks "play"/"start" on WhatsApp/Instagram/Facebook feed
     * - next (default "skip"): crisp tap on upper-right quiet edge (91% x, 28% y) avoiding center stickers & top/bottom bars
     * - previous: crisp tap on upper-left quiet edge (9% x, 28% y)
     * - next_person: smooth right-to-left swipe (84% -> 16% at 42% y, 230ms) avoiding system back edge zone
     * - previous_person: smooth left-to-right swipe (16% -> 84% at 42% y, 230ms)
     * - play/resume, pause/hold, like, mute/unmute, close
     * MUST be called from a background worker thread.
     */
    public ActionOutcome controlStoryOrStatus(
        @Nullable String rawAction,
        int rawCount,
        @Nullable String preferredApp
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return new ActionOutcome(false, "Story gesture control requires Android 7.0 or higher.");
        }
        String action = rawAction != null ? rawAction.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_') : "next";
        String appHint = preferredApp != null ? preferredApp.trim().toLowerCase(Locale.ROOT) : "";
        int count = Math.max(1, Math.min(5, rawCount));
        int[] size = getRealScreenSize();
        float sw = size[0];
        float sh = size[1];

        String fgPkg = getForegroundPackageName();
        String fgLower = fgPkg != null ? fgPkg.toLowerCase(Locale.ROOT) : "";

        // If user isn't inside a story-capable app yet, do NOT tap the wrong app / JARVIS screen!
        if (!isStoryCapablePackage(fgLower)) {
            if ("close".equals(action) || "exit".equals(action) || "dismiss".equals(action)) {
                return new ActionOutcome(false, "No Instagram, Facebook Story, or WhatsApp Status is currently open on screen.");
            }
            return new ActionOutcome(
                false,
                "Open WhatsApp Status, Instagram Stories, or Facebook Stories first (or ask me to open them) so JARVIS can control playback cleanly."
            );
        }

        lastStoryAppPackage = fgLower;

        boolean isInstagram = fgLower.equals("com.instagram.android");
        boolean isWhatsApp = isWhatsAppPackage(fgLower);
        boolean isFacebook = isFacebookPackage(fgLower);

        // If user is sitting on Home/Feed/Updates list rather than inside a story viewer:
        AccessibilityNodeInfo checkRoot = getRootInActiveWindow();
        boolean viewerOpen = true;
        if (checkRoot != null) {
            try {
                if (isInstagram) {
                    viewerOpen = isInsideInstagramStoryViewer(checkRoot, (int) sh);
                } else if (isWhatsApp) {
                    viewerOpen = isInsideWhatsAppStatusViewer(checkRoot, (int) sh);
                } else if (isFacebook) {
                    viewerOpen = isInsideFacebookStoryViewer(checkRoot, (int) sh);
                }
            } finally {
                safeRecycle(checkRoot);
            }
        }

        if (!viewerOpen && ("play".equals(action) || "start".equals(action) || "resume".equals(action)
                || "open".equals(action) || "next".equals(action) || "skip".equals(action))) {
            if (isInstagram || "instagram".equals(appHint)) {
                return openInstagramStories(null);
            }
            if (isFacebook || "facebook".equals(appHint)) {
                return openFacebookStories(null);
            }
            if (isWhatsApp || "whatsapp".equals(appHint)) {
                return openWhatsAppStatus(null);
            }
        }

        // Upper-middle quiet zones avoid top header/mute/close bars (~0-15%) AND center stickers/links (~36-68%) AND bottom reply bar (~80-100%)
        float tapY = sh * 0.28f;
        float swipeY = sh * 0.42f;

        if ("close".equals(action) || "exit".equals(action) || "dismiss".equals(action)) {
            boolean ok = dispatchBlockingSwipe(sw * 0.50f, sh * 0.28f, sw * 0.50f, sh * 0.84f, 200L);
            if (!ok) {
                performGlobalAction(GLOBAL_ACTION_BACK);
            }
            return new ActionOutcome(true, "Closed the current story/status viewer.");
        }

        if ("play".equals(action) || "resume".equals(action) || "start".equals(action) || "unpause".equals(action)) {
            if (viewerOpen) {
                String label = isInstagram
                    ? "Instagram story is playing."
                    : (isFacebook ? "Facebook story is playing." : "WhatsApp status is playing.");
                return new ActionOutcome(true, label);
            }
            if (isInstagram) return openInstagramStories(null);
            if (isFacebook) return openFacebookStories(null);
            return openWhatsAppStatus(null);
        }

        if ("pause".equals(action) || "hold".equals(action) || "stop".equals(action)) {
            AccessibilityNodeInfo pauseRoot = getRootInActiveWindow();
            if (pauseRoot != null) {
                try {
                    AccessibilityNodeInfo pauseBtn = findNodeByExactOrDesc(pauseRoot, new String[]{"pause", "pause video", "mute"});
                    if (pauseBtn != null) {
                        boolean clicked = performClickOnNodeOrParent(pauseBtn);
                        safeRecycleIfNotRoot(pauseBtn, pauseRoot);
                        if (clicked) {
                            return new ActionOutcome(true, "Paused story playback.");
                        }
                    }
                } finally {
                    safeRecycle(pauseRoot);
                }
            }
            // Hold briefly on safe center spot to pause while inspecting
            boolean held = dispatchBlockingTap(sw * 0.50f, tapY, 120L);
            return new ActionOutcome(
                held,
                held ? "Interacted with story playback." : "Could not pause the current story."
            );
        }

        if ("like".equals(action) || "heart".equals(action) || "react".equals(action)) {
            AccessibilityNodeInfo likeRoot = getRootInActiveWindow();
            if (likeRoot != null) {
                try {
                    AccessibilityNodeInfo likeBtn = findNodeByExactOrDesc(likeRoot, new String[]{"like", "love", "send heart"});
                    if (likeBtn != null) {
                        boolean clicked = performClickOnNodeOrParent(likeBtn);
                        safeRecycleIfNotRoot(likeBtn, likeRoot);
                        if (clicked) {
                            return new ActionOutcome(true, "Liked the current story.");
                        }
                    }
                } finally {
                    safeRecycle(likeRoot);
                }
            }
            return new ActionOutcome(false, "Could not find a Like button on the current story/status.");
        }

        if ("mute".equals(action) || "unmute".equals(action)) {
            AccessibilityNodeInfo muteRoot = getRootInActiveWindow();
            if (muteRoot != null) {
                try {
                    AccessibilityNodeInfo muteBtn = findNodeByExactOrDesc(muteRoot, new String[]{"mute", "unmute", "audio", "sound on", "sound off"});
                    if (muteBtn != null) {
                        boolean clicked = performClickOnNodeOrParent(muteBtn);
                        safeRecycleIfNotRoot(muteBtn, muteRoot);
                        if (clicked) {
                            return new ActionOutcome(true, "Toggled story/status audio.");
                        }
                    }
                } finally {
                    safeRecycle(muteRoot);
                }
            }
            return new ActionOutcome(false, "Could not find a mute/unmute control on the current story/status.");
        }

        int succeeded = 0;
        String descLabel;

        switch (action) {
            case "previous":
            case "prev":
            case "previous_slide":
            case "prev_story":
            case "prev_status":
                descLabel = "previous slide";
                for (int i = 0; i < count; i++) {
                    if (dispatchBlockingTap(sw * 0.09f, tapY, 65L)) succeeded++;
                    if (i < count - 1) sleepQuietly(360L);
                }
                break;

            case "next_person":
            case "skip_person":
            case "next_user":
            case "next_account":
            case "next_contact":
                descLabel = "next person's story/status";
                for (int i = 0; i < count; i++) {
                    if (dispatchBlockingSwipe(sw * 0.84f, swipeY, sw * 0.16f, swipeY, 230L)) succeeded++;
                    if (i < count - 1) sleepQuietly(420L);
                }
                break;

            case "previous_person":
            case "prev_person":
            case "prev_user":
            case "prev_account":
            case "prev_contact":
                descLabel = "previous person's story/status";
                for (int i = 0; i < count; i++) {
                    if (dispatchBlockingSwipe(sw * 0.16f, swipeY, sw * 0.84f, swipeY, 230L)) succeeded++;
                    if (i < count - 1) sleepQuietly(420L);
                }
                break;

            case "next":
            case "skip":
            case "next_slide":
            case "next_story":
            case "next_status":
            case "skip_story":
            case "skip_status":
            default:
                descLabel = "next slide";
                for (int i = 0; i < count; i++) {
                    if (dispatchBlockingTap(sw * 0.91f, tapY, 65L)) succeeded++;
                    if (i < count - 1) sleepQuietly(360L);
                }
                break;
        }

        if (succeeded == 0) {
            return new ActionOutcome(false, "Could not dispatch story gesture. Check JARVIS Accessibility permission.");
        }
        return new ActionOutcome(
            true,
            count == 1
                ? "Moved to " + descLabel + "."
                : "Moved to " + descLabel + " (" + succeeded + " times)."
        );
    }

    private void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    // =========================================================================
    // Helper Node Traversal Utilities
    // =========================================================================

    private boolean triggerSubmitOnNode(AccessibilityNodeInfo root, AccessibilityNodeInfo focused) {
        String pkg = root != null && root.getPackageName() != null ? root.getPackageName().toString() : "";
        if (isWhatsAppPackage(pkg) && isWhatsAppChatComposer(focused, pkg)) {
            return clickWhatsAppSendButtonVerified(root, pkg, focused);
        }
        if (isTelegramPackage(pkg) && isTelegramChatComposer(focused, pkg)) {
            return clickTelegramSendButtonVerified(root, pkg, focused);
        }
        if (isFacebookPackage(pkg) && isFacebookChatComposer(focused, pkg)) {
            return clickFacebookSendButtonVerified(root, pkg, focused);
        }
        if (focused != null
            && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            && !isWhatsAppPackage(pkg)
            && (!isTelegramPackage(pkg) || isTelegramSearchField(focused))
            && (!isFacebookPackage(pkg) || isFacebookSearchField(focused))) {
            if (focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())) {
                return true;
            }
        }
        String[] submitKeywords = new String[]{"send", "search", "go", "submit", "done"};
        for (String kw : submitKeywords) {
            AccessibilityNodeInfo btn = findNodeByExactOrDesc(root, new String[]{kw});
            if (btn != null) {
                try {
                    if (btn != focused && !isVoiceOrMediaActionNode(btn) && performClickOnNodeOrParent(btn)) {
                        return true;
                    }
                } finally {
                    safeRecycleIfNotRoot(btn, root);
                }
            }
        }
        return false;
    }

    private boolean performClickOnNodeOrParent(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.isClickable() && node.isEnabled()) {
            if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true;
            }
        }
        AccessibilityNodeInfo current = node.getParent();
        int depth = 1;
        while (current != null && depth < 6) {
            boolean clicked = current.isClickable()
                && current.isEnabled()
                && current.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            if (clicked) {
                safeRecycle(current);
                return true;
            }
            AccessibilityNodeInfo parent = current.getParent();
            safeRecycle(current);
            current = parent;
            depth++;
        }
        if (current != null) {
            safeRecycle(current);
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    private AccessibilityNodeInfo findNodeByExactOrDesc(AccessibilityNodeInfo node, String[] targets) {
        if (node == null) return null;
        if (node.isVisibleToUser()) {
            String txt = node.getText() != null ? node.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
            String desc = node.getContentDescription() != null
                ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT)
                : "";
            for (String t : targets) {
                if (t.equals(txt) || t.equals(desc)) {
                    return node;
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findNodeByExactOrDesc(child, targets);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findNodeByViewIdSuffix(AccessibilityNodeInfo node, String suffix) {
        if (node == null) return null;
        String resId = node.getViewIdResourceName();
        if (resId != null && resId.toLowerCase(Locale.ROOT).endsWith(suffix.toLowerCase(Locale.ROOT))) {
            if (node.isVisibleToUser()) return node;
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findNodeByViewIdSuffix(child, suffix);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findMatchingEditableNode(AccessibilityNodeInfo node, String hintLower) {
        if (node == null) return null;
        if (node.isEditable() && node.isVisibleToUser()) {
            String txt = node.getText() != null ? node.getText().toString().toLowerCase(Locale.ROOT) : "";
            String desc = node.getContentDescription() != null ? node.getContentDescription().toString().toLowerCase(Locale.ROOT) : "";
            String hint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.getHintText() != null
                ? node.getHintText().toString().toLowerCase(Locale.ROOT)
                : "";
            String resId = extractShortId(node.getViewIdResourceName()).toLowerCase(Locale.ROOT);
            if (txt.contains(hintLower) || desc.contains(hintLower) || hint.contains(hintLower) || resId.contains(hintLower)) {
                return node;
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findMatchingEditableNode(child, hintLower);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findFirstEditableNode(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isEditable() && node.isVisibleToUser()) {
            return node;
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findFirstEditableNode(child);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findSearchTriggerNode(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isVisibleToUser()) {
            String txt = node.getText() != null ? node.getText().toString().toLowerCase(Locale.ROOT) : "";
            String desc = node.getContentDescription() != null ? node.getContentDescription().toString().toLowerCase(Locale.ROOT) : "";
            String resId = node.getViewIdResourceName() != null ? node.getViewIdResourceName().toLowerCase(Locale.ROOT) : "";
            if (txt.contains("search") || desc.contains("search") || resId.contains("search")) {
                return node;
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findSearchTriggerNode(child);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    private String cleanSnippet(@Nullable CharSequence seq, int maxLen) {
        if (seq == null) return "";
        String cleaned = seq.toString().replaceAll("\\s+", " ").trim();
        if (cleaned.length() > maxLen) {
            return cleaned.substring(0, maxLen - 1) + "…";
        }
        return cleaned;
    }

    private String extractShortId(@Nullable String viewId) {
        if (viewId == null || viewId.isEmpty()) return "";
        int idx = viewId.indexOf(":id/");
        return idx >= 0 ? viewId.substring(idx + 4) : viewId;
    }

    private String extractShortClass(@Nullable CharSequence cls) {
        if (cls == null) return "";
        String s = cls.toString();
        int dot = s.lastIndexOf('.');
        return dot >= 0 && dot + 1 < s.length() ? s.substring(dot + 1) : s;
    }

    // =========================================================================
    // Multi-OEM External Notes App Accessibility Automator (Background Issue Log & Notes)
    // =========================================================================

    private void collectEditableNodes(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> out) {
        if (node == null) return;
        if (node.isEditable() && node.isVisibleToUser()) {
            out.add(node);
            return;
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectEditableNodes(child, out);
                if (!out.contains(child)) {
                    safeRecycle(child);
                }
            }
        }
    }

    @Nullable
    private AccessibilityNodeInfo findNotesActionButton(
        AccessibilityNodeInfo node,
        String[] labelKeywords,
        String[] idKeywords,
        int minTop,
        int maxBottom
    ) {
        if (node == null) return null;
        if (node.isVisibleToUser() && !node.isEditable()) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.top >= minTop && r.bottom <= maxBottom && (node.isClickable() || node.getChildCount() == 0)) {
                String txt = node.getText() != null ? node.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
                String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT) : "";
                String resId = extractShortId(node.getViewIdResourceName()).toLowerCase(Locale.ROOT);
                for (String kw : labelKeywords) {
                    if (txt.equals(kw) || desc.equals(kw) || txt.contains(kw) || desc.contains(kw)) {
                        return node;
                    }
                }
                for (String ik : idKeywords) {
                    if (resId.contains(ik)) {
                        return node;
                    }
                }
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                AccessibilityNodeInfo match = findNotesActionButton(child, labelKeywords, idKeywords, minTop, maxBottom);
                if (match != null) {
                    if (match != child) safeRecycle(child);
                    return match;
                }
                safeRecycle(child);
            }
        }
        return null;
    }

    public ActionOutcome saveNoteInExternalApp(
        String notesPkg,
        String notesAppLabel,
        String rawTitle,
        String rawBody,
        boolean returnToPreviousApp
    ) {
        if (notesPkg == null || notesPkg.trim().isEmpty()) {
            return new ActionOutcome(false, "No external Android Notes app package specified.");
        }
        String cleanTitle = rawTitle != null ? rawTitle.trim() : "JARVIS Note";
        String cleanBody = rawBody != null ? rawBody.trim() : "";
        String combinedContent = (!cleanTitle.isEmpty() && !cleanBody.isEmpty())
            ? cleanTitle + "\n\n" + cleanBody
            : (!cleanBody.isEmpty() ? cleanBody : cleanTitle);
        String label = (notesAppLabel != null && !notesAppLabel.trim().isEmpty()) ? notesAppLabel.trim() : "Notes";

        if (!waitForPackageForeground(new String[]{notesPkg}, 4800L)) {
            return new ActionOutcome(false, label + " did not come to foreground for Accessibility automation.");
        }
        sleepQuietly(420L);

        // Snapshot clipboard so any internal fallback paste never clobbers the user's clipboard
        ClipData savedClip = null;
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            try {
                if (cm.hasPrimaryClip()) savedClip = cm.getPrimaryClip();
            } catch (Exception ignored) {
            }
        }

        int[] screenSize = getRealScreenSize();
        int sh = screenSize[1];
        boolean savedNote = false;

        try {
            // Step 1: Ensure we are inside an editor screen; tap New Note FAB if on Notes list
            boolean hasEditor = false;
            for (int step = 0; step < 3; step++) {
                AccessibilityNodeInfo root = getRootInActiveWindow();
                if (root == null) {
                    sleepQuietly(280L);
                    continue;
                }
                try {
                    List<AccessibilityNodeInfo> editables = new ArrayList<>();
                    collectEditableNodes(root, editables);
                    int validEditorFields = 0;
                    for (AccessibilityNodeInfo ed : editables) {
                        String idLower = extractShortId(ed.getViewIdResourceName()).toLowerCase(Locale.ROOT);
                        String hintLower = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && ed.getHintText() != null
                            ? ed.getHintText().toString().toLowerCase(Locale.ROOT)
                            : "";
                        if (!idLower.contains("search") && !hintLower.contains("search notes") && !hintLower.contains("search")) {
                            validEditorFields++;
                        }
                    }
                    recycleNodeList(editables, null, root);

                    if (validEditorFields > 0) {
                        hasEditor = true;
                        break;
                    }

                    AccessibilityNodeInfo newNoteBtn = findNotesActionButton(
                        root,
                        new String[]{"new text note", "take a note", "new note", "create note", "create new note", "text note", "add note", "new", "compose", "create", "+"},
                        new String[]{"new_note", "add_note", "fab", "create_note", "floating_action", "btn_add", "menu_add", "new_memo", "compose"},
                        (int) (sh * 0.12f),
                        sh
                    );
                    if (newNoteBtn != null) {
                        performClickOnNodeOrParent(newNoteBtn);
                        safeRecycleIfNotRoot(newNoteBtn, root);
                        sleepQuietly(620L);
                    } else {
                        break;
                    }
                } finally {
                    safeRecycle(root);
                }
            }

            if (!hasEditor) {
                return new ActionOutcome(false, "Opened " + label + ", but could not open a new note editor screen.");
            }

            // Step 2: Fill Title / Body if not already populated via ACTION_SEND share intent
            AccessibilityNodeInfo editorRoot = getRootInActiveWindow();
            if (editorRoot != null) {
                try {
                    List<AccessibilityNodeInfo> fields = new ArrayList<>();
                    collectEditableNodes(editorRoot, fields);
                    AccessibilityNodeInfo titleNode = null;
                    AccessibilityNodeInfo bodyNode = null;
                    boolean alreadyPopulated = false;
                    String normalizedSnippet = cleanBody.replaceAll("\\s+", " ").trim();
                    String snippetPrefix = normalizedSnippet.substring(0, Math.min(24, normalizedSnippet.length()));

                    for (AccessibilityNodeInfo ed : fields) {
                        String existingText = getEffectiveEditableText(ed).replaceAll("\\s+", " ").trim();
                        if (!snippetPrefix.isEmpty() && existingText.contains(snippetPrefix)) {
                            alreadyPopulated = true;
                            break;
                        }
                        String idLower = extractShortId(ed.getViewIdResourceName()).toLowerCase(Locale.ROOT);
                        String hintLower = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && ed.getHintText() != null
                            ? ed.getHintText().toString().toLowerCase(Locale.ROOT)
                            : "";
                        if (idLower.contains("search") || hintLower.contains("search")) continue;
                        if (titleNode == null && (idLower.contains("title") || hintLower.contains("title"))) {
                            titleNode = ed;
                        } else if (bodyNode == null && (idLower.contains("note") || idLower.contains("body") || idLower.contains("content") || idLower.contains("editor") || hintLower.contains("note"))) {
                            bodyNode = ed;
                        }
                    }

                    if (!alreadyPopulated) {
                        if (bodyNode == null && !fields.isEmpty()) {
                            for (int i = fields.size() - 1; i >= 0; i--) {
                                AccessibilityNodeInfo candidate = fields.get(i);
                                if (candidate != titleNode) {
                                    bodyNode = candidate;
                                    break;
                                }
                            }
                        }
                        if (titleNode != null && !cleanTitle.isEmpty()) {
                            String curT = getEffectiveEditableText(titleNode);
                            if (curT.isEmpty()) {
                                setTextOnNodeWithFallback(titleNode, cleanTitle);
                                sleepQuietly(120L);
                            }
                        }
                        if (bodyNode != null) {
                            String payloadToWrite = (titleNode != null) ? (!cleanBody.isEmpty() ? cleanBody : cleanTitle) : combinedContent;
                            String curB = getEffectiveEditableText(bodyNode);
                            String payloadPrefix = payloadToWrite.substring(0, Math.min(24, payloadToWrite.length()));
                            if (!curB.contains(payloadPrefix)) {
                                String nextText = curB.isEmpty() ? payloadToWrite : (curB + "\n\n" + payloadToWrite);
                                savedNote = setTextOnNodeWithFallback(bodyNode, nextText);
                            } else {
                                savedNote = true;
                            }
                        } else if (titleNode != null) {
                            savedNote = setTextOnNodeWithFallback(titleNode, combinedContent);
                        }
                    } else {
                        savedNote = true;
                    }
                    recycleNodeList(fields, null, editorRoot);
                } finally {
                    safeRecycle(editorRoot);
                }
            }

            if (!savedNote) {
                return new ActionOutcome(false, "Could not enter note text inside " + label + ".");
            }

            sleepQuietly(280L);

            // Step 3: Tap Save / Done / Checkmark button (top toolbar OR bottom Keep share sheet); otherwise commit via Back
            AccessibilityNodeInfo saveRoot = getRootInActiveWindow();
            if (saveRoot != null) {
                try {
                    AccessibilityNodeInfo saveBtn = findNotesActionButton(
                        saveRoot,
                        new String[]{"save", "done", "complete", "confirm", "apply"},
                        new String[]{"menu_save", "action_save", "btn_save", "save", "done", "action_done", "confirm"},
                        0,
                        sh
                    );
                    if (saveBtn != null) {
                        performClickOnNodeOrParent(saveBtn);
                        safeRecycleIfNotRoot(saveBtn, saveRoot);
                        sleepQuietly(360L);
                    }
                } finally {
                    safeRecycle(saveRoot);
                }
            }

            // Step 4: Exit editor / return cleanly to caller if requested
            if (returnToPreviousApp) {
                for (int b = 0; b < 3; b++) {
                    String fg = getForegroundPackageName();
                    if (!notesPkg.equals(fg)) break;
                    performGlobalAction(GLOBAL_ACTION_BACK);
                    sleepQuietly(320L);
                }
            }

            return new ActionOutcome(true, "Saved note to " + label + " cleanly.");
        } finally {
            if (cm != null && savedClip != null) {
                try {
                    cm.setPrimaryClip(savedClip);
                } catch (Exception ignored) {
                }
            }
        }
    }

    @Override
    public void onInterrupt() {
        try {
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                com.jarvis.assistant.diagnostics.FlightDomain.SYSTEM_HEALTH,
                com.jarvis.assistant.diagnostics.FlightSeverity.WARN,
                "A11Y_INTERRUPTED",
                "JarvisAccessibilityService interrupted"
            );
            // No persistent speech/audio stream held inside AccessibilityService.
        } catch (Throwable t) {
            AccessibilityServiceHealth.recordCrashDiagnostic(this, "onInterrupt", t);
        }
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        try {
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                com.jarvis.assistant.diagnostics.FlightDomain.SYSTEM_HEALTH,
                com.jarvis.assistant.diagnostics.FlightSeverity.WARN,
                "A11Y_UNBOUND",
                "JarvisAccessibilityService unbound"
            );
            whatsAppAutoSendArmed = false;
            whatsAppCallMode = "";
            telegramAutoSendArmed = false;
            youTubeAutoPlayArmed = false;
            instagramAutoSendArmed = false;
            stopAccessibilityScreenStream();
            if (screenOffOverlayReceiver != null) {
                try { unregisterReceiver(screenOffOverlayReceiver); } catch (Throwable ignored) {}
                screenOffOverlayReceiver = null;
            }
            com.jarvis.assistant.overlay.SystemOverlayMicroPillController.detachService(this);
            mainHandler.removeCallbacksAndMessages(null);
            if (instance == this) {
                instance = null;
            }
            AccessibilityServiceHealth.markBound(false);
            JarvisContextEngine.onAccessibilityBound(getApplicationContext(), false);
            return super.onUnbind(intent);
        } catch (Throwable t) {
            AccessibilityServiceHealth.recordCrashDiagnostic(this, "onUnbind", t);
            AccessibilityServiceHealth.markBound(false);
            JarvisContextEngine.onAccessibilityBound(getApplicationContext(), false);
            return false;
        }
    }

    @Override
    public void onDestroy() {
        try {
            com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
                com.jarvis.assistant.diagnostics.FlightDomain.SYSTEM_HEALTH,
                com.jarvis.assistant.diagnostics.FlightSeverity.INFO,
                "A11Y_DESTROYED",
                "JarvisAccessibilityService destroyed"
            );
            whatsAppAutoSendArmed = false;
            whatsAppCallMode = "";
            telegramAutoSendArmed = false;
            youTubeAutoPlayArmed = false;
            instagramAutoSendArmed = false;
            stopAccessibilityScreenStream();
            if (screenOffOverlayReceiver != null) {
                try { unregisterReceiver(screenOffOverlayReceiver); } catch (Throwable ignored) {}
                screenOffOverlayReceiver = null;
            }
            com.jarvis.assistant.overlay.SystemOverlayMicroPillController.detachService(this);
            if (instance == this) {
                instance = null;
            }
            AccessibilityServiceHealth.markBound(false);
            JarvisContextEngine.onAccessibilityBound(getApplicationContext(), false);
            mainHandler.removeCallbacksAndMessages(null);
            eventWorkerExecutor.shutdownNow();
            screenshotExecutor.shutdownNow();
            super.onDestroy();
        } catch (Throwable t) {
            AccessibilityServiceHealth.recordCrashDiagnostic(this, "onDestroy", t);
            AccessibilityServiceHealth.markBound(false);
            JarvisContextEngine.onAccessibilityBound(getApplicationContext(), false);
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        com.jarvis.assistant.diagnostics.FlightSeverity sev =
            (level == TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_MODERATE)
                ? com.jarvis.assistant.diagnostics.FlightSeverity.WARN
                : com.jarvis.assistant.diagnostics.FlightSeverity.DEBUG;
        java.util.Map<String, String> meta = new java.util.HashMap<>();
        meta.put("level", String.valueOf(level));
        meta.put("source", "a11y");
        com.jarvis.assistant.diagnostics.JovinFlightRecorder.record(
            com.jarvis.assistant.diagnostics.FlightDomain.SYSTEM_HEALTH,
            sev,
            "TRIM_MEMORY",
            "AccessibilityService onTrimMemory level=" + level,
            null,
            meta
        );
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        try {
            com.jarvis.assistant.overlay.SystemOverlayMicroPillController.onConfigurationChanged();
        } catch (Throwable t) {
            AccessibilityServiceHealth.recordCrashDiagnostic(this, "onConfigurationChanged", t);
        }
    }

    private void safeRecycleIfNotRoot(@Nullable AccessibilityNodeInfo node, @Nullable AccessibilityNodeInfo root) {
        if (node != null && node != root) {
            safeRecycle(node);
        }
    }

    private void recycleNodeList(
        @Nullable List<AccessibilityNodeInfo> nodes,
        @Nullable AccessibilityNodeInfo keep,
        @Nullable AccessibilityNodeInfo root
    ) {
        if (nodes == null) return;
        for (AccessibilityNodeInfo n : nodes) {
            if (n != null && n != keep && n != root) {
                safeRecycle(n);
            }
        }
    }

    private void safeRecycle(AccessibilityNodeInfo node) {
        try {
            if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                node.recycle();
            }
        } catch (Exception ignored) {
        }
    }
}
