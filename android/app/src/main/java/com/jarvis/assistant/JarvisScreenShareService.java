package com.jarvis.assistant;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.jarvis.assistant.vision.ScreenVisionGate;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * Native Android Foreground Service (foregroundServiceType="mediaProjection") for
 * real-time continuous Screen Sharing & Visual Grounding across Android 6–15.
 *
 * Captures the live device display into an ImageReader VirtualDisplay, downscales
 * cleanly to ~720p JPEG, caches the newest frame for instant tool inspection, and
 * emits throttled frames to the JARVIS plugin listener.
 */
public class JarvisScreenShareService extends Service {
    public static final String CHANNEL_ID = "jarvis_screen_share_channel";
    public static final int NOTIFICATION_ID = 1043;
    public static final String ACTION_START = "com.jarvis.assistant.ACTION_START_SCREEN_SHARE";
    public static final String ACTION_STOP = "com.jarvis.assistant.ACTION_STOP_SCREEN_SHARE";
    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";
    public static final String EXTRA_INTERVAL_MS = "intervalMs";

    public interface FrameListener {
        void onScreenFrame(String base64Jpeg, int screenWidth, int screenHeight, long timestampMs);
        void onScreenShareStateChanged(boolean active, String reason);
    }

    private static final class CachedFrame {
        final String base64Jpeg;
        final long timestampMs;

        CachedFrame(String base64Jpeg, long timestampMs) {
            this.base64Jpeg = base64Jpeg;
            this.timestampMs = timestampMs;
        }
    }

    private static volatile boolean running = false;
    private static volatile FrameListener frameListener;
    private static final java.util.concurrent.atomic.AtomicReference<CachedFrame> latestFrameSnapshot =
        new java.util.concurrent.atomic.AtomicReference<>(null);
    private static volatile int latestScreenWidth = 0;
    private static volatile int latestScreenHeight = 0;

    private MediaProjection mediaProjection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread captureThread;
    private Handler captureHandler;
    private int captureWidth = 720;
    private int captureHeight = 1280;
    private int fullScreenWidth = 1080;
    private int fullScreenHeight = 1920;
    private long frameIntervalMs = 1200L;
    private long lastEmittedMs = 0L;
    private long lastFrameHash = 0L;
    private Bitmap reusablePaddedBitmap = null;
    private Bitmap reusableCroppedBitmap = null;
    private final ByteArrayOutputStream reusableJpegOut = new ByteArrayOutputStream(40 * 1024);

    public static boolean isRunning() {
        return running;
    }

    public static void setFrameListener(@Nullable FrameListener listener) {
        frameListener = listener;
    }

    @Nullable
    public static String getLatestFrameBase64(long maxAgeMs) {
        if (!running || maxAgeMs <= 0L) return null;
        CachedFrame snapshot = latestFrameSnapshot.get();
        if (snapshot == null || snapshot.base64Jpeg == null || snapshot.base64Jpeg.isEmpty()) {
            return null;
        }
        long ageMs = System.currentTimeMillis() - snapshot.timestampMs;
        if (ageMs < 0L || ageMs > maxAgeMs) {
            return null;
        }
        return snapshot.base64Jpeg;
    }

    public static int getLatestScreenWidth() {
        return latestScreenWidth;
    }

    public static int getLatestScreenHeight() {
        return latestScreenHeight;
    }

    private static volatile long dynamicIntervalOverrideMs = 0L;

    public static void setCaptureIntervalMs(long intervalMs) {
        dynamicIntervalOverrideMs = Math.max(500L, Math.min(5000L, intervalMs));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopScreenCapture("Stopped by user");
            return START_NOT_STICKY;
        }

        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED);
        Intent resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA);
        long requestedInterval = intent.getLongExtra(EXTRA_INTERVAL_MS, 1200L);
        frameIntervalMs = Math.max(500L, Math.min(5000L, requestedInterval));

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            stopScreenCapture("Missing MediaProjection consent");
            return START_NOT_STICKY;
        }

        // Android 14+ (API 34+) REQUIRES startForeground() with FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        // BEFORE calling MediaProjectionManager.getMediaProjection().
        Notification notification = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                );
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Exception e) {
            notifyState(false, "Foreground service start failed: " + e.getMessage());
            stopSelf();
            return START_NOT_STICKY;
        }

        startProjectionInternal(resultCode, resultData);
        return START_NOT_STICKY;
    }

    private void startProjectionInternal(int resultCode, Intent resultData) {
        releaseProjectionResources();

        try {
            MediaProjectionManager pm =
                (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (pm == null) {
                stopScreenCapture("MediaProjectionManager unavailable");
                return;
            }

            mediaProjection = pm.getMediaProjection(resultCode, resultData);
            if (mediaProjection == null) {
                stopScreenCapture("Failed to create MediaProjection");
                return;
            }

            WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            DisplayMetrics metrics = getResources().getDisplayMetrics();
            int resolvedW = Math.max(1, metrics.widthPixels);
            int resolvedH = Math.max(1, metrics.heightPixels);
            if (wm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    android.view.WindowMetrics windowMetrics = wm.getMaximumWindowMetrics();
                    if (windowMetrics != null && windowMetrics.getBounds() != null) {
                        int mw = windowMetrics.getBounds().width();
                        int mh = windowMetrics.getBounds().height();
                        if (mw > 0 && mh > 0) {
                            resolvedW = mw;
                            resolvedH = mh;
                        }
                    }
                } else if (wm.getDefaultDisplay() != null) {
                    DisplayMetrics realMetrics = new DisplayMetrics();
                    wm.getDefaultDisplay().getRealMetrics(realMetrics);
                    if (realMetrics.widthPixels > 0 && realMetrics.heightPixels > 0) {
                        resolvedW = realMetrics.widthPixels;
                        resolvedH = realMetrics.heightPixels;
                        metrics = realMetrics;
                    }
                }
            }

            fullScreenWidth = resolvedW;
            fullScreenHeight = resolvedH;
            int densityDpi = metrics.densityDpi > 0 ? metrics.densityDpi : DisplayMetrics.DENSITY_DEFAULT;

            // Scale capture resolution cleanly so max dimension <= 720px (fast JPEG, low memory)
            int maxDim = Math.max(fullScreenWidth, fullScreenHeight);
            float scale = maxDim > 720 ? (720f / maxDim) : 1f;
            captureWidth = Math.max(180, Math.round(fullScreenWidth * scale));
            captureHeight = Math.max(180, Math.round(fullScreenHeight * scale));
            // Keep dimensions even for hardware encoders/surfaces
            if ((captureWidth & 1) == 1) captureWidth--;
            if ((captureHeight & 1) == 1) captureHeight--;

            latestScreenWidth = fullScreenWidth;
            latestScreenHeight = fullScreenHeight;

            captureThread = new HandlerThread("JarvisScreenShareThread");
            captureThread.start();
            captureHandler = new Handler(captureThread.getLooper());

            // Android 14+ REQUIRES registering a MediaProjection.Callback BEFORE createVirtualDisplay()
            mediaProjection.registerCallback(projectionCallback, captureHandler);

            imageReader = ImageReader.newInstance(
                captureWidth,
                captureHeight,
                PixelFormat.RGBA_8888,
                2
            );
            imageReader.setOnImageAvailableListener(this::handleImageAvailable, captureHandler);

            virtualDisplay = mediaProjection.createVirtualDisplay(
                "JarvisLiveScreenShare",
                captureWidth,
                captureHeight,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(),
                null,
                captureHandler
            );

            running = true;
            lastEmittedMs = 0L;
            notifyState(true, "Native screen sharing active");
        } catch (Exception e) {
            stopScreenCapture("Screen capture error: " + e.getMessage());
        }
    }

    private final MediaProjection.Callback projectionCallback = new MediaProjection.Callback() {
        @Override
        public void onStop() {
            latestFrameSnapshot.set(null);
            com.jarvis.assistant.vision.VisionFrameArbitrator.onMediaProjectionStoppedMidTask();
            stopScreenCapture("Screen sharing ended by Android system");
        }
    };

    private void reconfigureVirtualDisplayIfRotated() {
        if (virtualDisplay == null || captureHandler == null) return;
        try {
            WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;
            DisplayMetrics metrics = getResources().getDisplayMetrics();
            int nw = Math.max(1, metrics.widthPixels);
            int nh = Math.max(1, metrics.heightPixels);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.view.WindowMetrics wmMetrics = wm.getMaximumWindowMetrics();
                if (wmMetrics != null && wmMetrics.getBounds() != null) {
                    int mw = wmMetrics.getBounds().width();
                    int mh = wmMetrics.getBounds().height();
                    if (mw > 0 && mh > 0) {
                        nw = mw;
                        nh = mh;
                    }
                }
            }
            if (nw == fullScreenWidth && nh == fullScreenHeight) return;
            fullScreenWidth = nw;
            fullScreenHeight = nh;
            latestScreenWidth = nw;
            latestScreenHeight = nh;
            int maxDim = Math.max(nw, nh);
            float scale = maxDim > 720 ? (720f / maxDim) : 1f;
            int cw = Math.max(180, Math.round(nw * scale));
            int ch = Math.max(180, Math.round(nh * scale));
            if ((cw & 1) == 1) cw--;
            if ((ch & 1) == 1) ch--;
            captureWidth = cw;
            captureHeight = ch;
            ImageReader oldReader = imageReader;
            ImageReader newReader = ImageReader.newInstance(cw, ch, PixelFormat.RGBA_8888, 2);
            newReader.setOnImageAvailableListener(this::handleImageAvailable, captureHandler);
            int dpi = metrics.densityDpi > 0 ? metrics.densityDpi : DisplayMetrics.DENSITY_DEFAULT;
            virtualDisplay.resize(cw, ch, dpi);
            virtualDisplay.setSurface(newReader.getSurface());
            imageReader = newReader;
            if (oldReader != null) {
                oldReader.setOnImageAvailableListener(null, null);
                oldReader.close();
            }
            lastFrameHash = 0L;
        } catch (Throwable ignored) {
            // Keep prior surface running cleanly if OS rejects transient mid-rotation resize
        }
    }

    private static long computeSampledBufferHash(ByteBuffer buffer) {
        int limit = buffer.limit();
        if (limit <= 0) return 0L;
        long hash = 0xcbf29ce484222325L;
        int samples = 64;
        int step = Math.max(4, (limit / samples) & ~3);
        for (int pos = 0; pos + 3 < limit; pos += step) {
            int pixel = buffer.getInt(pos);
            hash ^= (pixel & 0xffffffffL);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    private void handleImageAvailable(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null) return;

            if (ScreenVisionGate.isPaused()) {
                return;
            }

            reconfigureVirtualDisplayIfRotated();

            long now = System.currentTimeMillis();
            long effectiveInterval = dynamicIntervalOverrideMs > 0L ? dynamicIntervalOverrideMs : frameIntervalMs;
            if (lastEmittedMs > 0 && (now - lastEmittedMs) < effectiveInterval) {
                return;
            }

            Image.Plane[] planes = image.getPlanes();
            if (planes == null || planes.length == 0) return;

            ByteBuffer buffer = planes[0].getBuffer();
            if (buffer == null) return;

            // Fast delta check: skip full bitmap copy + JPEG encode when screen pixels haven't changed
            long frameHash = computeSampledBufferHash(buffer);
            if (lastEmittedMs > 0 && frameHash == lastFrameHash && (now - lastEmittedMs) < 5500L) {
                CachedFrame prev = latestFrameSnapshot.get();
                if (prev != null && prev.base64Jpeg != null && !prev.base64Jpeg.isEmpty()) {
                    latestFrameSnapshot.set(new CachedFrame(prev.base64Jpeg, now));
                }
                return;
            }

            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();
            int imgWidth = image.getWidth();
            int imgHeight = image.getHeight();
            int rowPadding = rowStride - pixelStride * imgWidth;
            int paddedWidth = imgWidth + (pixelStride > 0 ? rowPadding / pixelStride : 0);

            if (reusablePaddedBitmap == null
                    || reusablePaddedBitmap.isRecycled()
                    || reusablePaddedBitmap.getWidth() != paddedWidth
                    || reusablePaddedBitmap.getHeight() != imgHeight) {
                if (reusablePaddedBitmap != null && !reusablePaddedBitmap.isRecycled()) {
                    reusablePaddedBitmap.recycle();
                }
                reusablePaddedBitmap = Bitmap.createBitmap(paddedWidth, imgHeight, Bitmap.Config.ARGB_8888);
            }

            buffer.rewind();
            reusablePaddedBitmap.copyPixelsFromBuffer(buffer);

            Bitmap toEncode = reusablePaddedBitmap;
            if (paddedWidth != imgWidth) {
                if (reusableCroppedBitmap == null
                        || reusableCroppedBitmap.isRecycled()
                        || reusableCroppedBitmap.getWidth() != imgWidth
                        || reusableCroppedBitmap.getHeight() != imgHeight) {
                    if (reusableCroppedBitmap != null && !reusableCroppedBitmap.isRecycled()) {
                        reusableCroppedBitmap.recycle();
                    }
                    reusableCroppedBitmap = Bitmap.createBitmap(imgWidth, imgHeight, Bitmap.Config.ARGB_8888);
                }
                android.graphics.Canvas canvas = new android.graphics.Canvas(reusableCroppedBitmap);
                canvas.drawBitmap(reusablePaddedBitmap, 0f, 0f, null);
                toEncode = reusableCroppedBitmap;
            }

            reusableJpegOut.reset();
            toEncode.compress(Bitmap.CompressFormat.JPEG, 64, reusableJpegOut);
            String b64 = Base64.encodeToString(reusableJpegOut.toByteArray(), Base64.NO_WRAP);

            latestFrameSnapshot.set(new CachedFrame(b64, now));
            lastEmittedMs = now;
            lastFrameHash = frameHash;

            FrameListener listener = frameListener;
            if (listener != null) {
                listener.onScreenFrame(b64, fullScreenWidth, fullScreenHeight, now);
            }
        } catch (Throwable ignored) {
            // Never crash foreground service on transient surface resize frames
        } finally {
            if (image != null) {
                try {
                    image.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void releaseProjectionResources() {
        try {
            if (imageReader != null) {
                imageReader.setOnImageAvailableListener(null, null);
                imageReader.close();
            }
        } catch (Exception ignored) {
        }
        imageReader = null;

        try {
            if (virtualDisplay != null) {
                virtualDisplay.release();
            }
        } catch (Exception ignored) {
        }
        virtualDisplay = null;

        try {
            if (mediaProjection != null) {
                mediaProjection.unregisterCallback(projectionCallback);
                mediaProjection.stop();
            }
        } catch (Exception ignored) {
        }
        mediaProjection = null;

        try {
            if (reusableCroppedBitmap != null && !reusableCroppedBitmap.isRecycled()) {
                reusableCroppedBitmap.recycle();
            }
        } catch (Exception ignored) {
        }
        reusableCroppedBitmap = null;

        try {
            if (reusablePaddedBitmap != null && !reusablePaddedBitmap.isRecycled()) {
                reusablePaddedBitmap.recycle();
            }
        } catch (Exception ignored) {
        }
        reusablePaddedBitmap = null;
        lastFrameHash = 0L;

        try {
            if (captureThread != null) {
                captureThread.quitSafely();
            }
        } catch (Exception ignored) {
        }
        captureThread = null;
        captureHandler = null;
    }

    private void stopScreenCapture(String reason) {
        boolean wasRunning = running;
        running = false;
        latestFrameSnapshot.set(null);
        releaseProjectionResources();
        if (wasRunning) {
            notifyState(false, reason);
        }
        try {
            stopForeground(true);
        } catch (Exception ignored) {
        }
        stopSelf();
    }

    private void notifyState(boolean active, String reason) {
        JarvisAccessibilityService a11y = JarvisAccessibilityService.getInstance();
        boolean anyVisionStreamActive = active || (a11y != null && a11y.isAccessibilityStreamActive());
        ScreenVisionGate.setScreenVisionStreamActive(anyVisionStreamActive);
        FrameListener listener = frameListener;
        if (listener != null) {
            try {
                listener.onScreenShareStateChanged(active, reason);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void onTimeout(int startId) {
        stopScreenCapture("FGS timeout");
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        stopScreenCapture("FGS timeout");
    }

    @Override
    public void onDestroy() {
        boolean wasRunning = running;
        running = false;
        latestFrameSnapshot.set(null);
        releaseProjectionResources();
        if (wasRunning) {
            notifyState(false, "Screen sharing stopped");
        }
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
                "JARVIS Live Screen Vision",
                NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Streams your screen privately to JARVIS so it can see before acting");
            channel.setShowBadge(false);
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification() {
        Intent openAppIntent = new Intent(this, MainActivity.class);
        openAppIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);

        final int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pendingOpen = PendingIntent.getActivity(this, 10, openAppIntent, pendingFlags);

        Intent stopIntent = new Intent(this, JarvisScreenShareService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent pendingStop = PendingIntent.getService(this, 11, stopIntent, pendingFlags);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("J.A.R.V.I.S. Screen Vision Active")
            .setContentText("Watching screen to assist with accurate taps & actions")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(pendingOpen)
            .addAction(android.R.drawable.ic_media_pause, "Stop Sharing", pendingStop);
        return com.jarvis.assistant.ui.JarvisNotificationBranding.apply(this, builder).build();
    }
}
