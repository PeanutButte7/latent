package dev.rangefinder.ui.remote

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.rangefinder.R
import dev.rangefinder.camera.RemoteSetting
import dev.rangefinder.camera.SettingId
import dev.rangefinder.camera.SettingOption
import dev.rangefinder.settings.LiveViewTurn

/** Shown but not changeable: still meant to be read, so not as faint as a disabled control. */
private const val LOCKED_ALPHA = 0.6f
private const val LOW_BATTERY = 15
private val THUMBNAIL_SIZE = 56.dp

// -- Top bar -------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RemoteTopBar(
    state: RemoteUiState,
    gridOverlay: Boolean,
    uprightAngle: () -> Float,
    onBack: () -> Unit,
    onSet: (SettingId, SettingOption) -> Unit,
    onToggleGrid: (Boolean) -> Unit,
    onTurn: (LiveViewTurn) -> Unit,
    onOpenSheet: () -> Unit,
    windowInsets: WindowInsets,
    modifier: Modifier = Modifier,
) {
    val upright = Modifier.uprightIn(uprightAngle)
    TopAppBar(
        modifier = modifier,
        windowInsets = windowInsets,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        navigationIcon = {
            IconButton(onBack) {
                Icon(painterResource(R.drawable.ic_remote_arrow_back), stringResource(R.string.remote_back), upright)
            }
        },
        title = {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                state.batteryPercent?.let { percent ->
                    val low = percent <= LOW_BATTERY
                    Readout(
                        icon = if (low) R.drawable.ic_remote_battery_alert else R.drawable.ic_remote_battery_full,
                        text = stringResource(R.string.remote_battery_value, percent),
                        description = stringResource(R.string.remote_battery_description, percent),
                        color = if (low) MaterialTheme.colorScheme.error else LocalContentColor.current,
                        modifier = upright,
                    )
                }
                state.status.shotsRemaining?.let { shots ->
                    Readout(
                        icon = R.drawable.ic_remote_sd_card,
                        text = shots.toString(),
                        description = pluralStringResource(R.plurals.remote_shots_description, shots, shots),
                        color = LocalContentColor.current,
                        modifier = upright,
                    )
                }
            }
        },
        actions = {
            if (state.live) {
                state.settings[SettingId.FlashMode]?.let { flash ->
                    val icon = if (flash.isOn) R.drawable.ic_remote_flash_on else R.drawable.ic_remote_flash_off
                    QuickSetting(flash, icon, upright, onSet)
                }
                state.settings[SettingId.SelfTimer]?.let { timer ->
                    QuickSetting(timer, R.drawable.ic_remote_timer, upright, onSet)
                }
            }
            if (state.live) TurnButton(state.turn, state.status.orientation != null, upright, onTurn)
            IconToggleButton(gridOverlay, onToggleGrid) {
                Icon(painterResource(R.drawable.ic_remote_grid_3x3), stringResource(R.string.remote_grid), upright)
            }
            if (state.live && SHEET.any { it in state.settings }) {
                IconButton(onOpenSheet) {
                    Icon(
                        painterResource(R.drawable.ic_remote_more_vert),
                        stringResource(R.string.remote_more_settings),
                        upright,
                    )
                }
            }
        },
    )
}

@Composable
private fun Readout(@DrawableRes icon: Int, text: String, description: String, color: Color, modifier: Modifier) {
    Column(
        modifier.clearAndSetSemantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(20.dp), tint = color)
        Text(text, color = color, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

/** Goes through the ways to show the live view, for when the camera itself is held upright. */
@Composable
private fun TurnButton(
    turn: LiveViewTurn,
    canBeAutomatic: Boolean,
    iconModifier: Modifier,
    onTurn: (LiveViewTurn) -> Unit,
) {
    val shown = if (turn == LiveViewTurn.Auto && !canBeAutomatic) LiveViewTurn.Landscape else turn
    val (icon, name) = when (shown) {
        LiveViewTurn.Auto -> R.drawable.ic_remote_turn_auto to R.string.remote_turn_auto
        LiveViewTurn.Landscape -> R.drawable.ic_remote_turn_landscape to R.string.remote_turn_landscape
        LiveViewTurn.TurnedLeft -> R.drawable.ic_remote_turn_left to R.string.remote_turn_left
        LiveViewTurn.TurnedRight -> R.drawable.ic_remote_turn_right to R.string.remote_turn_right
    }
    val value = stringResource(name)
    IconButton(
        onClick = { onTurn(shown.next(canBeAutomatic)) },
        modifier = Modifier.semantics { stateDescription = value },
    ) {
        Icon(painterResource(icon), stringResource(R.string.remote_turn), iconModifier)
    }
}

/** The camera has no separate flag for "off"; its label is the only sign. */
private val RemoteSetting.isOn: Boolean
    get() = current != null && !current?.label.equals("Off", ignoreCase = true)

@Composable
private fun QuickSetting(
    setting: RemoteSetting,
    @DrawableRes icon: Int,
    iconModifier: Modifier,
    onSet: (SettingId, SettingOption) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val value = setting.current?.label ?: stringResource(R.string.remote_value_unknown_description)
    val locked = setting.options.isEmpty()
    val state = if (locked) stringResource(R.string.remote_value_locked, value) else value
    Box {
        IconToggleButton(
            checked = setting.isOn,
            onCheckedChange = { open = true },
            enabled = !locked,
            // It opens a menu, so its state is the value rather than on or off.
            modifier = Modifier.semantics {
                role = Role.DropdownList
                stateDescription = state
            },
        ) {
            Icon(painterResource(icon), stringResource(setting.id.nameRes), iconModifier)
        }
        OptionsMenu(setting, open, onDismiss = { open = false }, onSet)
    }
}

@Composable
private fun OptionsMenu(
    setting: RemoteSetting,
    open: Boolean,
    onDismiss: () -> Unit,
    onSet: (SettingId, SettingOption) -> Unit,
) {
    DropdownMenu(open && setting.options.isNotEmpty(), onDismiss) {
        setting.options.forEach { option ->
            val current = option.raw == setting.current?.raw
            DropdownMenuItem(
                text = { Text(option.label) },
                onClick = {
                    onDismiss()
                    if (!current) onSet(setting.id, option)
                },
                modifier = Modifier.semantics { selected = current },
                trailingIcon = if (current) {
                    { Icon(painterResource(R.drawable.ic_remote_check), contentDescription = null) }
                } else {
                    null
                },
            )
        }
    }
}

// -- Settings strip ------------------------------------------------------------------------------

@Composable
internal fun SettingsStrip(
    state: RemoteUiState,
    uprightAngle: () -> Float,
    onTap: (SettingId) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth().heightIn(min = STRIP_HEIGHT)) {
        // Out of live view the values may no longer be true.
        if (!state.live) return@Row
        STRIP.forEach { (id, caption) ->
            val setting = state.settings[id] ?: return@forEach
            StripValue(
                setting = setting,
                caption = stringResource(caption),
                open = state.openDial == id,
                uprightAngle = uprightAngle,
                onTap = { onTap(id) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

internal val STRIP_HEIGHT = 64.dp

@Composable
private fun StripValue(
    setting: RemoteSetting,
    caption: String,
    open: Boolean,
    uprightAngle: () -> Float,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val locked = setting.options.isEmpty()
    val name = stringResource(setting.id.nameRes)
    val value = setting.current?.label ?: stringResource(R.string.remote_value_unknown_description)
    val state = if (locked) stringResource(R.string.remote_value_locked, value) else value
    val color = if (open) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
    Surface(
        color = if (open) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        contentColor = color,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier,
    ) {
        Column(
            Modifier
                .selectable(
                    selected = open,
                    enabled = !locked,
                    role = Role.Button,
                    onClick = onTap,
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = name
                    stateDescription = state
                    if (locked) disabled()
                }
                .heightIn(min = STRIP_HEIGHT)
                .padding(horizontal = 2.dp)
                .alpha(if (locked) LOCKED_ALPHA else 1f)
                .uprightIn(uprightAngle),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Row(
                Modifier.clearAndSetSemantics {},
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (locked) {
                    Icon(painterResource(R.drawable.ic_remote_lock), contentDescription = null, Modifier.size(12.dp))
                }
                Text(caption, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
            Text(
                setting.current?.shortLabel ?: stringResource(R.string.remote_value_unknown),
                Modifier.clearAndSetSemantics {},
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis,
                maxLines = 2,
            )
        }
    }
}

// -- Overflow sheet ------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MoreSettingsSheet(
    settings: Map<SettingId, RemoteSetting>,
    onSet: (SettingId, SettingOption) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            SHEET.forEach { id -> settings[id]?.let { SettingRow(it, onSet) } }
        }
    }
}

@Composable
private fun SettingRow(setting: RemoteSetting, onSet: (SettingId, SettingOption) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val locked = setting.options.isEmpty()
    val value = setting.current?.label ?: stringResource(R.string.remote_value_unknown_description)
    Box {
        ListItem(
            onClick = { open = true },
            enabled = !locked,
            supportingContent = {
                Text(if (locked) stringResource(R.string.remote_value_locked, value) else value)
            },
            trailingContent = if (locked) {
                { Icon(painterResource(R.drawable.ic_remote_lock), contentDescription = null) }
            } else {
                null
            },
        ) {
            Text(stringResource(setting.id.nameRes))
        }
        OptionsMenu(setting, open, onDismiss = { open = false }, onSet)
    }
}

// -- Bottom controls -----------------------------------------------------------------------------

@Composable
internal fun BottomControls(
    state: RemoteUiState,
    press: ShutterPress,
    onPress: () -> Boolean,
    uprightAngle: () -> Float,
    reduceMotion: Boolean,
    onOpenLastShot: (LastShot) -> Unit,
    onMode: (ShootingMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f), Alignment.Center) {
            LastShotButton(
                shot = state.lastShot,
                // Opening the viewer would end the recording or lose the photo being taken.
                enabled = !state.recording && !state.busy,
                uprightAngle = uprightAngle,
                reduceMotion = reduceMotion,
                onOpen = onOpenLastShot,
            )
        }
        ShutterButton(state, press, onPress, uprightAngle, reduceMotion)
        Box(Modifier.weight(1f), Alignment.Center) {
            ModeSwitch(
                mode = state.mode,
                enabled = !state.recording && !state.busy,
                uprightAngle = uprightAngle,
                onMode = onMode,
            )
        }
    }
}

@Composable
private fun LastShotButton(
    shot: LastShot?,
    enabled: Boolean,
    uprightAngle: () -> Float,
    reduceMotion: Boolean,
    onOpen: (LastShot) -> Unit,
) {
    val sizePx = with(LocalDensity.current) { THUMBNAIL_SIZE.roundToPx() }
    val thumbnail by produceState<ImageBitmap?>(null, shot, sizePx) {
        value = shot?.let { decodeThumbnail(it, sizePx) }
    }
    Surface(
        onClick = { shot?.let(onOpen) },
        enabled = enabled && shot?.handle != null,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.size(THUMBNAIL_SIZE),
    ) {
        // The new photo arrives where it will stay, from just under full size.
        AnimatedContent(
            targetState = thumbnail,
            transitionSpec = {
                val enter = fadeIn(tween(200, easing = LinearOutSlowInEasing))
                val scale = scaleIn(tween(200, easing = LinearOutSlowInEasing), initialScale = 0.9f)
                (if (reduceMotion) enter else enter + scale) togetherWith fadeOut(tween(150))
            },
            label = "last shot",
        ) { image ->
            val description = stringResource(
                if (shot == null) R.string.remote_no_last_shot else R.string.remote_last_shot,
            )
            Box(Modifier.fillMaxSize().uprightIn(uprightAngle), Alignment.Center) {
                if (image != null) {
                    Image(image, description, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Icon(painterResource(R.drawable.ic_remote_image), description)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModeSwitch(
    mode: ShootingMode,
    enabled: Boolean,
    uprightAngle: () -> Float,
    onMode: (ShootingMode) -> Unit,
) {
    SingleChoiceSegmentedButtonRow(Modifier.widthIn(max = 120.dp)) {
        ShootingMode.entries.forEachIndexed { index, entry ->
            val photo = entry == ShootingMode.Photo
            SegmentedButton(
                selected = mode == entry,
                onClick = { onMode(entry) },
                shape = SegmentedButtonDefaults.itemShape(index, ShootingMode.entries.size),
                enabled = enabled,
                icon = {},
            ) {
                Icon(
                    painterResource(if (photo) R.drawable.ic_remote_photo_camera else R.drawable.ic_remote_videocam),
                    stringResource(if (photo) R.string.remote_mode_photo else R.string.remote_mode_video),
                    Modifier.uprightIn(uprightAngle),
                )
            }
        }
    }
}
