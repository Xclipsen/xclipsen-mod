package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.DailiesHoneyTrees.Advice
import de.xclipsen.ircbridge.DailiesHoneyTrees.Bracket
import de.xclipsen.ircbridge.DailiesHoneyTrees.Hologram
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DailiesHoneyTreesTest {
	private val config = BridgeConfig()
	private val treeA = Hologram(10.5, 100.0, 10.5)
	private val countdownA = Hologram(10.5, 99.7, 10.5)
	private val treeB = Hologram(40.5, 100.0, 40.5)
	private val countdownB = Hologram(40.5, 99.7, 40.5)

	@BeforeTest
	fun reset() = DailiesHoneyTrees.reset()

	/** One read of the tree holograms with the player standing at tree A. */
	private fun read(titles: List<Hologram>, countdowns: List<Pair<Hologram, Long>>, now: Long) =
		DailiesHoneyTrees.readTrees(titles, countdowns, now, Hologram(12.0, 100.0, 12.0))

	@Test
	fun `an unconfirmed new lather drops the date of the last trip`() {
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 19m0s", "COMMON with 60", "Uncommon requires +190"), T)
		// Last trip: tree A lathered and confirmed 40 minutes ago; its critter arrived while out of range.
		read(listOf(treeA), emptyList(), T - 40 * MINUTE)
		read(listOf(treeA), emptyList(), T - 40 * MINUTE + SECOND)
		DailiesHoneyTrees.onLathered(T - 40 * MINUTE + 1_500L)
		read(listOf(treeA), listOf(countdownA to ATTRACT - SECOND), T - 40 * MINUTE + 2 * SECOND)
		// Back now with tree B free nearby: A lathered again after one free read, without a confirming message.
		read(listOf(treeA, treeB), emptyList(), T)
		read(listOf(treeA, treeB), listOf(countdownA to ATTRACT - SECOND), T + SECOND)

		assertEquals(Advice.LATHER_NOW, DailiesHoneyTrees.advice(config, ATTRACT, T + SECOND))
	}

	@Test
	fun `a waiting tree whose countdown misses a read is not taken for a lather`() {
		read(listOf(treeA), listOf(countdownA to 6 * MINUTE), T)
		read(listOf(treeA), emptyList(), T + SECOND)
		DailiesHoneyTrees.onLathered(T + 1_500L)
		read(listOf(treeA), listOf(countdownA to 6 * MINUTE - 2 * SECOND), T + 2 * SECOND)

		assertNull(DailiesHoneyTrees.takeLearnedAttractMs())
	}

	@Test
	fun `a tree of the last trip out of range keeps the deadline`() {
		// Tree B's critter of the last trip arrived a quarter of an hour ago; B is out of range since.
		read(listOf(treeB), listOf(countdownB to 5 * MINUTE), T - 20 * MINUTE)
		read(listOf(treeB), emptyList(), T - 14 * MINUTE)
		read(listOf(treeB), emptyList(), T - 14 * MINUTE + SECOND)
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 19m0s", "COMMON with 60", "Uncommon requires +190"), T)
		read(listOf(treeA), emptyList(), T)
		read(listOf(treeA), emptyList(), T + SECOND)
		read(listOf(treeA), listOf(countdownA to ATTRACT - SECOND), T + 2 * SECOND)

		assertEquals(Advice.LATHER_NOW, DailiesHoneyTrees.advice(config, ATTRACT, T + 2 * SECOND))
	}

	@Test
	fun `a lather message never confirms a tree that came into view after it`() {
		// Tree A was lathered before its first read, so the message matches no start.
		DailiesHoneyTrees.onLathered(T)
		read(listOf(treeA), listOf(countdownA to ATTRACT - SECOND), T + SECOND)
		// Right after, a new tree within reach loads its countdown a read after its title.
		val treeC = Hologram(20.5, 100.0, 20.5)
		val countdownC = Hologram(20.5, 99.7, 20.5)
		read(listOf(treeA, treeC), listOf(countdownA to ATTRACT - 2 * SECOND), T + 2 * SECOND)
		read(listOf(treeA, treeC), listOf(countdownA to ATTRACT - 3 * SECOND, countdownC to 9 * MINUTE), T + 3 * SECOND)

		assertNull(DailiesHoneyTrees.takeLearnedAttractMs())
	}

	@Test
	fun `another tree coming into range after a lather teaches nothing`() {
		read(listOf(treeA), emptyList(), T)
		read(listOf(treeA), emptyList(), T + SECOND)
		DailiesHoneyTrees.onLathered(T + 1_500L)
		read(listOf(treeA, treeB), listOf(countdownA to ATTRACT - SECOND), T + 2 * SECOND)
		assertEquals(ATTRACT - SECOND + 1_500L, DailiesHoneyTrees.takeLearnedAttractMs())

		// Tree B, still waiting for its critter, loads its countdown a read after its title.
		read(listOf(treeA, treeB), listOf(countdownA to ATTRACT - 2 * SECOND, countdownB to 7 * MINUTE), T + 3 * SECOND)
		assertNull(DailiesHoneyTrees.takeLearnedAttractMs())
	}

	@Test
	fun `parses abbreviated sidebar points`() {
		assertEquals(907, DailiesHoneyTrees.parsePoints("907"))
		assertEquals(1_234, DailiesHoneyTrees.parsePoints("1,234"))
		assertEquals(3_800, DailiesHoneyTrees.parsePoints("3.8k"))
		assertEquals(10_600, DailiesHoneyTrees.parsePoints("10.6k"))
		assertEquals(1_200_000, DailiesHoneyTrees.parsePoints("1.2m"))
		assertNull(DailiesHoneyTrees.parsePoints("..."))
	}

	@Test
	fun `a bracket shown with abbreviated points still reaches the goal`() {
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 12m25s", "EPIC with 3.8k", "Legendary requires +1.2k"), T)

		val contest = DailiesHoneyTrees.activeContest(T)!!
		assertEquals(Bracket.EPIC, contest.bracket)
		assertEquals(3_800, contest.points)
		assertEquals(1_200, contest.nextNeed)
		assertEquals(Advice.GOAL_REACHED, DailiesHoneyTrees.advice(config, ATTRACT, T))
	}

	@Test
	fun `a read without the bracket line keeps the bracket of the same contest`() {
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 12m25s", "UNCOMMON with 907", "Rare requires +93"), T)
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 12m24s"), T + SECOND)

		assertEquals(Bracket.UNCOMMON, DailiesHoneyTrees.activeContest(T + SECOND)!!.bracket)
		assertEquals(Advice.GOAL_REACHED, DailiesHoneyTrees.advice(config, ATTRACT, T + SECOND))
	}

	@Test
	fun `the bracket stays when a read without it moves the contest end`() {
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 12m25s", "EPIC with 3.8k", "Legendary requires +1.2k"), T)
		// A lagging read: the computed end moves by 2s and the bracket line is missing.
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 12m26s"), T + SECOND)

		val contest = DailiesHoneyTrees.activeContest(T + SECOND)!!
		assertEquals(Bracket.EPIC, contest.bracket)
		assertEquals(T + SECOND + 12 * MINUTE + 26 * SECOND, contest.endsAt)
	}

	@Test
	fun `a new tree whose countdown loads a read late never counts as free`() {
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 19m0s", "COMMON with 60", "Uncommon requires +190"), T)
		read(listOf(treeA), listOf(countdownA to ATTRACT - SECOND), T)

		// Tree B's title arrives before its countdown.
		read(listOf(treeA, treeB), listOf(countdownA to ATTRACT - 2 * SECOND), T + SECOND)
		assertEquals(1, DailiesHoneyTrees.treeReadyTimes().size)
		assertEquals(Advice.WAITING, DailiesHoneyTrees.advice(config, ATTRACT, T + SECOND))

		read(listOf(treeA, treeB), listOf(countdownA to ATTRACT - 3 * SECOND, countdownB to 9 * MINUTE), T + 2 * SECOND)
		assertEquals(2, DailiesHoneyTrees.treeReadyTimes().size)
		assertNull(DailiesHoneyTrees.takeLearnedAttractMs())
	}

	@Test
	fun `a tree first seen with a running countdown does not teach the attract time`() {
		read(listOf(treeA), listOf(countdownA to 5 * MINUTE), T)

		assertNull(DailiesHoneyTrees.takeLearnedAttractMs())
		assertEquals(T + 5 * MINUTE, DailiesHoneyTrees.treeReadyTimes().values.single())
	}

	@Test
	fun `a countdown that replaces a free tree after the lather message is the attract time`() {
		read(listOf(treeA), emptyList(), T)
		read(listOf(treeA), emptyList(), T + SECOND)
		DailiesHoneyTrees.onLathered(T + 1_500L)
		read(listOf(treeA), listOf(countdownA to ATTRACT - SECOND), T + 2 * SECOND)

		assertEquals(ATTRACT - SECOND + 1_500L, DailiesHoneyTrees.takeLearnedAttractMs())
	}

	@Test
	fun `a lather message right after the countdown still counts`() {
		read(listOf(treeA), emptyList(), T)
		read(listOf(treeA), listOf(countdownA to ATTRACT - SECOND), T + SECOND)
		assertNull(DailiesHoneyTrees.takeLearnedAttractMs())

		// The tree came into range a moment before the lather, and the chat line arrives after the hologram.
		DailiesHoneyTrees.onLathered(T + 1_200L)
		assertEquals(ATTRACT - SECOND + 1_500L, DailiesHoneyTrees.takeLearnedAttractMs())
	}

	@Test
	fun `a countdown that loads late without a lather message teaches nothing`() {
		read(listOf(treeA), emptyList(), T)
		read(listOf(treeA), emptyList(), T + SECOND)
		read(listOf(treeA), listOf(countdownA to 9 * MINUTE), T + 2 * SECOND)

		assertNull(DailiesHoneyTrees.takeLearnedAttractMs())
		assertEquals(T + 2 * SECOND + 9 * MINUTE, DailiesHoneyTrees.treeReadyTimes().values.single())
	}

	@Test
	fun `a countdown missing for one read keeps the tree waiting`() {
		read(listOf(treeA), listOf(countdownA to 10 * MINUTE), T)
		read(listOf(treeA), emptyList(), T + SECOND)
		assertTrue(DailiesHoneyTrees.treeReadyTimes().values.single() > T + SECOND)

		// Back a read later: still the old countdown, not a fresh lather.
		read(listOf(treeA), listOf(countdownA to 10 * MINUTE - 2 * SECOND), T + 2 * SECOND)
		assertNull(DailiesHoneyTrees.takeLearnedAttractMs())

		// Missing twice in a row: the critter is here.
		read(listOf(treeA), emptyList(), T + 3 * SECOND)
		read(listOf(treeA), emptyList(), T + 4 * SECOND)
		assertTrue(DailiesHoneyTrees.treeReadyTimes().values.single() <= T + 4 * SECOND)
	}

	@Test
	fun `lathering the first tree of a trip keeps the advice for the others`() {
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 19m0s", "COMMON with 60", "Uncommon requires +190"), T)
		read(listOf(treeA, treeB), emptyList(), T)
		read(listOf(treeA, treeB), emptyList(), T + SECOND)
		assertEquals(Advice.LATHER_NOW, DailiesHoneyTrees.advice(config, ATTRACT, T + SECOND))

		read(listOf(treeA, treeB), listOf(countdownA to ATTRACT - SECOND), T + 2 * SECOND)
		assertEquals(Advice.LATHER_NOW, DailiesHoneyTrees.advice(config, ATTRACT, T + 2 * SECOND))
	}

	@Test
	fun `a free tree out of range does not keep the lather advice after the trip`() {
		// Tree B was passed free ten minutes ago and is out of range now.
		read(listOf(treeB), emptyList(), T - 10 * MINUTE)
		read(listOf(treeB), emptyList(), T - 10 * MINUTE + SECOND)
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 19m0s", "COMMON with 60", "Uncommon requires +190"), T)
		read(listOf(treeA), emptyList(), T)
		read(listOf(treeA), emptyList(), T + SECOND)
		read(listOf(treeA), listOf(countdownA to ATTRACT - SECOND), T + 2 * SECOND)

		assertEquals(Advice.WAITING, DailiesHoneyTrees.advice(config, ATTRACT, T + 2 * SECOND))
	}

	@Test
	fun `a slower pot arriving after a fresh lather does not hold the others back`() {
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 19m0s", "COMMON with 60", "Uncommon requires +190"), T)
		read(listOf(treeA, treeB), listOf(countdownB to 45 * MINUTE), T)
		read(listOf(treeA, treeB), listOf(countdownB to 45 * MINUTE - SECOND), T + SECOND)

		assertEquals(Advice.LATHER_NOW, DailiesHoneyTrees.advice(config, ATTRACT, T + SECOND))
	}

	@Test
	fun `a tree still waiting for an older critter holds the others back`() {
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 19m0s", "COMMON with 60", "Uncommon requires +190"), T)
		read(listOf(treeA, treeB), listOf(countdownB to 6 * MINUTE), T)
		read(listOf(treeA, treeB), listOf(countdownB to 6 * MINUTE - SECOND), T + SECOND)

		assertEquals(Advice.WAITING, DailiesHoneyTrees.advice(config, ATTRACT, T + SECOND))
	}

	@Test
	fun `a lagging read at the end of a contest does not shorten the contest length`() {
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 3s"), T - 3 * SECOND)
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 2s"), T - 2 * SECOND)
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 1s"), T + SECOND)
		DailiesHoneyTrees.readContestLines(emptyList(), T + 4 * SECOND)

		// Default pause of half a minute after the lagging end at T + 2s.
		assertEquals(T + 32 * SECOND, DailiesHoneyTrees.nextContestStart(T + 5 * SECOND))
	}

	@Test
	fun `a contest start watched through the pause still sets the contest length`() {
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 1s"), T - SECOND)
		for (second in 1L..59L) DailiesHoneyTrees.readContestLines(emptyList(), T + second * SECOND)
		DailiesHoneyTrees.readContestLines(listOf("Miria's Contest 19m0s"), T + MINUTE)

		// That contest ends at T + 20m; the next one starts after the same one-minute pause.
		assertEquals(T + 21 * MINUTE, DailiesHoneyTrees.nextContestStart(T + 20 * MINUTE + SECOND))
	}

	private companion object {
		const val T = 1_800_000_000_000L
		const val SECOND = 1_000L
		const val MINUTE = 60_000L
		const val ATTRACT = 15 * MINUTE
	}
}
