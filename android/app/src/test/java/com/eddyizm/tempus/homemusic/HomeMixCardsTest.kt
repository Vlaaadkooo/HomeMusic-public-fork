package com.eddyizm.tempus.homemusic

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeMixCardsTest {
    @Test
    fun aConnectedAndReachableServerOpensTheMixFromTheServer() {
        assertFalse(HomeMixCards.shouldOpenLocally(connected = true, serverOffline = false))
    }

    @Test
    fun noNetworkOpensTheMixFromThePhone() {
        assertTrue(HomeMixCards.shouldOpenLocally(connected = false, serverOffline = false))
        assertTrue(HomeMixCards.shouldOpenLocally(connected = false, serverOffline = true))
    }

    @Test
    fun aServerThatDoesNotAnswerOrIsChosenOfflineOpensTheMixFromThePhone() {
        assertTrue(HomeMixCards.shouldOpenLocally(connected = true, serverOffline = true))
    }
}
