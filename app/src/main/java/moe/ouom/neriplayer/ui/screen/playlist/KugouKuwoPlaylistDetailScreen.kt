package moe.ouom.neriplayer.ui.screen.playlist

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 */

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.platform.kugou.api.KugouPlaylistDetail
import moe.ouom.neriplayer.platform.kuwo.api.KuwoPlaylistDetail
import moe.ouom.neriplayer.platform.playlist.toPartnerSong
import moe.ouom.neriplayer.platform.playlist.kugouDailySongs
import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernSongRow

// Real remote playlist IDs must be positive. This route never enters PartnerList or the sync store.
internal const val KUGOU_DAILY_ID = -1L

enum class KugouKuwoPlatform {
    KUGOU,
    KUWO
}

private sealed interface KKPlaylistUiState {
    data object Loading : KKPlaylistUiState
    data class Ready(
        val title: String,
        val coverUrl: String?,
        val songs: List<SongItem>
    ) : KKPlaylistUiState
    data class Error(val message: String) : KKPlaylistUiState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KugouKuwoPlaylistDetailScreen(
    platform: KugouKuwoPlatform,
    playlist: PlaylistSummary,
    onBack: () -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit = { _, _ -> },
    offlineMode: Boolean = false
) {
    val offlineError = stringResource(R.string.qq_playlist_offline_unavailable)
    val provider = if (platform == KugouKuwoPlatform.KUGOU) PartnerMusicPlatform.KUGOU else PartnerMusicPlatform.KUWO
    val catalog = rememberPartnerCatalog(provider)
    val daily = provider == PartnerMusicPlatform.KUGOU && playlist.id == KUGOU_DAILY_ID
    val context = LocalContext.current
    val changed = stringResource(R.string.partner_sync_changed)
    var revision by androidx.compose.runtime.remember(playlist) { androidx.compose.runtime.mutableIntStateOf(0) }
    val state by produceState<KKPlaylistUiState>(
        initialValue = KKPlaylistUiState.Loading,
        key1 = playlist,
        key2 = catalog,
        key3 = offlineMode to revision
    ) {
        value = KKPlaylistUiState.Loading
        value = if (offlineMode) {
            KKPlaylistUiState.Error(offlineError)
        } else if (playlist.partnerAccount != null && (playlist.partnerAccount != catalog.account || !daily && !catalog.signedIn)) {
            KKPlaylistUiState.Error(changed)
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    if (daily) {
                        val tracks = catalog.kugouDailySongs()
                        return@runCatching KKPlaylistUiState.Ready(playlist.name, tracks.firstOrNull()?.coverUrl, tracks)
                    }
                    if (playlist.partnerAccount != null) {
                        val snapshot = catalog.read(playlist.asPartnerList(provider))
                        return@runCatching KKPlaylistUiState.Ready(playlist.name, playlist.picUrl, snapshot.tracks.map { it.song })
                    }
                    when (platform) {
                        KugouKuwoPlatform.KUGOU -> {
                            val detail: KugouPlaylistDetail =
                                AppContainer.kugouApi.getPlaylistDetail(playlist.id)
                            KKPlaylistUiState.Ready(
                                title = detail.title,
                                coverUrl = detail.coverUrl,
                                songs = detail.songs.map { it.toPartnerSong(detail.coverUrl) }
                            )
                        }

                        KugouKuwoPlatform.KUWO -> {
                            val detail: KuwoPlaylistDetail =
                                AppContainer.kuwoApi.getPlaylistDetail(playlist.id)
                            KKPlaylistUiState.Ready(
                                title = detail.title,
                                coverUrl = detail.coverUrl,
                                songs = detail.songs.map { it.toPartnerSong(detail.coverUrl) }
                            )
                        }
                    }
                }.fold(
                    onSuccess = { it },
                    onFailure = {
                        if (it is kotlinx.coroutines.CancellationException) throw it
                        KKPlaylistUiState.Error(context.partnerReadError(it))
                    }
                )
            }
        }
    }
    val ready = state as? KKPlaylistUiState.Ready
    val songs = ready?.songs.orEmpty()

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets.statusBars,
        topBar = {
            TopAppBar(
                title = { Text(ready?.title ?: playlist.name) },
                navigationIcon = {
                    HapticIconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                },
                actions = {
                    if (!offlineMode && ready != null) {
                        if (daily) HapticIconButton(onClick = { revision++ }) {
                            Icon(Icons.Outlined.Refresh, stringResource(R.string.recommend_refresh))
                        } else PartnerSyncAction(remote = playlist.asPartnerList(provider),
                            expectedAccount = playlist.partnerAccount, onApplied = { revision++ })
                    }
                    HapticIconButton(
                        enabled = songs.isNotEmpty(),
                        onClick = { onSongClick(songs, 0) }
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.PlaylistPlay,
                            contentDescription = stringResource(R.string.cd_play_all)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        when (val current = state) {
            is KKPlaylistUiState.Loading -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }

            is KKPlaylistUiState.Error -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(current.message, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 32.dp))
                        if (!offlineMode) TextButton(onClick = { revision++ }) { Text(stringResource(R.string.action_refresh)) }
                    }
                }
            }

            is KKPlaylistUiState.Ready -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(
                        start = 8.dp,
                        end = 8.dp,
                        top = 8.dp,
                        bottom = 8.dp + LocalMiniPlayerHeight.current
                    )
                ) {
                    item(key = "kk_playlist_header") {
                        KKPlaylistHeader(
                            title = current.title,
                            coverUrl = current.coverUrl ?: playlist.picUrl,
                            offlineMode = offlineMode
                        )
                    }

                    if (songs.isEmpty()) {
                        item(key = "kk_playlist_empty") {
                            Box(
                                modifier = Modifier.fillMaxWidth().height(280.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = stringResource(R.string.qq_playlist_empty),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        itemsIndexed(
                            songs,
                            key = { index, song -> "$index|${song.stableKey()}" }
                        ) { index, song ->
                            PlaylistModernSongRow(
                                song = song, index = index, coverUrl = song.coverUrl,
                                offlineMode = offlineMode, selectionMode = false, selected = false,
                                current = false, playing = false, downloaded = false,
                                downloadPresenceVersion = 0, onClick = { onSongClick(songs, index) },
                                onLongClick = {}, onToggleSelection = {}, trailing = {}
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KKPlaylistHeader(
    title: String,
    coverUrl: String,
    offlineMode: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(neriRoundedShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
            contentAlignment = Alignment.Center
        ) {
            if (coverUrl.isNotBlank() && !offlineMode) {
                AsyncImage(
                    model = coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    Icons.Outlined.MusicNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(40.dp)
                )
            }
        }
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
