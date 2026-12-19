package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.local.playlist.PartnerSyncPreview
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.platform.playlist.PartnerList
import moe.ouom.neriplayer.platform.playlist.PartnerSnapshot
import moe.ouom.neriplayer.platform.playlist.PartnerTrack
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PartnerSyncDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun localChooserCanCancel() {
        compose.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", uiStyle = UiStyle.Clean, animateColors = false) {
                Surface { PartnerSyncAction(localId = 17L) }
            }
        }
        compose.onNodeWithContentDescription("同步歌单").performClick()
        for (label in listOf("酷狗音乐", "酷我音乐", "QQ 音乐")) compose.onNodeWithText(label).assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("选择同步平台").assertDoesNotExist()
    }

    @Test fun reviewRequiresRemovalOptIn() {
        val plan = mock(PartnerSyncPreview::class.java)
        val target = PartnerList(PartnerMusicPlatform.KUWO, 7L, "云端", writable = true)
        val item = SongItem(1, "Track", "Singer", "Kuwo", 0, 120000, null, channelId = "kuwo", audioId = "123")
        val track = PartnerTrack(item)
        `when`(plan.remote).thenReturn(PartnerSnapshot(target, listOf(track), true))
        `when`(plan.local).thenReturn(LocalPlaylist(3, "本地副本"))
        `when`(plan.removeRemote).thenReturn(listOf(track))
        `when`(plan.download).thenReturn(listOf(PartnerTrack(item.copy(name = "Added", audioId = "456"))))
        val remove = mutableStateOf(false)
        compose.setContent { Surface { PartnerSyncReview(plan, remove.value) { remove.value = it } } }
        compose.onNodeWithText("平台：云端\n本地：本地副本").assertIsDisplayed()
        compose.onNodeWithText("添加到本地：1 首").assertIsDisplayed()
        compose.onNodeWithText("可从平台歌单移除：1 首").assertIsDisplayed()
        compose.onNode(isToggleable()).assertIsOff().performClick().assertIsOn().performClick().assertIsOff()
    }
}
