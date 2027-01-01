package io.github.mouse233.localsendkotlin.settings

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mouse233.localsendkotlin.model.FavoriteDevice
import io.github.mouse233.localsendkotlin.model.RemoteDevice
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppSettingsTest {
    private lateinit var preferences: android.content.SharedPreferences

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        preferences = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
    }

    @After
    fun tearDown() {
        preferences.edit().clear().commit()
    }

    @Test
    fun screenAwakeIsDisabledByDefault() {
        assertFalse(AppSettings(InstrumentationRegistry.getInstrumentation().targetContext).keepScreenAwakeDuringTransfer())
    }

    @Test
    fun screenAwakeSettingPersists() {
        val settings = AppSettings(InstrumentationRegistry.getInstrumentation().targetContext)
        settings.setKeepScreenAwakeDuringTransfer(true)
        assertTrue(settings.keepScreenAwakeDuringTransfer())
    }

    @Test
    fun transferHistoryRetentionDefaultsToServiceOnlyAndPersistsSelection() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(TransferHistoryRetention.SERVICE_ONLY, AppSettings(context).transferHistoryRetention())
        AppSettings(context).setTransferHistoryRetention(TransferHistoryRetention.ONE_HOUR)
        assertEquals(TransferHistoryRetention.ONE_HOUR, AppSettings(context).transferHistoryRetention())
        AppSettings(context).setTransferHistoryRetention(TransferHistoryRetention.SERVICE_ONLY)
        assertEquals(TransferHistoryRetention.SERVICE_ONLY, AppSettings(context).transferHistoryRetention())
    }

    @Test
    fun themeColorSettingPersists() {
        val settings = AppSettings(InstrumentationRegistry.getInstrumentation().targetContext)
        settings.setThemeColor(ThemeColorPreset.PURPLE.id)
        org.junit.Assert.assertEquals(ThemeColorPreset.PURPLE.id, settings.themeColor())
    }

    @Test
    fun themeColorDefaultsToBlueGrey() {
        org.junit.Assert.assertEquals(
            ThemeColorPreset.BLUE_GREY.id,
            AppSettings(InstrumentationRegistry.getInstrumentation().targetContext).themeColor()
        )
    }

    @Test
    fun darkModeDefaultsToFollowSystem() {
        org.junit.Assert.assertEquals(
            DarkModePreference.FOLLOW_SYSTEM.id,
            AppSettings(InstrumentationRegistry.getInstrumentation().targetContext).darkMode()
        )
    }

    @Test
    fun darkModeSettingPersists() {
        val settings = AppSettings(InstrumentationRegistry.getInstrumentation().targetContext)
        settings.setDarkMode(DarkModePreference.ENABLED.id)
        org.junit.Assert.assertEquals(DarkModePreference.ENABLED.id, settings.darkMode())
    }

    @Test
    fun favoriteAutoSaveSettingPersists() {
        val settings = AppSettings(InstrumentationRegistry.getInstrumentation().targetContext)
        settings.setAutoSaveFavoriteReceivedFiles(true)
        assertTrue(settings.autoSaveFavoriteReceivedFiles())
    }

    @Test
    fun legacyFavoritesKeepTheirIdentityAndCustomAliasAfterEditing() {
        val legacy = """
            [
              {"fingerprint":"ABC123","alias":"旧设备","address":"192.168.1.10","port":53317,"protocol":"https","customAlias":true},
              {"fingerprint":"DEF456","alias":"Peer","address":"192.168.1.20","port":53318,"protocol":"http"}
            ]
        """.trimIndent()
        preferences.edit().putString("favorite_devices", legacy).commit()
        val settings = AppSettings(InstrumentationRegistry.getInstrumentation().targetContext)
        val saved = settings.favoriteDevices()
        assertEquals(FavoriteDevice("ABC123", "旧设备", "192.168.1.10", 53317, "https", true), saved.first())
        assertEquals(FavoriteDevice("DEF456", "Peer", "192.168.1.20", 53318, "http"), saved.last())
        assertEquals(listOf("ABC123"), settings.httpsFavoriteFingerprints())

        assertTrue(settings.updateFavorite(saved.first(), "新名称", "192.168.1.10", 53317))
        val rewritten = JSONArray(preferences.getString("favorite_devices", null))
        assertEquals(2, rewritten.length())
        assertEquals("新名称", rewritten.getJSONObject(0).getString("alias"))
        assertEquals("ABC123", rewritten.getJSONObject(0).getString("fingerprint"))
        assertFalse(rewritten.getJSONObject(1).getBoolean("customAlias"))
    }

    @Test
    fun favoriteCanBeEditedAndRemovedByFingerprint() {
        val settings = AppSettings(InstrumentationRegistry.getInstrumentation().targetContext)
        val device = RemoteDevice("Original", "Android", "mobile", "ABC123", "192.168.1.10", 53317, "https", true)

        assertTrue(settings.toggleFavorite(device))
        val favorite = settings.favoriteDevices().single()
        assertTrue(settings.updateFavorite(favorite, "Saved name", "192.168.1.20", 53318))
        assertEquals("Saved name", settings.favoriteDevices().single().alias)
        assertEquals("192.168.1.20", settings.favoriteDevices().single().address)
        assertEquals(53318, settings.favoriteDevices().single().port)
        assertTrue(settings.removeFavorite("abc123"))
        assertTrue(settings.favoriteDevices().isEmpty())
    }
}
