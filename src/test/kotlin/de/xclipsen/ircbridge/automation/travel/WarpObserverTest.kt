package de.xclipsen.ircbridge.automation.travel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What is learned from a warp the player or a bot sent ([WarpObserver]). */
class WarpObserverTest {
	private val limits = WarpLimits()
	private val world = FakeWarpWorld(limits).apply { put(WarpPlace(0.0, 75.0, 110.0)) }
	private val fake = FakeWarpMemory()
	private val observer = WarpObserver(world, fake.memory, limits)
	private val forge = assertNotNull(Warps.byName("forge"))

	private fun tick(times: Int) = repeat(times) {
		world.now += FakeWarpWorld.TICK_MS
		observer.onTick(world.now)
	}

	@Test
	fun `a warp of the player teaches place, time and lobby, and unlocks it`() {
		fake.memory.lock(forge, world.now)
		observer.onCommand("warp forge", world.now)
		assertEquals(world.now, limits.lastWarpMs)
		observer.onMessage("Warping...", world.now)
		tick(20)
		world.put(WarpPlace(0.5, 149.0, -67.5))
		tick(3)
		val learned = assertNotNull(fake.memory.learnedOf(forge))
		assertEquals(listOf(23), learned.ticks.toList())
		assertEquals(LearnedWarp.SAME_LOBBY, learned.lobby)
		assertFalse(fake.memory.isLocked(forge, world.now))
	}

	@Test
	fun `a locked answer counts for the last destination`() {
		observer.onCommand("warp forge", world.now)
		observer.onMessage("You haven't unlocked this fast travel destination!", world.now)
		assertEquals(setOf("forge"), fake.locked.keys)
		// Nothing moved: the next destination can follow soon.
		assertTrue(limits.waitMs(world.now, WarpLimits.Kind.ISLAND) <= 1_500)
	}

	@Test
	fun `another warp command ends the one before, whatever it leads to`() {
		for (command in listOf("hub", "is", "warp frge", "warp")) {
			observer.onCommand("warp forge", world.now)
			observer.onCommand(command, world.now)
			observer.onMessage("You haven't unlocked this fast travel destination!", world.now)
			observer.onMessage("Unknown destination! Check the Fast Travel menu to view options!", world.now)
			assertTrue(fake.locked.isEmpty(), command)
			assertFalse(fake.memory.isOff(forge), command)
		}
		observer.onCommand("warp forge", world.now)
		observer.onCommand("pc hello", world.now)
		observer.onMessage("You haven't unlocked this fast travel destination!", world.now)
		assertEquals(setOf("forge"), fake.locked.keys)
	}

	@Test
	fun `which commands count as a warp`() {
		for (command in listOf("warp forge", "hub", "is", "WARP camp", "travel camp")) assertTrue(WarpObserver.isWarp(command), command)
		for (command in listOf("pc warp me", "party warp", "xclipsen dev path warps")) assertFalse(WarpObserver.isWarp(command), command)
		assertEquals("forge", WarpObserver.destination("warp forge"))
		assertNull(WarpObserver.destination("warp"))
		assertNull(WarpObserver.destination("visit forge"))
	}
}
