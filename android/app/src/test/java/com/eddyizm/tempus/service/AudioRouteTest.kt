package com.eddyizm.tempus.service

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioRouteTest {

    @Test
    fun bluetoothA2dpIsBtWithRaisedThreshold() {
        val route = audioRouteForDeviceTypes(listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))

        assertEquals(AudioRoute.BT, route)
        assertEquals("bt", route.logLabel)
        assertEquals(50L, goNoGoThresholdMs(route))
    }

    @Test
    fun bluetoothScoAndBleHeadsetAreBt() {
        assertEquals(
            AudioRoute.BT,
            audioRouteForDeviceTypes(listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)),
        )
        assertEquals(
            AudioRoute.BT,
            audioRouteForDeviceTypes(listOf(AudioDeviceInfo.TYPE_BLE_HEADSET)),
        )
    }

    @Test
    fun wiredHeadphonesAreWiredWithBaseThreshold() {
        val route = audioRouteForDeviceTypes(listOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))

        assertEquals(AudioRoute.WIRED, route)
        assertEquals("wired", route.logLabel)
        assertEquals(30L, goNoGoThresholdMs(route))
    }

    @Test
    fun builtinSpeakerIsSpeakerWithBaseThreshold() {
        val route = audioRouteForDeviceTypes(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))

        assertEquals(AudioRoute.SPEAKER, route)
        assertEquals("speaker", route.logLabel)
        assertEquals(30L, goNoGoThresholdMs(route))
    }

    @Test
    fun bluetoothWinsOverSpeakerAndWired() {
        val route = audioRouteForDeviceTypes(
            listOf(
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            ),
        )

        assertEquals(AudioRoute.BT, route)
    }

    @Test
    fun emptyOrUnknownDevicesFallBackToSpeaker() {
        assertEquals(AudioRoute.SPEAKER, audioRouteForDeviceTypes(emptyList()))
        assertEquals(AudioRoute.SPEAKER, audioRouteForDeviceTypes(listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)))
    }
}
