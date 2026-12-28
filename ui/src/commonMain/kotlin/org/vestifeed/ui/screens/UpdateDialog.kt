package org.vestifeed.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.time.Instant
import org.jetbrains.compose.resources.stringResource
import org.vestifeed.ui.AppState
import org.vestifeed.ui.i18n.formatLocalizedDate
import org.vestifeed.ui.icons.MaterialSymbol
import org.vestifeed.ui.icons.MaterialSymbols
import org.vestifeed.ui.resources.Res
import org.vestifeed.ui.resources.current_build_date
import org.vestifeed.ui.resources.downloading
import org.vestifeed.ui.resources.later
import org.vestifeed.ui.resources.latest_build_date
import org.vestifeed.ui.resources.unknown
import org.vestifeed.ui.resources.update
import org.vestifeed.ui.resources.update_available

/**
 * The "a newer build is available" prompt. Rendered at the app root so it can
 * appear over any screen; it drives [AppState.installUpdate] and stays up while
 * the download runs and, if the OS still needs the install permission, while the
 * user grants it.
 */
@Composable
fun UpdateAvailableDialog(state: AppState) {
    val manifest = state.availableUpdate ?: return
    val busy = state.updateBusy
    val progress = state.updateProgress
    val language = state.conf.language
    val currentBuildDate = formatBuildDate(state.currentBuildTime, language)
        ?: stringResource(Res.string.unknown)
    val latestBuildDate = formatBuildDate(manifest.buildTime, language)
        ?: stringResource(Res.string.unknown)

    AlertDialog(
        onDismissRequest = { if (!busy) state.dismissUpdate() },
        icon = { MaterialSymbol(MaterialSymbols.Download, contentDescription = null) },
        title = { Text(stringResource(Res.string.update_available)) },
        text = {
            Column {
                Text(stringResource(Res.string.current_build_date, currentBuildDate))
                Spacer(Modifier.height(4.dp))
                Text(stringResource(Res.string.latest_build_date, latestBuildDate))
                if (busy) {
                    Spacer(Modifier.height(16.dp))
                    if (progress != null) {
                        LinearProgressIndicator(
                            progress = { progress.toFloat() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                state.updateMessage?.let { message ->
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = message,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { state.installUpdate() }, enabled = !busy) {
                Text(
                    if (busy) {
                        stringResource(Res.string.downloading)
                    } else {
                        stringResource(Res.string.update)
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = { state.dismissUpdate() }, enabled = !busy) {
                Text(stringResource(Res.string.later))
            }
        },
    )
}

/** Formats a build timestamp as a localized human-readable date. */
private fun formatBuildDate(buildTime: Long?, language: String?): String? =
    buildTime
        ?.takeIf { it > 0 }
        ?.let { formatLocalizedDate(Instant.fromEpochMilliseconds(it), language) }
