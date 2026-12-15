package com.comst19.dambom.feature.settings

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.comst19.dambom.core.common.locale.AppLanguage
import com.comst19.dambom.core.common.ui.AppScreen
import com.comst19.dambom.core.common.ui.AppScreenDefaults
import com.comst19.dambom.core.designsystem.DambomTheme
import com.comst19.dambom.core.designsystem.FormFactorPreviews
import com.comst19.dambom.core.designsystem.previewNoOp
import com.comst19.dambom.core.domain.model.ThemeMode
import com.comst19.dambom.feature.settings.component.DeviceSaveActions
import com.comst19.dambom.feature.settings.component.DownloadSettingsActions
import com.comst19.dambom.feature.settings.component.GeneralSettingsActions
import com.comst19.dambom.feature.settings.component.SAVE_LOCATION_MODE_ENTRIES
import com.comst19.dambom.feature.settings.component.SettingsActions
import com.comst19.dambom.feature.settings.component.SettingsChoiceDialog
import com.comst19.dambom.feature.settings.component.SettingsContent
import com.comst19.dambom.feature.settings.component.SettingsContentState
import com.comst19.dambom.feature.settings.component.SupportSettingsActions
import com.comst19.dambom.feature.settings.component.THEME_MODE_ENTRIES
import com.comst19.dambom.feature.settings.component.labelRes
import com.comst19.dambom.feature.settings.component.openExternalPage
import com.comst19.dambom.feature.settings.component.openSourceLicenses
import com.comst19.dambom.feature.settings.component.sendSupportEmail
import com.comst19.dambom.feature.settings.contract.SaveLocationMode
import com.comst19.dambom.feature.settings.language.LanguageChoiceDialog

private const val TERMS_OF_SERVICE_URL =
    "https://waiting-manchego-38d.notion.site/3cbeb6bb8cd580a0a03fc0287ed2420f"
private const val PRIVACY_POLICY_URL =
    "https://waiting-manchego-38d.notion.site/3cbeb6bb8cd580ab8b02cb81694a4288"

@Composable
internal fun SettingsRoute(viewModel: SettingsViewModel = hiltViewModel()) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val language by viewModel.language.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.refreshLanguage()
        onPauseOrDispose {}
    }
    val context = LocalContext.current
    val bugReportSubject = stringResource(R.string.settings_bug_report_subject)
    val bugReportBody =
        stringResource(
            R.string.settings_bug_report_body,
            viewModel.versionName,
            Build.VERSION.RELEASE,
            Build.MODEL,
        )
    val featureRequestSubject = stringResource(R.string.settings_feature_request_subject)
    val featureRequestBody = stringResource(R.string.settings_feature_request_body, viewModel.versionName)
    val externalActionFailure = stringResource(R.string.settings_external_action_failure)
    val licensesTitle = stringResource(R.string.settings_open_source)
    val defaultDownloadLocation = stringResource(R.string.settings_download_location_value)
    val downloadDirectoryLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            uri?.toString()?.let(viewModel::setDownloadDirectory)
        }
    val legacyAutoExportPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) viewModel.setAutoExportCompletedDownloads(true)
        }

    SettingsScreen(
        state =
            SettingsContentState(
                sharedLinkAutoDownload = settings.sharedLinkAutoDownload,
                sharedLinkQuality = settings.sharedLinkQuality,
                sharedLinkResolution = settings.sharedLinkResolution,
                themeMode = settings.themeMode,
                language = language,
                clipboardSuggestionEnabled = settings.clipboardSuggestionEnabled,
                wifiOnlyDownloads = settings.wifiOnlyDownloads,
                saveLocationMode = SaveLocationMode.from(settings.useConfiguredDownloadLocation),
                downloadLocation = downloadLocationLabel(settings.downloadTreeUri, defaultDownloadLocation),
                autoExportCompletedDownloads = settings.autoExportCompletedDownloads,
                versionName = viewModel.versionName,
            ),
        actions =
            SettingsActions(
                onBack = viewModel::goBack,
                saveToDevice =
                    DeviceSaveActions(
                        onSaveLocationModeChange = viewModel::setSaveLocationMode,
                        onDownloadLocationClick = {
                            downloadDirectoryLauncher.launch(settings.downloadTreeUri?.let(Uri::parse))
                        },
                        onAutoExportCompletedDownloadsChange = { enabled ->
                            val needsLegacyPermission =
                                enabled &&
                                    Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
                                    (!settings.useConfiguredDownloadLocation || settings.downloadTreeUri == null) &&
                                    ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.WRITE_EXTERNAL_STORAGE,
                                    ) != PackageManager.PERMISSION_GRANTED
                            if (needsLegacyPermission) {
                                legacyAutoExportPermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            } else {
                                viewModel.setAutoExportCompletedDownloads(enabled)
                            }
                        },
                    ),
                download =
                    DownloadSettingsActions(
                        onWifiOnlyDownloadsChange = viewModel::setWifiOnlyDownloads,
                        onSharedLinkAutoDownloadChange = viewModel::setSharedLinkAutoDownload,
                        onSharedLinkQualityChange = viewModel::setSharedLinkQuality,
                    ),
                general =
                    GeneralSettingsActions(
                        onThemeModeChange = viewModel::setThemeMode,
                        onLanguageChange = viewModel::setLanguage,
                        onClipboardSuggestionChange = viewModel::setClipboardSuggestion,
                    ),
                support =
                    SupportSettingsActions(
                        onHelp = viewModel::openHelp,
                        onBugReport = {
                            context.sendSupportEmail(bugReportSubject, bugReportBody, externalActionFailure)
                        },
                        onFeatureRequest = {
                            context.sendSupportEmail(featureRequestSubject, featureRequestBody, externalActionFailure)
                        },
                        onLicenses = { context.openSourceLicenses(licensesTitle) },
                        onTerms = { context.openExternalPage(TERMS_OF_SERVICE_URL, externalActionFailure) },
                        onPrivacy = { context.openExternalPage(PRIVACY_POLICY_URL, externalActionFailure) },
                    ),
            ),
    )
}

@Composable
internal fun SettingsScreen(
    state: SettingsContentState,
    actions: SettingsActions,
) {
    var activeDialog by remember { mutableStateOf<SettingsDialog?>(null) }

    AppScreen(
        maxWidth = AppScreenDefaults.SinglePaneMaxWidth,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        SettingsContent(
            state = state,
            actions = actions,
            onSaveMethodClick = { activeDialog = SettingsDialog.SAVE_METHOD },
            onThemeClick = { activeDialog = SettingsDialog.THEME },
            onLanguageClick = { activeDialog = SettingsDialog.LANGUAGE },
            modifier = Modifier.fillMaxSize().padding(innerPadding),
        )
    }

    activeDialog?.let { dialog ->
        SettingsDialogs(
            activeDialog = dialog,
            state = state,
            actions = actions,
            onDismiss = { activeDialog = null },
        )
    }
}

private enum class SettingsDialog {
    SAVE_METHOD,
    THEME,
    LANGUAGE,
}

@Composable
private fun SettingsDialogs(
    activeDialog: SettingsDialog,
    state: SettingsContentState,
    actions: SettingsActions,
    onDismiss: () -> Unit,
) {
    when (activeDialog) {
        SettingsDialog.SAVE_METHOD -> {
            SettingsChoiceDialog(
                title = stringResource(R.string.settings_save_method),
                entries = SAVE_LOCATION_MODE_ENTRIES,
                selected = state.saveLocationMode,
                label = { stringResource(it.labelRes) },
                onDismiss = onDismiss,
                onSelect = {
                    onDismiss()
                    actions.saveToDevice.onSaveLocationModeChange(it)
                },
            )
        }

        SettingsDialog.THEME -> {
            SettingsChoiceDialog(
                title = stringResource(R.string.settings_theme),
                entries = THEME_MODE_ENTRIES,
                selected = state.themeMode,
                label = { stringResource(it.labelRes) },
                onDismiss = onDismiss,
                onSelect = {
                    onDismiss()
                    actions.general.onThemeModeChange(it)
                },
            )
        }

        SettingsDialog.LANGUAGE -> {
            LanguageChoiceDialog(
                selected = state.language,
                onDismiss = onDismiss,
                onSelect = {
                    onDismiss()
                    actions.general.onLanguageChange(it)
                },
            )
        }
    }
}

@Preview(name = "Chinese simplified", locale = "b+zh+Hans", widthDp = 320, heightDp = 640)
@Preview(name = "Chinese traditional", locale = "b+zh+Hant", widthDp = 320, heightDp = 640)
@Preview(name = "Japanese", locale = "ja", widthDp = 320, heightDp = 640)
@Preview(name = "Spanish", locale = "es", widthDp = 320, heightDp = 640)
@FormFactorPreviews
@Preview(name = "Arabic", locale = "ar", widthDp = 320, heightDp = 640)
@Preview(name = "Hindi", locale = "hi", widthDp = 320, heightDp = 640)
@Composable
private fun SettingsScreenPreview() {
    DambomTheme {
        SettingsScreen(
            state =
                SettingsContentState(
                    themeMode = ThemeMode.SYSTEM,
                    language = AppLanguage.SYSTEM,
                    clipboardSuggestionEnabled = true,
                    wifiOnlyDownloads = false,
                    saveLocationMode = SaveLocationMode.DEFAULT_FOLDER,
                    downloadLocation = "Download/Dambom",
                    versionName = "1.0.1",
                ),
            actions =
                SettingsActions(
                    onBack = ::previewNoOp,
                    saveToDevice =
                        DeviceSaveActions(
                            onSaveLocationModeChange = ::previewNoOp,
                            onDownloadLocationClick = ::previewNoOp,
                        ),
                    download = DownloadSettingsActions(onWifiOnlyDownloadsChange = ::previewNoOp),
                    general =
                        GeneralSettingsActions(
                            onThemeModeChange = ::previewNoOp,
                            onLanguageChange = ::previewNoOp,
                            onClipboardSuggestionChange = ::previewNoOp,
                        ),
                    support =
                        SupportSettingsActions(
                            onHelp = ::previewNoOp,
                            onBugReport = ::previewNoOp,
                            onFeatureRequest = ::previewNoOp,
                            onLicenses = ::previewNoOp,
                            onTerms = ::previewNoOp,
                            onPrivacy = ::previewNoOp,
                        ),
                ),
        )
    }
}

internal fun downloadLocationLabel(
    treeUri: String?,
    defaultLabel: String,
): String {
    if (treeUri == null) return defaultLabel
    val documentId =
        runCatching { DocumentsContract.getTreeDocumentId(treeUri.toUri()) }
            .getOrNull()
            ?: return defaultLabel
    return Uri.decode(documentId.substringAfter(':', documentId)).ifBlank { defaultLabel }
}
