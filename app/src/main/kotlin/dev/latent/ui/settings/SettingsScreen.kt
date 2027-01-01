package dev.latent.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.provider.Settings
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.latent.AppGraph
import dev.latent.LocalAppGraph
import dev.latent.R
import dev.latent.link.BlockReason
import dev.latent.link.GeotagState
import dev.latent.link.GeotagWait
import dev.latent.link.GeotagWarnings
import dev.latent.link.LinkState
import dev.latent.link.fake.FakeCameraLink
import dev.latent.link.problem
import dev.latent.link.real.GeotagService
import dev.latent.settings.AppSettings
import dev.latent.settings.CameraLook
import dev.latent.settings.LensHood
import dev.latent.ui.common.displayName
import dev.latent.ui.common.openAppSettings
import dev.latent.ui.common.openSystemPage
import dev.latent.ui.common.openWebPage
import dev.latent.ui.common.rememberPermissionState
import dev.latent.ui.common.rosterMatch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.IOException

/** Forgetting the camera needs no callback: the nav graph reacts to it. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
) {
    val graph = LocalAppGraph.current
    // Null for the first few milliseconds. Drawing defaults then would make the switches jump.
    val values by remember(graph) { graph.settings.values() }.collectAsStateWithLifecycle(null)
    val snackbar = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val background = MaterialTheme.colorScheme.surface

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = background,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painterResource(R.drawable.ic_setup_arrow_back),
                            contentDescription = stringResource(R.string.setup_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = background,
                    scrolledContainerColor = background,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            values?.let {
                CameraSection(graph, it)
                GeotaggingSection(graph, it, enabled = it.geotagging)
                ConnectionSection(graph, it)
                RemoteSection(graph, it)
                TroubleshootingSection(graph, it, snackbar)
                AboutSection()
            }
        }
    }
}

private data class SettingsValues(
    val geotagging: Boolean,
    val gridOverlay: Boolean,
    val volumeKeyShutter: Boolean,
    val autoConnectWifi: Boolean,
    val demoMode: Boolean,
    val look: CameraLook = CameraLook(),
    val geotagNotification: Boolean = true,
    val geotagWarning: Boolean = false,
)

private fun AppSettings.values(): Flow<SettingsValues> =
    combine(geotagging, gridOverlay, volumeKeyShutter, autoConnectWifi, demoMode, ::SettingsValues)
        .combine(cameraLook) { values, look -> values.copy(look = look) }
        .combine(geotagNotification) { values, shown -> values.copy(geotagNotification = shown) }
        .combine(geotagWarning) { values, on -> values.copy(geotagWarning = on) }

@Composable
private fun CameraSection(graph: AppGraph, values: SettingsValues) {
    val context = LocalContext.current
    val paired by graph.link.paired.collectAsStateWithLifecycle()
    val state by graph.link.state.collectAsStateWithLifecycle()
    var confirmForget by rememberSaveable { mutableStateOf(false) }
    var choosingHood by rememberSaveable { mutableStateOf(false) }
    // Gone for a moment while the nav graph leads back to pairing.
    val camera = paired ?: return
    val takesHoods = remember(camera) { camera.rosterMatch().takesHoods }

    SettingsGroup(stringResource(R.string.settings_camera), buildList {
        val fix = (state as? LinkState.Blocked)?.let { blocked -> { context.openFixFor(blocked.reason) } }
        item(camera.displayName, linkStateText(state), onClick = fix)
        if (takesHoods) {
            item(
                title = stringResource(R.string.settings_hood),
                supporting = stringResource(values.look.hood.label),
                onClick = { choosingHood = true },
            )
        }
        item(stringResource(R.string.settings_forget), onClick = { confirmForget = true })
    })

    if (choosingHood && takesHoods) {
        ChoiceDialog(
            title = stringResource(R.string.settings_hood),
            text = stringResource(R.string.settings_hood_text),
            options = LensHood.entries.map { it to stringResource(it.label) },
            selected = values.look.hood,
            onSelect = {
                choosingHood = false
                graph.scope.launch { graph.settings.setLensHood(it) }
            },
            onDismiss = { choosingHood = false },
        )
    }
    if (confirmForget) {
        ConfirmDialog(
            title = stringResource(R.string.settings_forget_title, camera.displayName),
            text = stringResource(R.string.settings_forget_text),
            confirm = stringResource(R.string.settings_forget_confirm),
            dismiss = stringResource(R.string.settings_cancel),
            onConfirm = {
                confirmForget = false
                // Not the screen's scope: this screen goes away as soon as the pairing does.
                graph.scope.launch { graph.link.forget() }
            },
            onDismiss = { confirmForget = false },
        )
    }
}

@Composable
private fun linkStateText(state: LinkState): String = when (state) {
    LinkState.Unpaired -> stringResource(R.string.settings_link_unpaired)
    is LinkState.Blocked -> stringResource(
        when (state.reason) {
            BlockReason.BluetoothOff -> R.string.settings_link_bluetooth_off
            BlockReason.MissingPermission -> R.string.settings_link_missing_permission
        },
    )
    LinkState.Searching -> stringResource(R.string.settings_link_searching)
    is LinkState.Bluetooth -> state.batteryPercent?.let {
        stringResource(R.string.settings_link_bluetooth_battery, it)
    } ?: stringResource(R.string.settings_link_bluetooth)
    is LinkState.WifiStarting -> stringResource(R.string.settings_link_wifi_starting)
    is LinkState.Wifi -> stringResource(R.string.settings_link_wifi)
    is LinkState.Failed -> stringResource(R.string.settings_link_failed)
}

private fun Context.openFixFor(reason: BlockReason) = when (reason) {
    // Asking directly needs the Bluetooth permission, which may be gone as well.
    BlockReason.BluetoothOff -> openSystemPage(Settings.ACTION_BLUETOOTH_SETTINGS)
    BlockReason.MissingPermission -> openAppSettings()
}

@Composable
private fun GeotaggingSection(graph: AppGraph, values: SettingsValues, enabled: Boolean) {
    val context = LocalContext.current
    val locationOn = rememberDeviceLocationOn()
    val state by graph.link.geotagging.collectAsStateWithLifecycle()
    val notices = rememberNotices()
    val askToNotify = rememberPermissionState(notificationPermission)
    fun store(on: Boolean) {
        graph.scope.launch { graph.settings.setGeotagging(on) }
    }
    val setup = rememberGeotaggingSetup(onAllowed = { store(true) })
    // The permissions can be taken away in the system settings while the stored choice stays on.
    val running = enabled && setup.lost == null
    val missing = setup.missing ?: setup.lost?.takeIf { enabled }

    SettingsGroup(stringResource(R.string.settings_geotagging), buildList {
        switch(
            title = stringResource(R.string.settings_geotagging_switch),
            supporting = when {
                !enabled -> stringResource(R.string.settings_geotagging_off)
                !running -> stringResource(R.string.settings_geotagging_stopped)
                !locationOn -> stringResource(R.string.settings_geotagging_no_location)
                else -> geotagStateText(state)
            },
            checked = enabled,
            onCheckedChange = { on -> if (on) setup.turnOn() else store(false) },
        )
        if (!running && missing != null) {
            item(
                title = stringResource(R.string.settings_open_app_settings),
                supporting = when (missing) {
                    GeotagPermission.Location -> stringResource(R.string.settings_missing_location)
                    else -> stringResource(R.string.settings_missing_background, allTheTimeLabel())
                },
                onClick = context::openAppSettings,
            )
        }
        if (running && !locationOn) {
            item(
                title = stringResource(R.string.settings_turn_on_location),
                supporting = stringResource(R.string.settings_turn_on_location_text),
                onClick = { context.openSystemPage(Settings.ACTION_LOCATION_SOURCE_SETTINGS) },
            )
        }
        if (enabled) {
            val shown = values.geotagNotification
            switch(
                title = stringResource(R.string.settings_geotag_notification),
                supporting = stringResource(
                    when {
                        !notices.allowed -> R.string.settings_geotag_notification_none
                        shown -> R.string.settings_geotag_notification_text
                        notices.quietIsOff -> R.string.settings_geotag_notification_gone
                        else -> R.string.settings_geotag_notification_quiet
                    },
                ),
                checked = shown,
                onCheckedChange = { graph.scope.launch { graph.settings.setGeotagNotification(it) } },
            )
            if (!shown && notices.allowed && !notices.quietIsOff) {
                item(
                    title = stringResource(R.string.settings_geotag_hide),
                    supporting = stringResource(R.string.settings_geotag_hide_text),
                    onClick = {
                        GeotagService.createChannels(context)
                        context.openChannelSettings(GeotagService.QUIET_CHANNEL)
                    },
                )
            }
            switch(
                title = stringResource(R.string.settings_geotag_warning),
                supporting = stringResource(R.string.settings_geotag_warning_text),
                checked = values.geotagWarning,
                onCheckedChange = {
                    graph.scope.launch { graph.settings.setGeotagWarning(it) }
                    if (it) {
                        GeotagWarnings.createChannel(context)
                        if (!askToNotify.isGranted) askToNotify.request()
                    }
                },
            )
            if (values.geotagWarning && !(notices.allowed && notices.canWarn)) {
                item(
                    title = stringResource(R.string.settings_geotag_warning_blocked),
                    supporting = stringResource(R.string.settings_geotag_warning_blocked_text),
                    onClick = { if (notices.allowed) context.openChannelSettings(GeotagWarnings.CHANNEL) else context.openNotificationSettings() },
                )
            }
        }
    })

    if (setup.explaining) {
        ConfirmDialog(
            title = stringResource(R.string.settings_disclosure_title),
            text = stringResource(R.string.settings_disclosure_text, allTheTimeLabel()),
            confirm = stringResource(R.string.settings_disclosure_confirm),
            dismiss = stringResource(R.string.settings_disclosure_dismiss),
            onConfirm = setup::accept,
            onDismiss = setup::decline,
        )
    }
}

/** The system's own, localised name for the option the user has to pick. */
@Composable
private fun allTheTimeLabel(): String = LocalContext.current.packageManager.backgroundPermissionOptionLabel.toString()

@Composable
private fun geotagStateText(state: GeotagState): String {
    fun time(millis: Long, context: Context) = DateUtils.formatDateTime(
        context, millis,
        if (DateUtils.isToday(millis)) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE,
    )
    val context = LocalContext.current
    val sent: @Composable (Long) -> String = { stringResource(R.string.settings_geotagging_active, time(it, context)) }
    return when (state) {
        GeotagState.Off -> stringResource(R.string.settings_geotagging_starting)
        is GeotagState.Active -> sent(state.lastSyncMillis)
        is GeotagState.Waiting -> {
            val why = when (state.reason) {
                GeotagWait.Camera -> stringResource(R.string.link_geotag_waiting_for_camera)
                GeotagWait.Wifi -> stringResource(R.string.link_geotag_wifi)
                GeotagWait.Request -> stringResource(R.string.link_geotag_waiting_for_request)
                GeotagWait.Fix -> stringResource(R.string.settings_geotagging_waiting_fix, time(state.sinceMillis, context))
                else -> stringResource(state.reason.problem)
            }
            listOfNotNull("$why.", state.lastSyncMillis?.let { sent(it) }).joinToString("\n")
        }
    }
}

@Composable
private fun ConnectionSection(graph: AppGraph, values: SettingsValues) {
    SettingsGroup(stringResource(R.string.settings_connection), buildList {
        switch(
            title = stringResource(R.string.settings_auto_connect),
            supporting = stringResource(R.string.settings_auto_connect_text),
            checked = values.autoConnectWifi,
            onCheckedChange = { graph.scope.launch { graph.settings.setAutoConnectWifi(it) } },
        )
    })
}

@Composable
private fun RemoteSection(graph: AppGraph, values: SettingsValues) {
    SettingsGroup(stringResource(R.string.remote_title), buildList {
        switch(
            title = stringResource(R.string.settings_volume_shutter),
            supporting = stringResource(R.string.settings_volume_shutter_text),
            checked = values.volumeKeyShutter,
            onCheckedChange = { graph.scope.launch { graph.settings.setVolumeKeyShutter(it) } },
        )
        switch(
            title = stringResource(R.string.settings_grid_overlay),
            supporting = stringResource(R.string.settings_grid_overlay_text),
            checked = values.gridOverlay,
            onCheckedChange = { graph.scope.launch { graph.settings.setGridOverlay(it) } },
        )
    })
}

@Composable
private fun TroubleshootingSection(graph: AppGraph, values: SettingsValues, snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var sharing by remember { mutableStateOf(false) }
    var restarting by remember { mutableStateOf(false) }

    SettingsGroup(stringResource(R.string.settings_troubleshooting), buildList {
        item(
            title = stringResource(R.string.settings_share_log),
            supporting = stringResource(R.string.settings_share_log_text),
            enabled = !sharing,
            onClick = {
                sharing = true
                scope.launch {
                    val shared = try {
                        context.startActivity(graph.diagnostics.createShareIntent(context))
                        true
                    } catch (_: IOException) {
                        false
                    } catch (_: ActivityNotFoundException) {
                        false
                    } finally {
                        sharing = false
                    }
                    if (!shared) snackbar.showSnackbar(resources.getString(R.string.settings_share_log_failed))
                }
            },
        )
        item(
            title = stringResource(R.string.settings_clear_log),
            onClick = {
                graph.diagnostics.clear()
                scope.launch { snackbar.showSnackbar(resources.getString(R.string.settings_log_cleared)) }
            },
        )
        switch(
            title = stringResource(R.string.settings_demo),
            supporting = stringResource(R.string.settings_demo_text),
            checked = values.demoMode,
            onCheckedChange = { graph.scope.launch { graph.settings.setDemoMode(it) } },
        )
        // The graph picks its link when the process starts, so the link tells what is running now.
        if (values.demoMode != (graph.link is FakeCameraLink)) {
            item(
                title = stringResource(R.string.settings_restart),
                supporting = stringResource(
                    if (values.demoMode) R.string.settings_restart_demo_on else R.string.settings_restart_demo_off,
                ),
                enabled = !restarting,
                onClick = {
                    restarting = true
                    graph.scope.launch { restartApp(context.applicationContext, graph.link) }
                },
            )
        }
    })
}

@Composable
private fun AboutSection() {
    val context = LocalContext.current
    SettingsGroup(stringResource(R.string.settings_about), buildList {
        item(stringResource(R.string.settings_version), appVersion)
        item(stringResource(R.string.settings_credits), stringResource(R.string.settings_credits_text))
        item(stringResource(R.string.settings_privacy), onClick = { context.openWebPage("$SOURCE/blob/main/PRIVACY.md") })
        item(stringResource(R.string.settings_source), onClick = { context.openWebPage(SOURCE) })
    })
}

/** Google Play requires a way to the privacy policy from inside the app. */
private const val SOURCE = "https://github.com/PeanutButte7/latent"

private val LensHood.label: Int
    @StringRes get() = when (this) {
        LensHood.None -> R.string.settings_hood_none
        LensHood.Round -> R.string.settings_hood_round
        LensHood.Vented -> R.string.settings_hood_vented
        LensHood.Slotted -> R.string.settings_hood_slotted
    }

/** One of a few [options]. Choosing one is the answer, so there is no button to confirm it. */
@Composable
private fun <T> ChoiceDialog(
    title: String,
    text: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(text, Modifier.padding(bottom = 8.dp))
                Column(Modifier.selectableGroup()) {
                    options.forEach { (option, label) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .selectable(option == selected, role = Role.RadioButton) { onSelect(option) },
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(option == selected, onClick = null)
                            Text(label, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

@Composable
private fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    dismiss: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        // With a large font the explanation is longer than the screen, and all of it must be readable.
        text = { Text(text, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text(dismiss) } },
    )
}
