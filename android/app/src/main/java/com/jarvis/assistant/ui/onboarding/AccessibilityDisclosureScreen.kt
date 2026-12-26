package com.jarvis.assistant.ui.onboarding

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.diagnostics.FlightDomain
import com.jarvis.assistant.diagnostics.FlightSeverity
import com.jarvis.assistant.diagnostics.JovinFlightRecorder
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.clayInset
import com.jarvis.assistant.ui.theme.claySurface

enum class DisclosureDecision {
    NOT_SHOWN,
    AGREED,
    DECLINED
}

/**
 * Play Store 2026–2027 compliant standalone Prominent Accessibility Disclosure consent store.
 * Guarantees:
 * - Standalone disclosure is ALWAYS shown before launching `ACTION_ACCESSIBILITY_SETTINGS`
 *   whenever Accessibility is OFF.
 * - Explicit `AGREED` persists decision + timestamp.
 * - Explicit `DECLINED` returns cleanly to Jovin without nagging loops, and allows
 *   cleanly re-showing the full disclosure whenever the user taps "Enable Accessibility" again.
 */
object AccessibilityDisclosureConsentStore {
    const val PREFS_NAME = "jovin_accessibility_disclosure_prefs"
    const val KEY_DECISION = "disclosure_decision"
    const val KEY_DECISION_AT_MS = "disclosure_decision_at_ms"

    @JvmStatic
    fun readDecision(context: Context): DisclosureDecision {
        val raw = runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_DECISION, DisclosureDecision.NOT_SHOWN.name)
        }.getOrNull().orEmpty()
        return runCatching { DisclosureDecision.valueOf(raw) }.getOrDefault(DisclosureDecision.NOT_SHOWN)
    }

    @JvmStatic
    fun readDecisionTimestampMs(context: Context): Long = runCatching {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_DECISION_AT_MS, 0L)
    }.getOrDefault(0L)

    @JvmStatic
    fun recordShown() {
        JovinFlightRecorder.record(
            domain = FlightDomain.SYSTEM_HEALTH,
            severity = FlightSeverity.INFO,
            event = "DISCLOSURE_SHOWN",
            message = "Standalone Accessibility prominent disclosure shown"
        )
    }

    @JvmStatic
    fun recordAgreed(context: Context, nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_DECISION, DisclosureDecision.AGREED.name)
                .putLong(KEY_DECISION_AT_MS, nowMs)
                .apply()
        }
        JovinFlightRecorder.record(
            domain = FlightDomain.SYSTEM_HEALTH,
            severity = FlightSeverity.INFO,
            event = "DISCLOSURE_AGREED",
            message = "User agreed to Accessibility prominent disclosure",
            meta = mapOf("ts_ms" to nowMs.toString())
        )
    }

    @JvmStatic
    fun recordDeclined(context: Context, nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_DECISION, DisclosureDecision.DECLINED.name)
                .putLong(KEY_DECISION_AT_MS, nowMs)
                .apply()
        }
        JovinFlightRecorder.record(
            domain = FlightDomain.SYSTEM_HEALTH,
            severity = FlightSeverity.INFO,
            event = "DISCLOSURE_DECLINED",
            message = "User declined Accessibility prominent disclosure",
            meta = mapOf("ts_ms" to nowMs.toString())
        )
    }

    /**
     * Pure testable gate: whenever Accessibility is OFF, ALWAYS present the standalone
     * prominent disclosure BEFORE opening Android Accessibility Settings — even if previously
     * declined (explicit user re-tap cleanly re-triggers disclosure).
     */
    @JvmStatic
    fun shouldShowDisclosureBeforeSettings(accessibilityCurrentlyEnabled: Boolean): Boolean =
        !accessibilityCurrentlyEnabled

    @JvmStatic
    fun openAccessibilitySettingsIntent(): Intent =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * Standalone, elderly-font-scale (200%) & split-screen safe Prominent Accessibility Disclosure.
 * Uses a vertically scrollable content column with a pinned bottom action bar so
 * `Agree & Open Settings` and `Decline / Not Now` are ALWAYS visible and tappable.
 */
@Composable
fun AccessibilityDisclosureScreen(
    onAgreeAndOpenSettings: () -> Unit,
    onDeclineNotNow: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = JarvisTheme.clay
    BackHandler(enabled = true) { onDeclineNotNow() }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .testTag("accessibility_disclosure_screen"),
        color = palette.canvas
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Scrollable disclosure body (200% font scale & split-screen safe)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clayInset(palette, cornerRadius = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AccessibilityNew,
                            contentDescription = null,
                            tint = palette.tealAccentText,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Accessibility Permission",
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                            color = palette.ink
                        )
                        Text(
                            text = "Prominent disclosure before enabling screen control",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkMuted
                        )
                    }
                }

                DisclosureSectionCard(
                    icon = Icons.Outlined.Visibility,
                    title = "Data Accessed",
                    body = "When you turn on Jovin in Android Accessibility Settings, Jovin uses the Android AccessibilityService API to read visible screen text, UI element structure, and the active app window name so it can understand what is currently on screen."
                )

                DisclosureSectionCard(
                    icon = Icons.Outlined.AccessibilityNew,
                    title = "How It Is Used",
                    body = "This access is used strictly on-device to carry out hands-free assistive voice navigation and screen actions that you explicitly ask for — helping blind, low-vision, motor-impaired, elderly, and hands-free users operate apps safely."
                )

                DisclosureSectionCard(
                    icon = Icons.Outlined.Security,
                    title = "Privacy & Protection",
                    body = "Your screen data is never sold and never used for advertising. Jovin strictly pauses on secure windows (FLAG_SECURE), password fields, banking PIN/MPIN, OTP, and payment screens. You can turn off Accessibility anytime in Android Settings, or continue using Jovin voice Q&A without enabling it."
                )

                Text(
                    text = "Tapping \"Agree & Open Settings\" records your consent and opens Android Accessibility Settings so you can enable Jovin manually. Tapping \"Decline / Not Now\" returns you safely to Jovin.",
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                    color = palette.inkMuted
                )

                Spacer(modifier = Modifier.height(8.dp))
            }

            // Pinned bottom action bar (always visible & tappable at 200% font scale / landscape / split-screen)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surface.copy(alpha = 0.96f))
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onAgreeAndOpenSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("disclosure_agree_button"),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.tealAccentText,
                        contentColor = palette.surface
                    )
                ) {
                    Text(
                        text = "Agree & Open Settings",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }

                OutlinedButton(
                    onClick = onDeclineNotNow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("disclosure_decline_button"),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text(
                        text = "Decline / Not Now",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                        color = palette.ink,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun DisclosureSectionCard(
    icon: ImageVector,
    title: String,
    body: String
) {
    val palette = JarvisTheme.clay
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .claySurface(palette, cornerRadius = 18.dp, elevationDp = 3.dp)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.tealAccentText,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = palette.ink
            )
        }
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp),
            color = palette.ink
        )
    }
}
