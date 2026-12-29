package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.TripWarp.Step
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The warp of a trip ([TripWarp]) from the choice to walking on, in the Dwarven Mines. */
class TripWarpTest {
	private val limits = WarpLimits()
	private val world = FakeWarpWorld(limits)
	private val fake = FakeWarpMemory()
	private val trip = TripWarp(world, fake.memory, limits, Random(7))
	private val mist = WarpPlace(0.0, 75.0, 110.0)
	private val forge = assertNotNull(Warps.byName("forge")?.landing)
	private val camp = assertNotNull(Warps.byName("camp")?.landing)

	/** A long way on foot from the Mist to the Forge. */
	private fun begin(goal: WarpPlace = forge, wayTicks: Double? = 800.0) {
		world.put(mist)
		trip.begin(near(goal), TICKS_PER_BLOCK, wayTicks, world.now)
	}

	private fun near(place: WarpPlace) = TravelGoal.Near(place.x, place.y, place.z, 1.0)

	private fun tick(): Step = trip.tick(now = world.now).also { world.now += FakeWarpWorld.TICK_MS }

	/** Ticks until something else than [Step.WALK] comes or [ticks] are over. */
	private fun run(ticks: Int): Step {
		repeat(ticks) { tick().let { if (it != Step.WALK) return it } }
		return Step.WALK
	}

	private fun runToSend(count: Int = 1) {
		var left = 1_000
		while (world.commands.size < count && left-- > 0) tick()
		assertEquals(count, world.commands.size)
	}

	private fun say(line: String) = trip.onMessage(line, world.now)

	/** Stands until the trip goes on; how many ticks. */
	private fun standing(): Int {
		var ticks = 0
		while (tick().also { step = it } == Step.STAND) ticks++
		return ticks
	}

	private var step = Step.WALK

	@Test
	fun `walks on until the warp is sure, stands, then plans from there`() {
		begin()
		runToSend()
		assertEquals(listOf("warp forge"), world.commands)
		assertTrue(trip.isSent)
		assertEquals(Step.WALK, run(5))
		say("§7Warping...")
		assertEquals(Step.STAND, run(20))
		world.put(forge)
		assertTrue(trip.ownTeleport(world.x, world.y, world.z))
		// 3 ticks on the ground and 4 to 10 of looking around.
		assertTrue(standing() in 6..12)
		assertEquals(Step.LANDED, step)
		assertFalse(trip.lobbyChanged)
		assertFalse(trip.isSent)
		assertEquals(Step.WALK, run(2_000))
		assertEquals(1, world.commands.size)
	}

	@Test
	fun `the pause before the command is 6 to 18 ticks`() {
		repeat(40) { seed ->
			val world = FakeWarpWorld()
			world.put(mist)
			val trip = TripWarp(world, FakeWarpMemory().memory, WarpLimits(), Random(seed.toLong()))
			trip.begin(near(forge), TICKS_PER_BLOCK, 800.0, world.now)
			var ticks = 0
			while (world.commands.isEmpty()) {
				trip.tick(now = world.now)
				ticks++
			}
			assertTrue(ticks - 1 in 6..18, "$ticks")
		}
	}

	@Test
	fun `a short way sends nothing`() {
		begin(wayTicks = 149.0)
		assertEquals(Step.WALK, run(400))
		assertTrue(world.commands.isEmpty())
	}

	@Test
	fun `a locked warp is remembered and the second best is taken`() {
		// Between the Forge and the camp: the Forge is nearer, the village still worth it; no way leads out of the camp.
		begin(goal = WarpPlace(0.5, 149.0, 40.0), wayTicks = 1_500.0)
		runToSend()
		assertEquals("warp forge", world.commands.last())
		say("You haven't unlocked this fast travel destination!")
		runToSend(2)
		assertEquals("warp dwarves", world.commands.last())
		assertEquals(setOf("forge"), fake.locked.keys)

		begin()
		for (warp in Warps.on(IslandType.DWARVEN_MINES)) fake.memory.lock(warp, world.now)
		begin()
		assertEquals(Step.WALK, run(400))
		assertEquals(2, world.commands.size)
	}

	@Test
	fun `an unknown destination is off for the session`() {
		begin()
		runToSend()
		say("Unknown destination! Check the Fast Travel menu to view options!")
		assertEquals(Step.WALK, tick())
		assertTrue(fake.memory.isOff(assertNotNull(Warps.byName("forge"))))
		assertTrue(fake.locked.isEmpty())
	}

	@Test
	fun `without an answer it is sent once more after 3 seconds, never a third time`() {
		begin()
		runToSend()
		run(59)
		assertEquals(1, world.commands.size)
		run(3)
		assertEquals(2, world.commands.size)
		assertEquals(Step.WALK, run(5_000))
		assertEquals(2, world.commands.size)
	}

	@Test
	fun `a teleport that comes after it was given up is still its own`() {
		begin()
		runToSend(2)
		run(80)
		assertFalse(trip.isSent)
		world.put(forge)
		assertTrue(trip.ownTeleport(world.x, world.y, world.z))
		standing()
		assertEquals(Step.LANDED, step)
	}

	@Test
	fun `a second command held back past the first one's time is watched as well`() {
		begin()
		runToSend()
		world.state = WarpLimits.Situation(hostileNear = true)
		run(260)
		assertFalse(trip.ownTeleport(forge.x, forge.y, forge.z, world.now))
		world.state = WarpLimits.Situation()
		runToSend(2)
		say("Warping...")
		assertTrue(trip.ownTeleport(forge.x, forge.y, forge.z, world.now))
		world.put(forge)
		assertTrue(standing() in 6..12)
		assertEquals(Step.LANDED, step)
	}

	@Test
	fun `a Warping line after the answer timeout is waited for`() {
		begin()
		runToSend()
		world.state = WarpLimits.Situation(hostileNear = true)
		run(100)
		say("Warping...")
		world.state = WarpLimits.Situation()
		assertTrue(trip.isSent)
		run(150)
		assertEquals(1, world.commands.size)
		world.put(forge)
		standing()
		assertEquals(Step.LANDED, step)
	}

	@Test
	fun `a cancelled warp is forgotten after 10 seconds`() {
		begin()
		runToSend()
		say("Warping...")
		trip.cancel()
		assertTrue(trip.ownTeleport(forge.x, forge.y, forge.z, world.now + 9_000))
		assertFalse(trip.ownTeleport(forge.x, forge.y, forge.z, world.now + 10_000))
	}

	@Test
	fun `a new trip does not take an old warp's place change for its own`() {
		// Nobody ticked since the cancel, the player is on another island or somewhere else on this one.
		for (move in listOf<() -> Unit>({ world.level = Any(); world.island = IslandType.HUB }, { world.put(WarpPlace(-48.5, 200.0, -121.5)) })) {
			for (waited in listOf(2_000L, 60_000L)) {
				world.island = IslandType.DWARVEN_MINES
				begin()
				runToSend(world.commands.size + 1)
				say("Warping...")
				trip.cancel()
				world.now += waited
				move()
				trip.begin(near(forge), TICKS_PER_BLOCK, 100.0, world.now)
				assertEquals(Step.WALK, run(300))
				world.now += 300_000
			}
		}
	}

	@Test
	fun `a warp that never comes lets the walk go on`() {
		begin()
		runToSend()
		say("Warping...")
		assertTrue(standing() in 190..205)
		assertEquals(Step.WALK, step)
	}

	@Test
	fun `stuck while a late warp is on its way waits for it`() {
		begin()
		runToSend(2)
		run(80)
		say("Warping...")
		assertTrue(trip.isSent)
		assertTrue(trip.stuck(world.now))
		assertEquals(Step.STAND, tick())
		assertTrue(standing() in 190..205)
		assertEquals(Step.FAILED, step)
	}

	@Test
	fun `a refusal is a minute without warps`() {
		begin()
		runToSend()
		say("Couldn't warp you! Try again later.")
		run(20)
		begin()
		run(1_100)
		assertEquals(1, world.commands.size)
		run(200)
		assertEquals(1, world.commands.size, "the way is short by now")
		begin()
		run(30)
		assertEquals(2, world.commands.size)
	}

	@Test
	fun `a warp that no longer pays is dropped`() {
		world.state = WarpLimits.Situation(hostileNear = true)
		begin(wayTicks = 312.0)
		run(200)
		world.state = WarpLimits.Situation()
		assertEquals(Step.WALK, run(400))
		assertTrue(world.commands.isEmpty())
	}

	@Test
	fun `no warp into another teleport`() {
		begin()
		repeat(100) {
			trip.tick(hopping = true, now = world.now)
			world.now += FakeWarpWorld.TICK_MS
		}
		assertTrue(world.commands.isEmpty())
	}

	@Test
	fun `a cancelled trip sends nothing`() {
		begin()
		trip.cancel()
		run(400)
		assertTrue(world.commands.isEmpty())
	}

	@Test
	fun `another server of the same island is told, another island is the alarm`() {
		begin()
		runToSend()
		say("Warping...")
		world.level = Any()
		world.island = IslandType.NONE
		assertEquals(Step.STAND, tick())
		world.island = IslandType.DWARVEN_MINES
		world.server = "mini2B"
		world.put(forge)
		standing()
		assertEquals(Step.LANDED, step)
		assertTrue(trip.lobbyChanged)

		world.now += 60_000
		begin()
		assertFalse(trip.lobbyChanged)
		runToSend(2)
		say("Warping...")
		world.level = Any()
		world.island = IslandType.HUB
		assertEquals(Step.FAILED, tick())
	}

	@Test
	fun `limbo is the alarm, and nothing is sent there`() {
		begin()
		runToSend()
		world.level = Any()
		world.island = IslandType.NONE
		assertEquals(Step.STAND, tick())
		assertTrue(standing() in 150..200)
		assertEquals(Step.FAILED, step)
		assertEquals(1, world.commands.size)
	}

	@Test
	fun `stuck, the nearest warp is taken though it saves nothing, the second time is the alarm`() {
		begin(goal = WarpPlace(0.5, 128.0, 210.0), wayTicks = 100.0)
		run(50)
		assertTrue(trip.stuck(world.now))
		while (world.commands.isEmpty()) assertEquals(Step.STAND, tick())
		assertEquals("warp camp", world.commands.last())
		say("Warping...")
		world.put(camp)
		standing()
		assertEquals(Step.LANDED, step)
		assertFalse(trip.stuck(world.now), "the same trip")

		begin(goal = WarpPlace(0.5, 128.0, 210.0), wayTicks = 100.0)
		assertFalse(trip.stuck(world.now), "within a minute")
		world.now += 60_000
		assertTrue(trip.stuck(world.now))
	}

	@Test
	fun `stuck nearer to the goal than any warp lands is the alarm at once`() {
		begin(goal = WarpPlace(0.5, 128.0, 210.0), wayTicks = 100.0)
		assertFalse(trip.stuck(world.now) { it.distance(0.5, 128.0, 210.0) < 8.0 }, "/warp camp lands ten blocks away")
		assertTrue(trip.stuck(world.now) { it.distance(0.5, 128.0, 210.0) < 40.0 })
	}

	@Test
	fun `stuck where its own warp led, the trip takes another one, also one further from the goal`() {
		begin()
		runToSend()
		say("Warping...")
		world.put(forge)
		standing()
		assertEquals(Step.LANDED, step)
		world.now += 60_000
		assertFalse(trip.stuck(world.now, strictly = true) { false }, "no way leads on from any other")
		assertTrue(trip.stuck(world.now) { false })
		runToSend(2)
		assertEquals(listOf("warp forge", "warp dwarves"), world.commands)
	}

	@Test
	fun `a goal no way on foot leads to is worth a warp from anywhere, and no warp leads elsewhere`() {
		// Beside the wall between the mines and the Glacite Tunnels, a short way through it.
		world.put(WarpPlace(0.0, 128.0, 180.0))
		trip.begin(near(WarpPlace(0.5, 128.0, 195.0)), TICKS_PER_BLOCK, null, world.now)
		runToSend()
		assertEquals(listOf("warp camp"), world.commands)
		// From the village to the other side of that wall: never to the base camp, though it is the nearest.
		trip.cancel()
		world.now += 60_000
		world.put(WarpPlace(0.0, 200.0, -140.0))
		trip.begin(near(WarpPlace(0.0, 128.0, 180.0)), TICKS_PER_BLOCK, null, world.now)
		run(100)
		assertFalse("warp camp" in world.commands.drop(1))
	}

	@Test
	fun `a goal a long way around from a landing right under it takes another warp or none`() {
		world.put(WarpPlace(-93.0, 142.0, 108.0))
		trip.begin(near(WarpPlace(-64.0, 221.0, -131.0)), TICKS_PER_BLOCK, null, world.now)
		run(100)
		assertFalse("warp dwarves" in world.commands, "${world.commands}")
	}

	@Test
	fun `no way from the warp's landing either, then the part of the island it is in was wrong`() {
		val camp = WarpPlace(0.5, 128.0, 200.5)
		world.put(WarpPlace(0.0, 128.0, 180.0))
		trip.begin(near(WarpPlace(0.5, 128.0, 195.0)), TICKS_PER_BLOCK, null, world.now)
		runToSend()
		say("Warping...")
		world.put(camp)
		standing()
		assertEquals(Step.LANDED, step)
		world.now += 60_000
		assertTrue(trip.stuck(world.now))
		runToSend(2)
		assertEquals(listOf("warp camp", "warp forge"), world.commands)
	}

	@Test
	fun `stuck in a fight that does not end is the alarm`() {
		begin(wayTicks = 100.0)
		world.state = WarpLimits.Situation(hostileNear = true)
		assertTrue(trip.stuck(world.now))
		assertTrue(standing() in 295..305)
		assertEquals(Step.FAILED, step)
		assertTrue("hostile" in trip.failure)
		assertTrue(world.commands.isEmpty())
	}

	@Test
	fun `out of lava a warp goes at once or not at all`() {
		begin(wayTicks = 100.0)
		run(50)
		assertTrue(trip.stuck(world.now, urgent = true))
		tick()
		assertEquals(1, world.commands.size, "no pause to look around first")

		world.now += 60_000
		begin(wayTicks = 100.0)
		world.state = WarpLimits.Situation(hostileNear = true)
		assertTrue(trip.stuck(world.now, urgent = true))
		assertTrue(standing() in 35..45)
		assertEquals(Step.FAILED, step)
		assertEquals(1, world.commands.size)
	}

	@Test
	fun `stuck without a usable warp is the alarm at once`() {
		for (warp in Warps.on(IslandType.DWARVEN_MINES)) fake.memory.lock(warp, world.now)
		begin()
		assertFalse(trip.stuck(world.now))
		world.island = IslandType.MINESHAFT
		begin()
		assertFalse(trip.stuck(world.now))
	}

	private companion object {
		const val TICKS_PER_BLOCK = 1.0 / 1.12
	}
}
