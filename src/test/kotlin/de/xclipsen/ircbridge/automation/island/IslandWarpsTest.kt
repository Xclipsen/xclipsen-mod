package de.xclipsen.ircbridge.automation.island

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.island.IslandWarps.Reply
import de.xclipsen.ircbridge.automation.island.IslandWarps.StartMode
import de.xclipsen.ircbridge.automation.island.IslandWarps.Wait
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IslandWarpsTest {
	private fun mode(island: IslandType, onSkyBlock: Boolean = true, devWorld: Boolean = false, autoWarp: Boolean = true) =
		IslandWarps.startMode(IslandType.GALATEA, island, onSkyBlock, devWorld, autoWarp)

	@Test
	fun `on Galatea the bot hunts right away, with or without auto warp`() {
		assertEquals(StartMode.HERE, mode(IslandType.GALATEA))
		assertEquals(StartMode.HERE, mode(IslandType.GALATEA, autoWarp = false))
		assertEquals(StartMode.HERE, mode(IslandType.GALATEA, devWorld = true))
	}

	@Test
	fun `elsewhere in SkyBlock it travels with auto warp and is refused without`() {
		for (island in listOf(
			IslandType.PRIVATE_ISLAND, IslandType.HUB, IslandType.GARDEN, IslandType.TORRHUS_CANYON, IslandType.SAFARI, IslandType.UNKNOWN,
		)) {
			assertEquals(StartMode.TRAVEL, mode(island), "$island")
			assertEquals(StartMode.ELSEWHERE, mode(island, autoWarp = false), "$island")
		}
	}

	@Test
	fun `outside SkyBlock the start is refused whatever the option`() {
		assertEquals(StartMode.NOT_SKYBLOCK, mode(IslandType.NONE, onSkyBlock = false))
		assertEquals(StartMode.NOT_SKYBLOCK, mode(IslandType.NONE, onSkyBlock = false, autoWarp = false))
	}

	@Test
	fun `the testmod world counts as SkyBlock`() {
		assertEquals(StartMode.TRAVEL, mode(IslandType.HUB, onSkyBlock = false, devWorld = true))
		assertEquals(StartMode.ELSEWHERE, mode(IslandType.HUB, onSkyBlock = false, devWorld = true, autoWarp = false))
	}

	private fun verdict(island: IslandType, worldChanged: Boolean, ticksSinceSend: Int, islandTicks: Int = 0, onSkyBlock: Boolean = true) =
		IslandWarps.waitVerdict(IslandType.GALATEA, island, onSkyBlock, worldChanged, ticksSinceSend, islandTicks)

	@Test
	fun `Galatea is the arrival, also without a world change (testmod warps keep the world)`() {
		assertEquals(Wait.ARRIVED, verdict(IslandType.GALATEA, worldChanged = true, ticksSinceSend = 30))
		assertEquals(Wait.ARRIVED, verdict(IslandType.GALATEA, worldChanged = false, ticksSinceSend = 40))
	}

	@Test
	fun `a warp without a world change waits, then counts as without effect`() {
		val limit = IslandWarps.NO_EFFECT_TICKS
		assertEquals(Wait.WAIT, verdict(IslandType.HUB, worldChanged = false, ticksSinceSend = limit, islandTicks = 500))
		assertEquals(Wait.NO_EFFECT, verdict(IslandType.HUB, worldChanged = false, ticksSinceSend = limit + 1, islandTicks = 500))
	}

	@Test
	fun `a landing on another island must hold before it counts as a failed warp`() {
		val hold = IslandWarps.WRONG_ISLAND_TICKS
		assertEquals(Wait.WAIT, verdict(IslandType.HUB, worldChanged = true, ticksSinceSend = 60, islandTicks = hold - 1))
		assertEquals(Wait.WRONG_ISLAND, verdict(IslandType.HUB, worldChanged = true, ticksSinceSend = 60, islandTicks = hold))
	}

	@Test
	fun `after a world change the location gets time to be read`() {
		val timeout = IslandWarps.LOCATION_TIMEOUT_TICKS
		// Reset on the world change: no island and not SkyBlock until the tab list or the Mod API reports again.
		assertEquals(Wait.WAIT, verdict(IslandType.NONE, worldChanged = true, ticksSinceSend = timeout, islandTicks = timeout, onSkyBlock = false))
		assertEquals(Wait.WAIT, verdict(IslandType.UNKNOWN, worldChanged = true, ticksSinceSend = timeout, islandTicks = timeout))
		assertEquals(Wait.UNKNOWN_ISLAND, verdict(IslandType.UNKNOWN, worldChanged = true, ticksSinceSend = timeout + 1, islandTicks = 200))
		assertEquals(
			Wait.LEFT_SKYBLOCK,
			verdict(IslandType.NONE, worldChanged = true, ticksSinceSend = timeout + 1, islandTicks = 200, onSkyBlock = false),
		)
	}

	@Test
	fun `failed sends are retried after a doubling backoff, then the trip gives up`() {
		val base = IslandWarps.RETRY_BASE_TICKS
		val margin = IslandWarps.RETRY_MARGIN_TICKS
		for (seed in 0 until 20) {
			val random = Random(seed)
			for (failed in 1 until IslandWarps.MAX_SENDS) {
				val minimum = base shl (failed - 1)
				val delay = assertNotNull(IslandWarps.retryDelayTicks(failed, random), "retry after $failed")
				assertTrue(delay in minimum..minimum + margin, "delay $delay after $failed failed sends")
			}
		}
		assertNull(IslandWarps.retryDelayTicks(IslandWarps.MAX_SENDS, Random(1)))
		val delays = (0 until 30).mapTo(HashSet()) { IslandWarps.retryDelayTicks(1, Random(it)) }
		assertTrue(delays.size > 5, "the margin varies between retries")
	}

	@Test
	fun `Hypixel's refusals end the trip`() {
		assertEquals(Reply.LOCKED, IslandWarps.reply("You haven't unlocked this fast travel destination!", IslandWarps.GALATEA))
		assertEquals(Reply.LOCKED, IslandWarps.reply("§cYou haven't unlocked this fast travel destination!", IslandWarps.GALATEA))
		assertEquals(Reply.LOCKED, IslandWarps.reply("  You have not unlocked   this warp yet!", IslandWarps.GALATEA))
		assertEquals(Reply.LOCKED, IslandWarps.reply("You haven’t unlocked Galatea yet!", IslandWarps.GALATEA))
		assertEquals(
			Reply.UNKNOWN_DESTINATION,
			IslandWarps.reply("§cUnknown destination! Check the Fast Travel menu to view options!", IslandWarps.GALATEA),
		)
	}

	@Test
	fun `other lines, quotes in player chat and retryable refusals do not end it`() {
		for (line in listOf(
			"Warping...",
			"Sending to server mini123AB...",
			"Woah slow down, you're doing that too fast!",
			"You haven't unlocked this recipe!",
			"[MVP+] Someone: You haven't unlocked this fast travel destination!",
			"Party > [VIP] Someone: Unknown destination! Check the Fast Travel menu to view options!",
			"Guild > Someone: You haven't unlocked this fast travel destination!",
			"",
		)) {
			assertNull(IslandWarps.reply(line, IslandWarps.GALATEA), line)
		}
	}

	@Test
	fun `a warp names its island, and other islands' refusals do not match its own name`() {
		assertEquals(Reply.LOCKED, IslandWarps.reply("You haven't unlocked The Park yet!", assertNotNull(IslandWarps.destination(IslandType.THE_PARK))))
		assertNull(IslandWarps.reply("You haven't unlocked The Park yet!", IslandWarps.GALATEA))
		assertEquals(Reply.LOCKED, IslandWarps.reply("You haven't unlocked this fast travel destination!", IslandWarps.HUB))
	}

	@Test
	fun `the warps of the islands, and islands without one`() {
		assertEquals("hub", IslandWarps.destination(IslandType.HUB)?.warp)
		assertEquals("galatea", IslandWarps.destination(IslandType.GALATEA)?.warp)
		assertEquals("home", IslandWarps.destination(IslandType.PRIVATE_ISLAND)?.warp)
		for (island in listOf(
			IslandType.CATACOMBS, IslandType.KUUDRA_ARENA, IslandType.THE_RIFT, IslandType.MINESHAFT, IslandType.PRIVATE_ISLAND_GUEST,
			IslandType.GARDEN_GUEST, IslandType.NONE, IslandType.ANY, IslandType.UNKNOWN,
		)) {
			assertNull(IslandWarps.destination(island), "$island")
		}
		for (island in IslandType.entries) {
			val destination = IslandWarps.destination(island) ?: continue
			assertEquals(island, destination.island)
			assertTrue(destination.warp.matches(Regex("[a-z_]+")), destination.warp)
		}
	}

	@Test
	fun `a lobby hop goes through the Hub, and on the Hub through the private island`() {
		assertEquals(IslandWarps.HUB, IslandWarps.via(IslandWarps.GALATEA))
		assertEquals(IslandWarps.HUB, IslandWarps.via(assertNotNull(IslandWarps.destination(IslandType.SPIDER_DEN))))
		assertEquals(IslandWarps.PRIVATE_ISLAND, IslandWarps.via(IslandWarps.HUB))
		assertFalse(IslandWarps.PRIVATE_ISLAND.publicLobbies)
		assertFalse(assertNotNull(IslandWarps.destination(IslandType.GARDEN)).publicLobbies)
		assertTrue(IslandWarps.HUB.publicLobbies)
	}
}
