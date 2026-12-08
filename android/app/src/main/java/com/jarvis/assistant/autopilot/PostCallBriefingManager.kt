package com.jarvis.assistant.autopilot

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class CallBriefingPlaybackState(
    val unbriefedCalls: List<CallRecordingEntity> = emptyList(),
    val recentCalls: List<CallRecordingEntity> = emptyList(),
    val activeRecordingId: Long = 0L,
    val isPlaying: Boolean = false,
    val isPaused: Boolean = false,
    val currentPositionSec: Int = 0,
    val totalDurationSec: Int = 0,
    val playbackSpeed: Float = 1.0f,
    val outputRouteSpeaker: Boolean = true,
    val proactivePromptText: String = ""
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("unbriefedCount", unbriefedCalls.size)
            put("activeRecordingId", activeRecordingId)
            put("isPlaying", isPlaying)
            put("isPaused", isPaused)
            put("currentPositionSec", currentPositionSec)
            put("totalDurationSec", totalDurationSec)
            put("playbackSpeed", playbackSpeed.toDouble())
            put("outputRouteSpeaker", outputRouteSpeaker)
            put("proactivePromptText", proactivePromptText)

            val unbriefedArr = JSONArray()
            unbriefedCalls.forEach { unbriefedArr.put(it.toJsonObject()) }
            put("unbriefedCalls", unbriefedArr)

            val recentArr = JSONArray()
            recentCalls.forEach { recentArr.put(it.toJsonObject()) }
            put("recentCalls", recentArr)
        }
    }
}

/**
 * Call Recordings Audio Vault & On-Demand Audio Playback Manager.
 *
 * STRICT RULE — NO CALL SUMMARIES:
 * Never generates, stores, or displays AI text summaries of recorded calls.
 * Plays full call recordings directly from JARVIS Phone ContentResolver URIs (`content://`)
 * or local encrypted WAV storage with speed control (1x / 1.5x / 2x), -10s/+10s seek,
 * and Earpiece/Speaker routing.
 */
class PostCallBriefingManager private constructor(private val appContext: Context) {

    private val database = JarvisAutonomousDatabase.getInstance(appContext)
    private val configRepo = UserConfigRepository.getInstance(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var mediaPlayer: MediaPlayer? = null
    private var positionTickerJob: Job? = null
    private var currentQueueIndex: Int = 0

    private val _stateFlow = MutableStateFlow(CallBriefingPlaybackState())
    val stateFlow: StateFlow<CallBriefingPlaybackState> = _stateFlow.asStateFlow()

    init {
        refreshUnbriefedQueue()
    }

    @Synchronized
    fun refreshUnbriefedState(): CallBriefingPlaybackState = refreshUnbriefedQueue()

    @Synchronized
    fun refreshUnbriefedQueue(): CallBriefingPlaybackState {
        val unbriefed = database.getUnbriefedCalls()
        val recent = database.getRecentCalls(50)
        val cfg = configRepo.currentConfig

        val prompt = if (unbriefed.isNotEmpty()) {
            val firstCaller = unbriefed.first().callerName.ifEmpty { unbriefed.first().phoneNumber }
            cfg.buildReturnBriefingPrompt(firstCaller, unbriefed.size)
        } else {
            ""
        }

        val currentPos = try {
            if (mediaPlayer != null && (_stateFlow.value.isPlaying || _stateFlow.value.isPaused)) {
                (mediaPlayer?.currentPosition ?: 0) / 1000
            } else {
                _stateFlow.value.currentPositionSec
            }
        } catch (_: Exception) {
            _stateFlow.value.currentPositionSec
        }

        val next = _stateFlow.value.copy(
            unbriefedCalls = unbriefed,
            recentCalls = recent,
            currentPositionSec = currentPos,
            proactivePromptText = prompt
        )
        _stateFlow.value = next
        return next
    }

    @Synchronized
    @JvmOverloads
    fun handlePlaybackAction(
        actionRaw: String,
        targetRecordingId: Long? = null,
        seekSec: Int? = null,
        speed: Float? = null,
        useSpeaker: Boolean? = null
    ): CallBriefingPlaybackState {
        val action = actionRaw.trim().lowercase()
        val queue = _stateFlow.value.unbriefedCalls.ifEmpty { _stateFlow.value.recentCalls }

        when (action) {
            "play" -> {
                if (speed != null) {
                    val safeSpeed = when {
                        speed >= 1.8f -> 2.0f
                        speed >= 1.3f -> 1.5f
                        else -> 1.0f
                    }
                    _stateFlow.value = _stateFlow.value.copy(playbackSpeed = safeSpeed)
                }
                if (useSpeaker != null) {
                    _stateFlow.value = _stateFlow.value.copy(outputRouteSpeaker = useSpeaker)
                }
                val target = if (targetRecordingId != null && targetRecordingId > 0L) {
                    database.getRecordingById(targetRecordingId)
                } else {
                    queue.getOrNull(currentQueueIndex) ?: queue.firstOrNull()
                }
                if (target != null) {
                    startAudioPlayback(target)
                }
            }
            "pause" -> {
                try {
                    if (mediaPlayer?.isPlaying == true) {
                        mediaPlayer?.pause()
                        stopPositionTicker()
                        _stateFlow.value = _stateFlow.value.copy(
                            isPlaying = false,
                            isPaused = true,
                            currentPositionSec = (mediaPlayer?.currentPosition ?: 0) / 1000
                        )
                    }
                } catch (_: Exception) {
                }
            }
            "resume" -> {
                try {
                    if (_stateFlow.value.isPaused && mediaPlayer != null) {
                        mediaPlayer?.start()
                        applyPlaybackSpeedInternal(_stateFlow.value.playbackSpeed)
                        _stateFlow.value = _stateFlow.value.copy(
                            isPlaying = true,
                            isPaused = false
                        )
                        startPositionTicker()
                    } else {
                        val first = queue.firstOrNull()
                        if (first != null) startAudioPlayback(first)
                    }
                } catch (_: Exception) {
                }
            }
            "seek", "seek_to" -> {
                if (seekSec != null) {
                    seekToSeconds(seekSec)
                }
            }
            "seek_by" -> {
                if (seekSec != null) {
                    seekBySeconds(seekSec)
                }
            }
            "seek_minus_10" -> {
                seekBySeconds(-10)
            }
            "seek_plus_10" -> {
                seekBySeconds(10)
            }
            "speed", "set_speed" -> {
                if (speed != null) {
                    setPlaybackSpeed(speed)
                }
            }
            "route", "set_output_route" -> {
                val nextSpeaker = useSpeaker ?: !_stateFlow.value.outputRouteSpeaker
                setOutputRoute(nextSpeaker)
            }
            "replay" -> {
                try {
                    val activeId = _stateFlow.value.activeRecordingId
                    val target = if (activeId > 0L) database.getRecordingById(activeId) else queue.firstOrNull()
                    if (target != null) {
                        startAudioPlayback(target)
                    }
                } catch (_: Exception) {
                }
            }
            "next" -> {
                if (queue.isNotEmpty()) {
                    currentQueueIndex = (currentQueueIndex + 1) % queue.size
                    startAudioPlayback(queue[currentQueueIndex])
                }
            }
            "stop" -> {
                releasePlayer()
                _stateFlow.value = _stateFlow.value.copy(
                    isPlaying = false,
                    isPaused = false,
                    currentPositionSec = 0
                )
            }
            "mark_briefed" -> {
                if (targetRecordingId != null && targetRecordingId > 0L) {
                    database.markCallBriefed(targetRecordingId)
                } else {
                    database.markAllBriefed()
                }
                refreshUnbriefedQueue()
            }
            "delete" -> {
                val idToDelete = targetRecordingId ?: _stateFlow.value.activeRecordingId
                if (idToDelete > 0L) {
                    if (_stateFlow.value.activeRecordingId == idToDelete) {
                        releasePlayer()
                        _stateFlow.value = _stateFlow.value.copy(
                            activeRecordingId = 0L,
                            isPlaying = false,
                            isPaused = false,
                            currentPositionSec = 0,
                            totalDurationSec = 0
                        )
                    }
                    database.deleteRecordingById(idToDelete)
                    refreshUnbriefedQueue()
                }
            }
        }
        return _stateFlow.value
    }

    @Synchronized
    fun seekToSeconds(positionSec: Int) {
        val mp = mediaPlayer ?: return
        try {
            val totalMs = mp.duration.coerceAtLeast(1000)
            val clampedMs = (positionSec * 1000).coerceIn(0, totalMs)
            mp.seekTo(clampedMs)
            _stateFlow.value = _stateFlow.value.copy(currentPositionSec = clampedMs / 1000)
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun seekBySeconds(deltaSec: Int) {
        val mp = mediaPlayer ?: return
        try {
            val currentSec = (mp.currentPosition / 1000)
            seekToSeconds(currentSec + deltaSec)
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun setPlaybackSpeed(speed: Float) {
        val safeSpeed = when {
            speed >= 1.8f -> 2.0f
            speed >= 1.3f -> 1.5f
            else -> 1.0f
        }
        _stateFlow.value = _stateFlow.value.copy(playbackSpeed = safeSpeed)
        applyPlaybackSpeedInternal(safeSpeed)
    }

    private fun applyPlaybackSpeedInternal(speed: Float) {
        val mp = mediaPlayer ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val wasPlaying = mp.isPlaying
                mp.playbackParams = PlaybackParams().setSpeed(speed)
                if (!wasPlaying) {
                    mp.pause()
                }
            } catch (_: Exception) {
            }
        }
    }

    @Synchronized
    fun setOutputRoute(useSpeaker: Boolean) {
        _stateFlow.value = _stateFlow.value.copy(outputRouteSpeaker = useSpeaker)
        applyAudioOutputRoute(useSpeaker)
        val activeId = _stateFlow.value.activeRecordingId
        val wasPlaying = _stateFlow.value.isPlaying
        val currentSec = _stateFlow.value.currentPositionSec
        if (activeId > 0L && mediaPlayer != null) {
            val rec = database.getRecordingById(activeId)
            if (rec != null) {
                startAudioPlayback(rec, resumeFromSec = currentSec, autoPlay = wasPlaying)
            }
        }
    }

    private fun applyAudioOutputRoute(useSpeaker: Boolean) {
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (useSpeaker) {
                am.mode = AudioManager.MODE_NORMAL
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    am.clearCommunicationDevice()
                }
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = true
            } else {
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val earpiece = am.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                    }
                    if (earpiece != null) {
                        am.setCommunicationDevice(earpiece)
                    }
                }
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = false
            }
        } catch (_: Exception) {
        }
    }

    private fun startAudioPlayback(
        recording: CallRecordingEntity,
        resumeFromSec: Int = 0,
        autoPlay: Boolean = true
    ) {
        releasePlayer()
        val hasContentUri = recording.contentUri.isNotBlank()
        val file = if (recording.filePath.isNotBlank()) File(recording.filePath) else null
        if (!hasContentUri && (file == null || !file.exists())) {
            database.markCallBriefed(recording.id)
            refreshUnbriefedQueue()
            return
        }

        try {
            val useSpeaker = _stateFlow.value.outputRouteSpeaker
            applyAudioOutputRoute(useSpeaker)
            val usage = if (useSpeaker) AudioAttributes.USAGE_MEDIA else AudioAttributes.USAGE_VOICE_COMMUNICATION
            val contentType = if (useSpeaker) AudioAttributes.CONTENT_TYPE_MUSIC else AudioAttributes.CONTENT_TYPE_SPEECH

            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(contentType)
                        .build()
                )
                if (hasContentUri) {
                    try {
                        setDataSource(appContext, Uri.parse(recording.contentUri))
                    } catch (e: Exception) {
                        if (file != null && file.exists()) {
                            setDataSource(file.absolutePath)
                        } else {
                            throw e
                        }
                    }
                } else if (file != null) {
                    setDataSource(file.absolutePath)
                }
                setOnErrorListener { _, _, _ ->
                    releasePlayer()
                    _stateFlow.value = _stateFlow.value.copy(
                        isPlaying = false,
                        isPaused = false,
                        currentPositionSec = 0
                    )
                    true
                }
                setOnCompletionListener {
                    database.markCallBriefed(recording.id)
                    _stateFlow.value = _stateFlow.value.copy(
                        isPlaying = false,
                        isPaused = false,
                        currentPositionSec = recording.durationSeconds
                    )
                    refreshUnbriefedQueue()
                }
                prepare()
                if (resumeFromSec > 0) {
                    seekTo((resumeFromSec * 1000).coerceIn(0, duration.coerceAtLeast(1000)))
                }
                if (autoPlay) {
                    start()
                }
            }
            mediaPlayer = mp
            applyPlaybackSpeedInternal(_stateFlow.value.playbackSpeed)
            _stateFlow.value = _stateFlow.value.copy(
                activeRecordingId = recording.id,
                isPlaying = autoPlay,
                isPaused = !autoPlay,
                currentPositionSec = resumeFromSec,
                totalDurationSec = (mp.duration / 1000).coerceAtLeast(recording.durationSeconds)
            )
            if (autoPlay) {
                startPositionTicker()
            } else {
                stopPositionTicker()
            }
        } catch (_: Exception) {
            releasePlayer()
            database.markCallBriefed(recording.id)
            _stateFlow.value = _stateFlow.value.copy(
                activeRecordingId = recording.id,
                isPlaying = false,
                isPaused = false,
                totalDurationSec = recording.durationSeconds
            )
            refreshUnbriefedQueue()
        }
    }

    private fun startPositionTicker() {
        positionTickerJob?.cancel()
        positionTickerJob = scope.launch {
            while (isActive) {
                val mp = mediaPlayer ?: break
                val playing = try {
                    mp.isPlaying
                } catch (_: Exception) {
                    false
                }
                if (!playing) break
                val curSec = try {
                    (mp.currentPosition / 1000).coerceAtLeast(0)
                } catch (_: Exception) {
                    _stateFlow.value.currentPositionSec
                }
                val totalSec = try {
                    (mp.duration / 1000).coerceAtLeast(_stateFlow.value.totalDurationSec)
                } catch (_: Exception) {
                    _stateFlow.value.totalDurationSec
                }
                if (curSec != _stateFlow.value.currentPositionSec || totalSec != _stateFlow.value.totalDurationSec) {
                    _stateFlow.value = _stateFlow.value.copy(
                        currentPositionSec = curSec,
                        totalDurationSec = totalSec
                    )
                }
                delay(250L)
            }
        }
    }

    private fun stopPositionTicker() {
        positionTickerJob?.cancel()
        positionTickerJob = null
    }

    private fun releasePlayer() {
        stopPositionTicker()
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
    }

    companion object {
        @Volatile
        private var INSTANCE: PostCallBriefingManager? = null

        @JvmStatic
        fun getInstance(context: Context): PostCallBriefingManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: PostCallBriefingManager(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }
    }
}
