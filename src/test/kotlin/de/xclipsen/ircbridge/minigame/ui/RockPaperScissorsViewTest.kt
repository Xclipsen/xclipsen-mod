package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchResult
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.rps.RockPaperScissorsLayout
import de.xclipsen.ircbridge.minigame.games.rps.RockPaperScissorsMotion
import de.xclipsen.ircbridge.minigame.games.rps.RockPaperScissorsMotion.Phase
import de.xclipsen.ircbridge.minigame.games.rps.RockPaperScissorsView
import de.xclipsen.ircbridge.minigame.games.rps.RockPaperScissorsView.Outcome
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsAction
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsRules
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsState
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice.PAPER
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice.ROCK
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice.SCISSORS
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Rock Paper Scissors board reads the views the rules produce; its reveal timeline and layout hold (UI test, not core harness). */
class RockPaperScissorsViewTest {
	private fun play(vararg rounds: Pair<RpsChoice, RpsChoice>, winsNeeded: Int = 3): RockPaperScissorsState {
		var state = RockPaperScissorsRules.initialState(RockPaperScissorsRules.options(winsNeeded), 0, Random(1))
		for ((first, second) in rounds) {
			state = RockPaperScissorsRules.apply(state, 0, RockPaperScissorsAction(first))
			state = RockPaperScissorsRules.apply(state, 1, RockPaperScissorsAction(second))
		}
		return state
	}

	private fun choose(state: RockPaperScissorsState, seat: Int, choice: RpsChoice): RockPaperScissorsState =
		RockPaperScissorsRules.apply(state, seat, RockPaperScissorsAction(choice))

	private fun snapshot(state: RockPaperScissorsState, seat: Int = 0, pending: JsonObject? = null): MatchSnapshot {
		val outcome = RockPaperScissorsRules.outcome(state)
		val actors = RockPaperScissorsRules.actors(state)
		return MatchSnapshot(
			gameId = RockPaperScissorsRules.id,
			mode = MatchMode.ONLINE,
			revision = state.round.toLong(),
			status = if (outcome == null) MatchStatus.ACTIVE else MatchStatus.FINISHED,
			mySeat = seat,
			players = listOf(MatchPlayer("Alex", MatchPlayer.KIND_MINECRAFT, true), MatchPlayer("Steve", MatchPlayer.KIND_MINECRAFT, true)),
			view = RockPaperScissorsRules.view(state, seat),
			actors = actors,
			canAct = pending == null && seat in actors,
			pendingAction = pending,
			result = outcome?.let { MatchResult(it.winnerSeat, it.draw, it.reason, it.highlight) },
			turnDeadlineMillis = null,
			lastAction = null,
			lastActionSeat = null,
			round = 1,
			rematchVotes = emptyList(),
			difficulty = null,
			opponentLeft = false,
		)
	}

	private fun view(state: RockPaperScissorsState, seat: Int = 0, pending: JsonObject? = null) = RockPaperScissorsView.parse(snapshot(state, seat, pending))

	@Test
	fun `rounds read from your side with captions`() {
		val state = choose(play(PAPER to ROCK, ROCK to PAPER, SCISSORS to SCISSORS), 1, ROCK)
		val mine = view(state, seat = 0)
		assertEquals(4, mine.round)
		assertEquals(3, mine.resolved)
		assertContentEquals(intArrayOf(1, 1), mine.scores)
		assertContentEquals(booleanArrayOf(false, true), mine.chosen)
		assertNull(mine.myChoice)
		assertEquals(listOf(1, 2, 3), mine.history.map { it.number })
		assertEquals(listOf(Outcome.WON, Outcome.LOST, Outcome.TIE), mine.history.map { it.outcome })
		assertEquals("Paper covers rock · your point", mine.history[0].caption)
		assertEquals("Paper covers rock · point for Steve", mine.history[1].caption)
		assertEquals("Both chose scissors · no point", mine.history[2].caption)
		assertEquals("Round 3 · Both chose scissors · no point", mine.history[2].tooltip)
		assertEquals("Steve has chosen · pick yours (1-3)", mine.hint)
		assertEquals("Round 4 · first to 3", mine.roundCaption)

		// Seat 1 sees the same rounds mirrored and its own locked-in pick, never seat 0's hidden one.
		val theirs = view(state, seat = 1)
		assertEquals(ROCK, theirs.myChoice)
		assertContentEquals(booleanArrayOf(true, false), theirs.chosen)
		assertEquals(listOf(Outcome.LOST, Outcome.WON, Outcome.TIE), theirs.history.map { it.outcome })
		assertEquals(ROCK, theirs.history[0].mine)
		assertEquals(PAPER, theirs.history[0].theirs)
		assertEquals("Paper covers rock · point for Alex", theirs.history[0].caption)
	}

	@Test
	fun `a pending online pick counts as yours`() {
		val parsed = view(play(), pending = jsonObjectOf("choice" to "scissors"))
		assertEquals(SCISSORS, parsed.myChoice)
		assertTrue(parsed.pending)
		assertContentEquals(booleanArrayOf(true, false), parsed.chosen)
		assertEquals("pick rock, paper or scissors (1-3)", parsed.hint)
	}

	@Test
	fun `match points and the decided round`() {
		assertEquals("Round 3 · match point for you", view(play(ROCK to SCISSORS, ROCK to SCISSORS, winsNeeded = 3)).roundCaption)
		assertEquals("Round 3 · deciding round", view(play(ROCK to SCISSORS, SCISSORS to ROCK, winsNeeded = 2)).roundCaption)
		val decided = view(play(ROCK to SCISSORS, ROCK to SCISSORS, winsNeeded = 2))
		assertTrue(decided.decided)
		assertEquals(2, decided.round)
		assertEquals(2, decided.resolved)
		assertEquals("Rock crushes scissors · your point", decided.last?.caption)
	}

	@Test
	fun `round numbers continue past the history window`() {
		val ties = Array(55) { ROCK to ROCK }
		val parsed = view(play(*ties))
		assertEquals(RockPaperScissorsRules.HISTORY_LIMIT, parsed.history.size)
		assertEquals(55, parsed.resolved)
		assertEquals(6, parsed.history.first().number)
		assertEquals(55, parsed.last?.number)
	}

	@Test
	fun `a malformed view falls back to an empty match`() {
		val broken = snapshot(play()).copy(view = jsonObjectOf("scores" to "x", "history" to listOf(1, "a", jsonObjectOf("choices" to listOf("rock")))))
		val parsed = RockPaperScissorsView.parse(broken)
		assertContentEquals(intArrayOf(0, 0), parsed.scores)
		assertTrue(parsed.history.isEmpty())
		assertEquals(RockPaperScissorsRules.DEFAULT_WINS_NEEDED, parsed.winsNeeded)
		assertEquals(1, parsed.round)
	}

	@Test
	fun `a reveal builds up, flips, holds and turns over`() {
		val motion = RockPaperScissorsMotion()
		val before = view(choose(play(ROCK to ROCK), 1, PAPER))
		val after = view(play(ROCK to ROCK, SCISSORS to PAPER))
		val start = 100_000L
		motion.update(before, after, decided = false, nowMillis = start)
		val flipStart = start + RockPaperScissorsMotion.BUILD_UP_MILLIS
		val flipEnd = flipStart + RockPaperScissorsMotion.FLIP_MILLIS
		val holdEnd = flipEnd + RockPaperScissorsMotion.RESULT_HOLD_MILLIS
		assertPhase(motion, after, start, Phase.BUILD_UP)
		assertTrue(motion.hidesNewest)
		assertPhase(motion, after, flipStart, Phase.FLIP)
		assertPhase(motion, after, flipEnd, Phase.RESULT)
		assertFalse(motion.hidesNewest)
		assertPhase(motion, after, holdEnd - 1, Phase.RESULT)
		assertPhase(motion, after, holdEnd, Phase.RESET)
		assertPhase(motion, after, holdEnd + RockPaperScissorsMotion.FLIP_MILLIS, Phase.CURRENT)
	}

	@Test
	fun `picking again shortens the result but keeps it readable`() {
		val motion = RockPaperScissorsMotion()
		val resolved = play(ROCK to ROCK, SCISSORS to PAPER)
		val start = 100_000L
		motion.update(view(choose(play(ROCK to ROCK), 1, PAPER)), view(resolved), decided = false, nowMillis = start)
		val flipEnd = start + RockPaperScissorsMotion.BUILD_UP_MILLIS + RockPaperScissorsMotion.FLIP_MILLIS
		val picked = view(choose(resolved, 0, ROCK))
		motion.update(view(resolved), picked, decided = false, nowMillis = flipEnd - 50)
		val minimum = flipEnd + RockPaperScissorsMotion.RESULT_MIN_MILLIS
		assertPhase(motion, picked, minimum - 1, Phase.RESULT)
		assertPhase(motion, picked, minimum, Phase.RESET)
	}

	@Test
	fun `the deciding round flips at once and stays`() {
		val motion = RockPaperScissorsMotion()
		val decided = view(play(ROCK to SCISSORS, ROCK to SCISSORS, winsNeeded = 2))
		val start = 100_000L
		motion.update(view(choose(play(ROCK to SCISSORS, winsNeeded = 2), 1, SCISSORS)), decided, decided = true, nowMillis = start)
		motion.advance(decided, finished = true, nowMillis = start)
		assertEquals(Phase.FLIP, motion.phase)
		motion.advance(decided, finished = true, nowMillis = start + 60_000)
		assertEquals(Phase.RESULT, motion.phase)
		assertEquals(1f, motion.result)
	}

	@Test
	fun `a screen opened mid-match shows everything settled`() {
		val motion = RockPaperScissorsMotion()
		motion.advance(view(play(ROCK to PAPER)), finished = false, nowMillis = 5_000)
		assertEquals(Phase.CURRENT, motion.phase)
		motion.advance(view(play(ROCK to SCISSORS, ROCK to SCISSORS, winsNeeded = 2)), finished = true, nowMillis = 5_000)
		assertEquals(Phase.RESULT, motion.phase)
		assertEquals(1f, motion.result)
	}

	@Test
	fun `layout fits the default board and degrades in small windows`() {
		val layout = RockPaperScissorsLayout()
		layout.fit(10, 64, 460, 205, 9, 2, labelWidth = 42, keyWidth = 5)
		assertTrue(layout.showCards && layout.showHistory && layout.showTileLabel && layout.showTileKey)
		assertTrue(layout.cardLeft[0] + layout.cardWidth < layout.centerX && layout.cardLeft[1] > layout.centerX)
		assertTrue(layout.arenaTop >= 64 && layout.arenaBottom < layout.historyTop && layout.historyTop + layout.chipHeight < layout.tileTop)
		assertTrue(layout.tileTop + layout.tileHeight <= 64 + 205)
		assertTrue(layout.tileLeft[0] >= 10 && layout.tileLeft[2] + layout.tileWidth <= 470)
		assertEquals(1, layout.tileAt(layout.tileLeft[1] + 2, layout.tileTop + 2))
		assertEquals(-1, layout.tileAt(layout.tileLeft[1] - 1, layout.tileTop + 2))

		layout.fit(10, 64, 220, 45, 9, 4, labelWidth = 42, keyWidth = 5)
		assertFalse(layout.showCards)
		assertFalse(layout.showHistory)
		assertTrue(layout.showArena, "the caption still tells each round's result")
		assertTrue(layout.captionY >= 64 && layout.tileTop + layout.tileHeight <= 64 + 45)

		// A 320×180 window online: the turn clock bar leaves the board 40 pixels, still enough for the caption.
		layout.fit(10, 69, 280, 40, 9, 4, labelWidth = 42, keyWidth = 5)
		assertTrue(layout.showArena && !layout.showCards)
		assertTrue(layout.captionY >= 69 && layout.captionY + 9 <= layout.tileTop && layout.tileTop + layout.tileHeight <= 69 + 40)
	}

	@Test
	fun `icons cover whole physical pixels per texel`() {
		assertEquals(40f, RockPaperScissorsLayout.fitIcon(41f, 2))
		assertEquals(8f, RockPaperScissorsLayout.fitIcon(12f, 2))
		assertEquals(12f, RockPaperScissorsLayout.fitIcon(12f, 4))
		assertEquals(16f, RockPaperScissorsLayout.fitIcon(10f, 1))
	}

	private fun assertPhase(motion: RockPaperScissorsMotion, view: RockPaperScissorsView, nowMillis: Long, expected: Phase) {
		motion.advance(view, finished = false, nowMillis = nowMillis)
		assertEquals(expected, motion.phase, "phase at +${nowMillis - 100_000L} ms")
	}
}
