package moe.ouom.neriplayer.ui.screen.tab.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import moe.ouom.neriplayer.ui.screen.playlist.KUGOU_DAILY_ID
import moe.ouom.neriplayer.ui.screen.playlist.partnerReadError
import moe.ouom.neriplayer.ui.screen.playlist.rememberPartnerCatalog

@Composable
internal fun CustomMusicLibraryPage(
    platform: String,
    listState: LazyListState,
    offlineMode: Boolean,
    onClick: (PlaylistSummary) -> Unit
) {
    val provider = requireNotNull(PartnerMusicPlatform.channel(platform))
    val catalog = rememberPartnerCatalog(provider)
    val context = LocalContext.current
    val daily = if (provider == PartnerMusicPlatform.KUGOU && !offlineMode) PlaylistSummary(
        KUGOU_DAILY_ID, stringResource(R.string.kugou_daily_songs), "", 0L, 0, platform, catalog.account
    ) else null
    val emptyAccount = stringResource(R.string.partner_sync_empty_account)
    var retry by remember(platform) { mutableIntStateOf(0) }
    var playlists by remember(catalog, offlineMode) { mutableStateOf<List<PlaylistSummary>>(emptyList()) }
    var loading by remember(catalog, offlineMode) { mutableStateOf(!offlineMode) }
    var error by remember(catalog, offlineMode) { mutableStateOf<String?>(null) }
    LaunchedEffect(catalog, offlineMode, retry) {
        playlists = emptyList()
        error = null
        if (offlineMode) { loading = false; return@LaunchedEffect }
        loading = true
        try {
            playlists = if (catalog.hasSavedAccount) {
                catalog.lists().map {
                    PlaylistSummary(it.id, it.title, it.cover.orEmpty(), 0, it.count, platform, catalog.account)
                }.also { if (it.isEmpty()) error = emptyAccount }
            } else when (platform) {
                "qq" -> {
                    val api = AppContainer.qqMusicApi
                    api.getHotPlaylists().map {
                        PlaylistSummary(it.dissId, it.title, it.picUrl.orEmpty(), it.listenCount, it.songCount, source = platform)
                    }
                }
                "kugou" -> {
                    val api = AppContainer.kugouApi
                    api.getHotPlaylists().map {
                        PlaylistSummary(it.specialId, it.title, it.picUrl.orEmpty(), it.listenCount, it.songCount, source = platform)
                    }
                }
                else -> {
                    val api = AppContainer.kuwoApi
                    api.getHotPlaylists().map {
                        PlaylistSummary(it.playlistId, it.title, it.picUrl.orEmpty(), it.listenCount, it.songCount, source = platform)
                    }
                }
            }.distinctBy { it.id }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = context.partnerReadError(failure)
        } finally { loading = false }
    }
    CustomMusicLibraryContent(playlists, listState, loading, error, offlineMode, { retry++ }, onClick,
        daily = daily, accountLibrary = catalog.hasSavedAccount)
}

/** Use the same artwork, typography, hit area and spacing as the official remote library. */
@Composable
internal fun CustomMusicLibraryContent(
    playlists: List<PlaylistSummary>,
    listState: LazyListState,
    loading: Boolean,
    error: String?,
    offlineMode: Boolean,
    onRetry: () -> Unit,
    onClick: (PlaylistSummary) -> Unit,
    daily: PlaylistSummary? = null,
    accountLibrary: Boolean? = null
) {
    val context = LocalContext.current
    val shape = neriRoundedShape(12.dp)
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag("custom-music-library"),
        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp,
            bottom = 8.dp + LocalMiniPlayerHeight.current),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (daily != null && !offlineMode) item(key = "kugou:daily") {
            ListItem(
                headlineContent = { Text(daily.name) },
                leadingContent = { Icon(Icons.Outlined.CalendarToday, null, tint = MaterialTheme.colorScheme.primary) },
                supportingContent = { Text(stringResource(if (accountLibrary == true) R.string.kugou_daily_account
                    else R.string.kugou_daily_guest)) },
                modifier = Modifier.fillMaxWidth().clickable { onClick(daily) }
            )
        }
        if (accountLibrary != null && !offlineMode) item(key = "playlist-heading") {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(if (accountLibrary) R.string.partner_account_lists else R.string.partner_popular_lists),
                    style = MaterialTheme.typography.titleMedium)
                if (error == null && playlists.isNotEmpty()) IconButton(onClick = onRetry, enabled = !loading) {
                    Icon(Icons.Outlined.Refresh, stringResource(R.string.action_refresh))
                }
            }
        }
        if (loading) item {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        if (error != null || offlineMode || (!loading && playlists.isEmpty())) item {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(error ?: stringResource(if (offlineMode) R.string.qq_playlist_offline_unavailable
                    else R.string.qq_playlist_empty))
                if (!offlineMode) TextButton(onClick = onRetry) { Text(stringResource(R.string.action_refresh)) }
            }
        }
        items(playlists, key = { "${it.source}:${it.id}" }) { playlist ->
            NeteasePlaylistRow(playlist = playlist, cardShape = shape, context = context,
                onClick = { if (!offlineMode) onClick(playlist) }, offlineMode = offlineMode)
        }
    }
}
