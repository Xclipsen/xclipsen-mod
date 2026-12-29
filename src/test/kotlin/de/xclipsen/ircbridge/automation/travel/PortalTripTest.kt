package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.IslandTrip.Failure
import de.xclipsen.ircbridge.automation.travel.IslandTrip.State
import de.xclipsen.ircbridge.automation.travel.IslandTrip.Target
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The way through the portals ([PortalTrip]) with the real lists of portals and warps, starting in the Hub. */
class PortalTripTest {
	private val limits = WarpLimits()
	private val world = FakeWarpWorld(limits)
	private val fake = FakeWarpMemory()
	private var closing = -1
	private val restart = ServerRestart({ closing })
	private val trip = IslandTrip(world, fake.memory, limits, restart)

	/** Walks in a second, and comes out behind the portal a second after the first step onto it. */
	private inner class Feet : PortalBody {
		val walks = ArrayList<TravelPad>()
		var boarded = 0
		var released = 0
		var works = true
		override var walk = PortalBody.Walk.RUNNING
		override val walkProblem = "stuck"
		var arrives = 0L

		override fun walkTo(pad: TravelPad) {
			assertEquals(world.island, pad.island)
			walks += pad
			walk = PortalBody.Walk.RUNNING
			arrives = world.now + 1_000
		}

		override fun board(pad: TravelPad) {
			if (++boarded % 20 != 0 || !works) return
			val back = assertNotNull(TravelPads.on(assertNotNull(pad.to))).first { it.to == pad.island }
			enter(IslandType.NONE)
			later = world.now + 1_000 to {
				world.island = back.island
				world.put(assertNotNull(PortalRoutes.at(back).place))
			}
		}

		override fun release() {
			released++
		}
	}

	private var later: Pair<Long, () -> Unit>? = null
	private val feet = Feet()
	private val portals = PortalTrip(trip, feet)

	init {
		world.island = IslandType.HUB
		world.put(assertNotNull(Warps.byName("hub")?.landing))
	}

	private fun lock(vararg ids: String) = ids.forEach { fake.memory.lock(assertNotNull(Warps.byName(it)), world.now) }

	private fun enter(island: IslandType) {
		world.island = island
		world.level = Any()
		restart.onWorldChange(world.now)
		portals.onWorldChange(world.now)
	}

	private fun tick() {
		if (feet.walk == PortalBody.Walk.RUNNING && world.now >= feet.arrives) feet.walk = PortalBody.Walk.ARRIVED
		later?.takeIf { world.now >= it.first }?.let {
			later = null
			it.second()
		}
		portals.tick(world.now)
		world.now += FakeWarpWorld.TICK_MS
	}

	private fun run(ms: Long = 120_000) {
		val end = world.now + ms
		while (world.now < end && portals.state == State.GOING) tick()
	}

	private fun deep() = PortalRoutes.at(assertNotNull(TravelPads.on(IslandType.DEEP_CAVERNS)).first { it.to == IslandType.GOLD_MINES })

	private fun route(target: Target) = PortalRoutes.to(target, emptySet()) { trip.blocker(it, world.now) == null }.map { it.island to it.to }

	@Test
	fun `the fewest portals from where a warp leads`() {
		assertEquals(listOf(IslandType.GOLD_MINES to IslandType.DEEP_CAVERNS), route(deep()))
		lock("golem")
		assertEquals(listOf(IslandType.HUB to IslandType.GOLD_MINES, IslandType.GOLD_MINES to IslandType.DEEP_CAVERNS), route(deep()))
		lock("spider", "top", "arachne")
		assertEquals(listOf(IslandType.HUB to IslandType.SPIDER_DEN), route(Target(IslandType.SPIDER_DEN)))
		assertEquals(listOf(IslandType.HUB to IslandType.SPIDER_DEN, IslandType.SPIDER_DEN to IslandType.THE_END), route(Target(IslandType.THE_END)))
	}

	@Test
	fun `no portal comes out in another closed part of the island`() {
		val barn = Target(IslandType.THE_FARMING_ISLANDS, WarpPlace(113.5, 71.0, -207.5))
		val desert = Target(IslandType.THE_FARMING_ISLANDS, WarpPlace(160.5, 77.0, -369.5))
		assertEquals(listOf(IslandType.HUB to IslandType.THE_FARMING_ISLANDS), route(barn))
		assertTrue(route(desert).isEmpty())
		lock("barn", "desert", "trapper", "glowing")
		assertNull(portals.blocker(barn, world.now))
		assertTrue("no unlocked warp leads to" in assertNotNull(portals.blocker(desert, world.now)))
	}

	@Test
	fun `no portal to or from the Rift`() {
		assertTrue(assertNotNull(TravelPads.on(IslandType.HUB)).any { it.to == IslandType.THE_RIFT })
		assertTrue(route(Target(IslandType.THE_RIFT)).isEmpty())
	}

	@Test
	fun `with an open warp it is the trip alone`() {
		portals.start(Target(IslandType.THE_END), world.now)
		while (world.commands.isEmpty()) tick()
		assertEquals(listOf("warp end"), world.commands)
		assertTrue(portals.expectsMove)
		assertTrue(feet.walks.isEmpty())
	}

	@Test
	fun `through two portals without a command`() {
		lock("golem", "deep")
		assertNull(portals.blocker(deep(), world.now))
		portals.start(deep(), world.now)
		tick()
		assertFalse(portals.expectsMove)
		run()
		assertEquals(State.ARRIVED, portals.state, portals.statusLine())
		assertEquals(listOf(IslandType.HUB, IslandType.GOLD_MINES), feet.walks.map { it.island })
		assertEquals(2, feet.released)
		assertTrue(world.commands.isEmpty(), "${world.commands}")
		assertEquals(IslandType.DEEP_CAVERNS, world.island)
		assertFalse(portals.expectsMove)
	}

	@Test
	fun `from another island it warps to the first portal`() {
		lock("golem", "deep")
		world.island = IslandType.GALATEA
		portals.start(deep(), world.now)
		while (world.commands.isEmpty()) tick()
		assertTrue(world.commands.single() in Warps.on(IslandType.HUB).map { "warp ${it.id}" }, "${world.commands}")
		assertTrue(feet.walks.isEmpty())
	}

	@Test
	fun `a portal that does nothing is tried twice and then closed`() {
		lock("spider", "top", "arachne")
		feet.works = false
		portals.start(Target(IslandType.SPIDER_DEN), world.now)
		run()
		assertEquals(State.FAILED, portals.state)
		assertEquals(Failure.NO_WARP, portals.failure)
		assertEquals("the portal to Spider's Den did not take you along", portals.failureText)
		assertEquals(2, feet.walks.size)
		assertEquals(2, feet.released)
		// The next trip takes the way through The End, and without that one there is none left.
		portals.start(Target(IslandType.SPIDER_DEN), world.now)
		while (world.commands.isEmpty()) tick()
		assertEquals(listOf("warp end"), world.commands)
		lock("end", "drag", "void", "nether", "kuudra", "smold")
		assertNotNull(portals.blocker(Target(IslandType.SPIDER_DEN), world.now))
	}

	@Test
	fun `no way to the portal is a failure with its reason`() {
		lock("spider", "top", "arachne")
		portals.start(Target(IslandType.SPIDER_DEN), world.now)
		tick()
		feet.walk = PortalBody.Walk.FAILED
		tick()
		assertEquals("no way to the portal to Spider's Den (stuck)", portals.failureText)
	}

	@Test
	fun `a new world on the way to the portal is not its own, but for an announced restart`() {
		lock("spider", "top", "arachne")
		portals.start(Target(IslandType.SPIDER_DEN), world.now)
		repeat(5) { tick() }
		enter(IslandType.HUB)
		assertFalse(portals.expectsMove)
		portals.start(Target(IslandType.SPIDER_DEN), world.now)
		repeat(100) { if (feet.walks.size < 2) tick() }
		assertFalse(portals.expectsMove)
		closing = 20
		enter(IslandType.HUB)
		closing = -1
		assertTrue(portals.expectsMove)
		run()
		assertEquals(State.ARRIVED, portals.state, portals.statusLine())
	}

	@Test
	fun `after a death it begins anew from where the player stands`() {
		lock("spider", "top", "arachne")
		portals.start(Target(IslandType.SPIDER_DEN), world.now)
		repeat(5) { tick() }
		portals.onAway()
		repeat(100) { tick() }
		assertEquals(0, feet.boarded)
		portals.onBack(world.now)
		run()
		assertEquals(State.ARRIVED, portals.state, portals.statusLine())
		assertEquals(2, feet.walks.size)
	}

	@Test
	fun `the straight walk begins on the cells three blocks beside the portal`() {
		val pad = assertNotNull(TravelPads.on(IslandType.HUB)).first { it.to == IslandType.GOLD_MINES }
		val floor = WalkGrid(bottom = pad.minY - 1).box(-15, pad.minY - 1, -205, 15, pad.minY - 1, -180)
		val cells = PortalWalk.front(floor, pad)
		assertTrue(cells.size > 8, "${cells.size}")
		val guard = TravelPads.guard(IslandType.HUB)
		for (cell in cells.toLongArray()) {
			assertTrue(pad.gap(BlockPos.getX(cell), BlockPos.getZ(cell)) in PadLink.BOARD_GAP)
			assertFalse(guard.closed(cell))
		}
	}
}
