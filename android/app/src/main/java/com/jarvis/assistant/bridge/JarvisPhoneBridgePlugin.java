package com.jarvis.assistant.bridge;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import androidx.core.content.FileProvider;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.jarvis.assistant.autopilot.CallBriefingPlaybackState;
import com.jarvis.assistant.autopilot.CallRecordingEntity;
import com.jarvis.assistant.autopilot.JarvisAutonomousDatabase;
import com.jarvis.assistant.autopilot.JarvisCallManager;
import com.jarvis.assistant.autopilot.PostCallBriefingManager;
import com.jarvis.assistant.autopilot.UserConfigRepository;
import com.jarvis.assistant.autopilot.UserPersonalizationConfig;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@CapacitorPlugin(name = "JarvisPhoneBridge")
public class JarvisPhoneBridgePlugin extends Plugin {

    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "jarvis-phone-bridge-plugin");
        t.setDaemon(true);
        return t;
    });

    @Override
    public void load() {
        super.load();
        final Context ctx = getContext();
        JarvisPhoneBridgeClient client = JarvisPhoneBridgeClient.getInstance(ctx);
        client.ensureBound();
        client.setBridgeEventListener((eventName, payload) -> {
            try {
                JSObject data = jsonToJSObject(payload);
                notifyListeners(eventName, data, true);
            } catch (Exception ignored) {
            }
        });
    }

    @PluginMethod
    public void getBridgeStatus(PluginCall call) {
        final Context ctx = getContext();
        executor.execute(() -> {
            try {
                JarvisPhoneBridgeClient client = JarvisPhoneBridgeClient.getInstance(ctx);
                JSONObject status = client.getBridgeStatusJson();
                JSObject ret = jsonToJSObject(status);
                ret.put("success", true);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Failed getting bridge status: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void reconnectBridge(PluginCall call) {
        final Context ctx = getContext();
        executor.execute(() -> {
            try {
                JarvisPhoneBridgeClient client = JarvisPhoneBridgeClient.getInstance(ctx);
                boolean connected = client.reconnectBridge();
                JSONObject status = client.getBridgeStatusJson();
                JSObject ret = jsonToJSObject(status);
                ret.put("success", true);
                ret.put("reconnected", connected);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Failed reconnecting bridge: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void openJarvisPhoneApp(PluginCall call) {
        final Context ctx = getContext();
        boolean opened = JarvisPhoneBridgeClient.getInstance(ctx).openJarvisPhoneApp();
        JSObject ret = new JSObject();
        ret.put("success", opened);
        ret.put("message", opened
            ? "Opened JARVIS Phone companion app."
            : "JARVIS Phone app is not installed on this device.");
        call.resolve(ret);
    }

    @PluginMethod
    public void verifyVoiceAndSpeakerphone(PluginCall call) {
        final Context ctx = getContext();
        executor.execute(() -> {
            try {
                JSONObject res = JarvisPhoneBridgeClient.getInstance(ctx).verifyVoiceAndSpeakerphoneTest();
                JSObject ret = jsonToJSObject(res);
                ret.put("success", res.optBoolean("ok", false));
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Voice & speakerphone verification failed: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void updateBridgeSettings(PluginCall call) {
        final Context ctx = getContext();
        final String companionPackage = call.getString("companionPackage", null);
        final String pairingToken = call.getString("pairingToken", null);
        final String callFilterMode = call.getString("callFilterMode", null);
        final JSArray vipArr = call.getArray("vipExcludedNumbers");
        final Boolean callAssistantEnabled = call.hasOption("callAssistantEnabled")
            ? call.getBoolean("callAssistantEnabled")
            : null;
        final Integer pickupDelaySeconds = call.hasOption("pickupDelaySeconds")
            ? call.getInt("pickupDelaySeconds")
            : null;

        executor.execute(() -> {
            try {
                UserConfigRepository repo = UserConfigRepository.getInstance(ctx);
                List<String> vipList = null;
                if (vipArr != null) {
                    vipList = new ArrayList<>();
                    for (int i = 0; i < vipArr.length(); i++) {
                        String item = vipArr.optString(i, "").trim();
                        if (!item.isEmpty()) {
                            vipList.add(item);
                        }
                    }
                }

                if (callAssistantEnabled != null || pickupDelaySeconds != null) {
                    repo.updateAutoPilotControls(
                        null,
                        null,
                        callAssistantEnabled,
                        pickupDelaySeconds,
                        null
                    );
                }

                if (callFilterMode != null || vipList != null || companionPackage != null || pairingToken != null) {
                    repo.updateCallBridgeSettings(
                        callFilterMode,
                        vipList,
                        companionPackage,
                        pairingToken
                    );
                }

                JarvisPhoneBridgeClient client = JarvisPhoneBridgeClient.getInstance(ctx);
                if (companionPackage != null || pairingToken != null) {
                    client.reconnectBridge();
                } else {
                    client.ensureBound();
                }

                UserPersonalizationConfig updatedCfg = repo.getCurrentConfig();
                JSONObject status = client.getBridgeStatusJson();
                JSObject ret = jsonToJSObject(status);
                ret.put("success", true);
                ret.put("config", jsonToJSObject(updatedCfg.toJsonObject()));
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Failed updating bridge settings: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void placeCall(PluginCall call) {
        final Context ctx = getContext();
        final String phoneNumber = call.getString("phoneNumber", "").trim();
        final int simSlot = call.getInt("simSlot", -1);
        executor.execute(() -> {
            boolean ok = JarvisCallManager.getInstance(ctx).placeCallViaBridgeOrFallback(phoneNumber, simSlot);
            JSObject ret = new JSObject();
            ret.put("success", ok);
            ret.put("phoneNumber", phoneNumber);
            ret.put("simSlot", simSlot);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void answerCall(PluginCall call) {
        final Context ctx = getContext();
        final String callId = call.getString("callId", "");
        final boolean enableSpeaker = call.getBoolean("enableSpeaker", true);
        executor.execute(() -> {
            boolean ok = JarvisPhoneBridgeClient.getInstance(ctx).answerCall(callId, enableSpeaker);
            JSObject ret = new JSObject();
            ret.put("success", ok);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void rejectCall(PluginCall call) {
        final Context ctx = getContext();
        final String callId = call.getString("callId", "");
        executor.execute(() -> {
            boolean ok = JarvisPhoneBridgeClient.getInstance(ctx).rejectCall(callId);
            JSObject ret = new JSObject();
            ret.put("success", ok);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void disconnectCall(PluginCall call) {
        final Context ctx = getContext();
        final String callId = call.getString("callId", "");
        executor.execute(() -> {
            boolean ok = JarvisPhoneBridgeClient.getInstance(ctx).disconnectCall(callId);
            JSObject ret = new JSObject();
            ret.put("success", ok);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void setSpeakerphone(PluginCall call) {
        final Context ctx = getContext();
        final boolean enabled = call.getBoolean("enabled", true);
        executor.execute(() -> {
            boolean ok = JarvisPhoneBridgeClient.getInstance(ctx).setSpeakerphone(enabled);
            JSObject ret = new JSObject();
            ret.put("success", ok);
            ret.put("enabled", enabled);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void setMuted(PluginCall call) {
        final Context ctx = getContext();
        final boolean muted = call.getBoolean("muted", false);
        executor.execute(() -> {
            boolean ok = JarvisPhoneBridgeClient.getInstance(ctx).setMuted(muted);
            JSObject ret = new JSObject();
            ret.put("success", ok);
            ret.put("muted", muted);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void startRecording(PluginCall call) {
        final Context ctx = getContext();
        final String callId = call.getString("callId", "");
        executor.execute(() -> {
            boolean ok = JarvisPhoneBridgeClient.getInstance(ctx).startRecording(callId);
            JSObject ret = new JSObject();
            ret.put("success", ok);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void stopRecording(PluginCall call) {
        final Context ctx = getContext();
        final String callId = call.getString("callId", "");
        executor.execute(() -> {
            boolean ok = JarvisPhoneBridgeClient.getInstance(ctx).stopRecording(callId);
            JSObject ret = new JSObject();
            ret.put("success", ok);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void getActiveCallState(PluginCall call) {
        final Context ctx = getContext();
        executor.execute(() -> {
            try {
                String rawJson = JarvisPhoneBridgeClient.getInstance(ctx).getActiveCallStateJson();
                JSONObject obj = new JSONObject(rawJson);
                JSObject ret = jsonToJSObject(obj);
                ret.put("success", true);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Failed getting active call state: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void getRecordings(PluginCall call) {
        final Context ctx = getContext();
        executor.execute(() -> {
            try {
                // 1. Pull primary recordings from JARVIS Phone via AIDL bridge (syncs into JarvisAutonomousDatabase)
                JarvisPhoneBridgeClient.getInstance(ctx).getRecordingsJson();

                // 2. Refresh unified vault state from PostCallBriefingManager
                CallBriefingPlaybackState state = PostCallBriefingManager.getInstance(ctx).refreshUnbriefedQueue();
                JSObject ret = jsonToJSObject(state.toJsonObject());
                ret.put("success", true);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Failed loading call recordings vault: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void controlVaultPlayback(PluginCall call) {
        final Context ctx = getContext();
        final String action = call.getString("action", "play").trim();
        final Long recordingId = call.hasOption("recordingId")
            ? Long.valueOf(call.getInt("recordingId", 0).longValue())
            : null;
        final Integer seekSec = call.hasOption("seekSec") ? call.getInt("seekSec") : null;
        final Float speed = call.hasOption("speed") ? call.getFloat("speed") : null;
        final Boolean useSpeaker = call.hasOption("useSpeaker") ? call.getBoolean("useSpeaker") : null;

        executor.execute(() -> {
            try {
                CallBriefingPlaybackState state = PostCallBriefingManager.getInstance(ctx)
                    .handlePlaybackAction(action, recordingId, seekSec, speed, useSpeaker);
                JSObject ret = jsonToJSObject(state.toJsonObject());
                ret.put("success", true);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Audio vault playback error: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void getRecordingAudioBase64(PluginCall call) {
        final Context ctx = getContext();
        final long recordingId = call.hasOption("recordingId")
            ? call.getInt("recordingId", 0).longValue()
            : 0L;
        final String contentUriParam = call.getString("contentUri", "").trim();
        final String filePathParam = call.getString("filePath", "").trim();

        executor.execute(() -> {
            try {
                String contentUri = contentUriParam;
                String filePath = filePathParam;
                int durationSeconds = 0;

                if (recordingId > 0L) {
                    CallRecordingEntity entity = JarvisAutonomousDatabase.getInstance(ctx).getRecordingById(recordingId);
                    if (entity != null) {
                        if (contentUri.isEmpty()) contentUri = entity.getContentUri().trim();
                        if (filePath.isEmpty()) filePath = entity.getFilePath().trim();
                        durationSeconds = entity.getDurationSeconds();
                    }
                }

                if (!contentUri.isEmpty()) {
                    JSONObject fromUri = JarvisPhoneBridgeClient.getInstance(ctx).readRecordingBase64FromContentUri(contentUri);
                    if (fromUri.optBoolean("ok", false)) {
                        JSObject ret = new JSObject();
                        ret.put("success", true);
                        ret.put("audioBase64", fromUri.optString("audioBase64", ""));
                        ret.put("mimeType", fromUri.optString("mimeType", "audio/mp4"));
                        ret.put("durationSeconds", durationSeconds);
                        call.resolve(ret);
                        return;
                    }
                }

                if (!filePath.isEmpty()) {
                    File file = new File(filePath);
                    if (file.exists() && file.isFile() && file.length() > 0 && file.length() <= 24L * 1024L * 1024L) {
                        byte[] bytes = new byte[(int) file.length()];
                        try (FileInputStream fis = new FileInputStream(file)) {
                            int total = 0;
                            while (total < bytes.length) {
                                int r = fis.read(bytes, total, bytes.length - total);
                                if (r < 0) break;
                                total += r;
                            }
                        }
                        String b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP);
                        JSObject ret = new JSObject();
                        ret.put("success", true);
                        ret.put("audioBase64", b64);
                        ret.put("mimeType", "audio/wav");
                        ret.put("fileName", file.getName());
                        ret.put("durationSeconds", durationSeconds);
                        call.resolve(ret);
                        return;
                    }
                }

                call.reject("Recording audio file or contentUri not found.");
            } catch (Exception e) {
                call.reject("Failed loading recording audio data: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void shareRecording(PluginCall call) {
        final Context ctx = getActivity() != null ? getActivity() : getContext();
        final long recordingId = call.hasOption("recordingId")
            ? call.getInt("recordingId", 0).longValue()
            : 0L;

        executor.execute(() -> {
            try {
                CallRecordingEntity entity = recordingId > 0L
                    ? JarvisAutonomousDatabase.getInstance(ctx).getRecordingById(recordingId)
                    : null;
                if (entity == null) {
                    call.reject("Recording not found.");
                    return;
                }

                Uri shareUri = null;
                if (!entity.getContentUri().trim().isEmpty()) {
                    shareUri = Uri.parse(entity.getContentUri().trim());
                } else if (!entity.getFilePath().trim().isEmpty()) {
                    File file = new File(entity.getFilePath().trim());
                    if (file.exists()) {
                        shareUri = FileProvider.getUriForFile(
                            ctx,
                            ctx.getPackageName() + ".fileprovider",
                            file
                        );
                    }
                }

                if (shareUri == null) {
                    call.reject("No shareable URI available for this recording.");
                    return;
                }

                Intent shareIntent = new Intent(Intent.ACTION_SEND);
                shareIntent.setType("audio/*");
                shareIntent.putExtra(Intent.EXTRA_STREAM, shareUri);
                shareIntent.putExtra(
                    Intent.EXTRA_SUBJECT,
                    "Call Recording - " + entity.getCallerName() + " (" + entity.getPhoneNumber() + ")"
                );
                shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);

                Intent chooser = Intent.createChooser(shareIntent, "Share Call Recording");
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(chooser);

                JSObject ret = new JSObject();
                ret.put("success", true);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Failed sharing recording: " + e.getMessage());
            }
        });
    }

    private static JSObject jsonToJSObject(JSONObject json) {
        JSObject obj = new JSObject();
        if (json == null) return obj;
        Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object val = json.opt(key);
            if (val instanceof JSONObject) {
                obj.put(key, jsonToJSObject((JSONObject) val));
            } else if (val instanceof JSONArray) {
                obj.put(key, jsonArrayToJSArray((JSONArray) val));
            } else if (val != null && val != JSONObject.NULL) {
                obj.put(key, val);
            }
        }
        return obj;
    }

    private static JSArray jsonArrayToJSArray(JSONArray arr) {
        JSArray out = new JSArray();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            Object val = arr.opt(i);
            if (val instanceof JSONObject) {
                out.put(jsonToJSObject((JSONObject) val));
            } else if (val instanceof JSONArray) {
                out.put(jsonArrayToJSArray((JSONArray) val));
            } else if (val != null && val != JSONObject.NULL) {
                out.put(val);
            }
        }
        return out;
    }
}
