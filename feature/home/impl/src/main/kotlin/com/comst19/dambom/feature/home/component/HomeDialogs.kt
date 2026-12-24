package com.comst19.dambom.feature.home.component

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.comst19.dambom.feature.home.R

@Composable
internal fun ClipboardConsentDialog(onDecision: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onDecision(false) },
        title = { Text(stringResource(R.string.home_clipboard_consent_title)) },
        text = { Text(stringResource(R.string.home_clipboard_consent_description)) },
        confirmButton = {
            TextButton(onClick = { onDecision(true) }) {
                Text(stringResource(R.string.home_clipboard_consent_allow))
            }
        },
        dismissButton = {
            TextButton(onClick = { onDecision(false) }) {
                Text(stringResource(R.string.home_clipboard_consent_deny))
            }
        },
    )
}
