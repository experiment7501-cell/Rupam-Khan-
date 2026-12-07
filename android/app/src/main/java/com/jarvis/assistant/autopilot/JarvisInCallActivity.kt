package com.jarvis.assistant.autopilot

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.TelecomManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Lockscreen-ready Native In-Call & Hybrid Dialer Activity for JARVIS.
 *
 * Dual Purpose:
 * 1. Satisfies Android RoleManager.ROLE_DIALER requirements (ACTION_DIAL / tel: handler)
 *    so users can grant JARVIS the Default Phone App role for 100% OS-level call pickup,
 *    instant Call.STATE_ACTIVE detection, hardware speakerphone routing, and clean disconnect.
 * 2. Renders a fast, high-contrast live call console over the lockscreen when an incoming or
 *    outgoing call is managed by JarvisInCallService, with direct Answer, Decline, End Call,
 *    Speakerphone, Mute, DTMF Keypad, "Let JARVIS Handle", and "Take Over Call" controls.
 */
class JarvisInCallActivity : ComponentActivity() {

    private val initialDialNumberState = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableLockscreenDisplay()
        extractDialIntentIfPresent(intent)

        val callManager = JarvisCallManager.getInstance(applicationContext)

        setContent {
            val jarvisWarmDark = darkColorScheme(
                primary = Color(0xFFDC593B),
                secondary = Color(0xFF337B7B),
                background = Color(0xFF191512),
                surface = Color(0xFF241E1A),
                onPrimary = Color(0xFFFFFDF9),
                onBackground = Color(0xFFF4EEE6),
                onSurface = Color(0xFFF4EEE6)
            )
            MaterialTheme(colorScheme = jarvisWarmDark) {
                JarvisInCallRoot(
                    callManager = callManager,
                    initialDialNumber = initialDialNumberState.value,
                    onPlaceManualCall = { number -> placeManualCall(number) },
                    onFinishScreen = { finish() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractDialIntentIfPresent(intent)
    }

    private fun extractDialIntentIfPresent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action ?: ""
        if (action == Intent.ACTION_DIAL || action == Intent.ACTION_VIEW) {
            val uri = intent.data
            if (uri != null && "tel".equals(uri.scheme, ignoreCase = true)) {
                val raw = Uri.decode(uri.schemeSpecificPart ?: "").trim()
                if (raw.isNotEmpty()) {
                    initialDialNumberState.value = raw
                }
            }
        }
    }

    private fun enableLockscreenDisplay() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
                val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                km?.requestDismissKeyguard(this, null)
            } else {
                @Suppress("DEPRECATION")
                window.addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                )
            }
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun placeManualCall(rawNumber: String) {
        val cleaned = rawNumber.trim()
        if (cleaned.isEmpty()) return
        try {
            val uri = Uri.fromParts("tel", cleaned, null)
            val tm = getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            if (tm != null) {
                tm.placeCall(uri, Bundle())
            } else {
                val callIntent = Intent(Intent.ACTION_CALL, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(callIntent)
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        @JvmStatic
        fun launchForActiveCall(context: Context) {
            try {
                val intent = Intent(context.applicationContext, JarvisInCallActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_NO_USER_ACTION
                    )
                }
                context.applicationContext.startActivity(intent)
            } catch (_: Exception) {
            }
        }
    }
}

@Composable
private fun JarvisInCallRoot(
    callManager: JarvisCallManager,
    initialDialNumber: String,
    onPlaceManualCall: (String) -> Unit,
    onFinishScreen: () -> Unit
) {
    val runtime by callManager.runtimeState.collectAsState()
    val telecomSnap by JarvisInCallService.uiStateFlow.collectAsState()

    val hasTelecomCall = telecomSnap.hasCall
    val isRuntimeActive = runtime.stage != AutonomousCallLifecycleStage.IDLE &&
        runtime.stage != AutonomousCallLifecycleStage.FINALIZED_UNBRIEFED &&
        runtime.stage != AutonomousCallLifecycleStage.DISAMBIGUATING

    // Close automatically once an active call ends (when not opened as manual dialer)
    var sawActiveCall by remember { mutableStateOf(false) }
    LaunchedEffect(hasTelecomCall, isRuntimeActive) {
        if (hasTelecomCall || isRuntimeActive) {
            sawActiveCall = true
        } else if (sawActiveCall && initialDialNumber.isEmpty()) {
            delay(500L)
            onFinishScreen()
        }
    }

    if (!hasTelecomCall && !isRuntimeActive) {
        QuickDialerPadScreen(
            initialNumber = initialDialNumber,
            onCallNumber = onPlaceManualCall,
            onClose = onFinishScreen
        )
        return
    }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    var showKeypad by remember { mutableStateOf(false) }
    val isRingingInbound = telecomSnap.callState == Call.STATE_RINGING ||
        runtime.stage == AutonomousCallLifecycleStage.INCOMING_RINGING ||
        runtime.stage == AutonomousCallLifecycleStage.RINGING_COUNTDOWN

    val callerTitle = runtime.callerName.ifBlank {
        telecomSnap.callerDisplayName.ifBlank {
            runtime.phoneNumber.ifBlank { telecomSnap.phoneNumber.ifBlank { "Caller" } }
        }
    }
    val displayNumber = runtime.phoneNumber.ifBlank { telecomSnap.phoneNumber }

    val startedRef = if (runtime.callStartedAtMs > 0L) runtime.callStartedAtMs else telecomSnap.connectedAtMs
    val elapsedSec = if (startedRef > 0L) ((nowMs - startedRef) / 1000L).coerceAtLeast(0L) else 0L
    val formattedTimer = String.format("%02d:%02d", elapsedSec / 60L, elapsedSec % 60L)

    val statusText = when {
        runtime.stage == AutonomousCallLifecycleStage.TAKEN_OVER_BY_USER -> "You are in control"
        runtime.stage == AutonomousCallLifecycleStage.RINGING_COUNTDOWN ->
            "Auto-answering in ${runtime.countdownRemainingSec}s"
        runtime.stage == AutonomousCallLifecycleStage.AUTO_ANSWERING -> "Answering call..."
        runtime.stage == AutonomousCallLifecycleStage.DIALING ||
            telecomSnap.callState == Call.STATE_DIALING ||
            telecomSnap.callState == Call.STATE_CONNECTING -> "Dialing · JARVIS waiting"
        runtime.stage == AutonomousCallLifecycleStage.RINGING -> "Ringing · Waiting for answer"
        runtime.aiActivityState == "SPEAKING" -> "Speakerphone ON · JARVIS speaking"
        runtime.aiActivityState == "LISTENING" -> "Speakerphone ON · JARVIS listening"
        isRingingInbound -> "Incoming Call"
        else -> "Call Connected"
    }

    val isSpeakerOn = telecomSnap.audioRoute == CallAudioState.ROUTE_SPEAKER
    val isMuted = telecomSnap.isMuted

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF191512))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Top Header: Identity, Timer & Status
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = if (runtime.direction == "OUTBOUND") "Outgoing Call" else "Incoming Call",
                color = Color(0xFF63BEB9),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = callerTitle,
                color = Color(0xFFF4EEE6),
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (displayNumber.isNotBlank() && displayNumber != callerTitle) {
                Text(
                    text = displayNumber,
                    color = Color(0xFFA89C8E),
                    fontSize = 14.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            Text(
                text = "$statusText · $formattedTimer",
                color = Color(0xFFE0D6C8),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "${runtime.telecomCircle} · ${runtime.detectedLanguageLabel}",
                color = Color(0xFF9A8E80),
                fontSize = 12.sp
            )
            if (runtime.voiceDiagnosticMessage.isNotBlank()) {
                Surface(
                    color = Color(0xFF3A1F1A),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .border(1.dp, Color(0xFFDC593B).copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                ) {
                    Text(
                        text = runtime.voiceDiagnosticMessage,
                        color = Color(0xFFF5A087),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        // Middle Area: Live Transcript or DTMF Keypad
        if (showKeypad) {
            DtmfKeypadPanel(
                onDigit = { digit -> JarvisInCallService.playShortDtmfTone(digit) },
                onHide = { showKeypad = false }
            )
        } else {
            Surface(
                color = Color(0xFF241E1A),
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 16.dp)
            ) {
                if (runtime.transcriptTurns.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isRingingInbound) {
                                "JARVIS will answer automatically when the countdown ends, or tap Answer / Let JARVIS Handle below."
                            } else {
                                "Live conversation transcript will appear here as JARVIS and the caller speak."
                            },
                            color = Color(0xFFA89C8E),
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(runtime.transcriptTurns) { turn ->
                            val isJarvis = turn.speaker == "JARVIS"
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isJarvis) Color(0xFF1F3030) else Color(0xFF2E2621))
                                    .padding(12.dp)
                            ) {
                                Text(
                                    text = if (isJarvis) "JARVIS" else callerTitle,
                                    color = if (isJarvis) Color(0xFF63BEB9) else Color(0xFFF07A5B),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = turn.text,
                                    color = Color(0xFFF4EEE6),
                                    fontSize = 14.sp,
                                    lineHeight = 19.sp
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bottom Controls
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (isRingingInbound) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { callManager.letJarvisHandleActiveIncomingCall() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2C6769)),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                    ) {
                        Text("Let JARVIS Handle", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = {
                            JarvisInCallService.rejectActiveRingingCall()
                            callManager.endActiveCall()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF9F2E2E)),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                    ) {
                        Text("Decline", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = {
                            callManager.takeOverActiveCall()
                            JarvisInCallService.acceptActiveRingingCall()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1F7A4D)),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                    ) {
                        Text("Answer Myself", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                // Audio & Keypad Controls Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { JarvisInCallService.setSpeakerphoneRoute(!isSpeakerOn) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isSpeakerOn) Color(0xFF2C6769) else Color(0xFF332B25)
                        ),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text(
                            text = if (isSpeakerOn) "Speaker ON" else "Speaker",
                            color = Color(0xFFF4EEE6),
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                    Button(
                        onClick = { JarvisInCallService.setMicrophoneMuted(!isMuted) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isMuted) Color(0xFF8C4A27) else Color(0xFF332B25)
                        ),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text(
                            text = if (isMuted) "Muted" else "Mute",
                            color = Color(0xFFF4EEE6),
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                    Button(
                        onClick = { showKeypad = !showKeypad },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (showKeypad) Color(0xFF2C6769) else Color(0xFF332B25)
                        ),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text("Keypad", color = Color(0xFFF4EEE6), fontSize = 12.sp, maxLines = 1)
                    }
                }

                // Take Over + End Call Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (!runtime.isTakenOverByUser) {
                        Button(
                            onClick = { callManager.takeOverActiveCall() },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC593B)),
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(54.dp)
                        ) {
                            Text("Take Over Call", color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Button(
                        onClick = { callManager.endActiveCall() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB32D2D)),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                    ) {
                        Text("End Call", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun DtmfKeypadPanel(
    onDigit: (Char) -> Unit,
    onHide: () -> Unit
) {
    val rows = listOf(
        listOf('1', '2', '3'),
        listOf('4', '5', '6'),
        listOf('7', '8', '9'),
        listOf('*', '0', '#')
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                row.forEach { d ->
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF2B241F))
                            .clickable { onDigit(d) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = d.toString(),
                            color = Color(0xFFF4EEE6),
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
        Button(
            onClick = onHide,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF332B25)),
            shape = RoundedCornerShape(14.dp)
        ) {
            Text("Hide Keypad", color = Color(0xFFF4EEE6), fontSize = 12.sp)
        }
    }
}

@Composable
private fun QuickDialerPadScreen(
    initialNumber: String,
    onCallNumber: (String) -> Unit,
    onClose: () -> Unit
) {
    var number by remember(initialNumber) { mutableStateOf(initialNumber) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF191512))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "JARVIS Phone Dialer",
                color = Color(0xFFF4EEE6),
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )
            Button(
                onClick = onClose,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF332B25))
            ) {
                Text("Close", color = Color(0xFFF4EEE6))
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedTextField(
                value = number,
                onValueChange = { number = it },
                label = { Text("Phone Number") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            DtmfKeypadPanel(
                onDigit = { d -> number += d },
                onHide = {
                    if (number.isNotEmpty()) {
                        number = number.dropLast(1)
                    }
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = { if (number.isNotEmpty()) number = number.dropLast(1) },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF332B25)),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(54.dp)
            ) {
                Text("Delete", color = Color(0xFFF4EEE6))
            }
            Button(
                onClick = { onCallNumber(number) },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1F7A4D)),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(54.dp)
            ) {
                Text("Call", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
