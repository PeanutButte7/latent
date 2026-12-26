package dev.rangefinder.ui.home.hero

import dev.rangefinder.ui.common.RosterCamera
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** One model that is loaded. In a row of two or three cameras each is there more than once, to stand on both sides. */
internal data class HeroFigure(val camera: RosterCamera, val copy: Int = 0)

/**
 * Who stands where in the row, and who has to be loaded for it. The row is a ring of [cameras], and its slots are counted as in
 * [RowPhysics].
 */
internal class RowCast(private val cameras: List<RosterCamera>) {
    /** A row of two has each of them twice, which is enough for every slot that a phone can show. */
    private val copies = (FEWEST + cameras.size - 1) / cameras.size

    fun cameraAt(slot: Int): RosterCamera = cameras[Math.floorMod(slot, cameras.size)]

    /**
     * What is to be loaded for the row to stand on [slot], the most urgent first: the camera in front, its neighbours, and theirs. If there are
     * so few cameras that all of them may stay loaded, they do.
     */
    fun wanted(slot: Int): List<HeroFigure> {
        val counts = HashMap<RosterCamera, Int>()
        val order = if (copies * cameras.size <= MOST_LOADED) ORDER + (3 until 3 + copies * cameras.size) else ORDER
        return order.map { cameraAt(slot + it) }.mapNotNull { camera ->
            val copy = counts[camera] ?: 0
            if (copy >= copies) return@mapNotNull null
            counts[camera] = copy + 1
            HeroFigure(camera, copy)
        }
    }

    /** The slots closer than [reach] to [position], the closest first. */
    fun inSight(position: Float, reach: Float): List<Int> =
        (floor(position - reach).toInt()..ceil(position + reach).toInt()).filter { abs(it - position) < reach }.sortedBy { abs(it - position) }

    /**
     * Fills the slots closer than [reach] to [position], and clears the others. Who is in sight stays who it is.
     *
     * Of a slot whose own camera is not [loaded] yet another one takes the place if [mayStandIn], one that nobody else needs: a row
     * that spins fast has no holes, and nobody can tell. It keeps the place until that is out of sight.
     */
    fun cast(
        position: Float,
        reach: Float,
        loaded: Collection<HeroFigure>,
        before: Map<Int, HeroFigure>,
        mayStandIn: Boolean,
    ): Map<Int, HeroFigure> {
        val slots = inSight(position, reach)
        val now = LinkedHashMap<Int, HeroFigure>()
        for (slot in slots) before[slot]?.takeIf { it in loaded }?.let { now[slot] = it }
        val free = loaded.filterTo(LinkedHashSet()) { it !in now.values }
        for (slot in slots) {
            if (slot in now) continue
            val own = free.find { it.camera == cameraAt(slot) } ?: continue
            free -= own
            now[slot] = own
        }
        if (mayStandIn) {
            for (slot in slots) {
                if (slot in now) continue
                val family = cameraAt(slot).family
                val other = free.find { it.camera.family == family } ?: free.firstOrNull() ?: break
                free -= other
                now[slot] = other
            }
        }
        return now
    }

    companion object {
        /** From the middle. The row moves to the right one by itself, so that comes first. */
        private val ORDER = listOf(0, 1, -1, 2, -2)

        /** While it moves, a phone shows three cameras and the edge of a fourth. */
        private const val FEWEST = 4

        /** Never more than this many models at once: those that are wanted, and one that is still in sight but not needed any more. */
        const val MOST_LOADED = 6

        /** As many as [cast] ever gives a place to. */
        const val MOST_SHOWN = 6
    }
}
