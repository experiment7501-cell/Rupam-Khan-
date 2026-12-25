package com.jarvis.assistant;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.util.Base64;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import java.util.List;

/**
 * Native Android Foreground Service (with FOREGROUND_SERVICE_TYPE_MICROPHONE) that
 * maintains a persistent, open 16kHz PCM16 AudioRecord stream for JARVIS Live Voice Call.
 *
 * All adaptive noise-floor tracking, far-field AGC, soft limiting, and pre-roll VAD
 * run directly on the native urgent-audio background thread so the WebView UI thread
 * experiences zero JS DSP load and zero bridge flooding during silence or UI scrolling.
 */
public class JarvisVoiceService extends Service {
    public static final String CHANNEL_ID = "jarvis_hands_free_channel";
    public static final int NOTIFICATION_ID = 1042;
    public static final String ACTION_START = "com.jarvis.assistant.ACTION_START_HANDS_FREE";
    public static final String ACTION_STOP = "com.jarvis.assistant.ACTION_STOP_HANDS_FREE";
    public static final String ACTION_LISTEN_NOW = "com.jarvis.assistant.ACTION_LISTEN_NOW";
    public static final String ACTION_REPLY_DUCKING = "com.jarvis.assistant.ACTION_REPLY_DUCKING";

    private static final int SAMPLE_RATE_HZ = 16000;
    // 160ms chunk at 16kHz mono (2560 samples = 5120 bytes): optimal latency vs. bridge throughput
    private static final int CHUNK_SAMPLES = 2560;
    private static final float SPEAKER_ECHO_GATE_MULTIPLIER = 2.2f;
    // Keep speech gate open for ~480ms (3 chunks * 160ms) after voice drops so word endings are never clipped
    private static final int SPEECH_HANGOVER_CHUNKS = 3;
    // Emit ~1.28s (8 chunks * 160ms) of pure digital-zero PCM after hang-time so Gemini server VAD ends turn cleanly
    private static final int ZERO_SILENCE_TAIL_CHUNKS = 8;

    public interface CommandListener {
        void onBackgroundCommand(
            String command,
            String rawTranscript,
            float confidence,
            boolean hasExplicitConfidence,
            boolean isLowConfidence,
            boolean mediaActive
        );
    }

    public interface AudioStreamListener {
        void onPcmAudioChunk(
            String base64Pcm16k,
            float rmsLevel,
            boolean mediaActive,
            boolean assistantSpeaking,
            boolean activeSpeech
        );
    }

    private static volatile boolean isRunning = false;
    private static volatile boolean keepAliveRequested = false;
    private static volatile boolean pausedForPhoneCall = false;
    private static volatile JarvisVoiceService activeServiceInstance = null;
    private static volatile boolean pendingNativeListen = true;
    private static volatile String pendingLanguageTag = "";
    private static volatile String pendingStatusText = "Live Voice Call active — continuous listening";
    private static volatile CommandListener commandListener;
    private static volatile AudioStreamListener audioStreamListener;
    private static volatile boolean assistantSpeaking = false;
    private static volatile long lastExternalMediaActiveAtMs = 0L;
    private static volatile long suppressSelfEchoUntilMs = 0L;
    private static volatile String micNoiseFilterLevel = "balanced";
    private static final java.util.concurrent.atomic.AtomicLong standbySessionCounter = new java.util.concurrent.atomic.AtomicLong(0L);
    private static volatile long minValidStandbySessionToken = 0L;
    public static final String EXTRA_SESSION_TOKEN = "standbySessionToken";
    public static final String EXTRA_FORCE_STOP = "forceStop";

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile boolean nativeListenActive = false;
    private volatile boolean captureThreadRunning = false;
    private Thread audioCaptureThread = null;
    private volatile AudioRecord activeAudioRecord = null;
    private final Object captureLock = new Object();
    private final Object audioRecordReleaseLock = new Object();

    private boolean hasReplyDuckFocus = false;
    private final Runnable abandonDuckFocusRunnable = this::abandonReplyDuckAudioFocus;

    public static boolean isServiceRunning() {
        return isRunning;
    }

    public static long currentStandbySessionToken() {
        return standbySessionCounter.get();
    }

    /**
     * Pure rule: ignore ONLY stale internal ACTION_STOP intents carrying a positive token
     * older than the current active session token. Explicit user stops (forceStop=true or
     * missing token <= 0L) always stop immediately.
     */
    public static boolean shouldIgnoreStopIntent(long intentSessionToken, boolean forceStop) {
        if (forceStop) return false;
        long activeMin = minValidStandbySessionToken;
        return intentSessionToken > 0L && intentSessionToken < activeMin;
    }

    public static void resetSessionTokensForTesting() {
        standbySessionCounter.set(0L);
        minValidStandbySessionToken = 0L;
    }

    public static void setKeepAliveRequested(boolean requested) {
        keepAliveRequested = requested;
    }

    public static boolean isKeepAliveRequested() {
        return keepAliveRequested;
    }

    public static void rememberRequestedConfig(
        boolean nativeListen,
        @Nullable String languageTag,
        @Nullable String statusText
    ) {
        pendingNativeListen = nativeListen;
        if (languageTag != null && !languageTag.trim().isEmpty()) {
            pendingLanguageTag = languageTag.trim();
        }
        if (statusText != null && !statusText.trim().isEmpty()) {
            pendingStatusText = statusText.trim();
        }
    }

    public static long beginStandbySession() {
        long token = standbySessionCounter.incrementAndGet();
        minValidStandbySessionToken = token;
        keepAliveRequested = true;
        return token;
    }

    public static Intent buildPendingStartIntent(Context ctx) {
        long token = standbySessionCounter.get();
        if (token <= 0L) {
            token = standbySessionCounter.incrementAndGet();
            minValidStandbySessionToken = token;
        }
        Intent intent = new Intent(ctx, JarvisVoiceService.class);
        intent.setAction(ACTION_START);
        intent.putExtra("status", pendingStatusText);
        intent.putExtra("nativeListen", pendingNativeListen);
        intent.putExtra(EXTRA_SESSION_TOKEN, token);
        if (pendingLanguageTag != null && !pendingLanguageTag.isEmpty()) {
            intent.putExtra("languageTag", pendingLanguageTag);
        }
        return intent;
    }

    public static void setCommandListener(@Nullable CommandListener listener) {
        commandListener = listener;
    }

    public static void setAudioStreamListener(@Nullable AudioStreamListener listener) {
        audioStreamListener = listener;
    }

    public static void setMicNoiseFilterLevel(@Nullable String level) {
        if (level == null) {
            micNoiseFilterLevel = "balanced";
            return;
        }
        String normalized = level.trim().toLowerCase(java.util.Locale.US);
        if ("low".equals(normalized) || "balanced".equals(normalized) || "strict".equals(normalized)) {
            micNoiseFilterLevel = normalized;
        } else {
            micNoiseFilterLevel = "balanced";
        }
    }

    /**
     * Cancels any pending standby start, stops capture cooperatively (worker's own finally block
     * calls {@link AudioRecord#release()} — never released from an external thread), and invokes
     * {@code onReleased} off the main thread once the worker exits.
     */
    public static void releaseMicForLiveHandoverAsync(@Nullable Runnable onReleased) {
        keepAliveRequested = false;
        pendingNativeListen = false;
        minValidStandbySessionToken = standbySessionCounter.incrementAndGet();
        audioStreamListener = null;
        JarvisVoiceService svc = activeServiceInstance;
        if (svc == null) {
            if (onReleased != null) onReleased.run();
            return;
        }
        svc.nativeListenActive = false;
        svc.assistantSpeaking = false;
        Thread workerToAwait = svc.requestStopCaptureNoBlock();
        Thread releaser = new Thread(() -> {
            if (workerToAwait != null) {
                try {
                    workerToAwait.join(1_200L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
            if (workerToAwait == null || !workerToAwait.isAlive()) {
                synchronized (svc.audioRecordReleaseLock) {
                    // Fence confirming worker finally block finished AudioRecord.release().
                }
            }
            if (onReleased != null) {
                onReleased.run();
            }
        }, "jarvis-mic-handover-wait");
        releaser.setDaemon(true);
        releaser.start();
    }

    /**
     * Cancels any pending standby start and releases the wake-word mic safely without blocking
     * the Android Main thread (zero Main-thread ANR on {@code Thread.join()}).
     */
    public static void releaseMicSynchronouslyForLiveHandover() {
        keepAliveRequested = false;
        pendingNativeListen = false;
        minValidStandbySessionToken = standbySessionCounter.incrementAndGet();
        audioStreamListener = null;
        JarvisVoiceService svc = activeServiceInstance;
        if (svc != null) {
            svc.nativeListenActive = false;
            svc.assistantSpeaking = false;
            if (Looper.myLooper() == Looper.getMainLooper()) {
                // Never block Main thread waiting on AudioRecord.read(); worker releases in finally.
                svc.requestStopCaptureNoBlock();
            } else {
                svc.stopPersistentAudioStream();
                synchronized (svc.audioRecordReleaseLock) {
                    // Fence ensuring worker finally block completed AudioRecord.release().
                }
            }
        }
    }

    public static void setReplySpeakingState(@Nullable Context ctx, boolean speaking) {
        long now = System.currentTimeMillis();
        if (speaking) {
            assistantSpeaking = true;
            suppressSelfEchoUntilMs = now + 25_000L;
        } else {
            assistantSpeaking = false;
            suppressSelfEchoUntilMs = now + 420L;
        }

        if (ctx == null || !isRunning) return;
        JarvisVoiceService svc = activeServiceInstance;
        if (svc != null) {
            svc.mainHandler.post(() -> {
                if (activeServiceInstance == svc) {
                    svc.handleReplyDuckingAction(speaking);
                }
            });
            return;
        }
        try {
            Intent duckIntent = new Intent(ctx, JarvisVoiceService.class);
            duckIntent.setAction(ACTION_REPLY_DUCKING);
            duckIntent.putExtra("speaking", speaking);
            ctx.startService(duckIntent);
        } catch (Exception ignored) {
        }
    }

    public static void setPhoneCallActive(@Nullable Context ctx, boolean active) {
        pausedForPhoneCall = active;
        if (active) {
            assistantSpeaking = false;
            JarvisVoiceService svc = activeServiceInstance;
            if (svc != null) {
                svc.stopPersistentAudioStream();
            }
        } else if (keepAliveRequested && ctx != null) {
            JarvisVoiceService svc = activeServiceInstance;
            if (isRunning && svc != null) {
                svc.nativeListenActive = pendingNativeListen;
                if (pendingNativeListen) {
                    svc.ensurePersistentAudioStreamStarted();
                }
            } else {
                try {
                    Intent startIntent = buildPendingStartIntent(ctx);
                    ContextCompat.startForegroundService(ctx, startIntent);
                } catch (Exception ignored) {
                }
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeServiceInstance = this;
        createNotificationChannel();
        acquireWakeLock();
        try {
            com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel tunnel =
                    com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel.Companion.getInstance(this);
            com.jarvis.assistant.handoff.OneSoulHandoffRuntime.Companion.getInstance(this)
                    .attachToTunnel(tunnel);
        } catch (Throwable t) {
            com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics.INSTANCE
                    .recordError("JarvisVoiceService", "OneSoulHandoffRuntime attach deferred", t, System.currentTimeMillis());
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            long intentToken = intent.getLongExtra(EXTRA_SESSION_TOKEN, -1L);
            boolean forceStop = intent.getBooleanExtra(EXTRA_FORCE_STOP, false);
            if (shouldIgnoreStopIntent(intentToken, forceStop)) {
                return isRunning ? START_STICKY : START_NOT_STICKY;
            }
            keepAliveRequested = false;
            minValidStandbySessionToken = standbySessionCounter.incrementAndGet();
            stopHandsFreeService();
            return START_NOT_STICKY;
        }

        if (intent != null && ACTION_REPLY_DUCKING.equals(intent.getAction())) {
            boolean speaking = intent.getBooleanExtra("speaking", false);
            handleReplyDuckingAction(speaking);
            return isRunning ? START_STICKY : START_NOT_STICKY;
        }

        long sessionToken = intent != null ? intent.getLongExtra(EXTRA_SESSION_TOKEN, -1L) : -1L;
        if (sessionToken > 0L && sessionToken < minValidStandbySessionToken) {
            // Cancelled before onStartCommand executed: satisfy foreground contract briefly if started via startForegroundService, then shut down immediately.
            if (ensureForegroundStarted("Stopping standby...")) {
                stopHandsFreeService();
            } else {
                stopSelf();
            }
            return START_NOT_STICKY;
        }

        keepAliveRequested = true;

        if (intent != null && intent.hasExtra("languageTag")) {
            String rawLang = intent.getStringExtra("languageTag");
            if (rawLang != null && !rawLang.trim().isEmpty()) {
                pendingLanguageTag = rawLang.trim();
            }
        }

        if (intent != null && ACTION_LISTEN_NOW.equals(intent.getAction())) {
            if (!isRunning && !ensureForegroundStarted("Live Voice Call active — speak anytime")) {
                stopSelf();
                return START_NOT_STICKY;
            }
            assistantSpeaking = false;
            suppressSelfEchoUntilMs = 0L;
            abandonReplyDuckAudioFocus();
            nativeListenActive = true;
            updateNotification("Live Voice Call active — speak anytime");
            ensurePersistentAudioStreamStarted();
            return START_STICKY;
        }

        String statusText = "Live Voice Call active — continuous listening";
        if (intent != null && intent.hasExtra("status")) {
            String customStatus = intent.getStringExtra("status");
            if (customStatus != null && !customStatus.trim().isEmpty()) {
                statusText = customStatus.trim();
            }
        }

        boolean requestedNativeListen = intent == null || intent.getBooleanExtra("nativeListen", true);
        rememberRequestedConfig(requestedNativeListen, pendingLanguageTag, statusText);

        if (!ensureForegroundStarted(statusText)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        if (sessionToken > 0L && sessionToken < minValidStandbySessionToken) {
            stopHandsFreeService();
            return START_NOT_STICKY;
        }

        acquireWakeLock();
        updateNotification(statusText);

        if (requestedNativeListen && !pausedForPhoneCall) {
            nativeListenActive = true;
            ensurePersistentAudioStreamStarted();
        } else if (!requestedNativeListen) {
            nativeListenActive = false;
            stopPersistentAudioStream();
        } else {
            nativeListenActive = true;
            stopPersistentAudioStream();
        }

        return START_STICKY;
    }

    private boolean ensureForegroundStarted(String statusText) {
        boolean hasMicPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !hasMicPerm) {
            isRunning = false;
            return false;
        }
        Notification notification = buildNotification(statusText);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMicPerm) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                );
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            isRunning = true;
            return true;
        } catch (Exception e) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                try {
                    startForeground(NOTIFICATION_ID, notification);
                    isRunning = true;
                    return true;
                } catch (Exception ignored) {
                }
            }
            isRunning = false;
            return false;
        }
    }

    private void handleReplyDuckingAction(boolean speaking) {
        if (speaking) {
            mainHandler.removeCallbacks(abandonDuckFocusRunnable);
            requestReplyDuckAudioFocus();
        } else {
            mainHandler.removeCallbacks(abandonDuckFocusRunnable);
            mainHandler.postDelayed(abandonDuckFocusRunnable, 240L);
            if (isRunning && nativeListenActive) {
                ensurePersistentAudioStreamStarted();
            }
        }
    }

    private void ensurePersistentAudioStreamStarted() {
        synchronized (captureLock) {
            if (!isRunning || !nativeListenActive || pausedForPhoneCall) return;
            if (captureThreadRunning && audioCaptureThread != null && audioCaptureThread.isAlive()) {
                return;
            }
            captureThreadRunning = true;
            Thread worker = new Thread(this::runPersistentAudioCaptureLoop, "jarvis-fgs-audiorecord");
            worker.setDaemon(true);
            audioCaptureThread = worker;
            worker.start();
        }
    }

    @Nullable
    private Thread requestStopCaptureNoBlock() {
        Thread threadToJoin;
        synchronized (captureLock) {
            captureThreadRunning = false;
            AudioRecord active = activeAudioRecord;
            if (active != null) {
                try {
                    if (active.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                        active.stop();
                    }
                } catch (Exception ignored) {
                }
            }
            threadToJoin = audioCaptureThread;
            if (threadToJoin != null) {
                try {
                    threadToJoin.interrupt();
                } catch (Exception ignored) {
                }
                audioCaptureThread = null;
            }
        }
        return (threadToJoin != null && threadToJoin != Thread.currentThread()) ? threadToJoin : null;
    }

    private void stopPersistentAudioStream() {
        Thread threadToJoin = requestStopCaptureNoBlock();
        if (threadToJoin != null && Looper.myLooper() != Looper.getMainLooper()) {
            try {
                threadToJoin.join(700L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Nullable
    private AudioRecord createInitializedAudioRecord(int minBufBytes) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        int bufferSizeBytes = Math.max(minBufBytes * 2, CHUNK_SAMPLES * 2 * 4);
        int[] audioSources = new int[]{
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        };

        for (int source : audioSources) {
            AudioRecord candidate = null;
            try {
                candidate = new AudioRecord(
                    source,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSizeBytes
                );
                if (candidate.getState() == AudioRecord.STATE_INITIALIZED) {
                    return candidate;
                }
                candidate.release();
            } catch (Exception ignored) {
                if (candidate != null) {
                    try {
                        candidate.release();
                    } catch (Exception ignoredRelease) {
                    }
                }
            }
        }
        return null;
    }

    private void runPersistentAudioCaptureLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        } catch (Exception ignored) {
        }

        int minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        );
        if (minBufBytes <= 0) {
            minBufBytes = CHUNK_SAMPLES * 2;
        }

        short[] pcmShorts = new short[CHUNK_SAMPLES];
        byte[] pcmBytes = new byte[CHUNK_SAMPLES * 2];
        final String zeroSilenceChunkBase64 = Base64.encodeToString(new byte[CHUNK_SAMPLES * 2], Base64.NO_WRAP);
        int consecutiveBargeInFrames = 0;
        long lastMediaCheckMs = 0L;
        boolean cachedMediaActive = false;

        // Native thread adaptive noise floor, AGC, hang-time, zero-tail, and pre-roll state
        float noiseFloorRms = 0.003f;
        float currentAgcGain = 1.0f;
        int speechHangoverChunks = 0;
        int zeroTailChunksRemaining = 0;
        String preRollChunkBase64 = null;
        float preRollRms = 0f;

        while (captureThreadRunning && isRunning && nativeListenActive && !pausedForPhoneCall) {
            AudioRecord record = null;
            AcousticEchoCanceler aec = null;
            NoiseSuppressor ns = null;
            AutomaticGainControl agc = null;

            try {
                record = createInitializedAudioRecord(minBufBytes);
                if (record == null) {
                    Thread.sleep(500L);
                    continue;
                }
                activeAudioRecord = record;

                int sessionId = record.getAudioSessionId();
                try {
                    if (AcousticEchoCanceler.isAvailable()) {
                        aec = AcousticEchoCanceler.create(sessionId);
                        if (aec != null) aec.setEnabled(true);
                    }
                } catch (Exception ignored) {
                }
                try {
                    if (NoiseSuppressor.isAvailable()) {
                        ns = NoiseSuppressor.create(sessionId);
                        if (ns != null) ns.setEnabled(true);
                    }
                } catch (Exception ignored) {
                }
                try {
                    if (AutomaticGainControl.isAvailable()) {
                        agc = AutomaticGainControl.create(sessionId);
                        if (agc != null) agc.setEnabled(true);
                    }
                } catch (Exception ignored) {
                }

                record.startRecording();
                if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                    releaseAudioEffectsAndRecord(record, aec, ns, agc);
                    Thread.sleep(400L);
                    continue;
                }

                while (captureThreadRunning && isRunning && nativeListenActive && !pausedForPhoneCall) {
                    int totalSamplesRead = 0;
                    boolean readFailed = false;

                    while (totalSamplesRead < CHUNK_SAMPLES && captureThreadRunning && isRunning && nativeListenActive && !pausedForPhoneCall) {
                        int read = record.read(pcmShorts, totalSamplesRead, CHUNK_SAMPLES - totalSamplesRead);
                        if (read > 0) {
                            totalSamplesRead += read;
                        } else if (read == 0) {
                            Thread.sleep(5L);
                        } else {
                            readFailed = true;
                            break;
                        }
                    }

                    if (readFailed || totalSamplesRead <= 0) {
                        break;
                    }

                    long now = System.currentTimeMillis();
                    if (now - lastMediaCheckMs >= 750L) {
                        lastMediaCheckMs = now;
                        cachedMediaActive = isUniversalMediaPlaybackActive();
                    }

                    double sumSq = 0.0;
                    for (int i = 0; i < totalSamplesRead; i++) {
                        float norm = pcmShorts[i] / 32768.0f;
                        sumSq += norm * norm;
                    }
                    float rawRms = (float) Math.sqrt(sumSq / totalSamplesRead);

                    boolean inSelfEchoWindow = assistantSpeaking || now < suppressSelfEchoUntilMs;

                    // Update stationary noise floor estimate on native thread (freeze upward drift during echo playback)
                    if (!inSelfEchoWindow) {
                        if (rawRms < noiseFloorRms) {
                            noiseFloorRms = Math.max(0.00035f, noiseFloorRms * 0.85f + rawRms * 0.15f);
                        } else if (rawRms < noiseFloorRms * 1.60f) {
                            noiseFloorRms = Math.min(0.18f, noiseFloorRms * 0.985f + rawRms * 0.015f);
                        }
                    }

                    // Select configurable 3-level Mic Noise Filter preset
                    String filterMode = micNoiseFilterLevel;
                    float baseTriggerRatio;
                    float baseMinSpeechRms;
                    if ("low".equals(filterMode)) {
                        baseTriggerRatio = cachedMediaActive ? 2.25f : 1.75f;
                        baseMinSpeechRms = cachedMediaActive ? 0.011f : 0.0045f;
                    } else if ("strict".equals(filterMode)) {
                        baseTriggerRatio = cachedMediaActive ? 3.15f : 2.75f;
                        baseMinSpeechRms = cachedMediaActive ? 0.025f : 0.0155f;
                    } else {
                        baseTriggerRatio = cachedMediaActive ? 2.65f : 2.15f;
                        baseMinSpeechRms = cachedMediaActive ? 0.016f : 0.0085f;
                    }

                    // Dynamic 2.2x speaker-echo protection while JARVIS is speaking out loud
                    float effectiveMinSpeechRms = inSelfEchoWindow
                        ? baseMinSpeechRms * SPEAKER_ECHO_GATE_MULTIPLIER
                        : baseMinSpeechRms;
                    float effectiveTriggerRatio = inSelfEchoWindow
                        ? Math.max(baseTriggerRatio * 1.15f, 2.35f)
                        : baseTriggerRatio;

                    boolean voiceDetectedNow = (rawRms >= noiseFloorRms * effectiveTriggerRatio)
                        && (rawRms >= effectiveMinSpeechRms);

                    if (inSelfEchoWindow) {
                        if (voiceDetectedNow) {
                            consecutiveBargeInFrames++;
                        } else {
                            consecutiveBargeInFrames = 0;
                        }
                        // Require clear intentional speech to barge in while JARVIS speaks
                        if (consecutiveBargeInFrames < 2) {
                            voiceDetectedNow = false;
                            speechHangoverChunks = 0;
                            preRollChunkBase64 = null;
                        }
                    } else {
                        consecutiveBargeInFrames = 0;
                    }

                    AudioStreamListener listener = audioStreamListener;
                    if (listener == null) continue;

                    if (voiceDetectedNow || speechHangoverChunks > 0) {
                        // Apply native far-field AGC & soft limiter directly on short[] buffer
                        if (voiceDetectedNow) {
                            float maxGain = cachedMediaActive ? 2.4f : 7.5f;
                            float desiredGain = Math.max(1.0f, Math.min(maxGain, 0.165f / Math.max(0.001f, rawRms)));
                            currentAgcGain += (desiredGain - currentAgcGain) * 0.25f;
                        } else {
                            currentAgcGain += (1.0f - currentAgcGain) * 0.18f;
                        }

                        double postSumSq = 0.0;
                        int byteIdx = 0;
                        for (int i = 0; i < totalSamplesRead; i++) {
                            float scaled = (pcmShorts[i] / 32768.0f) * currentAgcGain;
                            float abs = Math.abs(scaled);
                            if (abs > 0.78f) {
                                float excess = abs - 0.78f;
                                float limited = 0.78f + (0.14f * excess) / (0.14f + excess);
                                scaled = scaled < 0f ? -limited : limited;
                            }
                            postSumSq += scaled * scaled;
                            short outShort = (short) Math.max(-32768, Math.min(32767, Math.round(scaled * 32767.0f)));
                            pcmBytes[byteIdx++] = (byte) (outShort & 0xFF);
                            pcmBytes[byteIdx++] = (byte) ((outShort >> 8) & 0xFF);
                        }
                        float postRms = (float) Math.sqrt(postSumSq / totalSamplesRead);
                        String b64 = Base64.encodeToString(pcmBytes, 0, byteIdx, Base64.NO_WRAP);

                        if (voiceDetectedNow) {
                            // Flush 160ms pre-roll chunk on speech onset so initial consonants are never clipped
                            if (speechHangoverChunks == 0 && !inSelfEchoWindow && preRollChunkBase64 != null) {
                                listener.onPcmAudioChunk(preRollChunkBase64, preRollRms, cachedMediaActive, assistantSpeaking, true);
                                preRollChunkBase64 = null;
                            }
                            speechHangoverChunks = SPEECH_HANGOVER_CHUNKS;
                            zeroTailChunksRemaining = ZERO_SILENCE_TAIL_CHUNKS;
                            listener.onPcmAudioChunk(b64, postRms, cachedMediaActive, assistantSpeaking, true);
                        } else {
                            speechHangoverChunks--;
                            listener.onPcmAudioChunk(b64, postRms, cachedMediaActive, assistantSpeaking, true);
                        }
                    } else if (zeroTailChunksRemaining > 0) {
                        // Clean digital silence clamping (~1.28s of pure 0x00 Int16 frames) for crisp Gemini VAD turn-end
                        zeroTailChunksRemaining--;
                        currentAgcGain += (1.0f - currentAgcGain) * 0.15f;
                        preRollChunkBase64 = null;
                        listener.onPcmAudioChunk(zeroSilenceChunkBase64, 0f, cachedMediaActive, assistantSpeaking, false);
                    } else {
                        // Extended idle silence: keep rolling 160ms pre-roll in Java memory (only when not echoing)
                        // and pause all outgoing packets so room static/fan hum never reaches Gemini Live
                        currentAgcGain += (1.0f - currentAgcGain) * 0.12f;
                        if (!inSelfEchoWindow) {
                            int byteIdx = 0;
                            for (int i = 0; i < totalSamplesRead; i++) {
                                short s = pcmShorts[i];
                                pcmBytes[byteIdx++] = (byte) (s & 0xFF);
                                pcmBytes[byteIdx++] = (byte) ((s >> 8) & 0xFF);
                            }
                            preRollChunkBase64 = Base64.encodeToString(pcmBytes, 0, byteIdx, Base64.NO_WRAP);
                            preRollRms = rawRms;
                        } else {
                            preRollChunkBase64 = null;
                        }
                    }
                }
            } catch (InterruptedException ie) {
                releaseAudioEffectsAndRecord(record, aec, ns, agc);
                break;
            } catch (Exception ignored) {
                try {
                    Thread.sleep(300L);
                } catch (InterruptedException ie) {
                    releaseAudioEffectsAndRecord(record, aec, ns, agc);
                    break;
                }
            } finally {
                releaseAudioEffectsAndRecord(record, aec, ns, agc);
            }
        }
    }

    private void releaseAudioEffectsAndRecord(
        @Nullable AudioRecord record,
        @Nullable AcousticEchoCanceler aec,
        @Nullable NoiseSuppressor ns,
        @Nullable AutomaticGainControl agc
    ) {
        synchronized (audioRecordReleaseLock) {
            if (activeAudioRecord == record) {
                activeAudioRecord = null;
            }
            if (aec != null) {
                try {
                    aec.release();
                } catch (Exception ignored) {
                }
            }
            if (ns != null) {
                try {
                    ns.release();
                } catch (Exception ignored) {
                }
            }
            if (agc != null) {
                try {
                    agc.release();
                } catch (Exception ignored) {
                }
            }
            if (record != null) {
                try {
                    if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                        record.stop();
                    }
                } catch (Exception ignored) {
                }
                try {
                    record.release();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void updateNotification(String statusText) {
        try {
            NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.notify(NOTIFICATION_ID, buildNotification(statusText));
            }
        } catch (Exception ignored) {
        }
    }

    private boolean isUniversalMediaPlaybackActive() {
        long now = System.currentTimeMillis();
        if (assistantSpeaking) {
            return (now - lastExternalMediaActiveAtMs) <= 30_000L;
        }
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;

            boolean hardwareMusicActive = am.isMusicActive();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                List<AudioPlaybackConfiguration> configs = am.getActivePlaybackConfigurations();
                if (configs != null && !configs.isEmpty()) {
                    for (AudioPlaybackConfiguration cfg : configs) {
                        AudioAttributes attrs = cfg.getAudioAttributes();
                        if (attrs != null) {
                            int usage = attrs.getUsage();
                            int content = attrs.getContentType();
                            if (usage == AudioAttributes.USAGE_MEDIA
                                || usage == AudioAttributes.USAGE_GAME
                                || usage == AudioAttributes.USAGE_UNKNOWN
                                || content == AudioAttributes.CONTENT_TYPE_MOVIE
                                || content == AudioAttributes.CONTENT_TYPE_MUSIC) {
                                lastExternalMediaActiveAtMs = now;
                                return true;
                            }
                        }
                    }
                }
            }
            if (hardwareMusicActive) {
                lastExternalMediaActiveAtMs = now;
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private void acquireWakeLock() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "JarvisOS::HandsFreeVoiceWakeLock"
                    );
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) {
                wakeLock.acquire(12 * 60 * 60 * 1000L);
            }
        } catch (Exception ignored) {
        }

        try {
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    int lockMode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                        ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                        : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    wifiLock = wm.createWifiLock(lockMode, "JarvisOS::HandsFreeWifiLock");
                    wifiLock.setReferenceCounted(false);
                }
            }
            if (wifiLock != null && !wifiLock.isHeld()) {
                wifiLock.acquire();
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {
        }
        try {
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    private void requestReplyDuckAudioFocus() {
        if (hasReplyDuckFocus) return;
        hasReplyDuckFocus = true;
        try {
            com.jarvis.assistant.voice.AssistantAudioFocusController
                .getInstance(this)
                .acquire("voice_service_reply");
        } catch (Exception ignored) {
        }
    }

    private void abandonReplyDuckAudioFocus() {
        mainHandler.removeCallbacks(abandonDuckFocusRunnable);
        if (!hasReplyDuckFocus) return;
        hasReplyDuckFocus = false;
        try {
            com.jarvis.assistant.voice.AssistantAudioFocusController
                .getInstance(this)
                .release("voice_service_reply");
        } catch (Exception ignored) {
        } finally {
            if (!isRunning && !keepAliveRequested) {
                stopSelf();
            }
        }
    }

    private void stopHandsFreeService() {
        isRunning = false;
        keepAliveRequested = false;
        nativeListenActive = false;
        assistantSpeaking = false;
        stopPersistentAudioStream();
        abandonReplyDuckAudioFocus();
        releaseWakeLock();
        try {
            stopForeground(true);
        } catch (Exception ignored) {
        }
        stopSelf();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (!keepAliveRequested) {
            stopHandsFreeService();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onTimeout(int startId) {
        stopHandsFreeService();
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        stopHandsFreeService();
    }

    @Override
    public void onDestroy() {
        if (activeServiceInstance == this) {
            activeServiceInstance = null;
        }
        isRunning = false;
        nativeListenActive = false;
        assistantSpeaking = false;
        stopPersistentAudioStream();
        abandonReplyDuckAudioFocus();
        releaseWakeLock();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "JARVIS Live Voice Call Service",
                NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Maintains a persistent, open microphone stream for JARVIS Live Voice Call");
            channel.setShowBadge(false);
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification(String contentText) {
        Intent openAppIntent = new Intent(this, MainActivity.class);
        openAppIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        final int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pendingOpen = PendingIntent.getActivity(this, 0, openAppIntent, flags);

        Intent listenNowIntent = new Intent(this, JarvisVoiceService.class);
        listenNowIntent.setAction(ACTION_LISTEN_NOW);
        PendingIntent pendingListenNow = PendingIntent.getService(this, 1, listenNowIntent, flags);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("JARVIS — Live Voice Call Active")
            .setContentText(contentText)
            .setContentIntent(pendingOpen)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_btn_speak_now, "Speak Now", pendingListenNow);
        return com.jarvis.assistant.ui.JarvisNotificationBranding.apply(this, builder).build();
    }
}
