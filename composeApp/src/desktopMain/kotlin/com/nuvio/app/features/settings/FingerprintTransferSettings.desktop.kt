package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.features.player.skip.DesktopFingerprintScope
import com.nuvio.app.features.player.skip.NoFingerprintReferences
import com.nuvio.app.features.player.skip.SavedFingerprintTransfer
import com.nuvio.app.features.player.skip.exportFingerprintFile
import com.nuvio.app.features.player.skip.importFingerprintFile
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal actual fun FingerprintTransferSettingsRow(isTablet: Boolean) {
    val auth by AuthRepository.state.collectAsStateWithLifecycle()
    val profile by ProfileRepository.state.collectAsStateWithLifecycle()
    val server by ServerConfigurationRepository.active.collectAsStateWithLifecycle()
    var session by remember(auth, profile.activeProfile, server.backendUrl) {
        mutableStateOf<DesktopFingerprintScope.Session?>(null)
    }
    SettingsGroupDivider(isTablet)
    SettingsNavigationRow(
        title = stringResource(Res.string.fingerprint_transfer_title),
        description = stringResource(Res.string.fingerprint_transfer_description),
        isTablet = isTablet,
        enabled = DesktopFingerprintScope.openTransfer() != null,
        onClick = { session = DesktopFingerprintScope.openTransfer() },
    )
    session?.takeIf { it.current() }?.let { active ->
        FingerprintTransferDialog(active) { session = null }
    }
}

@Composable
private fun FingerprintTransferDialog(session: DesktopFingerprintScope.Session, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf("") }
    var exported by remember { mutableStateOf<SavedFingerprintTransfer?>(null) }
    var message by remember { mutableStateOf<StringResource?>(null) }
    val title = stringResource(Res.string.fingerprint_transfer_title)
    val exportTitle = stringResource(Res.string.fingerprint_transfer_export)
    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        exported = null
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: NoFingerprintReferences) { message = Res.string.fingerprint_transfer_empty }
            catch (_: Exception) { message = Res.string.fingerprint_transfer_failed }
            finally { busy = false }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(Res.string.fingerprint_transfer_description))
                OutlinedButton(
                    enabled = !busy, modifier = Modifier.fillMaxWidth(),
                    onClick = { run { exported = exportFingerprintFile(session, exportTitle) } },
                ) { Text(exportTitle) }
                exported?.let { result ->
                    Text(stringResource(Res.string.fingerprint_transfer_saved))
                    SelectionContainer { Text(result.name) }
                    Text(stringResource(Res.string.fingerprint_transfer_key))
                    SelectionContainer { Text(result.key) }
                }
                OutlinedTextField(
                    value = key, onValueChange = { key = it.trim().take(43) },
                    label = { Text(stringResource(Res.string.fingerprint_transfer_key)) },
                    singleLine = true, enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    enabled = !busy && key.length == 43, modifier = Modifier.fillMaxWidth(),
                    onClick = { run {
                        val count = importFingerprintFile(session, key, title)
                        if (count != null) {
                            key = ""
                            message = if (count > 0) Res.string.fingerprint_transfer_imported else Res.string.fingerprint_transfer_duplicate
                        }
                    } },
                ) { Text(stringResource(Res.string.action_import)) }
                message?.let { Text(stringResource(it)) }
            }
        },
        confirmButton = {
            TextButton(onClick = close) { Text(stringResource(Res.string.action_close)) }
        },
    )
}
