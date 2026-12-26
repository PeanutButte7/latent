package dev.rangefinder.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.rangefinder.R
import dev.rangefinder.media.ImportManager
import dev.rangefinder.media.ImportPhase
import dev.rangefinder.media.ImportQueue
import dev.rangefinder.media.ImportStatus
import dev.rangefinder.media.NewSoFar
import dev.rangefinder.media.fraction
import dev.rangefinder.media.position
import dev.rangefinder.media.resultLines
import dev.rangefinder.ui.theme.connected

/** What the card on Home is about. Only one thing at a time, the most pressing. */
internal enum class CardTopic { None, Help, Importing, ImportPaused, ImportProblems, NewPhotos, Checking, UpToDate }

internal fun cardTopic(
    status: ConnectionStatus?, queue: ImportQueue, phase: ImportPhase, newPhotos: Int, isUpToDate: Boolean,
    isChecking: Boolean = false,
): CardTopic = when {
    status?.needsUser == true -> CardTopic.Help
    // Nothing about photos on the camera, nor an import, can be acted on without it.
    status?.canUseCamera != true -> CardTopic.None
    queue.isActive && phase == ImportPhase.Running -> CardTopic.Importing
    queue.isActive -> CardTopic.ImportPaused
    queue.count(ImportStatus.Failed) + queue.count(ImportStatus.Refused) > 0 -> CardTopic.ImportProblems
    newPhotos > 0 -> CardTopic.NewPhotos
    // A full card takes minutes to read. Saying so beats a page that looks as if nothing were new.
    isChecking -> CardTopic.Checking
    isUpToDate -> CardTopic.UpToDate
    else -> CardTopic.None
}

/**
 * The one thing that matters now: what the user has to do for the camera to connect, the import under way, or the
 * photos that wait for one. Not there at all if there is nothing to say.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HomeCard(
    status: ConnectionStatus?,
    imports: ImportManager,
    newPhotos: Int,
    isUpToDate: Boolean,
    checking: NewSoFar?,
    /** Whether photos other apps brought here are known, too. */
    seesAllPhotos: Boolean,
    onAction: (StatusAction) -> Unit,
    onImport: () -> Unit,
) {
    val queue by imports.queue.collectAsState()
    val phase by imports.phase.collectAsState()
    val progress = imports.progress.collectAsState()
    val motion = MaterialTheme.motionScheme
    AnimatedContent(
        cardTopic(status, queue, phase, newPhotos, isUpToDate, checking != null),
        Modifier.fillMaxWidth(),
        transitionSpec = {
            fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()) using
                SizeTransform { _, _ -> motion.defaultSpatialSpec() }
        },
        label = "card",
    ) { topic ->
        // What it said last stays while it leaves, instead of counting down to zero.
        val last = remember { Last(status, queue, newPhotos) }
        if (topic == cardTopic(status, queue, phase, newPhotos, isUpToDate, checking != null)) last.set(status, queue, newPhotos)
        when (topic) {
            CardTopic.None -> Box(Modifier.fillMaxWidth())
            CardTopic.Help -> last.status?.let { shown ->
                // The status above has announced it already. Without a connection what helps is the page's one button.
                Card(stringResource(shown.helpTitle), shown.hint?.let { stringResource(it) }, isNews = false) {
                    val action = shown.action.takeIf { shown.canUseCamera }
                    if (action != null) Button({ onAction(action) }, Modifier.align(Alignment.End).padding(top = 12.dp)) { Text(stringResource(action.label)) }
                }
            }
            CardTopic.Importing -> Card(
                stringResource(R.string.library_importing, last.queue.position, last.queue.total),
                action = { TextButton(imports::cancelAll) { Text(stringResource(R.string.home_stop)) } },
            ) {
                LinearWavyProgressIndicator(
                    progress = { queue.fraction(progress.value) },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                    color = MaterialTheme.colorScheme.connected,
                )
            }
            CardTopic.ImportPaused -> Card(
                stringResource(R.string.library_import_paused),
                pluralStringResource(R.plurals.library_import_left, last.queue.remaining, last.queue.remaining),
                action = { TextButton(imports::cancelAll) { Text(stringResource(R.string.home_stop)) } },
            )
            CardTopic.ImportProblems -> Card(
                stringResource(R.string.home_import_problems), last.queue.resultLines(LocalResources.current).joinToString("\n"),
            ) {
                Row(Modifier.align(Alignment.End).padding(top = 12.dp), Arrangement.spacedBy(8.dp)) {
                    TextButton(imports::dismissFinished) { Text(stringResource(R.string.library_action_dismiss)) }
                    if (last.queue.count(ImportStatus.Failed) > 0) {
                        FilledTonalButton(imports::retryFailed) { Text(stringResource(R.string.library_action_retry)) }
                    }
                }
            }
            CardTopic.NewPhotos -> Card(
                pluralStringResource(R.plurals.home_new_photos, last.newPhotos, last.newPhotos),
                stringResource(
                    when {
                        seesAllPhotos && checking == null -> R.string.home_new_photos_hint
                        seesAllPhotos -> R.string.home_new_photos_so_far
                        checking == null -> R.string.home_new_photos_hint_ours
                        else -> R.string.home_new_photos_so_far_ours
                    },
                ),
                action = { Button(onImport) { Text(stringResource(R.string.library_import)) } },
            )
            CardTopic.Checking -> Card(
                stringResource(R.string.home_checking),
                checking?.takeIf { it.total > 0 }?.let { stringResource(R.string.home_checked, it.checked, it.total) },
                isNews = false,
            )
            CardTopic.UpToDate -> Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp),
                Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
            ) {
                val color = MaterialTheme.colorScheme.onSurfaceVariant
                Icon(painterResource(R.drawable.ic_library_imported), contentDescription = null, Modifier.size(20.dp), color)
                Text(stringResource(R.string.home_up_to_date), color = color, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

private class Last(var status: ConnectionStatus?, var queue: ImportQueue, var newPhotos: Int) {
    fun set(status: ConnectionStatus?, queue: ImportQueue, newPhotos: Int) {
        this.status = status
        this.queue = queue
        this.newPhotos = newPhotos
    }
}

/** The container itself. [action] stands beside the words, [below] has the full width. */
@Composable
private fun Card(
    title: String,
    supporting: String? = null,
    action: (@Composable () -> Unit)? = null,
    isNews: Boolean = true,
    below: @Composable ColumnScope.() -> Unit = {},
) {
    Surface(Modifier.fillMaxWidth().padding(top = 16.dp), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).semantics { if (isNews) liveRegion = LiveRegionMode.Polite }) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    if (supporting != null) {
                        Text(
                            supporting, Modifier.padding(top = 2.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (action != null) Box(Modifier.padding(start = 16.dp)) { action() }
            }
            below()
        }
    }
}
