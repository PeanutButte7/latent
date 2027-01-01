package dev.latent.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.latent.R

/** A button on Home. [Link] does something about the connection. */
internal sealed interface HomeButton {
    data object Remote : HomeButton
    data class Link(val action: StatusAction) : HomeButton
}

/**
 * What the state of the connection allows, and nothing else: once connected, Remote if the camera has it, and the way out. Until then
 * the one thing that gets the user there, or stops the attempt. None while the state is not known.
 */
internal fun homeButtons(status: ConnectionStatus?): List<HomeButton> = when {
    status == null -> emptyList()
    status.canUseCamera -> listOfNotNull(HomeButton.Remote.takeIf { status.canOpenRemote }, HomeButton.Link(StatusAction.Disconnect))
    else -> listOfNotNull(status.action?.let(HomeButton::Link))
}

/** What one does most. Below each other if the text is large. The space stays while there is nothing to offer. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun QuickActions(status: ConnectionStatus?, onOpenRemote: () -> Unit, onAction: (StatusAction) -> Unit) {
    val motion = MaterialTheme.motionScheme
    AnimatedContent(
        homeButtons(status),
        Modifier.fillMaxWidth(),
        transitionSpec = {
            fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()) using
                SizeTransform(clip = false) { _, _ -> motion.defaultSpatialSpec() }
        },
        label = "buttons",
    ) { buttons ->
        when (buttons.size) {
            0 -> Spacer(Modifier.fillMaxWidth().height(ButtonDefaults.MediumContainerHeight))
            1 -> HomeAction(buttons.single(), isFirst = true, null, onOpenRemote, onAction, Modifier.fillMaxWidth())
            else -> if (LocalDensity.current.fontScale > LARGEST_TEXT_SIDE_BY_SIDE) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    buttons.forEachIndexed { index, it -> HomeAction(it, index == 0, null, onOpenRemote, onAction, Modifier.fillMaxWidth()) }
                }
            } else {
                val presses = remember { buttons.map { MutableInteractionSource() } }
                // Two always fit, so there is nothing to put in a menu.
                ButtonGroup(overflowIndicator = {}, modifier = Modifier.fillMaxWidth()) {
                    buttons.forEachIndexed { index, it ->
                        customItem(
                            { HomeAction(it, index == 0, presses[index], onOpenRemote, onAction, Modifier.weight(1f).animateWidth(presses[index])) },
                            {},
                        )
                    }
                }
            }
        }
    }
}

/** Filled if it is the first and leads forward. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HomeAction(
    button: HomeButton,
    isFirst: Boolean,
    press: MutableInteractionSource?,
    onOpenRemote: () -> Unit,
    onAction: (StatusAction) -> Unit,
    modifier: Modifier,
) {
    val action = (button as? HomeButton.Link)?.action
    val onClick = { if (action == null) onOpenRemote() else onAction(action) }
    val shapes = ButtonDefaults.shapesFor(ButtonDefaults.MediumContainerHeight)
    val size = modifier.heightIn(ButtonDefaults.MediumContainerHeight)
    val label: @Composable RowScope.() -> Unit = {
        Label(action?.icon ?: R.drawable.ic_library_camera, stringResource(action?.label ?: R.string.home_remote))
    }
    if (isFirst && action != StatusAction.CancelConnecting && action != StatusAction.Disconnect) {
        Button(onClick, modifier = size, shapes = shapes, contentPadding = PADDING, interactionSource = press, content = label)
    } else {
        FilledTonalButton(onClick, modifier = size, shapes = shapes, contentPadding = PADDING, interactionSource = press, content = label)
    }
}

private val StatusAction.icon: Int
    get() = when (this) {
        StatusAction.Connect, StatusAction.TurnOnWifi -> R.drawable.ic_setup_wifi
        StatusAction.CancelConnecting, StatusAction.Disconnect -> R.drawable.ic_library_close
        StatusAction.TurnOnBluetooth, StatusAction.AllowNearbyDevices -> R.drawable.ic_setup_bluetooth
        StatusAction.Retry, StatusAction.Search, StatusAction.ReopenGallery -> R.drawable.ic_library_retry
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RowScope.Label(icon: Int, text: String) {
    Icon(
        painterResource(icon), contentDescription = null,
        Modifier.padding(end = ButtonDefaults.MediumIconSpacing).size(ButtonDefaults.MediumIconSize),
    )
    Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
}

/** A little narrower than Material's, for "Disconnect" to fit while the other button is pressed and takes some of its width. */
private val PADDING = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
private const val LARGEST_TEXT_SIDE_BY_SIDE = 1.3f
