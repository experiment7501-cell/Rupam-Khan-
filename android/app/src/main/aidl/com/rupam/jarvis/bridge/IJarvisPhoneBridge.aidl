package com.rupam.jarvis.bridge;

import com.rupam.jarvis.bridge.IJarvisBridgeCallback;

interface IJarvisPhoneBridge {
    boolean registerClient(String clientPackage, String pairingToken, IJarvisBridgeCallback callback);
    boolean unregisterClient(String clientPackage);
    String placeCall(String phoneNumber, int simSlot);
    boolean answerCall(String callId, boolean enableSpeaker);
    boolean rejectCall(String callId);
    boolean disconnectCall(String callId);
    boolean setSpeakerphone(boolean enabled);
    boolean setMuted(boolean muted);
    boolean startRecording(String callId);
    boolean stopRecording(String callId);
    String getActiveCallStateJson();
    String getRecordingsJson();
}
