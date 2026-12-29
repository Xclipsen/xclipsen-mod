package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SoulLedgerTest {
	private val souls = (0 until 5).map { FairySoul("the_park_${it * 20}_70_0", IslandType.THE_PARK, BlockPos(it * 20, 70, 0), BlockPos(it * 20, 70, 1), emptySet(), null) }
	private val profile = FairySoulProfile()

	private fun find(index: Int, by: SoulEvidence, at: Long = 0) = SoulLedger.found(profile, souls[index], by, at)

	private fun count(found: Int, at: Long, total: Int = souls.size) = SoulLedger.count(profile, souls, found, total, at)

	/** The numbers of the found, missing and unsure souls. */
	private fun check(found: List<Int>, missing: List<Int>, unsure: List<Int>, left: Int?, outdated: Boolean = false) {
		val status = SoulLedger.status(profile, souls)
		assertEquals(found, status.found.map(souls::indexOf), "found")
		assertEquals(missing, status.missing.map(souls::indexOf), "missing")
		assertEquals(unsure, status.unsure.map(souls::indexOf), "unsure")
		assertEquals(left, status.left, "left")
		assertEquals(outdated, status.outdated, "outdated")
	}

	@Test
	fun `without a count nothing is surely missing`() {
		check(listOf(), listOf(), listOf(0, 1, 2, 3, 4), left = null)
		find(2, SoulEvidence.CLICK)
		check(listOf(2), listOf(), listOf(0, 1, 3, 4), left = null)
	}

	@Test
	fun `all found marks the rest`() {
		find(1, SoulEvidence.IMPORT, 3)
		assertTrue(count(5, 100))
		check(listOf(0, 1, 2, 3, 4), listOf(), listOf(), left = 0)
		assertEquals(SoulEvidence.IMPORT, profile.found.getValue(souls[1].id).by)
		assertEquals(SoulEvidence.ISLAND_FULL, profile.found.getValue(souls[0].id).by)
		assertEquals(100, profile.found.getValue(souls[0].id).foundSince)
		assertFalse(count(5, 200), "nothing new")
	}

	@Test
	fun `none found means every one is missing whatever was imported`() {
		find(1, SoulEvidence.IMPORT)
		assertTrue(count(0, 100))
		check(listOf(), listOf(0, 1, 2, 3, 4), listOf(), left = 5)
		assertEquals(1, profile.found.size, "nothing is deleted")
	}

	@Test
	fun `as many known as found means the rest is missing`() {
		find(0, SoulEvidence.IMPORT)
		find(3, SoulEvidence.ALREADY_FOUND)
		count(2, 100)
		check(listOf(0, 3), listOf(1, 2, 4), listOf(), left = 3)
	}

	@Test
	fun `fewer known than found leaves the rest unsure until the last one is known`() {
		find(0, SoulEvidence.IMPORT)
		count(3, 100)
		check(listOf(0), listOf(), listOf(1, 2, 3, 4), left = 2)
		find(1, SoulEvidence.ALREADY_FOUND, 200)
		check(listOf(0, 1), listOf(), listOf(2, 3, 4), left = 2)
		find(2, SoulEvidence.ALREADY_FOUND, 300)
		check(listOf(0, 1, 2), listOf(3, 4), listOf(), left = 2)
	}

	@Test
	fun `more known than found doubts the weakest evidence`() {
		find(0, SoulEvidence.IMPORT)
		find(1, SoulEvidence.IMPORT)
		find(2, SoulEvidence.ALREADY_FOUND)
		count(2, 100)
		check(listOf(2), listOf(), listOf(3, 4, 0, 1), left = 3)
		// Clicking the doubtful ones clears it up.
		find(0, SoulEvidence.ALREADY_FOUND, 200)
		check(listOf(0, 2), listOf(), listOf(3, 4, 1), left = 3)
		assertEquals(3, profile.found.size, "nothing is deleted")
	}

	@Test
	fun `finds count on from the last reading`() {
		find(0, SoulEvidence.ALREADY_FOUND)
		count(1, 100)
		find(1, SoulEvidence.CLICK, 200)
		check(listOf(0, 1), listOf(2, 3, 4), listOf(), left = 3)
		find(2, SoulEvidence.CLICK, 300)
		find(3, SoulEvidence.CLICK, 400)
		find(4, SoulEvidence.CLICK, 500)
		check(listOf(0, 1, 2, 3, 4), listOf(), listOf(), left = 0)
	}

	@Test
	fun `an imported soul the game says was missing was missing`() {
		find(0, SoulEvidence.IMPORT, 10)
		count(0, 100)
		assertTrue(find(0, SoulEvidence.CLICK, 200))
		assertEquals(200, profile.found.getValue(souls[0].id).foundSince)
		check(listOf(0), listOf(1, 2, 3, 4), listOf(), left = 4)
	}

	@Test
	fun `weaker evidence changes nothing and stronger keeps the time`() {
		assertTrue(find(0, SoulEvidence.IMPORT, 10))
		assertFalse(find(0, SoulEvidence.IMPORT, 20))
		assertTrue(find(0, SoulEvidence.ALREADY_FOUND, 30))
		assertFalse(find(0, SoulEvidence.ISLAND_FULL, 40))
		assertEquals(10, profile.found.getValue(souls[0].id).foundSince)
		assertEquals(SoulEvidence.ALREADY_FOUND, profile.found.getValue(souls[0].id).by)
	}

	@Test
	fun `a menu behind the chat is not believed for ten seconds`() {
		count(0, 100)
		find(0, SoulEvidence.CLICK, 1_000)
		assertFalse(count(0, 2_000), "the menu has not heard of the find")
		check(listOf(0), listOf(1, 2, 3, 4), listOf(), left = 4)
		assertFalse(count(1, 3_000), "it has caught up, which is no news")
		check(listOf(0), listOf(1, 2, 3, 4), listOf(), left = 4)
		// After that the menu is right: the find was not one, or another profile's.
		assertTrue(count(0, 1_000 + SoulLedger.LAG_MS))
		check(listOf(), listOf(0, 1, 2, 3, 4), listOf(), left = 5)
	}

	@Test
	fun `the first count right after a find has to wait`() {
		find(0, SoulEvidence.CLICK, 1_000)
		assertFalse(count(3, 2_000), "with or without the find?")
		assertNull(profile.counts[IslandType.THE_PARK.name])
		assertTrue(count(3, 1_000 + SoulLedger.LAG_MS))
	}

	@Test
	fun `a menu that was open during a find says what was so before it`() {
		count(1, 100)
		find(0, SoulEvidence.CLICK, 50_000)
		assertFalse(count(1, 40_000), "the same count, from before the find")
		assertEquals(3, SoulLedger.status(profile, souls).left)
		assertFalse(count(4, 50), "older than the last reading")
	}

	private val park = listOf(IslandType.THE_PARK)

	@Test
	fun `an answer without a click only asks for a new count`() {
		find(0, SoulEvidence.ALREADY_FOUND)
		count(1, 100)
		check(listOf(0), listOf(1, 2, 3, 4), listOf(), left = 4)
		SoulLedger.stray(profile, park, 200)
		check(listOf(0), listOf(), listOf(1, 2, 3, 4), left = null)
		assertEquals(1, profile.found.size)
		// The same count again is news then.
		assertTrue(count(1, 200 + SoulLedger.LAG_MS))
		check(listOf(0), listOf(1, 2, 3, 4), listOf(), left = 4)
		assertTrue(profile.strays.isEmpty())
	}

	@Test
	fun `a count behind an answer without a click does not settle anything`() {
		find(0, SoulEvidence.ALREADY_FOUND)
		count(1, 100)
		SoulLedger.stray(profile, park, 1_000)
		assertFalse(count(1, 4_000), "the tab list has not heard of the find")
		check(listOf(0), listOf(), listOf(1, 2, 3, 4), left = null)
		assertTrue(count(2, 7_000), "now it has")
		check(listOf(0), listOf(), listOf(1, 2, 3, 4), left = 3)
	}

	@Test
	fun `the first count after an answer without a click has to wait`() {
		find(0, SoulEvidence.ALREADY_FOUND)
		SoulLedger.stray(profile, park, 1_000)
		assertFalse(count(1, 4_000), "with or without the find?")
		check(listOf(0), listOf(), listOf(1, 2, 3, 4), left = null)
		assertTrue(count(2, 1_000 + SoulLedger.LAG_MS))
		check(listOf(0), listOf(), listOf(1, 2, 3, 4), left = 3)
	}

	@Test
	fun `a backup's counts have to be read again`() {
		find(0, SoulEvidence.ALREADY_FOUND)
		count(1, 100)
		SoulLedger.restored(profile)
		check(listOf(0), listOf(), listOf(1, 2, 3, 4), left = null)
		assertTrue(count(1, 50_000))
		check(listOf(0), listOf(1, 2, 3, 4), listOf(), left = 4)
	}

	@Test
	fun `a full count from before the list grew does not cover the new soul`() {
		// An update of the mod added the fifth.
		for (index in 0..3) find(index, SoulEvidence.ALREADY_FOUND)
		assertTrue(count(4, 100, total = 4))
		assertEquals(4, profile.found.size, "the new one is not marked")
		check(listOf(0, 1, 2, 3), listOf(), listOf(4), left = null, outdated = true)
		assertTrue(count(4, 200))
		check(listOf(0, 1, 2, 3), listOf(4), listOf(), left = 1)
	}

	@Test
	fun `a full count of a menu that knows more souls covers the whole list`() {
		assertTrue(count(6, 100, total = 6))
		check(listOf(0, 1, 2, 3, 4), listOf(), listOf(), left = 0, outdated = true)
		assertEquals(5, profile.found.size)
	}

	@Test
	fun `a count that takes a find back is news`() {
		count(1, 100)
		find(0, SoulEvidence.CLICK, 200)
		assertEquals(3, SoulLedger.status(profile, souls).left)
		assertTrue(count(1, 200 + SoulLedger.LAG_MS), "the number is the old one, but the disk still adds the find to it")
		assertEquals(4, SoulLedger.status(profile, souls).left)
		assertFalse(count(1, 300 + SoulLedger.LAG_MS))
	}

	@Test
	fun `a menu with another size says that the list is old`() {
		find(0, SoulEvidence.ALREADY_FOUND)
		count(1, 100, total = 6)
		check(listOf(0), listOf(1, 2, 3, 4), listOf(), left = 5, outdated = true)
	}

	@Test
	fun `the label goes by the game's number of souls when it counts more`() {
		assertEquals("0+/5", SoulLedger.status(profile, souls).label)
		count(5, 100, total = 7)
		assertEquals("5/7", SoulLedger.status(profile, souls).label)
		// A count from before the list grew says nothing about how many there are.
		count(4, 200, total = 4)
		assertEquals("0+/5", SoulLedger.status(profile, souls).label)
		count(3, 300)
		assertEquals("3/5", SoulLedger.status(profile, souls).label)
	}

	@Test
	fun `nonsense counts are ignored`() {
		assertFalse(count(6, 100))
		assertFalse(count(-1, 100))
		assertFalse(count(0, 100, total = 0))
		assertFalse(SoulLedger.count(profile, emptyList(), 1, 2, 100))
		assertTrue(profile.counts.isEmpty())
	}

	/** An entity standing on [x], [y], [z] with an armor stand's size. */
	private fun stand(x: Double, y: Double, z: Double) = AABB(x - 0.25, y, z - 0.25, x + 0.25, y + 1.975, z + 0.25)

	@Test
	fun `a click belongs to the soul it hit`() {
		val hub = FairySouls.on(IslandType.HUB)
		val soul = hub.first { it.id == "hub_-262_102_67" }
		// The head sits above the armor stand's feet.
		assertEquals(soul, SoulLedger.match(stand(-261.5, 100.6, 67.5), hub))
		assertEquals(soul, SoulLedger.match(stand(-261.5, 102.0, 67.5), hub))
		assertNull(SoulLedger.match(stand(-261.5, 102.0, 72.5), hub))
		assertFalse(SoulLedger.isNear(stand(-261.5, 102.0, 72.5), hub))
	}

	@Test
	fun `every soul is told from its neighbours`() {
		for (island in FairySouls.islands) for (soul in FairySouls.on(island)) {
			val box = stand(soul.at.x + 0.5, soul.at.y - 1.4, soul.at.z + 0.5)
			assertEquals(soul, SoulLedger.match(box, FairySouls.on(island)), soul.id)
		}
	}

	@Test
	fun `between two souls it stays open which one it was`() {
		val hub = FairySouls.on(IslandType.HUB)
		val pair = listOf("hub_38_67_-36", "hub_36_66_-35").map { id -> hub.first { it.id == id } }
		val middle = stand(37.5, 66.5, -34.9)
		assertNull(SoulLedger.match(middle, hub))
		assertTrue(SoulLedger.isNear(middle, hub))
		for (soul in pair) assertEquals(soul, SoulLedger.match(stand(soul.at.x + 0.5, soul.at.y - 0.5, soul.at.z + 0.5), hub))
	}

	@Test
	fun `only the game's own lines are answers`() {
		assertEquals(SoulEvidence.CLICK, SoulEvidence.ofChat("§d§lSOUL! §fYou found a §dFairy Soul§f!"))
		assertEquals(SoulEvidence.ALREADY_FOUND, SoulEvidence.ofChat("§dYou have already found that Fairy Soul!"))
		assertNull(SoulEvidence.ofChat("[MVP+] Someone: SOUL! You found a Fairy Soul!"))
		assertNull(SoulEvidence.ofChat("You found a Fairy Soul!"))
		assertNull(SoulEvidence.ofChat("Hello"))
	}

	@Test
	fun `the status says how many are known and how old the count is`() {
		assertEquals("menu not read; known 0, missing 0, unsure 5", FairySoulTracker.islandStatus(profile, souls, 0))
		find(0, SoulEvidence.ALREADY_FOUND)
		count(1, 1_000)
		assertEquals("menu 1/5 5m ago; known 1, missing 4, unsure 0", FairySoulTracker.islandStatus(profile, souls, 301_000))
		SoulLedger.stray(profile, park, 2_000)
		assertEquals("menu 1/5 5s ago (read again); known 1, missing 0, unsure 4", FairySoulTracker.islandStatus(profile, souls, 6_000))
	}
}
