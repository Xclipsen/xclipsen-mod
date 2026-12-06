package de.xclipsen.ircbridge.minigame.client

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.core.GameAi
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsAction
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsRules
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsState
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice
import de.xclipsen.ircbridge.minigame.games.tictactoe.logic.TicTacToeAction
import de.xclipsen.ircbridge.minigame.games.tictactoe.logic.TicTacToeAi
import de.xclipsen.ircbridge.minigame.games.tictactoe.logic.TicTacToeRules
import de.xclipsen.ircbridge.minigame.games.tictactoe.logic.TicTacToeState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalMatchTest {
	/** Queues tasks until the test runs them, standing in for both the AI thread and the client thread. */
	private class ManualQueue : Executor, AiTaskRunner {
		val tasks = ArrayDeque<Runnable>()
		var accept = true

		override fun execute(command: Runnable) {
			tasks.addLast(command)
		}

		override fun submit(task: Runnable): Boolean {
			if (!accept) return false
			tasks.addLast(task)
			return true
		}

		fun runAll() {
			while (tasks.isNotEmpty()) tasks.removeFirst().run()
		}
	}

	private class Recorder : LocalMatch.Listener {
		val changes = mutableListOf<MatchSnapshot>()
		val finished = mutableListOf<MatchResult>()
		var closed = 0

		override fun onChanged(match: LocalMatch<*, *>, previous: MatchSnapshot, current: MatchSnapshot) {
			changes += current
		}

		override fun onFinished(match: LocalMatch<*, *>, result: MatchResult) {
			finished += result
		}

		override fun onClosed(match: LocalMatch<*, *>) {
			closed++
		}
	}

	/** Always takes the lowest free cell, so games are predictable. */
	private object LowestCellAi : GameAi<TicTacToeState, TicTacToeAction> {
		override fun chooseAction(state: TicTacToeState, seat: Int, difficulty: Difficulty, random: Random, budget: AiBudget): TicTacToeAction =
			TicTacToeAction(state.board.indexOf(-1))
	}

	private val ai = ManualQueue()
	private val client = ManualQueue()
	private val recorder = Recorder()

	private fun newMatch(
		gameAi: GameAi<TicTacToeState, TicTacToeAction> = LowestCellAi,
		timing: LocalMatch.Timing = LocalMatch.Timing(minThinkingMillis = 0L),
	) = LocalMatch(
		gameId = "tictactoe",
		rules = TicTacToeRules,
		ai = gameAi,
		difficulty = Difficulty.NORMAL,
		options = JsonObject(),
		players = listOf(MatchPlayer("Steve", MatchPlayer.KIND_MINECRAFT, true), MatchPlayer("Computer", MatchPlayer.KIND_COMPUTER, true)),
		aiRunner = ai,
		clientExecutor = client,
		listener = recorder,
		timing = timing,
		seed = 42L,
	).also { it.start() }

	private fun cell(index: Int) = JsonObject().apply { addProperty("cell", index) }

	/** Lets the queued computer move run on the "AI thread" and then be applied on the "client thread". */
	private fun computerMoves() {
		ai.runAll()
		client.runAll()
	}

	private fun MatchSnapshot.board(): List<String> = view.getAsJsonArray("board").map { it.asString }

	@Test
	fun playerStartsAndTheComputerAnswersThroughTheQueues() {
		val match = newMatch()
		val start = match.snapshot
		assertEquals(MatchMode.COMPUTER, start.mode)
		assertEquals(Difficulty.NORMAL, start.difficulty)
		assertTrue(start.isMyTurn)
		assertTrue(start.canAct)
		assertFalse(start.thinking)
		assertEquals(1, start.round)

		match.submit(cell(4))
		val thinking = match.snapshot
		assertEquals(1L, thinking.revision)
		assertTrue(thinking.thinking)
		assertFalse(thinking.canAct)
		assertEquals(1, ai.tasks.size, "the computer move runs on the AI worker")
		assertEquals(4, thinking.lastAction?.get("cell")?.asInt)
		assertEquals(0, thinking.lastActionSeat)

		ai.runAll()
		assertEquals(1L, match.snapshot.revision, "AI results are only applied on the client thread")
		client.runAll()
		val answered = match.snapshot
		assertEquals(2L, answered.revision)
		assertFalse(answered.thinking)
		assertTrue(answered.canAct)
		assertEquals(1, answered.lastActionSeat)
		assertEquals(0, answered.lastAction?.get("cell")?.asInt)
		assertEquals(listOf("O", "", "", "", "X", "", "", "", ""), answered.board())
	}

	@Test
	fun invalidActionsOnlyShowANotice() {
		val match = newMatch()
		match.submit(cell(9))
		assertEquals(0L, match.snapshot.revision)
		assertNotNull(match.snapshot.notice)
		match.submit(JsonObject().apply { addProperty("cell", 1); addProperty("extra", true) })
		assertEquals(0L, match.snapshot.revision)

		match.submit(cell(4))
		match.submit(cell(0))
		assertEquals(1L, match.snapshot.revision, "the player cannot act while the computer thinks")
		assertTrue(match.snapshot.notice?.error == true)
		computerMoves()
		match.submit(cell(4))
		assertEquals(2L, match.snapshot.revision, "an occupied cell is rejected")
	}

	@Test
	fun finishedGameIsReportedOnceWithTheOutcome() {
		val match = newMatch()
		// The computer takes the lowest free cells (0, 1) while the player completes the row 3-4-5.
		match.submit(cell(3))
		computerMoves() // computer 0
		match.submit(cell(4))
		computerMoves() // computer 1
		match.submit(cell(5)) // row 3-4-5
		val done = match.snapshot
		assertEquals(MatchStatus.FINISHED, done.status)
		assertEquals(SeatOutcome.WON, done.myOutcome)
		assertEquals(MatchResult.REASON_WIN, done.result?.reason)
		assertNotNull(done.result?.highlight)
		assertFalse(done.thinking)
		assertEquals(listOf(SeatOutcome.WON), recorder.finished.map { it.outcomeFor(LocalMatch.HUMAN_SEAT) })
		assertTrue(ai.tasks.isEmpty())
	}

	@Test
	fun resignDropsTheComputerMoveInFlight() {
		val match = newMatch()
		match.submit(cell(4))
		match.resign()
		assertEquals(MatchStatus.FINISHED, match.snapshot.status)
		assertEquals(SeatOutcome.LOST, match.snapshot.myOutcome)
		assertEquals(MatchResult.REASON_RESIGN, match.snapshot.result?.reason)
		val revision = match.snapshot.revision
		computerMoves()
		assertEquals(revision, match.snapshot.revision, "a stale AI result must be dropped")
		assertEquals(1, recorder.finished.size)
	}

	@Test
	fun rematchAlternatesTheStartingSeat() {
		val match = newMatch()
		match.rematch()
		assertNotNull(match.snapshot.notice, "no rematch while the game runs")
		assertEquals(1, match.snapshot.round)

		match.resign()
		match.rematch()
		val second = match.snapshot
		assertEquals(MatchStatus.ACTIVE, second.status)
		assertEquals(2, second.round)
		assertNull(second.result)
		assertTrue(second.thinking, "the computer starts the second game")
		assertFalse(second.canAct)
		computerMoves()
		assertTrue(match.snapshot.canAct)
		assertEquals("X", match.snapshot.board()[0], "the starting seat plays X")

		match.resign()
		match.rematch()
		assertEquals(3, match.snapshot.round)
		assertTrue(match.snapshot.canAct, "the player starts the third game")
		assertFalse(match.snapshot.thinking)
	}

	@Test
	fun staleResultOfThePreviousGameIsIgnoredAfterARematch() {
		val match = newMatch()
		match.resign()
		match.rematch() // computer to move in round 2, task queued
		val queued = ai.tasks.removeFirst()
		match.resign()
		match.rematch() // round 3, player to move
		queued.run()
		client.runAll()
		assertEquals(3, match.snapshot.round)
		assertTrue(match.snapshot.board().all { it.isEmpty() }, "the old computer move must not land in the new game")
	}

	@Test
	fun queuedTaskOfAnEndedGameDoesNotRunTheComputer() {
		var calls = 0
		val counting = object : GameAi<TicTacToeState, TicTacToeAction> {
			override fun chooseAction(state: TicTacToeState, seat: Int, difficulty: Difficulty, random: Random, budget: AiBudget): TicTacToeAction {
				calls++
				return LowestCellAi.chooseAction(state, seat, difficulty, random, budget)
			}
		}
		val match = newMatch(gameAi = counting)
		match.submit(cell(4)) // round 1: the computer's answer is queued
		match.resign()
		match.rematch() // round 2: the computer starts, a second task is queued
		assertEquals(2, ai.tasks.size)
		ai.tasks.removeFirst().run()
		assertEquals(0, calls, "the stale task must not search")
		assertTrue(client.tasks.isEmpty(), "the stale task must not post a result")
		computerMoves()
		assertEquals(1, calls)
		assertEquals("X", match.snapshot.board()[0], "the current game gets its computer move")
	}

	@Test
	fun resignCancelsARunningSearchOnTheWorker() {
		val worker = AiWorker()
		val searching = CountDownLatch(1)
		val returned = CountDownLatch(1)
		// Searches until its budget expires; the budget itself never runs out, only cancelling can stop it.
		val endless = object : GameAi<TicTacToeState, TicTacToeAction> {
			override fun chooseAction(state: TicTacToeState, seat: Int, difficulty: Difficulty, random: Random, budget: AiBudget): TicTacToeAction {
				searching.countDown()
				while (!budget.expired()) Thread.onSpinWait()
				returned.countDown()
				return LowestCellAi.chooseAction(state, seat, difficulty, random, budget)
			}
		}
		try {
			val match = LocalMatch(
				gameId = "tictactoe",
				rules = TicTacToeRules,
				ai = endless,
				difficulty = Difficulty.HARD,
				options = JsonObject(),
				players = listOf(MatchPlayer("Steve", MatchPlayer.KIND_MINECRAFT, true), MatchPlayer("Computer", MatchPlayer.KIND_COMPUTER, true)),
				aiRunner = worker,
				clientExecutor = client,
				listener = recorder,
				timing = LocalMatch.Timing(minThinkingMillis = 10_000L, budget = { AiBudget.unlimited() }),
				seed = 7L,
			).also { it.start() }
			match.submit(cell(4))
			assertTrue(searching.await(5, TimeUnit.SECONDS), "the search started")
			val revision = match.snapshot.revision
			match.resign()
			assertTrue(returned.await(5, TimeUnit.SECONDS), "the search stopped after the resign")
			// The worker is single threaded: once this marker ran, the cancelled task (and its thinking delay) is over.
			val drained = CountDownLatch(1)
			assertTrue(worker.submit { drained.countDown() })
			assertTrue(drained.await(2, TimeUnit.SECONDS), "the long thinking delay was skipped")
			assertTrue(client.tasks.isEmpty(), "nothing was posted for the ended game")
			assertEquals(revision, match.snapshot.revision)
		} finally {
			worker.shutdown()
		}
	}

	@Test
	fun simultaneousPhaseShowsTheTurnNotThinking() {
		val alwaysRock = object : GameAi<RockPaperScissorsState, RockPaperScissorsAction> {
			override fun chooseAction(state: RockPaperScissorsState, seat: Int, difficulty: Difficulty, random: Random, budget: AiBudget) =
				RockPaperScissorsAction(RpsChoice.ROCK)
		}
		val match = LocalMatch(
			gameId = "rps",
			rules = RockPaperScissorsRules,
			ai = alwaysRock,
			difficulty = Difficulty.NORMAL,
			options = RockPaperScissorsRules.options(3),
			players = listOf(MatchPlayer("Steve", MatchPlayer.KIND_MINECRAFT, true), MatchPlayer("Computer", MatchPlayer.KIND_COMPUTER, true)),
			aiRunner = ai,
			clientExecutor = client,
			listener = recorder,
			timing = LocalMatch.Timing(minThinkingMillis = 0L),
			seed = 3L,
		).also { it.start() }
		assertEquals(1, ai.tasks.size, "the computer decides at once")
		assertTrue(match.snapshot.canAct)
		assertFalse(match.snapshot.thinking, "the player may choose while the computer decides")

		match.submit(JsonObject().apply { addProperty("choice", "paper") })
		assertTrue(match.snapshot.thinking, "now the player waits for the computer")
		assertFalse(match.snapshot.canAct)

		computerMoves()
		val next = match.snapshot
		assertEquals(listOf(1, 0), next.view.getAsJsonArray("scores").map { it.asInt })
		assertTrue(next.canAct)
		assertFalse(next.thinking, "the next round starts with the player's turn")
	}

	@Test
	fun closeCancelsWithoutAResult() {
		val match = newMatch()
		match.submit(cell(4))
		match.close()
		assertTrue(match.closed)
		assertEquals(MatchStatus.CANCELLED, match.snapshot.status)
		assertEquals(1, recorder.closed)
		assertTrue(recorder.finished.isEmpty())
		computerMoves()
		match.submit(cell(0))
		assertEquals(1L, match.snapshot.revision)
		match.close()
		assertEquals(1, recorder.closed)
	}

	@Test
	fun rejectedAiTaskFallsBackToARandomLegalMove() {
		ai.accept = false
		val match = newMatch()
		match.submit(cell(4))
		val after = match.snapshot
		assertEquals(2L, after.revision, "the computer moved immediately")
		assertTrue(after.canAct)
		assertEquals(2, after.board().count { it.isNotEmpty() })
	}

	@Test
	fun realAiPlaysOnlyLegalMovesToTheEnd() {
		repeat(5) { game ->
			val match = newMatch(gameAi = TicTacToeAi)
			var guard = 0
			while (match.snapshot.status == MatchStatus.ACTIVE && guard++ < 20) {
				if (match.snapshot.canAct) {
					val free = match.snapshot.board().indexOfFirst { it.isEmpty() }
					match.submit(cell(free))
				}
				computerMoves()
				assertNull(match.snapshot.notice, "game $game: no move may be rejected")
			}
			assertEquals(MatchStatus.FINISHED, match.snapshot.status)
		}
	}

	@Test
	fun computerWaitsAtLeastTheMinimumThinkingTime() {
		val match = newMatch(timing = LocalMatch.Timing(minThinkingMillis = 60L))
		match.submit(cell(4))
		val started = System.nanoTime()
		ai.runAll()
		val elapsedMillis = (System.nanoTime() - started) / 1_000_000L
		assertTrue(elapsedMillis >= 55L, "thinking took only $elapsedMillis ms")
		client.runAll()
		assertEquals(2L, match.snapshot.revision)
	}

	@Test
	fun aiWorkerUsesOneBoundedDaemonThread() {
		val worker = AiWorker(queueCapacity = 2)
		val release = CountDownLatch(1)
		val running = CountDownLatch(1)
		var threadName = ""
		var daemon = false
		try {
			assertTrue(worker.submit {
				threadName = Thread.currentThread().name
				daemon = Thread.currentThread().isDaemon
				running.countDown()
				try {
					release.await(5, TimeUnit.SECONDS)
				} catch (_: InterruptedException) {
					// shutdown() interrupts the running task.
				}
			})
			assertTrue(running.await(5, TimeUnit.SECONDS))
			assertTrue(worker.submit {})
			assertTrue(worker.submit {})
			assertFalse(worker.submit {}, "a full queue rejects instead of blocking")
			assertEquals(2, worker.queuedTasks)
		} finally {
			release.countDown()
			worker.shutdown()
		}
		assertEquals(AiWorker.THREAD_NAME, threadName)
		assertTrue(daemon)
	}
}
