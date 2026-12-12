package moe.ouom.neriplayer.data.settings

import moe.ouom.neriplayer.data.settings.generated.AutoSettingsBackupKeys
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsSections
import moe.ouom.neriplayer.ksp.annotations.SettingUiType
import moe.ouom.neriplayer.ksp.annotations.SettingValueType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import kotlinx.coroutines.test.runTest

class PlayHistorySyncSettingTest {
    @Test
    fun `merging history switches preserves enabled state and removes legacy preference`() = runTest {
        val old = booleanPreferencesKey("netease_scrobble_enabled")
        val current = booleanPreferencesKey("netease_play_history_sync_enabled")
        val hearts = booleanPreferencesKey("netease_auto_sync_like_enabled")
        for (oldValue in listOf(false, true)) for (currentValue in listOf(false, true)) {
            val before = preferencesOf(old to oldValue, current to currentValue, hearts to true)
            assertTrue(NeteaseHistorySyncMigration.shouldMigrate(before))
            val after = NeteaseHistorySyncMigration.migrate(before)
            assertEquals(oldValue || currentValue, after[current])
            assertEquals(true, after[hearts])
            assertFalse(after.contains(old))
            assertFalse(NeteaseHistorySyncMigration.shouldMigrate(after))
        }
    }

    @Test
    fun `legacy history switch is excluded from generated UI`() {
        assertEquals(null, AutoSettingsMetadata.setting("netease_scrobble_enabled"))
    }

    @Test
    fun `platform play history sync switches are opt in and exportable`() {
        listOf(
            AutoSettingsSchema.playback.neteasePlayHistorySyncEnabled,
            AutoSettingsSchema.playback.biliPlayHistorySyncEnabled
        ).forEach { setting ->
            val metadata = AutoSettingsMetadata.setting(setting.key)

            assertFalse("${setting.key} must default to off", setting.defaultValue)
            assertEquals(SettingValueType.Boolean, metadata?.valueType)
            assertEquals(SettingUiType.Custom, metadata?.ui)
            assertEquals(AutoSettingsSections.playback, metadata?.section)
            assertTrue(AutoSettingsBackupKeys.booleanKeys.any { it.name == setting.key })
        }
    }
}
