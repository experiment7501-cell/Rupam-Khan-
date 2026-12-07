package com.rupam.jarvis.bridge;

interface IJarvisBridgeCallback {
    boolean isAiReadyForCall(String callId, String phoneNumber);
    void onIncomingCall(String callId, String phoneNumber, String callerName);
    void onCallStateChanged(String callId, String state, String phoneNumber, boolean isAiHandled);
    void onAiHandoverRequested(String callId, String phoneNumber, String callerName);
    void onUserManualTakeover(String callId);
    void onRecordingCompleted(String callId, String filePath, long durationMs);
}
