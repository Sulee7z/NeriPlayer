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
 *
 * File: moe.ouom.neriplayer.ui.screen.playlist/QQMusicPlaylistDetailScreen
 *
 * QQ 音乐歌单详情页。
 */

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.platform.qq.api.QQMusicApi
import moe.ouom.neriplayer.platform.qq.api.toSongItem
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernSongRow

private sealed interface QQPlaylistUiState {
    data object Loading : QQPlaylistUiState
    data class Ready(
        val title: String, val coverUrl: String?, val creator: String?,
        val listenCount: Long, val totalSongCount: Int, val songs: List<SongItem>
    ) : QQPlaylistUiState
    data class Error(val message: String) : QQPlaylistUiState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QQMusicPlaylistDetailScreen(
    playlist: PlaylistSummary,
    onBack: () -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit = { _, _ -> },
    offlineMode: Boolean = false
) {
    val api: QQMusicApi = remember { AppContainer.qqMusicApi }
    val catalog = rememberPartnerCatalog(PartnerMusicPlatform.QQ)
    val changed = stringResource(R.string.partner_sync_changed)
    val readError = stringResource(R.string.partner_sync_read_error)
    var revision by remember(playlist) { mutableIntStateOf(0) }
    val offlineError = stringResource(R.string.qq_playlist_offline_unavailable)
    val state by produceState<QQPlaylistUiState>(
        initialValue = QQPlaylistUiState.Loading,
        key1 = playlist,
        key2 = offlineMode to revision,
        key3 = catalog
    ) {
        value = QQPlaylistUiState.Loading
        value = if (offlineMode) {
            QQPlaylistUiState.Error(offlineError)
        } else if (playlist.partnerAccount != null && (!catalog.signedIn || playlist.partnerAccount != catalog.account)) {
            QQPlaylistUiState.Error(changed)
        } else {
            withContext(Dispatchers.IO) {
                try {
                    if (playlist.partnerAccount != null) {
                        val snapshot = catalog.read(playlist.asPartnerList(PartnerMusicPlatform.QQ))
                        QQPlaylistUiState.Ready(playlist.name, playlist.picUrl, null, playlist.playCount,
                            snapshot.tracks.size, snapshot.tracks.map { it.song })
                    } else {
                        val detail = api.getPlaylistDetail(playlist.id, num = 100)
                        QQPlaylistUiState.Ready(detail.title, detail.coverUrl, detail.creator, detail.listenCount,
                            detail.totalSongCount, detail.songs.map { it.toSongItem() })
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    QQPlaylistUiState.Error(readError)
                }
            }
        }
    }
    val detail = state as? QQPlaylistUiState.Ready
    val songs = detail?.songs.orEmpty()

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets.statusBars,
        topBar = {
            TopAppBar(
                title = { Text(playlist.name) },
                navigationIcon = {
                    HapticIconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                },
                actions = {
                    if (!offlineMode && detail != null) PartnerSyncAction(remote = playlist.asPartnerList(PartnerMusicPlatform.QQ),
                        expectedAccount = playlist.partnerAccount, onApplied = { revision++ })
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
            is QQPlaylistUiState.Loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }

            is QQPlaylistUiState.Error -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = current.message,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 32.dp)
                    )
                }
            }

            is QQPlaylistUiState.Ready -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentPadding = PaddingValues(
                        start = 8.dp,
                        end = 8.dp,
                        top = 8.dp,
                        bottom = 8.dp + LocalMiniPlayerHeight.current
                    )
                ) {
                    item(key = "qq_playlist_header") {
                        QQPlaylistHeader(
                            detail = current,
                            fallbackCoverUrl = playlist.picUrl,
                            offlineMode = offlineMode
                        )
                    }

                    if (songs.isEmpty()) {
                        item(key = "qq_playlist_empty") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(280.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = stringResource(R.string.qq_playlist_empty),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        itemsIndexed(songs, key = { index, song -> "$index|${song.stableKey()}" }) { index, song ->
                            QQPlaylistSongRow(
                                song = song,
                                rank = index + 1,
                                offlineMode = offlineMode,
                                onClick = { onSongClick(songs, index) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QQPlaylistHeader(
    detail: QQPlaylistUiState.Ready,
    fallbackCoverUrl: String,
    offlineMode: Boolean
) {
    val coverUrl = detail.coverUrl?.takeIf { it.isNotBlank() } ?: fallbackCoverUrl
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
                    imageVector = Icons.Outlined.MusicNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = detail.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(6.dp))
            detail.creator?.takeIf { it.isNotBlank() }?.let { creator ->
                Text(
                    text = creator,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
            }
            Text(
                text = stringResource(
                    R.string.qq_playlist_meta,
                    detail.totalSongCount,
                    detail.listenCount
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun QQPlaylistSongRow(
    song: SongItem,
    rank: Int,
    offlineMode: Boolean,
    onClick: () -> Unit
) {
    PlaylistModernSongRow(
        song = song, index = rank - 1, coverUrl = song.coverUrl, offlineMode = offlineMode,
        selectionMode = false, selected = false, current = false, playing = false,
        downloaded = false, downloadPresenceVersion = 0, onClick = onClick,
        onLongClick = {}, onToggleSelection = {}, trailing = {}
    )
}
