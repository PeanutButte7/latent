package dev.rangefinder.ui.pairing

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.rangefinder.R
import dev.rangefinder.link.DiscoveredCamera
import dev.rangefinder.link.LinkError
import dev.rangefinder.ui.common.cameraDisplayName
import dev.rangefinder.ui.common.groupedListColors
import dev.rangefinder.ui.theme.RangefinderTheme

@Composable
internal fun FindStep(
    state: PairingState,
    onPair: (DiscoveredCamera) -> Unit,
    onSearchAgain: () -> Unit,
    onBack: () -> Unit,
    onPaired: () -> Unit,
) {
    when (state) {
        is PairingState.Searching -> SearchingPage(state, onPair, onBack)
        is PairingState.Pairing -> SetupPage(
            title = stringResource(R.string.setup_pairing_title, cameraDisplayName(state.camera.name)),
            stage = setupStage(state),
            onBack = onBack,
            actions = { SecondaryAction(R.string.setup_pairing_cancel, onSearchAgain) },
        ) {
            Progress(stringResource(R.string.setup_pairing_progress))
            BodyText(stringResource(R.string.setup_pairing_confirm_on_camera))
        }
        is PairingState.Failed -> FailedPage(state, onPair, onSearchAgain, onBack)
        is PairingState.Paired -> SetupPage(
            title = stringResource(R.string.setup_paired_title, cameraDisplayName(state.cameraName)),
            stage = setupStage(state),
            actions = { PrimaryAction(R.string.setup_paired_continue, onPaired) },
        ) {
            StatusIcon(R.drawable.ic_setup_check_circle, MaterialTheme.colorScheme.primary)
            BodyText(stringResource(R.string.setup_paired_body), Modifier.announced())
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SearchingPage(
    state: PairingState.Searching,
    onPair: (DiscoveredCamera) -> Unit,
    onBack: () -> Unit,
) {
    SetupPage(
        title = stringResource(R.string.setup_find_title),
        stage = setupStage(state),
        onBack = onBack,
        actions = { if (state.slow) SecondaryAction(R.string.setup_show_steps, onBack) },
    ) {
        Progress(
            stringResource(
                if (state.cameras.any { it.inPairingMode }) R.string.setup_find_choose else R.string.setup_find_searching,
            ),
        )
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            state.cameras.forEachIndexed { index, camera ->
                key(camera.address) { CameraRow(camera, index, state.cameras.size, onPair) }
            }
        }
        if (state.slow) {
            BodyText(
                stringResource(
                    if (state.cameras.isEmpty()) R.string.setup_find_slow else R.string.setup_find_slow_not_ready,
                ),
                Modifier.announced(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CameraRow(camera: DiscoveredCamera, index: Int, count: Int, onPair: (DiscoveredCamera) -> Unit) {
    val shapes = ListItemDefaults.segmentedShapes(index, count)
    val leading = @Composable { Icon(painterResource(R.drawable.ic_setup_photo_camera), contentDescription = null) }
    val name = @Composable { Text(camera.name) }
    val signal = @Composable {
        val strength = SignalStrength.of(camera.rssi)
        Icon(painterResource(strength.icon), contentDescription = stringResource(strength.label))
    }
    if (camera.inPairingMode) {
        SegmentedListItem(
            onClick = { onPair(camera) },
            shapes = shapes,
            colors = groupedListColors(),
            leadingContent = leading,
            supportingContent = { Text(stringResource(R.string.setup_camera_ready)) },
            trailingContent = signal,
            content = name,
        )
    } else {
        SegmentedListItem(
            shapes = shapes,
            colors = groupedListColors(),
            leadingContent = leading,
            supportingContent = { Text(stringResource(R.string.setup_camera_not_ready)) },
            trailingContent = signal,
            content = name,
        )
    }
}

@Composable
private fun FailedPage(
    state: PairingState.Failed,
    onPair: (DiscoveredCamera) -> Unit,
    onSearchAgain: () -> Unit,
    onBack: () -> Unit,
) {
    val camera = state.camera
    SetupPage(
        title = stringResource(if (camera != null) R.string.setup_failed_title else R.string.setup_failed_search_title),
        stage = setupStage(state),
        onBack = onBack,
        actions = {
            when {
                // Trying again cannot work until the camera is back in pairing mode.
                state.error.needsCameraSteps -> {
                    PrimaryAction(R.string.setup_show_steps, onBack)
                    SecondaryAction(R.string.setup_search_again, onSearchAgain)
                }
                camera != null -> {
                    PrimaryAction(R.string.setup_try_again) { onPair(camera) }
                    SecondaryAction(R.string.setup_search_again, onSearchAgain)
                }
                else -> PrimaryAction(R.string.setup_search_again, onSearchAgain)
            }
        },
    ) {
        StatusIcon(R.drawable.ic_setup_error, MaterialTheme.colorScheme.error)
        BodyText(stringResource(state.error.explanation), Modifier.announced())
    }
}

private val LinkError.needsCameraSteps
    get() = this == LinkError.PairingRejected || this == LinkError.CameraNotInPairingMode

/** What went wrong while pairing and what to do about it. */
private val LinkError.explanation: Int
    @StringRes get() = when (this) {
        LinkError.PairingRejected -> R.string.setup_error_rejected
        LinkError.CameraNotInPairingMode -> R.string.setup_error_not_in_pairing_mode
        LinkError.BluetoothLost -> R.string.setup_error_bluetooth_lost
        LinkError.CameraBusy -> R.string.setup_error_busy
        LinkError.WifiJoinDeclined -> R.string.setup_error_wifi_declined
        // Pairing does not use Wi-Fi.
        LinkError.WifiJoinFailed, LinkError.PhoneWifiOff, LinkError.PhoneBlockedWifi -> R.string.setup_error_wifi_failed
        LinkError.CameraRefused -> R.string.setup_error_refused
        LinkError.Timeout -> R.string.setup_error_timeout
        LinkError.Unknown -> R.string.setup_error_unknown
    }

private enum class SignalStrength(@param:DrawableRes val icon: Int, @param:StringRes val label: Int) {
    Strong(R.drawable.ic_setup_signal_cellular_alt, R.string.setup_signal_strong),
    Medium(R.drawable.ic_setup_signal_cellular_alt_2_bar, R.string.setup_signal_medium),
    Weak(R.drawable.ic_setup_signal_cellular_alt_1_bar, R.string.setup_signal_weak),
    ;

    companion object {
        fun of(rssi: Int) = when {
            rssi >= -65 -> Strong
            rssi >= -80 -> Medium
            else -> Weak
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Progress(text: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LoadingIndicator()
        BodyText(text, Modifier.announced())
    }
}

@Composable
private fun StatusIcon(@DrawableRes icon: Int, tint: Color) {
    Icon(painterResource(icon), contentDescription = null, Modifier.size(48.dp), tint)
}

/** Read aloud by screen readers when it changes. */
private fun Modifier.announced() = semantics { liveRegion = LiveRegionMode.Polite }

@Preview
@Composable
private fun SearchingPreview() = RangefinderTheme {
    val ready = DiscoveredCamera("1", "X100V", rssi = -52, inPairingMode = true)
    FindStep(
        PairingState.Searching(listOf(ready, DiscoveredCamera("2", "X100V", rssi = -84, inPairingMode = false))),
        onPair = {}, onSearchAgain = {}, onBack = {}, onPaired = {},
    )
}

@Preview
@Composable
private fun FailedPreview() = RangefinderTheme {
    FindStep(
        PairingState.Failed(DiscoveredCamera("1", "X100V", rssi = -52, inPairingMode = true), LinkError.PairingRejected),
        onPair = {}, onSearchAgain = {}, onBack = {}, onPaired = {},
    )
}
