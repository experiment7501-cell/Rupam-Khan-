package com.jarvis.assistant.ui.onboarding

import android.content.Context
import com.jarvis.assistant.data.JarvisSettingsStore
import com.jarvis.assistant.data.JarvisVaultDatabase
import com.jarvis.assistant.pcautomation.ZeroTouchPcTunnel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class WelcomeGateState {
    CHECKING,
    SHOW,
    DISMISSED
}

enum class SettingsFocusTarget {
    NONE,
    API_KEY
}

/**
 * Bulletproof, order-safe one-time First-Install Welcome Gate.
 *
 * Guarantees:
 * - Synchronous frame-0 fast-path: if `has_seen_initial_welcome_briefing == true`, initializes
 *   directly to [WelcomeGateState.DISMISSED] (zero flicker, zero blur RenderNode).
 * - Order-safe existing-user update guard: inspects ONLY real user-created footprints
 *   (saved Gemini API key, >= 1 chat message, >= 1 memory/contact/vault row, or PC pairing).
 *   Never counts auto-initialized default prefs, model cache, or empty SQLite table creation.
 * - Zero-hang safety net: every footprint probe is isolated inside `try/catch (Throwable)` and
 *   bounded by `withTimeoutOrNull(2500L)` with a `finally` fallback so an OEM Keystore error
 *   or DB lock can never leave the gate stuck in [WelcomeGateState.CHECKING].
 * - Scoped strictly to in-Activity UI deferral (never blocks BootReceivers, alarms, or workers).
 */
object FirstInstallWelcomeGate {

    const val PREFS_NAME = "jarvis_onboarding_prefs"
    const val KEY_HAS_SEEN_WELCOME = "has_seen_initial_welcome_briefing"
    const val FOOTPRINT_CHECK_TIMEOUT_MS = 2_500L

    private val _state = MutableStateFlow(WelcomeGateState.CHECKING)
    val state: StateFlow<WelcomeGateState> = _state.asStateFlow()

    @JvmStatic
    fun hasSeenWelcome(context: Context): Boolean {
        return try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_HAS_SEEN_WELCOME, false)
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun markWelcomeSeen(context: Context) {
        try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_HAS_SEEN_WELCOME, true)
                .apply()
        } catch (_: Throwable) {
            // Non-fatal; in-memory state still transitions cleanly.
        }
        _state.value = WelcomeGateState.DISMISSED
    }

    @JvmStatic
    fun clearWelcomeSeenPref(context: Context) {
        try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_HAS_SEEN_WELCOME)
                .commit()
        } catch (_: Throwable) {
            // Non-fatal during fresh-start wipe.
        }
    }

    /**
     * Called synchronously at Activity/ViewModel init for zero-flicker frame-0 state.
     */
    @JvmStatic
    fun initializeSync(context: Context): WelcomeGateState {
        val next = if (hasSeenWelcome(context)) {
            WelcomeGateState.DISMISSED
        } else {
            WelcomeGateState.CHECKING
        }
        _state.value = next
        return next
    }

    /**
     * Resets the gate cleanly after `Hold-to-Reset` / `JarvisFreshStartWiper`.
     */
    @JvmStatic
    fun resetAfterFreshStart(context: Context) {
        clearWelcomeSeenPref(context)
        _state.value = WelcomeGateState.SHOW
    }

    /**
     * Runs the bounded existing-user footprint inspection off the main thread.
     * Injectable [footprintCheckerOverride] supports deterministic Robolectric verification.
     */
    suspend fun evaluateAsync(
        context: Context,
        footprintCheckerOverride: (suspend () -> Boolean)? = null
    ): WelcomeGateState {
        val appCtx = context.applicationContext
        if (hasSeenWelcome(appCtx)) {
            _state.value = WelcomeGateState.DISMISSED
            return WelcomeGateState.DISMISSED
        }
        try {
            val hasUserFootprint = withContext(Dispatchers.IO) {
                withTimeoutOrNull(FOOTPRINT_CHECK_TIMEOUT_MS) {
                    if (footprintCheckerOverride != null) {
                        try {
                            footprintCheckerOverride()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            false
                        }
                    } else {
                        hasAnyExistingUserFootprint(appCtx)
                    }
                } ?: false
            }
            val resolved = if (_state.value != WelcomeGateState.CHECKING) {
                _state.value
            } else if (hasUserFootprint) {
                markWelcomeSeen(appCtx)
                WelcomeGateState.DISMISSED
            } else {
                WelcomeGateState.SHOW
            }
            if (_state.value == WelcomeGateState.CHECKING) {
                _state.value = resolved
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Fail open to SHOW rather than hanging forever in CHECKING.
            if (_state.value == WelcomeGateState.CHECKING) {
                _state.value = WelcomeGateState.SHOW
            }
        } finally {
            if (_state.value == WelcomeGateState.CHECKING) {
                _state.value = WelcomeGateState.SHOW
            }
        }
        return _state.value
    }

    /**
     * Inspects ONLY genuine post-setup user footprints, isolating every probe in its own
     * `try/catch (Throwable)` so an OEM Keystore `AEADBadTagException` or DB lock returns `false`.
     */
    internal fun hasAnyExistingUserFootprint(appCtx: Context): Boolean {
        // 1. Saved non-blank Gemini API key
        val hasApiKey = try {
            JarvisSettingsStore.getInstance(appCtx).settings.value.geminiApiKey.trim().isNotEmpty()
        } catch (_: Throwable) {
            false
        }
        if (hasApiKey) return true

        // 2. Existing persisted chat messages in SQLite vault
        val hasChatHistory = try {
            val vault = JarvisVaultDatabase.getInstance(appCtx)
            vault.queryAllSessions().any { session ->
                try {
                    vault.queryMessagesForSession(session.id).isNotEmpty()
                } catch (_: Throwable) {
                    false
                }
            }
        } catch (_: Throwable) {
            false
        }
        if (hasChatHistory) return true

        // 3. Existing persisted user memories, navigation guides, or saved contacts
        val hasSavedVaultItems = try {
            val vault = JarvisVaultDatabase.getInstance(appCtx)
            val memories = try { vault.queryMemories().isNotEmpty() } catch (_: Throwable) { false }
            val contacts = try { vault.queryContacts().isNotEmpty() } catch (_: Throwable) { false }
            val guides = try { vault.queryNavigationGuides().isNotEmpty() } catch (_: Throwable) { false }
            memories || contacts || guides
        } catch (_: Throwable) {
            false
        }
        if (hasSavedVaultItems) return true

        // 4. Saved Windows PC pairing credential / tunnel configuration
        val hasPcPairing = try {
            ZeroTouchPcTunnel.getInstance(appCtx).snapshot.value.isPaired
        } catch (_: Throwable) {
            false
        }
        return hasPcPairing
    }

    @JvmStatic
    fun resetForTesting(state: WelcomeGateState = WelcomeGateState.CHECKING) {
        _state.value = state
    }
}
