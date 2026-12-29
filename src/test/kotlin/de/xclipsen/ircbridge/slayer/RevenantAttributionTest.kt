package de.xclipsen.ircbridge.slayer

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RevenantAttributionTest {
	private val me = "Xclipsen"
	private val bossUuid = UUID.randomUUID()

	private fun boss(id: Int, owner: String?, uuid: UUID = UUID.randomUUID(), x: Double = 5.0, name: String = "Revenant Horror IV") =
		RevenantAttribution.Mob(id, uuid, x, 70.0, 0.0, name, owner)

	/** Another player is near it. */
	private fun mini(id: Int, x: Double, othersNear: Boolean = true) =
		RevenantAttribution.Mob(id, UUID.randomUUID(), x, 70.0, 0.0, "Revenant Sycophant", othersNear = othersNear)

	@Test
	fun `the boss with the player's owner tag is ours, every other boss is foreign`() {
		val attribution = RevenantAttribution()
		val result = attribution.update(listOf(boss(1, me), boss(2, "Other"), boss(3, null)), me, 0.0, 70.0, 0.0, questActive = true, tick = 10, nowMs = 1_000)
		assertEquals(1, result.ownBoss?.id)
		assertEquals(setOf(2, 3), result.foreign)
	}

	@Test
	fun `a boss once seen as ours stays ours while its owner stand is out of view, not beyond the memory`() {
		val attribution = RevenantAttribution(OwnBossMemory(memoryTicks = 100))
		attribution.update(listOf(boss(1, me, bossUuid)), me, 0.0, 70.0, 0.0, true, tick = 10, nowMs = 1_000)
		val later = attribution.update(listOf(boss(1, null, bossUuid)), me, 0.0, 70.0, 0.0, true, tick = 90, nowMs = 5_000)
		assertEquals(1, later.ownBoss?.id)
		val stale = attribution.update(listOf(boss(1, null, bossUuid)), me, 0.0, 70.0, 0.0, true, tick = 300, nowMs = 15_000)
		assertNull(stale.ownBoss)
		assertEquals(setOf(1), stale.foreign)
	}

	@Test
	fun `the T5 boss has a name of its own, and one without its tier counts too`() {
		for (name in listOf("Atoned Horror", "Revenant Horror")) {
			assertEquals(1, RevenantAttribution().update(listOf(boss(1, me, name = name)), me, 0.0, 70.0, 0.0, true, 1, 1).ownBoss?.id, name)
		}
	}

	@Test
	fun `a mini is ours with our quest, the chat line and a spawn next to us`() {
		val attribution = RevenantAttribution()
		attribution.onMinibossChat(1_000)
		val result = attribution.update(listOf(mini(7, 4.0), mini(8, 30.0)), me, 0.0, 70.0, 0.0, questActive = true, tick = 1, nowMs = 1_500)
		assertEquals(listOf(7), result.ownMinis.map { it.id })
		assertEquals(setOf(8), result.foreign)
		// The decision sticks: walking away later changes nothing.
		val later = attribution.update(listOf(mini(7, 40.0)), me, 0.0, 70.0, 0.0, questActive = true, tick = 5, nowMs = 9_000)
		assertEquals(listOf(7), later.ownMinis.map { it.id })
	}

	@Test
	fun `a mini seen before its chat line waits, without the line it becomes foreign`() {
		val attribution = RevenantAttribution()
		val first = attribution.update(listOf(mini(7, 3.0)), me, 0.0, 70.0, 0.0, true, 1, 1_000)
		assertTrue(first.ownMinis.isEmpty())
		assertTrue(7 in first.foreign)
		attribution.onMinibossChat(1_400)
		assertEquals(listOf(7), attribution.update(listOf(mini(7, 3.0)), me, 0.0, 70.0, 0.0, true, 2, 1_500).ownMinis.map { it.id })

		val other = RevenantAttribution()
		other.update(listOf(mini(9, 3.0)), me, 0.0, 70.0, 0.0, true, 1, 1_000)
		val late = other.update(listOf(mini(9, 3.0)), me, 0.0, 70.0, 0.0, true, 2, 1_000 + RevenantAttribution.MINI_CHAT_WINDOW_MS + 1)
		assertTrue(late.ownMinis.isEmpty())
		other.onMinibossChat(5_000)
		assertFalse(other.update(listOf(mini(9, 3.0)), me, 0.0, 70.0, 0.0, true, 3, 5_100).ownMinis.isNotEmpty())
	}

	@Test
	fun `a mini that is not ours is free while nobody else is near it`() {
		val attribution = RevenantAttribution()
		val alone = attribution.update(listOf(mini(7, 3.0, othersNear = false)), me, 0.0, 70.0, 0.0, false, 1, 1_000)
		assertTrue(alone.ownMinis.isEmpty() && alone.foreign.isEmpty())
		assertEquals(setOf(7), attribution.update(listOf(mini(7, 3.0)), me, 0.0, 70.0, 0.0, false, 6, 1_250).foreign)
	}

	@Test
	fun `one chat line claims one mini, the nearest of those spawned with it`() {
		val attribution = RevenantAttribution()
		attribution.onMinibossChat(1_000)
		// Another player's mini spawned 12 blocks away in the same second: it waits, then becomes foreign.
		val result = attribution.update(listOf(mini(9, 12.0), mini(7, 2.0)), me, 0.0, 70.0, 0.0, true, 1, 1_100)
		assertEquals(listOf(7), result.ownMinis.map { it.id })
		assertEquals(setOf(9), result.foreign)
		val late = attribution.update(listOf(mini(9, 12.0), mini(7, 2.0)), me, 0.0, 70.0, 0.0, true, 2, 1_100 + RevenantAttribution.MINI_CHAT_WINDOW_MS + 1)
		assertEquals(listOf(7), late.ownMinis.map { it.id })
		assertEquals(setOf(9), late.foreign)
		// Two lines: two minis of ours.
		val twice = RevenantAttribution()
		twice.onMinibossChat(1_000)
		twice.onMinibossChat(1_050)
		assertEquals(listOf(7, 9), twice.update(listOf(mini(9, 12.0), mini(7, 2.0)), me, 0.0, 70.0, 0.0, true, 1, 1_100).ownMinis.map { it.id })
	}

	@Test
	fun `without our quest a mini is never ours`() {
		val attribution = RevenantAttribution()
		attribution.onMinibossChat(1_000)
		val result = attribution.update(listOf(mini(7, 2.0)), me, 0.0, 70.0, 0.0, questActive = false, tick = 1, nowMs = 1_100)
		assertTrue(result.ownMinis.isEmpty())
		assertEquals(setOf(7), result.foreign)
	}

	@Test
	fun `own boss memory expires and is per uuid`() {
		val memory = OwnBossMemory(memoryTicks = 50)
		val uuid = UUID.randomUUID()
		memory.remember(uuid, 1.0, 2.0, 3.0, tick = 100)
		assertTrue(memory.isOwn(uuid, 150))
		assertFalse(memory.isOwn(UUID.randomUUID(), 150))
		memory.expire(140)
		assertTrue(memory.isFresh(140))
		memory.expire(151)
		assertNull(memory.uuid)
		assertFalse(memory.isOwn(uuid, 151))
	}
}
