package moe.ouom.neriplayer.ui.screen.tab.library

import android.app.Application
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.screen.playlist.KUGOU_DAILY_ID
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CustomMusicLibraryContentTest {
    @get:Rule val compose = createComposeRule()

    @Test fun officialPlaylistRowsKeepClicksAndMetadataInBothThemes() {
        val style = mutableStateOf(UiStyle.Clean)
        val playlist = PlaylistSummary(42L, "A playlist", "", 1234, 12, source = "qq")
        var opened: PlaylistSummary? = null
        compose.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", uiStyle = style.value, animateColors = false) {
                Surface {
                    CustomMusicLibraryContent(listOf(playlist), rememberLazyListState(), false, null,
                        false, {}, { opened = it })
                }
            }
        }
        for (theme in listOf(UiStyle.Clean, UiStyle.Material)) {
            compose.runOnIdle { style.value = theme; opened = null }
            compose.onNodeWithText("A playlist").assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(playlist, opened) }
        }
    }

    @Test fun failedLibraryHasReachableRetry() {
        var retries = 0
        compose.setContent {
            Surface {
                CustomMusicLibraryContent(emptyList(), rememberLazyListState(), false, "Connection failed",
                    false, { retries++ }, {})
            }
        }
        compose.onNodeWithText("Connection failed").assertIsDisplayed()
        compose.onNodeWithText("刷新").performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun dailySongsRemainAvailableOnCatalogFailure() {
        val daily = PlaylistSummary(KUGOU_DAILY_ID, "酷狗每日推荐", "", 0, 0, "kugou", "digest")
        var opened: PlaylistSummary? = null
        compose.setContent {
            Surface {
                CustomMusicLibraryContent(emptyList(), rememberLazyListState(), false, "歌单加载失败",
                    false, {}, { opened = it }, daily, accountLibrary = true)
            }
        }
        compose.onNodeWithText("我的歌单").assertIsDisplayed()
        compose.onNodeWithText("热门歌单").assertDoesNotExist()
        compose.onNodeWithText("歌单加载失败").assertIsDisplayed()
        compose.onNodeWithText("酷狗每日推荐").performClick()
        compose.runOnIdle { assertEquals(daily, opened) }
    }

    @Test fun accountLibraryCanBeRefreshedAfterSuccess() {
        var retries = 0
        val list = PlaylistSummary(7L, "Private", "", 0L, 23, "kuwo", "digest")
        compose.setContent {
            Surface {
                CustomMusicLibraryContent(listOf(list), rememberLazyListState(), false, null, false,
                    { retries++ }, {}, accountLibrary = true)
            }
        }
        compose.onNodeWithContentDescription("刷新").performClick()
        compose.onNodeWithText("Private").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, retries) }
    }
}
