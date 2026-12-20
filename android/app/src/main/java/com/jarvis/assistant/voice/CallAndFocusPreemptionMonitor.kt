package com.jarvis.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import com.jarvis.assistant.hyperawareness.JarvisPipelineDiagnostics
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Monitors GSM/VoIP calls and Android AudioFocus changes so active proactive or live
 * microphones release immediately whenever a call rings, connects, or another app claims focus.
 *
 * Google Play Policy compliant: uses zero-permission `AudioManager.OnModeChangedListener` (API 31+),
 * `AudioFocusRequest`, and best-effort `TelephonyCallback` guarded against `SecurityException`.
 */
class CallAndFocusPreemptionMonitor(private val appContext: Context) {

    private val monitoring = AtomicBoolean(false)
    private val audioManager by lazy {
        appContext.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    private val telephonyManager by lazy {
        appContext.applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    }
    private val callbackExecutor by lazy { Executors.newSingleThreadExecutor() }

    @Volatile
    private var onPreemptedCallback: ((reason: String) -> Unit)? = null

    @Volatile
    private var focusRequest: AudioFocusRequest? = null

    @Volatile
    private var legacyFocusListener: AudioManager.OnAudioFocusChangeListener? = null

    @Volatile
    private var modeChangedListener: Any? = null

    @Volatile
    private var telephonyCallback: Any? = null

    @Volatile
    private var onTransientLostCallback: ((reason: String) -> Unit)? = null

    @Volatile
    private var onFocusRegainedCallback: (() -> Unit)? = null

    @Volatile
    private var onDuckChangedCallback: ((ducked: Boolean) -> Unit)? = null

    @Volatile
    private var focusPreemptedFlag = false

    fun isPreemptedNow(): Boolean {
        if (focusPreemptedFlag) return true
        val mode = runCatching { audioManager?.mode ?: AudioManager.MODE_NORMAL }
            .getOrDefault(AudioManager.MODE_NORMAL)
        if (mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL) {
            return true
        }
        return false
    }

    fun start(
        onPreempted: (reason: String) -> Unit,
        onTransientFocusLost: ((reason: String) -> Unit)? = null,
        onFocusRegained: (() -> Unit)? = null,
        onDuckChanged: ((ducked: Boolean) -> Unit)? = null
    ) {
        onPreemptedCallback = onPreempted
        onTransientLostCallback = onTransientFocusLost
        onFocusRegainedCallback = onFocusRegained
        onDuckChangedCallback = onDuckChanged
        focusPreemptedFlag = false
        if (!monitoring.compareAndSet(false, true)) return

        registerAudioFocusWatcher()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            registerModeChangedWatcherApi31()
            registerTelephonyWatcherApi31()
        }
    }

    fun stop() {
        if (!monitoring.compareAndSet(true, false)) {
            onPreemptedCallback = null
            onTransientLostCallback = null
            onFocusRegainedCallback = null
            onDuckChangedCallback = null
            return
        }
        onPreemptedCallback = null
        onTransientLostCallback = null
        onFocusRegainedCallback = null
        onDuckChangedCallback = null
        focusPreemptedFlag = false
        unregisterAudioFocusWatcher()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            unregisterModeChangedWatcherApi31()
            unregisterTelephonyWatcherApi31()
        }
    }

    fun simulatePreemptionForTesting(reason: String = "test_call_preemption") {
        focusPreemptedFlag = true
        onPreemptedCallback?.invoke(reason)
    }

    private fun handlePreemption(reason: String) {
        if (!monitoring.get()) return
        focusPreemptedFlag = true
        JarvisPipelineDiagnostics.recordError("CallAndFocusPreemption", "Preempted: $reason")
        onPreemptedCallback?.invoke(reason)
    }

    private fun registerAudioFocusWatcher() {
        val am = audioManager ?: return
        val listener = AudioManager.OnAudioFocusChangeListener { focusChange ->
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    onDuckChangedCallback?.invoke(false)
                    handlePreemption("audio_focus_permanent_loss")
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    focusPreemptedFlag = true
                    onDuckChangedCallback?.invoke(false)
                    val cb = onTransientLostCallback
                    if (cb != null) {
                        JarvisPipelineDiagnostics.recordError("CallAndFocusPreemption", "Transient focus loss (paused)")
                        cb.invoke("audio_focus_transient_loss")
                    } else {
                        handlePreemption("audio_focus_lost_$focusChange")
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    onDuckChangedCallback?.invoke(true)
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    val wasPreempted = focusPreemptedFlag
                    focusPreemptedFlag = false
                    onDuckChangedCallback?.invoke(false)
                    if (wasPreempted) {
                        onFocusRegainedCallback?.invoke()
                    }
                }
            }
        }
        legacyFocusListener = listener
        runCatching {
            val useCallUsage = NativeAudioEngine.isHardwareCallAecModeEnabled(appContext)
            val usage = if (useCallUsage) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(usage)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(listener)
                    .build()
                focusRequest = req
                val grant = am.requestAudioFocus(req)
                if (grant == AudioManager.AUDIOFOCUS_REQUEST_FAILED) {
                    handlePreemption("audio_focus_request_denied")
                }
            } else {
                @Suppress("DEPRECATION")
                val stream = if (useCallUsage) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
                @Suppress("DEPRECATION")
                val grant = am.requestAudioFocus(
                    listener,
                    stream,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                )
                if (grant == AudioManager.AUDIOFOCUS_REQUEST_FAILED) {
                    handlePreemption("audio_focus_request_denied")
                }
            }
        }
    }

    private fun unregisterAudioFocusWatcher() {
        val am = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                legacyFocusListener?.let { am.abandonAudioFocus(it) }
            }
        }
        focusRequest = null
        legacyFocusListener = null
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerModeChangedWatcherApi31() {
        val am = audioManager ?: return
        val listener = AudioManager.OnModeChangedListener { newMode ->
            if (newMode == AudioManager.MODE_RINGTONE || newMode == AudioManager.MODE_IN_CALL) {
                handlePreemption("audio_mode_call_$newMode")
            }
        }
        modeChangedListener = listener
        runCatching { am.addOnModeChangedListener(callbackExecutor, listener) }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun unregisterModeChangedWatcherApi31() {
        val am = audioManager ?: return
        val listener = modeChangedListener as? AudioManager.OnModeChangedListener ?: return
        runCatching { am.removeOnModeChangedListener(listener) }
        modeChangedListener = null
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerTelephonyWatcherApi31() {
        val tm = telephonyManager ?: return
        try {
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) {
                    if (state == TelephonyManager.CALL_STATE_RINGING ||
                        state == TelephonyManager.CALL_STATE_OFFHOOK
                    ) {
                        handlePreemption("telephony_call_state_$state")
                    }
                }
            }
            telephonyCallback = cb
            tm.registerTelephonyCallback(callbackExecutor, cb)
        } catch (_: SecurityException) {
            // READ_PHONE_STATE is optional per Google Play compliance; Mode + AudioFocus still protect!
            telephonyCallback = null
        } catch (_: Exception) {
            telephonyCallback = null
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun unregisterTelephonyWatcherApi31() {
        val tm = telephonyManager ?: return
        val cb = telephonyCallback as? TelephonyCallback ?: return
        runCatching { tm.unregisterTelephonyCallback(cb) }
        telephonyCallback = null
    }
}
