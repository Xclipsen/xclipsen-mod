package de.xclipsen.ircbridge.minigame.client

import com.google.gson.JsonObject
import de.xclipsen.ircbridge.minigame.core.AiBudget
import de.xclipsen.ircbridge.minigame.core.Difficulty
import de.xclipsen.ircbridge.minigame.core.GameAi
import de.xclipsen.ircbridge.minigame.core.GameErrors
import de.xclipsen.ircbridge.minigame.core.GameRules
import de.xclipsen.ircbridge.minigame.core.check
import org.slf4j.LoggerFactory
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import kotlin.random.Random

/**
 * A game against the computer. The rules run on the client thread (they are cheap); the AI runs on [aiRunner]
 * and its move is applied through [clientExecutor]. [generation] invalidates AI work of an earlier game: a queued
 * task of an old game does nothing, a running search is cancelled through its budget, the thinking delay is cut
 * short, and a result that still arrives after a resign, rematch or close is dropped. The player is always seat 0;
 * every rematch swaps the starting seat. All public methods must be called on the client thread.
 */
class LocalMatch<S : Any, A : Any>(
	val gameId: String,
	private val rules: GameRules<S, A>,
	private val ai: GameAi<S, A>,
	val difficulty: Difficulty,
	private val options: JsonObject,
	private val players: List<MatchPlayer>,
	private val aiRunner: AiTaskRunner,
	private val clientExecutor: Executor,
	private val listener: Listener,
	private val timing: Timing = Timing(),
	seed: Long = System.nanoTime(),
) : MatchHandle {
	interface Listener {
		fun onChanged(match: LocalMatch<*, *>, previous: MatchSnapshot, current: MatchSnapshot)

		fun onFinished(match: LocalMatch<*, *>, result: MatchResult) {}

		fun onClosed(match: LocalMatch<*, *>) {}
	}

	/** [minThinkingMillis] keeps instant computer moves readable; tests set it to 0. */
	data class Timing(
		val minThinkingMillis: Long = MIN_THINKING_MILLIS,
		val clock: () -> Long = System::currentTimeMillis,
		val budget: (Difficulty) -> AiBudget = AiBudget::of,
	)

	// Separate generators: the rules one is only used on the client thread, the AI one only on the worker.
	private val rulesRandom = Random(seed)
	private val aiRandom = Random(seed xor AI_SEED_SALT)

	private var startingSeat = HUMAN_SEAT
	private var round = 1
	private var state: S = rules.initialState(options, startingSeat, rulesRandom)
	private var revision = 0L
	private var status = MatchStatus.ACTIVE
	private var result: MatchResult? = null
	private var lastAction: JsonObject? = null
	private var lastActionSeat: Int? = null
	private var notice: MatchNotice? = null
	// Written only on the client thread; the AI worker reads it to abandon work of an earlier game.
	@Volatile
	private var generation = 0L
	private var aiInFlight = false
	private var started = false
	var closed: Boolean = false
		private set

	override var snapshot: MatchSnapshot = buildSnapshot()
		private set

	/** Lets the computer move if it starts; call once after the match was registered. */
	fun start() {
		if (started || closed) return
		started = true
		afterStateChange()
	}

	override fun submit(action: JsonObject) {
		if (closed) return
		val error = if (status != MatchStatus.ACTIVE) GameErrors.GAME_OVER else rules.check(state, HUMAN_SEAT, action)
		val parsed = if (error == null) rules.actionFromJson(action) else null
		if (parsed == null) {
			setNotice(GameErrors.describe(error ?: GameErrors.INVALID_ACTION))
			return
		}
		applyAction(HUMAN_SEAT, parsed, public = true)
	}

	override fun resign() {
		if (closed || status != MatchStatus.ACTIVE) return
		finish(MatchResult(COMPUTER_SEAT, false, MatchResult.REASON_RESIGN))
	}

	override fun rematch() {
		if (closed) return
		if (status == MatchStatus.ACTIVE) {
			setNotice("Finish or resign the current game first.")
			return
		}
		generation++
		aiInFlight = false
		startingSeat = 1 - startingSeat
		round++
		state = rules.initialState(options, startingSeat, rulesRandom)
		revision++
		status = MatchStatus.ACTIVE
		result = null
		lastAction = null
		lastActionSeat = null
		notice = null
		afterStateChange()
	}

	override fun close() {
		if (closed) return
		closed = true
		generation++
		aiInFlight = false
		if (status == MatchStatus.ACTIVE) status = MatchStatus.CANCELLED
		publish()
		listener.onClosed(this)
	}

	private fun applyAction(seat: Int, action: A, public: Boolean) {
		try {
			state = rules.apply(state, seat, action)
		} catch (exception: RuntimeException) {
			LOGGER.error("Minigame {} failed to apply an action; the game was cancelled.", gameId, exception)
			generation++
			aiInFlight = false
			status = MatchStatus.CANCELLED
			notice = MatchNotice("Something went wrong in this game.", true, timing.clock())
			publish()
			return
		}
		revision++
		lastAction = if (public) rules.actionToJson(action) else null
		lastActionSeat = if (public) seat else null
		notice = null
		afterStateChange()
	}

	private fun afterStateChange() {
		val outcome = rules.outcome(state)
		if (outcome != null) {
			finish(MatchResult(outcome.winnerSeat, outcome.draw, outcome.reason, outcome.highlight))
			return
		}
		val computerToMove = COMPUTER_SEAT in rules.actors(state) && !aiInFlight
		if (computerToMove) aiInFlight = true
		publish()
		if (computerToMove) requestComputerMove()
	}

	private fun finish(matchResult: MatchResult) {
		generation++
		aiInFlight = false
		status = MatchStatus.FINISHED
		result = matchResult
		publish()
		listener.onFinished(this, matchResult)
	}

	private fun requestComputerMove() {
		val requestGeneration = generation
		val requestRevision = revision
		val requestState = state
		// A move chosen while only the computer could act is public; in simultaneous phases (hidden choices) it is not.
		val sequential = rules.actors(requestState) == listOf(COMPUTER_SEAT)
		val stale = { generation != requestGeneration }
		val accepted = aiRunner.submit {
			// Queued work of a game that was resigned, restarted or closed meanwhile must not hold up the worker.
			if (stale()) return@submit
			val startedAt = timing.clock()
			val choice = try {
				ai.chooseAction(requestState, COMPUTER_SEAT, difficulty, aiRandom, timing.budget(difficulty).cancelledWhen(stale))
			} catch (exception: RuntimeException) {
				LOGGER.warn("Computer player of {} failed; it plays a random move instead.", gameId, exception)
				null
			}
			if (!waitForMinimumThinking(startedAt, stale)) return@submit
			try {
				clientExecutor.execute { onComputerMove(requestGeneration, requestRevision, choice, sequential) }
			} catch (_: RejectedExecutionException) {
				// The client is shutting down.
			}
		}
		if (!accepted) onComputerMove(requestGeneration, requestRevision, null, sequential)
	}

	/** Pads a fast decision to the visible minimum; returns false when the game moved on (or the worker stops) meanwhile. */
	private fun waitForMinimumThinking(startedAt: Long, stale: () -> Boolean): Boolean {
		var remaining = timing.minThinkingMillis - (timing.clock() - startedAt)
		while (remaining > 0L) {
			if (stale()) return false
			val slice = remaining.coerceAtMost(THINKING_POLL_MILLIS)
			try {
				Thread.sleep(slice)
			} catch (_: InterruptedException) {
				Thread.currentThread().interrupt()
				return false
			}
			remaining -= slice
		}
		return !stale()
	}

	private fun onComputerMove(requestGeneration: Long, requestRevision: Long, choice: A?, sequential: Boolean) {
		if (requestGeneration != generation || closed || status != MatchStatus.ACTIVE) return
		aiInFlight = false
		if (COMPUTER_SEAT !in rules.actors(state)) {
			publish()
			return
		}
		val valid = choice?.takeIf { rules.validate(state, COMPUTER_SEAT, it) == null }
		if (valid == null && choice != null && requestRevision != revision) {
			// The player acted meanwhile (simultaneous phase) and invalidated the choice: think again.
			aiInFlight = true
			publish()
			requestComputerMove()
			return
		}
		if (valid == null && choice != null) LOGGER.warn("Computer player of {} chose an invalid action; it plays a random move instead.", gameId)
		val move = valid ?: rules.randomAction(state, COMPUTER_SEAT, rulesRandom)
		if (move == null) {
			LOGGER.error("Computer player of {} has no legal move although it must act; it resigns.", gameId)
			finish(MatchResult(HUMAN_SEAT, false, MatchResult.REASON_RESIGN))
			return
		}
		applyAction(COMPUTER_SEAT, move, public = sequential)
	}

	private fun setNotice(message: String) {
		notice = MatchNotice(message, true, timing.clock())
		publish()
	}

	private fun publish() {
		val previous = snapshot
		snapshot = buildSnapshot()
		listener.onChanged(this, previous, snapshot)
	}

	private fun buildSnapshot(): MatchSnapshot {
		val active = status == MatchStatus.ACTIVE
		val actors = if (active) rules.actors(state) else emptyList()
		return MatchSnapshot(
			gameId = gameId,
			mode = MatchMode.COMPUTER,
			revision = revision,
			status = status,
			mySeat = HUMAN_SEAT,
			players = players,
			view = rules.view(state, HUMAN_SEAT),
			actors = actors,
			canAct = active && HUMAN_SEAT in actors,
			pendingAction = null,
			result = result,
			turnDeadlineMillis = null,
			lastAction = lastAction?.deepCopy(),
			lastActionSeat = lastActionSeat,
			round = round,
			rematchVotes = emptyList(),
			difficulty = difficulty,
			opponentLeft = false,
			options = options.deepCopy(),
			// Only while the player waits for the computer: in simultaneous phases (Rock Paper Scissors, Battleship
			// setup) the player may act while the computer decides, so the status line must say it is their turn.
			thinking = active && aiInFlight && HUMAN_SEAT !in actors,
			notice = notice,
		)
	}

	companion object {
		const val HUMAN_SEAT = 0
		const val COMPUTER_SEAT = 1
		const val MIN_THINKING_MILLIS = 350L
		/** How often the thinking delay checks whether its game is still current. */
		private const val THINKING_POLL_MILLIS = 25L
		private const val AI_SEED_SALT = 0x5DEECE66DL
		private val LOGGER = LoggerFactory.getLogger("xclipsen_minigames")
	}
}
