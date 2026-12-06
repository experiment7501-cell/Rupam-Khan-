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
            val darkHudScheme = darkColorScheme(
                primary = Color(0xFF38BDF8),
                secondary = Color(0xFF2DD4BF),
                background = Color(0xFF0A0F1A),
                surface = Color(0xFF111827),
                onPrimary = Color(0xFF030712),
                onBackground = Color(0xFFF3F4F6),
                onSurface = Color(0xFFE5E7EB)
            )
            MaterialTheme(colorScheme = darkHudScheme) {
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

    val honorificPresets = listOf("Sir", "Ma'am", "Bhai", "Boss", "None")
    val supportedApps = listOf(
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "org.telegram.messenger" to "Telegram",
        "com.instagram.android" to "Instagram",
        "com.facebook.katana" to "Facebook",
        "com.google.android.apps.messaging" to "Google Messages",
        "com.samsung.android.messaging" to "Samsung Messages"
    )

    Scaffold(
        containerColor = Color(0xFF0A0F1A)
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
                        text = "JARVIS AUTONOMOUS ENGINE",
                        color = Color(0xFF38BDF8),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Auto-Pilot & Call Handler",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Button(
                    onClick = onClose,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B))
                ) {
                    Text("Done", color = Color.White)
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

            // Section 1: User Identity & Dynamic Greeting Personalization
            Surface(
                color = Color(0xFF111827),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "1. USER IDENTITY & DYNAMIC TEMPLATES",
                        color = Color(0xFF38BDF8),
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
                        label = { Text("Your Name ({{USER_NAME}})") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "Honorific ({{HONORIFIC}})",
                        color = Color(0xFF9CA3AF),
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
                                        if (selected) Color(0xFF0284C7) else Color(0xFF1F2937),
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable {
                                        val nextHon = if (preset == "None") "" else preset
                                        honorificInput = nextHon
                                        repository.updateIdentity(nameInput, nextHon, assistantInput)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(preset, color = Color.White, fontSize = 12.sp)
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
                        label = { Text("Assistant Name ({{ASSISTANT_NAME}})") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF0F172A), RoundedCornerShape(8.dp))
                            .padding(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Live Greeting Preview (Hindi/Hinglish Opening):",
                                color = Color(0xFF38BDF8),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "\"${config.buildOpeningCallGreeting("hi-IN")}\"",
                                color = Color(0xFFE2E8F0),
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            // Section 2: Auto-Pilot & Call Handler Controls
            Surface(
                color = Color(0xFF111827),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "2. AUTONOMOUS MESSAGE & CALL CONTROLS",
                        color = Color(0xFF38BDF8),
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
                            Text("Message Auto-Pilot Mode", color = Color.White, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Monitor notifications, scroll chat history & reply",
                                color = Color(0xFF9CA3AF),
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
                                containerColor = if (isFull) Color(0xFF0284C7) else Color(0xFF1F2937)
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Full Auto-Reply", fontSize = 12.sp, color = Color.White)
                        }
                        Button(
                            onClick = {
                                repository.updateAutoPilotControls(
                                    messagingMode = MessagingAutoPilotMode.ASK_BEFORE_REPLYING
                                )
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (!isFull) Color(0xFF0284C7) else Color(0xFF1F2937)
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Ask Before Reply", fontSize = 12.sp, color = Color.White)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Autonomous Call Assistant", color = Color.White, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Pre-answer silent recorder + live multilingual AI conversation",
                                color = Color(0xFF9CA3AF),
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
                            Text("Auto-Answer Ring Delay", color = Color.White, fontSize = 13.sp)
                            Text(
                                "${config.pickupDelaySeconds}s (calibrated for ~30s carrier ring)",
                                color = Color(0xFF38BDF8),
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Slider(
                            value = config.pickupDelaySeconds.toFloat(),
                            onValueChange = {
                                repository.updateAutoPilotControls(pickupDelaySeconds = it.roundToInt())
                            },
                            valueRange = 5f..25f,
                            steps = 19
                        )
                    }
                }
            }

            // Section 3: App Whitelist Checklist
            Surface(
                color = Color(0xFF111827),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "3. MESSAGE AUTO-PILOT APP WHITELIST",
                        color = Color(0xFF38BDF8),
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
                            Column {
                                Text(label, color = Color.White, fontSize = 13.sp)
                                Text(pkg, color = Color(0xFF6B7280), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                }
            }

            // Section 4: OEM Deep-Link Setup Wizard Shortcut
            Surface(
                color = Color(0xFF111827),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val oemInfo = remember { OemCompatibilityWizard.inspectDeviceCompatibility(context) }
                    Text(
                        text = "4. OEM BACKGROUND & PERMISSION PROTECTION (${oemInfo.manufacturer.uppercase()})",
                        color = Color(0xFF38BDF8),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = oemInfo.guidanceSummary,
                        color = Color(0xFF9CA3AF),
                        fontSize = 12.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { OemCompatibilityWizard.openVendorAutoStartSettings(context) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("OEM Auto-Start", fontSize = 12.sp, color = Color.White)
                        }
                        Button(
                            onClick = { OemCompatibilityWizard.openNotificationListenerSettings(context) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Notification Access", fontSize = 12.sp, color = Color.White)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
