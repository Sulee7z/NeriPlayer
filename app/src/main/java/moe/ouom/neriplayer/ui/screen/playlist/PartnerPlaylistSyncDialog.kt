package moe.ouom.neriplayer.ui.screen.playlist

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.PartnerPlaylistSync
import moe.ouom.neriplayer.data.local.playlist.PartnerSyncPreferences
import moe.ouom.neriplayer.data.local.playlist.PartnerSyncPreview
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.platform.playlist.PartnerList
import moe.ouom.neriplayer.platform.playlist.PartnerPlaylists
import moe.ouom.neriplayer.platform.playlist.PlaylistIssue
import moe.ouom.neriplayer.platform.playlist.PlaylistSyncException
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary

private fun PartnerMusicPlatform.cookies() = when (this) {
    PartnerMusicPlatform.KUGOU -> AppContainer.kugouCookieRepo.cookieFlow
    PartnerMusicPlatform.KUWO -> AppContainer.kuwoCookieRepo.cookieFlow
    PartnerMusicPlatform.QQ -> AppContainer.qqCookieRepo.cookieFlow
}

internal fun partnerCatalog(platform: PartnerMusicPlatform): PartnerPlaylists {
    val cookies = platform.cookies()
    return PartnerPlaylists(platform, AppContainer.sharedOkHttpClient) { cookies.value }
}

@Composable
internal fun rememberPartnerCatalog(platform: PartnerMusicPlatform): PartnerPlaylists {
    val cookies by remember(platform) { platform.cookies() }.collectAsStateWithLifecycle()
    return remember(platform, cookies) { partnerCatalog(platform) }
}

internal fun PlaylistSummary.asPartnerList(platform: PartnerMusicPlatform) = PartnerList(
    platform, id, name.ifBlank { platform.channel }, picUrl, trackCount,
    cloud = platform == PartnerMusicPlatform.KUGOU && partnerAccount != null
)

private fun PartnerMusicPlatform.title() = when (this) {
    PartnerMusicPlatform.QQ -> R.string.settings_qq_music
    PartnerMusicPlatform.KUGOU -> R.string.platform_kugou
    PartnerMusicPlatform.KUWO -> R.string.platform_kuwo
}

internal fun Context.partnerReadError(failure: Throwable): String {
    val error = failure as? PlaylistSyncException
    return when (error?.issue) {
        PlaylistIssue.LOGIN -> getString(R.string.partner_account_relogin)
        PlaylistIssue.CHANGED -> getString(R.string.partner_sync_changed)
        PlaylistIssue.NETWORK -> getString(R.string.player_playback_network_error)
        PlaylistIssue.FORMAT, PlaylistIssue.INCOMPLETE -> getString(R.string.partner_catalog_format_error)
        PlaylistIssue.REJECTED -> error.serviceCode?.let { getString(R.string.partner_catalog_rejected, it) }
            ?: getString(R.string.partner_sync_read_error)
        else -> getString(R.string.partner_sync_read_error)
    }
}

@Composable
internal fun PartnerSyncAction(
    remote: PartnerList? = null,
    localId: Long? = null,
    expectedAccount: String? = null,
    onApplied: () -> Unit = {}
) {
    var open by remember(remote, localId, expectedAccount) { mutableStateOf(false) }
    HapticIconButton(onClick = { open = true }) {
        Icon(Icons.Outlined.Sync, contentDescription = stringResource(R.string.partner_sync_title))
    }
    if (!open) return
    var selected by remember { mutableStateOf(remote?.platform) }
    val provider = selected
    if (provider == null) {
        DensityScaledAlertDialog(onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.partner_sync_choose_platform)) },
            text = { Column { PartnerMusicPlatform.entries.forEach { item ->
                TextButton(onClick = { selected = item }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(item.title())) }
            } } },
            confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.action_cancel)) } })
    } else {
        val catalog = rememberPartnerCatalog(provider)
        androidx.compose.runtime.key(catalog) {
            PartnerSyncDialog(catalog, remote, localId, expectedAccount, { open = false }, onApplied)
        }
    }
}

private sealed interface SyncStep {
    data object Loading : SyncStep
    data class ChooseRemote(val options: List<PartnerList>, val linked: Set<String>) : SyncStep
    data class ChooseLocal(val target: PartnerList, val options: List<LocalPlaylist>, val linked: Long?) : SyncStep
    data class Unlink(val target: PartnerList, val id: Long) : SyncStep
    data class Review(val plan: PartnerSyncPreview) : SyncStep
    data object Saving : SyncStep
    data class Message(val text: Int, val detail: String = "") : SyncStep
}

private fun syncFailure(error: Exception, writing: Boolean = false): SyncStep.Message {
    if (error is CancellationException) throw error
    return SyncStep.Message(when ((error as? PlaylistSyncException)?.issue) {
        PlaylistIssue.LOGIN -> R.string.partner_sync_login
        PlaylistIssue.INCOMPLETE -> R.string.partner_sync_incomplete
        PlaylistIssue.CHANGED -> R.string.partner_sync_changed
        PlaylistIssue.READ_ONLY -> R.string.partner_sync_read_only
        PlaylistIssue.BUSY -> R.string.partner_sync_busy
        PlaylistIssue.NETWORK -> if (writing) R.string.partner_sync_unverified else R.string.player_playback_network_error
        PlaylistIssue.FORMAT -> if (writing) R.string.partner_sync_unverified else R.string.partner_catalog_format_error
        else -> if (writing) R.string.partner_sync_unverified else R.string.partner_sync_read_error
    })
}

@Composable
private fun PartnerSyncDialog(
    catalog: PartnerPlaylists, remote: PartnerList?, localId: Long?, expectedAccount: String?,
    close: () -> Unit, applied: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = remember { LocalPlaylistRepository.getInstance(context) }
    val service = remember { PartnerPlaylistSync(repository, PartnerSyncPreferences(context.applicationContext), catalog) }
    var step by remember { mutableStateOf<SyncStep>(SyncStep.Loading) }
    var removals by remember { mutableStateOf(false) }
    var refreshAfterDismiss by remember { mutableStateOf(false) }
    fun preview(target: PartnerList, id: Long?) {
        if (step is SyncStep.Loading || step is SyncStep.Saving) return
        step = SyncStep.Loading
        scope.launch {
            step = try { SyncStep.Review(service.preview(target, id, target.writable)) }
            catch (error: Exception) { syncFailure(error) }
        }
    }
    LaunchedEffect(Unit) {
        step = try {
            if (expectedAccount != null && (!catalog.signedIn || catalog.account != expectedAccount)) {
                throw PlaylistSyncException(PlaylistIssue.CHANGED)
            }
            if (remote == null) {
                val writable = catalog.lists().filter { it.writable }
                val links = service.linkedIds(writable)
                val linked = links.filterValues { it == localId }.keys
                val options = writable.filter { it.key !in links || it.key in linked }.sortedByDescending { it.key in linked }
                if (options.isEmpty()) SyncStep.Message(R.string.partner_sync_no_writable) else SyncStep.ChooseRemote(options, linked)
            } else {
                val target = if (catalog.signedIn && expectedAccount != null) {
                    catalog.lists().singleOrNull { it.key == remote.key } ?: throw PlaylistSyncException(PlaylistIssue.CHANGED)
                } else remote
                val linked = service.linkedId(target)
                val options = repository.playlists.value.filter { !SystemLocalPlaylists.isSystemPlaylist(it, context) &&
                    (linked == null || it.id == linked) }
                SyncStep.ChooseLocal(target, options, linked)
            }
        } catch (error: Exception) { syncFailure(error) }
    }
    val dismiss = { if (step !is SyncStep.Saving) { close(); if (refreshAfterDismiss) applied() } }
    DensityScaledAlertDialog(
        onDismissRequest = dismiss,
        properties = if (step is SyncStep.Saving) DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false) else null,
        title = { Text(stringResource(catalog.platform.title()) + " · " + stringResource(R.string.partner_sync_title)) },
        text = {
            when (val current = step) {
                SyncStep.Loading, SyncStep.Saving -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Text(stringResource(if (current == SyncStep.Saving) R.string.partner_sync_saving else R.string.partner_sync_loading))
                }
                is SyncStep.Message -> Text(if (current.detail.isEmpty()) stringResource(current.text)
                    else stringResource(current.text, current.detail))
                is SyncStep.Unlink -> Text(stringResource(R.string.partner_sync_unlink_confirm, current.target.title))
                is SyncStep.ChooseRemote -> LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    item { Text(stringResource(R.string.partner_sync_choose_remote)) }
                    items(current.options, key = { it.key }) { target ->
                        val paired = target.key in current.linked
                        SyncOption(if (paired) stringResource(R.string.partner_sync_linked, target.title) else target.title,
                            target.count) { preview(target, localId) }
                        if (paired && localId != null) TextButton(onClick = { step = SyncStep.Unlink(target, localId) }) {
                            Text(stringResource(R.string.partner_sync_unlink))
                        }
                    }
                }
                is SyncStep.ChooseLocal -> LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    item {
                        Text(stringResource(if (current.target.writable) R.string.partner_sync_choose_local else R.string.partner_sync_read_only))
                        if (current.linked == null) TextButton(onClick = { preview(current.target, null) }) {
                            Text(stringResource(R.string.partner_sync_new_local))
                        }
                    }
                    items(current.options, key = { it.id }) { list ->
                        SyncOption(list.name, list.songs.size) { preview(current.target, list.id) }
                    }
                    if (current.linked != null) item {
                        TextButton(onClick = { step = SyncStep.Unlink(current.target, current.linked) }) {
                            Text(stringResource(R.string.partner_sync_unlink))
                        }
                    }
                }
                is SyncStep.Review -> PartnerSyncReview(current.plan, removals) { removals = it }
            }
        },
        confirmButton = {
            val review = step as? SyncStep.Review
            val unlink = step as? SyncStep.Unlink
            if (unlink != null) TextButton(onClick = {
                if (step !== unlink) return@TextButton
                step = SyncStep.Saving
                scope.launch {
                    step = try {
                        service.unlink(unlink.target, unlink.id)
                        SyncStep.Message(R.string.partner_sync_unlinked)
                    } catch (error: Exception) { syncFailure(error, writing = true) }
                }
            }) { Text(stringResource(R.string.partner_sync_unlink)) }
            else if (review != null) TextButton(onClick = {
                if (step !== review) return@TextButton
                val includeRemovals = removals
                step = SyncStep.Saving
                scope.launch {
                    refreshAfterDismiss = true
                    step = try {
                        val result = service.apply(review.plan, includeRemovals)
                        SyncStep.Message(R.string.partner_sync_success, result.name)
                    } catch (error: Exception) { syncFailure(error, writing = true) }
                }
            }) { Text(stringResource(R.string.partner_sync_apply)) }
            else if (step is SyncStep.Message) TextButton(onClick = dismiss) { Text(stringResource(R.string.action_confirm)) }
        },
        dismissButton = {
            if (step !is SyncStep.Saving && step !is SyncStep.Message) TextButton(onClick = dismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun SyncOption(title: String, count: Int, select: () -> Unit) {
    Text(stringResource(R.string.partner_sync_option, title, count),
        Modifier.fillMaxWidth().clickable(onClick = select).padding(vertical = 15.dp), color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun PartnerSyncReview(plan: PartnerSyncPreview, removals: Boolean, onRemovals: (Boolean) -> Unit) {
    val groups = remember(plan) { listOf(
        R.string.partner_sync_to_local to plan.download.map { it.song },
        R.string.partner_sync_to_remote to plan.upload.map { it.song },
        R.string.partner_sync_local_remove to plan.removeLocal,
        R.string.partner_sync_remote_remove to plan.removeRemote.map { it.song },
        R.string.partner_sync_skipped to plan.skipped,
        R.string.partner_sync_conflicts to plan.conflicts
    ) }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Text(stringResource(R.string.partner_sync_pair, plan.remote.target.title,
                plan.local?.name ?: stringResource(R.string.partner_sync_new_local)))
            if (groups.all { it.second.isEmpty() }) Text(stringResource(R.string.partner_sync_no_changes))
            if (plan.removeRemote.isNotEmpty() || plan.removeLocal.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().toggleable(removals, role = Role.Checkbox, onValueChange = onRemovals)
                    .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Checkbox(checked = removals, onCheckedChange = null)
                    Text(stringResource(R.string.partner_sync_removals, plan.removeLocal.size, plan.removeRemote.size),
                        color = MaterialTheme.colorScheme.error)
                }
            }
        }
        for ((label, songs) in groups) {
            if (songs.isEmpty()) continue
            item { Text(stringResource(label, songs.size), style = MaterialTheme.typography.titleSmall) }
            items(songs) { song: SongItem -> Text("${song.name} · ${song.artist}", style = MaterialTheme.typography.bodySmall) }
        }
    }
}
