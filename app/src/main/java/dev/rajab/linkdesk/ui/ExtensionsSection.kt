package dev.rajab.linkdesk.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rajab.linkdesk.R
import dev.rajab.linkdesk.browser.Extensions

/**
 * The browser's installed extensions: each with its icon, name and version, a switch, Options
 * and Remove (after asking); then getting more from addons.mozilla.org and checking for updates.
 * Tabs these open go to the focused browser window, on its monitor; [onBrowserNeeded] opens the
 * browser first if it has no window.
 */
@Composable
fun ExtensionsSection(extensions: Extensions, onBrowserNeeded: () -> Unit) {
    val inBrowser: (() -> Boolean) -> Unit = { open ->
        if (!open()) {
            onBrowserNeeded()
            open()
        }
    }
    val state by extensions.state.collectAsStateWithLifecycle()
    var removing by remember { mutableStateOf<Extensions.Installed?>(null) }

    when (state.bundled) {
        Extensions.BundledStatus.NOT_STARTED -> Hint(stringResource(R.string.settings_extensions_not_started))
        Extensions.BundledStatus.INSTALLING -> Hint(stringResource(R.string.settings_extensions_bundled_installing))
        Extensions.BundledStatus.FAILED -> Hint(stringResource(R.string.settings_extensions_bundled_failed))
        Extensions.BundledStatus.DONE -> if (state.installed.isEmpty()) Hint(stringResource(R.string.settings_extensions_none))
    }
    for (extension in state.installed) {
        Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val icon = extension.icon
                if (icon != null) {
                    Image(icon.asImageBitmap(), contentDescription = null, modifier = Modifier.size(28.dp))
                } else {
                    Spacer(Modifier.size(28.dp))
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(extension.name, style = MaterialTheme.typography.bodyLarge)
                    val off = if (extension.enabled) "" else stringResource(R.string.settings_extension_off)
                    Hint(stringResource(R.string.settings_extension_version, extension.version, off).trim())
                }
                Switch(checked = extension.enabled, onCheckedChange = { extensions.setEnabled(extension.id, it) })
            }
            Row(Modifier.fillMaxWidth().padding(start = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.settings_extension_private), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = extension.allowedInPrivate, onCheckedChange = { extensions.setAllowedInPrivate(extension.id, it) })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (extension.optionsUrl != null) {
                    TextButton(onClick = { inBrowser { extensions.openOptions(extension.id) } }, enabled = extension.enabled) {
                        Text(stringResource(R.string.settings_extension_options))
                    }
                }
                TextButton(onClick = { removing = extension }) { Text(stringResource(R.string.settings_extension_remove)) }
            }
        }
    }
    val started = state.bundled != Extensions.BundledStatus.NOT_STARTED
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { inBrowser(extensions::openAddonsSite) }, enabled = started) {
            Text(stringResource(R.string.settings_extensions_get))
        }
        OutlinedButton(onClick = extensions::checkForUpdates, enabled = started) {
            Text(stringResource(R.string.settings_extensions_check))
        }
    }
    when (val update = state.update) {
        Extensions.UpdateStatus.Checking -> Hint(stringResource(R.string.settings_extensions_checking))
        is Extensions.UpdateStatus.Done -> Hint(
            when {
                update.failed > 0 -> stringResource(R.string.settings_extensions_update_failed)
                update.updated > 0 -> stringResource(R.string.settings_extensions_updated, update.updated)
                else -> stringResource(R.string.settings_extensions_up_to_date)
            },
        )
        null -> Unit
    }
    Hint(stringResource(R.string.settings_extensions_note))

    removing?.let { extension ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.settings_extension_remove_title, extension.name)) },
            text = { Text(stringResource(R.string.settings_extension_remove_message)) },
            confirmButton = {
                TextButton(onClick = {
                    extensions.remove(extension.id)
                    removing = null
                }) { Text(stringResource(R.string.settings_extension_remove)) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.dialog_cancel)) } },
        )
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall)
