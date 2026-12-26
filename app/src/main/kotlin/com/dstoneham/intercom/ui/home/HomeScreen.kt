package com.dstoneham.intercom.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dstoneham.intercom.R
import com.dstoneham.intercom.core.IntercomUiState
import com.dstoneham.intercom.ui.routeLabel
import com.dstoneham.intercom.ui.statusText
import com.dstoneham.intercom.ui.transportLabel

@Composable
fun HomeScreen(
    onPair: () -> Unit,
    onSettings: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val peerName by viewModel.peerName.collectAsStateWithLifecycle()
    HomeContent(
        state = state,
        paired = peerName != null,
        peerName = peerName,
        onPair = onPair,
        onSettings = onSettings,
        onSetOn = viewModel::setIntercomOn,
        onSetPttMode = viewModel::setPttMode,
        onPttHeld = viewModel::setPttHeld,
        onToggleMute = viewModel::toggleMuted,
    )
}

@Composable
private fun HomeContent(
    state: IntercomUiState,
    paired: Boolean,
    peerName: String?,
    onPair: () -> Unit,
    onSettings: () -> Unit,
    onSetOn: (Boolean) -> Unit,
    onSetPttMode: (Boolean) -> Unit,
    onPttHeld: (Boolean) -> Unit,
    onToggleMute: () -> Unit,
) {
    KeepScreenOn(state.pttMode && state.connected)
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!paired) {
                Text(
                    text = stringResource(R.string.home_unpaired_title),
                    style = MaterialTheme.typography.headlineMedium,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.home_unpaired_body),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
            } else {
                Text(
                    text = peerName.orEmpty(),
                    style = MaterialTheme.typography.headlineLarge,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = statusText(context, state),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                if (state.connected) {
                    Spacer(Modifier.height(16.dp))
                    PeerIndicator(state)
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(onClick = {}, label = { Text(transportLabel(context, state.transport)) })
                        AssistChip(onClick = {}, label = { Text(routeLabel(context, state.route)) })
                    }
                    if (state.debugOverlay) {
                        Spacer(Modifier.height(16.dp))
                        DebugOverlay(state)
                    }
                }
            }
        }

        if (paired && state.connected) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.ptt_toggle),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = state.pttMode, onCheckedChange = onSetPttMode)
            }
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(onClick = onToggleMute, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (state.muted) R.string.action_unmute else R.string.action_mute))
            }
            Spacer(Modifier.height(12.dp))
            if (state.pttMode) {
                HoldToTalkButton(
                    held = state.pttHeld,
                    muted = state.muted,
                    onHeld = onPttHeld,
                )
                Spacer(Modifier.height(12.dp))
            }
        }

        if (!paired) {
            Button(onClick = onPair, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Text(stringResource(R.string.home_pair_button))
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onSettings, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.settings_title))
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = onSettings) { Text(stringResource(R.string.settings_title)) }
                Spacer(Modifier.weight(1f))
                Text(
                    text = stringResource(R.string.intercom_switch_label),
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.size(12.dp))
                Switch(checked = state.on, onCheckedChange = onSetOn)
            }
        }
    }
}

@Composable
private fun PeerIndicator(state: IntercomUiState) {
    val text = when {
        state.peerTalking -> stringResource(R.string.peer_talking)
        state.peerMuted -> stringResource(R.string.peer_muted)
        state.peerPttMode -> stringResource(R.string.peer_listening_ptt)
        else -> stringResource(R.string.peer_listening)
    }
    val color = if (state.peerTalking) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Text(text = text, style = MaterialTheme.typography.titleLarge, color = color)
}

@Composable
private fun HoldToTalkButton(held: Boolean, muted: Boolean, onHeld: (Boolean) -> Unit) {
    val callback by rememberUpdatedState(onHeld)
    DisposableEffect(Unit) {
        onDispose { callback(false) }
    }
    val container = if (held) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(160.dp)
            .background(container, RoundedCornerShape(24.dp))
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        callback(true)
                        try {
                            tryAwaitRelease()
                        } finally {
                            callback(false)
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(
                when {
                    muted -> R.string.ptt_button_muted
                    held -> R.string.ptt_button_talking
                    else -> R.string.ptt_button_idle
                },
            ),
            style = MaterialTheme.typography.headlineSmall,
            color = if (held) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

@Composable
private fun DebugOverlay(state: IntercomUiState) {
    val link = state.linkStats
    val audio = state.audioStats
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .padding(12.dp),
    ) {
        val style = MaterialTheme.typography.bodySmall
        Text(stringResource(R.string.debug_rtt, link.rttMs), style = style)
        Text(stringResource(R.string.debug_jitter, link.jitterMs), style = style)
        Text(stringResource(R.string.debug_loss, link.lossPct), style = style)
        Text(stringResource(R.string.debug_buffer, audio.jitterDepthMs), style = style)
        Text(stringResource(R.string.debug_frames, audio.framesSent, audio.framesReceived), style = style)
        Text(stringResource(R.string.debug_lost_late, audio.lost, audio.late), style = style)
    }
}

@Composable
internal fun KeepScreenOn(keepOn: Boolean) {
    val view = LocalView.current
    DisposableEffect(keepOn) {
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }
}
