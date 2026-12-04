package com.vathsa.tuner.audio

import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.vathsa.tuner.dsp.LatencyCalibration
import com.vathsa.tuner.settings.LatencyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Which devices the engine is using, and the latency measured on them. */
object AudioRoutes {
    /** [name] is the kind of device for display; [product] tells same-type devices apart. */
    data class Device(val type: Int, val name: String, val product: String)

    fun device(am: AudioManager, id: Int, output: Boolean): Device? {
        val flag = if (output) AudioManager.GET_DEVICES_OUTPUTS else AudioManager.GET_DEVICES_INPUTS
        val d = am.getDevices(flag).firstOrNull { it.id == id } ?: return null
        return Device(d.type, typeName(d.type), d.productName?.toString().orEmpty())
    }

    /** The latency store's key for what's running; null until both devices and the rate are known. */
    fun key(out: Device?, inp: Device?, info: NativeEngine.Info?, bufferBursts: Int): LatencyStore.Route? {
        if (out == null || inp == null || info == null || info.sampleRate <= 0) return null
        return LatencyStore.Route(out.type, out.product, inp.type, inp.product, info.sampleRate, info.inputPreset, bufferBursts)
    }

    fun key(am: AudioManager, info: NativeEngine.Info, bufferBursts: Int): LatencyStore.Route? =
        key(device(am, info.outDeviceId, true), device(am, info.inDeviceId, false), info, bufferBursts)

    /** The phone's own speaker: monitoring through it feeds back into the mic. */
    fun isSpeaker(d: Device?) = d?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER

    fun typeName(type: Int) = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Phone mic"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headphones"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB accessory"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth (call)"
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth LE"
        else -> "Device type $type"
    }

    /**
     * Plays the calibration chirps on the running engine and estimates the round trip.
     * Returns null if the engine isn't running or the capture never completed.
     */
    suspend fun measure(sampleRate: Int): LatencyCalibration.Result? {
        val plan = LatencyCalibration.plan(sampleRate)
        if (!NativeEngine.startCalibration(plan.stimulus, plan.captureFrames)) return null
        val timeoutMs = plan.captureFrames * 1000L / plan.sampleRate + 3_000
        var waited = 0L
        var capture: FloatArray? = null
        while (capture == null && waited < timeoutMs) {
            delay(50)
            waited += 50
            capture = NativeEngine.takeCalibrationCapture()
        }
        capture ?: return null
        return withContext(Dispatchers.Default) { LatencyCalibration.estimate(capture, plan) }
    }
}
