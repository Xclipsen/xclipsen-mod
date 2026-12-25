package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.WarpFlight.State
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** From a sent `/warp forge` to standing there ([WarpFlight]). */
class WarpFlightTest {
	private val forge = assertNotNull(Warps.byName("forge"))
	private val landing = assertNotNull(forge.landing)
	private val world = FakeWarpWorld().apply { put(WarpPlace(0.0, 75.0, 110.0)) }

	private fun flight(pauseTicks: Int = 0) = WarpFlight(forge, landing, world.view(), pauseTicks)

	private fun WarpFlight.tick(times: Int = 1): State {
		repeat(times) { tick(world.view()) }
		return state
	}

	@Test
	fun `a jump to the landing is the arrival, after 3 ticks on the ground and the pause`() {
		val flight = flight(pauseTicks = 4)
		assertEquals(State.WAITING, flight.tick(10))
		world.put(WarpPlace(2.0, 150.0, -66.0))
		assertEquals(State.SETTLING, flight.tick(2))
		assertEquals(State.SETTLING, flight.tick(4))
		assertEquals(State.READY, flight.tick())
		assertEquals(13, flight.ticks)
		assertFalse(flight.elsewhere)
		assertEquals(false, flight.lobbyChanged)
	}

	@Test
	fun `a screen or no ground under the feet keeps it waiting`() {
		val flight = flight()
		world.put(landing)
		world.screenOpen = true
		assertEquals(State.SETTLING, flight.tick(20))
		world.screenOpen = false
		world.standing = false
		assertEquals(State.SETTLING, flight.tick(20))
		world.standing = true
		assertEquals(State.READY, flight.tick(3))
	}

	@Test
	fun `walking into the landing is no arrival`() {
		world.put(WarpPlace(0.5, 149.0, 10.0))
		val flight = flight()
		for (z in 9 downTo -67) {
			world.put(WarpPlace(0.5, 149.0, z.toDouble()))
			assertEquals(State.WAITING, flight.tick())
		}
	}

	@Test
	fun `a jump elsewhere counts only when Hypixel said it warps`() {
		val other = WarpPlace(-48.5, 200.0, -121.5)
		val foreign = flight()
		world.put(other)
		assertEquals(State.WAITING, foreign.tick(5))
		assertFalse(foreign.explains(other.x, other.y, other.z))
		assertTrue(foreign.explains(landing.x, landing.y, landing.z))

		world.put(WarpPlace(0.0, 75.0, 110.0))
		val accepted = flight().apply { accepted = true }
		world.put(other)
		assertEquals(State.READY, accepted.tick(3))
		assertTrue(accepted.elsewhere)
	}

	@Test
	fun `once landed only the landing is explained, not another teleport`() {
		val flight = flight().apply { accepted = true }
		assertTrue(flight.explains(-48.5, 200.0, -121.5))
		world.put(landing)
		flight.tick()
		assertTrue(flight.explains(landing.x + 1.0, landing.y, landing.z))
		assertFalse(flight.explains(-48.5, 200.0, -121.5))
	}

	@Test
	fun `the same island on another server changed the lobby`() {
		val flight = flight()
		world.level = Any()
		world.island = IslandType.NONE
		world.server = ""
		world.put(landing)
		assertEquals(State.WAITING, flight.tick(5))
		assertTrue(flight.changingServer)
		world.island = IslandType.DWARVEN_MINES
		world.server = "mini2B"
		assertEquals(State.READY, flight.tick(3))
		assertEquals(true, flight.lobbyChanged)
	}

	@Test
	fun `another island is lost, and a warp from another island says nothing about the lobby`() {
		val lost = flight()
		world.level = Any()
		world.island = IslandType.HUB
		assertEquals(State.LOST, lost.tick())

		val fromHub = flight()
		world.level = Any()
		world.island = IslandType.DWARVEN_MINES
		world.put(landing)
		assertEquals(State.READY, fromHub.tick(3))
		assertNull(fromHub.lobbyChanged)
	}
}
