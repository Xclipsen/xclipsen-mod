package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.Traveler.Failure
import de.xclipsen.ircbridge.automation.travel.Traveler.Phase
import de.xclipsen.ircbridge.automation.travel.Traveler.Status
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [TravelState]: how a [Traveler]'s goal and trip change, without the game. */
class TravelStateTest {
	private val grid = WalkGrid.floor()
	private val events = ArrayList<String>()
	private val state = TravelState { events += "${it.kind} #${it.trip?.id} ${if (it.detail == "end") it.trip?.outcome else it.detail}" }
	private val start = cell(0, 100, 0)
	private val goal = near(10)

	private fun near(x: Int, radius: Double = 1.5) = TravelGoal.Near(x + 0.5, 100.0, 0.5, radius)

	private fun way(to: Int, from: Long = start): WalkPath =
		WalkPath.smooth(grid, assertNotNull(WalkSearch(grid, from, cell(to, 100, 0)).also { it.runAll() }.partialPath()))

	/** A trip planned leg by leg, as [Traveler] begins it: no way yet. */
	private fun beginInLegs(tick: Long = 1, distance: Double = 10.0): Boolean {
		val here = WalkPath.smooth(grid, WalkPath.Raw(longArrayOf(start), byteArrayOf(WalkCells.WALK.toByte()), 0.0, WalkPhysics.VANILLA_STEP_HEIGHT))
		return state.begin(tick, start, cell(10, 100, 0), here, inLegs = true, distance)
	}

	/** The next leg is found and walked. */
	private fun walk(to: Int) {
		state.leg("leg")
		state.trip!!.path = way(to)
		state.phase = Phase.WALKING
	}

	@Test
	fun `a trip runs from the goal to the arrival`() {
		assertEquals(Status.IDLE, state.status)
		assertTrue(state.goTo(goal, "goal", 0))
		assertEquals(Status.RUNNING, state.status)
		assertFalse(beginInLegs())
		walk(10)
		// The same goal every tick changes nothing.
		assertFalse(state.goTo(near(10), "goal", 5))
		state.endOfWay(20, 0.0)
		assertEquals(Status.ARRIVED, state.status)
		assertFalse(state.hasOpenTrip)
		assertFalse(state.goTo(goal, "goal", 21))
		assertEquals(listOf("TRIP #1 start", "LEG #1 leg", "TRIP #1 arrived"), events)
	}

	@Test
	fun `a player who holds the feet up is walked around once at one place`() {
		state.goTo(goal, "goal", 0)
		beginInLegs()
		walk(10)
		assertTrue(state.heldUp(3.1, 0.5))
		assertFalse(state.heldUp(3.0, 1.2))
		// Another one further on, and the next trip.
		assertTrue(state.heldUp(7.0, 0.5))
		beginInLegs(tick = 50)
		assertTrue(state.heldUp(7.0, 0.5))
	}

	@Test
	fun `a goal moved while walking is a new trip, unless the way still ends at it`() {
		state.goTo(goal, "goal", 0)
		beginInLegs()
		walk(10)
		assertFalse(state.goTo(near(11), "goal", 5), "the way ends a block beside it")
		assertEquals(Phase.WALKING, state.phase)
		assertTrue(state.goTo(near(20), "goal", 6))
		assertEquals(Phase.REPLANNING, state.phase)
		assertEquals("new goal", state.trip?.outcome)
		beginInLegs(tick = 7)
		assertEquals(2, state.trip?.id)
		assertTrue(state.hasOpenTrip)
	}

	@Test
	fun `a goal under the feet is reached at the start`() {
		state.goTo(near(1), "goal", 0)
		assertTrue(beginInLegs(distance = 1.0))
		assertEquals(Status.ARRIVED, state.status)
		assertEquals(listOf("TRIP #1 here"), events)
	}

	@Test
	fun `a known way of one cell is an arrival too`() {
		state.goTo(TravelGoal.AnyOf(start), "spot", 0, newWay = true)
		assertTrue(state.begin(1, start, start, way(0), inLegs = false, 0.0))
		assertEquals(Status.ARRIVED, state.status)
	}

	@Test
	fun `no way gives the goal up until another one`() {
		state.goTo(goal, "goal", 0)
		beginInLegs()
		state.fail(Failure.NO_WAY, "no way", 3)
		assertEquals(Status.FAILED, state.status)
		assertEquals("gave up", state.trip?.outcome)
		assertFalse(state.goTo(goal, "goal", 4), "the same goal is not tried again every tick")
		assertEquals(Failure.NO_WAY, state.failure)
		assertTrue(state.goTo(near(-10), "goal", 5))
		assertNull(state.failure)
	}

	@Test
	fun `a trip in legs goes on, also for a detour, until it goes round in circles`() {
		state.goTo(near(400), "far", 0)
		beginInLegs(distance = 400.0)
		walk(5)
		state.endOfWay(10, 395.0)
		assertEquals(Phase.REPLANNING, state.phase)
		assertFalse(state.isLost(395.0, 5.0, false))
		// Away from the goal for a while, as a way round something needs it.
		assertFalse(state.isLost(600.0, 900.0, false))
		assertFalse(state.isLost(390.0, 1_500.0, false))
		// Four times the way that is left, and still no nearer.
		assertFalse(state.isLost(391.0, 3_000.0, false))
		assertTrue(state.isLost(400.0, 3_100.0, false))
		// A way that is known to lead there may be as long as it likes, and what lies behind the trip counts no more.
		assertFalse(state.isLost(400.0, 3_100.0, true))
		assertFalse(state.isLost(400.0, 4_500.0, false))
		assertTrue(state.isLost(400.0, 4_700.0, false))
		// Close to the goal the least detour counts.
		assertFalse(state.isLost(20.0, 4_800.0, false))
		assertFalse(state.isLost(25.0, 5_790.0, false))
		assertTrue(state.isLost(25.0, 5_810.0, false))
	}

	@Test
	fun `a trip that turns back from the same place twice is lost, unless it got nearer in between`() {
		state.goTo(near(400), "far", 0)
		beginInLegs(distance = 400.0)
		assertFalse(state.turnsAgain(cell(30, 100, 0)))
		assertFalse(state.turnsAgain(cell(-20, 100, 0)), "another dead end")
		assertFalse(state.isLost(398.0, 200.0, false))
		assertTrue(state.turnsAgain(cell(30, 100, 0)))
		// More of the world is in reach from nearer by.
		assertFalse(state.isLost(390.0, 300.0, false))
		assertFalse(state.turnsAgain(cell(30, 100, 0)))
		// A new trip knows nothing of it.
		state.goTo(near(300), "other", 20)
		beginInLegs(tick = 20, distance = 300.0)
		assertFalse(state.turnsAgain(cell(30, 100, 0)))
	}

	@Test
	fun `a look out of the loaded world goes on as long as it keeps what it promised`() {
		state.goTo(near(40), "near", 0)
		beginInLegs(distance = 40.0)
		assertFalse(state.knowsGoal)
		state.seesGoal()
		assertTrue(state.looksOn(200.0))
		// Nearer to the goal the way gets cheaper, a mob on it a little dearer again.
		assertTrue(state.looksOn(150.0))
		assertTrue(state.looksOn(210.0))
		assertTrue(state.looksOn(295.0), "the way out there bends round what nobody saw from here")
		assertFalse(state.looked)
		assertFalse(state.looksOn(305.0))
		assertTrue(state.looked)
		assertFalse(state.looksOn(100.0), "that was the look")
		// What there is to see was seen: no use in waiting for more of the world.
		assertFalse(state.nowhereToGo(0.0))
		// The next trip looks anew.
		state.goTo(near(-40), "other", 101)
		beginInLegs(distance = 40.0)
		assertFalse(state.looked || state.knowsGoal)
		// A short look has room for a detour round a mob all the same.
		assertTrue(state.looksOn(20.0))
		assertTrue(state.looksOn(35.0))
		assertFalse(state.looksOn(37.0))
	}

	@Test
	fun `with nothing leading on it looks again a few times and gives up`() {
		state.goTo(near(40), "far", 0)
		beginInLegs(distance = 40.0)
		assertTrue(state.nowhereToGo(0.0))
		assertTrue(state.nowhereToGo(0.0))
		// The world has loaded and a way was found: it starts over.
		assertTrue(state.nowhereToGo(12.0))
		// To and fro between two cells is none.
		assertFalse(state.isLost(40.0, 12.0, false))
		assertTrue(state.nowhereToGo(13.0))
		assertFalse(state.nowhereToGo(14.0))
	}

	@Test
	fun `a way by etherwarps where none on foot leads on starts the counting anew`() {
		state.goTo(near(40), "ledge", 0)
		beginInLegs(distance = 40.0)
		state.seesGoal()
		assertTrue(state.looksOn(100.0))
		assertFalse(state.looksOn(200.0))
		assertFalse(state.nowhereToGo(200.0))
		// Only out of there: from the landing on it looks at everything again.
		state.warpsOn(40.0, 1_500.0, toGoal = false)
		assertTrue(state.trip!!.inLegs)
		assertFalse(state.looked || state.knowsGoal)
		assertTrue(state.nowhereToGo(1_500.0))
		assertFalse(state.isLost(40.0, 2_400.0, false))
		// To the goal it is a trip with a known way.
		state.warpsOn(40.0, 2_400.0, toGoal = true)
		assertFalse(state.trip!!.inLegs)
	}

	@Test
	fun `a warp starts the counting anew, and another server also what was seen`() {
		state.goTo(near(400), "far", 0)
		beginInLegs(distance = 400.0)
		walk(5)
		for (otherServer in listOf(false, true)) {
			repeat(TravelState.MAX_REPLANS) { state.replan("pushed", 400.0) }
			assertFalse(state.replan("pushed", 400.0))
			state.stalled("here", 400.0)
			state.nowhereToGo(5.0)
			state.turnsAgain(cell(9, 100, 0))
			state.banned.add(WalkSearch.edgeKey(start, cell(1, 100, 0)))
			state.seen.add(1L)
			state.warped(300.0, otherServer)
			assertEquals(Phase.REPLANNING, state.phase)
			assertTrue(state.banned.isEmpty())
			assertEquals(otherServer, state.seen.isEmpty())
			assertTrue(state.replan("pushed", 300.0))
			assertEquals(1, state.stalled("there", 300.0))
			assertTrue(state.nowhereToGo(5.0))
			assertFalse(state.turnsAgain(cell(9, 100, 0)))
		}
		assertTrue(state.hasOpenTrip)
		assertEquals(2, state.trip?.scrolls)
		// One that comes while the caller holds the feet does not set them going.
		state.hold(10)
		state.warped(300.0, false)
		assertEquals(Phase.HOLDING, state.phase)
	}

	@Test
	fun `the listener may hold a trip at the end of a leg, its goal goes on`() {
		lateinit var held: TravelState
		held = TravelState { if (it.kind == "LEG_END") held.hold(10) }
		held.goTo(near(40), "far", 0)
		held.begin(1, start, cell(40, 100, 0), way(0), inLegs = true, 40.0)
		held.leg("leg")
		held.trip!!.path = way(10)
		held.phase = Phase.WALKING
		held.endOfWay(10, 30.0)
		assertEquals(Phase.HOLDING, held.phase)
		assertTrue(held.goTo(near(40), "far", 12))
		assertTrue(held.hasOpenTrip)
		assertEquals(1, held.tripCount)
		// Another goal ends the waiting trip.
		held.hold(13)
		assertTrue(held.goTo(TravelGoal.AnyOf(cell(3, 100, 0)), "ore", 13, newWay = true))
		assertEquals("new goal", held.trip?.outcome)
	}

	@Test
	fun `the time a trip is held is no travel time`() {
		state.goTo(goal, "goal", 0)
		beginInLegs(tick = 1)
		walk(10)
		state.hold(20)
		// A survey while it waits holds it again: the wait goes on.
		state.phase = Phase.SURVEYING
		state.hold(50)
		assertTrue(state.goTo(goal, "goal", 120))
		assertEquals(100L, state.trip?.heldTicks)
		state.hold(200)
		state.goTo(goal, "goal", 205)
		assertEquals(105L, state.trip?.heldTicks)
		// The next trip starts from 0, also after one that ended while it was held.
		state.hold(300)
		state.goTo(near(-10), "goal", 400)
		beginInLegs(tick = 401)
		assertEquals(0L, state.trip?.heldTicks)
		state.goTo(near(-10), "goal", 500)
		assertEquals(0L, state.trip?.heldTicks)
	}

	@Test
	fun `too many replans at one place are the last`() {
		state.goTo(goal, "goal", 0)
		beginInLegs()
		repeat(TravelState.MAX_REPLANS) { assertTrue(state.replan("pushed", 10.0)) }
		assertFalse(state.replan("pushed", 9.0))
	}

	@Test
	fun `plans after a step out of a stall do not count`() {
		state.goTo(goal, "goal", 0)
		beginInLegs()
		repeat(TravelState.MAX_REPLANS * 3) { assertTrue(state.replan("stalled", 100.0, rescued = true)) }
		repeat(TravelState.MAX_REPLANS) { assertTrue(state.replan("pushed", 100.0)) }
		assertFalse(state.replan("pushed", 100.0))
		assertEquals(TravelState.MAX_REPLANS * 4 + 1, state.trip?.replans)
	}

	@Test
	fun `on a long way trouble counts only around one place`() {
		state.goTo(near(400), "far", 0)
		beginInLegs(distance = 400.0)
		repeat(4) { stretch ->
			val distance = 400.0 - 20.0 * stretch
			repeat(TravelState.MAX_REPLANS) { assertTrue(state.replan("pushed", distance - it)) }
			assertEquals(1, state.stalled("here", distance - 8.0))
			assertEquals(2, state.stalled("here", distance - 8.0))
		}
		assertEquals(4 * TravelState.MAX_REPLANS, state.trip?.replans)
		assertFalse(state.replan("pushed", 332.0))
	}

	@Test
	fun `feet on a way stay on it when the goal moves`() {
		state.goTo(goal, "goal", 0)
		beginInLegs()
		walk(10)
		assertTrue(state.goTo(near(20), "goal", 6, moving = true))
		assertEquals(Phase.WALKING, state.phase)
		assertEquals("new goal", state.trip?.outcome)
	}

	@Test
	fun `stalls, waits and banned steps belong to one trip`() {
		state.goTo(goal, "goal", 0)
		beginInLegs()
		assertEquals(1, state.stalled("here", 10.0))
		assertEquals(2, state.stalled("here", 10.0))
		state.banned.add(WalkSearch.edgeKey(start, cell(1, 100, 0)))
		repeat(TravelState.MAX_WAITS) { assertTrue(state.waitForGround()) }
		assertFalse(state.waitForGround())
		state.goTo(near(-10), "goal", 5)
		assertFalse(state.banned.isEmpty(), "a survey for the next trip still avoids the step")
		beginInLegs()
		assertTrue(state.banned.isEmpty())
		assertEquals(1, state.stalled("there", 10.0))
		assertEquals(1, state.trip?.stalls)
		assertTrue(state.waitForGround())
	}

	@Test
	fun `a pause ends the trip and the same goal goes on with a new one`() {
		state.goTo(goal, "goal", 0)
		beginInLegs()
		walk(10)
		state.pause(5)
		assertEquals(Status.IDLE, state.status)
		assertEquals("paused", state.trip?.outcome)
		assertTrue(state.goTo(goal, "goal", 40))
		beginInLegs(tick = 41)
		assertEquals(2, state.trip?.id)
		state.stop(50)
		assertEquals("stopped", state.trip?.outcome)
		assertEquals(Status.IDLE, state.status)
		assertNull(state.goal)
	}

	@Test
	fun `a teleport is our own only for a warp click still waiting for one`() {
		assertFalse(TravelState.lateWarp(100, clickTick = -1, landedClickTick = -1), "no click at all")
		assertTrue(TravelState.lateWarp(100, clickTick = 95, landedClickTick = -1))
		assertTrue(TravelState.lateWarp(95 + TravelState.LATE_WARP_TICKS, clickTick = 95, landedClickTick = 60))
		assertFalse(TravelState.lateWarp(96 + TravelState.LATE_WARP_TICKS, clickTick = 95, landedClickTick = 60), "too late for it")
		assertFalse(TravelState.lateWarp(100, clickTick = 95, landedClickTick = 95), "its teleport came already")
	}
}
