package com.eddyizm.tempus.homemusic

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class SheetThemeTest {
    @Test
    fun the_amoled_sheet_overlay_does_not_tint_every_view_in_the_sheet() {
        // A backgroundTint in a theme reaches every view in the sheet: the ♥ toggle, drawn as its
        // background, turned black on black in the track and album menus.
        val styles = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/values-night/styles.xml")).getElementsByTagName("style")
        val overlay = (0 until styles.length).map { styles.item(it) as Element }
            .single { it.getAttribute("name") == "ThemeOverlay.App.BottomSheetDialog.Amoled" }
        val items = overlay.getElementsByTagName("item")
        val names = (0 until items.length).map { (items.item(it) as Element).getAttribute("name") }

        assertTrue("colorSurface" in names)
        assertFalse("backgroundTint" in names)
        assertFalse("android:backgroundTint" in names)
        // A theme-level android:background leaks into TextViews inside the sheet.
        assertFalse("android:background" in names)
    }

    @Test
    fun the_amoled_bottom_sheet_style_still_paints_the_sheet_black() {
        val styles = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/values-night/styles.xml")).getElementsByTagName("style")
        val bottomSheet = (0 until styles.length).map { styles.item(it) as Element }
            .single { it.getAttribute("name") == "Widget.App.BottomSheet.Amoled" }
        val items = bottomSheet.getElementsByTagName("item")
        val values = (0 until items.length).map { items.item(it) as Element }
            .associate { it.getAttribute("name") to it.textContent.trim() }

        assertEquals("@color/md_theme_amoled_surface_override", values["android:background"])
        assertEquals("@color/md_theme_amoled_surface_override", values["backgroundTint"])
    }

    @Test
    fun amoled_app_backdrop_resolves_to_pure_black() {
        val styles = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/values-night/styles.xml")).getElementsByTagName("style")
        val surfacesOnly = (0 until styles.length).map { styles.item(it) as Element }
            .single { it.getAttribute("name") == "AppTheme.Amoled.SurfacesOnly" }
        val items = surfacesOnly.getElementsByTagName("item")
        val values = (0 until items.length).map { items.item(it) as Element }
            .associate { it.getAttribute("name") to it.textContent.trim() }

        assertEquals("@color/md_theme_amoled_surface_override", values["colorSurface"])
        assertEquals("@color/md_theme_amoled_surface_override", values["android:colorBackground"])

        val colors = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/values/colors.xml")).getElementsByTagName("color")
        val override = (0 until colors.length).map { colors.item(it) as Element }
            .single { it.getAttribute("name") == "md_theme_amoled_surface_override" }
        assertEquals("#000000", override.textContent.trim())
    }

    @Test
    fun light_dark_and_amoled_themes_resolve_the_expected_app_backdrop_surface() {
        fun styleItems(path: String, styleName: String): Map<String, String> {
            val styles = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File(path)).getElementsByTagName("style")
            val style = (0 until styles.length).map { styles.item(it) as Element }
                .single { it.getAttribute("name") == styleName }
            val items = style.getElementsByTagName("item")
            return (0 until items.length).map { items.item(it) as Element }
                .associate { it.getAttribute("name") to it.textContent.trim() }
        }

        fun colorValue(path: String, name: String): String {
            val colors = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File(path)).getElementsByTagName("color")
            return (0 until colors.length).map { colors.item(it) as Element }
                .single { it.getAttribute("name") == name }.textContent.trim()
        }

        val light = styleItems("src/main/res/values/styles.xml", "AppTheme")
        assertEquals("@color/md_theme_light_surface", light["colorSurface"])
        assertEquals("@color/md_theme_light_background", light["android:colorBackground"])
        assertEquals("#FFFBFE", colorValue("src/main/res/values/colors.xml", "md_theme_light_surface"))
        assertEquals("#FFFBFE", colorValue("src/main/res/values/colors.xml", "md_theme_light_background"))

        val dark = styleItems("src/main/res/values-night/styles.xml", "AppTheme")
        assertEquals("@color/md_theme_dark_surface", dark["colorSurface"])
        assertEquals("@color/md_theme_dark_background", dark["android:colorBackground"])
        assertEquals("#1C1B1F", colorValue("src/main/res/values/colors.xml", "md_theme_dark_surface"))
        assertEquals("#1C1B1F", colorValue("src/main/res/values/colors.xml", "md_theme_dark_background"))

        val amoled = styleItems("src/main/res/values-night/styles.xml", "AppTheme.Amoled.SurfacesOnly")
        assertEquals("@color/md_theme_amoled_surface_override", amoled["colorSurface"])
        assertEquals("@color/md_theme_amoled_surface_override", amoled["android:colorBackground"])
        assertEquals("#000000", colorValue("src/main/res/values/colors.xml", "md_theme_amoled_surface_override"))
    }
}
