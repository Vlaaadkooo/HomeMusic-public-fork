package com.eddyizm.tempus.equalizer

import android.content.Context

/**
 * Equalizer controls used by the UI and the service.
 *
 * Backends keep their state without an audio session id, so one instance
 * controls one session. [CompositeEqualizerManager] fans controls out to the
 * primary session and any additional sessions (the crossfade tail).
 */
open class EqualizerManager(
    private var backend: EqualizerBackend,
    private var context: Context
) {

    open fun attach(audioSessionId: Int): Boolean {
        return backend.attach(audioSessionId, context.applicationContext)
    }

    open fun release(audioSessionId: Int) {
        backend.release(audioSessionId, context.applicationContext)
    }

    open fun setBandLevel(band: Short, level: Short) = backend.setBandLevel(band, level)
    open fun getNumberOfBands(): Short = backend.getNumberOfBands()
    open fun getBandLevelRange(): ShortArray? = backend.getBandLevelRange()
    open fun getCenterFreq(band: Short): Int? = backend.getCenterFreq(band)
    open fun getBandLevel(band: Short): Short? = backend.getBandLevel(band)
    open fun setEnabled(enabled: Boolean) = backend.setEnabled(enabled)
}

/**
 * Facade returned to EqualizerFragment. The primary session lives on this
 * manager itself; controls are also applied to every additional session
 * registered through [addSession]. Reads come from the primary session.
 */
class CompositeEqualizerManager(
    backend: EqualizerBackend,
    context: Context
) : EqualizerManager(backend, context) {

    private val additionalSessions = mutableListOf<EqualizerManager>()

    fun addSession(manager: EqualizerManager) {
        if (manager !== this && manager !in additionalSessions) {
            additionalSessions.add(manager)
        }
    }

    fun removeSession(manager: EqualizerManager) {
        additionalSessions.remove(manager)
    }

    override fun setBandLevel(band: Short, level: Short) {
        super.setBandLevel(band, level)
        additionalSessions.forEach { it.setBandLevel(band, level) }
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        additionalSessions.forEach { it.setEnabled(enabled) }
    }
}
