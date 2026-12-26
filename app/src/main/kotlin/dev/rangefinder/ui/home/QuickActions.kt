package dev.rangefinder.ui.home

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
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
import dev.rangefinder.R

/** What one does most: open Remote, and connect or the opposite. Below each other if the text is large. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun QuickActions(status: ConnectionStatus?, onOpenRemote: () -> Unit, onAction: (StatusAction) -> Unit) {
    val link = status?.linkAction ?: StatusAction.Connect
    val linkIcon = if (link == StatusAction.Connect) R.drawable.ic_setup_wifi else R.drawable.ic_library_close
    val remotePress = remember { MutableInteractionSource() }
    val linkPress = remember { MutableInteractionSource() }

    @Composable
    fun Remote(modifier: Modifier) = Button(
        onOpenRemote, modifier = modifier.heightIn(ButtonDefaults.MediumContainerHeight), interactionSource = remotePress,
        shapes = ButtonDefaults.shapesFor(ButtonDefaults.MediumContainerHeight), contentPadding = PADDING,
    ) { Label(R.drawable.ic_library_camera, stringResource(R.string.home_remote)) }

    @Composable
    fun Link(modifier: Modifier) = FilledTonalButton(
        { onAction(link) }, modifier = modifier.heightIn(ButtonDefaults.MediumContainerHeight), interactionSource = linkPress,
        enabled = status?.canUseLinkAction == true,
        shapes = ButtonDefaults.shapesFor(ButtonDefaults.MediumContainerHeight), contentPadding = PADDING,
    ) { Label(linkIcon, stringResource(link.label)) }

    if (LocalDensity.current.fontScale > LARGEST_TEXT_SIDE_BY_SIDE) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Remote(Modifier.fillMaxWidth())
            Link(Modifier.fillMaxWidth())
        }
    } else {
        // Two always fit, so there is nothing to put in a menu.
        ButtonGroup(overflowIndicator = {}, modifier = Modifier.fillMaxWidth()) {
            customItem({ Remote(Modifier.weight(1f).animateWidth(remotePress)) }, {})
            customItem({ Link(Modifier.weight(1f).animateWidth(linkPress)) }, {})
        }
    }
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
