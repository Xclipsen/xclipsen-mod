package de.xclipsen.ircbridge.loot

import de.xclipsen.ircbridge.loot.BalanceWatcher.Outcome
import de.xclipsen.ircbridge.loot.BalanceWatcher.Reading
import kotlin.test.Test
import kotlin.test.assertEquals

class BalanceWatcherTest {
	private val purse = BalanceWatcher(BalanceWatcher.MAX_COINS_GAIN)

	@Test
	fun `the first reading is the baseline and gains count`() {
		assertEquals(Outcome.BASELINE, purse.read(1_000.0, 0L, false, 0L).outcome)
		assertEquals(Reading(Outcome.GAIN, 250.5), purse.read(1_250.5, 500L, false, 0L))
		assertEquals(Outcome.NONE, purse.read(1_250.5, 1_000L, false, 0L).outcome)
	}

	@Test
	fun `spending, screens and jumps never count`() {
		purse.read(10_000.0, 0L, false, 0L)
		assertEquals(Outcome.SPENT, purse.read(5_000.0, 500L, false, 0L).outcome)
		// Selling to an NPC: the shop is open, and for a moment after it closed.
		assertEquals(Outcome.SCREEN, purse.read(6_000.0, 1_000L, true, 1_000L).outcome)
		assertEquals(Outcome.SCREEN, purse.read(7_000.0, 3_500L, false, 1_000L).outcome)
		assertEquals(Outcome.GAIN, purse.read(7_100.0, 4_000L, false, 1_000L).outcome)
		// A 15M dice roll.
		assertEquals(Outcome.JUMP, purse.read(15_007_100.0, 4_500L, false, 1_000L).outcome)
		// The baseline followed every reading.
		assertEquals(Reading(Outcome.GAIN, 10.0), purse.read(15_007_110.0, 5_000L, false, 1_000L))
	}

	@Test
	fun `a long missing line starts a new baseline`() {
		purse.read(1_000.0, 0L, false, 0L)
		assertEquals(Outcome.NONE, purse.read(null, 1_000L, false, 0L).outcome)
		assertEquals(Outcome.GAIN, purse.read(1_100.0, 2_000L, false, 0L).outcome)
		purse.read(null, 8_000L, false, 0L)
		assertEquals(Outcome.BASELINE, purse.read(90_000.0, 8_500L, false, 0L).outcome)
	}

	@Test
	fun `Motes of mobs count, a quest reward does not`() {
		val motes = BalanceWatcher(BalanceWatcher.MAX_MOTES_GAIN)
		motes.read(137_242.0, 0L, false, 0L)
		assertEquals(Reading(Outcome.GAIN, 6_000.0), motes.read(143_242.0, 500L, false, 0L))
		assertEquals(Outcome.JUMP, motes.read(203_242.0, 1_000L, false, 0L).outcome)
		// Paying for a vampire quest.
		assertEquals(Outcome.SPENT, motes.read(193_242.0, 1_500L, false, 0L).outcome)
	}
}
