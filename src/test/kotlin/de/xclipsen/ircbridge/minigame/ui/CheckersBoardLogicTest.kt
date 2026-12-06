package de.xclipsen.ircbridge.minigame.ui

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.minigame.client.LocalMatch
import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.core.jsonObjectOf
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersGame
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersMoveAnimation
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersMoveInput
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersView
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersAction
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersRules
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersState
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The Checkers board's pure parts: view parsing, multi-step move entry and move animation timing (UI test, not core harness). */
class CheckersBoardLogicTest {
	private fun board(vararg pieces: Pair<Int, Int>): List<Int> = MutableList(CheckersRules.CELLS) { CheckersRules.EMPTY }.also { cells ->
		pieces.forEach { (square, piece) -> cells[square] = piece }
	}

	private fun legal(board: List<Int>, seat: Int): Array<IntArray> =
		CheckersRules.legalPaths(board, seat).map { it.toIntArray() }.toTypedArray()

	private fun input(paths: Array<IntArray>) = CheckersMoveInput().also { it.update(paths) }

	private fun opening(): CheckersState = CheckersRules.initialState(JsonObject(), 0, Random(1))

	private fun snapshot(state: CheckersState, mySeat: Int = 0, pending: JsonObject? = null): MatchSnapshot {
		val actors = CheckersRules.actors(state)
		return MatchSnapshot(
			gameId = CheckersRules.id,
			mode = MatchMode.ONLINE,
			revision = 1L,
			status = if (actors.isEmpty()) MatchStatus.FINISHED else MatchStatus.ACTIVE,
			mySeat = mySeat,
			players = listOf(MatchPlayer("Alex", MatchPlayer.KIND_MINECRAFT, true), MatchPlayer("Steve", MatchPlayer.KIND_MINECRAFT, true)),
			view = CheckersRules.view(state, mySeat),
			actors = actors,
			canAct = pending == null && mySeat in actors,
			pendingAction = pending,
			result = null,
			turnDeadlineMillis = null,
			lastAction = null,
			lastActionSeat = null,
			round = 1,
			rematchVotes = emptyList(),
			difficulty = null,
			opponentLeft = false,
		)
	}

	// Seat 0 man on 42 with enemies on 33, 35, 19 and 21: paths [42,24], [42,28,10] and [42,28,14].
	private val branching = board(42 to 0, 33 to 1, 35 to 1, 19 to 1, 21 to 1)

	@Test
	fun parsesTheRulesViewWithCapturesAndThePendingMove() {
		val state = CheckersState(board(42 to 0, 33 to 1, 35 to 1, 19 to 1, 21 to 1, 7 to 1), 0, 0, 12, listOf(14, 21))
		val pending = jsonObjectOf("path" to listOf(42, 28, 14))
		val view = CheckersView.parse(snapshot(state, pending = pending))
		assertContentEquals(state.board.toIntArray(), view.board)
		assertEquals(3, view.legal.size)
		assertTrue(view.captureRequired)
		assertContentEquals(intArrayOf(14, 21), view.lastPath)
		assertContentEquals(IntArray(0), view.lastJumped)
		assertContentEquals(intArrayOf(42, 28, 14), view.pendingPath)
		assertEquals(12, view.quietPlies)
		assertContentEquals(intArrayOf(1, 5), view.pieceCounts)

		val quiet = CheckersView.parse(snapshot(opening()))
		assertFalse(quiet.captureRequired)
		assertNull(quiet.lastPath)
		assertNull(quiet.pendingPath)
	}

	@Test
	fun derivesJumpedSquaresAndScoresFromTheLastMove() {
		val before = CheckersState(board(49 to 0, 42 to 1, 28 to 1, 7 to 1), 0, 0, 3, null)
		val after = CheckersRules.apply(before, 0, CheckersAction(listOf(49, 35, 21)))
		val snapshot = snapshot(after, mySeat = 1)
		val view = CheckersView.of(snapshot)
		assertContentEquals(intArrayOf(42, 28), view.lastJumped)
		assertContentEquals(CheckersRules.jumpedSquares(listOf(49, 35, 21)).toIntArray(), view.lastJumped)
		// Both sides started with twelve, so the scores count captures from the pieces left.
		assertContentEquals(intArrayOf(11, 11), CheckersGame.scores(snapshot))
		assertSame(view, CheckersView.of(snapshot), "parsed once per snapshot")
	}

	@Test
	fun malformedViewsDegradeToEmptyValues() {
		val view = JsonParser.parseString("""{"turn":0,"board":[0,"x",9],"legal":[[1],[40,99],"bad",[40,33]],"lastPath":7,"quietPlies":99}""").asJsonObject
		val parsed = CheckersView.parse(snapshot(opening()).copy(view = view, pendingAction = jsonObjectOf("path" to "40,33")))
		assertEquals(0, parsed.board[0])
		assertEquals(CheckersRules.EMPTY, parsed.board[1])
		assertEquals(CheckersRules.EMPTY, parsed.board[2])
		assertEquals(listOf(listOf(40, 33)), parsed.legal.map { it.toList() })
		assertNull(parsed.lastPath)
		assertNull(parsed.pendingPath)
		assertEquals(CheckersRules.QUIET_PLY_LIMIT, parsed.quietPlies)
	}

	@Test
	fun openingStepNeedsPieceThenTarget() {
		val input = input(legal(opening().board, 0))
		assertTrue(input.isMovable(42))
		assertFalse(input.isMovable(41))
		assertFalse(input.isMovable(-1))
		assertFalse(input.isMovable(CheckersRules.CELLS))
		assertNull(input.click(42))
		assertEquals(42, input.piece)
		assertTrue(input.isTarget(33) && input.isTarget(35))
		assertContentEquals(intArrayOf(42, 35), input.preview(35))
		assertNull(input.preview(36))
		assertContentEquals(intArrayOf(42, 35), input.click(35))
		assertEquals(0, input.size)
	}

	@Test
	fun clicksOutsideOrOnBlockedPiecesSelectNothing() {
		val input = input(legal(opening().board, 0))
		assertNull(input.click(57))
		assertEquals(0, input.size)
		input.click(42)
		assertNull(input.click(-1))
		assertEquals(0, input.size)
	}

	@Test
	fun branchingJumpIsEnteredLandingByLanding() {
		val paths = legal(branching, 0)
		assertEquals(3, paths.size)
		val input = input(paths)
		input.click(42)
		assertTrue(input.isTarget(24) && input.isTarget(28))
		assertFalse(input.isTarget(10))
		assertContentEquals(intArrayOf(42, 28), input.preview(28))
		assertNull(input.click(28))
		assertEquals(2, input.size)
		assertTrue(input.isTarget(10) && input.isTarget(14))
		assertContentEquals(intArrayOf(42, 28, 14), input.click(14))
	}

	@Test
	fun finalSquareAndForcedRestShortcuts() {
		val input = input(legal(branching, 0))
		input.click(42)
		assertContentEquals(intArrayOf(42, 28, 10), input.preview(10))
		assertContentEquals(intArrayOf(42, 28, 10), input.click(10))
		input.click(42)
		assertContentEquals(intArrayOf(42, 24), input.click(24))

		val forced = input(legal(board(42 to 0, 33 to 1, 35 to 1, 19 to 1), 0))
		forced.click(42)
		assertContentEquals(intArrayOf(42, 28, 10), forced.preview(28))
		assertContentEquals(intArrayOf(42, 28, 10), forced.click(28))
	}

	@Test
	fun stepsBackTogglesAndSwitchesPieces() {
		val input = input(legal(opening().board, 0))
		input.click(42)
		assertNull(input.click(42))
		assertEquals(0, input.size)
		input.click(42)
		assertNull(input.click(44))
		assertEquals(44, input.piece)
		assertNull(input.click(0))
		assertEquals(0, input.size)
		input.click(42)
		assertTrue(input.back())
		assertFalse(input.back())

		val jump = input(legal(branching, 0))
		jump.click(42)
		jump.click(28)
		assertNull(jump.click(28))
		assertEquals(1, jump.size)
		jump.click(28)
		assertNull(jump.click(42), "clicking the piece mid-jump starts over")
		assertEquals(1, jump.size)
	}

	@Test
	fun ambiguousEndSquareAsksForTheRoute() {
		val input = input(arrayOf(intArrayOf(42, 24, 10), intArrayOf(42, 28, 10)))
		input.click(42)
		assertNull(input.preview(10))
		assertNull(input.click(10))
		assertTrue(input.ambiguous)
		assertEquals(1, input.size)
		assertContentEquals(intArrayOf(42, 28, 10), input.click(28))
		assertFalse(input.ambiguous)
	}

	@Test
	fun kingLoopBackToItsOwnSquare() {
		val paths = legal(board(42 to 2, 33 to 1, 35 to 1, 17 to 1, 19 to 1), 0)
		assertTrue(paths.any { it.first() == 42 && it.last() == 42 }, paths.joinToString { it.contentToString() })
		val input = input(paths)
		input.click(42)
		assertContentEquals(paths.first { it[1] == 28 }, input.click(28))
	}

	@Test
	fun samePathsKeepTheSelectionNewPathsClearIt() {
		val paths = legal(branching, 0)
		val input = input(paths)
		input.click(42)
		val version = input.version
		input.update(paths.map { it.copyOf() }.toTypedArray())
		assertEquals(1, input.size)
		assertEquals(version, input.version)
		input.update(CheckersMoveInput.NO_PATHS)
		assertEquals(0, input.size)
		assertFalse(input.isMovable(42))
		assertNull(input.click(42))
	}

	@Test
	fun everyLegalPathCanBeClickedInRandomPositions() {
		val random = Random(7)
		repeat(200) {
			var state = CheckersRules.initialState(JsonObject(), random.nextInt(2), random)
			repeat(random.nextInt(60)) {
				if (CheckersRules.outcome(state) == null) state = CheckersRules.apply(state, state.turn, CheckersRules.legalActions(state, state.turn).random(random))
			}
			if (CheckersRules.outcome(state) != null) return@repeat
			val paths = legal(state.board, state.turn)
			for (path in paths) {
				val input = input(paths)
				var result: IntArray? = null
				for (square in path) {
					result = input.click(square)
					if (result != null) break
				}
				// Clicking each landing in order may complete a forced rest early, but never a different path.
				assertContentEquals(path, assertNotNull(result, "path ${path.contentToString()} not enterable"))
			}
		}
	}

	@Test
	fun doubleJumpHopsAndFadesCapturesInOrder() {
		val segment = XclipsenMotion.STANDARD_MILLIS
		val animation = CheckersMoveAnimation()
		animation.start(intArrayOf(42, 28, 10), 0, intArrayOf(35, 19), intArrayOf(1, 1), crowned = false, nowMillis = 1_000L)
		assertTrue(animation.travelling(1_000L))
		assertEquals(0, animation.segment(1_000L + segment / 2))
		assertEquals(1, animation.segment(1_000L + segment + 1))
		assertEquals(1f, animation.captureVisibility(0, 1_000L + segment / 4))
		assertEquals(0f, animation.captureVisibility(0, 1_000L + segment / 2 + XclipsenMotion.FAST_MILLIS))
		assertEquals(1f, animation.captureVisibility(1, 1_000L + segment))
		assertFalse(animation.travelling(1_000L + 2 * segment))
		assertEquals(1_000L + 2 * segment, animation.arrivalMillis())
		assertTrue(animation.running(1_000L + 2 * segment))
		assertFalse(animation.running(1_000L + 3 * segment + 1))
		assertEquals(-1, animation.destination)
	}

	@Test
	fun ownMultiJumpArrivesBeforeTheComputerCanReply() {
		val animation = CheckersMoveAnimation()
		val path = intArrayOf(56, 42, 28, 14)
		animation.start(path, 0, intArrayOf(49, 35, 21), intArrayOf(1, 1, 1), crowned = false, nowMillis = 1_000L, ownMove = true)
		assertTrue(animation.arrivalMillis() - 1_000L < LocalMatch.MIN_THINKING_MILLIS)
		animation.start(path, 1, intArrayOf(49, 35, 21), intArrayOf(0, 0, 0), crowned = false, nowMillis = 1_000L)
		assertEquals(1_000L + 3 * XclipsenMotion.STANDARD_MILLIS, animation.arrivalMillis())
		animation.start(intArrayOf(42, 33), 0, IntArray(0), IntArray(0), crowned = false, nowMillis = 1_000L, ownMove = true)
		assertEquals(1_000L + XclipsenMotion.STANDARD_MILLIS, animation.arrivalMillis(), "single steps keep the standard pace")
	}

	@Test
	fun crownPopsAfterArrival() {
		val segment = XclipsenMotion.STANDARD_MILLIS
		val animation = CheckersMoveAnimation()
		animation.start(intArrayOf(17, 8), 0, IntArray(0), IntArray(0), crowned = true, nowMillis = 1_000L)
		assertEquals(0f, animation.crownScale(1_000L + segment / 2))
		assertEquals(1f, animation.crownScale(1_000L + segment * 2 + 1))
		assertEquals(8, animation.destination)
	}
}
