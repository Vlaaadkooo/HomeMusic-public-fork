package com.eddyizm.tempus.service

import android.media.AudioDeviceInfo

/** Output route relevant for the crossfade go/no-go threshold and its log line. */
internal enum class AudioRoute(val logLabel: String) {
    BT("bt"),
    SPEAKER("speaker"),
    WIRED("wired"),
}

internal const val CROSSFADE_GO_NO_GO_OFFSET_MS = 30L
internal const val CROSSFADE_GO_NO_GO_OFFSET_BT_MS = 50L

/**
 * Classifies the active output from [AudioDeviceInfo] types (as returned by
 * `AudioManager.getDevices(GET_DEVICES_OUTPUTS)`). Bluetooth/BLE wins over
 * wired, which wins over the built-in speaker; anything else falls back to
 * speaker so the base threshold applies.
 */
internal fun audioRouteForDeviceTypes(deviceTypes: Collection<Int>): AudioRoute {
    var route = AudioRoute.SPEAKER
    for (type in deviceTypes) {
        when (type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_HEARING_AID,
            AudioDeviceInfo.TYPE_HEARING_AID,
            -> return AudioRoute.BT
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_AUX_LINE,
            AudioDeviceInfo.TYPE_DOCK,
            AudioDeviceInfo.TYPE_DOCK_ANALOG,
            -> route = AudioRoute.WIRED
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
            -> if (route != AudioRoute.WIRED) route = AudioRoute.SPEAKER
        }
    }
    return route
}

/** Go/no-go ramp-offset limit for [route]: Bluetooth is noisier, so it gets more slack. */
internal fun goNoGoThresholdMs(route: AudioRoute): Long =
    if (route == AudioRoute.BT) CROSSFADE_GO_NO_GO_OFFSET_BT_MS else CROSSFADE_GO_NO_GO_OFFSET_MS
