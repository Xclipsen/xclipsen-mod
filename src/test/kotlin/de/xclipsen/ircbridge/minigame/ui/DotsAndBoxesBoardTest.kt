package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchResult
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesBoard
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesCursor
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesLayout
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesView
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesAction
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesGeometry
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesRules
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesState
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Dots and Boxes board reads the view the rules produce and turns pointer and keys into line actions (UI test, not core harness). */
class DotsAndBoxesBoardTest {
	private val geometry4 = requireNotNull(DotsAndBoxesGeometry.of(4))

	private fun play(vararg lines: Int, size: Int = 4): DotsAndBoxesState =
		lines.fold(DotsAndBoxesRules.initialState(DotsAndBoxesRules.options(size), 0, Random(1))) { state, line ->
			DotsAndBoxesRules.apply(state, state.turn, DotsAndBoxesAction(line))
		}

	private fun snapshot(state: DotsAndBoxesState, mySeat: Int = 0, pending: JsonObject? = null): MatchSnapshot {
		val outcome = DotsAndBoxesRules.outcome(state)
		val actors = DotsAndBoxesRules.actors(state)
		return MatchSnapshot(
			gameId = DotsAndBoxesRules.id,
			mode = MatchMode.ONLINE,
			revision = 1L,
			status = if (outcome == null) MatchStatus.ACTIVE else MatchStatus.FINISHED,
			mySeat = mySeat,
			players = listOf(MatchPlayer("Alex", MatchPlayer.KIND_MINECRAFT, true), MatchPlayer("Steve", MatchPlayer.KIND_MINECRAFT, true)),
			view = DotsAndBoxesRules.view(state, mySeat),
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

	/** Seat 0 draws top, bottom and right of box 0 around seat 1's moves; the right side closes it. */
	private val closedBox = play(0, 20, 4, 39, 21)

	/** 200 × 200 fits pitch 42 with a 4 px stroke and a 13 px margin; the first dot's centre is at (16, 16). */
	private fun layout4(): DotsAndBoxesLayout = DotsAndBoxesLayout().also { it.fit(0, 0, 200, 200, geometry4) }

	@Test
	fun `view exposes owners, the newest line, the boxes it closed and the pending line`() {
		val view = DotsAndBoxesView.parse(snapshot(closedBox, pending = jsonObjectOf("line" to 5)))
		assertEquals(4, view.size)
		assertEquals(0, view.lines[21])
		assertEquals(1, view.lines[20])
		assertEquals(0, view.boxes[0])
		assertEquals(-1, view.boxes[1])
		assertEquals(21, view.lastLine)
		assertEquals(1, view.lastClosed)
		assertEquals(5, view.pendingLine)
		assertTrue(!view.isOpen(5) && !view.isOpen(21) && view.isOpen(6))
		assertNull(view.winning)
	}

	@Test
	fun `a line closes a box only when the box's other three sides are drawn`() {
		// Box 1: top 1, bottom 5, left 21, right 22; line 22 is also the left side of the empty box 2.
		val view = DotsAndBoxesView.parse(snapshot(play(1, 21, 5)))
		assertTrue(view.closes(22, 1))
		assertTrue(!view.closes(22, 2), "box 2 has no other side drawn")
		assertTrue(!view.closes(2, 1), "line 2 is not a side of box 1")
	}

	@Test
	fun `a won game highlights exactly the winner's boxes`() {
		val random = Random(7)
		var state = DotsAndBoxesRules.initialState(DotsAndBoxesRules.options(3), 0, random)
		while (DotsAndBoxesRules.outcome(state) == null) {
			state = DotsAndBoxesRules.apply(state, state.turn, DotsAndBoxesRules.legalActions(state, state.turn).random(random))
		}
		val winner = assertNotNull(DotsAndBoxesRules.outcome(state)?.winnerSeat)
		val winning = assertNotNull(DotsAndBoxesView.parse(snapshot(state)).winning)
		assertContentEquals(BooleanArray(9) { state.boxes[it] == winner }, winning)
	}

	@Test
	fun `layout fits the largest pitch and centres the dots`() {
		val layout = layout4()
		assertEquals(42, layout.pitch)
		assertEquals(4, layout.stroke)
		assertEquals(13, layout.margin)
		assertEquals(14, layout.left)
		assertEquals(14, layout.top)
		assertEquals(1, layout.frameLeft)
		assertEquals(199, layout.frameRight)
	}

	@Test
	fun `the pointer picks the nearest open side of the box under it`() {
		val layout = layout4()
		val empty = DotsAndBoxesView.parse(snapshot(play()))
		assertEquals(0, layout.lineAt(37.0, 21.0, empty), "near the top of box 0")
		assertEquals(21, layout.lineAt(53.0, 37.0, empty), "near the right of box 0")
		assertEquals(20, layout.lineAt(8.0, 37.0, empty), "in the margin left of box 0")
		assertEquals(-1, layout.lineAt(0.0, 37.0, empty), "beyond the margin")
		val threeSides = DotsAndBoxesView.parse(snapshot(play(0, 20, 4)))
		assertEquals(21, layout.lineAt(30.0, 37.0, threeSides), "anywhere in a box with three sides closes it")
		assertEquals(-1, layout.lineAt(37.0, 16.5, threeSides), "right on a drawn line")
		val closed = DotsAndBoxesView.parse(snapshot(closedBox))
		assertEquals(-1, layout.lineAt(37.0, 37.0, closed), "inside a finished box")
	}

	@Test
	fun `the cursor moves between parallel lines and rotation round-trips`() {
		val cursor = DotsAndBoxesCursor()
		cursor.ensureOn(geometry4)
		assertEquals(9, cursor.line)
		cursor.move(geometry4, -1, 0)
		cursor.move(geometry4, -1, 0)
		assertEquals(8, cursor.line, "stops at the border")
		cursor.rotate(geometry4)
		assertEquals(30, cursor.line, "pivots down around its left dot")
		cursor.rotate(geometry4)
		assertEquals(8, cursor.line)
		cursor.place(19)
		cursor.rotate(geometry4)
		assertEquals(38, cursor.line, "the bottom border turns upwards")
		cursor.rotate(geometry4)
		assertEquals(19, cursor.line, "and turns back to where it started")
		cursor.place(38)
		cursor.rotate(geometry4)
		assertEquals(15, cursor.line)
	}

	@Test
	fun `clicks and keys become line actions only when you may act`() {
		val board = DotsAndBoxesBoard(screen = { null }).also { it.layout(0, 0, 200, 200) }
		val mine = snapshot(play())
		board.onSnapshotChanged(null, mine)
		assertEquals(jsonObjectOf("line" to 0), board.mouseClicked(37.0, 21.0, InputConstants.MOUSE_BUTTON_LEFT, mine))
		assertNull(board.mouseClicked(37.0, 21.0, InputConstants.MOUSE_BUTTON_RIGHT, mine))
		assertNull(board.mouseClicked(37.0, 21.0, InputConstants.MOUSE_BUTTON_LEFT, snapshot(play(), mySeat = 1)))
		assertNull(board.mouseClicked(37.0, 21.0, InputConstants.MOUSE_BUTTON_LEFT, snapshot(play(), pending = jsonObjectOf("line" to 0))))

		assertEquals(false, board.consumesKey(InputConstants.KEY_RETURN, mine), "Enter stays with the buttons until the cursor is out")
		assertNull(board.keyPressed(InputConstants.KEY_RIGHT, mine), "the first key only shows the cursor")
		assertEquals(jsonObjectOf("line" to 9), board.keyPressed(InputConstants.KEY_RETURN, mine))
		assertNull(board.keyPressed(InputConstants.KEY_D, mine))
		assertEquals(jsonObjectOf("line" to 10), board.keyPressed(InputConstants.KEY_SPACE, mine))
		assertTrue(board.consumesKey(InputConstants.KEY_RETURN, mine) && board.consumesKey(InputConstants.KEY_R, mine))

		// While the cursor is out, Enter stays with the board during the opponent's turn too (no stray footer button press).
		val theirs = snapshot(play(), mySeat = 1)
		assertNull(board.keyPressed(InputConstants.KEY_RETURN, theirs))
		assertTrue(board.consumesKey(InputConstants.KEY_RETURN, theirs))
		assertEquals(false, board.consumesKey(InputConstants.KEY_RETURN, snapshot(play(*IntArray(40) { it }))), "a finished game frees Enter")
	}

	@Test
	fun `the hint says when you closed a box and draw again`() {
		val board = DotsAndBoxesBoard(screen = { null })
		assertEquals("box closed, draw again", board.hint(snapshot(closedBox)))
		assertEquals("click between two dots", board.hint(snapshot(play(0))))
	}
}
