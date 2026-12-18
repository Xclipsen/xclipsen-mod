package de.xclipsen.ircbridge.automation.island

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import org.slf4j.helpers.NOPLogger
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class IslandTripTest {
	private class Trace : AutomationDebug.Sink {
		val lines = ArrayList<String>()
		override val enabled = true

		override fun write(message: String) {
			lines += message
		}

		override fun writeThrottled(key: String, interval: Int, text: String) {
			lines += text
		}
	}

	/**
	 * A fake Hypixel: a `/warp` changes the world [WARP_TICKS] ticks later (unless [ignoredWarps] turns it down), the
	 * location stays unknown for [LOCATE_TICKS], then names the island and the next of its [lobbies].
	 */
	private class World(island: IslandType, server: String) : IslandTravel.Env {
		override var connected = true
		override var island = island
		override var server = server
		override var onSkyBlock = true
		override var screen = IslandTravel.ScreenState.NONE
		override var nowMs = 1_000_000L
		val sent = ArrayList<String>()
		val sentAtMs = ArrayList<Long>()
		/** When each world change happened. */
		val changedAtMs = ArrayList<Long>()
		/** The lobbies each island hands out next. */
		val lobbies = HashMap<IslandType, ArrayDeque<String>>()
		/** The next warps Hypixel turns down without a world change. */
		var ignoredWarps = 0
		lateinit var trip: IslandTrip
		private var warpIsland: IslandType? = null
		private var warpTicks = 0
		private var locateIsland: IslandType? = null
		private var locateTicks = 0

		override fun sendCommand(command: String) {
			sent += command
			sentAtMs += nowMs
			if (ignoredWarps > 0) {
				ignoredWarps--
				return
			}
			warpIsland = WARPS.getValue(command.removePrefix("warp "))
			warpTicks = WARP_TICKS
		}

		/** One client tick: the world first (the packets), then the trip, as in the client. */
		fun tick() {
			nowMs += 50L
			warpIsland?.let { destination ->
				if (--warpTicks > 0) return@let
				warpIsland = null
				changedAtMs += nowMs
				island = IslandType.NONE
				server = ""
				locateIsland = destination
				locateTicks = LOCATE_TICKS
				trip.onWorldChange(false)
			}
			locateIsland?.let { destination ->
				if (--locateTicks > 0) return@let
				locateIsland = null
				island = destination
				server = lobbies[destination]?.removeFirstOrNull() ?: "${destination.name.lowercase()}-${changedAtMs.size}"
			}
			trip.tick()
		}

		fun tickUntil(maxTicks: Int = 200, done: () -> Boolean) {
			var ticks = 0
			while (!done()) {
				if (++ticks > maxTicks) fail("not done after $maxTicks ticks: ${trip.statusLine()}")
				tick()
			}
		}

		fun tickWhileBusy() = tickUntil(MAX_TICKS) { !trip.busy }

		companion object {
			val WARPS = IslandType.entries.mapNotNull(IslandWarps::destination).associate { it.warp to it.island }
			const val WARP_TICKS = 6
			const val LOCATE_TICKS = 4
			const val MAX_TICKS = 5_000
		}
	}

	private fun trip(world: World, trace: Trace = Trace(), announced: MutableList<String> = ArrayList(), lobbyHopping: () -> Boolean = { true }): IslandTrip {
		val trip = IslandTrip(
			"Test bot", NOPLogger.NOP_LOGGER, trace, lobbyHopping, { announced += it }, world, Random(7), TransferCooldown(java.util.Random(7)),
		)
		world.trip = trip
		trip.reset()
		return trip
	}

	private fun lobbies(vararg servers: String) = ArrayDeque(servers.toList())

	@Test
	fun `a lobby hop on Galatea goes out to the Hub and back into another lobby, as the Hideonleaf bot's hops do`() {
		val world = World(IslandType.GALATEA, "mini1A")
		world.lobbies[IslandType.HUB] = lobbies("mega1")
		world.lobbies[IslandType.GALATEA] = lobbies("mini2B")
		val trace = Trace()
		val announced = ArrayList<String>()
		val trip = trip(world, trace, announced)
		assertTrue(trip.hopLobby("no target here"))
		assertTrue(trip.busy)
		world.tickWhileBusy()
		assertEquals(IslandTrip.Status.ARRIVED, trip.status)
		assertEquals("", trip.failure)
		assertNull(trip.failureCause)
		assertEquals(listOf("warp hub", "warp galatea"), world.sent)
		assertEquals("mini2B", trip.lobbyServer)
		// The way back waited for Hypixel's transfer cooldown after the arrival in the Hub.
		assertTrue(world.sentAtMs[1] - world.changedAtMs[0] >= TransferCooldown.COOLDOWN_MS + TransferCooldown.MARGIN_MIN_MS)
		assertEquals(listOf("hopping lobby: no target here"), announced)
		// The Hideonleaf bot's hop lines and state reasons (HOP_SEND_HUB -> HOP_WAIT_HUB -> HOP_WAIT_GALATEA).
		assertTrue("HOP #1 streak=1 backoff=0t: no target here" in trace.lines, "${trace.lines}")
		assertTrue("ISLAND IDLE -> HOP_SEND_VIA after 0t (hop: no target here)" in trace.lines, "${trace.lines}")
		assertTrue("ISLAND HOP_SEND_VIA -> HOP_WAIT_VIA after 1t (sent /warp hub)" in trace.lines, "${trace.lines}")
		assertTrue(trace.lines.any { it.startsWith("ISLAND HOP_WAIT_VIA -> WAIT_TARGET after ") && it.endsWith("t (sent /warp galatea from hub mega1)") })
		assertTrue("visited=mini1A/mini2B, hops=1, hopStreak=1" in trip.statusLine(), trip.statusLine())
	}

	@Test
	fun `a lobby hop on the Hub goes out to the private island`() {
		val world = World(IslandType.HUB, "mega1")
		world.lobbies[IslandType.HUB] = lobbies("mega2")
		val trip = trip(world)
		assertTrue(trip.hopLobby("crowded"))
		world.tickWhileBusy()
		assertEquals(IslandTrip.Status.ARRIVED, trip.status)
		assertEquals(listOf("warp home", "warp hub"), world.sent)
		assertEquals("mega2", trip.lobbyServer)
	}

	@Test
	fun `a warp to Galatea settles in its lobby and forgets the lobbies of the Hub`() {
		val world = World(IslandType.HUB, "mega1")
		world.lobbies[IslandType.GALATEA] = lobbies("mini3C")
		val trace = Trace()
		val trip = trip(world, trace)
		assertTrue(trip.warpToIsland(IslandType.GALATEA))
		world.tickWhileBusy()
		assertEquals(IslandTrip.Status.ARRIVED, trip.status)
		assertEquals(listOf("warp galatea"), world.sent)
		assertEquals("mini3C", trip.lobbyServer)
		assertTrue(trace.lines.any { it.startsWith("ISLAND TRIP_SEND -> TRIP_WAIT after ") && it.endsWith("(sent /warp galatea (1/4) from HUB mega1)") })
		assertTrue(trace.lines.any { it.startsWith("ISLAND TRIP_WAIT -> WAIT_TARGET after ") && it.contains("(travel: on Galatea ") })
		assertTrue("visited=mini3C, hops=0" in trip.statusLine(), trip.statusLine())
	}

	@Test
	fun `a warp right after a world change waits for the transfer cooldown`() {
		val world = World(IslandType.HUB, "mega1")
		val trip = trip(world)
		val changedAt = world.nowMs
		trip.onWorldChange(false)
		assertTrue(trip.warpToIsland(IslandType.GALATEA))
		world.tickUntil { world.sent.isNotEmpty() }
		assertTrue(world.sentAtMs[0] - changedAt >= TransferCooldown.COOLDOWN_MS + TransferCooldown.MARGIN_MIN_MS)
	}

	@Test
	fun `a warp without any effect is sent four times, then fails as a failsafe`() {
		val world = World(IslandType.HUB, "mega1")
		world.ignoredWarps = Int.MAX_VALUE
		val trip = trip(world)
		assertTrue(trip.warpToIsland(IslandType.GALATEA))
		world.tickWhileBusy()
		assertEquals(IslandTrip.Status.FAILED, trip.status)
		assertEquals(BotStopCause.FAILSAFE, trip.failureCause)
		assertEquals(List(IslandWarps.MAX_SENDS) { "warp galatea" }, world.sent)
		assertEquals(
			"could not warp to Galatea: /warp galatea had no effect after 8 s (4 tries; is Galatea unlocked as a fast travel destination?)",
			trip.failure,
		)
	}

	@Test
	fun `Hypixel refusing a locked island ends the warp as a normal end`() {
		val world = World(IslandType.HUB, "mega1")
		world.ignoredWarps = 1
		val trip = trip(world)
		assertTrue(trip.warpToIsland(IslandType.GALATEA))
		trip.onChat("You haven't unlocked this fast travel destination!")
		assertTrue(trip.busy, "only a reply to a sent warp counts")
		world.tickUntil { world.sent.isNotEmpty() }
		trip.onChat("You haven't unlocked this fast travel destination!")
		assertEquals(IslandTrip.Status.FAILED, trip.status)
		assertEquals(BotStopCause.END, trip.failureCause)
		assertEquals("Galatea is not unlocked as a fast travel destination (/warp galatea refused)", trip.failure)
	}

	@Test
	fun `a hop warp Hypixel turns down is sent again`() {
		val world = World(IslandType.GALATEA, "mini1A")
		world.lobbies[IslandType.GALATEA] = lobbies("mini2B")
		world.ignoredWarps = 1
		val trace = Trace()
		val trip = trip(world, trace)
		assertTrue(trip.hopLobby("no target here"))
		world.tickWhileBusy()
		assertEquals(IslandTrip.Status.ARRIVED, trip.status)
		assertEquals(listOf("warp hub", "warp hub", "warp galatea"), world.sent)
		assertTrue(trace.lines.any { it.endsWith("(/warp hub had no effect after ${IslandTravel.WARP_RETRY_TICKS + 1}t)") }, "${trace.lines}")
	}

	@Test
	fun `a hop that lands in the lobby it just left hops on`() {
		val world = World(IslandType.GALATEA, "mini1A")
		world.lobbies[IslandType.GALATEA] = lobbies("mini1A", "mini2B")
		val announced = ArrayList<String>()
		val trip = trip(world, announced = announced)
		assertTrue(trip.hopLobby("no target here"))
		world.tickWhileBusy()
		assertEquals(IslandTrip.Status.ARRIVED, trip.status)
		assertEquals(listOf("warp hub", "warp galatea", "warp hub", "warp galatea"), world.sent)
		assertEquals("mini2B", trip.lobbyServer)
		assertTrue("hops=2, hopStreak=1" in trip.statusLine(), "a revisit is no fruitless hop: ${trip.statusLine()}")
		assertEquals(2, announced.size)
		assertTrue(announced[1].startsWith("hopping lobby: lobby mini1A was visited "), announced[1])
	}

	@Test
	fun `with lobby hopping switched off a hop is cancelled before its first warp`() {
		val world = World(IslandType.GALATEA, "mini1A")
		var hopping = true
		val trip = trip(world, lobbyHopping = { hopping })
		assertTrue(trip.hopLobby("no target here"))
		hopping = false
		world.tick()
		assertEquals(IslandTrip.Status.IDLE, trip.status)
		assertEquals("lobby hopping switched off: hop cancelled", trip.failure)
		assertTrue(world.sent.isEmpty())
		assertEquals("mini1A", trip.lobbyServer)
	}

	@Test
	fun `requests that cannot work are refused without a command`() {
		val world = World(IslandType.PRIVATE_ISLAND, "m12")
		val trip = trip(world)
		assertFalse(trip.hopLobby("crowded"))
		assertEquals("private island has no other lobbies", trip.failure)
		assertFalse(trip.warpToIsland(IslandType.CATACOMBS))
		assertEquals("no /warp is known for catacombs", trip.failure)
		world.onSkyBlock = false
		assertFalse(trip.warpToIsland(IslandType.HUB))
		assertEquals("not in SkyBlock", trip.failure)
		assertEquals(IslandTrip.Status.IDLE, trip.status)
		world.onSkyBlock = true
		assertTrue(trip.warpToIsland(IslandType.HUB))
		assertFalse(trip.warpToIsland(IslandType.GALATEA))
		assertEquals(IslandTrip.BUSY, trip.failure)
		assertTrue(trip.busy)
		assertTrue(world.sent.isEmpty())
	}

	@Test
	fun `a cancelled warp sends nothing more`() {
		val world = World(IslandType.HUB, "mega1")
		val trip = trip(world)
		assertTrue(trip.warpToIsland(IslandType.GALATEA))
		trip.cancel()
		assertEquals(IslandTrip.Status.IDLE, trip.status)
		assertEquals("cancelled", trip.failure)
		repeat(100) { world.tick() }
		assertTrue(world.sent.isEmpty())
		assertNull(trip.phase)
	}
}
