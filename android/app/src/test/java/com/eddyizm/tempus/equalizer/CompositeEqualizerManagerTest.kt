package com.eddyizm.tempus.equalizer

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class CompositeEqualizerManagerTest {

    private class FakeBackend : EqualizerBackend {
        val attachedSessions = mutableListOf<Int>()
        val releasedSessions = mutableListOf<Int>()
        val bandLevels = mutableListOf<Pair<Short, Short>>()
        var enabled: Boolean? = null
        var enabledCalls = 0

        override fun attach(audioSessionId: Int, context: Context): Boolean {
            attachedSessions.add(audioSessionId)
            return audioSessionId > 0
        }

        override fun release(audioSessionId: Int, context: Context) {
            releasedSessions.add(audioSessionId)
        }

        override fun setEnabled(enabled: Boolean) {
            this.enabled = enabled
            enabledCalls++
        }

        override fun getNumberOfBands(): Short = 5

        override fun getBandLevelRange(): ShortArray = shortArrayOf(-1500, 1500)

        override fun getCenterFreq(band: Short): Int = band * 1000

        override fun getBandLevel(band: Short): Short = 0

        override fun setBandLevel(band: Short, level: Short) {
            bandLevels.add(band to level)
        }
    }

    private val context: Context = mock<Context>().also {
        whenever(it.applicationContext).thenReturn(it)
    }
    private val primaryBackend = FakeBackend()
    private val tailBackend = FakeBackend()
    private val facade = CompositeEqualizerManager(primaryBackend, context)
    private val tail = EqualizerManager(tailBackend, context)

    @Test
    fun appliesControlsToPrimaryAndTailSessions() {
        facade.addSession(tail)

        facade.setEnabled(true)
        facade.setBandLevel(2, 300)

        assertEquals(true, primaryBackend.enabled)
        assertEquals(true, tailBackend.enabled)
        assertEquals(listOf<Pair<Short, Short>>(2.toShort() to 300.toShort()), primaryBackend.bandLevels)
        assertEquals(listOf<Pair<Short, Short>>(2.toShort() to 300.toShort()), tailBackend.bandLevels)
    }

    @Test
    fun keepsSessionAttachmentOnTheManagerThatOwnsIt() {
        facade.addSession(tail)

        assertTrue(facade.attach(11))
        assertTrue(tail.attach(22))
        facade.release(11)
        tail.release(22)

        assertEquals(listOf(11), primaryBackend.attachedSessions)
        assertEquals(listOf(22), tailBackend.attachedSessions)
        assertEquals(listOf(11), primaryBackend.releasedSessions)
        assertEquals(listOf(22), tailBackend.releasedSessions)
    }

    @Test
    fun stopsApplyingControlsAfterTailIsRemoved() {
        facade.addSession(tail)
        facade.removeSession(tail)

        facade.setEnabled(false)
        facade.setBandLevel(1, -100)

        assertEquals(false, primaryBackend.enabled)
        assertEquals(null, tailBackend.enabled)
        assertEquals(listOf<Pair<Short, Short>>(1.toShort() to (-100).toShort()), primaryBackend.bandLevels)
        assertTrue(tailBackend.bandLevels.isEmpty())
    }

    @Test
    fun rejectsAttachingTailSessionTwice() {
        facade.addSession(tail)
        facade.addSession(tail)

        facade.setEnabled(true)

        assertEquals(1, tailBackend.enabledCalls)
        assertEquals(true, tailBackend.enabled)
    }
}
