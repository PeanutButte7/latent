package dev.rangefinder.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.Canvas
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.rangefinder.R
import dev.rangefinder.ui.common.ConnectIndicator
import dev.rangefinder.ui.home.hero.LOW_BATTERY
import dev.rangefinder.ui.theme.connected

/**
 * Under the camera's name: its battery and how it is connected, a quieter line with more about that, and how
 * far along connecting is. Always as high, so that nothing below it moves.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HomeStatus(status: ConnectionStatus?, cameraName: String, battery: Int?, shotsRemaining: Int?) {
    val scheme = MaterialTheme.colorScheme
    val state = status?.state
    val color by animateColorAsState(
        if (state == HomeState.Connected) scheme.connected else scheme.onSurfaceVariant,
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "status",
    )
    val detail = status?.detail?.let { stringResource(it, cameraName) }
    val progressColor = if (state == HomeState.Connected) scheme.connected else scheme.primary
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (battery != null && state != HomeState.Away) {
                BatteryLevel(battery, if (battery <= LOW_BATTERY) scheme.error else color)
            }
            // One announcement for both lines, and again only when they say something else.
            val label = state?.let { stringResource(it.label) }.orEmpty()
            val spoken = listOfNotNull(label, detail).joinToString(". ")
            Text(
                label,
                Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = spoken
                },
                color = color, style = MaterialTheme.typography.titleMedium,
            )
        }
        Text(
            when {
                detail != null -> detail
                shotsRemaining != null -> pluralStringResource(R.plurals.home_shots_remaining, shotsRemaining, shotsRemaining)
                else -> ""
            },
            Modifier.padding(top = DETAIL_GAP).then(if (detail != null) Modifier.clearAndSetSemantics {} else Modifier),
            color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, minLines = 1,
        )
        Box(Modifier.fillMaxWidth().height(PROGRESS_HEIGHT), contentAlignment = Alignment.Center) {
            if (status?.busy == true) {
                ConnectIndicator(
                    indeterminate = { LinearWavyProgressIndicator(Modifier.fillMaxWidth(), color = progressColor) },
                    determinate = { progress -> LinearWavyProgressIndicator(progress, Modifier.fillMaxWidth(), color = progressColor) },
                )
            }
        }
    }
}

/** What the three lines of [HomeStatus] take, as long as none of them wraps. */
@Composable
internal fun homeStatusHeight(): Dp = with(LocalDensity.current) {
    val type = MaterialTheme.typography
    type.titleMedium.lineHeight.toDp() + DETAIL_GAP + type.bodyMedium.lineHeight.toDp() + PROGRESS_HEIGHT
}

private val DETAIL_GAP = 2.dp
private val PROGRESS_HEIGHT = 20.dp

/** A battery as full as the camera's, and the number. */
@Composable
private fun BatteryLevel(percent: Int, color: Color) {
    val description = stringResource(R.string.remote_battery_description, percent)
    Row(
        Modifier.padding(end = 12.dp).clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.padding(end = 8.dp).size(width = 27.dp, height = 13.dp)) {
            val line = 1.5.dp.toPx()
            val gap = 3.dp.toPx()
            val terminal = 2.dp.toPx()
            val shell = Size(size.width - terminal - 1.dp.toPx(), size.height)
            val faint = color.copy(alpha = 0.45f)
            drawRoundRect(
                faint, Offset(line / 2, line / 2), Size(shell.width - line, shell.height - line),
                CornerRadius(3.5.dp.toPx()), Stroke(line),
            )
            drawRoundRect(
                faint, Offset(size.width - terminal, size.height * 0.32f), Size(terminal, size.height * 0.36f),
                CornerRadius(terminal / 2),
            )
            val room = shell.width - 2 * gap
            drawRoundRect(
                color, Offset(gap, gap), Size((room * percent.coerceIn(0, 100) / 100f).coerceAtLeast(terminal), shell.height - 2 * gap),
                CornerRadius(1.5.dp.toPx()),
            )
        }
        Text(stringResource(R.string.remote_battery_value, percent), color = color, style = MaterialTheme.typography.titleMedium)
    }
}
