package de.xclipsen.ircbridge.path

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.IslandTrip
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.automation.travel.WarpPlace
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The walk to one NPC with several places ([NpcVisit]) and the way up to it ([de.xclipsen.ircbridge.automation.travel.NpcApproach]). */
class NpcVisitTest {
	private val first = BlockPos(10, 70, 0)
	private val second = BlockPos(60, 70, 0)
	private val third = BlockPos(200, 70, 0)

	/** The feet at [x]; every way takes ten ticks. The NPC [stands] at a place and is seen from [SIGHT] blocks. */
	private inner class Game(vararg places: BlockPos, var stands: BlockPos?) : NpcBody {
		override var tick = 1_000L
		var x = 0
		var noWayTo: Set<BlockPos> = emptySet()
		var closed: Set<BlockPos> = emptySet()

		/** Where a trip to the island comes out; null: the player is there already. */
		var landing: Int? = null
		var hasStand = true
		var canReachStand = true
		var turns = 0
		var turnTicks = 5
		val log = ArrayList<String>()
		private var place = places.first()
		private var walkEnds = 0L
		private var walkTo: Int? = null
		private var tripEnds = 0L

		override var way = Traveler.Status.IDLE
		override var travel = IslandTrip.State.IDLE
		override val problem: String get() = if (travel == IslandTrip.State.FAILED) "no warp." else "no way there"

		override fun travelTo(place: BlockPos) {
			this.place = place
			log += "trip ${place.x}"
			travel = IslandTrip.State.GOING
			tripEnds = tick + if (landing == null) 1 else 50
		}

		override fun nearest(left: List<BlockPos>) = if (landing != null) left.first() else left.minBy { kotlin.math.abs(it.x - x) }

		override fun goNear() {
			log += "near ${place.x}"
			walk(place.x, place !in noWayTo)
		}

		override val seesNpc: Boolean get() = stands?.let { kotlin.math.abs(it.x - x) <= SIGHT } == true

		override fun goToStand(without: Set<Long>): Boolean {
			val at = stands ?: return false
			if (!hasStand) return false
			log += "stand ${at.x}"
			walk(at.x - 2, canReachStand)
			return true
		}

		private fun walk(to: Int, isOpen: Boolean) {
			way = Traveler.Status.RUNNING
			walkTo = to.takeIf { isOpen }
			walkEnds = tick + 10
		}

		override val isClose: Boolean get() = stands?.let { kotlin.math.abs(it.x - x) <= 5 } == true

		override fun face(): Boolean = turns++ >= turnTicks

		val visit = NpcVisit(this, places.toList())

		fun play(): NpcVisit.Outcome? {
			repeat(3_000) {
				if (visit.outcome != null) return visit.outcome
				tick++
				if (travel == IslandTrip.State.GOING && tick >= tripEnds) {
					travel = if (place in closed) IslandTrip.State.FAILED else IslandTrip.State.ARRIVED
					if (travel == IslandTrip.State.ARRIVED) landing?.let { x = it }
					landing = null
				}
				if (way == Traveler.Status.RUNNING && tick >= walkEnds) {
					way = if (walkTo == null) Traveler.Status.FAILED else Traveler.Status.ARRIVED
					walkTo?.let { x = it }
				}
				visit.tick()
			}
			return null
		}
	}

	@Test
	fun `next to it, a look at it, and done`() {
		val game = Game(first, stands = first)
		assertEquals(NpcVisit.Outcome.ARRIVED, game.play())
		assertEquals(listOf("trip 10", "near 10", "stand 10"), game.log)
		assertEquals(8, game.x)
		assertTrue(game.turns > game.turnTicks)
	}

	@Test
	fun `the nearest place first, then the next one, and nobody at any of them`() {
		val moved = Game(third, second, first, stands = third)
		assertEquals(NpcVisit.Outcome.ARRIVED, moved.play())
		assertEquals(listOf("near 10", "near 60", "near 200", "stand 200"), moved.log.filter { "trip" !in it })
		val gone = Game(first, second, stands = null)
		assertEquals(NpcVisit.Outcome.NOT_HERE, gone.play())
		assertEquals("", gone.visit.problem)
	}

	@Test
	fun `on another island the place nearest to where the warp lands counts`() {
		val game = Game(third, first, stands = first).apply { landing = 20 }
		assertEquals(NpcVisit.Outcome.ARRIVED, game.play())
		assertEquals(listOf("trip 200", "trip 10", "near 10", "stand 10"), game.log)
	}

	@Test
	fun `no way to any place is something else than nobody there`() {
		val shut = Game(first, second, stands = null).apply { noWayTo = setOf(first, second) }
		assertEquals(NpcVisit.Outcome.NO_WAY, shut.play())
		assertEquals("no way there", shut.visit.problem)
		val warpless = Game(first, stands = first).apply { closed = setOf(first) }
		assertEquals(NpcVisit.Outcome.NO_WAY, warpless.play())
		assertEquals("no warp", warpless.visit.problem)
		val half = Game(first, second, stands = null).apply { noWayTo = setOf(second) }
		assertEquals(NpcVisit.Outcome.NOT_HERE, half.play())
		assertEquals("no way there", half.visit.problem)
	}

	@Test
	fun `without a place beside it that can be reached it looks at it from where it is, if that is near`() {
		val walled = Game(first, stands = first).apply { hasStand = false }
		assertEquals(NpcVisit.Outcome.ARRIVED, walled.play())
		assertEquals(listOf("trip 10", "near 10"), walled.log)
		val caged = Game(first, stands = first).apply {
			x = 6
			canReachStand = false
		}
		assertEquals(NpcVisit.Outcome.ARRIVED, caged.play())
		val far = Game(first, stands = BlockPos(30, 70, 0)).apply { canReachStand = false }
		assertEquals(NpcVisit.Outcome.NO_WAY, far.play())
	}

	@Test
	fun `a turn that never settles does not hold it up`() {
		val game = Game(first, stands = first).apply { turnTicks = Int.MAX_VALUE }
		assertEquals(NpcVisit.Outcome.ARRIVED, game.play())
	}

	@Test
	fun `the shortest guessed way decides, not the list`() {
		val from = WarpPlace(0.5, 70.0, 0.5)
		assertEquals(first, NpcVisit.nearest(IslandType.HUB, from, listOf(third, first, second)))
		// Up costs more than along.
		val up = BlockPos(0, 100, 5)
		assertEquals(first, NpcVisit.nearest(IslandType.HUB, from, listOf(up, first)))
	}

	@Test
	fun `whose name is seen near the place it goes to comes first, then one at another place, nobody elsewhere`() {
		val places = listOf(first, second)
		val there = second.offset(1, -1, 0)
		val near = first.offset(3, -1, 0)
		val nearer = first.offset(0, -1, 0)
		assertEquals(2, NpcVisit.pick(listOf(there, near, nearer), first, places, 24.0))
		assertEquals(0, NpcVisit.pick(listOf(there), first, places, 24.0))
		assertNull(NpcVisit.pick(listOf(third), first, places, 24.0))
		assertNull(NpcVisit.pick(listOf(first.offset(9, 0, 0)), first, listOf(first), 5.0))
		assertNull(NpcVisit.pick(emptyList(), first, places, 24.0))
	}

	private companion object {
		const val SIGHT = 25
	}
}
