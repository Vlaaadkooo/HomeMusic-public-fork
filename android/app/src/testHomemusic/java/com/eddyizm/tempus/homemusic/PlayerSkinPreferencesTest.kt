package com.eddyizm.tempus.homemusic

import android.content.SharedPreferences
import com.eddyizm.tempus.App
import com.eddyizm.tempus.util.Preferences
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class PlayerSkinPreferencesTest {
    @Test
    fun defaultPlayerSkinIsClassic() {
        val app = mock<App>()
        val prefs = mock<SharedPreferences>()
        whenever(app.preferences).thenReturn(prefs)
        whenever(prefs.getString(Preferences.PLAYER_SKIN, Preferences.PLAYER_SKIN_CLASSIC))
            .thenReturn(Preferences.PLAYER_SKIN_CLASSIC)

        mockStatic(App::class.java).use { appStatic ->
            appStatic.`when`<App> { App.getInstance() }.thenReturn(app)
            assertEquals(Preferences.PLAYER_SKIN_CLASSIC, Preferences.getPlayerSkin())
        }
    }

    @Test
    fun playerSkinRoundTripsThroughPreferences() {
        val app = mock<App>()
        val prefs = mock<SharedPreferences>()
        val editor = mock<SharedPreferences.Editor>()
        var stored: String? = null
        whenever(app.preferences).thenReturn(prefs)
        whenever(prefs.getString(eq(Preferences.PLAYER_SKIN), anyOrNull()))
            .thenAnswer { stored ?: Preferences.PLAYER_SKIN_CLASSIC }
        whenever(prefs.edit()).thenReturn(editor)
        whenever(editor.putString(eq(Preferences.PLAYER_SKIN), anyOrNull())).thenAnswer { invocation ->
            stored = invocation.getArgument(1)
            editor
        }

        mockStatic(App::class.java).use { appStatic ->
            appStatic.`when`<App> { App.getInstance() }.thenReturn(app)
            Preferences.setPlayerSkin(Preferences.PLAYER_SKIN_YANDEX)
            assertEquals(Preferences.PLAYER_SKIN_YANDEX, Preferences.getPlayerSkin())

            Preferences.setPlayerSkin(null)
            assertEquals(Preferences.PLAYER_SKIN_CLASSIC, Preferences.getPlayerSkin())
        }
    }
}
