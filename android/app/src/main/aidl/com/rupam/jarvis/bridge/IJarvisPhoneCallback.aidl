package com.rupam.jarvis.bridge;

interface IJarvisPhoneCallback {
    void onIncomingCall(String callId, String phoneNumber, String contactName, int simSlot);
    void onCallStateChanged(String callId, String state, String phoneNumber, String contactName);
    void onUserManualTakeover(String callId);
    void onAiHandoverRequested(String callId, String phoneNumber, String contactName);
    void onRecordingSaved(String recordingJson);
    boolean isAiReadyForCall();
}
