package dev.rangefinder.ui.home

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.dp
import dev.rangefinder.ui.common.rememberReduceMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The light that passes over the cells still waiting for their picture. There is one for the whole
 * grid, so that it crosses the screen as one band of which each such cell shows its part.
 *
 * It runs only while a cell on screen has [sheen]. No cell recomposes for it: [progress] is only read
 * while drawing, by those cells.
 */
@Stable
internal class Sheen {
    /** Of one sweep. At 0 and 1 the band is out of sight. */
    var progress by mutableFloatStateOf(0f)
        private set

    /** Whether any cell on screen waits. */
    var isWanted by mutableStateOf(false)
        private set

    /** Not snapshot state: cells count themselves while they are placed, which must not depend on it. */
    private var waiting = 0

    fun count(change: Int) {
        waiting += change
        isWanted = waiting > 0
    }

    /** Sweeps for as long as a cell waits, with no frame asked for during the pauses or after the last one. */
    suspend fun run() {
        snapshotFlow { isWanted }.collectLatest { wanted ->
            progress = 0f
            while (wanted) {
                animate(0f, 1f, animationSpec = tween(SWEEP_MS, easing = LinearEasing)) { now, _ -> progress = now }
                delay(PAUSE_MS)
            }
        }
    }

    fun rest() {
        progress = 0f
    }
}

/** @param isLoading false while nothing is on its way, however many cells wait. */
@Composable
internal fun rememberSheen(isLoading: Boolean): Sheen {
    val sheen = remember { Sheen() }
    val reduceMotion = rememberReduceMotion()
    LaunchedEffect(sheen, isLoading, reduceMotion) { if (isLoading && !reduceMotion) sheen.run() else sheen.rest() }
    return sheen
}

/** For a cell that waits for its picture: draws its part of the band over its [placeholder], below its content. */
@Composable
internal fun Modifier.sheen(sheen: Sheen, placeholder: Color): Modifier {
    val scheme = MaterialTheme.colorScheme
    val light = if (scheme.surface.luminance() > scheme.onSurface.luminance()) scheme.surface else scheme.onSurface
    // In a layer of its own, or each frame would draw the whole grid again.
    return graphicsLayer().then(SheenElement(sheen, light.copy(alpha = sheenAlpha(placeholder, light))))
}

/** So that the band stands out from any [placeholder] by about the same, from a dark photo as from a light surface. */
internal fun sheenAlpha(placeholder: Color, light: Color): Float {
    val headroom = light.brightness() - placeholder.brightness()
    return if (headroom <= 0f) 0f else (CONTRAST / headroom).coerceAtMost(STRONGEST)
}

private fun Color.brightness() = 0.299f * red + 0.587f * green + 0.114f * blue

/** Where the band's rear edge meets the top of a [width] x [height] screen, which it crosses from the top left. In pixels. */
internal fun sheenStart(progress: Float, width: Float, height: Float, band: Float): Float {
    val before = -band / COS
    val after = width + height * SIN / COS
    return before + (after - before) * progress
}

private data class SheenElement(val sheen: Sheen, val color: Color) : ModifierNodeElement<SheenNode>() {
    override fun create() = SheenNode(sheen, color)
    override fun update(node: SheenNode) = node.update(sheen, color)
    override fun InspectorInfo.inspectableProperties() {
        name = "sheen"
        properties["color"] = color
    }
}

private class SheenNode(private var sheen: Sheen, private var color: Color) :
    Modifier.Node(), DrawModifierNode, LayoutAwareModifierNode {
    private var coordinates: LayoutCoordinates? = null
    private var isCounted = false
    private var brush: Brush? = null

    fun update(sheen: Sheen, color: Color) {
        if (sheen !== this.sheen) {
            uncount()
            this.sheen = sheen
        }
        if (color != this.color) brush = null
        this.color = color
        invalidateDraw()
    }

    /** Only composed ahead of a scroll, a cell is not placed yet. */
    override fun onPlaced(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        if (!isCounted) {
            isCounted = true
            sheen.count(1)
        }
    }

    override fun onDetach() {
        uncount()
        coordinates = null
    }

    private fun uncount() {
        if (isCounted) sheen.count(-1)
        isCounted = false
    }

    override fun ContentDrawScope.draw() {
        drawBand()
        drawContent()
    }

    private fun ContentDrawScope.drawBand() {
        val progress = sheen.progress
        val here = coordinates?.takeIf { it.isAttached } ?: return
        if (progress <= 0f || progress >= 1f) return
        val screen = here.findRootCoordinates().size
        val cell = here.positionInRoot()
        val band = BAND.toPx()
        val start = sheenStart(progress, screen.width.toFloat(), screen.height.toFloat(), band)
        // How far the cell's first and last corners are behind the beginning of the band.
        val first = (cell.x - start) * COS + cell.y * SIN
        val last = first + size.width * COS + size.height * SIN
        if (first >= band || last <= 0f) return
        val clear = color.copy(alpha = 0f)
        val brush = brush ?: Brush.linearGradient(
            listOf(clear, color, clear), start = Offset.Zero, end = Offset(band * COS, band * SIN),
        ).also { brush = it }
        val left = start - cell.x
        val top = -cell.y
        translate(left, top) { drawRect(brush, topLeft = Offset(-left, -top), size = this@drawBand.size) }
    }
}

private const val SWEEP_MS = 1400
private const val PAUSE_MS = 600L

/** Across, from nothing over its brightest line to nothing. */
private val BAND = 160.dp
private const val TILT = 20 * PI / 180
private val COS = cos(TILT).toFloat()
private val SIN = sin(TILT).toFloat()

/** By how much of the way from black to white the band is lighter than what is under it. */
private const val CONTRAST = 0.08f
private const val STRONGEST = 0.8f
