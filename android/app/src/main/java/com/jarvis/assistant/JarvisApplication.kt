package com.jarvis.assistant

import android.app.Application
import com.jarvis.assistant.autoreply.UserConfigRepository
import com.jarvis.assistant.diagnostics.FlightDomain
import com.jarvis.assistant.diagnostics.FlightSeverity
import com.jarvis.assistant.diagnostics.JovinFlightRecorder
import com.jarvis.assistant.hyperawareness.BackgroundSurvivalLocks

/**
 * Process-level Application entry point registering ActivityLifecycleCallbacks immediately at
 * cold start so BAL-safe foreground Activity tracking is active even before MainActivity runs
 * (e.g., Power-Button Digital Assistant wake, Accessibility, or notifications).
 */
class JarvisApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching {
            JovinFlightRecorder.ensureInitialized(this)
        }
        runCatching {
            BackgroundSurvivalLocks.registerLifecycleCallbacksOnce(this)
        }
        runCatching {
            UserConfigRepository.runOneTimeJovinNameMigration(this)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val severity = if (level == TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_MODERATE) {
            FlightSeverity.WARN
        } else {
            FlightSeverity.DEBUG
        }
        JovinFlightRecorder.record(
            domain = FlightDomain.SYSTEM_HEALTH,
            severity = severity,
            event = "TRIM_MEMORY",
            message = "Application onTrimMemory level=$level",
            meta = mapOf("level" to level.toString())
        )
    }
}
