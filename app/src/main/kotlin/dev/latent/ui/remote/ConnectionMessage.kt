package dev.latent.ui.remote

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.latent.R
import dev.latent.link.BlockReason
import dev.latent.link.LinkError
import dev.latent.link.LinkState
import dev.latent.link.WifiStep
import dev.latent.ui.common.ConnectIndicator
import dev.latent.ui.common.openAppSettings
import dev.latent.ui.common.openSystemPage
import dev.latent.ui.common.rememberWifiSwitch

/** Stands in for the live view: what the app is waiting for, or what is wrong and how to fix it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ConnectionMessage(
    state: RemoteUiState,
    uprightAngle: () -> Float,
    onReconnect: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val turnOnWifi = rememberWifiSwitch(onReconnect)
    val phase = state.phase
    val blocked = when (phase) {
        is Phase.Blocked -> phase.reason
        Phase.Connecting -> (state.link as? LinkState.Blocked)?.reason
        else -> null
    }
    Column(
        modifier
            .padding(16.dp)
            // Narrow enough to stay inside the frame when turned for landscape.
            .widthIn(max = 220.dp)
            .uprightIn(uprightAngle)
            // With large text on a small phone the button may not fit.
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val working = blocked == null && (phase == Phase.Connecting || phase == Phase.Live)
        if (working) {
            ConnectIndicator(
                indeterminate = { LoadingIndicator() },
                determinate = { progress -> CircularWavyProgressIndicator(progress) },
            )
        }
        Text(
            text = stringResource(
                when {
                    blocked != null -> blocked.message
                    phase is Phase.Failed -> phase.error.message
                    phase == Phase.Lost -> R.string.remote_lost
                    phase == Phase.Paused -> R.string.remote_paused
                    phase == Phase.Unsupported -> R.string.remote_unsupported
                    else -> state.link.stepMessage
                },
            ),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        val detail = when {
            state.reconnecting -> R.string.remote_reconnecting
            state.blind && state.mode == ShootingMode.Photo -> R.string.remote_blind
            working && state.link is LinkState.Searching -> R.string.remote_step_searching_detail
            else -> null
        }
        detail?.let {
            Text(
                stringResource(it),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        when {
            phase == Phase.Failed(LinkError.PhoneWifiOff) -> Button(turnOnWifi) {
                Text(stringResource(R.string.remote_turn_on_wifi))
            }
            blocked != null -> Button({ context.openSettingsFor(blocked) }) {
                Text(stringResource(R.string.remote_open_settings))
            }
            phase == Phase.Paused -> Button(onReconnect) { Text(stringResource(R.string.remote_resume)) }
            // The search goes on in the background; this makes it look now.
            working && state.link is LinkState.Searching -> Button(onReconnect) { Text(stringResource(R.string.library_action_retry)) }
            working && state.link !is LinkState.Wifi -> FilledTonalButton(onCancel) { Text(stringResource(R.string.library_action_cancel)) }
            !working && phase != Phase.Unsupported -> Button(onReconnect) { Text(stringResource(R.string.remote_reconnect)) }
        }
    }
}

private val LinkState.stepMessage: Int
    get() = when (this) {
        is LinkState.WifiStarting -> when (step) {
            WifiStep.AskingCamera -> R.string.remote_step_asking
            WifiStep.JoiningNetwork -> R.string.remote_step_joining
            WifiStep.WaitingForCameraConfirmation -> R.string.remote_step_confirm
            WifiStep.Configuring -> R.string.remote_step_configuring
        }
        is LinkState.Bluetooth -> R.string.remote_step_asking
        is LinkState.Wifi -> R.string.remote_step_starting
        else -> R.string.remote_step_searching
    }

private val BlockReason.message: Int
    get() = when (this) {
        BlockReason.BluetoothOff -> R.string.remote_blocked_bluetooth
        BlockReason.MissingPermission -> R.string.remote_blocked_permission
        BlockReason.LocationOff -> R.string.remote_blocked_location
    }

private val LinkError.message: Int
    get() = when (this) {
        LinkError.BluetoothLost -> R.string.remote_error_bluetooth_lost
        LinkError.CameraBusy -> R.string.remote_error_busy
        LinkError.WifiJoinDeclined -> R.string.remote_error_wifi_declined
        LinkError.WifiJoinFailed -> R.string.remote_error_wifi_failed
        LinkError.PhoneBlockedWifi -> R.string.remote_error_phone_blocked
        LinkError.PhoneWifiOff -> R.string.remote_error_wifi_off
        LinkError.CameraRefused -> R.string.remote_error_refused
        LinkError.Timeout -> R.string.remote_error_timeout
        LinkError.PairingRejected, LinkError.CameraNotInPairingMode, LinkError.Unknown ->
            R.string.remote_error_unknown
    }

private fun Context.openSettingsFor(reason: BlockReason) = when (reason) {
    BlockReason.BluetoothOff -> openSystemPage(Settings.ACTION_BLUETOOTH_SETTINGS)
    BlockReason.MissingPermission -> openAppSettings()
    BlockReason.LocationOff -> openSystemPage(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
}
