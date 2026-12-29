package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.IslandTrip.Failure
import de.xclipsen.ircbridge.automation.travel.IslandTrip.State
import de.xclipsen.ircbridge.automation.travel.IslandTrip.Target
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The way to another island ([IslandTrip]) from the choice of the warp to standing there, starting in the Hub. */
class IslandTripTest {
	private val limits = WarpLimits()
	private val world = FakeWarpWorld(limits)
	private val fake = FakeWarpMemory()
	private var closing = -1
	private val restart = ServerRestart({ closing })
	private val observer = WarpObserver(world, fake.memory, limits)
	private val trip = IslandTrip(world, fake.memory, limits, restart)

	private val end = Target(IslandType.THE_END)

	init {
		stand("hub")
	}

	private fun landing(id: String): WarpPlace = assertNotNull(Warps.byName(id)?.landing)

	private fun stand(id: String) {
		world.put(landing(id))
		world.island = assertNotNull(Warps.byName(id)).island
	}

	/** One client tick; the client feeds [restart] before the bots, also while none runs. */
	private fun tick(): State {
		restart.tick(world.now)
		return trip.tick(world.now).also { world.now += FakeWarpWorld.TICK_MS }
	}

	/** Ticks for [ms] or until the trip is over. */
	private fun run(ms: Long): State {
		val end = world.now + ms
		while (world.now < end) if (tick() != State.GOING) break
		return trip.state
	}

	private fun runToSend(count: Int = 1) {
		var left = 3_000
		while (world.commands.size < count && left-- > 0) tick()
		assertEquals(count, world.commands.size, "${trip.statusLine()}")
	}

	private fun say(line: String) {
		restart.onMessage(line, world.now)
		observer.onMessage(line, world.now)
		trip.onMessage(line, world.now)
	}

	/** Another server that has not told its island yet. */
	private fun changeWorld() {
		world.island = IslandType.NONE
		enterWorld()
	}

	private fun enterWorld() {
		world.level = Any()
		restart.onWorldChange(world.now)
		trip.onWorldChange(world.now)
	}

	/** The teleport of the accepted warp [id]: the new server tells its island a second later. */
	private fun teleport(id: String): State {
		changeWorld()
		run(1_000)
		stand(id)
		return run(10_000)
	}

	private fun lock(vararg ids: String) = ids.forEach { fake.memory.lock(assertNotNull(Warps.byName(it)), world.now) }

	@Test
	fun `it sends the warp and arrives once the new island has settled`() {
		trip.start(end, world.now)
		assertFalse(trip.expectsMove)
		runToSend()
		assertEquals(listOf("warp end"), world.commands)
		assertTrue(trip.expectsMove)
		say("§7Warping...")
		run(2_000)
		val changed = world.now
		assertEquals(State.ARRIVED, teleport("end"))
		// 3 s for the location, a second of standing there.
		assertTrue(world.now - changed in 4_000L..4_200L, "${world.now - changed}")
		assertFalse(trip.expectsMove)
		assertFalse(trip.skipsGuards)
		assertEquals(1, world.commands.size)
	}

	@Test
	fun `a world change in the very tick of the command is its own already`() {
		trip.start(end, world.now)
		runToSend()
		// Before the next tick.
		world.now -= FakeWarpWorld.TICK_MS
		changeWorld()
		assertTrue(trip.expectsMove)
		stand("end")
		assertEquals(State.ARRIVED, run(10_000))
	}

	@Test
	fun `at the target already nothing is sent`() {
		trip.start(Target(IslandType.HUB), world.now)
		assertEquals(State.ARRIVED, tick())
		trip.start(Target(IslandType.HUB, landing("wizard")), world.now)
		assertEquals(State.ARRIVED, tick())
		assertTrue(world.commands.isEmpty())
	}

	@Test
	fun `the warp with the shortest way to the place is taken, without a place the island's first`() {
		for ((target, warp) in listOf(
			Target(IslandType.THE_FARMING_ISLANDS) to "barn",
			Target(IslandType.THE_FARMING_ISLANDS, WarpPlace(170.0, 77.0, -380.0)) to "desert",
			Target(IslandType.THE_FARMING_ISLANDS, WarpPlace(270.0, 104.0, -540.0)) to "trapper",
			// Nearer to the desert's landing than most of the barn is, but no way leads into the barn from there.
			Target(IslandType.THE_FARMING_ISLANDS, WarpPlace(150.0, 72.0, -300.0)) to "barn",
		)) {
			world.commands.clear()
			world.now += 60_000
			trip.start(target, world.now)
			runToSend()
			assertEquals(listOf("warp $warp"), world.commands)
		}
	}

	@Test
	fun `a locked warp is remembered and the next best one is taken`() {
		trip.start(Target(IslandType.THE_END, landing("drag")), world.now)
		runToSend()
		assertEquals("warp drag", world.commands.last())
		observer.onCommand("warp drag", world.now)
		val sent = world.now
		say("§cYou haven't unlocked this fast travel destination!")
		assertFalse(trip.expectsMove)
		runToSend(2)
		assertEquals("warp end", world.commands.last())
		assertTrue(world.now - sent in 1_400..2_500, "${world.now - sent} ms to the next warp")
		assertEquals(setOf("drag"), fake.locked.keys)
		say("Warping...")
		assertEquals(State.ARRIVED, teleport("end"))
	}

	@Test
	fun `without an unlocked warp there it says so and sends nothing`() {
		lock("spider", "top", "arachne")
		val den = Target(IslandType.SPIDER_DEN)
		val why = "no unlocked warp leads to Spider's Den (/warp spider, /warp top, /warp arachne)"
		assertEquals(why, trip.blocker(den, world.now))
		trip.start(den, world.now)
		assertEquals(State.FAILED, run(1_000))
		assertEquals(Failure.NO_WARP, trip.failure)
		assertFalse(Failure.NO_WARP.isFailsafe)
		assertEquals(why, trip.failureText)
		assertTrue(world.commands.isEmpty())
		assertEquals("no warp a bot takes leads to The Rift", trip.blocker(Target(IslandType.THE_RIFT), world.now))
		assertNull(trip.blocker(end, world.now))
		// Standing there, no warp is needed.
		stand("spider")
		assertNull(trip.blocker(den, world.now))
	}

	@Test
	fun `the last locked warp ends it`() {
		lock("deep")
		trip.start(Target(IslandType.GOLD_MINES), world.now)
		runToSend()
		say("You haven't unlocked this fast travel destination!")
		assertEquals(State.FAILED, run(200))
		assertEquals(Failure.NO_WARP, trip.failure)
		assertEquals("no unlocked warp leads to Gold Mines (/warp golem)", trip.failureText)
	}

	@Test
	fun `a closed part of the island counts as another island`() {
		stand("dwarves")
		val tunnels = Target(IslandType.DWARVEN_MINES, WarpPlace(0.0, 128.0, 300.0))
		trip.start(tunnels, world.now)
		runToSend()
		assertEquals("warp camp", world.commands.last())
		say("Warping...")
		// The same world, the same island: only the place changes.
		world.put(landing("camp"))
		assertEquals(State.ARRIVED, run(2_000))
		trip.start(tunnels, world.now)
		assertEquals(State.ARRIVED, tick())

		lock("camp", "howl")
		stand("dwarves")
		assertEquals("no unlocked warp leads to Glacite Tunnels, Dwarven Mines (/warp camp)", trip.blocker(tunnels, world.now))
		assertEquals("no unlocked warp leads to Howling Cave, The Park (/warp howl)", trip.blocker(Target(IslandType.THE_PARK, landing("howl")), world.now))
		assertEquals("no warp leads to that part of Deep Caverns", trip.blocker(Target(IslandType.DEEP_CAVERNS, WarpPlace(0.0, 40.0, 0.0)), world.now))
	}

	@Test
	fun `the old island in the tab list is not believed for 3 seconds`() {
		stand("end")
		world.state = WarpLimits.Situation(lastFightMs = world.now)
		trip.start(Target(IslandType.THE_END, landing("void")), world.now)
		run(1_000)
		say("[Important] This server will restart soon: Scheduled Reboot")
		enterWorld()
		world.put(landing("void"))
		assertTrue(trip.skipsGuards)
		assertEquals(State.GOING, run(2_900))
		stand("hub")
		assertEquals(State.GOING, run(150))
		assertFalse(trip.skipsGuards)
		assertTrue(world.commands.isEmpty())
		runToSend()
		assertEquals("warp void", world.commands.last())
	}

	@Test
	fun `an announced restart is no foreign move and the trip goes on from there`() {
		world.state = WarpLimits.Situation(lastFightMs = world.now)
		trip.start(end, world.now)
		run(1_000)
		say("§c[Important] §eThis server will restart soon: §bGame Update")
		assertFalse(trip.expectsMove)
		changeWorld()
		assertTrue(trip.expectsMove)
		run(1_000)
		stand("hub")
		runToSend()
		say("Warping...")
		assertEquals(State.ARRIVED, teleport("end"))

		// The next change is not covered by the old announcement.
		changeWorld()
		assertFalse(trip.expectsMove)
	}

	@Test
	fun `a restart while no trip is under way leads back, seen by the sidebar alone`() {
		val den = Target(IslandType.SPIDER_DEN)
		stand("spider")
		lock("spider", "top", "arachne")
		trip.start(den, world.now)
		assertEquals(State.ARRIVED, tick())
		closing = 12
		tick()
		closing = -1
		changeWorld()
		assertTrue(trip.expectsMove)
		trip.start(den, world.now)
		run(1_000)
		// Hypixel put the player on another server of the same island: no warp needed, locked or not.
		stand("spider")
		assertEquals(State.ARRIVED, run(3_000))
		assertTrue(world.commands.isEmpty())
	}

	@Test
	fun `an announcement heard while no bot ran does not excuse a later change`() {
		restart.onMessage("[Important] This server will restart soon: Scheduled Reboot", world.now)
		world.now += 10_000
		restart.onWorldChange(world.now)
		world.now += 5_000
		stand("spider")
		world.state = WarpLimits.Situation(lastFightMs = world.now)
		trip.start(end, world.now)
		run(1_000)
		changeWorld()
		assertFalse(trip.expectsMove)
	}

	@Test
	fun `a world change just before the start is not believed yet either`() {
		restart.onWorldChange(world.now)
		world.now += 1_000
		// The tab list still names the Hub.
		trip.start(Target(IslandType.HUB), world.now)
		assertEquals(State.GOING, run(1_900))
		assertTrue(trip.skipsGuards)
		stand("spider")
		run(200)
		assertEquals(State.GOING, trip.state)
		assertEquals(listOf("warp hub"), world.commands)
	}

	@Test
	fun `out of a visit a warp would end nothing is sent`() {
		for ((island, name) in listOf(
			IslandType.MINESHAFT to "Glacite Mineshafts", IslandType.CATACOMBS to "Dungeons",
			IslandType.KUUDRA_ARENA to "Kuudra's Hollow", IslandType.THE_RIFT to "The Rift",
		)) {
			world.island = island
			val why = "a warp would end your visit to $name"
			assertEquals(why, trip.blocker(end, world.now))
			trip.start(end, world.now)
			assertEquals(State.FAILED, run(1_000))
			assertEquals(Failure.NOT_FROM_HERE, trip.failure)
			assertEquals(why, trip.failureText)
			assertNull(trip.blocker(Target(island), world.now))
		}
		assertFalse(Failure.NOT_FROM_HERE.isFailsafe)
		assertTrue(world.commands.isEmpty())
	}

	@Test
	fun `a world change nobody announced is not the trip's`() {
		world.state = WarpLimits.Situation(lastFightMs = world.now)
		trip.start(end, world.now)
		run(1_000)
		changeWorld()
		assertFalse(trip.expectsMove)
	}

	@Test
	fun `20 seconds in a lobby or limbo are the alarm`() {
		trip.start(end, world.now)
		runToSend()
		say("Warping...")
		changeWorld()
		// All that time, and in the tick it gives up, the hotbar is another one.
		for (tick in 1..396) {
			assertEquals(State.GOING, tick())
			assertTrue(trip.skipsGuards, "$tick")
		}
		assertEquals(State.FAILED, run(300))
		assertTrue(trip.skipsGuards)
		assertEquals(Failure.LEFT_SKYBLOCK, trip.failure)
		assertTrue(Failure.LEFT_SKYBLOCK.isFailsafe)
		assertEquals(1, world.commands.size)
	}

	@Test
	fun `once stopped, a failure in a lobby rests nobody's guards any more`() {
		trip.start(end, world.now)
		runToSend()
		say("Warping...")
		changeWorld()
		run(21_000)
		assertEquals(Failure.LEFT_SKYBLOCK, trip.failure)
		// Until the bot has stopped on it, its hotbar guard would see the lobby's items.
		assertTrue(trip.skipsGuards)
		trip.stop()
		assertFalse(trip.skipsGuards)
		assertNull(trip.failure)
		// Back on SkyBlock, the next run begins without a trip.
		stand("hub")
		run(1_000)
		assertFalse(trip.skipsGuards)
	}

	@Test
	fun `a teleport up to 10 seconds after an unanswered command is its own`() {
		trip.start(end, world.now)
		runToSend(3)
		run(9_900)
		// The three tries are over and the pause before the next ones runs.
		assertEquals("the pause after a refusal", trip.waitingFor)
		assertTrue(trip.expectsMove)
		assertEquals(State.ARRIVED, teleport("end"))
		assertEquals(3, world.commands.size)

		stand("hub")
		world.now += 60_000
		trip.start(end, world.now)
		runToSend(6)
		run(10_100)
		assertFalse(trip.expectsMove)
	}

	@Test
	fun `refused in two rounds a minute apart it gives up`() {
		trip.start(end, world.now)
		for (count in 1..6) {
			runToSend(count)
			if (count == 4) assertTrue(world.now - FakeWarpWorld.START_MS >= 78_000, "a minute after the first round")
			say("Couldn't warp you! Try again later.")
		}
		assertEquals(State.FAILED, run(10_000))
		assertEquals(Failure.REFUSED, trip.failure)
		assertFalse(Failure.REFUSED.isFailsafe)
		assertEquals("no warp to The End after 6 tries, the last one /warp end (Hypixel said: Couldn't warp you!)", trip.failureText)

		// The next island waits a minute as well, and Hypixel took the player nowhere: the loop guard has nothing to count.
		val gaveUp = world.now
		trip.start(Target(IslandType.CRIMSON_ISLE), world.now)
		runToSend(7)
		assertTrue(world.now - gaveUp >= 59_900, "${world.now - gaveUp}")
		repeat(3) {
			world.now += 60_000
			trip.start(end, world.now)
			run(200_000)
			assertEquals(Failure.REFUSED, trip.failure)
		}
	}

	@Test
	fun `the last command's answer is the one it names`() {
		trip.start(end, world.now)
		for (count in 1..6) {
			runToSend(count)
			if (count < 6) say("Couldn't warp you! Try again later.")
		}
		assertEquals(State.FAILED, run(10_000))
		assertEquals("no warp to The End after 6 tries, the last one /warp end (Hypixel did not answer)", trip.failureText)
	}

	@Test
	fun `accepted but never there is the alarm`() {
		trip.start(end, world.now)
		for (count in 1..3) {
			runToSend(count)
			say("Warping...")
			run(19_000)
			assertTrue(trip.expectsMove)
		}
		assertEquals(State.FAILED, run(10_000))
		assertEquals(Failure.NO_ARRIVAL, trip.failure)
		assertTrue(Failure.NO_ARRIVAL.isFailsafe)
	}

	@Test
	fun `the cooldown costs no try and brings no teleport`() {
		trip.start(end, world.now)
		runToSend()
		say("Please wait 6 seconds between SkyBlock warps!")
		assertFalse(trip.expectsMove)
		run(6_400)
		assertEquals(1, world.commands.size)
		runToSend(2)
	}

	@Test
	fun `a fight holds it back for a minute, then the bot has to go elsewhere`() {
		trip.start(end, world.now)
		val started = world.now
		while (world.now < started + 70_000 && trip.state == State.GOING) {
			world.state = WarpLimits.Situation(lastFightMs = world.now - 1_000)
			tick()
		}
		assertEquals(Failure.BLOCKED, trip.failure)
		assertFalse(Failure.BLOCKED.isFailsafe)
		assertEquals("no warp to The End for 60 s because of a fight", trip.failureText)
		assertTrue(world.now - started in 60_000L..60_200L)
		assertTrue(world.commands.isEmpty())

		trip.start(end, world.now)
		run(8_100)
		assertEquals(1, world.commands.size)
	}

	@Test
	fun `a mob that only stands there holds it back for 10 seconds`() {
		world.state = WarpLimits.Situation(hostileNear = true)
		trip.start(end, world.now)
		run(9_900)
		assertTrue(world.commands.isEmpty())
		assertEquals("a hostile mob within 8 blocks", trip.heldBy)
		run(300)
		assertEquals(1, world.commands.size)
		assertNull(trip.heldBy)
	}

	@Test
	fun `a fourth warp to the same target in 10 minutes is one too many`() {
		val first = world.now
		repeat(3) { round ->
			stand("hub")
			trip.start(end, world.now)
			runToSend(round + 1)
			// Also when another mod hides the line.
			if (round > 0) say("Warping...")
			assertEquals(State.ARRIVED, teleport("end"))
			// There already: does not count.
			trip.start(end, world.now)
			assertEquals(State.ARRIVED, tick())
		}
		stand("hub")
		trip.start(end, world.now)
		assertEquals(State.FAILED, run(1_000))
		assertEquals(Failure.TOO_OFTEN, trip.failure)
		assertEquals("warped to The End 3 times in 10 minutes already", trip.failureText)
		assertFalse(Failure.TOO_OFTEN.isFailsafe)
		assertNull(trip.blocker(Target(IslandType.CRIMSON_ISLE), world.now))

		world.now = first + IslandTrip.LOOP_MS + 10_000
		trip.start(end, world.now)
		runToSend(4)
	}
}
