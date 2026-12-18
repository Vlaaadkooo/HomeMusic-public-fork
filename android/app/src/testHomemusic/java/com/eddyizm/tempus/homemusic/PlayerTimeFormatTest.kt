package com.eddyizm.tempus.homemusic

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerTimeFormatTest {
    @Test
    fun dropsLeadingZeroFromMinutes() {
        assertEquals("0:00", formatYandexTime("00:00").toString())
        assertEquals("0:08", formatYandexTime("00:08").toString())
        assertEquals("3:03", formatYandexTime("03:03").toString())
        assertEquals("12:34", formatYandexTime("12:34").toString())
        assertEquals("-0:08", formatYandexTime("-00:08").toString())
    }

    @Test
    fun keepsHoursWhenDurationReachesAnHour() {
        assertEquals("1:02:03", formatYandexTime("01:02:03").toString())
        assertEquals("1:02:03", formatYandexTime("1:02:03").toString())
        assertEquals("10:02:03", formatYandexTime("10:02:03").toString())
    }

    @Test
    fun leavesUnexpectedInputUntouched() {
        assertEquals("", formatYandexTime(null).toString())
        assertEquals("0:00", formatYandexTime("0:00").toString())
        assertEquals("soon", formatYandexTime("soon").toString())
    }
}
