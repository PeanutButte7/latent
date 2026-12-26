package dev.rangefinder.ui.pairing

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.rangefinder.R
import dev.rangefinder.link.LinkPermissions
import dev.rangefinder.ui.common.PermissionState
import dev.rangefinder.ui.common.PermissionStatus
import dev.rangefinder.ui.common.groupedListColors
import dev.rangefinder.ui.common.rememberPermissionState

/** What must be in place before the link may scan and pair. */
internal class SetupAccess(
    val permissions: PermissionState,
    val bluetoothOn: Boolean,
    val turnOnBluetooth: () -> Unit,
) {
    val isReady get() = permissions.isGranted && bluetoothOn
}

// Requested together: Android files all three under "Nearby devices" and shows a single dialog.
private val setupPermissions = LinkPermissions.bluetooth + LinkPermissions.nearbyWifi

@Composable
internal fun rememberSetupAccess(): SetupAccess {
    // The result needs no handling: rememberBluetoothOn follows the actual state.
    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    return SetupAccess(
        permissions = rememberPermissionState(setupPermissions),
        bluetoothOn = rememberBluetoothOn(),
        turnOnBluetooth = { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) },
    )
}

@Composable
internal fun WelcomeStep(onStart: () -> Unit) {
    SetupPage(
        title = stringResource(R.string.setup_welcome_title),
        actions = { PrimaryAction(R.string.setup_welcome_start, onStart) },
    ) {
        BodyText(stringResource(R.string.setup_welcome_body))
        BodyText(stringResource(R.string.setup_welcome_next))
    }
}

@Composable
internal fun AccessStep(access: SetupAccess, onBack: () -> Unit) {
    val permissions = access.permissions
    // Once everything is in place this page is on its way out: keep showing what it last showed.
    var onlyBluetoothMissing by remember { mutableStateOf(permissions.isGranted) }
    if (!access.isReady) onlyBluetoothMissing = permissions.isGranted
    when {
        !onlyBluetoothMissing -> {
            val blocked = permissions.status == PermissionStatus.PermanentlyDenied
            SetupPage(
                title = stringResource(R.string.setup_access_title),
                onBack = onBack,
                actions = {
                    if (blocked) {
                        PrimaryAction(R.string.setup_open_app_settings, permissions::openAppSettings)
                    } else {
                        PrimaryAction(R.string.setup_access_allow, permissions::request)
                    }
                },
            ) {
                BodyText(
                    stringResource(
                        if (blocked) R.string.setup_access_blocked else R.string.setup_access_body,
                    ),
                )
                AccessReasons()
            }
        }
        else -> SetupPage(
            title = stringResource(R.string.setup_bluetooth_off_title),
            onBack = onBack,
            actions = { PrimaryAction(R.string.setup_bluetooth_turn_on, access.turnOnBluetooth) },
        ) {
            BodyText(stringResource(R.string.setup_bluetooth_off_body))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AccessReasons() {
    val needsWifiPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val count = if (needsWifiPermission) 2 else 1
    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        SegmentedListItem(
            shapes = ListItemDefaults.segmentedShapes(0, count),
            colors = groupedListColors(),
            leadingContent = { Icon(painterResource(R.drawable.ic_setup_bluetooth), contentDescription = null) },
            supportingContent = { Text(stringResource(R.string.setup_access_bluetooth_reason)) },
        ) { Text(stringResource(R.string.setup_access_bluetooth)) }
        if (needsWifiPermission) {
            SegmentedListItem(
                shapes = ListItemDefaults.segmentedShapes(1, count),
                colors = groupedListColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_setup_wifi), contentDescription = null) },
                supportingContent = { Text(stringResource(R.string.setup_access_wifi_reason)) },
            ) { Text(stringResource(R.string.setup_access_wifi)) }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PrepareStep(onBack: () -> Unit, onNext: () -> Unit) {
    SetupPage(
        title = stringResource(R.string.setup_prepare_title),
        onBack = onBack,
        actions = { PrimaryAction(R.string.setup_prepare_next, onNext) },
    ) {
        BodyText(stringResource(R.string.setup_prepare_body))
        val steps = stringArrayResource(R.array.setup_prepare_steps)
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            steps.forEachIndexed { index, step ->
                SegmentedListItem(
                    shapes = ListItemDefaults.segmentedShapes(index, steps.size),
                    colors = groupedListColors(),
                    leadingContent = {
                        Text(
                            stringResource(R.string.setup_prepare_step_number, index + 1),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    },
                ) { Text(step) }
            }
        }
        BodyText(stringResource(R.string.setup_prepare_old_pairing))
    }
}

/** One page of the flow: large title, scrolling content, actions pinned at the bottom. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SetupPage(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable ColumnScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val background = MaterialTheme.colorScheme.surface
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = background,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(
                                painterResource(R.drawable.ic_setup_arrow_back),
                                contentDescription = stringResource(R.string.setup_back),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = background,
                    scrolledContainerColor = background,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = actions,
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
internal fun BodyText(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyLarge,
    )
}

@Composable
internal fun PrimaryAction(@StringRes label: Int, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth()) { Text(stringResource(label)) }
}

@Composable
internal fun SecondaryAction(@StringRes label: Int, onClick: () -> Unit) {
    TextButton(onClick, Modifier.fillMaxWidth()) { Text(stringResource(label)) }
}
