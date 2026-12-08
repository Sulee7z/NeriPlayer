package moe.ouom.neriplayer.ui.screen.tab.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.*
import moe.ouom.neriplayer.ui.viewmodel.auth.*

/** Additional providers use the same card, authorization management and login sheet as the built-in accounts. */
@Composable
internal fun ForkSettingsEntry() {
    var page by rememberSaveable { mutableStateOf<SettingsAccountPlatform?>(null) }
    var saved by rememberSaveable { mutableStateOf<SettingsAccountPlatform?>(null) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var successTitle by rememberSaveable { mutableStateOf<Int?>(null) }
    val qq: QqAuthViewModel = viewModel()
    val kugou: KugouAuthViewModel = viewModel()
    val kuwo: KuwoAuthViewModel = viewModel()
    val qqState by qq.uiState.collectAsStateWithLifecycle()
    val kugouState by kugou.uiState.collectAsStateWithLifecycle()
    val kuwoState by kuwo.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(qq) { qq.events.collect {
        when (it) {
            QqAuthEvent.LoginSuccess -> { page = null; message = null; successTitle = R.string.settings_qq_login_success }
            is QqAuthEvent.ShowSnack -> message = it.message
        }
    } }
    LaunchedEffect(kugou) { kugou.events.collect {
        when (it) {
            KugouKuwoAuthEvent.LoginSuccess -> { page = null; message = null; successTitle = R.string.settings_kugou_login_success }
            is KugouKuwoAuthEvent.ShowSnack -> message = it.message
        }
    } }
    LaunchedEffect(kuwo) { kuwo.events.collect {
        when (it) {
            KugouKuwoAuthEvent.LoginSuccess -> { page = null; message = null; successTitle = R.string.settings_kuwo_login_success }
            is KugouKuwoAuthEvent.ShowSnack -> message = it.message
        }
    } }
    SettingsAccountCardsContent(
        accounts = listOf(
            SettingsAccountCardUiState(SettingsAccountPlatform.QqMusic, qqState.hasSavedCookies,
                hasValidSavedCookieHealth(qqState.health.state)),
            SettingsAccountCardUiState(SettingsAccountPlatform.Kugou, kugouState.hasSavedCookies,
                hasValidSavedCookieHealth(kugouState.health.state)),
            SettingsAccountCardUiState(SettingsAccountPlatform.Kuwo, kuwoState.hasSavedCookies,
                hasValidSavedCookieHealth(kuwoState.health.state))
        ),
        onLogin = { page = it; message = null },
        onManageSaved = { saved = it; message = null }
    )
    SettingsQqAuthDialogs(page == SettingsAccountPlatform.QqMusic, 0, { page = null }, message, { message = it }, qq,
        showSavedCookieDialog = saved == SettingsAccountPlatform.QqMusic,
        onDismissSavedCookieDialog = { saved = null },
        onOpenSheetAtTab = { page = SettingsAccountPlatform.QqMusic }, onLogout = qq::clearCookies)
    SettingsKugouAuthDialogs(page == SettingsAccountPlatform.Kugou, { page = null }, message, { message = it }, kugou,
        showSavedCookieDialog = saved == SettingsAccountPlatform.Kugou,
        onDismissSavedCookieDialog = { saved = null },
        onOpenSheet = { page = SettingsAccountPlatform.Kugou }, onLogout = kugou::clearCookies)
    SettingsKuwoAuthDialogs(page == SettingsAccountPlatform.Kuwo, { page = null }, message, { message = it }, kuwo,
        showSavedCookieDialog = saved == SettingsAccountPlatform.Kuwo,
        onDismissSavedCookieDialog = { saved = null },
        onOpenSheet = { page = SettingsAccountPlatform.Kuwo }, onLogout = kuwo::clearCookies)
    successTitle?.let { LoginSuccessDialog(stringResource(it)) { successTitle = null } }
}
