package dev.rangefinder.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.rangefinder.R
import dev.rangefinder.media.ImportManager
import dev.rangefinder.media.ImportPhase
import dev.rangefinder.media.ImportStatus
import dev.rangefinder.media.fraction
import dev.rangefinder.media.position
import dev.rangefinder.media.resultLines
import dev.rangefinder.ui.common.ConnectIndicator

/** The connection, always, and the imports below it while there is something to say about them. */
@Composable
internal fun StatusRows(
    status: ConnectionStatus,
    cameraName: String,
    /** False when the page below already offers it. */
    showAction: Boolean,
    onAction: (StatusAction) -> Unit,
    imports: ImportManager,
) {
    Column(Modifier.fillMaxWidth()) {
        StatusRow(
            text = statusText(status, cameraName),
            action = status.action.takeIf { showAction }?.let { stringResource(it.label) },
            onAction = { status.action?.let(onAction) },
        )
        if (status.busy) {
            val modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            ConnectIndicator(
                indeterminate = { LinearWavyProgressIndicator(modifier) },
                determinate = { progress -> LinearWavyProgressIndicator(progress, modifier) },
            )
        }
        ImportRow(imports)
    }
}

@Composable
private fun ImportRow(imports: ImportManager) {
    val queue by imports.queue.collectAsState()
    val phase by imports.phase.collectAsState()
    val progress = imports.progress.collectAsState()
    val problems = queue.count(ImportStatus.Failed) + queue.count(ImportStatus.Refused)
    // Success needs no message: the photos in the grid get their badge.
    AnimatedVisibility(queue.isActive || problems > 0) {
        when {
            phase == ImportPhase.Waiting || phase == ImportPhase.RemoteOpen -> StatusRow(
                text = if (phase == ImportPhase.RemoteOpen) stringResource(R.string.library_import_paused_remote)
                else pluralStringResource(R.plurals.library_import_left, queue.remaining, queue.remaining),
                action = stringResource(R.string.library_cancel_import),
                onAction = imports::cancelAll,
            )
            queue.isActive -> Column {
                StatusRow(
                    text = stringResource(R.string.library_importing, queue.position, queue.total),
                    action = stringResource(R.string.library_action_cancel),
                    onAction = imports::cancelAll,
                )
                LinearWavyProgressIndicator(
                    progress = { queue.fraction(progress.value) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            else -> {
                val canRetry = queue.count(ImportStatus.Failed) > 0
                StatusRow(
                    text = queue.resultLines(LocalResources.current).joinToString("\n"),
                    action = if (canRetry) stringResource(R.string.library_action_retry) else null,
                    onAction = imports::retryFailed,
                    secondAction = stringResource(R.string.library_action_dismiss),
                    onSecondAction = imports::dismissFinished,
                )
            }
        }
    }
}

@Composable
private fun StatusRow(
    text: String,
    action: String?,
    onAction: () -> Unit,
    secondAction: String? = null,
    onSecondAction: () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (secondAction != null) TextButton(onSecondAction) { Text(secondAction) }
        if (action != null) TextButton(onAction) { Text(action) }
    }
}

/** Fills the page when there are no photos to show from the camera. */
@Composable
internal fun ConnectionPage(status: ConnectionStatus, bottomPadding: Dp, onAction: (StatusAction) -> Unit) {
    MessagePage(
        icon = if (status.connected) R.drawable.ic_library_photos else R.drawable.ic_library_disconnected,
        busy = status.busy,
        title = stringResource(status.title),
        hint = status.hint?.let { stringResource(it) },
        bottomPadding = bottomPadding,
        action = status.pageAction?.let { stringResource(it.label) },
        onAction = { status.pageAction?.let(onAction) },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MessagePage(
    icon: Int,
    title: String,
    hint: String?,
    bottomPadding: Dp,
    action: String? = null,
    onAction: () -> Unit = {},
    busy: Boolean = false,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 32.dp, top = 48.dp, end = 32.dp, bottom = bottomPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (busy) {
            LoadingIndicator(Modifier.size(48.dp))
        } else {
            Icon(
                painterResource(icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(48.dp),
            )
        }
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (hint != null) {
            Text(
                hint,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (action != null) Button(onAction) { Text(action) }
    }
}

@Composable
private fun statusText(status: ConnectionStatus, cameraName: String): String =
    // Texts without placeholders ignore the arguments.
    if (status.battery == null) stringResource(status.text, cameraName)
    else stringResource(status.text, cameraName, status.battery)
