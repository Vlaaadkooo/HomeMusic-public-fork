package com.eddyizm.tempus.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MappingUtilDurationTest {

    @Test
    fun subsonicSecondsBecomeMediaMetadataMilliseconds() {
        assertEquals(61000L, MappingUtil.durationMsOf(61))
        assertEquals(1000L, MappingUtil.durationMsOf(1))
    }

    @Test
    fun unknownOrEmptyDurationStaysUnset() {
        assertNull(MappingUtil.durationMsOf(null))
        assertNull(MappingUtil.durationMsOf(0))
        assertNull(MappingUtil.durationMsOf(-3))
    }
}
