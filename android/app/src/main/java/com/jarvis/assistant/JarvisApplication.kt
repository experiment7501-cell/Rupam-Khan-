package com.jarvis.assistant

import android.app.Application
import com.jarvis.assistant.autoreply.UserConfigRepository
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
            BackgroundSurvivalLocks.registerLifecycleCallbacksOnce(this)
        }
        runCatching {
            UserConfigRepository.runOneTimeJovinNameMigration(this)
        }
    }
}
