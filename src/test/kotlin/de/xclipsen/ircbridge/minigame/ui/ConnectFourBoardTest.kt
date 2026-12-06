package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchResult
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.connectfour.ConnectFourBoard
import de.xclipsen.ircbridge.minigame.games.connectfour.ConnectFourView
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourAction
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourRules
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourState
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The Connect Four board reads the view the rules produce and turns clicks and keys into column actions (UI test, not core harness). */
class ConnectFourBoardTest {
	private fun play(vararg columns: Int, startingSeat: Int = 0): ConnectFourState =
		columns.fold(ConnectFourRules.initialState(JsonObject(), startingSeat, Random(1))) { state, column ->
			ConnectFourRules.apply(state, state.turn, ConnectFourAction(column))
		}

	private fun snapshot(state: ConnectFourState, pending: JsonObject? = null, mySeat: Int = 0): MatchSnapshot {
		val outcome = ConnectFourRules.outcome(state)
		val actors = ConnectFourRules.actors(state)
		return MatchSnapshot(
			gameId = ConnectFourRules.id,
			mode = MatchMode.ONLINE,
			revision = 1L,
			status = if (outcome == null) MatchStatus.ACTIVE else MatchStatus.FINISHED,
			mySeat = mySeat,
			players = listOf(MatchPlayer("Alex", MatchPlayer.KIND_MINECRAFT, true), MatchPlayer("Steve", MatchPlayer.KIND_MINECRAFT, true)),
			view = ConnectFourRules.view(state, mySeat),
			actors = actors,
			canAct = outcome == null && mySeat in actors && pending == null,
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

	@Test
	fun `view exposes discs, landing cells, the last move and the pending move`() {
		val state = play(3, 3, 3, 3, 3, 3, 0)
		val view = ConnectFourView.parse(snapshot(state, pending = jsonObjectOf("column" to 0), mySeat = 1))
		assertEquals(0, view.board[38])
		assertEquals(1, view.board[3])
		assertEquals(35, view.lastMove)
		assertEquals(-1, view.landing[3])
		assertFalse(view.isPlayable(3))
		assertEquals(28, view.landing[0])
		assertEquals(41, view.landing[6])
		assertEquals(28, view.pendingCell)
		assertNull(view.winRank)
	}

	@Test
	fun `a win ranks the winning cells along their line`() {
		val view = ConnectFourView.parse(snapshot(play(0, 0, 1, 1, 2, 2, 3)))
		val ranks = assertNotNullRanks(view)
		assertContentEquals(intArrayOf(0, 1, 2, 3), intArrayOf(ranks[35], ranks[36], ranks[37], ranks[38]))
		assertEquals(4, ranks.count { it >= 0 })
	}

	@Test
	fun `five in a row is one line`() {
		val view = ConnectFourView.parse(snapshot(play(0, 6, 1, 6, 2, 5, 4, 5, 3)))
		val ranks = assertNotNullRanks(view)
		assertContentEquals(intArrayOf(0, 1, 2, 3, 4), IntArray(5) { ranks[35 + it] })
	}

	@Test
	fun `crossing lines share their common cell`() {
		val board = MutableList(ConnectFourRules.CELLS) { -1 }
		listOf(14, 21, 28, 35, 36, 37, 38).forEach { board[it] = 0 }
		listOf(39, 40, 41, 29, 30, 31).forEach { board[it] = 1 }
		val view = ConnectFourView.parse(snapshot(ConnectFourState(board, 1, 0, 35)))
		val ranks = assertNotNullRanks(view)
		assertEquals(listOf(0, 1, 2), listOf(ranks[14], ranks[21], ranks[28]))
		assertEquals(listOf(0, 1, 2, 3), listOf(ranks[35], ranks[36], ranks[37], ranks[38]))
		assertEquals(7, ranks.count { it >= 0 })
	}

	@Test
	fun `views are parsed once per snapshot`() {
		val current = snapshot(play(3))
		assertSame(ConnectFourView.of(current), ConnectFourView.of(current))
	}

	@Test
	fun `clicks and keys drop into playable columns only on your turn`() {
		val board = ConnectFourBoard().apply { layout(0, 0, AREA_WIDTH, AREA_HEIGHT) }
		val mine = snapshot(play(3, 3, 3, 3, 3, 3))
		val centers = columnCenters(150.0)
		val column0 = centers[0]
		assertEquals(centers[1] - centers[0], centers[6] - centers[5], "columns are laid out symmetrically")
		assertEquals(jsonObjectOf("column" to 0), board.mouseClicked(column0, 150.0, InputConstants.MOUSE_BUTTON_LEFT, mine))
		// The lane above the rack also picks the column.
		assertEquals(jsonObjectOf("column" to 0), board.mouseClicked(column0, 15.0, InputConstants.MOUSE_BUTTON_LEFT, mine))
		assertNull(board.mouseClicked(centers[3], 150.0, InputConstants.MOUSE_BUTTON_LEFT, mine), "full column")
		assertNull(board.mouseClicked(column0, 150.0, InputConstants.MOUSE_BUTTON_RIGHT, mine))
		assertNull(board.mouseClicked(2.0, 150.0, InputConstants.MOUSE_BUTTON_LEFT, mine), "outside the rack")
		assertEquals(jsonObjectOf("column" to 6), board.keyPressed(InputConstants.KEY_7, mine))
		assertNull(board.keyPressed(InputConstants.KEY_4, mine), "full column")
		assertTrue(board.consumesKey(InputConstants.KEY_4, mine))

		val theirs = snapshot(play(3))
		assertNull(board.mouseClicked(column0, 150.0, InputConstants.MOUSE_BUTTON_LEFT, theirs))
		assertNull(board.keyPressed(InputConstants.KEY_1, theirs))
		val pending = snapshot(play(), pending = jsonObjectOf("column" to 2))
		assertNull(board.keyPressed(InputConstants.KEY_1, pending))
	}

	@Test
	fun `arrow keys aim from the centre, skip full columns and Enter drops`() {
		val board = ConnectFourBoard().apply { layout(0, 0, AREA_WIDTH, AREA_HEIGHT) }
		val state = snapshot(play(3, 3, 3, 3, 3, 3))
		assertFalse(board.consumesKey(InputConstants.KEY_RETURN, state), "Enter belongs to buttons until aiming")
		assertNull(board.keyPressed(InputConstants.KEY_RETURN, state))
		assertNull(board.keyPressed(InputConstants.KEY_RIGHT, state))
		assertTrue(board.consumesKey(InputConstants.KEY_RIGHT, state))
		// The full centre column is skipped when aiming starts.
		assertEquals(jsonObjectOf("column" to 2), board.keyPressed(InputConstants.KEY_RETURN, state))
		board.keyPressed(InputConstants.KEY_D, state)
		assertEquals(jsonObjectOf("column" to 4), board.keyPressed(InputConstants.KEY_SPACE, state))
		board.keyPressed(InputConstants.KEY_LEFT, state)
		assertEquals(jsonObjectOf("column" to 2), board.keyPressed(InputConstants.KEY_DOWN, state))
		assertTrue(board.hint(state).contains("Enter"))
		assertFalse(board.consumesKey(InputConstants.KEY_LEFT, snapshot(play(0, 0, 1, 1, 2, 2, 3))), "finished games free the arrows")
	}

	private fun assertNotNullRanks(view: ConnectFourView): IntArray = view.winRank ?: error("expected a win")

	/** Centres of the columns' hit areas along [y], found by probing clicks on an empty board. */
	private fun columnCenters(y: Double): DoubleArray {
		val probe = ConnectFourBoard().apply { layout(0, 0, AREA_WIDTH, AREA_HEIGHT) }
		val open = snapshot(play())
		val first = IntArray(ConnectFourRules.WIDTH) { -1 }
		val last = IntArray(ConnectFourRules.WIDTH)
		for (x in 0 until AREA_WIDTH) {
			val column = probe.mouseClicked(x.toDouble(), y, InputConstants.MOUSE_BUTTON_LEFT, open)?.get("column")?.asInt ?: continue
			if (first[column] < 0) first[column] = x
			last[column] = x
		}
		return DoubleArray(ConnectFourRules.WIDTH) { (first[it] + last[it]) / 2.0 }
	}

	private companion object {
		const val AREA_WIDTH = 460
		const val AREA_HEIGHT = 205
	}
}
