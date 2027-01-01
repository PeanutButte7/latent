package dev.latent.ui

import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import dev.latent.link.BlockReason
import dev.latent.link.LinkError
import dev.latent.link.LinkState
import dev.latent.link.WifiStep
import dev.latent.media.LibraryPhase
import dev.latent.media.PixelBox
import dev.latent.ui.common.rubberBandDrag
import dev.latent.ui.common.rubberBandZoom
import dev.latent.ui.home.ConnectionStatus
import dev.latent.ui.home.DragSelection
import dev.latent.ui.home.GridSelection
import dev.latent.ui.home.PinchStep
import dev.latent.ui.home.StatusAction
import dev.latent.ui.home.connectionStatus
import dev.latent.ui.home.pinchStep
import dev.latent.ui.viewer.Placement
import dev.latent.ui.viewer.sampleSize
import dev.latent.ui.viewer.shouldDismiss
import dev.latent.ui.viewer.visiblePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureMathTest {
    @Test
    fun `past an edge things follow at a quarter of the speed, in any number of steps`() {
        assertEquals(50f, rubberBandDrag(40f, 10f, 0f, 100f), 0.01f)
        assertEquals(110f, rubberBandDrag(80f, 60f, 0f, 100f), 0.01f)
        var position = 80f
        repeat(6) { position = rubberBandDrag(position, 10f, 0f, 100f) }
        assertEquals(110f, position, 0.01f)
        assertEquals("and back", 80f, rubberBandDrag(position, -60f, 0f, 100f), 0.01f)
        assertEquals(1f, rubberBandZoom(rubberBandZoom(1f, 0.5f, 1f, 4f), 2f, 1f, 4f), 0.001f)
        assertTrue(rubberBandZoom(4f, 2f, 1f, 4f) in 4.1f..5f)
    }

    @Test
    fun `changing columns keeps the photos the size the fingers made them`() {
        assertEquals(PinchStep(3, 1.2f), pinchStep(3, 1f, 1.2f))
        val two = pinchStep(3, 1f, 1.4f)
        assertEquals(2, two.columns)
        assertEquals(1.4f / 3, two.scale / 2, 0.001f)
        assertEquals("no flicker on the boundary", 2, pinchStep(2, two.scale, 0.97f).columns)
        assertEquals(3, pinchStep(2, two.scale, 0.8f).columns)
        assertEquals(1, pinchStep(1, 1f, 3f).columns)
        assertTrue(pinchStep(3, 1f, 0.5f).scale > 0.8f)
    }

    @Test
    fun `dragging selects the range in both directions and shrinks again`() {
        val drag = DragSelection(base = setOf(9L), order = (1L..9L).toList(), anchor = 5)
        assertEquals(setOf(5L, 6L, 7L, 9L), drag.upTo(7))
        assertEquals(setOf(5L, 9L), drag.upTo(5))
        assertEquals(setOf(3L, 4L, 5L, 9L), drag.upTo(3))
        assertNull(drag.upTo(42))
    }

    @Test
    fun `a selection survives the activity`() {
        val selection = GridSelection().apply { selectAll(listOf(3L, 5L)) }
        val saved = with(GridSelection.Saver) { SaverScope { true }.save(selection) }
        assertEquals(setOf(3L, 5L), GridSelection.Saver.restore(saved!!)!!.ids)
    }

    @Test
    fun `zooming holds the point under the fingers`() {
        val screen = Size(1000f, 2000f)
        val focus = Offset(700f, 900f)
        val placement = Placement(1.5f, Offset(30f, -40f))
        fun photoPoint(p: Placement) = (focus - Offset(500f, 1000f) - p.offset) / p.scale
        val zoomed = placement.zoomedTo(3f, focus, screen)
        assertEquals(0f, (photoPoint(placement) - photoPoint(zoomed)).getDistance(), 0.01f)
    }

    @Test
    fun `a photo smaller than the screen is centred and a larger one covers it`() {
        val screen = Size(1000f, 2000f)
        val photo = Size(1000f, 600f)
        assertEquals(Offset.Zero, Placement(1f, Offset(50f, 80f)).withinBounds(screen, photo).offset)
        assertEquals(Offset(500f, 0f), Placement(2f, Offset(900f, 80f)).withinBounds(screen, photo).offset)
        val part = visiblePart(Placement(2f, Offset(500f, 0f)), screen, photo, margin = 0f)
        assertEquals(0f, part.left, 0.001f)
        assertEquals(0.5f, part.right, 0.001f)
        assertEquals(1f, part.height, 0.001f)
    }

    @Test
    fun `dismisses on distance or on a downward flick`() {
        assertTrue(shouldDismiss(offset = 450f, velocity = 0f, travel = 1000f, flick = 800f))
        assertTrue(shouldDismiss(50f, 1200f, 1000f, 800f))
        assertFalse(shouldDismiss(300f, 100f, 1000f, 800f))
        assertFalse("thrown back up", shouldDismiss(450f, -1200f, 1000f, 800f))
    }

    @Test
    fun `detail is as sharp as the screen but bounded`() {
        assertEquals(2, sampleSize(2.9f, PixelBox(0, 0, 3000, 2000)))
        assertEquals(1, sampleSize(0.8f, PixelBox(0, 0, 3000, 2000)))
        assertEquals(2, sampleSize(1f, PixelBox(0, 0, 6240, 4160)))
    }

    @Test
    fun `each link state offers the action that helps`() {
        fun status(link: LinkState, error: LinkError? = null, denied: Boolean = false) =
            connectionStatus(link, LibraryPhase.Offline, false, error, denied)
        assertEquals(StatusAction.TurnOnBluetooth, status(LinkState.Blocked(BlockReason.BluetoothOff)).action)
        assertEquals(StatusAction.Connect, status(LinkState.Bluetooth(80)).action)
        assertEquals(StatusAction.Retry, status(LinkState.Bluetooth(80), LinkError.Timeout).action)
        assertEquals(StatusAction.Search, status(LinkState.Searching, LinkError.Timeout).action)
        assertTrue(status(LinkState.WifiStarting(WifiStep.AskingCamera)).busy)
    }

    @Test
    fun `an empty library does not offer to disconnect`() {
        assertNull(ConnectionStatus(text = 0, title = 0, action = StatusAction.Disconnect).pageAction)
        assertEquals(StatusAction.Retry, ConnectionStatus(0, 0, action = StatusAction.Retry).pageAction)
    }
}
