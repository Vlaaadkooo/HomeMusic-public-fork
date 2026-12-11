package com.eddyizm.tempus.homemusic

import org.junit.Assert.assertEquals
import org.junit.Test

class HubAddressSummaryTest {
    private val notSet = "Не задан"
    private val used = "Используется сейчас"
    private val now = "Сейчас используется"

    private fun summary(configured: String?, inUse: String?) =
        LocalServers.hubAddressSummary(configured, inUse, notSet, used, now)

    @Test fun anAddressThatIsSetAndNotYetResolvedIsShownAsSet() {
        assertEquals("https://hub.example", summary("https://hub.example", null))
        assertEquals("https://hub.example", summary("https://hub.example", " "))
    }

    @Test fun theAddressInUseIsMarkedWhenItIsTheSetOne() {
        assertEquals("https://hub.example\nИспользуется сейчас", summary("https://hub.example", "https://hub.example"))
    }

    @Test fun theOtherAddressInUseIsNamed() {
        // the home address is set, but the phone reaches the Hub over the public one
        assertEquals("http://192.0.2.10:8080\nСейчас используется: https://hub.example",
            summary("http://192.0.2.10:8080", "https://hub.example"))
    }

    @Test fun anUnsetAddressSaysSoAndNamesTheOneInUse() {
        assertEquals("Не задан", summary(null, null))
        assertEquals("Не задан\nСейчас используется: https://hub.example", summary(null, "https://hub.example"))
    }

    @Test fun theSameAddressWrittenDifferentlyIsStillTheSameAddress() {
        assertEquals("https://hub.example/\nИспользуется сейчас", summary("https://hub.example/", "https://hub.example"))
    }
}
