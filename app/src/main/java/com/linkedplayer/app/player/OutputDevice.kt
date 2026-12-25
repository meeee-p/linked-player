package com.linkedplayer.app.player

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler

/**
 * Which output the music goes to (Bluetooth headphones, a USB DAC, wired headphones or the
 * speaker), so the equalizer can keep one setup per output ([EqSettings.perDevice]).
 */
object OutputDevice {
    private val priority = buildList {
        if (Build.VERSION.SDK_INT >= 31) { add(AudioDeviceInfo.TYPE_BLE_HEADSET); add(AudioDeviceInfo.TYPE_BLE_SPEAKER) }
        add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        add(AudioDeviceInfo.TYPE_USB_HEADSET)
        add(AudioDeviceInfo.TYPE_USB_DEVICE)
        add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
    }

    /** (key, name) of the output in use now. */
    fun current(context: Context): Pair<String, String> {
        val am = context.getSystemService(AudioManager::class.java) ?: return "speaker" to "Phone speaker"
        val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        for (type in priority) {
            val d = outputs.firstOrNull { it.type == type } ?: continue
            val name = d.productName?.toString()?.trim().orEmpty().ifEmpty { kindName(type) }
            return "$type:$name" to name
        }
        return "speaker" to "Phone speaker"
    }

    private fun kindName(type: Int) = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth headphones"
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USB audio"
        else -> "Wired headphones"
    }

    /** Calls [onChange] (on [handler]) now and whenever outputs come or go. Returns the callback to unregister. */
    fun watch(context: Context, handler: Handler, onChange: (String, String) -> Unit): AudioDeviceCallback {
        val am = context.getSystemService(AudioManager::class.java)
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { val (k, n) = current(context); onChange(k, n) }
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { val (k, n) = current(context); onChange(k, n) }
        }
        am?.registerAudioDeviceCallback(callback, handler)
        return callback
    }
}
