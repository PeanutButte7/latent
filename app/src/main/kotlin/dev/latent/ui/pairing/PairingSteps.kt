package dev.latent.ui.pairing

import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.latent.R
import dev.latent.link.LinkPermissions
import dev.latent.ui.common.PermissionState
import dev.latent.ui.common.PermissionStatus
import dev.latent.ui.common.groupedListColors
import dev.latent.ui.common.openSystemPage
import dev.latent.ui.common.rememberPermissionState
import dev.latent.ui.home.hero.SetupStage
import dev.latent.ui.home.hero.spinsRow
import dev.latent.ui.home.hero.turnsHero
import dev.latent.ui.home.homeHeroTop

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
    val context = LocalContext.current
    // The result needs no handling: rememberBluetoothOn follows the actual state.
    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    return SetupAccess(
        permissions = rememberPermissionState(setupPermissions),
        bluetoothOn = rememberBluetoothOn(),
        turnOnBluetooth = {
            try {
                enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (_: ActivityNotFoundException) {
                context.openSystemPage(Settings.ACTION_BLUETOOTH_SETTINGS)
            }
        },
    )
}

/** The demo camera is for whoever has no camera at hand. [inDemo] it is in use already, and there has to be a way back. */
@Composable
internal fun WelcomeStep(onStart: () -> Unit, inDemo: Boolean, onSwitchDemo: () -> Unit) {
    SetupPage(
        title = stringResource(R.string.setup_welcome_title),
        stage = SetupStage.Intro,
        actions = {
            PrimaryAction(R.string.setup_welcome_start, onStart)
            SecondaryAction(if (inDemo) R.string.setup_welcome_demo_off else R.string.setup_welcome_demo, onSwitchDemo)
        },
    ) {
        BodyText(stringResource(R.string.setup_welcome_body))
        BodyText(stringResource(R.string.setup_welcome_next))
        BodyText(stringResource(R.string.setup_welcome_tested))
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
                stage = SetupStage.Blocked,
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
            stage = SetupStage.Blocked,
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
        stage = SetupStage.Prepare,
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
        BodyText(stringResource(R.string.setup_prepare_other_cameras))
        BodyText(stringResource(R.string.setup_prepare_old_pairing))
    }
}

/**
 * One page of the flow: the camera as [stage] has it, the title, scrolling content, and actions pinned at the bottom.
 * Without the model it has a large title at the top instead.
 */
@Composable
internal fun SetupPage(
    title: String,
    stage: SetupStage,
    onBack: (() -> Unit)? = null,
    actions: @Composable ColumnScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val hero = LocalSetupHero.current
    if (hero != null) HeroPage(hero, title, stage, onBack, actions, content) else TitlePage(title, onBack, actions, content)
}

/** The page has no background: the model is behind it, and scrolls along. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HeroPage(
    hero: SetupHero,
    title: String,
    stage: SetupStage,
    onBack: (() -> Unit)?,
    actions: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val background = MaterialTheme.colorScheme.surface
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { if (onBack != null) BackButton(onBack) },
                colors = TopAppBarDefaults.topAppBarColors(
                    // The view of the model begins behind the bar. What scrolls there disappears.
                    containerColor = background.copy(alpha = 0f),
                    scrolledContainerColor = background,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = { Actions(actions) },
    ) { padding ->
        // The last step has it where Home will have it.
        val lower = if (stage == SetupStage.Paired) homeHeroTop() - TopAppBarDefaults.TopAppBarExpandedHeight else 0.dp
        val scroll = rememberScrollState()
        if (LocalIsCurrentStep.current) {
            val place = SetupPlace(with(LocalDensity.current) { (padding.calculateTopPadding() + lower).roundToPx() }, scroll)
            LaunchedEffect(hero, stage, place) { hero.show(stage, place) }
        }
        val row = hero.row.takeIf { stage == SetupStage.Intro }
        val touch = if (row != null) Modifier.spinsRow(row) else Modifier.turnsHero(hero.motion, hero.view)
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(scroll)) {
            Spacer(Modifier.fillMaxWidth().height(lower + hero.room).then(touch))
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                content()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TitlePage(
    title: String,
    onBack: (() -> Unit)?,
    actions: @Composable ColumnScope.() -> Unit,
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
                navigationIcon = { if (onBack != null) BackButton(onBack) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = background,
                    scrolledContainerColor = background,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = { Actions(actions) },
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
private fun BackButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(painterResource(R.drawable.ic_setup_arrow_back), contentDescription = stringResource(R.string.setup_back))
    }
}

@Composable
private fun Actions(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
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
