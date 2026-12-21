package de.xclipsen.ircbridge.divan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [DivanTools]: the Scavenged tools, the Keepers, the backpack range and the end-mode steps. */
class DivanToolsTest {
	private val all = intArrayOf(1, 1, 1, 1)

	@Test
	fun `keepers are told apart by their name stands`() {
		assertEquals(ScavengedTool.LAPIS_SWORD, ScavengedTool.ofKeeperName("§eKeeper of Lapis"))
		assertEquals(ScavengedTool.DIAMOND_AXE, ScavengedTool.ofKeeperName("Keeper of diamond"))
		assertEquals(ScavengedTool.GOLD_HAMMER, ScavengedTool.ofKeeperName("§6§lKeeper of §6Gold"))
		assertNull(ScavengedTool.ofKeeperName("Keeper of Iron"))
		assertNull(ScavengedTool.ofKeeperName("Professor Robot"))
	}

	@Test
	fun `the Metal Detector is found by id or name`() {
		assertTrue(DivanTools.isMetalDetector("DWARVEN_METAL_DETECTOR", ""))
		assertTrue(DivanTools.isMetalDetector("", "§5Metal Detector"))
		assertFalse(DivanTools.isMetalDetector("ASPECT_OF_THE_VOID", "Aspect of the Void"))
	}

	@Test
	fun `all tools need each of the four, duplicates count for the backpack`() {
		val counts = DivanTools.counts(
			listOf("DWARVEN_LAPIS_SWORD", "DWARVEN_EMERALD_HAMMER", "DWARVEN_GOLD_HAMMER", "DWARVEN_GOLD_HAMMER", "DWARVEN_METAL_DETECTOR"),
		)
		assertEquals(listOf(1, 1, 2, 0), counts.toList())
		assertFalse(DivanTools.hasAll(counts))
		assertEquals(4, DivanTools.total(counts))
		counts[ScavengedTool.DIAMOND_AXE.ordinal]++
		assertTrue(DivanTools.hasAll(counts))
		assertEquals(ScavengedTool.entries, DivanTools.toolsToHandIn(counts))
	}

	@Test
	fun `the backpack range is ordered and clamped, and steps to the next`() {
		assertEquals(3..18, DivanTools.backpackRange(18, 3))
		assertEquals(1..18, DivanTools.backpackRange(0, 25))
		assertEquals(4, DivanTools.nextBackpack(3, 3..5))
		assertNull(DivanTools.nextBackpack(5, 3..5))
		assertNull(DivanTools.nextBackpack(18, 1..18))
	}

	@Test
	fun `the end mode decides what follows a find`() {
		assertEquals(DivanTools.Step.Collect, DivanTools.afterFind(DivanEndMode.KEEPER, intArrayOf(1, 1, 1, 0), 1..18))
		assertEquals(DivanTools.Step.HandIn(ScavengedTool.entries), DivanTools.afterFind(DivanEndMode.KEEPER, all, 1..18))
		assertEquals(DivanTools.Step.Stash(4), DivanTools.afterFind(DivanEndMode.BACKPACK, all, 4..6))
		assertEquals(DivanTools.Step.Stop(DivanTools.ALL_TOOLS, alarm = false), DivanTools.afterFind(DivanEndMode.STOP, all, 1..18))
	}

	@Test
	fun `a full backpack moves on, the last one stops with the alarm`() {
		assertEquals(DivanTools.Step.Collect, DivanTools.afterStash(DivanTools.StashResult.STORED, 4, 4..6))
		assertEquals(DivanTools.Step.Stash(5), DivanTools.afterStash(DivanTools.StashResult.FULL, 4, 4..6))
		assertEquals(DivanTools.Step.Stash(6), DivanTools.afterStash(DivanTools.StashResult.UNAVAILABLE, 5, 4..6))
		val last = assertIs<DivanTools.Step.Stop>(DivanTools.afterStash(DivanTools.StashResult.FULL, 6, 4..6))
		assertTrue(last.alarm)
	}

	@Test
	fun `the keeper round ends the run, missed tools with the alarm`() {
		assertFalse(assertIs<DivanTools.Step.Stop>(DivanTools.afterHandIn(emptyList())).alarm)
		val missed = assertIs<DivanTools.Step.Stop>(DivanTools.afterHandIn(listOf(ScavengedTool.EMERALD_HAMMER)))
		assertTrue(missed.alarm)
		assertTrue(missed.reason.contains("Emerald"))
	}

	@Test
	fun `end modes read back from the config, unknown ones as Keepers`() {
		assertEquals(DivanEndMode.BACKPACK, DivanEndMode.from("backpack"))
		assertEquals(DivanEndMode.STOP, DivanEndMode.from("stop"))
		assertEquals(DivanEndMode.KEEPER, DivanEndMode.from("chest"))
		assertEquals(DivanEndMode.KEEPER, DivanEndMode.from(null))
	}
}
