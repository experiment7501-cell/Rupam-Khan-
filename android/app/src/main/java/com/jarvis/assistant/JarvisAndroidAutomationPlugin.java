package com.jarvis.assistant;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.NotificationManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.AlarmClock;
import android.provider.ContactsContract;
import android.provider.MediaStore;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.telephony.TelephonyManager;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.webkit.WebView;

import androidx.activity.result.ActivityResult;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@CapacitorPlugin(
    name = "AndroidAutomation",
    permissions = {
        @Permission(strings = { Manifest.permission.CALL_PHONE }, alias = "callPhone"),
        @Permission(strings = { Manifest.permission.READ_CONTACTS }, alias = "contacts"),
        @Permission(strings = { Manifest.permission.RECORD_AUDIO }, alias = "microphone"),
        @Permission(strings = { Manifest.permission.CAMERA }, alias = "camera"),
        @Permission(strings = { Manifest.permission.POST_NOTIFICATIONS }, alias = "notifications")
    }
)
public class JarvisAndroidAutomationPlugin extends Plugin {

    private static final Map<String, String> KNOWN_PACKAGES = new HashMap<>();
    private static final long LAUNCHABLES_CACHE_TTL_MS = 60_000L;
    private static final long PHONEBOOK_CACHE_TTL_MS = 30_000L;
    private static final String BG_ISSUES_PREFS = "jarvis_bg_issues_v1";
    private static final String BG_ISSUES_KEY = "issues_json";
    private static final int MAX_BG_ISSUES = 60;
    private static final long NOTES_FLUSH_COOLDOWN_MS = 15_000L;
    private static final String[][] NOTES_APP_CANDIDATES = new String[][] {
        { "com.google.android.keep", "Google Keep" },
        { "com.samsung.android.app.notes", "Samsung Notes" },
        { "com.miui.notes", "Xiaomi Notes" },
        { "com.oneplus.note", "OnePlus Notes" },
        { "com.coloros.note", "ColorOS Notes" },
        { "com.oplus.notes", "Notes" },
        { "com.nearme.note", "Notes" },
        { "com.vivo.notes", "Vivo Notes" },
        { "com.android.notes", "Notes" },
        { "com.bbk.notes", "Notes" },
        { "com.huawei.notepad", "Huawei Notepad" },
        { "com.hihonor.notepad", "Honor Notes" },
        { "com.nothing.notes", "Nothing Notes" },
        { "com.motorola.moto.notes", "Moto Note" },
        { "org.fossify.notes", "Fossify Notes" },
        { "com.simplemobiletools.notes.pro", "Simple Notes" },
        { "com.simplemobiletools.notes", "Simple Notes" },
        { "com.microsoft.office.onenote", "OneNote" },
        { "com.evernote", "Evernote" },
        { "md.obsidian", "Obsidian" },
        { "notion.id", "Notion" }
    };
    private final Object notesFlushLock = new Object();
    private volatile long lastNotesFlushAtMs = 0L;

    private final ExecutorService bgExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "jarvis-plugin-worker");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean torchEnabled = false;
    private volatile String torchCameraId = null;
    private volatile int torchStrengthLevel = 0;
    private volatile int torchMaxStrengthLevel = 1;
    private volatile int torchDefaultStrengthLevel = 1;
    private volatile int torchLastNonZeroLevel = 0;
    private volatile boolean torchStrengthSupported = false;
    private volatile boolean torchHardwareAvailable = false;
    private volatile boolean torchCapabilitiesInitialized = false;
    private CameraManager.TorchCallback torchCallback = null;
    private long pendingScreenShareIntervalMs = 1200L;

    private final Object launchablesLock = new Object();
    private List<LaunchableEntry> cachedLaunchables = null;
    private long cachedLaunchablesAtMs = 0L;

    private final Object phonebookLock = new Object();
    private List<NativePhoneContact> cachedPhonebook = null;
    private long cachedPhonebookAtMs = 0L;

    private volatile Vibrator cachedVibrator = null;
    private volatile boolean vibratorResolved = false;
    private volatile boolean cachedHasAmplitudeControl = false;
    private volatile Object cachedVibrationAttributes = null;

    private volatile boolean pluginAudioFocusActive = false;
    private volatile boolean pluginAudioFocusDuckOnly = false;
    private volatile Object pluginAudioFocusRequest = null;
    private volatile int previousAudioMode = -1;
    private final AudioManager.OnAudioFocusChangeListener pluginFocusListener = focusChange -> {};
    private final android.os.Handler pluginMainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable pluginAbandonDuckRunnable = this::releaseFallbackPluginReplyDucking;
    private volatile Object fallbackReplyDuckFocusRequest = null;
    private volatile boolean hasFallbackReplyDuckFocus = false;
    private final AudioManager.OnAudioFocusChangeListener fallbackDuckFocusListener = focusChange -> {};
    private SpeechRecognizer nativeSpeechRecognizer = null;
    private volatile boolean nativeDictationActive = false;
    private String pendingNativeDictationLanguage = "hi-IN";

    private static final class LaunchableEntry {
        final String packageName;
        final String lowerPackage;
        final String rawLabel;
        final String lowerLabel;
        final String compactLabel;
        final boolean isPhoneApp;

        LaunchableEntry(String packageName, String rawLabel) {
            this.packageName = packageName;
            this.lowerPackage = packageName.toLowerCase(Locale.ROOT);
            this.rawLabel = rawLabel;
            this.lowerLabel = rawLabel.toLowerCase(Locale.ROOT);
            this.compactLabel = this.lowerLabel.replace(" ", "");
            this.isPhoneApp = "phone".equals(this.lowerLabel)
                    || "dialer".equals(this.lowerLabel)
                    || this.lowerPackage.contains("dialer")
                    || this.lowerPackage.contains(".incallui");
        }
    }

    static {
        // Messaging & Social
        KNOWN_PACKAGES.put("whatsapp", "com.whatsapp");
        KNOWN_PACKAGES.put("whatsapp business", "com.whatsapp.w4b");
        KNOWN_PACKAGES.put("telegram", "org.telegram.messenger");
        KNOWN_PACKAGES.put("telegram x", "org.thunderdog.challegram");
        KNOWN_PACKAGES.put("plus messenger", "org.telegram.plus");
        KNOWN_PACKAGES.put("instagram", "com.instagram.android");
        KNOWN_PACKAGES.put("facebook", "com.facebook.katana");
        KNOWN_PACKAGES.put("messenger", "com.facebook.orca");
        KNOWN_PACKAGES.put("snapchat", "com.snapchat.android");
        KNOWN_PACKAGES.put("twitter", "com.twitter.android");
        KNOWN_PACKAGES.put("x", "com.twitter.android");
        KNOWN_PACKAGES.put("linkedin", "com.linkedin.android");
        KNOWN_PACKAGES.put("discord", "com.discord");
        KNOWN_PACKAGES.put("reddit", "com.reddit.frontpage");
        KNOWN_PACKAGES.put("threads", "com.instagram.barcelona");

        // Video, Music & Entertainment
        KNOWN_PACKAGES.put("youtube", "com.google.android.youtube");
        KNOWN_PACKAGES.put("youtube music", "com.google.android.apps.youtube.music");
        KNOWN_PACKAGES.put("yt music", "com.google.android.apps.youtube.music");
        KNOWN_PACKAGES.put("spotify", "com.spotify.music");
        KNOWN_PACKAGES.put("netflix", "com.netflix.mediaclient");
        KNOWN_PACKAGES.put("prime video", "com.amazon.avod.thirdpartyclient");
        KNOWN_PACKAGES.put("hotstar", "in.startv.hotstar");
        KNOWN_PACKAGES.put("jiocinema", "com.jio.media.ondemand");
        KNOWN_PACKAGES.put("vlc", "org.videolan.vlc");
        KNOWN_PACKAGES.put("mx player", "com.mxtech.videoplayer.ad");

        // Google & Productivity
        KNOWN_PACKAGES.put("chrome", "com.android.chrome");
        KNOWN_PACKAGES.put("browser", "com.android.chrome");
        KNOWN_PACKAGES.put("gmail", "com.google.android.gm");
        KNOWN_PACKAGES.put("mail", "com.google.android.gm");
        KNOWN_PACKAGES.put("google", "com.google.android.googlequicksearchbox");
        KNOWN_PACKAGES.put("drive", "com.google.android.apps.docs");
        KNOWN_PACKAGES.put("google drive", "com.google.android.apps.docs");
        KNOWN_PACKAGES.put("docs", "com.google.android.apps.docs.editors.docs");
        KNOWN_PACKAGES.put("sheets", "com.google.android.apps.docs.editors.sheets");
        KNOWN_PACKAGES.put("keep", "com.google.android.keep");
        KNOWN_PACKAGES.put("google keep", "com.google.android.keep");
        KNOWN_PACKAGES.put("samsung notes", "com.samsung.android.app.notes");
        KNOWN_PACKAGES.put("mi notes", "com.miui.notes");
        KNOWN_PACKAGES.put("xiaomi notes", "com.miui.notes");
        KNOWN_PACKAGES.put("notes", "com.google.android.keep");
        KNOWN_PACKAGES.put("meet", "com.google.android.apps.tachyon");
        KNOWN_PACKAGES.put("google meet", "com.google.android.apps.tachyon");
        KNOWN_PACKAGES.put("zoom", "us.zoom.videomeetings");
        KNOWN_PACKAGES.put("teams", "com.microsoft.teams");
        KNOWN_PACKAGES.put("play store", "com.android.vending");
        KNOWN_PACKAGES.put("photos", "com.google.android.apps.photos");
        KNOWN_PACKAGES.put("google photos", "com.google.android.apps.photos");
        KNOWN_PACKAGES.put("gallery", "com.google.android.apps.photos");
        KNOWN_PACKAGES.put("files", "com.google.android.apps.nbu.files");
        KNOWN_PACKAGES.put("file manager", "com.google.android.apps.nbu.files");

        // Core Android System Apps
        KNOWN_PACKAGES.put("calendar", "com.google.android.calendar");
        KNOWN_PACKAGES.put("clock", "com.google.android.deskclock");
        KNOWN_PACKAGES.put("alarm", "com.google.android.deskclock");
        KNOWN_PACKAGES.put("alarms", "com.google.android.deskclock");
        KNOWN_PACKAGES.put("clock/alarms", "com.google.android.deskclock");
        KNOWN_PACKAGES.put("calculator", "com.google.android.calculator");
        KNOWN_PACKAGES.put("camera", "com.android.camera");
        KNOWN_PACKAGES.put("settings", "com.android.settings");
        KNOWN_PACKAGES.put("messages", "com.google.android.apps.messaging");
        KNOWN_PACKAGES.put("sms", "com.google.android.apps.messaging");
        KNOWN_PACKAGES.put("phone", "com.google.android.dialer");
        KNOWN_PACKAGES.put("dialer", "com.google.android.dialer");
        KNOWN_PACKAGES.put("contacts", "com.google.android.contacts");

        // Payments, Shopping, Food, Ride & Gaming Apps (India & Global)
        KNOWN_PACKAGES.put("gpay", "com.google.android.apps.nbu.paisa.user");
        KNOWN_PACKAGES.put("google pay", "com.google.android.apps.nbu.paisa.user");
        KNOWN_PACKAGES.put("phonepe", "com.phonepe.app");
        KNOWN_PACKAGES.put("paytm", "net.one97.paytm");
        KNOWN_PACKAGES.put("cred", "com.dreamplug.androidapp");
        KNOWN_PACKAGES.put("amazon", "in.amazon.mShop.android.shopping");
        KNOWN_PACKAGES.put("flipkart", "com.flipkart.android");
        KNOWN_PACKAGES.put("myntra", "com.myntra.android");
        KNOWN_PACKAGES.put("meesho", "com.meesho.supply");
        KNOWN_PACKAGES.put("swiggy", "in.swiggy.android");
        KNOWN_PACKAGES.put("zomato", "com.application.zomato");
        KNOWN_PACKAGES.put("blinkit", "com.grofers.customerapp");
        KNOWN_PACKAGES.put("zepto", "com.zeptoconsumerapp");
        KNOWN_PACKAGES.put("uber", "com.ubercab");
        KNOWN_PACKAGES.put("ola", "com.olacabs.customer");
        KNOWN_PACKAGES.put("rapido", "com.rapido.passenger");
        KNOWN_PACKAGES.put("truecaller", "com.truecaller");
        KNOWN_PACKAGES.put("jiohotstar", "in.startv.hotstar");
        KNOWN_PACKAGES.put("chatgpt", "com.openai.chatgpt");
        KNOWN_PACKAGES.put("bgmi", "com.pubg.imobile");
        KNOWN_PACKAGES.put("pubg", "com.pubg.imobile");
        KNOWN_PACKAGES.put("battlegrounds mobile india", "com.pubg.imobile");
        KNOWN_PACKAGES.put("brave", "com.brave.browser");
        KNOWN_PACKAGES.put("edge", "com.microsoft.emmx");
        KNOWN_PACKAGES.put("firefox", "org.mozilla.firefox");
        KNOWN_PACKAGES.put("opera", "com.opera.browser");
        KNOWN_PACKAGES.put("where is my train", "com.whereismytrain.android");
        KNOWN_PACKAGES.put("where is train", "com.whereismytrain.android");
        KNOWN_PACKAGES.put("dji mimo", "dji.mimo");
        KNOWN_PACKAGES.put("dji memo", "dji.mimo");
        KNOWN_PACKAGES.put("dji fly", "dji.go.v5");
        KNOWN_PACKAGES.put("irctc", "cris.org.in.prs.ima");
        KNOWN_PACKAGES.put("ixigo", "com.ixigo.train.ixitrain");
        KNOWN_PACKAGES.put("confirmtkt", "com.confirmtkt.lite");
        KNOWN_PACKAGES.put("redbus", "in.redbus.android");
        KNOWN_PACKAGES.put("makemytrip", "com.makemytrip");
        KNOWN_PACKAGES.put("bookmyshow", "com.bt.bms");
        KNOWN_PACKAGES.put("google maps", "com.google.android.apps.maps");
        KNOWN_PACKAGES.put("maps", "com.google.android.apps.maps");
        KNOWN_PACKAGES.put("google translate", "com.google.android.apps.translate");
        KNOWN_PACKAGES.put("translate", "com.google.android.apps.translate");
        KNOWN_PACKAGES.put("google lens", "com.google.ar.lens");
        KNOWN_PACKAGES.put("capcut", "com.lemon.lvoverseas");
        KNOWN_PACKAGES.put("vn", "com.frontrow.vlog");
        KNOWN_PACKAGES.put("canva", "com.canva.editor");
        KNOWN_PACKAGES.put("inshot", "com.camerasideas.instashot");
        KNOWN_PACKAGES.put("snapseed", "com.niksoftware.snapseed");
        KNOWN_PACKAGES.put("lightroom", "com.adobe.lrmobile");
        KNOWN_PACKAGES.put("picsart", "com.picsart.studio");
        KNOWN_PACKAGES.put("myjio", "com.jio.myjio");
        KNOWN_PACKAGES.put("airtel", "com.myairtelapp");
        KNOWN_PACKAGES.put("vi", "com.mventus.selfcare.activity");
        KNOWN_PACKAGES.put("bharatpe", "com.bharatpe.app");
        KNOWN_PACKAGES.put("sbi yono", "com.sbi.lotusintouch");
        KNOWN_PACKAGES.put("hdfc", "com.snapwork.hdfc");
        KNOWN_PACKAGES.put("digilocker", "com.digilocker.android");
        KNOWN_PACKAGES.put("umang", "in.gov.umang.negd.g2c");
        KNOWN_PACKAGES.put("mparivahan", "com.nic.mparivahan");
        KNOWN_PACKAGES.put("free fire", "com.dts.freefireth");
        KNOWN_PACKAGES.put("free fire max", "com.dts.freefiremax");
        KNOWN_PACKAGES.put("codm", "com.activision.callofduty.shooter");
        KNOWN_PACKAGES.put("clash of clans", "com.supercell.clashofclans");
        KNOWN_PACKAGES.put("roblox", "com.roblox.client");
        KNOWN_PACKAGES.put("subway surfers", "com.kiloo.subwaysurf");
        KNOWN_PACKAGES.put("ludo king", "com.ludo.king");
        KNOWN_PACKAGES.put("sonyliv", "com.sonyliv");
        KNOWN_PACKAGES.put("zee5", "com.graymatrix.did");
        KNOWN_PACKAGES.put("bigbasket", "com.bigbasket.mobileapp");
        KNOWN_PACKAGES.put("1mg", "com.aranoah.healthkart.plus");
        KNOWN_PACKAGES.put("netmeds", "com.NetmedsMarketplace.Netmeds");
        KNOWN_PACKAGES.put("nykaa", "com.fsn.nykaa");
        KNOWN_PACKAGES.put("ajio", "com.ril.ajio");
        KNOWN_PACKAGES.put("groww", "com.nextbillion.groww");
        KNOWN_PACKAGES.put("kite", "com.zerodha.kite3");
        KNOWN_PACKAGES.put("zerodha", "com.zerodha.kite3");
        KNOWN_PACKAGES.put("notion", "notion.id");
        KNOWN_PACKAGES.put("duolingo", "com.duolingo");
        KNOWN_PACKAGES.put("shazam", "com.shazam.android");
    }

    @Override
    public void load() {
        super.load();
        JarvisVoiceService.setCommandListener((command, rawTranscript, confidence, hasExplicitConfidence, isLowConfidence, mediaActive) -> {
            JSObject payload = new JSObject();
            payload.put("command", command);
            payload.put("rawTranscript", rawTranscript);
            payload.put("confidence", confidence);
            payload.put("hasExplicitConfidence", hasExplicitConfidence);
            payload.put("isLowConfidence", isLowConfidence);
            payload.put("mediaActive", mediaActive);
            notifyListeners("nativeBackgroundCommand", payload, true);
        });

        JarvisVoiceService.setAudioStreamListener((base64Pcm16k, rmsLevel, mediaActive, assistantSpeaking, activeSpeech) -> {
            JSObject payload = new JSObject();
            payload.put("audioBase64", base64Pcm16k);
            payload.put("rms", rmsLevel);
            payload.put("mediaActive", mediaActive);
            payload.put("assistantSpeaking", assistantSpeaking);
            payload.put("activeSpeech", activeSpeech);
            notifyListeners("nativeAudioStreamChunk", payload, false);
        });

        JarvisScreenShareService.setFrameListener(new JarvisScreenShareService.FrameListener() {
            @Override
            public void onScreenFrame(String base64Jpeg, int screenWidth, int screenHeight, long timestampMs) {
                JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                String pkg = acc != null ? acc.getForegroundPackageName() : "";
                JSObject payload = new JSObject();
                payload.put("imageBase64", base64Jpeg);
                payload.put("screenWidth", screenWidth);
                payload.put("screenHeight", screenHeight);
                payload.put("packageName", pkg);
                payload.put("timestampMs", timestampMs);
                payload.put("mode", "media_projection");
                notifyListeners("nativeScreenFrame", payload, false);
            }

            @Override
            public void onScreenShareStateChanged(boolean active, String reason) {
                JSObject payload = new JSObject();
                payload.put("active", active);
                payload.put("mode", active ? "media_projection" : "none");
                payload.put("message", reason != null ? reason : "");
                notifyListeners("nativeScreenShareState", payload, true);
            }
        });

        com.jarvis.assistant.autopilot.JarvisCallManager.getInstance(getContext())
            .setRuntimeStateListener((state, callEnded) -> {
                try {
                    JSObject payload = jsonObjectToJSObject(state.toJsonObject());
                    notifyListeners("jarvisCallStateChanged", payload, true);
                    if (Boolean.TRUE.equals(callEnded)) {
                        notifyListeners("jarvisCallEnded", payload, true);
                    }
                } catch (Exception ignored) {
                }
                return kotlin.Unit.INSTANCE;
            });

        com.jarvis.assistant.autopilot.JarvisNotificationListenerService
            .setIncomingChatListener((chatEvent) -> {
                try {
                    JSObject payload = jsonObjectToJSObject(chatEvent.toJsonObject());
                    notifyListeners("jarvisIncomingChatMessage", payload, true);
                } catch (Exception ignored) {
                }
                return kotlin.Unit.INSTANCE;
            });

        initTorchSupportAndCallback();
    }

    @Override
    protected void handleOnDestroy() {
        unregisterTorchCallback();
        pluginMainHandler.removeCallbacks(pluginAbandonDuckRunnable);
        releaseFallbackPluginReplyDucking();
        releasePluginAudioFocusAndCommMode();
        pluginMainHandler.post(this::destroyNativeSpeechRecognizerInternal);
        JarvisVoiceService.setCommandListener(null);
        JarvisVoiceService.setAudioStreamListener(null);
        JarvisScreenShareService.setFrameListener(null);
        try {
            com.jarvis.assistant.autopilot.JarvisCallManager.getInstance(getContext()).setRuntimeStateListener(null);
        } catch (Exception ignored) {
        }
        try {
            com.jarvis.assistant.autopilot.JarvisNotificationListenerService.setIncomingChatListener(null);
        } catch (Exception ignored) {
        }
        JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
        if (acc != null) {
            acc.stopAccessibilityScreenStream();
        }
        try {
            bgExecutor.shutdownNow();
        } catch (Exception ignored) {
        }
        super.handleOnDestroy();
    }

    // =========================================================================
    // Unified Permissions Inspection & Requests
    // =========================================================================

    @PluginMethod
    public void getPermissionsStatus(PluginCall call) {
        Context ctx = getContext();
        boolean accessibility = JarvisAccessibilityService.isConnected(ctx);
        boolean callPhone = getPermissionState("callPhone") == PermissionState.GRANTED;
        boolean contacts = getPermissionState("contacts") == PermissionState.GRANTED;

        boolean overlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx);
        boolean writeSettings = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.System.canWrite(ctx);

        boolean dndPolicy = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            dndPolicy = nm != null && nm.isNotificationPolicyAccessGranted();
        }

        boolean batteryUnrestricted = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            batteryUnrestricted = pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
        }

        JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
        boolean mpRunning = JarvisScreenShareService.isRunning();
        boolean accStreamRunning = acc != null && acc.isAccessibilityStreamActive();
        boolean screenShareActive = mpRunning || accStreamRunning;
        String screenShareMode = mpRunning ? "media_projection" : (accStreamRunning ? "accessibility" : "none");

        boolean microphone = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        boolean camera = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
        boolean notifications = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifications = ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            notifications = nm == null || nm.areNotificationsEnabled();
        }
        String manufacturer = Build.MANUFACTURER != null ? Build.MANUFACTURER.trim() : "Android";

        JSObject ret = new JSObject();
        ret.put("accessibility", accessibility);
        ret.put("callPhone", callPhone);
        ret.put("contacts", contacts);
        ret.put("microphone", microphone);
        ret.put("camera", camera);
        ret.put("notifications", notifications);
        ret.put("overlay", overlay);
        ret.put("dndPolicy", dndPolicy);
        ret.put("writeSettings", writeSettings);
        ret.put("batteryUnrestricted", batteryUnrestricted);
        ret.put("screenShareActive", screenShareActive);
        ret.put("screenShareMode", screenShareMode);
        ret.put("canAccessibilityScreenshot", JarvisAccessibilityService.canTakeNativeAccessibilityScreenshot());
        ret.put("manufacturer", manufacturer);
        ret.put("oemSkin", detectOemSkinLabel(manufacturer));
        call.resolve(ret);
    }

    private String detectOemSkinLabel(String manufacturer) {
        String m = manufacturer != null ? manufacturer.toLowerCase(Locale.ROOT) : "";
        if (m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")) return "MIUI / HyperOS";
        if (m.contains("samsung")) return "Samsung OneUI";
        if (m.contains("oppo") || m.contains("realme") || m.contains("oneplus")) return "ColorOS / OxygenOS";
        if (m.contains("vivo") || m.contains("iqoo")) return "FuntouchOS / OriginOS";
        if (m.contains("motorola") || m.contains("moto")) return "Motorola Hello UI";
        if (m.contains("nothing")) return "Nothing OS";
        if (m.contains("asus")) return "ROG / ZenUI";
        return "Android";
    }

    @PluginMethod
    public void isAccessibilityEnabled(PluginCall call) {
        boolean connected = JarvisAccessibilityService.isConnected(getContext());
        JSObject ret = new JSObject();
        ret.put("enabled", connected);
        ret.put("message", connected ? "JARVIS Screen Control is active." : "JARVIS Screen Control is not enabled.");
        call.resolve(ret);
    }

    @PluginMethod
    public void openAccessibilitySettings(PluginCall call) {
        try {
            Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
            resolveSuccess(call, "Opened Android Accessibility Settings. Enable JARVIS Screen Control.");
        } catch (Exception e) {
            resolveFailure(call, "Could not open Accessibility Settings: " + e.getMessage());
        }
    }

    @PluginMethod
    public void isCallPermissionGranted(PluginCall call) {
        boolean granted = getPermissionState("callPhone") == PermissionState.GRANTED;
        JSObject ret = new JSObject();
        ret.put("granted", granted);
        ret.put("message", granted ? "Direct calling permission is granted." : "Direct calling permission is not granted yet.");
        call.resolve(ret);
    }

    @PluginMethod
    public void requestCallPermission(PluginCall call) {
        if (getPermissionState("callPhone") == PermissionState.GRANTED) {
            JSObject ret = new JSObject();
            ret.put("success", true);
            ret.put("granted", true);
            ret.put("message", "Direct calling permission is already granted.");
            call.resolve(ret);
            return;
        }
        requestPermissionForAlias("callPhone", call, "requestCallPermsOnlyCallback");
    }

    @PermissionCallback
    private void requestCallPermsOnlyCallback(PluginCall call) {
        boolean granted = getPermissionState("callPhone") == PermissionState.GRANTED;
        JSObject ret = new JSObject();
        ret.put("success", granted);
        ret.put("granted", granted);
        ret.put("message", granted ? "Direct calling permission granted." : "Direct calling permission denied.");
        call.resolve(ret);
    }

    @PluginMethod
    public void isContactsPermissionGranted(PluginCall call) {
        boolean granted = getPermissionState("contacts") == PermissionState.GRANTED;
        JSObject ret = new JSObject();
        ret.put("granted", granted);
        ret.put("message", granted ? "Contacts permission is granted." : "Contacts permission is not granted yet.");
        call.resolve(ret);
    }

    @PluginMethod
    public void requestContactsPermission(PluginCall call) {
        if (getPermissionState("contacts") == PermissionState.GRANTED) {
            JSObject ret = new JSObject();
            ret.put("success", true);
            ret.put("granted", true);
            ret.put("message", "Contacts permission is already granted.");
            call.resolve(ret);
            return;
        }
        requestPermissionForAlias("contacts", call, "requestContactsPermsCallback");
    }

    @PermissionCallback
    private void requestContactsPermsCallback(PluginCall call) {
        boolean granted = getPermissionState("contacts") == PermissionState.GRANTED;
        JSObject ret = new JSObject();
        ret.put("success", granted);
        ret.put("granted", granted);
        ret.put("message", granted ? "Contacts permission granted." : "Contacts permission denied.");
        call.resolve(ret);
    }

    private void startSettingsIntentSafely(Context ctx, Intent primary, Intent fallback) {
        if (primary != null) {
            try {
                primary.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(primary);
                return;
            } catch (Exception ignored) {
            }
        }
        if (fallback != null) {
            try {
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(fallback);
                return;
            } catch (Exception ignored) {
            }
        }
        try {
            Intent appDetails = new Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + ctx.getPackageName())
            );
            appDetails.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(appDetails);
        } catch (Exception ignored) {
            Intent genericSettings = new Intent(Settings.ACTION_SETTINGS);
            genericSettings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(genericSettings);
        }
    }

    @PluginMethod
    public void openOverlaySettings(PluginCall call) {
        try {
            Context ctx = getContext();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(ctx)) {
                Intent primary = new Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + ctx.getPackageName())
                );
                Intent fallback = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
                startSettingsIntentSafely(ctx, primary, fallback);
                resolveSuccess(call, "Opened Display Over Other Apps permission screen.");
                return;
            }
            resolveSuccess(call, "Display Over Other Apps permission already granted.");
        } catch (Exception e) {
            resolveFailure(call, "Could not open Overlay settings: " + e.getMessage());
        }
    }

    @PluginMethod
    public void openDndPolicySettings(PluginCall call) {
        try {
            Context ctx = getContext();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Intent primary = new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS);
                Intent fallback = new Intent(Settings.ACTION_SOUND_SETTINGS);
                startSettingsIntentSafely(ctx, primary, fallback);
                resolveSuccess(call, "Opened Do Not Disturb access settings.");
                return;
            }
            resolveSuccess(call, "Do Not Disturb policy access is already available.");
        } catch (Exception e) {
            resolveFailure(call, "Could not open DND settings: " + e.getMessage());
        }
    }

    @PluginMethod
    public void openWriteSettingsPermission(PluginCall call) {
        try {
            Context ctx = getContext();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.System.canWrite(ctx)) {
                Intent primary = new Intent(
                    Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:" + ctx.getPackageName())
                );
                Intent fallback = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS);
                startSettingsIntentSafely(ctx, primary, fallback);
                resolveSuccess(call, "Opened Modify System Settings permission screen.");
                return;
            }
            resolveSuccess(call, "Modify System Settings permission already granted.");
        } catch (Exception e) {
            resolveFailure(call, "Could not open Write Settings permission: " + e.getMessage());
        }
    }

    @PluginMethod
    public void requestMicrophonePermission(PluginCall call) {
        Context ctx = getContext();
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            JSObject ret = new JSObject();
            ret.put("success", true);
            ret.put("granted", true);
            ret.put("message", "Microphone permission is already granted.");
            call.resolve(ret);
            return;
        }
        requestPermissionForAlias("microphone", call, "requestMicrophonePermsCallback");
    }

    @PermissionCallback
    private void requestMicrophonePermsCallback(PluginCall call) {
        Context ctx = getContext();
        boolean granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        if (granted && JarvisVoiceService.isKeepAliveRequested() && !JarvisVoiceService.isServiceRunning()) {
            try {
                Intent startIntent = JarvisVoiceService.buildPendingStartIntent(ctx);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(startIntent);
                } else {
                    ctx.startService(startIntent);
                }
            } catch (Exception ignored) {
            }
        }
        JSObject ret = new JSObject();
        ret.put("success", granted);
        ret.put("granted", granted);
        ret.put("message", granted ? "Microphone permission granted." : "Microphone permission denied.");
        call.resolve(ret);
    }

    @PluginMethod
    public void requestCameraPermission(PluginCall call) {
        Context ctx = getContext();
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            JSObject ret = new JSObject();
            ret.put("success", true);
            ret.put("granted", true);
            ret.put("message", "Camera permission is already granted.");
            call.resolve(ret);
            return;
        }
        requestPermissionForAlias("camera", call, "requestCameraPermsCallback");
    }

    @PermissionCallback
    private void requestCameraPermsCallback(PluginCall call) {
        boolean granted = ContextCompat.checkSelfPermission(getContext(), Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
        JSObject ret = new JSObject();
        ret.put("success", granted);
        ret.put("granted", granted);
        ret.put("message", granted ? "Camera permission granted." : "Camera permission denied.");
        call.resolve(ret);
    }

    @PluginMethod
    public void requestNotificationPermission(PluginCall call) {
        Context ctx = getContext();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED) {
                JSObject ret = new JSObject();
                ret.put("success", true);
                ret.put("granted", true);
                ret.put("message", "Notifications permission is already granted.");
                call.resolve(ret);
                return;
            }
            requestPermissionForAlias("notifications", call, "requestNotificationsPermsCallback");
            return;
        }
        try {
            Intent intent = new Intent();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                intent.setAction(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                intent.putExtra(Settings.EXTRA_APP_PACKAGE, ctx.getPackageName());
            } else {
                intent.setAction(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.parse("package:" + ctx.getPackageName()));
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            JSObject ret = new JSObject();
            ret.put("success", true);
            ret.put("granted", true);
            ret.put("message", "Opened Notification Settings.");
            call.resolve(ret);
        } catch (Exception e) {
            resolveFailure(call, "Could not open Notification settings: " + e.getMessage());
        }
    }

    @PermissionCallback
    private void requestNotificationsPermsCallback(PluginCall call) {
        boolean granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || ContextCompat.checkSelfPermission(getContext(), Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED;
        JSObject ret = new JSObject();
        ret.put("success", granted);
        ret.put("granted", granted);
        ret.put("message", granted ? "Notification permission granted." : "Notification permission denied.");
        call.resolve(ret);
    }

    @PluginMethod
    public void openOemAutoStartSettings(PluginCall call) {
        Context ctx = getContext();
        String pkg = ctx.getPackageName();
        android.content.ComponentName[] oemComponents = new android.content.ComponentName[]{
            // Xiaomi MIUI / HyperOS
            new android.content.ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            new android.content.ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"),
            // OPPO / Realme / OnePlus ColorOS & OxygenOS
            new android.content.ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            new android.content.ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
            new android.content.ComponentName("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"),
            new android.content.ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
            // Vivo / iQOO FuntouchOS & OriginOS
            new android.content.ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            new android.content.ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            // Samsung OneUI Device Care
            new android.content.ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
            new android.content.ComponentName("com.samsung.android.sm", "com.samsung.android.sm.battery.ui.BatteryActivity"),
            // ASUS / Huawei
            new android.content.ComponentName("com.asus.mobilemanager", "com.asus.mobilemanager.autostart.AutoStartActivity"),
            new android.content.ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
        };

        for (android.content.ComponentName cn : oemComponents) {
            try {
                Intent oemIntent = new Intent();
                oemIntent.setComponent(cn);
                oemIntent.putExtra("package_name", pkg);
                oemIntent.putExtra("pkg_name", pkg);
                oemIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (oemIntent.resolveActivity(ctx.getPackageManager()) != null) {
                    ctx.startActivity(oemIntent);
                    resolveSuccess(call, "Opened OEM Background Autostart & Battery Protection settings.");
                    return;
                }
            } catch (Exception ignored) {
            }
        }

        // Universal fallback: App Info screen where user can set Battery -> Unrestricted
        try {
            Intent appDetails = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            appDetails.setData(Uri.parse("package:" + pkg));
            appDetails.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(appDetails);
            resolveSuccess(call, "Opened App Settings (Set Battery to Unrestricted).");
        } catch (Exception e) {
            resolveFailure(call, "Could not open App Settings: " + e.getMessage());
        }
    }

    // =========================================================================
    // Native Android Screen Sharing & Real-Time Screen Vision
    // =========================================================================

    @PluginMethod
    public void startScreenShare(PluginCall call) {
        String mode = call.getString("mode", "auto").trim().toLowerCase(Locale.ROOT);
        long intervalMs = Math.max(800L, Math.min(5000L, call.getInt("intervalMs", 1400)));

        // 1. If MediaProjection service is already streaming, keep using it
        if (JarvisScreenShareService.isRunning()) {
            JSObject ret = new JSObject();
            ret.put("success", true);
            ret.put("active", true);
            ret.put("mode", "media_projection");
            ret.put("message", "Native live screen sharing is already active.");
            call.resolve(ret);
            return;
        }

        // 2. Zero-popup Android 11+ Accessibility Screen Vision when requested or in "auto" mode
        JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
        if (!"media_projection".equals(mode) &&
            acc != null &&
            JarvisAccessibilityService.canTakeNativeAccessibilityScreenshot()) {
            boolean started = acc.startAccessibilityScreenStream(
                Math.max(1200L, intervalMs),
                (b64, w, h, pkg, ts) -> {
                    JSObject payload = new JSObject();
                    payload.put("imageBase64", b64);
                    payload.put("screenWidth", w);
                    payload.put("screenHeight", h);
                    payload.put("packageName", pkg);
                    payload.put("timestampMs", ts);
                    payload.put("mode", "accessibility");
                    notifyListeners("nativeScreenFrame", payload, false);
                }
            );
            if (started) {
                Context ctx = getContext();
                boolean hasMicPerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
                        == PackageManager.PERMISSION_GRANTED;
                if (!JarvisVoiceService.isServiceRunning() && hasMicPerm) {
                    try {
                        JarvisVoiceService.setKeepAliveRequested(true);
                        JarvisVoiceService.rememberRequestedConfig(
                            false,
                            "",
                            "Live Screen Vision active in background"
                        );
                        Intent keepAliveIntent = new Intent(ctx, JarvisVoiceService.class);
                        keepAliveIntent.setAction(JarvisVoiceService.ACTION_START);
                        keepAliveIntent.putExtra("status", "Live Screen Vision active in background");
                        keepAliveIntent.putExtra("nativeListen", false);
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            ctx.startForegroundService(keepAliveIntent);
                        } else {
                            ctx.startService(keepAliveIntent);
                        }
                    } catch (Exception ignored) {
                    }
                }

                JSObject stateEvt = new JSObject();
                stateEvt.put("active", true);
                stateEvt.put("mode", "accessibility");
                stateEvt.put("message", "Live Screen Vision active via Android Accessibility.");
                notifyListeners("nativeScreenShareState", stateEvt, true);

                JSObject ret = new JSObject();
                ret.put("success", true);
                ret.put("active", true);
                ret.put("mode", "accessibility");
                ret.put("message", "Live Screen Vision active.");
                call.resolve(ret);
                return;
            }
        }

        // 3. Full native Android MediaProjection consent flow (works across all Android versions 6-15)
        try {
            MediaProjectionManager mpm =
                (MediaProjectionManager) getContext().getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm == null) {
                resolveFailure(call, "Android MediaProjection service is unavailable on this device.");
                return;
            }
            pendingScreenShareIntervalMs = intervalMs;
            Intent captureIntent = mpm.createScreenCaptureIntent();
            startActivityForResult(call, captureIntent, "handleScreenSharePermissionResult");
        } catch (Exception e) {
            resolveFailure(call, "Failed to request screen sharing permission: " + e.getMessage());
        }
    }

    @ActivityCallback
    private void handleScreenSharePermissionResult(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result == null || result.getResultCode() != Activity.RESULT_OK || result.getData() == null) {
            JSObject ret = new JSObject();
            ret.put("success", false);
            ret.put("active", false);
            ret.put("mode", "none");
            ret.put("message", "Screen sharing permission was cancelled.");
            call.resolve(ret);
            return;
        }

        try {
            // Stop accessibility loop if running so we don't duplicate frames
            JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
            if (acc != null) {
                acc.stopAccessibilityScreenStream();
            }

            Context ctx = getContext();
            Intent svcIntent = new Intent(ctx, JarvisScreenShareService.class);
            svcIntent.setAction(JarvisScreenShareService.ACTION_START);
            svcIntent.putExtra(JarvisScreenShareService.EXTRA_RESULT_CODE, result.getResultCode());
            svcIntent.putExtra(JarvisScreenShareService.EXTRA_RESULT_DATA, result.getData());
            svcIntent.putExtra(JarvisScreenShareService.EXTRA_INTERVAL_MS, pendingScreenShareIntervalMs);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(svcIntent);
            } else {
                ctx.startService(svcIntent);
            }

            JSObject ret = new JSObject();
            ret.put("success", true);
            ret.put("active", true);
            ret.put("mode", "media_projection");
            ret.put("message", "Native live screen sharing started.");
            call.resolve(ret);
        } catch (Exception e) {
            resolveFailure(call, "Could not start screen sharing service: " + e.getMessage());
        }
    }

    @PluginMethod
    public void stopScreenShare(PluginCall call) {
        try {
            JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
            if (acc != null) {
                acc.stopAccessibilityScreenStream();
            }
            if (JarvisScreenShareService.isRunning()) {
                Context ctx = getContext();
                Intent stopIntent = new Intent(ctx, JarvisScreenShareService.class);
                stopIntent.setAction(JarvisScreenShareService.ACTION_STOP);
                ctx.startService(stopIntent);
            }
            JSObject stateEvt = new JSObject();
            stateEvt.put("active", false);
            stateEvt.put("mode", "none");
            stateEvt.put("message", "Screen sharing stopped.");
            notifyListeners("nativeScreenShareState", stateEvt, true);

            JSObject ret = new JSObject();
            ret.put("success", true);
            ret.put("active", false);
            ret.put("mode", "none");
            ret.put("message", "Screen sharing stopped.");
            call.resolve(ret);
        } catch (Exception e) {
            resolveFailure(call, "Failed to stop screen sharing: " + e.getMessage());
        }
    }

    @PluginMethod
    public void getScreenShareStatus(PluginCall call) {
        JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
        boolean mpRunning = JarvisScreenShareService.isRunning();
        boolean accRunning = acc != null && acc.isAccessibilityStreamActive();
        JSObject ret = new JSObject();
        ret.put("active", mpRunning || accRunning);
        ret.put("mode", mpRunning ? "media_projection" : (accRunning ? "accessibility" : "none"));
        ret.put("canAccessibilityScreenshot", JarvisAccessibilityService.canTakeNativeAccessibilityScreenshot());
        call.resolve(ret);
    }

    @PluginMethod
    public void captureScreen(PluginCall call) {
        // 1. Check MediaProjection cached frame first (instant, works even without Accessibility)
        String mpFrame = JarvisScreenShareService.getLatestFrameBase64(2500L);
        JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
        String pkg = acc != null ? acc.getForegroundPackageName() : "";
        if (mpFrame != null && !mpFrame.isEmpty()) {
            JSObject ret = new JSObject();
            ret.put("success", true);
            ret.put("imageBase64", mpFrame);
            ret.put("screenWidth", JarvisScreenShareService.getLatestScreenWidth());
            ret.put("screenHeight", JarvisScreenShareService.getLatestScreenHeight());
            ret.put("packageName", pkg);
            ret.put("mode", "media_projection");
            ret.put("message", "Captured live screen frame.");
            call.resolve(ret);
            return;
        }

        // 2. Fallback to Android 11+ Accessibility zero-popup screenshot
        if (acc == null) {
            resolveFailure(call, "Enable JARVIS Screen Control or start Screen Share to see the screen.");
            return;
        }

        acc.captureScreenshotBase64((b64, w, h, err) -> {
            if (b64 != null && !b64.isEmpty()) {
                JSObject ret = new JSObject();
                ret.put("success", true);
                ret.put("imageBase64", b64);
                ret.put("screenWidth", w);
                ret.put("screenHeight", h);
                ret.put("packageName", acc.getForegroundPackageName());
                ret.put("mode", "accessibility");
                ret.put("message", "Captured live screen frame.");
                call.resolve(ret);
            } else {
                resolveFailure(call, err != null ? err : "Could not capture screen.");
            }
        });
    }

    @PluginMethod
    public void inspectScreen(PluginCall call) {
        boolean includeScreenshot = Boolean.TRUE.equals(call.getBoolean("includeScreenshot", true));
        boolean forceFresh = Boolean.TRUE.equals(call.getBoolean("forceFresh", false));
        JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();

        if (acc == null) {
            // Even if Accessibility is off, still return MediaProjection screenshot if active
            String mpFrame = JarvisScreenShareService.getLatestFrameBase64(forceFresh ? 650L : 2500L);
            if (includeScreenshot && mpFrame != null && !mpFrame.isEmpty()) {
                JSObject ret = new JSObject();
                ret.put("success", true);
                ret.put("packageName", "");
                ret.put("screenWidth", JarvisScreenShareService.getLatestScreenWidth());
                ret.put("screenHeight", JarvisScreenShareService.getLatestScreenHeight());
                ret.put("elements", new JSArray());
                ret.put("imageBase64", mpFrame);
                ret.put("message", "Captured screen image (enable Screen Control Accessibility for clickable UI coordinates).");
                call.resolve(ret);
                return;
            }
            resolveFailure(call, "JARVIS Screen Control Accessibility Service is not enabled.");
            return;
        }

        bgExecutor.execute(() -> {
            try {
                JarvisAccessibilityService.ScreenSnapshot snap = acc.inspectCurrentScreen();
                JSArray arr = new JSArray();
                for (JarvisAccessibilityService.InspectedElement el : snap.elements) {
                    JSObject obj = new JSObject();
                    obj.put("index", el.index);
                    if (!el.text.isEmpty()) obj.put("text", el.text);
                    if (!el.desc.isEmpty()) obj.put("desc", el.desc);
                    if (!el.id.isEmpty()) obj.put("id", el.id);
                    obj.put("role", el.role);
                    obj.put("clickable", el.clickable);
                    obj.put("editable", el.editable);
                    if (el.scrollable) obj.put("scrollable", true);
                    if (el.checked) obj.put("checked", true);
                    if (el.focused) obj.put("focused", true);
                    obj.put("cx", el.cx);
                    obj.put("cy", el.cy);
                    JSArray b = new JSArray();
                    b.put(el.left);
                    b.put(el.top);
                    b.put(el.right);
                    b.put(el.bottom);
                    obj.put("bounds", b);
                    arr.put(obj);
                }

                JSObject ret = new JSObject();
                ret.put("success", true);
                ret.put("packageName", snap.packageName);
                ret.put("screenWidth", snap.screenWidth);
                ret.put("screenHeight", snap.screenHeight);
                ret.put("elementCount", snap.elements.size());
                ret.put("elements", arr);
                ret.put("message", "Inspected " + snap.elements.size() + " visible UI elements on " +
                    (snap.packageName.isEmpty() ? "current screen" : snap.packageName) + ".");

                if (!includeScreenshot) {
                    call.resolve(ret);
                    return;
                }

                acc.captureScreenshotBase64(forceFresh, (b64, w, h, err) -> {
                    if (b64 != null && !b64.isEmpty()) {
                        ret.put("imageBase64", b64);
                    }
                    call.resolve(ret);
                });
            } catch (Exception e) {
                resolveFailure(call, "Failed to inspect screen: " + e.getMessage());
            }
        });
    }

    // =========================================================================
    // Native Android Phonebook Contacts Search & List
    // =========================================================================

    private static class NativePhoneContact {
        final String id;
        final String displayName;
        final List<String> phones = new ArrayList<>();
        int matchScore = 0;

        NativePhoneContact(String id, String displayName) {
            this.id = id;
            this.displayName = displayName;
        }
    }

    private List<NativePhoneContact> loadPhonebookSnapshotCached() {
        long now = android.os.SystemClock.elapsedRealtime();
        synchronized (phonebookLock) {
            if (cachedPhonebook != null && (now - cachedPhonebookAtMs) < PHONEBOOK_CACHE_TTL_MS) {
                return cachedPhonebook;
            }
        }

        Map<String, NativePhoneContact> byId = new LinkedHashMap<>();
        ContentResolver resolver = getContext().getContentResolver();
        String[] projection = new String[]{
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        };
        Cursor cursor = null;
        try {
            cursor = resolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            );
            if (cursor == null) return Collections.emptyList();

            int idCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID);
            int nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME);
            int numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER);

            while (cursor.moveToNext()) {
                String id = idCol >= 0 ? cursor.getString(idCol) : null;
                String name = nameCol >= 0 ? cursor.getString(nameCol) : null;
                String num = numCol >= 0 ? cursor.getString(numCol) : null;
                if (id == null || num == null) continue;
                String cleanNum = num.trim();
                if (cleanNum.isEmpty()) continue;
                String displayName = (name != null && !name.trim().isEmpty()) ? name.trim() : cleanNum;

                NativePhoneContact existing = byId.get(id);
                if (existing == null) {
                    existing = new NativePhoneContact(id, displayName);
                    byId.put(id, existing);
                }

                String normNew = cleanNum.replaceAll("[^0-9]", "");
                boolean alreadyHasPhone = false;
                for (String p : existing.phones) {
                    if (p.replaceAll("[^0-9]", "").equals(normNew)) {
                        alreadyHasPhone = true;
                        break;
                    }
                }
                if (!alreadyHasPhone) {
                    existing.phones.add(cleanNum);
                }
            }
        } catch (Exception ignored) {
            return Collections.emptyList();
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Exception ignored) {
                }
            }
        }

        List<NativePhoneContact> snapshot = Collections.unmodifiableList(new ArrayList<>(byId.values()));
        synchronized (phonebookLock) {
            cachedPhonebook = snapshot;
            cachedPhonebookAtMs = android.os.SystemClock.elapsedRealtime();
        }
        return snapshot;
    }

    private List<NativePhoneContact> queryAndroidPhonebook(String rawQuery, int limit) {
        if (getPermissionState("contacts") != PermissionState.GRANTED) {
            return Collections.emptyList();
        }
        List<NativePhoneContact> snapshot = loadPhonebookSnapshotCached();
        if (snapshot.isEmpty()) {
            return Collections.emptyList();
        }

        int cap = Math.max(1, Math.min(500, limit));
        String needleNorm = normalizeContactText(rawQuery);
        String digitsNeedle = rawQuery != null ? rawQuery.replaceAll("[^0-9]", "") : "";
        boolean hasQuery = !needleNorm.isEmpty() || digitsNeedle.length() >= 3;

        if (!hasQuery) {
            return snapshot.size() > cap ? snapshot.subList(0, cap) : snapshot;
        }

        String[] qTokens = needleNorm.isEmpty() ? new String[0] : needleNorm.split("\\s+");
        List<NativePhoneContact> matches = new ArrayList<>();
        for (NativePhoneContact entry : snapshot) {
            int bestScore = 0;
            for (String phone : entry.phones) {
                int s = scoreNativeContactMatch(entry.displayName, phone, needleNorm, qTokens, digitsNeedle);
                if (s > bestScore) bestScore = s;
            }
            if (bestScore >= 62) {
                NativePhoneContact copy = new NativePhoneContact(entry.id, entry.displayName);
                copy.phones.addAll(entry.phones);
                copy.matchScore = bestScore;
                matches.add(copy);
            }
        }

        Collections.sort(matches, (a, b) -> {
            int cmp = Integer.compare(b.matchScore, a.matchScore);
            if (cmp != 0) return cmp;
            return a.displayName.compareToIgnoreCase(b.displayName);
        });
        return matches.size() > cap ? matches.subList(0, cap) : matches;
    }

    private String normalizeContactText(String raw) {
        if (raw == null) return "";
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        lower = lower.replaceAll("[^a-z0-9\\s]", " ");
        return lower.replaceAll("\\s+", " ").trim();
    }

    private String toIndicSoftKey(String rawToken) {
        String s = rawToken.replaceAll("[^a-z]", "");
        if (s.isEmpty()) return "";
        s = s.replaceAll("chh?", "X");
        s = s.replace("ksh", "ks").replace("x", "ks");
        s = s.replace("sh", "s");
        s = s.replace("ph", "f");
        s = s.replace("bh", "b");
        s = s.replace("kh", "k");
        s = s.replace("gh", "g");
        s = s.replace("jh", "j");
        s = s.replace("th", "t");
        s = s.replace("dh", "d");
        s = s.replace("rh", "r");
        s = s.replace("ck", "k").replace("q", "k");
        s = s.replaceAll("c(?=[eiy])", "s").replace("c", "k");
        s = s.replace("X", "c");
        s = s.replaceAll("[vw]", "b");
        s = s.replace("z", "j");
        s = s.replaceAll("([a-z])h", "$1");
        s = collapseDuplicateChars(s);
        s = s.replaceAll("[aou]+", "a").replaceAll("[eiy]+", "i");
        return collapseDuplicateChars(s);
    }

    private String toConsonantKey(String softKey) {
        if (softKey == null || softKey.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < softKey.length(); i++) {
            char ch = softKey.charAt(i);
            boolean isVowel = (ch == 'a' || ch == 'i');
            if (i == 0 && isVowel) {
                sb.append('a');
            } else if (!isVowel) {
                sb.append(ch);
            }
        }
        return collapseDuplicateChars(sb.toString());
    }

    private String collapseDuplicateChars(String input) {
        if (input == null || input.length() <= 1) return input == null ? "" : input;
        StringBuilder sb = new StringBuilder(input.length());
        char prev = 0;
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (i == 0 || ch != prev) {
                sb.append(ch);
                prev = ch;
            }
        }
        return sb.toString();
    }

    private int damerauLevenshtein(String a, String b) {
        if (a.equals(b)) return 0;
        int la = a.length();
        int lb = b.length();
        if (la == 0) return lb;
        if (lb == 0) return la;
        int[][] dp = new int[la + 1][lb + 1];
        for (int i = 0; i <= la; i++) dp[i][0] = i;
        for (int j = 0; j <= lb; j++) dp[0][j] = j;
        for (int i = 1; i <= la; i++) {
            for (int j = 1; j <= lb; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                int val = Math.min(Math.min(dp[i - 1][j] + 1, dp[i][j - 1] + 1), dp[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    val = Math.min(val, dp[i - 2][j - 2] + 1);
                }
                dp[i][j] = val;
            }
        }
        return dp[la][lb];
    }

    private double normalizedSimilarity(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return 0.0;
        if (a.equals(b)) return 1.0;
        int maxLen = Math.max(a.length(), b.length());
        return Math.max(0.0, 1.0 - ((double) damerauLevenshtein(a, b) / (double) maxLen));
    }

    private int scoreNativeTokenPair(String qTok, String cTok) {
        if (qTok.isEmpty() || cTok.isEmpty()) return 0;
        if (qTok.equals(cTok)) return 96;
        if (qTok.length() >= 2 && cTok.startsWith(qTok)) {
            return (int) Math.round(82.0 + ((double) qTok.length() / (double) cTok.length()) * 11.0);
        }
        if (cTok.length() >= 3 && qTok.startsWith(cTok)) {
            double ratio = (double) cTok.length() / (double) qTok.length();
            if (ratio >= 0.6) return (int) Math.round(74.0 + ratio * 12.0);
        }

        String qSoft = toIndicSoftKey(qTok);
        String cSoft = toIndicSoftKey(cTok);
        String qCons = toConsonantKey(qSoft);
        String cCons = toConsonantKey(cSoft);
        double rawSim = normalizedSimilarity(qTok, cTok);
        double softSim = normalizedSimilarity(qSoft, cSoft);
        double consSim = normalizedSimilarity(qCons, cCons);

        if (qSoft.length() >= 3 && qSoft.equals(cSoft)) {
            return Math.min(93, (int) Math.round(87.0 + rawSim * 6.0));
        }
        if (qCons.length() >= 3 && qCons.equals(cCons) && softSim >= 0.6) {
            return Math.min(90, (int) Math.round(81.0 + softSim * 8.0));
        }
        if (qCons.length() == 2 && qCons.equals(cCons)
                && !qSoft.isEmpty() && !cSoft.isEmpty() && qSoft.charAt(0) == cSoft.charAt(0)
                && softSim >= 0.72) {
            return Math.min(86, (int) Math.round(74.0 + softSim * 12.0));
        }
        if (qSoft.length() >= 3 && cSoft.length() >= 3 && (cSoft.startsWith(qSoft) || qSoft.startsWith(cSoft))) {
            double ratio = (double) Math.min(qSoft.length(), cSoft.length()) / (double) Math.max(qSoft.length(), cSoft.length());
            if (ratio >= 0.65) return (int) Math.round(72.0 + ratio * 12.0);
        }
        int softDist = damerauLevenshtein(qSoft, cSoft);
        int consDist = damerauLevenshtein(qCons, cCons);
        if (qSoft.length() >= 4 && cSoft.length() >= 4 && softDist <= 1 && consDist <= 1
                && qSoft.charAt(0) == cSoft.charAt(0)) {
            return Math.min(84, (int) Math.round(74.0 + Math.max(softSim, consSim) * 10.0));
        }
        int rawDist = damerauLevenshtein(qTok, cTok);
        int maxDist = qTok.length() >= 7 ? 2 : (qTok.length() >= 4 ? 1 : 0);
        if (maxDist > 0 && rawDist <= maxDist && rawSim >= 0.66) {
            return (int) Math.round(64.0 + rawSim * 18.0);
        }
        if (qTok.length() >= 5 && cTok.length() >= 5 && !qSoft.isEmpty() && !cSoft.isEmpty()
                && qSoft.charAt(0) == cSoft.charAt(0) && softSim >= 0.72 && consSim >= 0.7) {
            return (int) Math.round(62.0 + ((softSim + consSim) / 2.0) * 18.0);
        }
        if (qTok.length() >= 3 && cTok.contains(qTok)) {
            return 64;
        }
        return 0;
    }

    private int scoreNativeContactMatch(
            String displayName,
            String cleanNum,
            String needleNorm,
            String[] qTokens,
            String digitsNeedle
    ) {
        String numDigits = cleanNum.replaceAll("[^0-9]", "");
        if (digitsNeedle.length() >= 3 && numDigits.contains(digitsNeedle)) {
            return 95;
        }
        String nameNorm = normalizeContactText(displayName);
        if (needleNorm.isEmpty() || nameNorm.isEmpty()) return 0;
        if (nameNorm.equals(needleNorm)) return 98;
        if (needleNorm.length() >= 2 && nameNorm.startsWith(needleNorm)) return 91;

        String[] cTokens = nameNorm.split("\\s+");
        int best = 0;
        if (qTokens.length == 1) {
            String qt = qTokens[0];
            for (int i = 0; i < cTokens.length; i++) {
                int s = scoreNativeTokenPair(qt, cTokens[i]);
                if (s > 0 && i == 0) s = Math.min(97, s + 2);
                if (s > best) best = s;
            }
            if (cTokens.length > 1) {
                String joined = nameNorm.replace(" ", "");
                best = Math.max(best, scoreNativeTokenPair(qt, joined));
            }
        } else if (qTokens.length > 1) {
            int sum = 0;
            int matched = 0;
            for (String qt : qTokens) {
                int tokBest = 0;
                for (String ct : cTokens) {
                    int s = scoreNativeTokenPair(qt, ct);
                    if (s > tokBest) tokBest = s;
                }
                if (tokBest >= 62) {
                    matched++;
                    sum += tokBest;
                }
            }
            if (matched > 0) {
                double coverage = (double) matched / (double) qTokens.length;
                double avg = (double) sum / (double) matched;
                best = (int) Math.round(avg * (0.45 + 0.55 * coverage));
            }
            String joinedQ = needleNorm.replace(" ", "");
            for (String ct : cTokens) {
                best = Math.max(best, scoreNativeTokenPair(joinedQ, ct));
            }
        }
        return best;
    }

    private NativePhoneContact pickClearPhonebookWinner(List<NativePhoneContact> matches) {
        if (matches == null || matches.isEmpty()) return null;
        NativePhoneContact top = matches.get(0);
        if (matches.size() == 1) {
            return top.matchScore >= 72 ? top : null;
        }
        NativePhoneContact second = matches.get(1);
        if (top.matchScore >= 95 && second.matchScore < 95) {
            return top;
        }
        if (top.matchScore >= 78 && (top.matchScore - second.matchScore) >= 12) {
            return top;
        }
        return null;
    }

    @PluginMethod
    public void searchDeviceContacts(PluginCall call) {
        if (getPermissionState("contacts") != PermissionState.GRANTED) {
            requestPermissionForAlias("contacts", call, "searchDeviceContactsPermsCallback");
            return;
        }
        executeSearchDeviceContacts(call);
    }

    @PermissionCallback
    private void searchDeviceContactsPermsCallback(PluginCall call) {
        if (getPermissionState("contacts") != PermissionState.GRANTED) {
            JSObject ret = new JSObject();
            ret.put("success", false);
            ret.put("permissionRequired", true);
            ret.put("contacts", new JSArray());
            ret.put("message", "Contacts permission was denied.");
            call.resolve(ret);
            return;
        }
        executeSearchDeviceContacts(call);
    }

    private void executeSearchDeviceContacts(PluginCall call) {
        String query = call.getString("query", "").trim();
        int limit = call.getInt("limit", 15);
        bgExecutor.execute(() -> {
            List<NativePhoneContact> matches = queryAndroidPhonebook(query, limit);
            JSArray arr = new JSArray();
            for (NativePhoneContact c : matches) {
                JSObject item = new JSObject();
                item.put("id", c.id);
                item.put("displayName", c.displayName);
                JSArray phones = new JSArray();
                for (String p : c.phones) phones.put(p);
                item.put("phones", phones);
                arr.put(item);
            }

            JSObject ret = new JSObject();
            ret.put("success", true);
            ret.put("count", matches.size());
            ret.put("contacts", arr);
            ret.put("message", "Found " + matches.size() + " phonebook contact(s).");
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void listDeviceContacts(PluginCall call) {
        if (getPermissionState("contacts") != PermissionState.GRANTED) {
            requestPermissionForAlias("contacts", call, "listDeviceContactsPermsCallback");
            return;
        }
        executeListDeviceContacts(call);
    }

    @PermissionCallback
    private void listDeviceContactsPermsCallback(PluginCall call) {
        if (getPermissionState("contacts") != PermissionState.GRANTED) {
            JSObject ret = new JSObject();
            ret.put("success", false);
            ret.put("permissionRequired", true);
            ret.put("contacts", new JSArray());
            ret.put("message", "Contacts permission was denied.");
            call.resolve(ret);
            return;
        }
        executeListDeviceContacts(call);
    }

    private void executeListDeviceContacts(PluginCall call) {
        int limit = call.getInt("limit", 50);
        bgExecutor.execute(() -> {
            List<NativePhoneContact> list = queryAndroidPhonebook("", limit);
            JSArray arr = new JSArray();
            for (NativePhoneContact c : list) {
                JSObject item = new JSObject();
                item.put("id", c.id);
                item.put("displayName", c.displayName);
                JSArray phones = new JSArray();
                for (String p : c.phones) phones.put(p);
                item.put("phones", phones);
                arr.put(item);
            }

            JSObject ret = new JSObject();
            ret.put("success", true);
            ret.put("count", list.size());
            ret.put("contacts", arr);
            ret.put("message", "Loaded " + list.size() + " phonebook contact(s).");
            call.resolve(ret);
        });
    }

    // =========================================================================
    // Hands-Free Background Voice Service
    // =========================================================================

    @PluginMethod
    public void setHandsFreeBackgroundService(PluginCall call) {
        Boolean enabled = call.getBoolean("enabled", true);
        Boolean nativeListen = call.getBoolean("nativeListen", true);
        Boolean continuousConversation = call.getBoolean("continuousConversation", true);
        String languageTag = call.getString("languageTag", "");
        String status = call.getString("status", "All-Time Listening active — no wake word needed");
        Context ctx = getContext();
        try {
            Intent serviceIntent = new Intent(ctx, JarvisVoiceService.class);
            if (Boolean.TRUE.equals(enabled)) {
                boolean wantNativeListen = Boolean.TRUE.equals(nativeListen);
                JarvisVoiceService.setKeepAliveRequested(true);
                JarvisVoiceService.rememberRequestedConfig(wantNativeListen, languageTag, status);

                // Android 14+ (API 34+) throws SecurityException if a microphone-typed FGS starts
                // before RECORD_AUDIO is granted. Defer cleanly; MainActivity.onRequestPermissionsResult
                // auto-starts JarvisVoiceService the instant the user taps Allow.
                boolean hasMicPermission = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
                        == PackageManager.PERMISSION_GRANTED;
                if (!hasMicPermission) {
                    JSObject ret = new JSObject();
                    ret.put("success", true);
                    ret.put("running", false);
                    ret.put("pendingPermission", true);
                    ret.put("message", "Waiting for microphone permission to start background listening.");
                    call.resolve(ret);
                    return;
                }

                serviceIntent.setAction(JarvisVoiceService.ACTION_START);
                serviceIntent.putExtra("status", status);
                serviceIntent.putExtra("nativeListen", wantNativeListen);
                serviceIntent.putExtra("continuousConversation", Boolean.TRUE.equals(continuousConversation));
                if (languageTag != null && !languageTag.trim().isEmpty()) {
                    serviceIntent.putExtra("languageTag", languageTag.trim());
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(serviceIntent);
                } else {
                    ctx.startService(serviceIntent);
                }
                JSObject ret = new JSObject();
                ret.put("success", true);
                ret.put("running", true);
                ret.put("message", "JARVIS Hands-Free background service active.");
                call.resolve(ret);
            } else {
                // Keep foreground service alive if Accessibility screen sharing is still active
                JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                boolean hasMicPermission = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
                        == PackageManager.PERMISSION_GRANTED;
                if (acc != null && acc.isAccessibilityStreamActive() && hasMicPermission) {
                    JarvisVoiceService.rememberRequestedConfig(false, languageTag, "Live Screen Vision active in background");
                    serviceIntent.setAction(JarvisVoiceService.ACTION_START);
                    serviceIntent.putExtra("status", "Live Screen Vision active in background");
                    serviceIntent.putExtra("nativeListen", false);
                    serviceIntent.putExtra("continuousConversation", false);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        ctx.startForegroundService(serviceIntent);
                    } else {
                        ctx.startService(serviceIntent);
                    }
                    JSObject ret = new JSObject();
                    ret.put("success", true);
                    ret.put("running", true);
                    ret.put("message", "JARVIS background service kept alive for active screen sharing.");
                    call.resolve(ret);
                    return;
                }

                JarvisVoiceService.setKeepAliveRequested(false);
                if (JarvisVoiceService.isServiceRunning()) {
                    serviceIntent.setAction(JarvisVoiceService.ACTION_STOP);
                    ctx.startService(serviceIntent);
                }
                JSObject ret = new JSObject();
                ret.put("success", true);
                ret.put("running", false);
                ret.put("message", "JARVIS Hands-Free background service stopped.");
                call.resolve(ret);
            }
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("success", false);
            ret.put("running", JarvisVoiceService.isServiceRunning());
            ret.put("message", "Failed to toggle background service: " + e.getMessage());
            call.resolve(ret);
        }
    }

    @PluginMethod
    public void minimizeApp(PluginCall call) {
        Activity activity = getActivity();
        if (activity == null) {
            resolveFailure(call, "Activity unavailable");
            return;
        }
        activity.runOnUiThread(() -> {
            try {
                boolean moved = activity.moveTaskToBack(true);
                JSObject ret = new JSObject();
                ret.put("success", moved);
                ret.put("message", "Moved JARVIS to background without stopping services.");
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed to move app to background: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void setAudioFocusAndCommMode(PluginCall call) {
        boolean active = Boolean.TRUE.equals(call.getBoolean("active", false));
        boolean commMode = Boolean.TRUE.equals(call.getBoolean("commMode", false));
        boolean duckOnly = Boolean.TRUE.equals(call.getBoolean("duckOnly", false));
        Context ctx = getContext();
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            resolveFailure(call, "AudioManager unavailable");
            return;
        }

        try {
            if (active) {
                int focusType = duckOnly
                    ? AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                    : AudioManager.AUDIOFOCUS_GAIN_TRANSIENT;
                if (pluginAudioFocusActive && pluginAudioFocusDuckOnly != duckOnly) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && pluginAudioFocusRequest instanceof AudioFocusRequest) {
                        am.abandonAudioFocusRequest((AudioFocusRequest) pluginAudioFocusRequest);
                    } else {
                        @SuppressWarnings("deprecation")
                        int ignoredAbandon = am.abandonAudioFocus(pluginFocusListener);
                    }
                    pluginAudioFocusRequest = null;
                    pluginAudioFocusActive = false;
                }
                if (!pluginAudioFocusActive) {
                    int res;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        AudioAttributes attrs = new AudioAttributes.Builder()
                            .setUsage(commMode
                                ? AudioAttributes.USAGE_VOICE_COMMUNICATION
                                : AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build();
                        AudioFocusRequest req = new AudioFocusRequest.Builder(focusType)
                            .setAudioAttributes(attrs)
                            .setAcceptsDelayedFocusGain(false)
                            .setOnAudioFocusChangeListener(pluginFocusListener)
                            .build();
                        pluginAudioFocusRequest = req;
                        res = am.requestAudioFocus(req);
                    } else {
                        @SuppressWarnings("deprecation")
                        int legacyRes = am.requestAudioFocus(
                            pluginFocusListener,
                            AudioManager.STREAM_MUSIC,
                            focusType
                        );
                        res = legacyRes;
                    }
                    pluginAudioFocusActive = (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
                    pluginAudioFocusDuckOnly = duckOnly;
                }

                if (commMode) {
                    if (previousAudioMode == -1) {
                        previousAudioMode = am.getMode();
                    }
                    am.setMode(AudioManager.MODE_IN_COMMUNICATION);
                } else if (previousAudioMode != -1) {
                    am.setMode(previousAudioMode);
                    previousAudioMode = -1;
                }
                resolveSuccess(call, "Audio focus active");
            } else {
                releasePluginAudioFocusAndCommMode();
                resolveSuccess(call, "Audio focus released");
            }
        } catch (Exception e) {
            resolveFailure(call, "Failed to update audio focus: " + e.getMessage());
        }
    }

    @PluginMethod
    public void setReplyAudioDucking(PluginCall call) {
        boolean speaking = Boolean.TRUE.equals(call.getBoolean("speaking", false));
        Context ctx = getContext();
        if (JarvisVoiceService.isServiceRunning()) {
            JarvisVoiceService.setReplySpeakingState(ctx, speaking);
            pluginMainHandler.removeCallbacks(pluginAbandonDuckRunnable);
            releaseFallbackPluginReplyDucking();
        } else {
            JarvisVoiceService.setReplySpeakingState(null, speaking);
            handleFallbackPluginReplyDucking(speaking);
        }
        resolveSuccess(call, speaking ? "Reply audio ducking engaged" : "Reply audio ducking scheduled for release");
    }

    @PluginMethod
    public void setMicNoiseFilterLevel(PluginCall call) {
        String level = call.getString("level", "balanced");
        JarvisVoiceService.setMicNoiseFilterLevel(level);
        resolveSuccess(call, "Mic noise filter set to " + level);
    }

    private void handleFallbackPluginReplyDucking(boolean speaking) {
        if (speaking) {
            pluginMainHandler.removeCallbacks(pluginAbandonDuckRunnable);
            requestFallbackPluginReplyDucking();
        } else {
            pluginMainHandler.removeCallbacks(pluginAbandonDuckRunnable);
            pluginMainHandler.postDelayed(pluginAbandonDuckRunnable, 300L);
        }
    }

    private void requestFallbackPluginReplyDucking() {
        if (hasFallbackReplyDuckFocus) return;
        Context ctx = getContext();
        if (ctx == null) return;
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        try {
            int res;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
                AudioFocusRequest req = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener(fallbackDuckFocusListener)
                    .build();
                fallbackReplyDuckFocusRequest = req;
                res = am.requestAudioFocus(req);
            } else {
                @SuppressWarnings("deprecation")
                int legacyRes = am.requestAudioFocus(
                    fallbackDuckFocusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                );
                res = legacyRes;
            }
            hasFallbackReplyDuckFocus = (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        } catch (Exception ignored) {
        }
    }

    private void releaseFallbackPluginReplyDucking() {
        if (!hasFallbackReplyDuckFocus) return;
        hasFallbackReplyDuckFocus = false;
        Context ctx = getContext();
        if (ctx == null) {
            fallbackReplyDuckFocusRequest = null;
            return;
        }
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            fallbackReplyDuckFocusRequest = null;
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && fallbackReplyDuckFocusRequest instanceof AudioFocusRequest) {
                am.abandonAudioFocusRequest((AudioFocusRequest) fallbackReplyDuckFocusRequest);
            } else {
                @SuppressWarnings("deprecation")
                int ignored = am.abandonAudioFocus(fallbackDuckFocusListener);
            }
        } catch (Exception ignored) {
        } finally {
            fallbackReplyDuckFocusRequest = null;
        }
    }

    private void releasePluginAudioFocusAndCommMode() {
        try {
            Context ctx = getContext();
            if (ctx == null) return;
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;

            if (pluginAudioFocusActive) {
                pluginAudioFocusActive = false;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && pluginAudioFocusRequest instanceof AudioFocusRequest) {
                    am.abandonAudioFocusRequest((AudioFocusRequest) pluginAudioFocusRequest);
                } else {
                    @SuppressWarnings("deprecation")
                    int ignored = am.abandonAudioFocus(pluginFocusListener);
                }
                pluginAudioFocusRequest = null;
            }
            if (previousAudioMode != -1) {
                am.setMode(previousAudioMode);
                previousAudioMode = -1;
            }
        } catch (Exception ignored) {
        }
    }

    // =========================================================================
    // Precision Screen UI Automation (Click, Tap Coords, Element Index, Type, Swipe)
    // =========================================================================

    @PluginMethod
    public void uiAutomation(PluginCall call) {
        JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
        if (acc == null) {
            resolveFailure(call, "JARVIS Screen Control Accessibility Service is not enabled.");
            return;
        }

        String command = call.getString("command", "").trim().toLowerCase(Locale.ROOT);
        String target = call.getString("target", "").trim();
        String text = call.getString("text", "").trim();
        String direction = call.getString("direction", "").trim().toLowerCase(Locale.ROOT);
        int count = Math.max(1, Math.min(5, call.getInt("count", 1)));
        boolean submit = Boolean.TRUE.equals(call.getBoolean("submit", true));
        Integer elementIndex = call.getInt("elementIndex");
        Double xCoord = call.getDouble("x");
        Double yCoord = call.getDouble("y");
        boolean normalized = Boolean.TRUE.equals(call.getBoolean("normalized", false));

        bgExecutor.execute(() -> {
            try {
                boolean ok;
                String msg;
                switch (command) {
                    case "scroll_down":
                    case "swipe_up":
                        ok = acc.performSwipe("up", count);
                        msg = ok ? "Swiped up on screen" + (count > 1 ? " (" + count + "x)" : "") : "Swipe up failed";
                        break;
                    case "scroll_up":
                    case "swipe_down":
                        ok = acc.performSwipe("down", count);
                        msg = ok ? "Swiped down on screen" + (count > 1 ? " (" + count + "x)" : "") : "Swipe down failed";
                        break;
                    case "scroll_left":
                    case "swipe_left":
                        ok = acc.performSwipe("left", count);
                        msg = ok ? "Swiped left on screen" : "Swipe left failed";
                        break;
                    case "scroll_right":
                    case "swipe_right":
                        ok = acc.performSwipe("right", count);
                        msg = ok ? "Swiped right on screen" : "Swipe right failed";
                        break;
                    case "scroll_to_top":
                    case "scroll_top": {
                        JarvisAccessibilityService.ActionOutcome res = acc.scrollBoundary(true);
                        ok = res.success;
                        msg = res.message;
                        break;
                    }
                    case "scroll_to_bottom":
                    case "scroll_bottom": {
                        JarvisAccessibilityService.ActionOutcome res = acc.scrollBoundary(false);
                        ok = res.success;
                        msg = res.message;
                        break;
                    }
                    case "click_index":
                    case "tap_element": {
                        if (elementIndex == null || elementIndex < 1) {
                            resolveFailure(call, "Provide a valid 1-based elementIndex from inspect_screen.");
                            return;
                        }
                        JarvisAccessibilityService.ActionOutcome res = acc.clickByElementIndex(elementIndex);
                        ok = res.success;
                        msg = res.message;
                        break;
                    }
                    case "tap_coordinates":
                    case "tap": {
                        if (xCoord != null && yCoord != null) {
                            JarvisAccessibilityService.ActionOutcome res = acc.tapAtCoordinates(
                                xCoord.floatValue(),
                                yCoord.floatValue(),
                                normalized
                            );
                            ok = res.success;
                            msg = res.message;
                        } else if (!target.isEmpty() || !text.isEmpty()) {
                            String clickNeedle = !target.isEmpty() ? target : text;
                            JarvisAccessibilityService.ActionOutcome res = acc.clickByTextDetailed(clickNeedle);
                            ok = res.success;
                            msg = res.message;
                        } else {
                            resolveFailure(call, "Provide x and y coordinates or a target label to tap.");
                            return;
                        }
                        break;
                    }
                    case "double_tap": {
                        if (xCoord != null && yCoord != null) {
                            JarvisAccessibilityService.ActionOutcome res = acc.doubleTapAtCoordinates(
                                xCoord.floatValue(),
                                yCoord.floatValue(),
                                normalized
                            );
                            ok = res.success;
                            msg = res.message;
                        } else if (!target.isEmpty() || !text.isEmpty()) {
                            String clickNeedle = !target.isEmpty() ? target : text;
                            JarvisAccessibilityService.ActionOutcome first = acc.clickByTextDetailed(clickNeedle);
                            try { Thread.sleep(90); } catch (InterruptedException ignored) {}
                            JarvisAccessibilityService.ActionOutcome second = acc.clickByTextDetailed(clickNeedle);
                            ok = first.success || second.success;
                            msg = ok ? "Double-tapped \"" + clickNeedle + "\"" : first.message;
                        } else {
                            JarvisAccessibilityService.ActionOutcome res = acc.doubleTapAtCoordinates(0.5f, 0.5f, true);
                            ok = res.success;
                            msg = res.message;
                        }
                        break;
                    }
                    case "drag": {
                        Double toX = call.getDouble("toX");
                        Double toY = call.getDouble("toY");
                        if (xCoord != null && yCoord != null && toX != null && toY != null) {
                            JarvisAccessibilityService.ActionOutcome res = acc.dragCoordinates(
                                xCoord.floatValue(),
                                yCoord.floatValue(),
                                toX.floatValue(),
                                toY.floatValue(),
                                normalized
                            );
                            ok = res.success;
                            msg = res.message;
                        } else {
                            resolveFailure(call, "Provide x, y, toX, and toY coordinates for drag.");
                            return;
                        }
                        break;
                    }
                    case "zoom_in":
                    case "pinch_in":
                    case "pinch_zoom_in": {
                        JarvisAccessibilityService.ActionOutcome res = acc.pinchZoomGesture(true);
                        ok = res.success;
                        msg = res.message;
                        break;
                    }
                    case "zoom_out":
                    case "pinch_out":
                    case "pinch_zoom_out": {
                        JarvisAccessibilityService.ActionOutcome res = acc.pinchZoomGesture(false);
                        ok = res.success;
                        msg = res.message;
                        break;
                    }
                    case "toggle_quick_tile":
                    case "quick_tile": {
                        String tileName = !target.isEmpty() ? target : text;
                        if (tileName.isEmpty()) {
                            resolveFailure(call, "Specify a Quick Settings tile name (e.g. Wi-Fi, Bluetooth, Hotspot, Dark mode).");
                            return;
                        }
                        JarvisAccessibilityService.ActionOutcome res = acc.toggleQuickSettingsTile(tileName);
                        ok = res.success;
                        msg = res.message;
                        break;
                    }
                    case "read_notifications": {
                        JarvisAccessibilityService.ActionOutcome res = acc.readActiveNotificationsFromShade();
                        ok = res.success;
                        msg = res.message;
                        break;
                    }
                    case "clear_notifications": {
                        JarvisAccessibilityService.ActionOutcome res = acc.clearAllNotificationsFromShade();
                        ok = res.success;
                        msg = res.message;
                        break;
                    }
                    case "long_press": {
                        if (xCoord != null && yCoord != null) {
                            JarvisAccessibilityService.ActionOutcome res = acc.longPressAtCoordinates(
                                xCoord.floatValue(),
                                yCoord.floatValue(),
                                normalized
                            );
                            ok = res.success;
                            msg = res.message;
                        } else if (!target.isEmpty() || !text.isEmpty()) {
                            String pressNeedle = !target.isEmpty() ? target : text;
                            JarvisAccessibilityService.ActionOutcome res = acc.longPressByText(pressNeedle);
                            ok = res.success;
                            msg = res.message;
                        } else {
                            resolveFailure(call, "Provide a target label or x and y coordinates from inspect_screen for long_press.");
                            return;
                        }
                        break;
                    }
                    case "click": {
                        if (elementIndex != null && elementIndex >= 1) {
                            JarvisAccessibilityService.ActionOutcome res = acc.clickByElementIndex(elementIndex);
                            ok = res.success;
                            msg = res.message;
                        } else if (xCoord != null && yCoord != null) {
                            JarvisAccessibilityService.ActionOutcome res = acc.tapAtCoordinates(
                                xCoord.floatValue(),
                                yCoord.floatValue(),
                                normalized
                            );
                            ok = res.success;
                            msg = res.message;
                        } else {
                            String clickNeedle = !target.isEmpty() ? target : text;
                            JarvisAccessibilityService.ActionOutcome res = acc.clickByTextDetailed(clickNeedle);
                            ok = res.success;
                            msg = res.message;
                        }
                        break;
                    }
                    case "type": {
                        String typeStr = !text.isEmpty() ? text : target;
                        String fieldHint = !text.isEmpty() ? target : "";
                        JarvisAccessibilityService.ActionOutcome res = acc.typeTextDetailed(typeStr, submit, fieldHint);
                        ok = res.success;
                        msg = res.message;
                        break;
                    }
                    case "search": {
                        String queryStr = !text.isEmpty() ? text : target;
                        ok = acc.searchOnScreen(queryStr);
                        msg = ok ? "Searched \"" + queryStr + "\" on screen" : "Could not find search bar on screen";
                        break;
                    }
                    case "back":
                    case "home":
                    case "recents":
                    case "notifications":
                    case "quick_settings":
                    case "lock_screen":
                    case "screenshot":
                    case "split_screen":
                    case "power_dialog":
                        ok = acc.performGlobalNav(command);
                        msg = ok ? "Executed " + command.replace("_", " ") : "System navigation action failed";
                        break;
                    case "enter":
                        ok = acc.pressEnterOrSubmit();
                        msg = ok ? "Submitted active field" : "Could not trigger enter/submit";
                        break;
                    case "select_all":
                    case "copy":
                    case "cut":
                    case "paste":
                    case "clear_text":
                    case "clear":
                    case "backspace":
                    case "delete_char":
                    case "dismiss_keyboard":
                    case "hide_keyboard":
                    case "close_keyboard": {
                        JarvisAccessibilityService.ActionOutcome res = acc.performEditingCommand(command);
                        ok = res.success;
                        msg = res.message;
                        break;
                    }
                    default:
                        if (!direction.isEmpty()) {
                            ok = acc.performSwipe(direction, count);
                            msg = ok ? "Swiped " + direction : "Swipe failed";
                        } else {
                            ok = false;
                            msg = "Unsupported screen command: " + command;
                        }
                        break;
                }
                if (ok) resolveSuccess(call, msg);
                else resolveFailure(call, msg);
            } catch (Exception e) {
                resolveFailure(call, "Screen control error: " + e.getMessage());
            }
        });
    }

    // =========================================================================
    // Native App Launching, YouTube, Instagram, WhatsApp & Direct Calls
    // =========================================================================

    private List<LaunchableEntry> getLaunchableEntriesCached(PackageManager pm, boolean forceRefresh) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (!forceRefresh) {
            synchronized (launchablesLock) {
                if (cachedLaunchables != null && (now - cachedLaunchablesAtMs) < LAUNCHABLES_CACHE_TTL_MS) {
                    return cachedLaunchables;
                }
            }
        }
        Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
        mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> launchables = pm.queryIntentActivities(mainIntent, 0);
        List<LaunchableEntry> entries = new ArrayList<>(launchables.size());
        for (ResolveInfo info : launchables) {
            if (info == null || info.activityInfo == null || info.activityInfo.packageName == null) continue;
            CharSequence cs = info.loadLabel(pm);
            String rawLabel = cs != null ? cs.toString().trim() : "";
            entries.add(new LaunchableEntry(info.activityInfo.packageName, rawLabel));
        }
        List<LaunchableEntry> immutable = Collections.unmodifiableList(entries);
        synchronized (launchablesLock) {
            cachedLaunchables = immutable;
            cachedLaunchablesAtMs = android.os.SystemClock.elapsedRealtime();
        }
        return immutable;
    }

    private LaunchableEntry findBestLaunchableMatch(
            List<LaunchableEntry> entries,
            String appName,
            String explicitPkg,
            String compactQuery,
            boolean explicitlyRequestedPhone
    ) {
        String explicitPkgLower = explicitPkg.toLowerCase(Locale.ROOT);
        LaunchableEntry best = null;
        int bestRank = Integer.MAX_VALUE;

        for (LaunchableEntry entry : entries) {
            int rank = Integer.MAX_VALUE;
            if (!explicitPkgLower.isEmpty() && entry.lowerPackage.equals(explicitPkgLower)) {
                rank = 0;
            } else if (!appName.isEmpty() && !entry.lowerLabel.isEmpty()) {
                if (entry.lowerLabel.equals(appName) || entry.compactLabel.equals(compactQuery)) {
                    rank = 1;
                } else if (!entry.isPhoneApp || explicitlyRequestedPhone) {
                    if (entry.lowerLabel.length() >= 2 && entry.lowerLabel.startsWith(appName)) {
                        rank = 2;
                    } else if (appName.length() >= 3 && (entry.lowerLabel.contains(appName) || entry.lowerPackage.contains(compactQuery))) {
                        rank = 3;
                    }
                }
            }

            if (rank < bestRank) {
                bestRank = rank;
                best = entry;
                if (rank == 0) break;
            }
        }
        return best;
    }

    @PluginMethod
    public void openApp(PluginCall call) {
        String appName = call.getString("appName", "").trim().toLowerCase(Locale.ROOT);
        String explicitPkg = call.getString("packageName", "").trim();
        Context ctx = getContext();
        PackageManager pm = ctx.getPackageManager();

        bgExecutor.execute(() -> {
            try {
                if ("settings".equals(appName) || "com.android.settings".equals(explicitPkg)) {
                    Intent settingsIntent = new Intent(Settings.ACTION_SETTINGS);
                    settingsIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(settingsIntent);
                    resolveSuccess(call, "Opened Android Settings");
                    return;
                }
                if ("camera".equals(appName)) {
                    Intent cameraIntent = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
                    cameraIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    if (cameraIntent.resolveActivity(pm) != null) {
                        ctx.startActivity(cameraIntent);
                        resolveSuccess(call, "Opened Android Camera");
                        return;
                    }
                }

                if ("notes".equals(appName) || "note".equals(appName) || "notes app".equals(appName) || "notepad".equals(appName)) {
                    NotesAppMatch bestNotes = resolveBestInstalledNotesApp(pm);
                    if (bestNotes != null) {
                        Intent notesLaunch = pm.getLaunchIntentForPackage(bestNotes.packageName);
                        if (notesLaunch != null) {
                            notesLaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            ctx.startActivity(notesLaunch);
                            resolveSuccess(call, "Launched " + bestNotes.appName);
                            return;
                        }
                    }
                }

                String pkg = !explicitPkg.isEmpty() ? explicitPkg : KNOWN_PACKAGES.get(appName);
                if (pkg != null && !pkg.isEmpty()) {
                    Intent launchIntent = pm.getLaunchIntentForPackage(pkg);
                    if (launchIntent != null) {
                        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        ctx.startActivity(launchIntent);
                        resolveSuccess(call, "Launched " + (appName.isEmpty() ? pkg : appName));
                        return;
                    }
                }

                boolean explicitlyRequestedPhone = "phone".equals(appName) || "dialer".equals(appName);
                String compactQuery = appName.replace(" ", "");

                List<LaunchableEntry> entries = getLaunchableEntriesCached(pm, false);
                LaunchableEntry best = findBestLaunchableMatch(entries, appName, explicitPkg, compactQuery, explicitlyRequestedPhone);
                if (best == null) {
                    // Refresh cache once in case the user just installed the requested app
                    entries = getLaunchableEntriesCached(pm, true);
                    best = findBestLaunchableMatch(entries, appName, explicitPkg, compactQuery, explicitlyRequestedPhone);
                }

                if (best != null) {
                    Intent launchIntent = pm.getLaunchIntentForPackage(best.packageName);
                    if (launchIntent != null) {
                        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        ctx.startActivity(launchIntent);
                        resolveSuccess(call, "Launched " + (!best.rawLabel.isEmpty() ? best.rawLabel : best.packageName));
                        return;
                    }
                }

                if (appName.length() >= 3) {
                    List<ApplicationInfo> apps = pm.getInstalledApplications(PackageManager.GET_META_DATA);
                    for (ApplicationInfo app : apps) {
                        String rawLabel = pm.getApplicationLabel(app).toString().trim();
                        String label = rawLabel.toLowerCase(Locale.ROOT);
                        String pkgLower = app.packageName.toLowerCase(Locale.ROOT);
                        boolean isPhoneApp = "phone".equals(label) || "dialer".equals(label) || pkgLower.contains("dialer");
                        if (isPhoneApp && !explicitlyRequestedPhone) continue;

                        if (label.equals(appName) || label.contains(appName) || pkgLower.contains(compactQuery)) {
                            Intent launchIntent = pm.getLaunchIntentForPackage(app.packageName);
                            if (launchIntent != null) {
                                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                ctx.startActivity(launchIntent);
                                resolveSuccess(call, "Launched " + rawLabel);
                                return;
                            }
                        }
                    }
                }

                JSObject ret = new JSObject();
                ret.put("success", false);
                ret.put("message", "App not installed on device: " + (appName.isEmpty() ? explicitPkg : appName));
                call.resolve(ret);
            } catch (Exception e) {
                JSObject ret = new JSObject();
                ret.put("success", false);
                ret.put("message", "Failed to launch app: " + e.getMessage());
                call.resolve(ret);
            }
        });
    }

    @PluginMethod
    public void closeApp(PluginCall call) {
        String rawName = call.getString("appName", "");
        String appName = rawName != null ? rawName.trim() : "";
        String appNameLower = appName.toLowerCase(Locale.ROOT);
        String explicitPkg = call.getString("packageName", "");
        String explicitPkgTrim = explicitPkg != null ? explicitPkg.trim() : "";

        Context ctx = getContext();
        PackageManager pm = ctx.getPackageManager();
        String selfPkg = ctx.getPackageName();

        if (appNameLower.isEmpty() && explicitPkgTrim.isEmpty()) {
            JSObject ret = new JSObject();
            ret.put("success", false);
            ret.put("message", "Please specify which app to close.");
            call.resolve(ret);
            return;
        }

        if (appNameLower.contains("jarvis") || explicitPkgTrim.equalsIgnoreCase(selfPkg)) {
            JSObject ret = new JSObject();
            ret.put("success", false);
            ret.put("message", "I kept JARVIS running so I can stay listening for you.");
            call.resolve(ret);
            return;
        }

        bgExecutor.execute(() -> {
            try {
                JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                if (acc == null) {
                    JSObject ret = new JSObject();
                    ret.put("success", false);
                    ret.put("requiresAccessibility", true);
                    ret.put("message", "Enable JARVIS Screen Control in Android Accessibility settings so JARVIS can close background and recent apps without Android OS restrictions.");
                    call.resolve(ret);
                    return;
                }

                String resolvedPkg = !explicitPkgTrim.isEmpty() ? explicitPkgTrim : KNOWN_PACKAGES.get(appNameLower);
                String displayLabel = !appName.isEmpty() ? appName : explicitPkgTrim;

                if (resolvedPkg == null || resolvedPkg.isEmpty()) {
                    boolean explicitlyPhone = "phone".equals(appNameLower) || "dialer".equals(appNameLower);
                    String compactQuery = appNameLower.replace(" ", "");
                    List<LaunchableEntry> entries = getLaunchableEntriesCached(pm, false);
                    LaunchableEntry best = findBestLaunchableMatch(entries, appNameLower, explicitPkgTrim, compactQuery, explicitlyPhone);
                    if (best != null) {
                        resolvedPkg = best.packageName;
                        if (!best.rawLabel.isEmpty()) {
                            displayLabel = best.rawLabel;
                        }
                    }
                } else if (appName.isEmpty()) {
                    try {
                        ApplicationInfo info = pm.getApplicationInfo(resolvedPkg, 0);
                        CharSequence lbl = pm.getApplicationLabel(info);
                        if (lbl != null && lbl.length() > 0) displayLabel = lbl.toString();
                    } catch (Exception ignored) {
                    }
                }

                JarvisAccessibilityService.ActionOutcome outcome = acc.closeRecentApp(displayLabel, resolvedPkg);

                // Supplemental cached background process cleanup (never kills JARVIS itself)
                if (resolvedPkg != null && !resolvedPkg.isEmpty() && !resolvedPkg.equalsIgnoreCase(selfPkg)) {
                    try {
                        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
                        if (am != null) {
                            am.killBackgroundProcesses(resolvedPkg);
                        }
                    } catch (Exception ignored) {
                    }
                }

                JSObject ret = new JSObject();
                ret.put("success", outcome.success);
                ret.put("message", outcome.message);
                call.resolve(ret);
            } catch (Exception e) {
                JSObject ret = new JSObject();
                ret.put("success", false);
                ret.put("message", "Failed to close app: " + e.getMessage());
                call.resolve(ret);
            }
        });
    }

    @PluginMethod
    public void clearRecentApps(PluginCall call) {
        Context ctx = getContext();
        String selfPkg = ctx.getPackageName();

        bgExecutor.execute(() -> {
            try {
                JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                if (acc == null) {
                    JSObject ret = new JSObject();
                    ret.put("success", false);
                    ret.put("requiresAccessibility", true);
                    ret.put("message", "Enable JARVIS Screen Control in Android Accessibility settings so JARVIS can clear recent apps while keeping itself running.");
                    call.resolve(ret);
                    return;
                }

                JarvisAccessibilityService.ActionOutcome outcome = acc.clearAllRecentAppsKeepingJarvis();

                // Supplemental cached-process cleanup for user-installed apps (strictly excluding JARVIS & system packages)
                try {
                    ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
                    if (am != null) {
                        PackageManager pm = ctx.getPackageManager();
                        List<LaunchableEntry> entries = getLaunchableEntriesCached(pm, false);
                        for (LaunchableEntry entry : entries) {
                            if (entry == null || entry.packageName == null) continue;
                            String pkg = entry.packageName;
                            if (pkg.equalsIgnoreCase(selfPkg)) continue;
                            if (pkg.startsWith("com.android.systemui") || pkg.contains("launcher")) continue;
                            try {
                                am.killBackgroundProcesses(pkg);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                } catch (Exception ignored) {
                }

                JSObject ret = new JSObject();
                ret.put("success", outcome.success);
                ret.put("message", outcome.message);
                call.resolve(ret);
            } catch (Exception e) {
                JSObject ret = new JSObject();
                ret.put("success", false);
                ret.put("message", "Failed to clear recent apps: " + e.getMessage());
                call.resolve(ret);
            }
        });
    }

    @PluginMethod
    public void searchYouTube(PluginCall call) {
        String query = call.getString("query", "").trim();
        Boolean autoPlay = call.getBoolean("autoPlay", true);
        Context ctx = getContext();
        PackageManager pm = ctx.getPackageManager();
        try {
            if (query.isEmpty()) {
                Intent launchIntent = pm.getLaunchIntentForPackage("com.google.android.youtube");
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(launchIntent);
                    resolveSuccess(call, "Opened YouTube app");
                    return;
                }
            }

            boolean armedPlay = false;
            if (Boolean.TRUE.equals(autoPlay) && !query.isEmpty()) {
                armedPlay = JarvisAccessibilityService.armYouTubeAutoPlay();
            }

            Intent searchIntent = new Intent(Intent.ACTION_SEARCH);
            searchIntent.setPackage("com.google.android.youtube");
            searchIntent.putExtra("query", query);
            searchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (searchIntent.resolveActivity(pm) != null) {
                ctx.startActivity(searchIntent);
                resolveSuccess(
                    call,
                    armedPlay
                        ? "Playing \"" + query + "\" on YouTube"
                        : "Searching YouTube app for \"" + query + "\""
                );
                return;
            }

            Uri uri = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query));
            Intent viewIntent = new Intent(Intent.ACTION_VIEW, uri);
            viewIntent.setPackage("com.google.android.youtube");
            viewIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (viewIntent.resolveActivity(pm) != null) {
                ctx.startActivity(viewIntent);
                resolveSuccess(
                    call,
                    armedPlay
                        ? "Playing \"" + query + "\" on YouTube"
                        : "Opened YouTube app search for \"" + query + "\""
                );
                return;
            }

            Intent fallbackIntent = new Intent(Intent.ACTION_VIEW, uri);
            fallbackIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(fallbackIntent);
            resolveSuccess(call, "Opened YouTube for \"" + query + "\"");
        } catch (Exception e) {
            resolveFailure(call, "YouTube search failed: " + e.getMessage());
        }
    }

    @PluginMethod
    public void sendInstagram(PluginCall call) {
        String username = call.getString("username", "").trim().replaceAll("^@+", "");
        String text = call.getString("text", "").trim();
        Boolean autoSend = call.getBoolean("autoSend", true);
        Context ctx = getContext();
        PackageManager pm = ctx.getPackageManager();

        try {
            boolean isDirectHandle = !username.isEmpty() && !username.contains(" ");
            boolean armedAutoSend = false;
            if (Boolean.TRUE.equals(autoSend) && !text.isEmpty()) {
                armedAutoSend = isDirectHandle
                    ? JarvisAccessibilityService.armInstagramAutoSend(text)
                    : JarvisAccessibilityService.armInstagramAutoSend(text, username);
            }

            if (isDirectHandle) {
                Uri profileUri = Uri.parse("http://instagram.com/_u/" + Uri.encode(username));
                Intent igProfileIntent = new Intent(Intent.ACTION_VIEW, profileUri);
                igProfileIntent.setPackage("com.instagram.android");
                igProfileIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (igProfileIntent.resolveActivity(pm) != null) {
                    ctx.startActivity(igProfileIntent);
                    resolveSuccess(
                        call,
                        armedAutoSend
                            ? "Sending Instagram message to @" + username
                            : "Opened Instagram profile @" + username
                    );
                    return;
                }
            }

            if (!text.isEmpty() && username.isEmpty()) {
                Intent shareIntent = new Intent(Intent.ACTION_SEND);
                shareIntent.setType("text/plain");
                shareIntent.putExtra(Intent.EXTRA_TEXT, text);
                shareIntent.setPackage("com.instagram.android");
                shareIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (shareIntent.resolveActivity(pm) != null) {
                    ctx.startActivity(shareIntent);
                    resolveSuccess(call, "Opened Instagram Direct with your message");
                    return;
                }
            }

            Intent launchIg = pm.getLaunchIntentForPackage("com.instagram.android");
            if (launchIg != null) {
                launchIg.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(launchIg);
                resolveSuccess(
                    call,
                    armedAutoSend
                        ? (!username.isEmpty()
                            ? "Searching \"" + username + "\" in Instagram Direct and sending message"
                            : "Sending Instagram message")
                        : "Opened Instagram"
                );
                return;
            }

            resolveFailure(call, "Instagram is not installed on your Android device.");
        } catch (Exception e) {
            resolveFailure(call, "Instagram launch failed: " + e.getMessage());
        }
    }

    @Nullable
    private String findInstalledTelegramPackage(PackageManager pm) {
        String[] pkgs = new String[]{
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "org.thunderdog.challegram",
            "org.telegram.plus"
        };
        for (String pkg : pkgs) {
            try {
                if (pm.getLaunchIntentForPackage(pkg) != null) {
                    return pkg;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    @PluginMethod
    public void sendTelegram(PluginCall call) {
        String rawRecipient = call.getString("recipient", "").trim();
        String cleanRecipient = rawRecipient.replaceAll("^@+", "").trim();
        String text = call.getString("text", "").trim();
        String rawMode = call.getString("mode", "auto");
        String mode = rawMode != null ? rawMode.trim().toLowerCase(Locale.ROOT) : "auto";
        Boolean autoSend = call.getBoolean("autoSend", true);

        List<String> candidateNames = new ArrayList<>();
        try {
            com.getcapacitor.JSArray candArr = call.getArray("candidateNames");
            if (candArr != null) {
                for (int i = 0; i < candArr.length(); i++) {
                    String val = candArr.optString(i, "").trim();
                    if (!val.isEmpty()) {
                        candidateNames.add(val);
                    }
                }
            }
        } catch (Exception ignored) {
        }

        if (text.isEmpty()) {
            resolveFailure(call, "Please provide the reply message to send on Telegram.");
            return;
        }

        Context ctx = getContext();
        PackageManager pm = ctx.getPackageManager();
        String telegramPkg = findInstalledTelegramPackage(pm);
        JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();

        // Mode 1: Notification Reply (explicit notification mode OR hands-free reply when outside Telegram with no recipient)
        boolean explicitNotificationMode = "notification".equals(mode);
        boolean openChatAlreadyActive = JarvisAccessibilityService.isTelegramChatCurrentlyOpen();

        if (explicitNotificationMode) {
            if (acc == null) {
                JSObject ret = new JSObject();
                ret.put("success", false);
                ret.put("requiresAccessibility", true);
                ret.put("message", "Enable JARVIS Screen Control in Android Accessibility settings to reply to Telegram notifications hands-free.");
                call.resolve(ret);
                return;
            }
            bgExecutor.execute(() -> {
                try {
                    JarvisAccessibilityService.ActionOutcome outcome = acc.replyToTelegramNotification(cleanRecipient, text);
                    JSObject ret = new JSObject();
                    ret.put("success", outcome.success);
                    ret.put("status", outcome.status);
                    ret.put("matchedContact", outcome.matchedContact);
                    ret.put("matchStage", outcome.matchStage);
                    ret.put("message", outcome.message);
                    call.resolve(ret);
                } catch (Exception e) {
                    resolveFailure(call, "Telegram notification reply failed: " + e.getMessage());
                }
            });
            return;
        }

        // Mode 2: Reply directly inside the currently open Telegram chat (supports phonetic contact header match)
        boolean matchesActiveChat = openChatAlreadyActive
            && (cleanRecipient.isEmpty() || JarvisAccessibilityService.isTelegramChatOpenForRecipient(cleanRecipient, candidateNames));

        if ("open_chat".equals(mode) || (Boolean.TRUE.equals(autoSend) && matchesActiveChat)) {
            if (acc == null) {
                JSObject ret = new JSObject();
                ret.put("success", false);
                ret.put("status", "accessibility_required");
                ret.put("requiresAccessibility", true);
                ret.put("message", "Enable JARVIS Screen Control in Android Accessibility settings so JARVIS can type and send inside the open Telegram chat.");
                call.resolve(ret);
                return;
            }
            if (!openChatAlreadyActive) {
                resolveFailure(call, "No open Telegram chat detected on screen right now.");
                return;
            }
            bgExecutor.execute(() -> {
                try {
                    JarvisAccessibilityService.ActionOutcome outcome = acc.sendTelegramInOpenChat(text);
                    JSObject ret = new JSObject();
                    ret.put("success", outcome.success);
                    ret.put("status", outcome.status);
                    ret.put("matchedContact", !cleanRecipient.isEmpty() ? cleanRecipient : outcome.matchedContact);
                    ret.put("matchStage", "active_chat_header");
                    ret.put("message", outcome.message);
                    call.resolve(ret);
                } catch (Exception e) {
                    resolveFailure(call, "Telegram open-chat reply failed: " + e.getMessage());
                }
            });
            return;
        }

        // Mode 3: No recipient & not currently inside Telegram -> check Notification Shade hands-free first, then paused open chat
        if (cleanRecipient.isEmpty()) {
            if (acc == null) {
                JSObject ret = new JSObject();
                ret.put("success", false);
                ret.put("status", "accessibility_required");
                ret.put("requiresAccessibility", true);
                ret.put("message", "Enable JARVIS Screen Control in Android Accessibility settings so JARVIS can reply to Telegram notifications or open chats hands-free.");
                call.resolve(ret);
                return;
            }
            bgExecutor.execute(() -> {
                try {
                    JarvisAccessibilityService.ActionOutcome notifOutcome = acc.replyToTelegramNotification("", text);
                    if (notifOutcome.success) {
                        JSObject ret = new JSObject();
                        ret.put("success", true);
                        ret.put("status", "sent");
                        ret.put("matchStage", "notification_reply");
                        ret.put("message", notifOutcome.message);
                        call.resolve(ret);
                        return;
                    }
                    // No Telegram notification found: if Telegram is installed, bring it to front and check if a chat is open
                    if (telegramPkg != null) {
                        Intent launchTg = pm.getLaunchIntentForPackage(telegramPkg);
                        if (launchTg != null) {
                            launchTg.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            ctx.startActivity(launchTg);
                            try {
                                Thread.sleep(850L);
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                            }
                            if (JarvisAccessibilityService.isTelegramChatCurrentlyOpen()) {
                                JarvisAccessibilityService.ActionOutcome chatOutcome = acc.sendTelegramInOpenChat(text);
                                JSObject ret = new JSObject();
                                ret.put("success", chatOutcome.success);
                                ret.put("status", chatOutcome.status);
                                ret.put("matchStage", "active_chat_header");
                                ret.put("message", chatOutcome.message);
                                call.resolve(ret);
                                return;
                            }
                        }
                    }
                    resolveFailure(
                        call,
                        telegramPkg == null
                            ? "Telegram is not installed on your Android device."
                            : "No active Telegram notification or open Telegram chat found. Tell me who to message on Telegram."
                    );
                } catch (Exception e) {
                    resolveFailure(call, "Telegram reply failed: " + e.getMessage());
                }
            });
            return;
        }

        // Mode 4: Specific recipient (@username, phone number, or contact/chat name) — Verified 4-Gate Resolution
        if (telegramPkg == null) {
            resolveFailure(call, "Telegram is not installed on your Android device.");
            return;
        }

        boolean explicitUsernameHandle = rawRecipient.startsWith("@")
            || (!rawRecipient.contains(" ") && rawRecipient.contains("_") && rawRecipient.length() >= 4);
        String phoneDigits = rawRecipient.replaceAll("[^\\d]", "");
        boolean looksLikePhone = !rawRecipient.matches(".*[a-zA-Z].*") && phoneDigits.length() >= 7;

        if (acc == null) {
            JSObject ret = new JSObject();
            ret.put("success", false);
            ret.put("status", "accessibility_required");
            ret.put("requiresAccessibility", true);
            ret.put("message", "Enable JARVIS Screen Control in Android Accessibility settings so JARVIS can safely verify Telegram Main Chats, Contacts, and Search before sending.");
            call.resolve(ret);
            return;
        }

        try {
            boolean launched = false;
            if (explicitUsernameHandle) {
                Uri tgUri = Uri.parse("tg://resolve?domain=" + Uri.encode(cleanRecipient));
                Intent tgIntent = new Intent(Intent.ACTION_VIEW, tgUri);
                tgIntent.setPackage(telegramPkg);
                tgIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (tgIntent.resolveActivity(pm) != null) {
                    ctx.startActivity(tgIntent);
                    launched = true;
                }
            } else if (looksLikePhone) {
                Uri phoneUri = Uri.parse("tg://resolve?phone=" + Uri.encode(phoneDigits));
                Intent phoneIntent = new Intent(Intent.ACTION_VIEW, phoneUri);
                phoneIntent.setPackage(telegramPkg);
                phoneIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (phoneIntent.resolveActivity(pm) != null) {
                    ctx.startActivity(phoneIntent);
                    launched = true;
                }
            }

            if (!launched) {
                Intent launchTg = pm.getLaunchIntentForPackage(telegramPkg);
                if (launchTg == null) {
                    resolveFailure(call, "Telegram could not be launched on this Android device.");
                    return;
                }
                launchTg.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(launchTg);
            }

            final boolean shouldAutoSend = Boolean.TRUE.equals(autoSend);
            final boolean isPhone = looksLikePhone;
            final boolean isHandle = explicitUsernameHandle;
            bgExecutor.execute(() -> {
                try {
                    JarvisAccessibilityService.ActionOutcome outcome = acc.sendTelegramVerified(
                        rawRecipient,
                        candidateNames,
                        text,
                        shouldAutoSend,
                        isPhone,
                        isHandle
                    );
                    JSObject ret = new JSObject();
                    ret.put("success", outcome.success);
                    ret.put("status", outcome.status);
                    if (!outcome.matchedContact.isEmpty()) {
                        ret.put("matchedContact", outcome.matchedContact);
                    }
                    if (!outcome.matchStage.isEmpty()) {
                        ret.put("matchStage", outcome.matchStage);
                    }
                    if (outcome.candidates != null && !outcome.candidates.isEmpty()) {
                        com.getcapacitor.JSArray candArr = new com.getcapacitor.JSArray();
                        for (String c : outcome.candidates) {
                            candArr.put(c);
                        }
                        ret.put("candidates", candArr);
                    }
                    ret.put("message", outcome.message);
                    call.resolve(ret);
                } catch (Exception e) {
                    resolveFailure(call, "Telegram verified send failed: " + e.getMessage());
                }
            });
        } catch (Exception e) {
            resolveFailure(call, "Telegram launch failed: " + e.getMessage());
        }
    }

    @PluginMethod
    public void openWhatsAppStatus(PluginCall call) {
        String rawContact = call.getString("contactName", "");
        final String contactName = rawContact != null ? rawContact.trim() : "";
        Context ctx = getContext();
        PackageManager pm = ctx.getPackageManager();

        JarvisAccessibilityService accCheck = JarvisAccessibilityService.getInstance();
        String fgPkg = accCheck != null ? accCheck.getForegroundPackageName() : "";
        Intent launchWa = null;
        if ("com.whatsapp.w4b".equals(fgPkg)) {
            launchWa = pm.getLaunchIntentForPackage("com.whatsapp.w4b");
        }
        if (launchWa == null) {
            launchWa = pm.getLaunchIntentForPackage("com.whatsapp");
        }
        if (launchWa == null) {
            launchWa = pm.getLaunchIntentForPackage("com.whatsapp.w4b");
        }
        if (launchWa == null) {
            resolveFailure(call, "WhatsApp is not installed on your Android device.");
            return;
        }

        if (!"com.whatsapp".equals(fgPkg) && !"com.whatsapp.w4b".equals(fgPkg)) {
            try {
                launchWa.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(launchWa);
            } catch (Exception e) {
                resolveFailure(call, "Could not launch WhatsApp: " + e.getMessage());
                return;
            }
        }

        bgExecutor.execute(() -> {
            try {
                JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                if (acc == null) {
                    JSObject ret = new JSObject();
                    ret.put("success", false);
                    ret.put("status", "accessibility_required");
                    ret.put("requiresAccessibility", true);
                    ret.put("message", "Opened WhatsApp. Enable JARVIS Screen Control in Android Accessibility settings so JARVIS can automatically open Statuses.");
                    call.resolve(ret);
                    return;
                }
                JarvisAccessibilityService.ActionOutcome outcome = acc.openWhatsAppStatus(contactName);
                JSObject ret = new JSObject();
                ret.put("success", outcome.success);
                ret.put("status", outcome.status);
                if (!outcome.matchedContact.isEmpty()) {
                    ret.put("matchedContact", outcome.matchedContact);
                }
                if (!outcome.matchStage.isEmpty()) {
                    ret.put("matchStage", outcome.matchStage);
                }
                ret.put("message", outcome.message);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "WhatsApp Status navigation failed: " + e.getMessage());
            }
        });
    }

    @Nullable
    private String findInstalledFacebookPackage(PackageManager pm) {
        // Strictly use main Facebook app or Facebook Lite for in-app Stories & Chats (NEVER standalone Messenger com.facebook.orca)
        String[] pkgs = new String[]{
            "com.facebook.katana",
            "com.facebook.lite"
        };
        for (String pkg : pkgs) {
            try {
                if (pm.getLaunchIntentForPackage(pkg) != null) {
                    return pkg;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    @PluginMethod
    public void openFacebookStories(PluginCall call) {
        String rawUser = call.getString("username", "");
        if (rawUser == null || rawUser.trim().isEmpty()) {
            rawUser = call.getString("contactName", "");
        }
        final String username = rawUser != null ? rawUser.trim() : "";
        Context ctx = getContext();
        PackageManager pm = ctx.getPackageManager();
        String fbPkg = findInstalledFacebookPackage(pm);
        if (fbPkg == null) {
            resolveFailure(call, "Facebook is not installed on your Android device.");
            return;
        }

        Intent launchFb = pm.getLaunchIntentForPackage(fbPkg);
        if (launchFb == null) {
            resolveFailure(call, "Facebook could not be launched on your Android device.");
            return;
        }

        try {
            launchFb.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(launchFb);
        } catch (Exception e) {
            resolveFailure(call, "Could not launch Facebook: " + e.getMessage());
            return;
        }

        bgExecutor.execute(() -> {
            try {
                JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                if (acc == null) {
                    JSObject ret = new JSObject();
                    ret.put("success", false);
                    ret.put("status", "accessibility_required");
                    ret.put("requiresAccessibility", true);
                    ret.put("message", "Opened Facebook. Enable JARVIS Screen Control in Android Accessibility settings so JARVIS can automatically open Stories.");
                    call.resolve(ret);
                    return;
                }
                JarvisAccessibilityService.ActionOutcome outcome = acc.openFacebookStories(username);
                JSObject ret = new JSObject();
                ret.put("success", outcome.success);
                ret.put("status", outcome.status);
                if (!outcome.matchedContact.isEmpty()) {
                    ret.put("matchedContact", outcome.matchedContact);
                }
                if (!outcome.matchStage.isEmpty()) {
                    ret.put("matchStage", outcome.matchStage);
                }
                ret.put("message", outcome.message);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Facebook Stories navigation failed: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void sendFacebook(PluginCall call) {
        String rawRecipient = call.getString("recipient", "").trim();
        String cleanRecipient = rawRecipient.replaceAll("^@+", "").trim();
        String text = call.getString("text", "").trim();
        String rawMode = call.getString("mode", "auto");
        String mode = rawMode != null ? rawMode.trim().toLowerCase(Locale.ROOT) : "auto";
        Boolean autoSend = call.getBoolean("autoSend", true);

        List<String> candidateNames = new ArrayList<>();
        try {
            com.getcapacitor.JSArray candArr = call.getArray("candidateNames");
            if (candArr != null) {
                for (int i = 0; i < candArr.length(); i++) {
                    String val = candArr.optString(i, "").trim();
                    if (!val.isEmpty()) {
                        candidateNames.add(val);
                    }
                }
            }
        } catch (Exception ignored) {
        }

        if (text.isEmpty()) {
            resolveFailure(call, "Please provide the message text to send on Facebook.");
            return;
        }

        Context ctx = getContext();
        PackageManager pm = ctx.getPackageManager();
        String fbPkg = findInstalledFacebookPackage(pm);
        JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();

        boolean explicitNotificationMode = "notification".equals(mode);
        boolean openChatAlreadyActive = JarvisAccessibilityService.isFacebookChatCurrentlyOpen();

        if (explicitNotificationMode) {
            if (acc == null) {
                JSObject ret = new JSObject();
                ret.put("success", false);
                ret.put("status", "accessibility_required");
                ret.put("requiresAccessibility", true);
                ret.put("message", "Enable JARVIS Screen Control in Android Accessibility settings to reply to Facebook notifications hands-free.");
                call.resolve(ret);
                return;
            }
            bgExecutor.execute(() -> {
                try {
                    JarvisAccessibilityService.ActionOutcome outcome = acc.replyToFacebookNotification(cleanRecipient, text);
                    JSObject ret = new JSObject();
                    ret.put("success", outcome.success);
                    ret.put("status", outcome.status);
                    ret.put("matchedContact", outcome.matchedContact);
                    ret.put("matchStage", outcome.matchStage);
                    ret.put("message", outcome.message);
                    call.resolve(ret);
                } catch (Exception e) {
                    resolveFailure(call, "Facebook notification reply failed: " + e.getMessage());
                }
            });
            return;
        }

        boolean matchesActiveChat = openChatAlreadyActive
            && (cleanRecipient.isEmpty() || JarvisAccessibilityService.isFacebookChatOpenForRecipient(cleanRecipient, candidateNames));

        if ("open_chat".equals(mode) || (Boolean.TRUE.equals(autoSend) && matchesActiveChat)) {
            if (acc == null) {
                JSObject ret = new JSObject();
                ret.put("success", false);
                ret.put("status", "accessibility_required");
                ret.put("requiresAccessibility", true);
                ret.put("message", "Enable JARVIS Screen Control in Android Accessibility settings so JARVIS can type and send inside the open Facebook chat.");
                call.resolve(ret);
                return;
            }
            if (!openChatAlreadyActive) {
                resolveFailure(call, "No open Facebook in-app chat detected on screen right now.");
                return;
            }
            bgExecutor.execute(() -> {
                try {
                    JarvisAccessibilityService.ActionOutcome outcome = acc.sendFacebookInOpenChat(text);
                    JSObject ret = new JSObject();
                    ret.put("success", outcome.success);
                    ret.put("status", outcome.status);
                    ret.put("matchedContact", !cleanRecipient.isEmpty() ? cleanRecipient : outcome.matchedContact);
                    ret.put("matchStage", "active_chat_header");
                    ret.put("message", outcome.message);
                    call.resolve(ret);
                } catch (Exception e) {
                    resolveFailure(call, "Facebook open-chat reply failed: " + e.getMessage());
                }
            });
            return;
        }

        // Empty recipient & outside Facebook -> check Notification Shade first, then active Facebook open chat
        if (cleanRecipient.isEmpty()) {
            if (acc == null) {
                JSObject ret = new JSObject();
                ret.put("success", false);
                ret.put("status", "accessibility_required");
                ret.put("requiresAccessibility", true);
                ret.put("message", "Enable JARVIS Screen Control in Android Accessibility settings so JARVIS can reply to Facebook notifications or open chats hands-free.");
                call.resolve(ret);
                return;
            }
            bgExecutor.execute(() -> {
                try {
                    JarvisAccessibilityService.ActionOutcome notifOutcome = acc.replyToFacebookNotification("", text);
                    if (notifOutcome.success) {
                        JSObject ret = new JSObject();
                        ret.put("success", true);
                        ret.put("status", "sent");
                        ret.put("matchStage", "notification_reply");
                        ret.put("message", notifOutcome.message);
                        call.resolve(ret);
                        return;
                    }
                    if (fbPkg != null) {
                        Intent launchFb = pm.getLaunchIntentForPackage(fbPkg);
                        if (launchFb != null) {
                            launchFb.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            ctx.startActivity(launchFb);
                            try {
                                Thread.sleep(850L);
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                            }
                            if (JarvisAccessibilityService.isFacebookChatCurrentlyOpen()) {
                                JarvisAccessibilityService.ActionOutcome chatOutcome = acc.sendFacebookInOpenChat(text);
                                JSObject ret = new JSObject();
                                ret.put("success", chatOutcome.success);
                                ret.put("status", chatOutcome.status);
                                ret.put("matchStage", "active_chat_header");
                                ret.put("message", chatOutcome.message);
                                call.resolve(ret);
                                return;
                            }
                        }
                    }
                    resolveFailure(
                        call,
                        fbPkg == null
                            ? "Facebook is not installed on your Android device."
                            : "No active Facebook notification or open Facebook chat found. Tell me who to message on Facebook."
                    );
                } catch (Exception e) {
                    resolveFailure(call, "Facebook reply failed: " + e.getMessage());
                }
            });
            return;
        }

        if (fbPkg == null) {
            resolveFailure(call, "Facebook is not installed on your Android device.");
            return;
        }

        if (acc == null) {
            JSObject ret = new JSObject();
            ret.put("success", false);
            ret.put("status", "accessibility_required");
            ret.put("requiresAccessibility", true);
            ret.put("message", "Enable JARVIS Screen Control in Android Accessibility settings so JARVIS can safely verify your Facebook contact before sending.");
            call.resolve(ret);
            return;
        }

        Intent launchFb = pm.getLaunchIntentForPackage(fbPkg);
        if (launchFb == null) {
            resolveFailure(call, "Facebook could not be launched on this Android device.");
            return;
        }

        try {
            launchFb.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(launchFb);
            final boolean shouldAutoSend = Boolean.TRUE.equals(autoSend);
            bgExecutor.execute(() -> {
                try {
                    JarvisAccessibilityService.ActionOutcome outcome = acc.sendFacebookVerified(
                        rawRecipient,
                        candidateNames,
                        text,
                        shouldAutoSend
                    );
                    JSObject ret = new JSObject();
                    ret.put("success", outcome.success);
                    ret.put("status", outcome.status);
                    if (!outcome.matchedContact.isEmpty()) {
                        ret.put("matchedContact", outcome.matchedContact);
                    }
                    if (!outcome.matchStage.isEmpty()) {
                        ret.put("matchStage", outcome.matchStage);
                    }
                    if (outcome.candidates != null && !outcome.candidates.isEmpty()) {
                        com.getcapacitor.JSArray candArr = new com.getcapacitor.JSArray();
                        for (String c : outcome.candidates) {
                            candArr.put(c);
                        }
                        ret.put("candidates", candArr);
                    }
                    ret.put("message", outcome.message);
                    call.resolve(ret);
                } catch (Exception e) {
                    resolveFailure(call, "Facebook verified send failed: " + e.getMessage());
                }
            });
        } catch (Exception e) {
            resolveFailure(call, "Facebook launch failed: " + e.getMessage());
        }
    }

    @PluginMethod
    public void openInstagramStories(PluginCall call) {
        String rawUser = call.getString("username", "");
        final String username = rawUser != null ? rawUser.trim() : "";
        Context ctx = getContext();
        PackageManager pm = ctx.getPackageManager();

        Intent launchIg = pm.getLaunchIntentForPackage("com.instagram.android");
        if (launchIg == null) {
            resolveFailure(call, "Instagram is not installed on your Android device.");
            return;
        }

        try {
            launchIg.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(launchIg);
        } catch (Exception e) {
            resolveFailure(call, "Could not launch Instagram: " + e.getMessage());
            return;
        }

        bgExecutor.execute(() -> {
            try {
                JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                if (acc == null) {
                    JSObject ret = new JSObject();
                    ret.put("success", false);
                    ret.put("status", "accessibility_required");
                    ret.put("requiresAccessibility", true);
                    ret.put("message", "Opened Instagram. Enable JARVIS Screen Control in Android Accessibility settings so JARVIS can automatically open Stories.");
                    call.resolve(ret);
                    return;
                }
                JarvisAccessibilityService.ActionOutcome outcome = acc.openInstagramStories(username);
                JSObject ret = new JSObject();
                ret.put("success", outcome.success);
                ret.put("status", outcome.status);
                if (!outcome.matchedContact.isEmpty()) {
                    ret.put("matchedContact", outcome.matchedContact);
                }
                if (!outcome.matchStage.isEmpty()) {
                    ret.put("matchStage", outcome.matchStage);
                }
                ret.put("message", outcome.message);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Instagram Stories navigation failed: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void tapStoryAtCoordinates(PluginCall call) {
        final String appHint = call.getString("app", "whatsapp");
        final Integer rawX = call.getInt("x", 0);
        final Integer rawY = call.getInt("y", 0);
        final String label = call.getString("label", "");
        final int x = rawX != null ? rawX : 0;
        final int y = rawY != null ? rawY : 0;

        bgExecutor.execute(() -> {
            try {
                JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                if (acc == null) {
                    JSObject ret = new JSObject();
                    ret.put("success", false);
                    ret.put("status", "accessibility_required");
                    ret.put("requiresAccessibility", true);
                    ret.put("message", "Accessibility service is not active.");
                    call.resolve(ret);
                    return;
                }
                JarvisAccessibilityService.ActionOutcome outcome = acc.tapStoryCoordinateAndVerify(appHint, x, y, label);
                JSObject ret = new JSObject();
                ret.put("success", outcome.success);
                ret.put("status", outcome.status);
                ret.put("viewerOpened", "viewer_open".equals(outcome.status));
                if (!outcome.matchedContact.isEmpty()) {
                    ret.put("matchedContact", outcome.matchedContact);
                }
                ret.put("message", outcome.message);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Story coordinate tap failed: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void controlStoryViewer(PluginCall call) {
        String rawAction = call.getString("action", "next");
        final String action = rawAction != null ? rawAction.trim() : "next";
        String rawApp = call.getString("app", "auto");
        final String appHint = rawApp != null ? rawApp.trim().toLowerCase(Locale.ROOT) : "auto";
        Integer rawCount = call.getInt("count", 1);
        final int count = rawCount != null ? Math.max(1, Math.min(5, rawCount)) : 1;

        Context ctx = getContext();
        PackageManager pm = ctx.getPackageManager();

        bgExecutor.execute(() -> {
            try {
                JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                if (acc == null) {
                    JSObject ret = new JSObject();
                    ret.put("success", false);
                    ret.put("status", "accessibility_required");
                    ret.put("requiresAccessibility", true);
                    ret.put("message", "Enable JARVIS Screen Control in Android Accessibility settings to play, skip, or control stories and statuses.");
                    call.resolve(ret);
                    return;
                }

                String fgPkg = acc.getForegroundPackageName();
                String normalizedAction = action.toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
                boolean isPlayOrOpen = "play".equals(normalizedAction) || "start".equals(normalizedAction)
                    || "resume".equals(normalizedAction) || "open".equals(normalizedAction);

                // Recover foreground cleanly if JARVIS UI or launcher is currently focused
                if (!acc.isStoryCapablePackage(fgPkg) && !"close".equals(normalizedAction)
                        && !"exit".equals(normalizedAction) && !"dismiss".equals(normalizedAction)) {
                    String recoverPkg = null;
                    if ("instagram".equals(appHint) || "ig".equals(appHint)) {
                        recoverPkg = "com.instagram.android";
                    } else if ("whatsapp".equals(appHint) || "wa".equals(appHint)) {
                        recoverPkg = pm.getLaunchIntentForPackage("com.whatsapp") != null ? "com.whatsapp" : "com.whatsapp.w4b";
                    } else if ("facebook".equals(appHint) || "fb".equals(appHint)) {
                        recoverPkg = findInstalledFacebookPackage(pm);
                    } else if (!acc.getLastStoryAppPackage().isEmpty()) {
                        recoverPkg = acc.getLastStoryAppPackage();
                    }

                    if (recoverPkg != null) {
                        Intent recoverIntent = pm.getLaunchIntentForPackage(recoverPkg);
                        if (recoverIntent != null) {
                            recoverIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            ctx.startActivity(recoverIntent);
                            try {
                                Thread.sleep(850L);
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                            }
                            if (isPlayOrOpen) {
                                JarvisAccessibilityService.ActionOutcome playOutcome;
                                if ("com.instagram.android".equalsIgnoreCase(recoverPkg)) {
                                    playOutcome = acc.openInstagramStories(null);
                                } else if ("com.facebook.katana".equalsIgnoreCase(recoverPkg)
                                        || "com.facebook.lite".equalsIgnoreCase(recoverPkg)) {
                                    playOutcome = acc.openFacebookStories(null);
                                } else {
                                    playOutcome = acc.openWhatsAppStatus(null);
                                }
                                JSObject ret = new JSObject();
                                ret.put("success", playOutcome.success);
                                ret.put("message", playOutcome.message);
                                call.resolve(ret);
                                return;
                            }
                        }
                    }
                }

                JarvisAccessibilityService.ActionOutcome outcome = acc.controlStoryOrStatus(action, count, appHint);
                JSObject ret = new JSObject();
                ret.put("success", outcome.success);
                ret.put("message", outcome.message);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Story control failed: " + e.getMessage());
            }
        });
    }

    private String normalizeWhatsAppPhone(String rawPhone) {
        if (rawPhone == null) return "";
        String digits = rawPhone.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return "";
        if (digits.startsWith("00") && digits.length() > 10) {
            digits = digits.substring(2);
        }
        if (digits.startsWith("0") && digits.length() == 11) {
            digits = digits.substring(1);
        }
        // WhatsApp deep links require country code for 10-digit local numbers
        if (digits.length() == 10) {
            String countryIso = "";
            try {
                TelephonyManager tm = (TelephonyManager) getContext().getSystemService(Context.TELEPHONY_SERVICE);
                if (tm != null && tm.getNetworkCountryIso() != null) {
                    countryIso = tm.getNetworkCountryIso().trim().toUpperCase(Locale.ROOT);
                }
            } catch (Exception ignored) {
            }
            if (countryIso.isEmpty()) {
                countryIso = Locale.getDefault().getCountry().toUpperCase(Locale.ROOT);
            }
            if ("US".equals(countryIso) || "CA".equals(countryIso)) {
                digits = "1" + digits;
            } else if ("GB".equals(countryIso) || "UK".equals(countryIso)) {
                digits = "44" + digits;
            } else {
                // Default to +91 for Indian 10-digit mobile numbers
                digits = "91" + digits;
            }
        }
        return digits;
    }

    @PluginMethod
    public void sendWhatsApp(PluginCall call) {
        String rawPhone = call.getString("phone", "");
        String contactName = call.getString("contactName", "").trim();
        String phone = normalizeWhatsAppPhone(rawPhone);
        if (phone.isEmpty() && !contactName.isEmpty() && getPermissionState("contacts") != PermissionState.GRANTED) {
            requestPermissionForAlias("contacts", call, "sendWhatsAppContactsPermsCallback");
            return;
        }
        executeSendWhatsApp(call);
    }

    @PermissionCallback
    private void sendWhatsAppContactsPermsCallback(PluginCall call) {
        executeSendWhatsApp(call);
    }

    private void executeSendWhatsApp(PluginCall call) {
        String rawPhone = call.getString("phone", "");
        String contactName = call.getString("contactName", "").trim();
        String text = call.getString("text", "");
        Boolean autoSend = call.getBoolean("autoSend", true);
        Context ctx = getContext();
        PackageManager pm = ctx.getPackageManager();

        String phone = normalizeWhatsAppPhone(rawPhone);

        // If no phone digits provided but a contact name is given, resolve phonetically from Android Phonebook
        if (phone.isEmpty() && !contactName.isEmpty() && getPermissionState("contacts") == PermissionState.GRANTED) {
            List<NativePhoneContact> matches = queryAndroidPhonebook(contactName, 5);
            NativePhoneContact winner = pickClearPhonebookWinner(matches);
            if (winner != null && !winner.phones.isEmpty()) {
                phone = normalizeWhatsAppPhone(winner.phones.get(0));
                contactName = winner.displayName;
            }
        }

        try {
            // Mode A: Direct WhatsApp chat by normalized phone number
            if (!phone.isEmpty()) {
                boolean armedAutoSend = false;
                if (Boolean.TRUE.equals(autoSend) && text != null && !text.trim().isEmpty()) {
                    armedAutoSend = JarvisAccessibilityService.armWhatsAppAutoSend(text, "");
                }

                String url = "whatsapp://send?phone=" + phone + "&text=" + Uri.encode(text != null ? text : "");
                Uri uri = Uri.parse(url);

                String[] packages = new String[]{"com.whatsapp", "com.whatsapp.w4b"};
                for (String pkg : packages) {
                    Intent waIntent = new Intent(Intent.ACTION_VIEW, uri);
                    waIntent.setPackage(pkg);
                    waIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    if (waIntent.resolveActivity(pm) != null) {
                        ctx.startActivity(waIntent);
                        String targetLabel = !contactName.isEmpty() ? contactName + " (" + phone + ")" : phone;
                        String msg = armedAutoSend
                            ? "Sending WhatsApp message automatically to " + targetLabel
                            : "Opened WhatsApp chat for " + targetLabel;
                        resolveSuccess(call, msg);
                        return;
                    }
                }

                Intent genericWa = new Intent(Intent.ACTION_VIEW, uri);
                genericWa.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(genericWa);
                resolveSuccess(call, armedAutoSend ? "Sending WhatsApp message automatically" : "Opened WhatsApp");
                return;
            }

            // Mode B: No phone number — open WhatsApp & use Accessibility in-app search for contact/group name
            if (!contactName.isEmpty()) {
                Intent waLaunch = pm.getLaunchIntentForPackage("com.whatsapp");
                if (waLaunch == null) {
                    waLaunch = pm.getLaunchIntentForPackage("com.whatsapp.w4b");
                }
                if (waLaunch != null) {
                    boolean armedSearchSend = Boolean.TRUE.equals(autoSend)
                        && JarvisAccessibilityService.armWhatsAppAutoSend(text, contactName);
                    waLaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(waLaunch);
                    resolveSuccess(
                        call,
                        armedSearchSend
                            ? "Searching \"" + contactName + "\" in WhatsApp and sending message automatically"
                            : "Opened WhatsApp for " + contactName
                    );
                    return;
                }
            }

            // Mode C: Message without recipient — if a WhatsApp chat is ALREADY open on screen, reply directly in-place!
            if (Boolean.TRUE.equals(autoSend)
                && text != null
                && !text.trim().isEmpty()
                && JarvisAccessibilityService.isWhatsAppChatCurrentlyOpen()
                && JarvisAccessibilityService.armWhatsAppAutoSend(text, "")) {
                resolveSuccess(call, "Typing and sending WhatsApp reply in the currently open chat");
                return;
            }

            // Fallback Mode C: Open WhatsApp contact picker with prefilled text
            String url = "whatsapp://send?text=" + Uri.encode(text != null ? text : "");
            Intent genericWa = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            genericWa.setPackage("com.whatsapp");
            genericWa.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (genericWa.resolveActivity(pm) == null) {
                genericWa.setPackage(null);
            }
            ctx.startActivity(genericWa);
            resolveSuccess(call, "Opened WhatsApp with your message");
        } catch (Exception e) {
            resolveFailure(call, "WhatsApp is not installed or failed to open: " + e.getMessage());
        }
    }

    @PluginMethod
    public void videoCallWhatsApp(PluginCall call) {
        String rawPhone = call.getString("phone", "");
        String contactName = call.getString("contactName", "").trim();
        String phone = normalizeWhatsAppPhone(rawPhone);
        if (phone.isEmpty() && !contactName.isEmpty() && getPermissionState("contacts") != PermissionState.GRANTED) {
            requestPermissionForAlias("contacts", call, "videoCallWhatsAppContactsPermsCallback");
            return;
        }
        executeVideoCallWhatsApp(call);
    }

    @PermissionCallback
    private void videoCallWhatsAppContactsPermsCallback(PluginCall call) {
        executeVideoCallWhatsApp(call);
    }

    private void executeVideoCallWhatsApp(PluginCall call) {
        String rawPhone = call.getString("phone", "");
        String contactName = call.getString("contactName", "").trim();
        Context ctx = getContext();
        PackageManager pm = ctx.getPackageManager();

        // Ensure WhatsApp or WhatsApp Business is actually installed before doing anything
        String installedWhatsAppPkg = null;
        if (pm.getLaunchIntentForPackage("com.whatsapp") != null) {
            installedWhatsAppPkg = "com.whatsapp";
        } else if (pm.getLaunchIntentForPackage("com.whatsapp.w4b") != null) {
            installedWhatsAppPkg = "com.whatsapp.w4b";
        }
        if (installedWhatsAppPkg == null) {
            resolveFailure(call, "WhatsApp is not installed on your Android device.");
            return;
        }

        String phone = normalizeWhatsAppPhone(rawPhone);

        // If no phone digits provided but a contact name is given, resolve phonetically from Android Phonebook
        if (phone.isEmpty() && !contactName.isEmpty() && getPermissionState("contacts") == PermissionState.GRANTED) {
            List<NativePhoneContact> matches = queryAndroidPhonebook(contactName, 5);
            NativePhoneContact winner = pickClearPhonebookWinner(matches);
            if (winner != null && !winner.phones.isEmpty()) {
                phone = normalizeWhatsAppPhone(winner.phones.get(0));
                contactName = winner.displayName;
            } else if (matches.size() > 1) {
                StringBuilder names = new StringBuilder();
                int show = Math.min(3, matches.size());
                for (int i = 0; i < show; i++) {
                    if (i > 0) names.append(", ");
                    names.append(matches.get(i).displayName);
                }
                resolveFailure(call, "Multiple contacts closely matched \"" + contactName + "\": " + names + ". Please specify which one.");
                return;
            }
        }

        if (phone.isEmpty() && contactName.isEmpty()) {
            resolveFailure(call, "Please specify a contact name or phone number for the WhatsApp video call.");
            return;
        }

        try {
            // Mode A: Direct WhatsApp chat by normalized phone number, then Accessibility auto-taps Video Call
            if (!phone.isEmpty()) {
                boolean armedVideoCall = JarvisAccessibilityService.armWhatsAppVideoCall(contactName, true);
                Uri uri = Uri.parse("whatsapp://send?phone=" + phone);
                String[] packages = new String[]{"com.whatsapp", "com.whatsapp.w4b"};
                for (String pkg : packages) {
                    Intent waIntent = new Intent(Intent.ACTION_VIEW, uri);
                    waIntent.setPackage(pkg);
                    waIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    if (waIntent.resolveActivity(pm) != null) {
                        ctx.startActivity(waIntent);
                        String targetLabel = !contactName.isEmpty() ? contactName + " (" + phone + ")" : phone;
                        String msg = armedVideoCall
                            ? "Opening WhatsApp chat for " + targetLabel + " and starting video call"
                            : "Opened WhatsApp chat for " + targetLabel + ". Enable JARVIS Accessibility Service in Settings to auto-tap Video Call.";
                        resolveSuccess(call, msg);
                        return;
                    }
                }

                Intent genericWa = new Intent(Intent.ACTION_VIEW, uri);
                genericWa.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(genericWa);
                resolveSuccess(
                    call,
                    armedVideoCall
                        ? "Opening WhatsApp chat and starting video call"
                        : "Opened WhatsApp chat. Enable JARVIS Accessibility Service in Settings to auto-tap Video Call."
                );
                return;
            }

            // Mode B: No phone digits — open WhatsApp & use Accessibility in-app search + auto-tap Video Call
            Intent waLaunch = pm.getLaunchIntentForPackage(installedWhatsAppPkg);
            if (waLaunch != null) {
                boolean armedSearchVideo = JarvisAccessibilityService.armWhatsAppVideoCall(contactName, false);
                waLaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                ctx.startActivity(waLaunch);
                resolveSuccess(
                    call,
                    armedSearchVideo
                        ? "Searching \"" + contactName + "\" in WhatsApp and starting video call"
                        : "Opened WhatsApp for " + contactName + ". Enable JARVIS Accessibility Service in Settings to auto-tap Video Call."
                );
                return;
            }

            resolveFailure(call, "Could not launch WhatsApp for video call.");
        } catch (Exception e) {
            resolveFailure(call, "WhatsApp video call failed: " + e.getMessage());
        }
    }

    @PluginMethod
    public void makeCall(PluginCall call) {
        String phone = call.getString("phoneNumber", "").trim();
        String contactName = call.getString("contactName", "").trim();
        if (phone.isEmpty() && !contactName.isEmpty() && getPermissionState("contacts") != PermissionState.GRANTED) {
            requestPermissionForAlias("contacts", call, "makeCallContactsPermsCallback");
            return;
        }
        executeMakeCallAfterContactsCheck(call);
    }

    @PermissionCallback
    private void makeCallContactsPermsCallback(PluginCall call) {
        executeMakeCallAfterContactsCheck(call);
    }

    private void executeMakeCallAfterContactsCheck(PluginCall call) {
        String phone = call.getString("phoneNumber", "").trim();
        String contactName = call.getString("contactName", "").trim();
        Boolean directCall = call.getBoolean("direct", true);

        if (phone.isEmpty() && !contactName.isEmpty() && getPermissionState("contacts") == PermissionState.GRANTED) {
            List<NativePhoneContact> matches = queryAndroidPhonebook(contactName, 5);
            NativePhoneContact winner = pickClearPhonebookWinner(matches);
            if (winner != null && !winner.phones.isEmpty()) {
                phone = winner.phones.get(0).trim();
                contactName = winner.displayName;
            } else if (matches.size() > 1) {
                StringBuilder names = new StringBuilder();
                int show = Math.min(3, matches.size());
                for (int i = 0; i < show; i++) {
                    if (i > 0) names.append(", ");
                    names.append(matches.get(i).displayName);
                }
                resolveFailure(call, "Multiple contacts closely matched \"" + contactName + "\": " + names + ". Please specify which one.");
                return;
            }
        }

        if (phone.isEmpty()) {
            if (!contactName.isEmpty()) {
                try {
                    Intent dialerIntent = new Intent(Intent.ACTION_DIAL);
                    dialerIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    getContext().startActivity(dialerIntent);
                    String reason = getPermissionState("contacts") != PermissionState.GRANTED
                        ? "Opened Phone Dialer for \"" + contactName + "\" (Grant Contacts permission in Settings for direct calling)."
                        : "Could not find \"" + contactName + "\" in Contacts; opened Phone Dialer.";
                    resolveSuccess(call, reason);
                    return;
                } catch (Exception ignored) {
                }
            }
            resolveFailure(call, "Missing phone number to call.");
            return;
        }

        if (Boolean.TRUE.equals(directCall)) {
            com.jarvis.assistant.bridge.JarvisPhoneBridgeClient bridgeClient =
                com.jarvis.assistant.bridge.JarvisPhoneBridgeClient.getInstance(getContext());
            if (bridgeClient.isCompanionAppInstalled()) {
                int simSlot = call.getInt("simSlot", -1);
                if (bridgeClient.placeCall(phone, simSlot)) {
                    resolveSuccess(call, "Calling " + phone + " via JARVIS Phone bridge");
                    return;
                }
            }
            if (getPermissionState("callPhone") != PermissionState.GRANTED) {
                call.getData().put("resolvedPhone", phone);
                requestPermissionForAlias("callPhone", call, "callPhonePermsCallback");
                return;
            }
        }
        executePhoneCallIntent(call, phone, Boolean.TRUE.equals(directCall));
    }

    @PermissionCallback
    private void callPhonePermsCallback(PluginCall call) {
        String resolved = call.getString("resolvedPhone", "");
        String phone = !resolved.isEmpty() ? resolved : call.getString("phoneNumber", "").trim();
        boolean granted = getPermissionState("callPhone") == PermissionState.GRANTED;
        executePhoneCallIntent(call, phone, granted);
    }

    private void executePhoneCallIntent(PluginCall call, String phone, boolean useDirectActionCall) {
        try {
            if (useDirectActionCall && !phone.isEmpty()) {
                com.jarvis.assistant.bridge.JarvisPhoneBridgeClient bridgeClient =
                    com.jarvis.assistant.bridge.JarvisPhoneBridgeClient.getInstance(getContext());
                if (bridgeClient.isCompanionAppInstalled() && bridgeClient.placeCall(phone, -1)) {
                    resolveSuccess(call, "Calling " + phone + " via JARVIS Phone bridge");
                    return;
                }
            }
            String action = useDirectActionCall ? Intent.ACTION_CALL : Intent.ACTION_DIAL;
            Intent intent = new Intent(action);
            if (!phone.isEmpty()) {
                intent.setData(Uri.fromParts("tel", phone, null));
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
            resolveSuccess(
                call,
                useDirectActionCall
                    ? "Calling " + phone + " directly"
                    : "Opened phone dialer for " + phone
            );
        } catch (Exception e) {
            try {
                Intent dialIntent = new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null));
                dialIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(dialIntent);
                resolveSuccess(call, "Opened phone dialer for " + phone);
            } catch (Exception ex) {
                resolveFailure(call, "Call failed: " + ex.getMessage());
            }
        }
    }

    @PluginMethod
    public void sendSms(PluginCall call) {
        String phone = call.getString("phoneNumber", "").trim();
        String message = call.getString("message", "");
        try {
            Intent intent = new Intent(Intent.ACTION_SENDTO);
            intent.setData(Uri.parse("smsto:" + Uri.encode(phone)));
            intent.putExtra("sms_body", message);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
            resolveSuccess(call, "Opened native SMS composer for " + phone);
        } catch (Exception e) {
            resolveFailure(call, "SMS intent failed: " + e.getMessage());
        }
    }

    @PluginMethod
    public void setAlarmOrTimer(PluginCall call) {
        String type = call.getString("type", "alarm");
        String title = call.getString("title", "JARVIS");
        try {
            Intent intent;
            if ("timer".equalsIgnoreCase(type)) {
                int seconds = call.getInt("seconds", 60);
                intent = new Intent(AlarmClock.ACTION_SET_TIMER);
                intent.putExtra(AlarmClock.EXTRA_LENGTH, seconds);
                intent.putExtra(AlarmClock.EXTRA_MESSAGE, title);
                intent.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
            } else {
                int hour = call.getInt("hour", 7);
                int minute = call.getInt("minute", 0);
                intent = new Intent(AlarmClock.ACTION_SET_ALARM);
                intent.putExtra(AlarmClock.EXTRA_HOUR, hour);
                intent.putExtra(AlarmClock.EXTRA_MINUTES, minute);
                intent.putExtra(AlarmClock.EXTRA_MESSAGE, title);
                intent.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                getContext().startActivity(intent);
            } catch (Exception skipUiErr) {
                intent.putExtra(AlarmClock.EXTRA_SKIP_UI, false);
                getContext().startActivity(intent);
            }
            resolveSuccess(call, "Configured native Android " + type + " (" + title + ")");
        } catch (Exception e) {
            resolveFailure(call, "Alarm/Timer failed: " + e.getMessage());
        }
    }

    @PluginMethod
    public void setVolumePercent(PluginCall call) {
        int level = call.getInt("level", 50);
        String streamName = call.getString("stream", "music").toLowerCase(Locale.ROOT);
        level = Math.max(0, Math.min(100, level));

        try {
            AudioManager audio = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
            if (audio == null) {
                resolveFailure(call, "AudioManager unavailable");
                return;
            }
            int streamType = AudioManager.STREAM_MUSIC;
            if ("ring".equals(streamName) || "ringtone".equals(streamName)) {
                streamType = AudioManager.STREAM_RING;
            } else if ("alarm".equals(streamName)) {
                streamType = AudioManager.STREAM_ALARM;
            } else if ("notification".equals(streamName)) {
                streamType = AudioManager.STREAM_NOTIFICATION;
            } else if ("call".equals(streamName) || "voice".equals(streamName)) {
                streamType = AudioManager.STREAM_VOICE_CALL;
            }

            int max = audio.getStreamMaxVolume(streamType);
            int target = Math.round((level / 100.0f) * max);
            audio.setStreamVolume(streamType, target, AudioManager.FLAG_SHOW_UI);
            resolveSuccess(call, "Set Android " + streamName + " volume to " + level + "%");
        } catch (Exception e) {
            resolveFailure(call, "Failed to set volume: " + e.getMessage());
        }
    }

    private android.media.session.MediaController pickBestActiveMediaController(
        List<android.media.session.MediaController> controllers
    ) {
        if (controllers == null || controllers.isEmpty()) return null;
        // 1. Prefer any session that is actively PLAYING or BUFFERING
        for (android.media.session.MediaController c : controllers) {
            android.media.session.PlaybackState pb = c.getPlaybackState();
            if (pb != null && (pb.getState() == android.media.session.PlaybackState.STATE_PLAYING
                    || pb.getState() == android.media.session.PlaybackState.STATE_BUFFERING)) {
                return c;
            }
        }
        // 2. Next prefer dedicated music/video streaming apps over idle browser tabs
        String[] preferredPkgs = new String[]{
            "com.spotify.music",
            "com.google.android.youtube",
            "com.google.android.apps.youtube.music",
            "com.jio.media.jiobeats",
            "com.gaana",
            "com.amazon.mp3",
            "com.apple.android.music"
        };
        for (String pkg : preferredPkgs) {
            for (android.media.session.MediaController c : controllers) {
                if (pkg.equals(c.getPackageName())) {
                    return c;
                }
            }
        }
        return controllers.get(0);
    }

    private boolean dispatchSmartMediaSessionOrKey(Context ctx, String command) {
        // 1) Prefer direct MediaSessionManager transport controls (works reliably for Spotify & YouTube in background)
        try {
            android.media.session.MediaSessionManager msm =
                (android.media.session.MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null && com.jarvis.assistant.autopilot.JarvisNotificationListenerService.isConnected()) {
                android.content.ComponentName listenerComp = new android.content.ComponentName(
                    ctx,
                    com.jarvis.assistant.autopilot.JarvisNotificationListenerService.class
                );
                List<android.media.session.MediaController> controllers = msm.getActiveSessions(listenerComp);
                android.media.session.MediaController target = pickBestActiveMediaController(controllers);
                if (target != null) {
                    android.media.session.MediaController.TransportControls tc = target.getTransportControls();
                    if ("play".equals(command)) {
                        tc.play();
                        return true;
                    } else if ("pause".equals(command)) {
                        tc.pause();
                        return true;
                    } else if ("play_pause".equals(command) || "toggle".equals(command)) {
                        android.media.session.PlaybackState pb = target.getPlaybackState();
                        if (pb != null && pb.getState() == android.media.session.PlaybackState.STATE_PLAYING) {
                            tc.pause();
                        } else {
                            tc.play();
                        }
                        return true;
                    } else if ("next".equals(command) || "next_track".equals(command)) {
                        tc.skipToNext();
                        return true;
                    } else if ("previous".equals(command) || "prev".equals(command) || "prev_track".equals(command)) {
                        tc.skipToPrevious();
                        return true;
                    } else if ("stop".equals(command)) {
                        tc.stop();
                        return true;
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // 2) Fallback: AudioManager hardware media key dispatch
        AudioManager audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) return false;

        int keyCode = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
        if ("play".equals(command)) {
            keyCode = KeyEvent.KEYCODE_MEDIA_PLAY;
        } else if ("pause".equals(command)) {
            keyCode = KeyEvent.KEYCODE_MEDIA_PAUSE;
        } else if ("next".equals(command) || "next_track".equals(command)) {
            keyCode = KeyEvent.KEYCODE_MEDIA_NEXT;
        } else if ("previous".equals(command) || "prev".equals(command) || "prev_track".equals(command)) {
            keyCode = KeyEvent.KEYCODE_MEDIA_PREVIOUS;
        } else if ("stop".equals(command)) {
            keyCode = KeyEvent.KEYCODE_MEDIA_STOP;
        }

        long eventTime = android.os.SystemClock.uptimeMillis();
        KeyEvent downEvent = new KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, keyCode, 0);
        KeyEvent upEvent = new KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, keyCode, 0);
        audio.dispatchMediaKeyEvent(downEvent);
        audio.dispatchMediaKeyEvent(upEvent);
        return true;
    }

    @PluginMethod
    public void mediaControl(PluginCall call) {
        String command = call.getString("command", "play_pause").toLowerCase(Locale.ROOT);
        try {
            if (dispatchSmartMediaSessionOrKey(getContext(), command)) {
                resolveSuccess(call, "Executed Android media command: " + command);
            } else {
                resolveFailure(call, "AudioManager unavailable");
            }
        } catch (Exception e) {
            resolveFailure(call, "Media control failed: " + e.getMessage());
        }
    }

    @PluginMethod
    public void getDeviceStatus(PluginCall call) {
        Context ctx = getContext();
        JSObject ret = new JSObject();
        try {
            IntentFilter ifilter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
            Intent batteryStatus = ctx.registerReceiver(null, ifilter);
            int level = -1;
            int scale = -1;
            boolean isCharging = false;
            if (batteryStatus != null) {
                level = batteryStatus.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                scale = batteryStatus.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                int status = batteryStatus.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL;
            }
            int batteryPct = (level >= 0 && scale > 0) ? Math.round((level * 100f) / scale) : -1;

            AudioManager audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            int musicVolPct = -1;
            if (audio != null) {
                int current = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                if (max > 0) {
                    musicVolPct = Math.round((current * 100f) / max);
                }
            }

            refreshTorchCapabilities();
            ret.put("success", true);
            ret.put("batteryPercent", batteryPct);
            ret.put("isCharging", isCharging);
            ret.put("volumePercent", musicVolPct);
            ret.put("torchEnabled", torchEnabled);
            ret.put("torchStrengthSupported", torchStrengthSupported);
            ret.put("torchLevel", torchEnabled ? torchStrengthLevel : 0);
            ret.put("torchMaxLevel", torchMaxStrengthLevel);
            ret.put("torchPercent", getCurrentTorchPercent());
            ret.put("handsFreeServiceRunning", JarvisVoiceService.isServiceRunning());
            ret.put("deviceModel", Build.MANUFACTURER + " " + Build.MODEL);
            ret.put("androidVersion", Build.VERSION.RELEASE);
            ret.put("message", "Battery: " + batteryPct + "%" + (isCharging ? " (Charging)" : "")
                    + " | Volume: " + musicVolPct + "% | Flashlight: "
                    + (torchEnabled ? ("ON (" + getCurrentTorchPercent() + "%)") : "OFF")
                    + " | Device: " + Build.MANUFACTURER + " " + Build.MODEL);
            call.resolve(ret);
        } catch (Exception e) {
            resolveFailure(call, "Device status read failed: " + e.getMessage());
        }
    }

    @PluginMethod
    public void getTorchInfo(PluginCall call) {
        try {
            refreshTorchCapabilities();
            JSObject ret = buildTorchStatePayload(
                true,
                torchEnabled
                    ? ("Flashlight is ON" + (torchStrengthSupported ? (" at " + getCurrentTorchPercent() + "% (Level " + torchStrengthLevel + "/" + torchMaxStrengthLevel + ")") : ""))
                    : "Flashlight is OFF"
            );
            call.resolve(ret);
        } catch (Exception e) {
            resolveFailure(call, "Failed to read flashlight capabilities: " + e.getMessage());
        }
    }

    @PluginMethod
    public void setTorchIntensity(PluginCall call) {
        Integer percent = call.getInt("percent");
        Integer level = call.getInt("level");
        try {
            JSObject ret;
            if (level != null) {
                ret = applyTorchLevel(level);
            } else if (percent != null) {
                ret = applyTorchPercent(percent);
            } else {
                ret = applyTorchPercent(100);
            }
            call.resolve(ret);
        } catch (Exception e) {
            resolveFailure(call, "Flashlight intensity control failed: " + e.getMessage());
        }
    }

    private Vibrator getOrResolveVibrator(Context ctx) {
        if (!vibratorResolved) {
            Vibrator v = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                android.os.VibratorManager vm =
                        (android.os.VibratorManager) ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                if (vm != null) {
                    v = vm.getDefaultVibrator();
                }
            }
            if (v == null) {
                v = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            }
            cachedVibrator = v;
            cachedHasAmplitudeControl = (v != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && v.hasAmplitudeControl());
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                cachedVibrationAttributes = new VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_MEDIA)
                        .build();
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                cachedVibrationAttributes = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build();
            }
            vibratorResolved = true;
        }
        return cachedVibrator;
    }

    @PluginMethod
    public void vibrateHaptic(PluginCall call) {
        int baseDurationMs = Math.max(5, Math.min(250, call.getInt("durationMs", 22)));
        int intensityPct = Math.max(1, Math.min(100, call.getInt("intensity", 70)));
        JSArray patternArr = call.getArray("pattern");
        try {
            Vibrator vibrator = getOrResolveVibrator(getContext());
            if (vibrator == null || !vibrator.hasVibrator()) {
                resolveFailure(call, "Device has no vibrator");
                return;
            }

            // Always cancel any in-flight pulse so rapid slider drags immediately reflect the new intensity
            try {
                vibrator.cancel();
            } catch (Exception ignored) {
            }

            // Non-linear perceptual intensity curve (Stevens' power law) so 10% -> 100% feels unmistakably distinct
            double norm = Math.max(0.0, Math.min(1.0, (intensityPct - 10.0) / 90.0));
            double curved = Math.pow(norm, 1.35);
            int amplitude = Math.max(15, Math.min(255, (int) Math.round(15.0 + 240.0 * curved)));

            boolean hasAmp = cachedHasAmplitudeControl;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // Scale pulse duration alongside amplitude; widen duration span on ERM motors without amplitude control
                double durationFactor = hasAmp
                        ? (0.45 + 1.90 * Math.pow(norm, 1.25))
                        : (0.35 + 2.65 * Math.pow(norm, 1.35));

                VibrationEffect effect;
                if (patternArr != null && patternArr.length() > 1) {
                    int len = patternArr.length();
                    long[] timings = new long[len];
                    int[] amplitudes = new int[len];
                    for (int i = 0; i < len; i++) {
                        long rawMs = Math.max(0, patternArr.optLong(i, 16));
                        boolean isPulse = (i % 2 == 0);
                        timings[i] = isPulse
                                ? Math.max(6, Math.min(180, Math.round(rawMs * durationFactor)))
                                : rawMs;
                        amplitudes[i] = isPulse
                                ? (hasAmp ? amplitude : VibrationEffect.DEFAULT_AMPLITUDE)
                                : 0;
                    }
                    effect = VibrationEffect.createWaveform(timings, amplitudes, -1);
                } else {
                    long effDuration = Math.max(6, Math.min(180, Math.round(baseDurationMs * durationFactor)));
                    int effAmp = hasAmp ? amplitude : VibrationEffect.DEFAULT_AMPLITUDE;
                    effect = VibrationEffect.createOneShot(effDuration, effAmp);
                }

                // Use USAGE_MEDIA so Android 13-15 OEMs (Samsung One UI / Xiaomi HyperOS / Pixel)
                // send custom amplitude waveforms straight to the vibrator HAL instead of overriding
                // them with fixed system touch-click presets or muting when system touch feedback is off.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    vibrator.vibrate(effect, (VibrationAttributes) cachedVibrationAttributes);
                } else {
                    vibrator.vibrate(effect, (AudioAttributes) cachedVibrationAttributes);
                }
            } else {
                double legacyDurationFactor = 0.35 + 2.65 * Math.pow(norm, 1.35);
                long effDuration = Math.max(6, Math.min(180, Math.round(baseDurationMs * legacyDurationFactor)));
                vibrator.vibrate(effDuration);
            }

            JSObject ret = new JSObject();
            ret.put("success", true);
            ret.put("hasAmplitudeControl", hasAmp);
            ret.put("amplitude", amplitude);
            ret.put("intensity", intensityPct);
            ret.put("message", "Haptic triggered");
            call.resolve(ret);
        } catch (Exception e) {
            resolveFailure(call, "Haptic error: " + e.getMessage());
        }
    }

    @PluginMethod
    public void shareText(PluginCall call) {
        String title = call.getString("title", "Share from JARVIS");
        String text = call.getString("text", "");
        try {
            Intent sendIntent = new Intent(Intent.ACTION_SEND);
            sendIntent.putExtra(Intent.EXTRA_TEXT, text);
            sendIntent.setType("text/plain");
            Intent shareIntent = Intent.createChooser(sendIntent, title);
            shareIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(shareIntent);
            resolveSuccess(call, "Opened Android system share sheet");
        } catch (Exception e) {
            resolveFailure(call, "Share failed: " + e.getMessage());
        }
    }

    @PluginMethod
    public void systemControl(PluginCall call) {
        String action = call.getString("action", "").trim().toLowerCase(Locale.ROOT);
        Integer value = call.getInt("value");
        Context ctx = getContext();

        try {
            switch (action) {
                case "flashlight_on":
                case "torch_on": {
                    if (value != null && value >= 0) {
                        call.resolve(applyTorchPercent(value));
                    } else {
                        setTorch(true);
                        call.resolve(buildTorchStatePayload(
                            true,
                            torchStrengthSupported
                                ? ("Flashlight turned ON at " + getCurrentTorchPercent() + "% (Level " + torchStrengthLevel + "/" + torchMaxStrengthLevel + ")")
                                : "Flashlight turned ON"
                        ));
                    }
                    return;
                }
                case "flashlight_off":
                case "torch_off":
                    setTorch(false);
                    call.resolve(buildTorchStatePayload(true, "Flashlight turned OFF"));
                    return;
                case "flashlight_toggle":
                case "torch_toggle":
                    setTorch(!torchEnabled);
                    call.resolve(buildTorchStatePayload(
                        true,
                        torchEnabled
                            ? ("Flashlight turned ON" + (torchStrengthSupported ? (" at " + getCurrentTorchPercent() + "%") : ""))
                            : "Flashlight turned OFF"
                    ));
                    return;
                case "flashlight_set":
                case "flashlight_intensity":
                case "flashlight_brightness":
                case "torch_set":
                case "torch_intensity":
                case "torch_brightness": {
                    int pct = value != null ? value : 100;
                    call.resolve(applyTorchPercent(pct));
                    return;
                }
                case "flashlight_up":
                case "flashlight_brighter":
                case "torch_up":
                case "torch_brighter":
                    call.resolve(stepTorchIntensity(true));
                    return;
                case "flashlight_down":
                case "flashlight_dimmer":
                case "torch_down":
                case "torch_dimmer":
                    call.resolve(stepTorchIntensity(false));
                    return;
                case "flashlight_status":
                case "torch_status":
                    refreshTorchCapabilities();
                    call.resolve(buildTorchStatePayload(
                        true,
                        torchEnabled
                            ? ("Flashlight is ON" + (torchStrengthSupported ? (" at " + getCurrentTorchPercent() + "% (Level " + torchStrengthLevel + "/" + torchMaxStrengthLevel + ")") : ""))
                            : "Flashlight is OFF"
                    ));
                    return;
                case "lock_screen":
                case "lock": {
                    JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                    if (acc != null && acc.performGlobalNav("lock_screen")) {
                        resolveSuccess(call, "Screen locked");
                        return;
                    }
                    resolveFailure(call, "Enable JARVIS Screen Control in Android Accessibility Settings to lock the screen hands-free.");
                    return;
                }
                case "notifications":
                case "quick_settings":
                case "screenshot":
                case "split_screen":
                case "power_dialog": {
                    JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                    if (acc != null && acc.performGlobalNav(action)) {
                        resolveSuccess(call, "Executed " + action.replace("_", " "));
                        return;
                    }
                    resolveFailure(call, "Enable JARVIS Screen Control in Settings -> Android Permissions.");
                    return;
                }
                case "read_notifications": {
                    JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                    if (acc != null) {
                        bgExecutor.execute(() -> {
                            JarvisAccessibilityService.ActionOutcome res = acc.readActiveNotificationsFromShade();
                            if (res.success) resolveSuccess(call, res.message);
                            else resolveFailure(call, res.message);
                        });
                        return;
                    }
                    resolveFailure(call, "Enable JARVIS Screen Control in Android Accessibility Settings to read notifications.");
                    return;
                }
                case "clear_notifications": {
                    JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                    if (acc != null) {
                        bgExecutor.execute(() -> {
                            JarvisAccessibilityService.ActionOutcome res = acc.clearAllNotificationsFromShade();
                            if (res.success) resolveSuccess(call, res.message);
                            else resolveFailure(call, res.message);
                        });
                        return;
                    }
                    resolveFailure(call, "Enable JARVIS Screen Control in Android Accessibility Settings to clear notifications.");
                    return;
                }
                case "volume_up": {
                    AudioManager audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                    if (audio != null) {
                        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
                    }
                    resolveSuccess(call, "Volume increased");
                    return;
                }
                case "volume_down": {
                    AudioManager audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                    if (audio != null) {
                        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                    }
                    resolveSuccess(call, "Volume decreased");
                    return;
                }
                case "volume_set": {
                    int pct = value != null ? Math.max(0, Math.min(100, value)) : 50;
                    AudioManager audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                    if (audio != null) {
                        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                        int target = Math.round((pct / 100.0f) * max);
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI);
                    }
                    resolveSuccess(call, "Volume set to " + pct + "%");
                    return;
                }
                case "volume_mute":
                case "mute": {
                    AudioManager audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                    if (audio != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI);
                    }
                    resolveSuccess(call, "Audio muted");
                    return;
                }
                case "volume_unmute":
                case "unmute": {
                    AudioManager audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                    if (audio != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI);
                    }
                    resolveSuccess(call, "Audio unmuted");
                    return;
                }
                case "ringer_silent":
                case "ringer_vibrate":
                case "ringer_normal": {
                    AudioManager audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                    if (audio != null) {
                        try {
                            int mode = AudioManager.RINGER_MODE_NORMAL;
                            String label = "Normal";
                            if ("ringer_silent".equals(action)) {
                                mode = AudioManager.RINGER_MODE_SILENT;
                                label = "Silent";
                            } else if ("ringer_vibrate".equals(action)) {
                                mode = AudioManager.RINGER_MODE_VIBRATE;
                                label = "Vibrate";
                            }
                            audio.setRingerMode(mode);
                            resolveSuccess(call, "Ringer mode set to " + label);
                            return;
                        } catch (SecurityException se) {
                            startSettingsIntentSafely(
                                ctx,
                                new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
                                new Intent(Settings.ACTION_SOUND_SETTINGS)
                            );
                            resolveSuccess(call, "Opened Sound & Do Not Disturb Access Settings");
                            return;
                        }
                    }
                    resolveFailure(call, "AudioManager unavailable");
                    return;
                }
                case "media_play_pause":
                case "media_play":
                case "media_pause":
                case "media_next":
                case "media_prev": {
                    String mappedCmd = "play_pause";
                    if ("media_play".equals(action)) mappedCmd = "play";
                    else if ("media_pause".equals(action)) mappedCmd = "pause";
                    else if ("media_next".equals(action)) mappedCmd = "next";
                    else if ("media_prev".equals(action)) mappedCmd = "previous";
                    dispatchSmartMediaSessionOrKey(ctx, mappedCmd);
                    resolveSuccess(call, "Executed media command: " + action);
                    return;
                }
                case "vibrate": {
                    Vibrator v = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
                    if (v != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            v.vibrate(VibrationEffect.createOneShot(450, VibrationEffect.DEFAULT_AMPLITUDE));
                        } else {
                            v.vibrate(450);
                        }
                    }
                    resolveSuccess(call, "Device vibrated");
                    return;
                }
                case "wifi_toggle": {
                    JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                    if (acc != null) {
                        bgExecutor.execute(() -> {
                            JarvisAccessibilityService.ActionOutcome res = acc.toggleQuickSettingsTile("wifi");
                            if (res.success) {
                                resolveSuccess(call, res.message);
                            } else {
                                Intent panelIntent = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                                    ? new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                                    : new Intent(Settings.ACTION_WIFI_SETTINGS);
                                startSettingsIntentSafely(ctx, panelIntent, new Intent(Settings.ACTION_WIFI_SETTINGS));
                                resolveSuccess(call, "Opened Wi-Fi & Internet panel");
                            }
                        });
                        return;
                    }
                    Intent panelIntent = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                        ? new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                        : new Intent(Settings.ACTION_WIFI_SETTINGS);
                    startSettingsIntentSafely(ctx, panelIntent, new Intent(Settings.ACTION_WIFI_SETTINGS));
                    resolveSuccess(call, "Opened Wi-Fi & Internet panel");
                    return;
                }
                case "wifi_settings":
                case "wifi": {
                    Intent panelIntent = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                        ? new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                        : new Intent(Settings.ACTION_WIFI_SETTINGS);
                    startSettingsIntentSafely(ctx, panelIntent, new Intent(Settings.ACTION_WIFI_SETTINGS));
                    resolveSuccess(call, "Opened Wi-Fi & Internet panel");
                    return;
                }
                case "volume_panel": {
                    Intent panelIntent = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                        ? new Intent(Settings.Panel.ACTION_VOLUME)
                        : new Intent(Settings.ACTION_SOUND_SETTINGS);
                    startSettingsIntentSafely(ctx, panelIntent, new Intent(Settings.ACTION_SOUND_SETTINGS));
                    resolveSuccess(call, "Opened Android Volume panel");
                    return;
                }
                case "bluetooth_toggle": {
                    JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                    if (acc != null) {
                        bgExecutor.execute(() -> {
                            JarvisAccessibilityService.ActionOutcome res = acc.toggleQuickSettingsTile("bluetooth");
                            if (res.success) {
                                resolveSuccess(call, res.message);
                            } else {
                                startSettingsIntentSafely(
                                    ctx,
                                    new Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                                    new Intent(Settings.ACTION_WIRELESS_SETTINGS)
                                );
                                resolveSuccess(call, "Opened Bluetooth Settings");
                            }
                        });
                        return;
                    }
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                        new Intent(Settings.ACTION_WIRELESS_SETTINGS)
                    );
                    resolveSuccess(call, "Opened Bluetooth Settings");
                    return;
                }
                case "bluetooth_settings":
                case "bluetooth": {
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                        new Intent(Settings.ACTION_WIRELESS_SETTINGS)
                    );
                    resolveSuccess(call, "Opened Bluetooth Settings");
                    return;
                }
                case "hotspot_toggle": {
                    JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                    if (acc != null) {
                        bgExecutor.execute(() -> {
                            JarvisAccessibilityService.ActionOutcome res = acc.toggleQuickSettingsTile("hotspot");
                            if (res.success) {
                                resolveSuccess(call, res.message);
                            } else {
                                startSettingsIntentSafely(
                                    ctx,
                                    new Intent(Settings.ACTION_WIRELESS_SETTINGS),
                                    new Intent(Settings.ACTION_WIFI_SETTINGS)
                                );
                                resolveSuccess(call, "Opened Hotspot & Wireless Settings");
                            }
                        });
                        return;
                    }
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(Settings.ACTION_WIRELESS_SETTINGS),
                        new Intent(Settings.ACTION_WIFI_SETTINGS)
                    );
                    resolveSuccess(call, "Opened Hotspot & Wireless Settings");
                    return;
                }
                case "hotspot_settings":
                case "hotspot": {
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(Settings.ACTION_WIRELESS_SETTINGS),
                        new Intent(Settings.ACTION_WIFI_SETTINGS)
                    );
                    resolveSuccess(call, "Opened Hotspot & Wireless Settings");
                    return;
                }
                case "mobile_data_toggle": {
                    JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                    if (acc != null) {
                        bgExecutor.execute(() -> {
                            JarvisAccessibilityService.ActionOutcome res = acc.toggleQuickSettingsTile("mobile data");
                            if (res.success) {
                                resolveSuccess(call, res.message);
                            } else {
                                Intent panelIntent = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                                    ? new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                                    : new Intent(Settings.ACTION_DATA_ROAMING_SETTINGS);
                                startSettingsIntentSafely(ctx, panelIntent, new Intent(Settings.ACTION_WIRELESS_SETTINGS));
                                resolveSuccess(call, "Opened Mobile Data panel");
                            }
                        });
                        return;
                    }
                    Intent panelIntent = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                        ? new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                        : new Intent(Settings.ACTION_DATA_ROAMING_SETTINGS);
                    startSettingsIntentSafely(ctx, panelIntent, new Intent(Settings.ACTION_WIRELESS_SETTINGS));
                    resolveSuccess(call, "Opened Mobile Data panel");
                    return;
                }
                case "auto_rotate_toggle":
                case "dark_mode_toggle":
                case "battery_saver_toggle":
                case "location_toggle":
                case "airplane_toggle": {
                    String tileQuery = action.replace("_toggle", "").replace("_", " ");
                    JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                    if (acc != null) {
                        bgExecutor.execute(() -> {
                            JarvisAccessibilityService.ActionOutcome res = acc.toggleQuickSettingsTile(tileQuery);
                            if (res.success) {
                                resolveSuccess(call, res.message);
                            } else {
                                startSettingsIntentSafely(
                                    ctx,
                                    new Intent(Settings.ACTION_SETTINGS),
                                    new Intent(Settings.ACTION_DISPLAY_SETTINGS)
                                );
                                resolveSuccess(call, "Opened Android Settings for " + tileQuery);
                            }
                        });
                        return;
                    }
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(Settings.ACTION_SETTINGS),
                        new Intent(Settings.ACTION_DISPLAY_SETTINGS)
                    );
                    resolveSuccess(call, "Opened Android Settings for " + tileQuery);
                    return;
                }
                case "location_settings":
                case "gps_settings":
                case "location": {
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS),
                        new Intent(Settings.ACTION_SECURITY_SETTINGS)
                    );
                    resolveSuccess(call, "Opened Location Settings");
                    return;
                }
                case "brightness_up":
                case "brightness_down": {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.System.canWrite(ctx)) {
                        int cur255 = Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
                        int curPct = Math.round((cur255 / 255.0f) * 100);
                        int nextPct = "brightness_up".equals(action)
                            ? Math.min(100, curPct + 20)
                            : Math.max(5, curPct - 20);
                        int next255 = Math.round((nextPct / 100.0f) * 255);
                        Settings.System.putInt(
                            ctx.getContentResolver(),
                            Settings.System.SCREEN_BRIGHTNESS_MODE,
                            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                        );
                        Settings.System.putInt(
                            ctx.getContentResolver(),
                            Settings.System.SCREEN_BRIGHTNESS,
                            next255
                        );
                        resolveSuccess(call, "Screen brightness set to " + nextPct + "%");
                        return;
                    }
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(Settings.ACTION_DISPLAY_SETTINGS),
                        new Intent(Settings.ACTION_SETTINGS)
                    );
                    resolveSuccess(call, "Opened Display & Brightness Settings");
                    return;
                }
                case "clipboard_get": {
                    final Activity act = getActivity();
                    Runnable readClipTask = () -> {
                        try {
                            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm == null) {
                                resolveFailure(call, "ClipboardManager unavailable");
                                return;
                            }
                            String clipText = "";
                            if (cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                                CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(ctx);
                                if (cs != null) clipText = cs.toString();
                            }
                            if (clipText.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && act == null) {
                                JSObject ret = new JSObject();
                                ret.put("success", false);
                                ret.put("status", "permission_required");
                                ret.put("clipboard", "");
                                ret.put("message", "Android 10+ restricts clipboard readback when JARVIS is not in the foreground.");
                                call.resolve(ret);
                                return;
                            }
                            JSObject ret = new JSObject();
                            ret.put("success", true);
                            ret.put("clipboard", clipText);
                            ret.put("message", clipText.isEmpty() ? "Clipboard is empty" : "Clipboard text: " + clipText);
                            call.resolve(ret);
                        } catch (Exception ex) {
                            resolveFailure(call, "Clipboard read failed: " + ex.getMessage());
                        }
                    };
                    if (act != null) act.runOnUiThread(readClipTask);
                    else pluginMainHandler.post(readClipTask);
                    return;
                }
                case "clipboard_set": {
                    final String clipPayload = call.getString("text", "");
                    if (clipPayload == null) {
                        resolveFailure(call, "Clipboard text payload missing.");
                        return;
                    }
                    final Activity act = getActivity();
                    Runnable writeClipTask = () -> {
                        try {
                            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(ClipData.newPlainText("JARVIS", clipPayload));
                                resolveSuccess(call, "Copied to Android clipboard");
                            } else {
                                resolveFailure(call, "ClipboardManager unavailable");
                            }
                        } catch (Exception ex) {
                            resolveFailure(call, "Clipboard write failed: " + ex.getMessage());
                        }
                    };
                    if (act != null) act.runOnUiThread(writeClipTask);
                    else pluginMainHandler.post(writeClipTask);
                    return;
                }
                case "display_settings":
                case "brightness_settings":
                case "brightness_set":
                case "brightness": {
                    if (value != null &&
                        (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.System.canWrite(ctx))) {
                        int pct = Math.max(5, Math.min(100, value));
                        int brightness255 = Math.round((pct / 100.0f) * 255);
                        Settings.System.putInt(
                            ctx.getContentResolver(),
                            Settings.System.SCREEN_BRIGHTNESS_MODE,
                            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                        );
                        Settings.System.putInt(
                            ctx.getContentResolver(),
                            Settings.System.SCREEN_BRIGHTNESS,
                            brightness255
                        );
                        resolveSuccess(call, "Screen brightness set to " + pct + "%");
                        return;
                    }
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(Settings.ACTION_DISPLAY_SETTINGS),
                        new Intent(Settings.ACTION_SETTINGS)
                    );
                    resolveSuccess(call, "Opened Display & Brightness Settings");
                    return;
                }
                case "sound_settings":
                case "sound": {
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(Settings.ACTION_SOUND_SETTINGS),
                        new Intent(Settings.ACTION_SETTINGS)
                    );
                    resolveSuccess(call, "Opened Sound Settings");
                    return;
                }
                case "battery_settings":
                case "battery": {
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(Intent.ACTION_POWER_USAGE_SUMMARY),
                        new Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
                    );
                    resolveSuccess(call, "Opened Battery Settings");
                    return;
                }
                case "dnd_on":
                case "dnd_off":
                case "dnd_toggle":
                case "dnd_settings":
                case "do_not_disturb": {
                    NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                            && nm != null
                            && nm.isNotificationPolicyAccessGranted()
                            && ("dnd_on".equals(action) || "dnd_off".equals(action) || "dnd_toggle".equals(action) || "do_not_disturb".equals(action))) {
                        boolean turnOn;
                        if ("dnd_on".equals(action)) {
                            turnOn = true;
                        } else if ("dnd_off".equals(action)) {
                            turnOn = false;
                        } else {
                            int cur = nm.getCurrentInterruptionFilter();
                            turnOn = (cur == NotificationManager.INTERRUPTION_FILTER_ALL);
                        }
                        nm.setInterruptionFilter(
                            turnOn
                                ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                                : NotificationManager.INTERRUPTION_FILTER_ALL
                        );
                        resolveSuccess(call, turnOn ? "Do Not Disturb turned ON" : "Do Not Disturb turned OFF");
                        return;
                    }
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
                        new Intent(Settings.ACTION_SOUND_SETTINGS)
                    );
                    resolveSuccess(call, "Opened Do Not Disturb Access Settings");
                    return;
                }
                case "airplane_settings":
                case "airplane_mode": {
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS),
                        new Intent(Settings.ACTION_WIRELESS_SETTINGS)
                    );
                    resolveSuccess(call, "Opened Airplane Mode Settings");
                    return;
                }
                case "nfc_settings":
                case "nfc": {
                    Intent nfcIntent = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                        ? new Intent(Settings.Panel.ACTION_NFC)
                        : new Intent(Settings.ACTION_NFC_SETTINGS);
                    startSettingsIntentSafely(
                        ctx,
                        nfcIntent,
                        new Intent(Settings.ACTION_WIRELESS_SETTINGS)
                    );
                    resolveSuccess(call, "Opened NFC Settings");
                    return;
                }
                case "cast_settings":
                case "screen_cast": {
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(Settings.ACTION_CAST_SETTINGS),
                        new Intent(Settings.ACTION_DISPLAY_SETTINGS)
                    );
                    resolveSuccess(call, "Opened Screen Cast Settings");
                    return;
                }
                case "camera":
                case "take_photo": {
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
                        new Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                    );
                    resolveSuccess(call, "Launched Android Camera");
                    return;
                }
                case "record_video": {
                    startSettingsIntentSafely(
                        ctx,
                        new Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA),
                        new Intent(MediaStore.ACTION_VIDEO_CAPTURE)
                    );
                    resolveSuccess(call, "Launched Android Video Camera");
                    return;
                }
                case "battery_optimization_ignore": {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                        String pkg = ctx.getPackageName();
                        if (pm != null && !pm.isIgnoringBatteryOptimizations(pkg)) {
                            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                            intent.setData(Uri.parse("package:" + pkg));
                            Intent fallback = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                            startSettingsIntentSafely(ctx, intent, fallback);
                            resolveSuccess(call, "Requested unrestricted background battery access for JARVIS");
                            return;
                        }
                    }
                    resolveSuccess(call, "Unrestricted background battery access already active");
                    return;
                }
                case "dismiss_keyboard":
                case "hide_keyboard":
                case "close_keyboard": {
                    JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                    if (acc == null) {
                        resolveFailure(call, "Enable JARVIS Screen Control in Android Accessibility Settings to dismiss the keyboard.");
                        return;
                    }
                    bgExecutor.execute(() -> {
                        JarvisAccessibilityService.ActionOutcome res = acc.performEditingCommand("dismiss_keyboard");
                        if (res.success) resolveSuccess(call, res.message);
                        else resolveFailure(call, res.message);
                    });
                    return;
                }
                case "share_text": {
                    String shareTitle = call.getString("title", "Share from JARVIS");
                    String sharePayload = call.getString("text", "");
                    if (sharePayload == null || sharePayload.trim().isEmpty()) {
                        sharePayload = call.getString("value", "");
                    }
                    if (sharePayload == null || sharePayload.trim().isEmpty()) {
                        resolveFailure(call, "Missing text payload to share.");
                        return;
                    }
                    Intent sendIntent = new Intent(Intent.ACTION_SEND);
                    sendIntent.putExtra(Intent.EXTRA_TEXT, sharePayload);
                    sendIntent.setType("text/plain");
                    Intent chooser = Intent.createChooser(sendIntent, shareTitle != null ? shareTitle : "Share from JARVIS");
                    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(chooser);
                    resolveSuccess(call, "Opened Android system share sheet");
                    return;
                }
                case "open_notes":
                case "notes": {
                    NotesAppMatch bestNotes = resolveBestInstalledNotesApp(ctx.getPackageManager());
                    if (bestNotes == null) {
                        resolveFailure(call, "No installed Notes app detected on this Android device.");
                        return;
                    }
                    Intent launchIntent = ctx.getPackageManager().getLaunchIntentForPackage(bestNotes.packageName);
                    if (launchIntent == null) {
                        resolveFailure(call, "Detected " + bestNotes.appName + " but could not launch it.");
                        return;
                    }
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(launchIntent);
                    resolveSuccess(call, "Launched " + bestNotes.appName);
                    return;
                }
                case "save_note":
                case "create_note":
                case "add_note": {
                    final String noteTitle = call.getString("title", "").trim();
                    final String noteBody = call.getString("text", "").trim();
                    if (noteBody.isEmpty() && noteTitle.isEmpty()) {
                        resolveFailure(call, "Missing note text.");
                        return;
                    }
                    bgExecutor.execute(() -> {
                        NotesSaveOutcome outcome = saveNoteToExternalAppInternal(
                            ctx,
                            noteTitle,
                            noteBody.isEmpty() ? noteTitle : noteBody,
                            false
                        );
                        JSObject ret = new JSObject();
                        ret.put("success", outcome.success);
                        ret.put("status", outcome.status);
                        ret.put("message", outcome.message);
                        if (!outcome.packageName.isEmpty()) ret.put("packageName", outcome.packageName);
                        if (!outcome.appName.isEmpty()) ret.put("appName", outcome.appName);
                        if (outcome.requiresAccessibility) ret.put("requiresAccessibility", true);
                        call.resolve(ret);
                    });
                    return;
                }
                case "settings":
                case "android_settings":
                case "open_settings": {
                    Intent setIntent = new Intent(Settings.ACTION_SETTINGS);
                    setIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(setIntent);
                    resolveSuccess(call, "Opened Android Settings");
                    return;
                }
                default: {
                    resolveFailure(call, "Unsupported Android system command: " + (action.isEmpty() ? "(empty)" : action));
                    return;
                }
            }
        } catch (Exception e) {
            resolveFailure(call, "System control failed: " + e.getMessage());
        }
    }

    private void initTorchSupportAndCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        try {
            refreshTorchCapabilities();
            CameraManager camManager = (CameraManager) getContext().getSystemService(Context.CAMERA_SERVICE);
            if (camManager == null) return;
            if (torchCallback != null) {
                try {
                    camManager.unregisterTorchCallback(torchCallback);
                } catch (Exception ignored) {
                }
            }
            torchCallback = new CameraManager.TorchCallback() {
                @Override
                public void onTorchModeChanged(String cameraId, boolean enabled) {
                    if (torchCameraId != null && !torchCameraId.equals(cameraId)) return;
                    torchEnabled = enabled;
                    if (!enabled) {
                        torchStrengthLevel = 0;
                    } else if (torchStrengthLevel <= 0) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && torchStrengthSupported) {
                            try {
                                torchStrengthLevel = camManager.getTorchStrengthLevel(cameraId);
                                if (torchStrengthLevel > 0) {
                                    torchLastNonZeroLevel = torchStrengthLevel;
                                }
                            } catch (Exception ignored) {
                                torchStrengthLevel = torchDefaultStrengthLevel;
                            }
                        } else {
                            torchStrengthLevel = 1;
                        }
                    }
                    emitTorchStateEvent();
                }

                @Override
                public void onTorchStrengthLevelChanged(String cameraId, int newStrengthLevel) {
                    if (torchCameraId != null && !torchCameraId.equals(cameraId)) return;
                    torchStrengthLevel = Math.max(0, newStrengthLevel);
                    torchEnabled = newStrengthLevel > 0;
                    if (newStrengthLevel > 0) {
                        torchLastNonZeroLevel = newStrengthLevel;
                    }
                    emitTorchStateEvent();
                }
            };
            camManager.registerTorchCallback(torchCallback, null);
        } catch (Exception ignored) {
        }
    }

    private void unregisterTorchCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || torchCallback == null) return;
        try {
            CameraManager camManager = (CameraManager) getContext().getSystemService(Context.CAMERA_SERVICE);
            if (camManager != null) {
                camManager.unregisterTorchCallback(torchCallback);
            }
        } catch (Exception ignored) {
        }
        torchCallback = null;
    }

    private void emitTorchStateEvent() {
        try {
            JSObject payload = buildTorchStatePayload(true, "");
            notifyListeners("nativeTorchState", payload, true);
        } catch (Exception ignored) {
        }
    }

    private void refreshTorchCapabilities() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            torchHardwareAvailable = false;
            torchStrengthSupported = false;
            torchCapabilitiesInitialized = true;
            return;
        }
        try {
            CameraManager camManager = (CameraManager) getContext().getSystemService(Context.CAMERA_SERVICE);
            if (camManager == null) return;

            if (torchCapabilitiesInitialized && torchCameraId != null) {
                // Fast path: camera hardware does not change at runtime; only sync live strength if ON
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && torchStrengthSupported && torchEnabled) {
                    try {
                        int liveLevel = camManager.getTorchStrengthLevel(torchCameraId);
                        if (liveLevel > 0) {
                            torchStrengthLevel = liveLevel;
                            torchLastNonZeroLevel = liveLevel;
                        }
                    } catch (Exception ignored) {
                    }
                }
                return;
            }

            String selectedId = null;
            CameraCharacteristics selectedChars = null;

            for (String cameraId : camManager.getCameraIdList()) {
                CameraCharacteristics chars = camManager.getCameraCharacteristics(cameraId);
                Boolean hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (hasFlash == null || !hasFlash) continue;

                Integer lensFacing = chars.get(CameraCharacteristics.LENS_FACING);
                if (lensFacing != null && lensFacing == CameraCharacteristics.LENS_FACING_BACK) {
                    selectedId = cameraId;
                    selectedChars = chars;
                    break;
                }
                if (selectedId == null) {
                    selectedId = cameraId;
                    selectedChars = chars;
                }
            }

            if (selectedId == null || selectedChars == null) {
                torchHardwareAvailable = false;
                torchStrengthSupported = false;
                torchCameraId = null;
                torchCapabilitiesInitialized = true;
                return;
            }

            torchCameraId = selectedId;
            torchHardwareAvailable = true;

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Integer maxLevel = selectedChars.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL);
                Integer defLevel = selectedChars.get(CameraCharacteristics.FLASH_INFO_STRENGTH_DEFAULT_LEVEL);
                torchMaxStrengthLevel = (maxLevel != null && maxLevel >= 1) ? maxLevel : 1;
                torchDefaultStrengthLevel = (defLevel != null && defLevel >= 1 && defLevel <= torchMaxStrengthLevel)
                        ? defLevel
                        : torchMaxStrengthLevel;
                torchStrengthSupported = torchMaxStrengthLevel > 1;
                if (torchEnabled) {
                    try {
                        int liveLevel = camManager.getTorchStrengthLevel(selectedId);
                        if (liveLevel > 0) {
                            torchStrengthLevel = liveLevel;
                            torchLastNonZeroLevel = liveLevel;
                        }
                    } catch (Exception ignored) {
                    }
                }
            } else {
                torchMaxStrengthLevel = 1;
                torchDefaultStrengthLevel = 1;
                torchStrengthSupported = false;
            }
            torchCapabilitiesInitialized = true;
        } catch (Exception ignored) {
        }
    }

    private int getCurrentTorchPercent() {
        if (!torchEnabled) return 0;
        if (!torchStrengthSupported || torchMaxStrengthLevel <= 1) return 100;
        int lvl = torchStrengthLevel > 0 ? torchStrengthLevel : torchDefaultStrengthLevel;
        return Math.max(1, Math.min(100, Math.round((lvl * 100f) / torchMaxStrengthLevel)));
    }

    private int percentToTorchLevel(int percent) {
        if (percent <= 0) return 0;
        int clampedPct = Math.max(1, Math.min(100, percent));
        if (!torchStrengthSupported || torchMaxStrengthLevel <= 1) return 1;
        return Math.max(1, Math.min(torchMaxStrengthLevel, Math.round((clampedPct / 100.0f) * torchMaxStrengthLevel)));
    }

    private JSObject buildTorchStatePayload(boolean success, String message) {
        JSObject ret = new JSObject();
        ret.put("success", success);
        ret.put("supported", torchHardwareAvailable);
        ret.put("strengthSupported", torchStrengthSupported);
        ret.put("enabled", torchEnabled);
        ret.put("level", torchEnabled ? Math.max(1, torchStrengthLevel) : 0);
        ret.put("maxLevel", torchMaxStrengthLevel);
        ret.put("defaultLevel", torchDefaultStrengthLevel);
        ret.put("percent", getCurrentTorchPercent());
        ret.put("message", message);
        return ret;
    }

    private void setTorch(boolean enabled) throws Exception {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            throw new Exception("Flashlight control requires Android 6.0 or higher.");
        }
        refreshTorchCapabilities();
        CameraManager camManager = (CameraManager) getContext().getSystemService(Context.CAMERA_SERVICE);
        if (camManager == null || torchCameraId == null) {
            throw new Exception("No camera flashlight hardware found on this device.");
        }

        if (!enabled) {
            camManager.setTorchMode(torchCameraId, false);
            torchEnabled = false;
            torchStrengthLevel = 0;
            emitTorchStateEvent();
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && torchStrengthSupported) {
            int targetLevel = torchLastNonZeroLevel > 0
                    ? Math.max(1, Math.min(torchMaxStrengthLevel, torchLastNonZeroLevel))
                    : torchDefaultStrengthLevel;
            camManager.turnOnTorchWithStrengthLevel(torchCameraId, targetLevel);
            torchEnabled = true;
            torchStrengthLevel = targetLevel;
            torchLastNonZeroLevel = targetLevel;
        } else {
            camManager.setTorchMode(torchCameraId, true);
            torchEnabled = true;
            torchStrengthLevel = 1;
        }
        emitTorchStateEvent();
    }

    private JSObject applyTorchPercent(int rawPercent) throws Exception {
        refreshTorchCapabilities();
        if (!torchHardwareAvailable || torchCameraId == null) {
            return buildTorchStatePayload(false, "No camera flashlight found on this device.");
        }

        int clampedPct = Math.max(0, Math.min(100, rawPercent));
        if (clampedPct == 0) {
            setTorch(false);
            return buildTorchStatePayload(true, "Flashlight turned OFF (0%)");
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && torchStrengthSupported) {
            int targetLevel = percentToTorchLevel(clampedPct);
            return applyTorchLevel(targetLevel);
        }

        // Graceful fallback for Android < 13 or single-level LED hardware
        setTorch(true);
        return buildTorchStatePayload(
            true,
            "Flashlight turned ON (variable brightness levels require Android 13+ with multi-level flash hardware)"
        );
    }

    private JSObject applyTorchLevel(int rawLevel) throws Exception {
        refreshTorchCapabilities();
        CameraManager camManager = (CameraManager) getContext().getSystemService(Context.CAMERA_SERVICE);
        if (camManager == null || !torchHardwareAvailable || torchCameraId == null) {
            return buildTorchStatePayload(false, "No camera flashlight found on this device.");
        }

        if (rawLevel <= 0) {
            setTorch(false);
            return buildTorchStatePayload(true, "Flashlight turned OFF");
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && torchStrengthSupported) {
            int targetLevel = Math.max(1, Math.min(torchMaxStrengthLevel, rawLevel));
            camManager.turnOnTorchWithStrengthLevel(torchCameraId, targetLevel);
            torchEnabled = true;
            torchStrengthLevel = targetLevel;
            torchLastNonZeroLevel = targetLevel;
            emitTorchStateEvent();
            int actualPct = getCurrentTorchPercent();
            return buildTorchStatePayload(
                true,
                "Flashlight intensity set to " + actualPct + "% (Level " + targetLevel + "/" + torchMaxStrengthLevel + ")"
            );
        }

        setTorch(true);
        return buildTorchStatePayload(
            true,
            "Flashlight turned ON (your device LED only supports ON/OFF without variable intensity levels)"
        );
    }

    private JSObject stepTorchIntensity(boolean increase) throws Exception {
        refreshTorchCapabilities();
        if (!torchHardwareAvailable || torchCameraId == null) {
            return buildTorchStatePayload(false, "No camera flashlight found on this device.");
        }

        if (!torchStrengthSupported || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            setTorch(increase);
            return buildTorchStatePayload(
                true,
                increase
                    ? "Flashlight turned ON (variable intensity levels are not supported on this device)"
                    : "Flashlight turned OFF"
            );
        }

        int step = Math.max(1, Math.round(torchMaxStrengthLevel * 0.20f));
        if (increase) {
            if (!torchEnabled) {
                int startLevel = Math.max(1, Math.min(torchMaxStrengthLevel, Math.round(torchMaxStrengthLevel * 0.40f)));
                return applyTorchLevel(startLevel);
            }
            int current = torchStrengthLevel > 0 ? torchStrengthLevel : torchDefaultStrengthLevel;
            int nextLevel = Math.min(torchMaxStrengthLevel, current + step);
            return applyTorchLevel(nextLevel);
        } else {
            if (!torchEnabled) {
                return buildTorchStatePayload(true, "Flashlight is already OFF");
            }
            int current = torchStrengthLevel > 0 ? torchStrengthLevel : torchDefaultStrengthLevel;
            if (current <= 1) {
                setTorch(false);
                return buildTorchStatePayload(true, "Flashlight dimmed to minimum and turned OFF");
            }
            int nextLevel = Math.max(1, current - step);
            return applyTorchLevel(nextLevel);
        }
    }

    @PluginMethod
    public void savePersistentBackupToDocuments(PluginCall call) {
        final String jsonPayload = call.getString("json", "");
        if (jsonPayload == null || jsonPayload.trim().isEmpty()) {
            resolveFailure(call, "Backup payload is empty.");
            return;
        }
        bgExecutor.execute(() -> {
            try {
                Context context = getContext();
                ContentResolver resolver = context.getContentResolver();
                String fileName = "JARVIS_AutoBackup_Vault.json";

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                    String selection = MediaStore.MediaColumns.DISPLAY_NAME + " = ?";
                    String[] selectionArgs = new String[] { fileName };
                    try (Cursor cursor = resolver.query(
                            collection,
                            new String[] { MediaStore.MediaColumns._ID },
                            selection,
                            selectionArgs,
                            null
                    )) {
                        if (cursor != null && cursor.moveToFirst()) {
                            long id = cursor.getLong(0);
                            Uri existingUri = android.content.ContentUris.withAppendedId(collection, id);
                            try (java.io.OutputStream out = resolver.openOutputStream(existingUri, "wt")) {
                                if (out != null) {
                                    out.write(jsonPayload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                                    out.flush();
                                    JSObject ret = new JSObject();
                                    ret.put("success", true);
                                    ret.put("path", "Downloads/" + fileName);
                                    call.resolve(ret);
                                    return;
                                }
                            } catch (Exception ignored) {
                                try {
                                    resolver.delete(existingUri, null, null);
                                } catch (Exception ignoredDelete) {}
                            }
                        }
                    }

                    android.content.ContentValues values = new android.content.ContentValues();
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                    values.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS);
                    Uri inserted = resolver.insert(collection, values);
                    if (inserted != null) {
                        try (java.io.OutputStream out = resolver.openOutputStream(inserted, "wt")) {
                            if (out != null) {
                                out.write(jsonPayload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                                out.flush();
                                JSObject ret = new JSObject();
                                ret.put("success", true);
                                ret.put("path", "Downloads/" + fileName);
                                call.resolve(ret);
                                return;
                            }
                        }
                    }
                }

                java.io.File baseDir = context.getExternalFilesDir(null);
                if (baseDir == null) {
                    baseDir = context.getFilesDir();
                }
                java.io.File fallbackFile = new java.io.File(baseDir, fileName);
                try (java.io.FileOutputStream fos = new java.io.FileOutputStream(fallbackFile, false)) {
                    fos.write(jsonPayload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    fos.flush();
                }
                JSObject ret = new JSObject();
                ret.put("success", true);
                ret.put("path", fallbackFile.getAbsolutePath());
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed to save persistent backup: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void loadPersistentBackupFromDocuments(PluginCall call) {
        bgExecutor.execute(() -> {
            try {
                Context context = getContext();
                ContentResolver resolver = context.getContentResolver();
                String fileName = "JARVIS_AutoBackup_Vault.json";

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                    String selection = MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?";
                    String[] selectionArgs = new String[] { "JARVIS_AutoBackup_Vault%" };
                    try (Cursor cursor = resolver.query(
                            collection,
                            new String[] { MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_MODIFIED },
                            selection,
                            selectionArgs,
                            MediaStore.MediaColumns.DATE_MODIFIED + " DESC"
                    )) {
                        if (cursor != null && cursor.moveToFirst()) {
                            long id = cursor.getLong(0);
                            Uri fileUri = android.content.ContentUris.withAppendedId(collection, id);
                            try (java.io.InputStream in = resolver.openInputStream(fileUri)) {
                                if (in != null) {
                                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                                    byte[] buf = new byte[4096];
                                    int n;
                                    while ((n = in.read(buf)) > 0) {
                                        bos.write(buf, 0, n);
                                    }
                                    String content = new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                                    JSObject ret = new JSObject();
                                    ret.put("success", true);
                                    ret.put("json", content);
                                    call.resolve(ret);
                                    return;
                                }
                            }
                        }
                    }
                }

                java.io.File[] fallbackDirs = new java.io.File[] {
                    context.getExternalFilesDir(null),
                    context.getFilesDir()
                };
                for (java.io.File dir : fallbackDirs) {
                    if (dir == null) continue;
                    java.io.File fallbackFile = new java.io.File(dir, fileName);
                    if (fallbackFile.exists()) {
                        try (java.io.FileInputStream fis = new java.io.FileInputStream(fallbackFile)) {
                            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                            byte[] buf = new byte[4096];
                            int n;
                            while ((n = fis.read(buf)) > 0) {
                                bos.write(buf, 0, n);
                            }
                            String content = new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                            JSObject ret = new JSObject();
                            ret.put("success", true);
                            ret.put("json", content);
                            call.resolve(ret);
                            return;
                        }
                    }
                }

                JSObject ret = new JSObject();
                ret.put("success", false);
                ret.put("message", "No saved JARVIS backup found in Downloads.");
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed to load persistent backup: " + e.getMessage());
            }
        });
    }

    /**
     * Native HTTP transport for Desktop PC Bridge (/health and /execute) so the Android APK
     * (running on https://localhost with allowMixedContent=false) can seamlessly reach the
     * user's PC Bridge over Wi-Fi LAN (http://192.168.x.x:8765) using the exact same address
     * used by the PC Website.
     */
    @PluginMethod
    public void bridgeHttpRequest(PluginCall call) {
        final String rawUrl = call.getString("url", "").trim();
        final String rawMethod = call.getString("method", "GET").trim().toUpperCase(Locale.ROOT);
        final String token = call.getString("token", "").trim();
        final String body = call.getString("body", "");
        final int requestedTimeout = call.getInt("timeoutMs", 8000);
        final int timeoutMs = Math.max(1000, Math.min(25000, requestedTimeout));

        if (rawUrl.isEmpty()) {
            resolveFailure(call, "Missing PC Bridge URL.");
            return;
        }

        final String method = "POST".equals(rawMethod) ? "POST" : "GET";

        bgExecutor.execute(() -> {
            java.net.HttpURLConnection conn = null;
            try {
                java.net.URL parsed = new java.net.URL(rawUrl);
                String protocol = parsed.getProtocol() != null ? parsed.getProtocol().toLowerCase(Locale.ROOT) : "";
                String path = parsed.getPath() != null ? parsed.getPath() : "";
                if (!"http".equals(protocol) && !"https".equals(protocol)) {
                    resolveFailure(call, "Only http:// or https:// PC Bridge URLs are allowed.");
                    return;
                }
                if (!path.startsWith("/health") && !path.startsWith("/execute")) {
                    resolveFailure(call, "Bridge transport only permits /health and /execute endpoints.");
                    return;
                }

                conn = (java.net.HttpURLConnection) parsed.openConnection();
                conn.setRequestMethod(method);
                conn.setConnectTimeout(Math.min(timeoutMs, 4000));
                conn.setReadTimeout(timeoutMs);
                conn.setUseCaches(false);
                conn.setDoInput(true);
                conn.setRequestProperty("Accept", "application/json");
                if (!token.isEmpty()) {
                    conn.setRequestProperty("X-Bridge-Token", token);
                }

                if ("POST".equals(method)) {
                    byte[] payload = (body != null ? body : "{}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    conn.setFixedLengthStreamingMode(payload.length);
                    try (java.io.OutputStream os = conn.getOutputStream()) {
                        os.write(payload);
                        os.flush();
                    }
                }

                int statusCode = conn.getResponseCode();
                java.io.InputStream stream = (statusCode >= 200 && statusCode < 400)
                        ? conn.getInputStream()
                        : conn.getErrorStream();

                String responseBody = "";
                if (stream != null) {
                    try (java.io.InputStream in = stream;
                         java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
                        byte[] buf = new byte[8192];
                        int total = 0;
                        final int maxBytes = 8 * 1024 * 1024;
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            total += n;
                            if (total > maxBytes) {
                                break;
                            }
                            bos.write(buf, 0, n);
                        }
                        responseBody = new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                    }
                }

                JSObject ret = new JSObject();
                ret.put("success", statusCode >= 200 && statusCode < 300);
                ret.put("status", statusCode);
                ret.put("body", responseBody);
                call.resolve(ret);
            } catch (java.net.SocketTimeoutException te) {
                JSObject ret = new JSObject();
                ret.put("success", false);
                ret.put("status", 0);
                ret.put("timeout", true);
                ret.put("error", "Timed out connecting to PC Bridge.");
                call.resolve(ret);
            } catch (Exception e) {
                JSObject ret = new JSObject();
                ret.put("success", false);
                    ret.put("status", 0);
                ret.put("error", e.getMessage() != null ? e.getMessage() : "Could not reach PC Bridge.");
                call.resolve(ret);
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        });
    }

    @PluginMethod
    public void setThemeSurface(PluginCall call) {
        boolean isDark = Boolean.TRUE.equals(call.getBoolean("isDark", false));
        Activity activity = getActivity();
        if (activity == null) {
            resolveFailure(call, "Activity unavailable");
            return;
        }
        activity.runOnUiThread(() -> {
            try {
                int colorInt = Color.parseColor(isDark ? "#191512" : "#F6F2EA");
                Window window = activity.getWindow();
                if (window != null) {
                    window.setBackgroundDrawable(new ColorDrawable(colorInt));
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        window.setNavigationBarColor(colorInt);
                        window.setStatusBarColor(colorInt);
                    }
                    View decor = window.getDecorView();
                    if (decor != null) {
                        WindowInsetsControllerCompat controller =
                            WindowCompat.getInsetsController(window, decor);
                        if (controller != null) {
                            controller.setAppearanceLightStatusBars(!isDark);
                            controller.setAppearanceLightNavigationBars(!isDark);
                        }
                    }
                }
                if (getBridge() != null && getBridge().getWebView() != null) {
                    WebView webView = getBridge().getWebView();
                    webView.setBackgroundColor(colorInt);
                }
                resolveSuccess(call, isDark ? "Dark surface synced" : "Light surface synced");
            } catch (Exception e) {
                resolveFailure(call, "Failed to update surface: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void isNativeDictationAvailable(PluginCall call) {
        Context ctx = getContext();
        pluginMainHandler.post(() -> {
            boolean available = false;
            try {
                available = SpeechRecognizer.isRecognitionAvailable(ctx);
            } catch (Exception ignored) {
            }
            JSObject ret = new JSObject();
            ret.put("success", true);
            ret.put("available", available);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void startNativeDictation(PluginCall call) {
        String langTag = call.getString("languageTag", "hi-IN");
        pendingNativeDictationLanguage = (langTag != null && !langTag.trim().isEmpty()) ? langTag.trim() : "hi-IN";
        Context ctx = getContext();
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissionForAlias("microphone", call, "nativeDictationMicCallback");
            return;
        }
        startNativeDictationOnMainThread(call, pendingNativeDictationLanguage);
    }

    @PermissionCallback
    private void nativeDictationMicCallback(PluginCall call) {
        Context ctx = getContext();
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            JSObject ret = new JSObject();
            ret.put("success", false);
            ret.put("message", "Microphone permission denied.");
            call.resolve(ret);
            return;
        }
        startNativeDictationOnMainThread(call, pendingNativeDictationLanguage);
    }

    @PluginMethod
    public void stopNativeDictation(PluginCall call) {
        pluginMainHandler.post(() -> {
            nativeDictationActive = false;
            if (nativeSpeechRecognizer != null) {
                try {
                    nativeSpeechRecognizer.stopListening();
                } catch (Exception ignored) {
                }
            }
            resolveSuccess(call, "Native dictation stopped.");
        });
    }

    private void startNativeDictationOnMainThread(PluginCall call, String languageTag) {
        Context ctx = getContext();
        pluginMainHandler.post(() -> {
            try {
                if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
                    resolveFailure(call, "Native speech recognition service is not available on this device.");
                    return;
                }
                destroyNativeSpeechRecognizerInternal();
                nativeDictationActive = true;
                SpeechRecognizer recognizer = SpeechRecognizer.createSpeechRecognizer(ctx);
                nativeSpeechRecognizer = recognizer;
                recognizer.setRecognitionListener(new RecognitionListener() {
                    @Override
                    public void onReadyForSpeech(Bundle params) {
                        JSObject ev = new JSObject();
                        ev.put("type", "ready");
                        notifyListeners("nativeDictationEvent", ev);
                    }

                    @Override
                    public void onBeginningOfSpeech() {}

                    @Override
                    public void onRmsChanged(float rmsdB) {}

                    @Override
                    public void onBufferReceived(byte[] buffer) {}

                    @Override
                    public void onEndOfSpeech() {}

                    @Override
                    public void onError(int error) {
                        nativeDictationActive = false;
                        destroyNativeSpeechRecognizerInternal();
                        JSObject ev = new JSObject();
                        ev.put("type", "error");
                        ev.put("errorCode", error);
                        ev.put("errorMessage", mapSpeechRecognizerError(error));
                        notifyListeners("nativeDictationEvent", ev);
                    }

                    @Override
                    public void onResults(Bundle results) {
                        nativeDictationActive = false;
                        emitDictationBundle("final", results);
                        destroyNativeSpeechRecognizerInternal();
                        JSObject endEv = new JSObject();
                        endEv.put("type", "end");
                        notifyListeners("nativeDictationEvent", endEv);
                    }

                    @Override
                    public void onPartialResults(Bundle partialResults) {
                        emitDictationBundle("partial", partialResults);
                    }

                    @Override
                    public void onEvent(int eventType, Bundle params) {}
                });

                Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag);
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag);
                intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
                intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
                intent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.getPackageName());

                recognizer.startListening(intent);
                resolveSuccess(call, "Native dictation started.");
            } catch (Exception e) {
                nativeDictationActive = false;
                destroyNativeSpeechRecognizerInternal();
                resolveFailure(call, "Failed to start native dictation: " + e.getMessage());
            }
        });
    }

    private void emitDictationBundle(String kind, @Nullable Bundle bundle) {
        if (bundle == null) return;
        ArrayList<String> matches = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        float[] scores = bundle.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES);
        JSArray alts = new JSArray();
        String primary = "";
        if (matches != null) {
            for (int i = 0; i < matches.size(); i++) {
                String text = matches.get(i);
                if (text == null) continue;
                String trimmed = text.trim();
                if (trimmed.isEmpty()) continue;
                if (primary.isEmpty()) primary = trimmed;
                JSObject altObj = new JSObject();
                altObj.put("transcript", trimmed);
                if (scores != null && i < scores.length && scores[i] > 0f) {
                    altObj.put("confidence", scores[i]);
                }
                alts.put(altObj);
            }
        }
        if (primary.isEmpty()) return;
        JSObject ev = new JSObject();
        ev.put("type", kind);
        ev.put("transcript", primary);
        ev.put("alternatives", alts);
        notifyListeners("nativeDictationEvent", ev);
    }

    private void destroyNativeSpeechRecognizerInternal() {
        nativeDictationActive = false;
        if (nativeSpeechRecognizer != null) {
            try {
                nativeSpeechRecognizer.cancel();
            } catch (Exception ignored) {
            }
            try {
                nativeSpeechRecognizer.destroy();
            } catch (Exception ignored) {
            }
            nativeSpeechRecognizer = null;
        }
    }

    private String mapSpeechRecognizerError(int error) {
        switch (error) {
            case SpeechRecognizer.ERROR_AUDIO:
                return "Audio recording error.";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                return "not-allowed";
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                return "network";
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                return "no-speech";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                return "recognizer-busy";
            case SpeechRecognizer.ERROR_CLIENT:
                return "aborted";
            default:
                return "speech-error-" + error;
        }
    }

    private static final class NotesAppMatch {
        final String packageName;
        final String appName;

        NotesAppMatch(String packageName, String appName) {
            this.packageName = packageName;
            this.appName = appName;
        }
    }

    private static final class NotesSaveOutcome {
        final boolean success;
        final String status;
        final String message;
        final String packageName;
        final String appName;
        final boolean requiresAccessibility;

        NotesSaveOutcome(
                boolean success,
                String status,
                String message,
                String packageName,
                String appName,
                boolean requiresAccessibility
        ) {
            this.success = success;
            this.status = status;
            this.message = message;
            this.packageName = packageName;
            this.appName = appName;
            this.requiresAccessibility = requiresAccessibility;
        }
    }

    @Nullable
    private NotesAppMatch resolveBestInstalledNotesApp(PackageManager pm) {
        if (pm == null) return null;
        for (String[] candidate : NOTES_APP_CANDIDATES) {
            String pkg = candidate[0];
            String fallbackLabel = candidate[1];
            try {
                if (pm.getLaunchIntentForPackage(pkg) != null) {
                    String resolvedLabel = fallbackLabel;
                    try {
                        ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                        CharSequence lbl = pm.getApplicationLabel(ai);
                        if (lbl != null && !lbl.toString().trim().isEmpty()) {
                            resolvedLabel = lbl.toString().trim();
                        }
                    } catch (Exception ignored) {}
                    return new NotesAppMatch(pkg, resolvedLabel);
                }
            } catch (Exception ignored) {}
        }

        // Dynamic fallback: inspect installed ACTION_SEND text/plain receivers that look like Notes apps
        try {
            Intent sendIntent = new Intent(Intent.ACTION_SEND);
            sendIntent.setType("text/plain");
            List<ResolveInfo> receivers = pm.queryIntentActivities(sendIntent, 0);
            if (receivers != null) {
                for (ResolveInfo info : receivers) {
                    if (info == null || info.activityInfo == null || info.activityInfo.packageName == null) continue;
                    String pkg = info.activityInfo.packageName;
                    String pkgLower = pkg.toLowerCase(Locale.ROOT);
                    if (pkgLower.contains("whatsapp") || pkgLower.contains("telegram") || pkgLower.contains("instagram")
                            || pkgLower.contains("chrome") || pkgLower.contains("brave") || pkgLower.contains("gmail")
                            || pkgLower.contains("messaging") || pkgLower.contains("sms")) {
                        continue;
                    }
                    CharSequence labelCs = info.loadLabel(pm);
                    String label = labelCs != null ? labelCs.toString().trim() : pkg;
                    String lowerLabel = label.toLowerCase(Locale.ROOT);
                    if (pkgLower.contains("note") || pkgLower.contains("keep") || pkgLower.contains("memo")
                            || lowerLabel.contains("note") || lowerLabel.contains("notepad")
                            || lowerLabel.contains("memo") || lowerLabel.equals("keep")) {
                        return new NotesAppMatch(pkg, label.isEmpty() ? "Notes" : label);
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private NotesSaveOutcome saveNoteToExternalAppInternal(
            Context ctx,
            String rawTitle,
            String rawBody,
            boolean returnToPreviousApp
    ) {
        String title = rawTitle != null ? rawTitle.trim() : "";
        String body = rawBody != null ? rawBody.trim() : "";
        if (title.isEmpty() && body.isEmpty()) {
            return new NotesSaveOutcome(false, "error", "Note content cannot be empty.", "", "", false);
        }
        if (body.isEmpty()) {
            body = title;
        }

        PackageManager pm = ctx.getPackageManager();
        NotesAppMatch match = resolveBestInstalledNotesApp(pm);
        if (match == null) {
            return new NotesSaveOutcome(
                false,
                "not_installed",
                "No installed Notes app found (checked Google Keep, Samsung Notes, Xiaomi Notes, OnePlus/ColorOS Notes, and other OEM Notes apps).",
                "",
                "",
                false
            );
        }

        JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
        if (acc == null) {
            return new NotesSaveOutcome(
                false,
                "accessibility_required",
                "Enable JARVIS Screen Control in Android Accessibility Settings to save notes into " + match.appName + " automatically.",
                match.packageName,
                match.appName,
                true
            );
        }

        try {
            String shareTextPayload = title.isEmpty() ? body : (title + "\n\n" + body);
            Intent sendIntent = new Intent(Intent.ACTION_SEND);
            sendIntent.setType("text/plain");
            sendIntent.setPackage(match.packageName);
            if (!title.isEmpty()) {
                sendIntent.putExtra(Intent.EXTRA_SUBJECT, title);
                sendIntent.putExtra(Intent.EXTRA_TITLE, title);
            }
            sendIntent.putExtra(Intent.EXTRA_TEXT, shareTextPayload);
            sendIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);

            if (sendIntent.resolveActivity(pm) != null) {
                ctx.startActivity(sendIntent);
            } else {
                Intent launchIntent = pm.getLaunchIntentForPackage(match.packageName);
                if (launchIntent == null) {
                    return new NotesSaveOutcome(
                        false,
                        "error",
                        "Detected " + match.appName + " but could not launch it.",
                        match.packageName,
                        match.appName,
                        false
                    );
                }
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                ctx.startActivity(launchIntent);
            }

            JarvisAccessibilityService.ActionOutcome outcome = acc.saveNoteInExternalApp(
                match.packageName,
                match.appName,
                title,
                body,
                returnToPreviousApp
            );
            return new NotesSaveOutcome(
                outcome.success,
                outcome.status,
                outcome.message,
                match.packageName,
                match.appName,
                "accessibility_required".equals(outcome.status)
            );
        } catch (Exception e) {
            return new NotesSaveOutcome(
                false,
                "error",
                "Failed to save note to " + match.appName + ": " + e.getMessage(),
                match.packageName,
                match.appName,
                false
            );
        }
    }

    @PluginMethod
    public void detectNotesApp(PluginCall call) {
        try {
            NotesAppMatch match = resolveBestInstalledNotesApp(getContext().getPackageManager());
            JSObject ret = new JSObject();
            ret.put("success", true);
            ret.put("installed", match != null);
            ret.put("packageName", match != null ? match.packageName : "");
            ret.put("appName", match != null ? match.appName : "");
            ret.put("message", match != null
                ? ("Detected " + match.appName + " (" + match.packageName + ")")
                : "No external Notes app installed on device.");
            call.resolve(ret);
        } catch (Exception e) {
            resolveFailure(call, "Notes detection failed: " + e.getMessage());
        }
    }

    @PluginMethod
    public void saveNoteToExternalApp(PluginCall call) {
        final String title = call.getString("title", "").trim();
        String body = call.getString("body", "").trim();
        if (body.isEmpty()) body = call.getString("text", "").trim();
        if (body.isEmpty()) body = call.getString("content", "").trim();
        final String finalBody = body;
        final boolean returnToPrevious = Boolean.TRUE.equals(call.getBoolean("returnToPrevious", false));

        if (title.isEmpty() && finalBody.isEmpty()) {
            resolveFailure(call, "Note title or body is required.");
            return;
        }

        final Context ctx = getContext();
        bgExecutor.execute(() -> {
            NotesSaveOutcome outcome = saveNoteToExternalAppInternal(ctx, title, finalBody, returnToPrevious);
            JSObject ret = new JSObject();
            ret.put("success", outcome.success);
            ret.put("status", outcome.status);
            ret.put("message", outcome.message);
            if (!outcome.packageName.isEmpty()) ret.put("packageName", outcome.packageName);
            if (!outcome.appName.isEmpty()) ret.put("appName", outcome.appName);
            if (outcome.requiresAccessibility) ret.put("requiresAccessibility", true);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void recordBackgroundIssue(PluginCall call) {
        final String fingerprint = call.getString("fingerprint", "").trim();
        final String category = call.getString("category", "runtime_error").trim();
        final String severity = call.getString("severity", "error").trim();
        final String source = call.getString("source", "app").trim();
        final String message = call.getString("message", "").trim();
        final String timestamp = call.getString("timestamp", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).trim();

        if (message.isEmpty()) {
            resolveFailure(call, "Diagnostic issue message is empty.");
            return;
        }

        bgExecutor.execute(() -> {
            synchronized (notesFlushLock) {
                try {
                    SharedPreferences prefs = getContext().getSharedPreferences(BG_ISSUES_PREFS, Context.MODE_PRIVATE);
                    String raw = prefs.getString(BG_ISSUES_KEY, "[]");
                    JSONArray arr = new JSONArray(raw);
                    String effFp = fingerprint.isEmpty()
                        ? (category + "|" + source + "|" + message.toLowerCase(Locale.ROOT)).substring(0, Math.min(180, (category + "|" + source + "|" + message).length()))
                        : fingerprint;

                    boolean updatedExisting = false;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject item = arr.optJSONObject(i);
                        if (item == null) continue;
                        if (effFp.equals(item.optString("fingerprint", ""))) {
                            int prevCount = Math.max(1, item.optInt("count", 1));
                            item.put("count", prevCount + 1);
                            item.put("lastSeenAt", timestamp);
                            item.put("synced", false);
                            updatedExisting = true;
                            break;
                        }
                    }

                    if (!updatedExisting) {
                        JSONObject entry = new JSONObject();
                        entry.put("fingerprint", effFp);
                        entry.put("category", category);
                        entry.put("severity", severity);
                        entry.put("source", source);
                        entry.put("message", message.length() > 320 ? message.substring(0, 317) + "..." : message);
                        entry.put("lastSeenAt", timestamp);
                        entry.put("count", 1);
                        entry.put("synced", false);
                        arr.put(entry);
                    }

                    while (arr.length() > MAX_BG_ISSUES) {
                        JSONArray trimmed = new JSONArray();
                        for (int i = 1; i < arr.length(); i++) {
                            trimmed.put(arr.get(i));
                        }
                        arr = trimmed;
                    }

                    prefs.edit().putString(BG_ISSUES_KEY, arr.toString()).apply();

                    int pendingCount = 0;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject item = arr.optJSONObject(i);
                        if (item != null && !item.optBoolean("synced", false)) pendingCount++;
                    }
                    JSObject ret = new JSObject();
                    ret.put("success", true);
                    ret.put("pendingCount", pendingCount);
                    ret.put("message", "Recorded background issue.");
                    call.resolve(ret);
                } catch (Exception e) {
                    resolveFailure(call, "Failed to store background issue: " + e.getMessage());
                }
            }
        });
    }

    @PluginMethod
    public void flushBackgroundIssuesToNotes(PluginCall call) {
        final boolean force = Boolean.TRUE.equals(call.getBoolean("force", false));
        final String suppliedTitle = call.getString("noteTitle", "").trim();
        final String suppliedBody = call.getString("noteBody", "").trim();
        final JSArray suppliedFps = call.getArray("fingerprints");

        if (!force && MainActivity.shouldKeepWebViewAlive()) {
            JSObject ret = new JSObject();
            ret.put("success", false);
            ret.put("deferred", true);
            ret.put("message", "Deferred background issue export while Live Voice or Screen Share is active.");
            call.resolve(ret);
            return;
        }

        final Context ctx = getContext();
        bgExecutor.execute(() -> {
            synchronized (notesFlushLock) {
                long now = android.os.SystemClock.elapsedRealtime();
                if (!force && (now - lastNotesFlushAtMs) < NOTES_FLUSH_COOLDOWN_MS) {
                    JSObject ret = new JSObject();
                    ret.put("success", false);
                    ret.put("deferred", true);
                    ret.put("message", "Background Notes export rate-limited; retry later.");
                    call.resolve(ret);
                    return;
                }

                try {
                    SharedPreferences prefs = ctx.getSharedPreferences(BG_ISSUES_PREFS, Context.MODE_PRIVATE);
                    JSONArray arr = new JSONArray(prefs.getString(BG_ISSUES_KEY, "[]"));

                    String noteTitle = suppliedTitle;
                    String noteBody = suppliedBody;
                    Set<String> fpsToMarkSynced = new HashSet<>();

                    if (suppliedFps != null) {
                        for (int i = 0; i < suppliedFps.length(); i++) {
                            String fp = suppliedFps.optString(i, "");
                            if (!fp.isEmpty()) fpsToMarkSynced.add(fp);
                        }
                    }

                    if (noteBody.isEmpty()) {
                        StringBuilder sb = new StringBuilder();
                        int unsyncedCount = 0;
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject item = arr.optJSONObject(i);
                            if (item == null || item.optBoolean("synced", false)) continue;
                            unsyncedCount++;
                            String fp = item.optString("fingerprint", "");
                            if (!fp.isEmpty()) fpsToMarkSynced.add(fp);
                            sb.append("[").append(unsyncedCount).append("] ")
                                .append(item.optString("category", "issue")).append(" (")
                                .append(item.optString("source", "app")).append(")");
                            int cnt = item.optInt("count", 1);
                            if (cnt > 1) sb.append(" x").append(cnt);
                            sb.append("\n").append(item.optString("message", ""))
                                .append("\nLast: ").append(item.optString("lastSeenAt", ""))
                                .append("\n\n");
                        }
                        if (unsyncedCount == 0) {
                            JSObject ret = new JSObject();
                            ret.put("success", true);
                            ret.put("savedCount", 0);
                            ret.put("message", "No pending background issues to export.");
                            call.resolve(ret);
                            return;
                        }
                        noteBody = sb.toString().trim();
                    }

                    if (noteTitle.isEmpty()) {
                        noteTitle = "JARVIS Diagnostics — "
                            + new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
                    }

                    NotesSaveOutcome outcome = saveNoteToExternalAppInternal(ctx, noteTitle, noteBody, true);
                    if (outcome.success) {
                        lastNotesFlushAtMs = android.os.SystemClock.elapsedRealtime();
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject item = arr.optJSONObject(i);
                            if (item == null) continue;
                            String fp = item.optString("fingerprint", "");
                            if (fpsToMarkSynced.isEmpty() || fpsToMarkSynced.contains(fp)) {
                                item.put("synced", true);
                            }
                        }
                        prefs.edit().putString(BG_ISSUES_KEY, arr.toString()).apply();
                    }

                    JSObject ret = new JSObject();
                    ret.put("success", outcome.success);
                    ret.put("status", outcome.status);
                    ret.put("savedCount", outcome.success ? Math.max(1, fpsToMarkSynced.size()) : 0);
                    ret.put("message", outcome.message);
                    if (!outcome.packageName.isEmpty()) ret.put("packageName", outcome.packageName);
                    if (!outcome.appName.isEmpty()) ret.put("appName", outcome.appName);
                    if (outcome.requiresAccessibility) ret.put("requiresAccessibility", true);
                    call.resolve(ret);
                } catch (Exception e) {
                    resolveFailure(call, "Failed flushing issues to Notes: " + e.getMessage());
                }
            }
        });
    }

    // =========================================================================
    // JARVIS Universal Autonomous Communication Engine Bridge (Kotlin Module)
    // =========================================================================

    private JSObject jsonObjectToJSObject(JSONObject src) {
        if (src == null) return new JSObject();
        try {
            return JSObject.fromJSONObject(src);
        } catch (Exception e) {
            return new JSObject();
        }
    }

    @PluginMethod
    public void getAutoPilotConfig(PluginCall call) {
        final Context ctx = getContext();
        bgExecutor.execute(() -> {
            try {
                com.jarvis.assistant.autopilot.ServiceHealthMonitor.schedulePeriodicWatchdog(ctx);
                com.jarvis.assistant.autopilot.UserConfigRepository repo =
                    com.jarvis.assistant.autopilot.UserConfigRepository.getInstance(ctx);
                com.jarvis.assistant.autopilot.UserPersonalizationConfig cfg = repo.getCurrentConfig();
                com.jarvis.assistant.autopilot.AutonomousCallRuntimeState callState =
                    com.jarvis.assistant.autopilot.JarvisCallManager.getInstance(ctx).getRuntimeState().getValue();
                com.jarvis.assistant.autopilot.CallBriefingPlaybackState briefingState =
                    com.jarvis.assistant.autopilot.PostCallBriefingManager.getInstance(ctx).refreshUnbriefedQueue();
                com.jarvis.assistant.autopilot.OemCompatibilityReport oemReport =
                    com.jarvis.assistant.autopilot.OemCompatibilityWizard.inspectDeviceCompatibility(ctx);

                JSObject ret = jsonObjectToJSObject(cfg.toJsonObject());
                ret.put("success", true);
                ret.put("callRuntime", jsonObjectToJSObject(callState.toJsonObject()));
                ret.put("briefing", jsonObjectToJSObject(briefingState.toJsonObject()));
                ret.put("oem", jsonObjectToJSObject(oemReport.toJsonObject()));
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed loading Auto-Pilot config: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void updateAutoPilotConfig(PluginCall call) {
        final Context ctx = getContext();
        final String userName = call.getString("userName", null);
        final String userHonorific = call.getString("userHonorific", null);
        final String assistantName = call.getString("assistantName", null);
        final JSArray selfAliasesArr = call.getArray("selfAliases");
        final Boolean autoPilotEnabled = call.hasOption("autoPilotEnabled") ? call.getBoolean("autoPilotEnabled") : null;
        final String messagingModeStr = call.getString("messagingMode", null);
        final Boolean callAssistantEnabled = call.hasOption("callAssistantEnabled") ? call.getBoolean("callAssistantEnabled") : null;
        final Integer pickupDelaySeconds = call.hasOption("pickupDelaySeconds") ? call.getInt("pickupDelaySeconds") : null;
        final JSArray whitelistedArr = call.getArray("whitelistedPackages");
        final String callFilterMode = call.getString("callFilterMode", null);
        final JSArray vipArr = call.getArray("vipExcludedNumbers");
        final String companionPackage = call.getString("companionPackage", null);
        final String pairingToken = call.getString("pairingToken", null);

        bgExecutor.execute(() -> {
            try {
                com.jarvis.assistant.autopilot.UserConfigRepository repo =
                    com.jarvis.assistant.autopilot.UserConfigRepository.getInstance(ctx);

                if (userName != null || userHonorific != null || assistantName != null) {
                    repo.updateIdentity(userName, userHonorific, assistantName);
                }

                if (selfAliasesArr != null) {
                    List<String> aliasList = new ArrayList<>();
                    for (int i = 0; i < selfAliasesArr.length(); i++) {
                        String alias = selfAliasesArr.optString(i, "").trim();
                        if (!alias.isEmpty()) aliasList.add(alias);
                    }
                    repo.updateSelfAliases(aliasList);
                }

                Set<String> whitelistSet = null;
                if (whitelistedArr != null) {
                    whitelistSet = new HashSet<>();
                    for (int i = 0; i < whitelistedArr.length(); i++) {
                        String pkg = whitelistedArr.optString(i, "").trim();
                        if (!pkg.isEmpty()) whitelistSet.add(pkg);
                    }
                }

                com.jarvis.assistant.autopilot.MessagingAutoPilotMode modeEnum =
                    messagingModeStr != null
                        ? com.jarvis.assistant.autopilot.MessagingAutoPilotMode.Companion.fromWire(messagingModeStr)
                        : null;

                if (autoPilotEnabled != null || modeEnum != null || callAssistantEnabled != null
                        || pickupDelaySeconds != null || whitelistSet != null) {
                    repo.updateAutoPilotControls(
                        autoPilotEnabled,
                        modeEnum,
                        callAssistantEnabled,
                        pickupDelaySeconds,
                        whitelistSet
                    );
                }

                List<String> vipList = null;
                if (vipArr != null) {
                    vipList = new ArrayList<>();
                    for (int i = 0; i < vipArr.length(); i++) {
                        String item = vipArr.optString(i, "").trim();
                        if (!item.isEmpty()) vipList.add(item);
                    }
                }

                if (callFilterMode != null || vipList != null || companionPackage != null || pairingToken != null) {
                    repo.updateCallBridgeSettings(
                        callFilterMode,
                        vipList,
                        companionPackage,
                        pairingToken
                    );
                    if (companionPackage != null || pairingToken != null) {
                        com.jarvis.assistant.bridge.JarvisPhoneBridgeClient.getInstance(ctx).reconnectBridge();
                    }
                }

                com.jarvis.assistant.autopilot.UserPersonalizationConfig updated = repo.getCurrentConfig();
                if (updated.getEffectiveAutoPilotActive() || updated.getEffectiveCallAssistantActive()) {
                    com.jarvis.assistant.autopilot.JarvisAutonomousCallService.ensureRunning(ctx);
                }

                JSObject ret = jsonObjectToJSObject(updated.toJsonObject());
                ret.put("success", true);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed updating Auto-Pilot config: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void evaluateVoiceOverride(PluginCall call) {
        final Context ctx = getContext();
        final String utterance = call.getString("utterance", "").trim();
        final Boolean explicitActive = call.hasOption("active") ? call.getBoolean("active") : null;
        final String reason = call.getString("reason", "Voice Command Override");

        bgExecutor.execute(() -> {
            try {
                com.jarvis.assistant.autopilot.VoiceOverrideController controller =
                    com.jarvis.assistant.autopilot.VoiceOverrideController.getInstance(ctx);
                com.jarvis.assistant.autopilot.VoiceOverrideState state = null;

                if (explicitActive != null) {
                    state = explicitActive
                        ? controller.activateOverride(reason)
                        : controller.deactivateOverride(reason);
                } else if (!utterance.isEmpty()) {
                    state = controller.evaluateAndApplyVoiceCommand(utterance);
                }

                com.jarvis.assistant.autopilot.UserPersonalizationConfig cfg =
                    com.jarvis.assistant.autopilot.UserConfigRepository.getInstance(ctx).getCurrentConfig();

                JSObject ret = new JSObject();
                ret.put("success", true);
                ret.put("matched", state != null);
                if (state != null) {
                    ret.put("overrideState", jsonObjectToJSObject(state.toJsonObject()));
                }
                ret.put("config", jsonObjectToJSObject(cfg.toJsonObject()));
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed evaluating voice override: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void getUnbriefedCallsStatus(PluginCall call) {
        final Context ctx = getContext();
        bgExecutor.execute(() -> {
            try {
                com.jarvis.assistant.autopilot.CallBriefingPlaybackState state =
                    com.jarvis.assistant.autopilot.PostCallBriefingManager.getInstance(ctx).refreshUnbriefedQueue();
                JSObject ret = jsonObjectToJSObject(state.toJsonObject());
                ret.put("success", true);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed loading unbriefed call recordings: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void controlCallRecordingPlayback(PluginCall call) {
        final Context ctx = getContext();
        final String action = call.getString("action", "play").trim();
        final Long recordingId = call.hasOption("recordingId")
            ? Long.valueOf(call.getInt("recordingId", 0).longValue())
            : null;
        final Integer seekSec = call.hasOption("seekSec") ? call.getInt("seekSec") : null;
        final Float speed = call.hasOption("speed") ? call.getFloat("speed") : null;
        final Boolean useSpeaker = call.hasOption("useSpeaker") ? call.getBoolean("useSpeaker") : null;

        bgExecutor.execute(() -> {
            try {
                com.jarvis.assistant.autopilot.CallBriefingPlaybackState state =
                    com.jarvis.assistant.autopilot.PostCallBriefingManager.getInstance(ctx)
                        .handlePlaybackAction(action, recordingId, seekSec, speed, useSpeaker);
                JSObject ret = jsonObjectToJSObject(state.toJsonObject());
                ret.put("success", true);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Playback control error: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void getOemCompatibilityStatus(PluginCall call) {
        final Context ctx = getContext();
        bgExecutor.execute(() -> {
            try {
                com.jarvis.assistant.autopilot.OemCompatibilityReport report =
                    com.jarvis.assistant.autopilot.OemCompatibilityWizard.inspectDeviceCompatibility(ctx);
                JSObject ret = jsonObjectToJSObject(report.toJsonObject());
                ret.put("success", true);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed inspecting OEM compatibility: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void openOemPermissionScreen(PluginCall call) {
        final Context ctx = getActivity() != null ? getActivity() : getContext();
        final String screenKey = call.getString("screenKey", "autostart").trim();
        boolean opened = com.jarvis.assistant.autopilot.OemCompatibilityWizard.openOemScreenByKey(ctx, screenKey);
        JSObject ret = new JSObject();
        ret.put("success", opened);
        ret.put("screenKey", screenKey);
        ret.put("message", opened ? "Opened OEM settings screen: " + screenKey : "Unable to open OEM settings screen");
        call.resolve(ret);
    }

    @PluginMethod
    public void runCallVoiceSelfTest(PluginCall call) {
        final Context ctx = getContext();
        bgExecutor.execute(() -> {
            try {
                org.json.JSONObject result =
                    com.jarvis.assistant.autopilot.CallerIntelligencePipeline.runLiveCallVoiceSelfTest(ctx);
                JSObject ret = jsonObjectToJSObject(result);
                ret.put("success", result.optBoolean("ok", false));
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Call voice self-test error: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void openNativeAutoPilotSettings(PluginCall call) {
        try {
            Context ctx = getContext();
            Intent intent = new Intent(ctx, com.jarvis.assistant.autopilot.AutoPilotSettingsActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            resolveSuccess(call, "Opened JARVIS Native Auto-Pilot Settings");
        } catch (Exception e) {
            resolveFailure(call, "Failed opening native Auto-Pilot settings: " + e.getMessage());
        }
    }

    @PluginMethod
    public void readScrolledChatContext(PluginCall call) {
        final int maxPasses = call.getInt("maxPasses", 3);
        bgExecutor.execute(() -> {
            try {
                JarvisAccessibilityService acc = JarvisAccessibilityService.getInstance();
                if (acc == null) {
                    resolveFailure(call, "JARVIS Accessibility Service is not enabled.");
                    return;
                }
                com.jarvis.assistant.autopilot.ScrolledChatContext ctxObj =
                    com.jarvis.assistant.autopilot.ChatScrollReader.readDeepChatHistory(acc, maxPasses);
                JSObject ret = jsonObjectToJSObject(ctxObj.toJsonObject());
                ret.put("success", true);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed scrolling chat history: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void resolvePreCallLanguage(PluginCall call) {
        final Context ctx = getContext();
        final String phoneNumber = call.getString("phoneNumber", "").trim();
        final String explicitLanguage = call.getString("explicitLanguage", null);

        bgExecutor.execute(() -> {
            try {
                com.jarvis.assistant.autopilot.PreCallRegionResolution res =
                    com.jarvis.assistant.autopilot.PreCallGeoLanguageResolver
                        .resolvePreCallRegionAndLanguage(ctx, phoneNumber, explicitLanguage);
                JSObject ret = jsonObjectToJSObject(res.toJsonObject());
                ret.put("success", true);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed resolving pre-call telecom circle language: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void startOutboundAiCall(PluginCall call) {
        final Context ctx = getContext();
        final String rawCmd = call.getString("command", "");
        final String command = rawCmd != null ? rawCmd.trim() : "";
        final String targetContact = call.getString("targetContact", null);
        final String phoneNumber = call.getString("phoneNumber", null);
        final String conversationGoal = call.getString("conversationGoal", null);
        final String explicitLanguageOverride = call.getString("explicitLanguageOverride", null);

        bgExecutor.execute(() -> {
            try {
                com.jarvis.assistant.autopilot.AutonomousCallRuntimeState state =
                    com.jarvis.assistant.autopilot.JarvisCallManager.getInstance(ctx)
                        .startOutboundAiCall(
                            command,
                            targetContact,
                            phoneNumber,
                            conversationGoal,
                            explicitLanguageOverride
                        );
                JSObject ret = jsonObjectToJSObject(state.toJsonObject());
                ret.put("success", true);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed starting outbound AI call: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void letJarvisHandleCall(PluginCall call) {
        final Context ctx = getContext();
        bgExecutor.execute(() -> {
            try {
                com.jarvis.assistant.autopilot.AutonomousCallRuntimeState state =
                    com.jarvis.assistant.autopilot.JarvisCallManager.getInstance(ctx)
                        .letJarvisHandleActiveIncomingCall();
                boolean ok = state != null &&
                    state.getStage() != com.jarvis.assistant.autopilot.AutonomousCallLifecycleStage.IDLE;
                JSObject ret = jsonObjectToJSObject(state.toJsonObject());
                ret.put("success", ok);
                ret.put("message", ok ? "JARVIS took over the incoming call." : "No active incoming call found.");
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed handing incoming call to JARVIS: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void takeOverActiveCall(PluginCall call) {
        final Context ctx = getContext();
        bgExecutor.execute(() -> {
            try {
                com.jarvis.assistant.autopilot.AutonomousCallRuntimeState state =
                    com.jarvis.assistant.autopilot.JarvisCallManager.getInstance(ctx)
                        .takeOverActiveCall();
                JSObject ret = jsonObjectToJSObject(state.toJsonObject());
                ret.put("success", true);
                ret.put("message", "Call handed back to user control.");
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed taking over active call: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void endActiveCall(PluginCall call) {
        final Context ctx = getContext();
        bgExecutor.execute(() -> {
            try {
                com.jarvis.assistant.autopilot.AutonomousCallRuntimeState state =
                    com.jarvis.assistant.autopilot.JarvisCallManager.getInstance(ctx)
                        .endActiveCall();
                JSObject ret = jsonObjectToJSObject(state.toJsonObject());
                ret.put("success", true);
                ret.put("message", "Autonomous call ended.");
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed ending active call: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void triggerCallBargeIn(PluginCall call) {
        final Context ctx = getContext();
        final String rawUtterance = call.getString("utterance", "");
        final String utterance = rawUtterance != null ? rawUtterance.trim() : "";
        bgExecutor.execute(() -> {
            try {
                if (!utterance.isEmpty()) {
                    com.jarvis.assistant.autopilot.CallerIntelligencePipeline
                        .injectCallerUtteranceForTurn(utterance);
                } else {
                    com.jarvis.assistant.autopilot.CallerIntelligencePipeline
                        .getInstance(ctx)
                        .triggerBargeInInterrupt();
                }
                com.jarvis.assistant.autopilot.AutonomousCallRuntimeState state =
                    com.jarvis.assistant.autopilot.JarvisCallManager.getInstance(ctx)
                        .getRuntimeState().getValue();
                JSObject ret = jsonObjectToJSObject(state.toJsonObject());
                ret.put("success", true);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed triggering call barge-in: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void getLiveCallHudState(PluginCall call) {
        final Context ctx = getContext();
        bgExecutor.execute(() -> {
            try {
                com.jarvis.assistant.autopilot.AutonomousCallRuntimeState state =
                    com.jarvis.assistant.autopilot.JarvisCallManager.getInstance(ctx)
                        .getRuntimeState().getValue();
                java.util.List<com.jarvis.assistant.autopilot.ContactLanguageMemoryEntity> memories =
                    com.jarvis.assistant.autopilot.JarvisAutonomousDatabase.getInstance(ctx)
                        .getAllContactLanguagePreferences();
                JSArray memArr = new JSArray();
                for (com.jarvis.assistant.autopilot.ContactLanguageMemoryEntity pref : memories) {
                    memArr.put(jsonObjectToJSObject(pref.toJsonObject()));
                }
                JSObject ret = jsonObjectToJSObject(state.toJsonObject());
                ret.put("success", true);
                ret.put("contactLanguageMemories", memArr);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed fetching live call HUD state: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void getCallRecordingAudioData(PluginCall call) {
        final Context ctx = getContext();
        final long recordingId = call.hasOption("recordingId")
            ? call.getInt("recordingId", 0).longValue()
            : 0L;
        final String requestedPath = call.getString("filePath", "").trim();
        final String requestedContentUri = call.getString("contentUri", "").trim();

        bgExecutor.execute(() -> {
            try {
                String resolvedPath = requestedPath;
                String resolvedContentUri = requestedContentUri;
                int durationSeconds = 0;
                if (recordingId > 0L) {
                    com.jarvis.assistant.autopilot.CallRecordingEntity rec =
                        com.jarvis.assistant.autopilot.JarvisAutonomousDatabase.getInstance(ctx)
                            .getRecordingById(recordingId);
                    if (rec != null) {
                        if (resolvedPath.isEmpty() && !rec.getFilePath().trim().isEmpty()) {
                            resolvedPath = rec.getFilePath().trim();
                        }
                        if (resolvedContentUri.isEmpty() && !rec.getContentUri().trim().isEmpty()) {
                            resolvedContentUri = rec.getContentUri().trim();
                        }
                        durationSeconds = rec.getDurationSeconds();
                    }
                }
                if (!resolvedContentUri.isEmpty()) {
                    JSONObject fromUri = com.jarvis.assistant.bridge.JarvisPhoneBridgeClient
                        .getInstance(ctx)
                        .readRecordingBase64FromContentUri(resolvedContentUri);
                    if (fromUri.optBoolean("ok", false)) {
                        JSObject ret = new JSObject();
                        ret.put("success", true);
                        ret.put("audioBase64", fromUri.optString("audioBase64", ""));
                        ret.put("mimeType", fromUri.optString("mimeType", "audio/mp4"));
                        ret.put("fileName", "call_recording_" + recordingId + ".m4a");
                        ret.put("durationSeconds", durationSeconds);
                        call.resolve(ret);
                        return;
                    }
                }
                if (resolvedPath.isEmpty()) {
                    resolveFailure(call, "No call recording file path or contentUri found.");
                    return;
                }
                java.io.File file = new java.io.File(resolvedPath);
                if (!file.exists() || !file.isFile()) {
                    resolveFailure(call, "Call recording file does not exist on disk.");
                    return;
                }
                long maxBytes = 24L * 1024L * 1024L;
                if (file.length() <= 0L || file.length() > maxBytes) {
                    resolveFailure(call, "Recording file size is unsupported for inline playback.");
                    return;
                }
                byte[] fileBytes = new byte[(int) file.length()];
                try (java.io.FileInputStream fis = new java.io.FileInputStream(file)) {
                    int totalRead = 0;
                    while (totalRead < fileBytes.length) {
                        int r = fis.read(fileBytes, totalRead, fileBytes.length - totalRead);
                        if (r < 0) break;
                        totalRead += r;
                    }
                }
                String b64 = android.util.Base64.encodeToString(fileBytes, android.util.Base64.NO_WRAP);
                JSObject ret = new JSObject();
                ret.put("success", true);
                ret.put("audioBase64", b64);
                ret.put("mimeType", "audio/wav");
                ret.put("fileName", file.getName());
                ret.put("durationSeconds", durationSeconds);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed reading call recording audio: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void syncRuntimeCloudConfig(PluginCall call) {
        final Context ctx = getContext();
        final String serverBaseUrl = call.getString("serverBaseUrl", null);
        final String geminiApiKey = call.hasOption("geminiApiKey") ? call.getString("geminiApiKey", "") : null;
        final String voiceName = call.getString("voiceName", null);
        final String userName = call.getString("userName", null);
        final String userHonorific = call.getString("userHonorific", null);
        final String assistantName = call.getString("assistantName", null);
        bgExecutor.execute(() -> {
            try {
                com.jarvis.assistant.autopilot.CallerIntelligencePipeline.syncRuntimeCloudConfig(
                    ctx,
                    serverBaseUrl,
                    geminiApiKey,
                    voiceName
                );
                if (userName != null || userHonorific != null || assistantName != null) {
                    com.jarvis.assistant.autopilot.UserConfigRepository.getInstance(ctx)
                        .updateIdentity(userName, userHonorific, assistantName);
                }
                resolveSuccess(call, "Synced native JARVIS cloud runtime config.");
            } catch (Exception e) {
                resolveFailure(call, "Failed syncing native cloud runtime config: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void getAutonomousMessagesFeed(PluginCall call) {
        bgExecutor.execute(() -> {
            try {
                java.util.List<com.jarvis.assistant.autopilot.IncomingChatNotification> items =
                    com.jarvis.assistant.autopilot.JarvisNotificationListenerService.getRecentNotifications();
                JSArray arr = new JSArray();
                for (com.jarvis.assistant.autopilot.IncomingChatNotification item : items) {
                    arr.put(jsonObjectToJSObject(item.toJsonObject()));
                }
                JSObject ret = new JSObject();
                ret.put("success", true);
                ret.put("listenerConnected", com.jarvis.assistant.autopilot.JarvisNotificationListenerService.isConnected());
                ret.put("messages", arr);
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed loading autonomous messages feed: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void sendAutonomousMessageDraft(PluginCall call) {
        final String key = call.getString("key", "").trim();
        final String customReply = call.getString("replyText", null);
        if (key.isEmpty()) {
            resolveFailure(call, "Notification key is required to send draft.");
            return;
        }
        bgExecutor.execute(() -> {
            try {
                boolean sent = com.jarvis.assistant.autopilot.JarvisNotificationListenerService
                    .approveAndSendDraft(key, customReply);
                JSObject ret = new JSObject();
                ret.put("success", sent);
                ret.put("message", sent
                    ? "Reply dispatched cleanly."
                    : "Unable to dispatch reply automatically (notification action may have expired).");
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed sending autonomous message draft: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void dismissAutonomousMessageDraft(PluginCall call) {
        final String key = call.getString("key", "").trim();
        if (key.isEmpty()) {
            resolveFailure(call, "Notification key is required to dismiss draft.");
            return;
        }
        bgExecutor.execute(() -> {
            try {
                boolean dismissed = com.jarvis.assistant.autopilot.JarvisNotificationListenerService
                    .dismissDraft(key);
                JSObject ret = new JSObject();
                ret.put("success", dismissed);
                ret.put("message", dismissed ? "Draft dismissed." : "Draft not found.");
                call.resolve(ret);
            } catch (Exception e) {
                resolveFailure(call, "Failed dismissing draft: " + e.getMessage());
            }
        });
    }

    private void resolveSuccess(PluginCall call, String message) {
        JSObject ret = new JSObject();
        ret.put("success", true);
        ret.put("message", message);
        call.resolve(ret);
    }

    private void resolveFailure(PluginCall call, String message) {
        JSObject ret = new JSObject();
        ret.put("success", false);
        ret.put("message", message);
        call.resolve(ret);
    }
}
