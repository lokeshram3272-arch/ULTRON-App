package com.ultron.app

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlin.math.roundToInt

/**
 * 2. DeviceController - Torch, Brightness, Volume.
 * Torch uses CameraManager. Brightness/Volume require appropriate permissions.
 */
class DeviceController(private val context: Context) {

    private var torchOn = false

    fun toggleTorch(): String = if (torchOn) torchOff() else torchOn()

    fun torchOn(): String {
        return try {
            val cam = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cam.cameraIdList.firstOrNull() ?: return "Camera nahi mila."
            cam.setTorchMode(cameraId, true)
            torchOn = true
            "Torch ON."
        } catch (e: Exception) {
            "Torch ON nahi ho paya: ${e.message}"
        }
    }

    fun torchOff(): String {
        return try {
            val cam = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cam.cameraIdList.firstOrNull() ?: return "Camera nahi mila."
            cam.setTorchMode(cameraId, false)
            torchOn = false
            "Torch OFF."
        } catch (e: Exception) {
            "Torch OFF nahi ho paya: ${e.message}"
        }
    }

    fun isTorchOn(): Boolean = torchOn

    /** Brightness 0-100. Requires WRITE_SETTINGS granted. */
    fun setBrightness(percent: Int): String {
        if (!Settings.System.canWrite(context)) {
            requestWriteSettings()
            return "Brightness ke liye WRITE_SETTINGS permission do."
        }
        return try {
            val value = (percent.coerceIn(0, 100) / 100f * 255).roundToInt()
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
            "Brightness ${percent.coerceIn(0, 100)}% set."
        } catch (e: Exception) {
            "Brightness set nahi hui: ${e.message}"
        }
    }

    /** Volume 0-100 for music stream. */
    fun setVolume(percent: Int): String {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val vol = (percent.coerceIn(0, 100) / 100f * max).roundToInt()
            am.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0)
            "Volume ${percent.coerceIn(0, 100)}% set."
        } catch (e: Exception) {
            "Volume set nahi hua: ${e.message}"
        }
    }

    fun getVolumePercent(): Int {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        return (cur * 100f / max).roundToInt()
    }

    fun requestWriteSettings() {
        val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
