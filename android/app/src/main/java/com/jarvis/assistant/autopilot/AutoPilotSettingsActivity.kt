package com.jarvis.assistant.autopilot

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

class AutoPilotSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = UserConfigRepository.getInstance(applicationContext)
        val voiceOverride = VoiceOverrideController.getInstance(applicationContext)
        setContent {
            val jarvisWarmScheme = darkColorScheme(
                primary = Color(0xFFDC593B),
                secondary = Color(0xFF337B7B),
                background = Color(0xFF191512),
                surface = Color(0xFF241E1A),
                onPrimary = Color(0xFFFFFDF9),
                onBackground = Color(0xFFF4EEE6),
                onSurface = Color(0xFFF4EEE6)
            )
            MaterialTheme(colorScheme = jarvisWarmScheme) {
                AutoPilotSettingsScreen(
                    repository = repo,
                    voiceOverrideController = voiceOverride,
                    onClose = { finish() }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutoPilotSettingsScreen(
    repository: UserConfigRepository,
    voiceOverrideController: VoiceOverrideController,
    onClose: () -> Unit
) {
    val config by repository.configFlow.collectAsState()
    val context = LocalContext.current

    var nameInput by remember { mutableStateOf(config.userName) }
    var honorificInput by remember { mutableStateOf(config.userHonorific) }
    var assistantInput by remember { mutableStateOf(config.assistantName) }
    var selfAliasInput by remember { mutableStateOf("") }

    val honorificPresets = listOf("Sir", "Ma'am", "Bhai", "Boss", "None")
    val supportedApps = listOf(
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "com.instagram.android" to "Instagram",
        "com.instagram.lite" to "Instagram Lite",
        "com.facebook.katana" to "Facebook",
        "com.facebook.orca" to "Messenger",
        "com.facebook.mlite" to "Messenger Lite",
        "com.facebook.lite" to "Facebook Lite",
        "org.telegram.messenger" to "Telegram",
        "org.thunderdog.challegram" to "Telegram X",
        "org.telegram.plus" to "Plus Messenger",
        "org.telegram.messenger.web" to "Telegram Web",
        "com.google.android.apps.messaging" to "Google Messages",
        "com.samsung.android.messaging" to "Samsung Messages",
        "org.thoughtcrime.securesms" to "Signal",
        "com.snapchat.android" to "Snapchat",
        "com.linkedin.android" to "LinkedIn"
    )

    Scaffold(
        containerColor = Color(0xFF191512)
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "JARVIS",
                        color = Color(0xFF63BEB9),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Autonomous Communication",
                        color = Color(0xFFF4EEE6),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Button(
                    onClick = onClose,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF352D26))
                ) {
                    Text("Done", color = Color(0xFFF4EEE6))
                }
            }

            if (config.voiceOverrideActive) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF064E3B), RoundedCornerShape(10.dp))
                        .border(1.dp, Color(0xFF10B981), RoundedCornerShape(10.dp))
                        .padding(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "VOICE OVERRIDE ACTIVE (FULL AUTONOMOUS)",
                                color = Color(0xFF34D399),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = config.voiceOverrideReason.ifEmpty {
                                    "Activated by direct voice command — handling all messages and calls autonomously."
                                },
                                color = Color(0xFFD1FAE5),
                                fontSize = 12.sp
                            )
                        }
                        Button(
                            onClick = { voiceOverrideController.deactivateOverride("Manual reset from Settings") },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF047857))
                        ) {
                            Text("Stop Override", color = Color.White, fontSize = 12.sp)
                        }
                    }
                }
            }

            // Section 1: User Identity & Greeting Personalization
            Surface(
                color = Color(0xFF241E1A),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "IDENTITY & GREETING",
                        color = Color(0xFF63BEB9),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = {
                            nameInput = it
                            if (it.trim().isNotEmpty()) {
                                repository.updateIdentity(it.trim(), honorificInput, assistantInput.trim())
                            }
                        },
                        label = { Text("Your Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "Preferred Honorific",
                        color = Color(0xFFA89C8E),
                        fontSize = 12.sp
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        honorificPresets.forEach { preset ->
                            val selected = honorificInput.equals(preset, ignoreCase = true) ||
                                (preset == "None" && honorificInput.isEmpty())
                            Box(
                                modifier = Modifier
                                    .background(
                                        if (selected) Color(0xFF337B7B) else Color(0xFF352D26),
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable {
                                        val nextHon = if (preset == "None") "" else preset
                                        honorificInput = nextHon
                                        repository.updateIdentity(nameInput, nextHon, assistantInput)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(preset, color = Color(0xFFF4EEE6), fontSize = 12.sp)
                            }
                        }
                    }
                    OutlinedTextField(
                        value = assistantInput,
                        onValueChange = {
                            assistantInput = it
                            if (it.trim().isNotEmpty()) {
                                repository.updateIdentity(nameInput.trim(), honorificInput, it.trim())
                            }
                        },
                        label = { Text("Assistant Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "My Chat Handles & Self Aliases (Echo Guard)",
                            color = Color(0xFF63BEB9),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Auto-detects system display names plus handles you add (e.g. MR.RUPAM) so JARVIS never replies to itself.",
                            color = Color(0xFFA89C8E),
                            fontSize = 11.sp
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = selfAliasInput,
                                onValueChange = { selfAliasInput = it },
                                label = { Text("e.g. MR.RUPAM, @rupam_k") },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("self_alias_input")
                            )
                            Button(
                                onClick = {
                                    val entries = selfAliasInput
                                        .split(",")
                                        .map { it.trim() }
                                        .filter { it.length >= 2 }
                                    if (entries.isNotEmpty()) {
                                        val next = LinkedHashSet(config.selfAliases)
                                        entries.forEach { entry ->
                                            if (next.none { it.equals(entry, ignoreCase = true) }) {
                                                next.add(entry)
                                            }
                                        }
                                        repository.updateSelfAliases(next)
                                        selfAliasInput = ""
                                    }
                                },
                                enabled = selfAliasInput.trim().length >= 2,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF337B7B)),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("add_self_alias_button")
                            ) {
                                Text("Add", color = Color(0xFFFFFDF9), fontSize = 12.sp)
                            }
                        }
                        if (config.selfAliases.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                config.selfAliases.forEach { alias ->
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .background(Color(0xFF352D26), RoundedCornerShape(12.dp))
                                            .clickable {
                                                val next = config.selfAliases.filterNot { it == alias }
                                                repository.updateSelfAliases(next)
                                            }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "$alias  ×",
                                            color = Color(0xFFF4EEE6),
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF171310), RoundedCornerShape(12.dp))
                            .padding(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Opening Greeting Preview",
                                color = Color(0xFF63BEB9),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "\"${config.buildOpeningCallGreeting("hi-IN")}\"",
                                color = Color(0xFFF4EEE6),
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            // Section 2: Autonomous Message & Call Controls
            Surface(
                color = Color(0xFF241E1A),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "MESSAGE & CALL CONTROLS",
                        color = Color(0xFF63BEB9),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Autonomous Messaging", color = Color(0xFFF4EEE6), fontWeight = FontWeight.SemiBold)
                            Text(
                                "Monitor notifications and reply with context",
                                color = Color(0xFFA89C8E),
                                fontSize = 12.sp
                            )
                        }
                        Switch(
                            checked = config.autoPilotEnabled,
                            onCheckedChange = {
                                repository.updateAutoPilotControls(autoPilotEnabled = it)
                            }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isFull = config.messagingMode == MessagingAutoPilotMode.FULL_AUTONOMOUS
                        Button(
                            onClick = {
                                repository.updateAutoPilotControls(
                                    messagingMode = MessagingAutoPilotMode.FULL_AUTONOMOUS
                                )
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isFull) Color(0xFF337B7B) else Color(0xFF352D26)
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Full Auto-Reply", fontSize = 12.sp, color = Color(0xFFF4EEE6))
                        }
                        Button(
                            onClick = {
                                repository.updateAutoPilotControls(
                                    messagingMode = MessagingAutoPilotMode.ASK_BEFORE_REPLYING
                                )
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (!isFull) Color(0xFF337B7B) else Color(0xFF352D26)
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Ask Before Reply", fontSize = 12.sp, color = Color(0xFFF4EEE6))
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Autonomous Incoming Calls", color = Color(0xFFF4EEE6), fontWeight = FontWeight.SemiBold)
                            Text(
                                "Answer unanswered calls via JARVIS Phone Bridge & record full audio",
                                color = Color(0xFFA89C8E),
                                fontSize = 12.sp
                            )
                        }
                        Switch(
                            checked = config.callAssistantEnabled,
                            onCheckedChange = {
                                repository.updateAutoPilotControls(callAssistantEnabled = it)
                            }
                        )
                    }

                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Auto-Answer Ring Delay", color = Color(0xFFF4EEE6), fontSize = 13.sp)
                            Text(
                                "${config.pickupDelaySeconds}s",
                                color = Color(0xFF63BEB9),
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Slider(
                            value = config.pickupDelaySeconds.coerceIn(3, 15).toFloat(),
                            onValueChange = {
                                repository.updateAutoPilotControls(pickupDelaySeconds = it.roundToInt())
                            },
                            valueRange = 3f..15f,
                            steps = 11
                        )
                    }
                }
            }

            // Section 3: Monitored Messaging Apps
            Surface(
                color = Color(0xFF241E1A),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "MONITORED MESSAGING APPS",
                        color = Color(0xFF63BEB9),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    supportedApps.forEach { (pkg, label) ->
                        val checked = config.whitelistedPackages.contains(pkg)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val next = config.whitelistedPackages.toMutableSet()
                                    if (checked) next.remove(pkg) else next.add(pkg)
                                    repository.updateAutoPilotControls(whitelistedPackages = next)
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    val next = config.whitelistedPackages.toMutableSet()
                                    if (isChecked) next.add(pkg) else next.remove(pkg)
                                    repository.updateAutoPilotControls(whitelistedPackages = next)
                                }
                            )
                            Text(label, color = Color(0xFFF4EEE6), fontSize = 13.sp)
                        }
                    }
                }
            }

            // Section 4: JARVIS Phone Companion Bridge & Device Permissions
            Surface(
                color = Color(0xFF241E1A),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val oemInfo = remember { OemCompatibilityWizard.inspectDeviceCompatibility(context) }
                    Text(
                        text = "JARVIS PHONE BRIDGE & PERMISSIONS (${oemInfo.manufacturer.uppercase()})",
                        color = Color(0xFF63BEB9),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = oemInfo.guidanceSummary,
                        color = Color(0xFFA89C8E),
                        fontSize = 12.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                com.jarvis.assistant.bridge.JarvisPhoneBridgeClient.getInstance(context).reconnectBridge()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (oemInfo.jarvisPhoneConnected) Color(0xFF337B7B) else Color(0xFFDC593B)
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                if (oemInfo.jarvisPhoneConnected) "Bridge: Connected" else "Reconnect Bridge",
                                fontSize = 12.sp,
                                color = Color(0xFFFFFDF9)
                            )
                        }
                        Button(
                            onClick = {
                                com.jarvis.assistant.bridge.JarvisPhoneBridgeClient.getInstance(context).openCompanionApp()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF352D26)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                "Open JARVIS Phone",
                                fontSize = 12.sp,
                                color = Color(0xFFF4EEE6)
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { OemCompatibilityWizard.openVendorAutoStartSettings(context) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF352D26)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Background Auto-Start", fontSize = 12.sp, color = Color(0xFFF4EEE6))
                        }
                        Button(
                            onClick = { OemCompatibilityWizard.openNotificationListenerSettings(context) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF352D26)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Notification Access", fontSize = 12.sp, color = Color(0xFFF4EEE6))
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
