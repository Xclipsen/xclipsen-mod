package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchResult
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.ultimatettt.UltimateTicTacToeGame
import de.xclipsen.ircbridge.minigame.games.ultimatettt.UltimateTicTacToeInput
import de.xclipsen.ircbridge.minigame.games.ultimatettt.UltimateTicTacToeLayout
import de.xclipsen.ircbridge.minigame.games.ultimatettt.UltimateTicTacToeView
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeAction
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeRules
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeState
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The Ultimate Tic-Tac-Toe board reads the views the rules produce, and its layout and keys behave (UI test, not core harness). */
class UltimateTicTacToeViewTest {
	private val allBoards = (1 shl 9) - 1

	private fun snapshot(state: UltimateTicTacToeState, pending: JsonObject? = null, mySeat: Int = 0): MatchSnapshot {
		val outcome = UltimateTicTacToeRules.outcome(state)
		val actors = UltimateTicTacToeRules.actors(state)
		return MatchSnapshot(
			gameId = UltimateTicTacToeRules.id,
			mode = MatchMode.COMPUTER,
			revision = 1L,
			status = if (outcome == null) MatchStatus.ACTIVE else MatchStatus.FINISHED,
			mySeat = mySeat,
			players = listOf(MatchPlayer("Alex", MatchPlayer.KIND_MINECRAFT, true), MatchPlayer("Computer", MatchPlayer.KIND_COMPUTER, true)),
			view = UltimateTicTacToeRules.view(state, mySeat),
			actors = actors,
			canAct = pending == null && mySeat in actors,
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

	private fun play(state: UltimateTicTacToeState, vararg moves: Pair<Int, Int>): UltimateTicTacToeState =
		moves.fold(state) { current, (board, cell) ->
			val action = UltimateTicTacToeAction(board, cell)
			assertNull(UltimateTicTacToeRules.validate(current, current.turn, action), "rejected $action")
			UltimateTicTacToeRules.apply(current, current.turn, action)
		}

	private fun state(cells: Map<Int, Int> = emptyMap(), boards: Map<Int, Int> = emptyMap(), turn: Int = 0, active: Int? = null) =
		UltimateTicTacToeState(
			cells = List(81) { cells[it] ?: -1 },
			boards = List(9) { boards[it] ?: -1 },
			turn = turn,
			startingSeat = 0,
			activeBoard = active,
			lastMove = null,
		)

	@Test
	fun `the board reads cells, boards, turn and marks from the view`() {
		val start = UltimateTicTacToeRules.initialState(JsonObject(), 1, Random(1))
		val played = play(start, 4 to 2, 2 to 8)
		val view = UltimateTicTacToeView.parse(snapshot(played, mySeat = 0))
		assertContentEquals(arrayOf("O", "X"), view.marks)
		assertEquals(UltimateTicTacToeGame.O_COLOR, view.colorOf(0))
		assertEquals(1, view.cells[4 * 9 + 2])
		assertEquals(0, view.cells[2 * 9 + 8])
		assertEquals(8, view.activeBoard)
		assertEquals(2 * 9 + 8, view.lastMove)
		assertEquals(1, view.turn)
		assertTrue(view.isLegal(8 * 9 + 0))
		assertFalse(view.isLegal(4 * 9 + 0), "only the active board is playable")
	}

	@Test
	fun `a move previews the board it sends the opponent to`() {
		val view = UltimateTicTacToeView.parse(snapshot(UltimateTicTacToeRules.initialState(JsonObject(), 0, Random(1))))
		assertEquals(-1, view.activeBoard)
		assertTrue((0 until 81).all(view::isLegal))
		assertEquals(1 shl 5, view.sendMasks[0 * 9 + 5])
		assertEquals(1 shl 0, view.sendMasks[7 * 9 + 0])
	}

	@Test
	fun `a move pointing at a decided board previews a free choice`() {
		val view = UltimateTicTacToeView.parse(snapshot(state(boards = mapOf(5 to 1, 6 to 2), active = 2)))
		assertEquals(allBoards and (1 shl 5).inv() and (1 shl 6).inv(), view.sendMasks[2 * 9 + 5])
		assertEquals(1 shl 3, view.sendMasks[2 * 9 + 3])
		assertEquals(0, view.sendMasks[3 * 9 + 3], "cells outside the active board are not legal")
	}

	@Test
	fun `a move that wins its own board and points at it previews a free choice`() {
		val view = UltimateTicTacToeView.parse(snapshot(state(cells = mapOf(4 * 9 + 1 to 0, 4 * 9 + 7 to 0), active = 4)))
		assertEquals(allBoards and (1 shl 4).inv(), view.sendMasks[4 * 9 + 4])
		assertEquals(1 shl 0, view.sendMasks[4 * 9 + 0])
	}

	@Test
	fun `a won game exposes the line of boards, the winner and the board counts`() {
		val view = UltimateTicTacToeView.parse(snapshot(state(boards = mapOf(0 to 0, 4 to 0, 8 to 0, 2 to 1, 6 to 2), turn = 1)))
		assertEquals(-1, view.turn)
		assertEquals(0, view.winnerSeat)
		assertEquals(0, view.lineStart)
		assertEquals(8, view.lineEnd)
		assertContentEquals(booleanArrayOf(true, false, false, false, true, false, false, false, true), view.winningBoards)
		assertContentEquals(intArrayOf(3, 1), view.wonCounts)
		assertFalse((0 until 81).any(view::isLegal))
	}

	@Test
	fun `the pending online move is read from the pending action`() {
		val current = snapshot(UltimateTicTacToeRules.initialState(JsonObject(), 0, Random(1)), pending = jsonObjectOf("board" to 3, "cell" to 7))
		assertEquals(3 * 9 + 7, UltimateTicTacToeView.parse(current).pendingIndex)
		assertSame(UltimateTicTacToeView.of(current), UltimateTicTacToeView.of(current))
	}

	@Test
	fun `the layout fits, centres and hit-tests every cell`() {
		val layout = UltimateTicTacToeLayout()
		layout.fit(10, 20, 300, 200)
		assertTrue(layout.left - layout.padding >= 10 && layout.right + layout.padding <= 310, "fits horizontally")
		assertTrue(layout.top - layout.padding >= 20 && layout.bottom + layout.padding <= 220, "fits vertically")
		assertTrue(abs((layout.left - 10) - (310 - layout.right)) <= 1, "centred horizontally")
		for (index in 0 until 81) {
			assertEquals(index, layout.indexAt(layout.cellLeft(index), layout.cellTop(index)))
			assertEquals(index, layout.indexAt(layout.cellLeft(index) + layout.cellSize - 1, layout.cellTop(index) + layout.cellSize - 1))
		}
		// The line right of a cell belongs to it; the gap between two boards belongs to nobody.
		assertEquals(0, layout.indexAt(layout.cellLeft(0) + layout.cellSize, layout.cellTop(0)))
		assertEquals(-1, layout.indexAt(layout.boardLeft(0) + layout.boardSize, layout.cellTop(0)))
		assertEquals(-1, layout.indexAt(layout.left - 1, layout.top))
		assertEquals(-1, layout.indexAt(layout.right, layout.top))
		assertEquals(1 * 9 + 0, layout.indexAt(layout.boardLeft(1), layout.boardTop(1)))
	}

	@Test
	fun `number keys pick a cell of the active board, or a board and then a cell on a free choice`() {
		val input = UltimateTicTacToeInput()
		val active = UltimateTicTacToeView.parse(snapshot(state(active = 6)))
		assertEquals(6 * 9 + 2, input.key(InputConstants.KEY_3, active, canAct = true))
		assertEquals(-1, input.key(InputConstants.KEY_3, active, canAct = false), "no moves out of turn")

		val free = UltimateTicTacToeView.parse(snapshot(state(boards = mapOf(1 to 0))))
		assertEquals(-1, input.key(InputConstants.KEY_2, free, canAct = true), "a won board cannot be picked")
		assertEquals(1, input.rejectedBoard)
		assertFalse(input.boardChosen)
		assertEquals(-1, input.key(InputConstants.KEY_9, free, canAct = true))
		assertTrue(input.boardChosen)
		assertEquals(8, input.cursor / 9)
		assertTrue(input.consumes(InputConstants.KEY_BACKSPACE, canAct = true))
		input.key(InputConstants.KEY_BACKSPACE, free, canAct = true)
		assertFalse(input.boardChosen)
		assertTrue(input.consumes(InputConstants.KEY_BACKSPACE, canAct = true), "the screen asks after the key cleared the pick")
		input.key(InputConstants.KEY_5, free, canAct = true)
		assertEquals(4 * 9 + 0, input.key(InputConstants.KEY_1, free, canAct = true))
		assertFalse(input.boardChosen, "placing a mark uses up the board pick")
	}

	@Test
	fun `arrows move the cursor across boards and Enter places on it`() {
		val input = UltimateTicTacToeInput()
		val view = UltimateTicTacToeView.parse(snapshot(UltimateTicTacToeRules.initialState(JsonObject(), 0, Random(1))))
		assertFalse(input.consumes(InputConstants.KEY_RETURN, canAct = true), "Enter stays with the buttons until the cursor shows")
		input.key(InputConstants.KEY_RIGHT, view, canAct = true)
		assertTrue(input.keyboard)
		assertEquals(4 * 9 + 4, input.cursor, "the first press shows the cursor in the middle")
		input.key(InputConstants.KEY_RIGHT, view, canAct = true)
		input.key(InputConstants.KEY_D, view, canAct = true)
		assertEquals(5 * 9 + 3, input.cursor, "the cursor crosses into the next board")
		assertEquals(5 * 9 + 3, input.key(InputConstants.KEY_RETURN, view, canAct = true))

		val fromMouse = UltimateTicTacToeInput()
		fromMouse.click(2 * 9 + 6, view, canAct = false)
		fromMouse.key(InputConstants.KEY_DOWN, view, canAct = true)
		assertEquals(2 * 9 + 6, fromMouse.cursor, "the cursor appears where the mouse was")
	}
}
