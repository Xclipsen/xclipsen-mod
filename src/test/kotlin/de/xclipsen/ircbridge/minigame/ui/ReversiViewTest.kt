package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchResult
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.reversi.ReversiDiscMotion
import de.xclipsen.ircbridge.minigame.games.reversi.ReversiGame
import de.xclipsen.ircbridge.minigame.games.reversi.ReversiView
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiAction
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiRules
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiState
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The Reversi board reads the views the rules produce, and its disc motion runs as a wave (UI test, not core harness). */
class ReversiViewTest {
	private fun snapshot(state: ReversiState, pending: JsonObject? = null): MatchSnapshot {
		val outcome = ReversiRules.outcome(state)
		return MatchSnapshot(
			gameId = ReversiRules.id,
			mode = MatchMode.COMPUTER,
			revision = 1L,
			status = if (outcome == null) MatchStatus.ACTIVE else MatchStatus.FINISHED,
			mySeat = 0,
			players = listOf(MatchPlayer("Alex", MatchPlayer.KIND_MINECRAFT, true), MatchPlayer("Computer", MatchPlayer.KIND_COMPUTER, true)),
			view = ReversiRules.view(state, 0),
			actors = ReversiRules.actors(state),
			canAct = false,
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

	private fun legalCells(view: ReversiView): List<Int> = (0 until ReversiView.CELLS).filter(view::isLegal)

	@Test
	fun readsTheStartPositionAndThePendingMove() {
		val state = ReversiRules.initialState(JsonObject(), 0, Random(1))
		val view = ReversiView.parse(snapshot(state, pending = jsonObjectOf("cell" to 19)))
		assertEquals(listOf(1, 0, 0, 1), listOf(27, 28, 35, 36).map { view.board[it] })
		assertContentEquals(intArrayOf(2, 2), view.counts)
		assertEquals(0, view.turn)
		assertEquals(listOf(19, 26, 37, 44), legalCells(view))
		assertEquals(1L shl 27, view.flips[19])
		assertEquals(19, view.pendingCell)
		assertEquals(-1, view.lastMove)
		assertEquals(-1, view.passed)
		assertEquals(60, view.emptyCells)
	}

	@Test
	fun flipPreviewsAndParsedViewsFollowTheRules() {
		val random = Random(7)
		repeat(40) {
			var state = ReversiRules.initialState(JsonObject(), random.nextInt(2), random)
			while (ReversiRules.outcome(state) == null) {
				val seat = state.turn
				val moves = ReversiRules.legalActions(state, seat)
				val view = ReversiView.parse(snapshot(state))
				assertEquals(seat, view.turn)
				assertEquals(moves.map(ReversiAction::cell), legalCells(view))
				for (move in moves) assertEquals(ReversiRules.apply(state, seat, move).flipped, view.flips[move.cell], "preview of ${move.cell}")
				state = ReversiRules.apply(state, seat, moves.random(random))
				val after = ReversiView.parse(snapshot(state))
				assertEquals(state.lastMove, after.lastMove)
				assertEquals(state.flipped, after.flipped)
				assertEquals(ReversiRules.passedSeat(state) ?: -1, after.passed)
				assertContentEquals(IntArray(ReversiView.CELLS, state::cell), after.board)
			}
			val final = ReversiView.parse(snapshot(state))
			assertEquals(-1, final.turn)
			assertEquals(0L, final.legal)
		}
	}

	@Test
	fun viewsAreParsedOncePerSnapshotAndScoresReadTheCounts() {
		val current = snapshot(ReversiRules.initialState(JsonObject(), 0, Random(1)))
		assertSame(ReversiView.of(current), ReversiView.of(current))
		assertContentEquals(intArrayOf(2, 2), ReversiGame.scores(current))
	}

	@Test
	fun flipsRunOutwardAndAReplyDoesNotCutThemShort() {
		val motion = ReversiDiscMotion()
		val start = 1_000_000L
		// A disc on 0 turning 1 (one ring away) and 2 (two rings away).
		val settled = motion.startMove(0, (1L shl 1) or (1L shl 2), start)
		assertTrue(motion.placeScale(0, start) < 1f)
		assertEquals(0f, motion.flipProgress(1, start), "flips wait until the disc has landed")
		val midway = (start..settled).first { motion.flipProgress(1, it) > 0.5f }
		assertTrue(motion.flipProgress(2, midway) < motion.flipProgress(1, midway), "the far ring starts later")

		// The reply lands while the first wave still runs; it must not touch the discs it does not turn.
		val replyAt = midway
		val before = motion.flipProgress(2, replyAt + 10)
		motion.startMove(63, 1L shl 62, replyAt)
		assertEquals(before, motion.flipProgress(2, replyAt + 10))
		assertEquals(1f, motion.flipProgress(2, settled))
		assertEquals(1f, motion.placeScale(0, settled), SCALE_TOLERANCE)
		assertEquals(1f, motion.flipProgress(5, start), "cells without a flip stand still")
	}

	@Test
	fun aConfirmedPendingMoveDoesNotPopInAgain() {
		val motion = ReversiDiscMotion()
		val start = 1_000_000L
		motion.startMove(19, 1L shl 27, start, pop = false)
		assertEquals(1f, motion.placeScale(19, start))
		assertTrue(motion.flipProgress(27, start + XclipsenMotion.FAST_MILLIS + XclipsenMotion.STANDARD_MILLIS / 2) in 0.01f..0.99f)
	}

	@Test
	fun aFreshBoardPopsInDiscByDisc() {
		val motion = ReversiDiscMotion()
		val board = IntArray(ReversiView.CELLS) { -1 }.also { it[27] = 1; it[28] = 0; it[35] = 0; it[36] = 1 }
		val start = 1_000_000L
		motion.popIn(board, start)
		assertTrue(motion.placeScale(27, start + 1) > 0f)
		assertEquals(0f, motion.placeScale(36, start + 1), "the last disc waits for its turn")
		assertEquals(1f, motion.placeScale(36, start + XclipsenMotion.SLOW_MILLIS * 2), SCALE_TOLERANCE)
	}

	private companion object {
		/** The pop-in eases to 1 through float arithmetic, so a finished disc may sit a rounding step off. */
		const val SCALE_TOLERANCE = 1e-4f
	}
}
