package dev.akasha.feature.pairing

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import dev.akasha.engine.bidirectional.BidirectionalUiState
import dev.akasha.engine.bidirectional.TurnOwner

enum class PairingMode { PICK, HOST, JOIN, CONNECTING, CONNECTED, FAILED }

data class PairingUiState(
    val mode: PairingMode = PairingMode.PICK,
    val hostQr: Bitmap? = null,
    val hostUri: String? = null,
    val message: String? = null,
)

/**
 * Local pairing entry (development plan 11.2): one device shows a QR with the
 * LAN/Tailscale endpoint + PSK, the other scans or pastes it. Camera scanning
 * is TODO(step = "M1-scan"); pasting the token text works today. Once paired,
 * the same screen hosts the half-duplex session: subtitles plus a talk button.
 */
@Composable
fun PairingScreen(
    state: PairingUiState,
    onHostRequested: () -> Unit,
    onJoinRequested: (uri: String) -> Unit,
    onCancel: () -> Unit,
    onJoinModeRequested: () -> Unit = onHostRequested,
    session: BidirectionalUiState? = null,
    onTurnRequest: () -> Unit = {},
    onTurnRelease: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.pairing_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        when (state.mode) {
            PairingMode.PICK -> {
                Button(onClick = onHostRequested, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.pairing_host_button))
                }
                Button(onClick = onJoinModeRequested, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.pairing_join_button))
                }
                OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.pairing_cancel))
                }
            }
            PairingMode.HOST -> {
                state.hostQr?.let { qr ->
                    Image(
                        bitmap = qr.asImageBitmap(),
                        contentDescription = stringResource(R.string.pairing_qr_description),
                        modifier = Modifier.size(260.dp),
                    )
                }
                state.hostUri?.let {
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }
                Text(stringResource(R.string.pairing_host_hint))
                OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.pairing_cancel))
                }
            }
            PairingMode.JOIN -> {
                var token by remember { mutableStateOf("") }
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text(stringResource(R.string.pairing_paste_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Button(
                    onClick = { onJoinRequested(token.trim()) },
                    enabled = token.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.pairing_connect_button))
                }
                OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.pairing_cancel))
                }
            }
            PairingMode.CONNECTING -> Text(stringResource(R.string.pairing_connecting))
            PairingMode.CONNECTED -> {
                val subs = session?.subtitles.orEmpty()
                subs.takeLast(8).forEach { s ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = s.translation.ifBlank { stringResource(R.string.pairing_pending) },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = s.source,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(
                                if (s.fromPeer) R.string.pairing_peer else R.string.pairing_you,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                if (session?.degraded == true) {
                    Text(stringResource(R.string.pairing_degraded), color = MaterialTheme.colorScheme.error)
                }
                val speaking = session?.turnOwner == TurnOwner.Local
                Button(
                    onClick = { if (speaking) onTurnRelease() else onTurnRequest() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(
                            if (speaking) R.string.pairing_finish_talking else R.string.pairing_talk_button,
                        ),
                    )
                }
                OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.pairing_end_session))
                }
            }
            PairingMode.FAILED -> {
                Text(
                    text = state.message ?: stringResource(R.string.pairing_failed_generic),
                    color = MaterialTheme.colorScheme.error,
                )
                OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.pairing_cancel))
                }
            }
        }
    }
}
