package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchResult
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.memory.MemoryCardMotion
import de.xclipsen.ircbridge.minigame.games.memory.MemoryView
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryAction
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryLayout
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryRules
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryState
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The Memory board reads the views the rules produce, and its card motion holds mismatches readable (UI test, not core harness). */
class MemoryViewTest {
	private val start = MemoryRules.initialState(MemoryRules.options(MemoryLayout.SMALL), 0, Random(7))

	private fun snapshot(state: MemoryState, pending: JsonObject? = null): MatchSnapshot {
		val outcome = MemoryRules.outcome(state)
		return MatchSnapshot(
			gameId = MemoryRules.id,
			mode = MatchMode.COMPUTER,
			revision = state.flips.toLong(),
			status = if (outcome == null) MatchStatus.ACTIVE else MatchStatus.FINISHED,
			mySeat = 0,
			players = listOf(MatchPlayer("Alex", MatchPlayer.KIND_MINECRAFT, true), MatchPlayer("Computer", MatchPlayer.KIND_COMPUTER, true)),
			view = MemoryRules.view(state, 0),
			actors = MemoryRules.actors(state),
			canAct = pending == null && 0 in MemoryRules.actors(state),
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

	private fun flip(state: MemoryState, card: Int): MemoryState {
		val seat = MemoryRules.actors(state).single()
		assertNull(MemoryRules.validate(state, seat, MemoryAction(card)), "rejected card $card")
		return MemoryRules.apply(state, seat, MemoryAction(card))
	}

	private fun view(state: MemoryState): MemoryView = MemoryView.parse(snapshot(state))

	/** Two cards that form a pair and a third card that matches neither. */
	private fun cards(state: MemoryState): Triple<Int, Int, Int> {
		val first = 0
		val partner = state.deck.indices.first { it != first && state.deck[it] == state.deck[first] }
		val other = state.deck.indices.first { state.deck[it] != state.deck[first] }
		return Triple(first, partner, other)
	}

	@Test
	fun `a new table is face-down with the size of the option`() {
		val view = view(start)
		assertEquals(4, view.cols)
		assertEquals(4, view.rows)
		assertTrue(view.cards.all { it == -1 })
		assertTrue(view.matchedBy.all { it == -1 })
		assertEquals(0, view.revealed.size)
		assertEquals(0, view.turn)
		assertNull(view.lastPair)
	}

	@Test
	fun `the first card of a turn is revealed and cannot be flipped again`() {
		val (first, _, _) = cards(start)
		val view = view(flip(start, first))
		assertEquals(first, view.firstCard)
		assertEquals(start.deck[first], view.cards[first])
		assertFalse(view.isLegal(first))
		assertTrue(view.isLegal((first + 1) % view.count))
	}

	@Test
	fun `a mismatch stays on display and passes the turn`() {
		val (first, _, other) = cards(start)
		val view = view(flip(flip(start, first), other))
		assertTrue(view.showsMismatch)
		assertContentEquals(intArrayOf(first, other), view.revealed)
		assertEquals(1, view.turn)
		val pair = assertNotNull(view.lastPair)
		assertFalse(pair.matched)
		assertEquals(0, pair.seat)
		assertTrue(view.isLegal(first), "a mismatch on display may be flipped again")
	}

	@Test
	fun `a pair belongs to its seat and the winner's cards are highlighted`() {
		var state = start
		for (value in 0 until state.layout.pairs) {
			val cards = state.deck.indices.filter { state.deck[it] == value }
			state = flip(flip(state, cards[0]), cards[1])
		}
		val view = view(state)
		assertTrue(view.matchedBy.all { it == 0 })
		assertEquals(-1, view.turn)
		assertTrue(view.highlighted.all { it })
		assertTrue(assertNotNull(view.lastPair).matched)
	}

	@Test
	fun `a pending flip is read from the optimistic action`() {
		val view = MemoryView.parse(snapshot(start, pending = jsonObjectOf("card" to 5)))
		assertEquals(5, view.pendingCard)
	}

	@Test
	fun `a malformed view falls back to a face-down default table`() {
		val broken = snapshot(start).copy(view = jsonObjectOf("cols" to 99, "cards" to "nope", "revealed" to listOf(-3, 400)))
		val view = MemoryView.parse(broken)
		assertEquals(MemoryLayout.DEFAULT.cols * MemoryLayout.DEFAULT.rows, view.count)
		assertTrue(view.cards.all { it == -1 })
		assertEquals(0, view.revealed.size)
	}

	@Test
	fun `views are parsed once per snapshot`() {
		val current = snapshot(start)
		assertSame(MemoryView.of(current), MemoryView.of(current))
	}

	@Test
	fun `a quickly hidden mismatch is held readable before it turns back`() {
		val (first, _, other) = cards(start)
		val mismatch = flip(flip(start, first), other)
		val third = start.deck.indices.first { it != first && it != other }
		val motion = MemoryCardMotion()
		val shownAt = 10_000L
		motion.update(view(flip(start, first)), view(mismatch), shownAt)
		// The computer flips its first card 350 ms later, which hides the mismatch in the view.
		val hiddenAt = shownAt + 350L
		motion.update(view(mismatch), view(flip(mismatch, third)), hiddenAt)
		val holdEnd = shownAt + MemoryCardMotion.FLIP_MILLIS + MemoryCardMotion.MISMATCH_HOLD_MILLIS
		assertEquals(start.deck[other], motion.ghost(other, hiddenAt))
		assertEquals(0f, motion.flipDown(other, holdEnd - 1))
		assertEquals(start.deck[first], motion.ghost(first, holdEnd + MemoryCardMotion.FLIP_MILLIS / 4))
		assertEquals(-1, motion.ghost(other, holdEnd + MemoryCardMotion.FLIP_MILLIS))
		assertTrue(motion.flipUp(third, hiddenAt) < 1f, "the computer's card turns over")
	}

	@Test
	fun `a held card flipped again shows its face without turning twice`() {
		val (first, _, other) = cards(start)
		val mismatch = flip(flip(start, first), other)
		val motion = MemoryCardMotion()
		motion.update(view(flip(start, first)), view(mismatch), 1_000L)
		val third = start.deck.indices.first { it != first && it != other }
		val afterThird = flip(mismatch, third)
		motion.update(view(mismatch), view(afterThird), 1_400L)
		// The next seat picks the held card as its second flip while it still shows.
		motion.update(view(afterThird), view(flip(afterThird, other)), 1_600L)
		assertEquals(1f, motion.flipUp(other, 1_600L))
		assertEquals(-1, motion.ghost(other, 1_600L))
	}

	@Test
	fun `a confirmed online flip continues from its frozen pending pose`() {
		val (first, _, other) = cards(start)
		val motion = MemoryCardMotion()
		val waiting = MemoryView.parse(snapshot(start, pending = jsonObjectOf("card" to first)))
		motion.update(waiting, view(flip(start, first)), 2_000L)
		assertEquals(MemoryCardMotion.PENDING_TURN, motion.flipUp(first, 2_000L), 0.01f)
		// A flip that was never pending (the opponent's) starts from the back.
		motion.update(view(flip(start, first)), view(flip(flip(start, first), other)), 3_000L)
		assertEquals(0f, motion.flipUp(other, 3_000L))
	}

	@Test
	fun `a pair starts the score badge once its second card has turned`() {
		val (first, partner, _) = cards(start)
		val opened = flip(start, first)
		val motion = MemoryCardMotion()
		motion.update(view(opened), view(flip(opened, partner)), 5_000L)
		assertEquals(partner, motion.scoreCard)
		assertEquals(0, motion.scoreSeat)
		assertEquals(-1f, motion.scoreProgress(5_000L))
		assertTrue(motion.scoreProgress(5_000L + MemoryCardMotion.FLIP_MILLIS + 1) >= 0f)
		assertEquals(0f, motion.matched(first, 5_000L))
	}
}
