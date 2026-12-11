package com.jarvis.assistant.vision

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import androidx.camera.core.CameraControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Dual-mode Android Hardware Flashlight Torch Controller:
 * - When CameraX Live Vision is actively bound, routes torch toggles through `CameraControl.enableTorch(...)`
 *   so Camera2 session ownership never throws `CAMERA_IN_USE`.
 * - When the camera is closed, toggles via `CameraManager.setTorchMode(...)` and observes real hardware
 *   torch state through `CameraManager.TorchCallback`.
 */
class HardwareTorchController private constructor(private val appContext: Context) {

    private val cameraManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isTorchOn = MutableStateFlow(false)
    val isTorchOn: StateFlow<Boolean> = _isTorchOn.asStateFlow()

    @Volatile
    private var activeCameraControl: CameraControl? = null

    @Volatile
    private var backFlashCameraId: String? = null

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == backFlashCameraId) {
                _isTorchOn.value = enabled
            }
        }
    }

    init {
        ioScope.launch {
            resolveBackFlashCameraId()
            runCatching {
                cameraManager?.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper()))
            }
        }
    }

    fun attachCameraXControl(control: CameraControl?) {
        activeCameraControl = control
        if (control != null && _isTorchOn.value) {
            runCatching { control.enableTorch(true) }
        }
    }

    fun setTorch(enabled: Boolean): Pair<Boolean, String> {
        val camControl = activeCameraControl
        if (camControl != null) {
            return try {
                camControl.enableTorch(enabled)
                _isTorchOn.value = enabled
                true to if (enabled) "Flashlight turned ON." else "Flashlight turned OFF."
            } catch (e: Exception) {
                false to "CameraX torch failed: ${e.message ?: "unavailable"}"
            }
        }

        val id = backFlashCameraId ?: resolveBackFlashCameraId()
        val cm = cameraManager
        if (id.isNullOrBlank() || cm == null) {
            return false to "No rear flashlight hardware found on this device."
        }
        return try {
            cm.setTorchMode(id, enabled)
            _isTorchOn.value = enabled
            true to if (enabled) "Flashlight turned ON." else "Flashlight turned OFF."
        } catch (e: Exception) {
            false to "Flashlight error: ${e.message ?: "camera busy"}"
        }
    }

    fun toggle(): Pair<Boolean, String> = setTorch(!_isTorchOn.value)

    fun hasFlashHardware(): Boolean {
        val id = backFlashCameraId ?: resolveBackFlashCameraId()
        return !id.isNullOrBlank() && cameraManager != null
    }

    private fun resolveBackFlashCameraId(): String? {
        val cm = cameraManager ?: return null
        return try {
            val found = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            backFlashCameraId = found
            found
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: HardwareTorchController? = null

        fun getInstance(context: Context): HardwareTorchController {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: HardwareTorchController(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }
    }
}
