package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.FakeWarpMemory
import de.xclipsen.ircbridge.automation.travel.FakeWarpWorld
import de.xclipsen.ircbridge.automation.travel.WarpLimits
import de.xclipsen.ircbridge.automation.travel.WarpPlace
import de.xclipsen.ircbridge.automation.travel.Warps
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The `/warp` out of the pit in The End no way leads out of. */
class SoulExitTest {
	private val limits = WarpLimits()
	private val world = FakeWarpWorld(limits)
	private val fake = FakeWarpMemory()
	private val exit = SoulExit(world, fake.memory, limits)

	/** Next to the landing of `/warp drag`, and next to the one of `/warp end`. */
	private val low = WarpPlace(-587.0, 30.0, -293.0)
	private val high = WarpPlace(-517.0, 100.0, -295.0)

	init {
		world.island = IslandType.THE_END
		world.put(WarpPlace(-491.5, 24.0, -175.5))
	}

	private fun tick(): SoulBody.Exit = exit.tick(world.now).also { world.now += FakeWarpWorld.TICK_MS }

	private fun run(ms: Long): SoulBody.Exit {
		val end = world.now + ms
		while (world.now < end) if (tick() != SoulBody.Exit.RUNNING) break
		return exit.state
	}

	private fun begin(vararg goals: WarpPlace) = exit.begin(goals.toList(), world.now)

	private fun runToSend(count: Int = 1) {
		var left = 10_000
		while (world.commands.size < count && left-- > 0) tick()
		assertEquals(count, world.commands.size, exit.statusLine())
	}

	private fun landing(id: String): WarpPlace = assertNotNull(Warps.byName(id)?.landing)

	private fun arrive(id: String): SoulBody.Exit {
		exit.onMessage("§7Warping...", world.now)
		run(500)
		world.put(landing(id))
		return run(5_000)
	}

	@Test
	fun `it takes the warp nearest to a soul and is out once the player stands there`() {
		begin(low, WarpPlace(-700.0, 30.0, -293.0))
		assertFalse(exit.expectsMove(world.now))
		runToSend()
		assertEquals(listOf("warp drag"), world.commands)
		assertTrue(exit.expectsMove(world.now))
		assertEquals(SoulBody.Exit.OUT, arrive("drag"))
		assertFalse(exit.expectsMove(world.now))
	}

	@Test
	fun `another server of the island is an arrival too, another island is none`() {
		begin(low)
		runToSend()
		exit.onMessage("Warping...", world.now)
		run(500)
		world.level = Any()
		world.server = "mini2B"
		world.island = IslandType.UNKNOWN
		run(1_000)
		assertEquals(SoulBody.Exit.RUNNING, exit.state)
		assertTrue(exit.expectsMove(world.now))
		world.island = IslandType.THE_END
		world.put(landing("drag"))
		assertEquals(SoulBody.Exit.OUT, run(5_000))

		world.put(WarpPlace(-491.5, 24.0, -175.5))
		begin(low)
		runToSend(2)
		exit.onMessage("Warping...", world.now)
		world.level = Any()
		world.island = IslandType.HUB
		world.put(landing("hub"))
		assertEquals(SoulBody.Exit.FAILED, run(5_000))
	}

	@Test
	fun `the second time it takes another one`() {
		begin(low)
		runToSend()
		arrive("drag")
		world.put(WarpPlace(-491.5, 24.0, -175.5))
		begin(low)
		runToSend(2)
		assertEquals("warp end", world.commands.last())
	}

	@Test
	fun `a locked warp is remembered and the next one taken, without any there is no way out`() {
		begin(low)
		runToSend()
		exit.onMessage("You haven't unlocked this fast travel destination!", world.now)
		assertFalse(exit.expectsMove(world.now))
		runToSend(2)
		assertTrue("drag" in fake.locked)
		assertEquals("warp end", world.commands.last())
		exit.onMessage("You haven't unlocked this fast travel destination!", world.now)
		// The third one lands in the Void Sepulture, which no way leads out of either.
		assertEquals(SoulBody.Exit.NO_WARP, run(1_000))
		assertEquals(2, world.commands.size)
	}

	@Test
	fun `a landing right here is no way out`() {
		world.put(landing("end"))
		fake.memory.lock(assertNotNull(Warps.byName("drag")), world.now)
		begin(high)
		assertEquals(SoulBody.Exit.NO_WARP, exit.state)
	}

	@Test
	fun `the shared limits are waited for`() {
		repeat(WarpLimits.PER_FEW) { limits.onBotSent(world.now) }
		val start = world.now
		begin(low)
		runToSend()
		assertTrue(world.now - start >= WarpLimits.FEW_MS, "${world.now - start}")
	}

	@Test
	fun `with the hour's warps used up it does not wait`() {
		repeat(WarpLimits.PER_HOUR) { limits.onBotSent(world.now) }
		begin(low)
		assertEquals(SoulBody.Exit.FAILED, run(1_000))
		assertEquals("too many /warps in the last hour", exit.problem)
	}

	@Test
	fun `a fight holds it back for a minute at most`() {
		world.state = WarpLimits.Situation(hostileNear = true)
		begin(low)
		assertEquals(SoulBody.Exit.RUNNING, run(30_000))
		assertEquals(SoulBody.Exit.FAILED, run(60_000))
		assertEquals("no /warp for 60 s because of a hostile mob within 8 blocks", exit.problem)
		assertTrue(world.commands.isEmpty())
		assertFalse(exit.expectsMove(world.now))
		// Over in time.
		begin(low)
		run(30_000)
		world.state = WarpLimits.Situation()
		runToSend()
	}

	@Test
	fun `no answer is three commands and a pause`() {
		begin(low)
		assertEquals(SoulBody.Exit.FAILED, run(60_000))
		assertEquals(3, world.commands.size)
		assertTrue(limits.waitMs(world.now, WarpLimits.Kind.STUCK) > 50_000)
	}

	@Test
	fun `once given up nothing more is sent`() {
		begin(low)
		tick()
		exit.cancel()
		run(10_000)
		assertTrue(world.commands.isEmpty())
	}
}
