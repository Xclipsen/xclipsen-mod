package de.xclipsen.ircbridge.minigame.games.snake.logic

import kotlin.random.Random

/**
 * One Snake game as an immutable value: every input returns the next game, or `this` when it changes nothing
 * (game over, ignored key, no time passed). The UI keeps the current instance, feeds it direction keys and the
 * time that passed ([advance], every frame or tick) and draws [segment]/[segmentAt] and [food].
 *
 * Rules: the snake moves one cell every [stepIntervalMillis]. Up to [MAX_QUEUED_TURNS] direction changes are
 * buffered and one is used per step, so quick double taps are not lost; reversing into the neck is ignored.
 * Walls and the own body kill (following the tail closely is fine, it moves away in the same step). Eating grows
 * the snake by one cell and scores a point; the next food appears on a random free cell. The snake speeds up
 * as it grows ([SnakeSpeed]) and the game is won once it fills the whole board.
 */
class SnakeState private constructor(
	val board: SnakeBoard,
	private val seed: Long,
	/** Body cells, head first. */
	private val cells: IntArray,
	/** Per board cell: its segment index counted from the head, or -1. */
	private val segments: IntArray,
	/** Direction of the last move (or the start direction); the head faces it. */
	val heading: SnakeDirection,
	/** Buffered turns, oldest first; the next step uses the first one. */
	val pendingTurns: List<SnakeDirection>,
	/** The food cell, or -1 once the snake fills the board. */
	val food: Int,
	val status: SnakeStatus,
	/** Food eaten; also the best-score value. */
	val score: Int,
	/** Play time; runs only while [status] is RUNNING. */
	val elapsedMillis: Long,
	/** Time since the last step, always below [stepIntervalMillis] while running. */
	val sinceStepMillis: Long,
	/** Cells moved so far; tells the UI that a new step happened. */
	val stepCount: Int,
	val lastStep: SnakeStep?,
	/** What killed the snake once [status] is LOST. */
	val crash: SnakeCrash?,
) {
	val length: Int get() = cells.size

	val head: Int get() = cells[0]

	val tail: Int get() = cells[cells.size - 1]

	/** Body cells, head first (a boxed copy; prefer [segment] in render loops). */
	val body: List<Int> get() = cells.toList()

	val level: Int get() = SnakeSpeed.level(length)

	val stepIntervalMillis: Int get() = SnakeSpeed.stepMillis(level)

	/** Apples until the next speed level, or null at the top speed. */
	val applesToNextLevel: Int? get() = SnakeSpeed.growthToNextLevel(length)

	/** The direction of the next step: the first buffered turn, else straight on. */
	val nextDirection: SnakeDirection get() = pendingTurns.firstOrNull() ?: heading

	val isOver: Boolean get() = status.isOver

	val isWon: Boolean get() = status == SnakeStatus.WON

	val isLost: Boolean get() = status == SnakeStatus.LOST

	/** The cell of segment [index] (0 = head, [length] - 1 = tail). Allocation-free. */
	fun segment(index: Int): Int = cells[index]

	/** Which segment covers [cell] (0 = head), or -1 when it is free. Allocation-free. */
	fun segmentAt(cell: Int): Int = segments[cell]

	fun isSnake(cell: Int): Boolean = segments[cell] >= 0

	/**
	 * How far the [lastStep] has played out, 0..1, for drawing the snake between cells: the head slides from
	 * `lastStep.from` to `lastStep.to` and the tail out of `lastStep.vacated`. Advance the game right before
	 * drawing so this is current. 1 when there is nothing to animate (no step yet, game over).
	 */
	fun stepProgress(): Float {
		if (lastStep == null || isOver) return 1f
		return (sinceStepMillis.toFloat() / stepIntervalMillis).coerceIn(0f, 1f)
	}

	/**
	 * A direction key. It is buffered when it differs from the last buffered direction (or the heading), is not
	 * its reverse and the buffer has room. Before the start or while paused, any key except the reverse also
	 * starts or resumes the game.
	 */
	fun turn(direction: SnakeDirection): SnakeState {
		if (isOver) return this
		val last = pendingTurns.lastOrNull() ?: heading
		if (direction == last.opposite) return this
		val buffered = direction != last && pendingTurns.size < MAX_QUEUED_TURNS
		val wakes = status == SnakeStatus.READY || status == SnakeStatus.PAUSED
		if (!buffered && !wakes) return this
		return copy(status = SnakeStatus.RUNNING, pendingTurns = if (buffered) pendingTurns + direction else pendingTurns)
	}

	/** Starts straight on in the heading, or resumes a paused game. */
	fun start(): SnakeState =
		if (status == SnakeStatus.READY || status == SnakeStatus.PAUSED) copy(status = SnakeStatus.RUNNING) else this

	/** Freezes the game (e.g. when the screen loses focus); [start], [togglePause] or a direction key resume it. */
	fun pause(): SnakeState = if (status == SnakeStatus.RUNNING) copy(status = SnakeStatus.PAUSED) else this

	fun togglePause(): SnakeState = when (status) {
		SnakeStatus.RUNNING -> pause()
		SnakeStatus.PAUSED -> start()
		else -> this
	}

	/**
	 * Lets [deltaMillis] of play time pass and moves the snake when a step is due. At most one step happens per
	 * call: a longer delta (a lag spike) is cut to one step interval, so the snake never skips cells unseen and
	 * [lastStep] reports every move.
	 */
	fun advance(deltaMillis: Long): SnakeState {
		if (status != SnakeStatus.RUNNING || deltaMillis <= 0L) return this
		val interval = stepIntervalMillis.toLong()
		val delta = minOf(deltaMillis, interval)
		val elapsed = minOf(elapsedMillis + delta, MAX_ELAPSED_MILLIS)
		val since = sinceStepMillis + delta
		if (since < interval) return copy(elapsedMillis = elapsed, sinceStepMillis = since)
		return move(elapsed, leftover = since - interval)
	}

	private fun move(elapsed: Long, leftover: Long): SnakeState {
		val direction = nextDirection
		val turns = if (pendingTurns.isEmpty()) pendingTurns else pendingTurns.drop(1)
		val target = board.neighbour(head, direction)
		if (target < 0) return crashed(elapsed, SnakeCrash(SnakeDeath.WALL, direction, -1))
		// The tail leaves its cell in this very step (food never lies on the snake, so it is not growing).
		if (segments[target] >= 0 && target != tail) return crashed(elapsed, SnakeCrash(SnakeDeath.SELF, direction, target))

		val ate = target == food
		val moved = IntArray(if (ate) length + 1 else length) { if (it == 0) target else cells[it - 1] }
		val occupancy = occupancy(board, moved)
		val newScore = if (ate) score + 1 else score
		val newFood = if (ate) SnakeFood.spawn(occupancy, seed, spawnIndex = newScore) else food
		val newLevel = SnakeSpeed.level(moved.size)
		return copy(
			cells = moved,
			segments = occupancy,
			heading = direction,
			pendingTurns = turns,
			food = newFood,
			status = if (moved.size == board.cells) SnakeStatus.WON else status,
			score = newScore,
			elapsedMillis = elapsed,
			// A level up shortens the interval; keep the leftover below it so the next step is not skipped.
			sinceStepMillis = leftover.coerceAtMost(SnakeSpeed.stepMillis(newLevel) - 1L),
			stepCount = stepCount + 1,
			lastStep = SnakeStep(
				direction = direction,
				from = head,
				to = target,
				vacated = if (ate) -1 else tail,
				ate = ate,
				spawnedFood = if (ate) newFood else -1,
				levelUp = newLevel > level,
			),
		)
	}

	private fun crashed(elapsed: Long, crash: SnakeCrash): SnakeState = copy(
		heading = crash.direction,
		pendingTurns = emptyList(),
		status = SnakeStatus.LOST,
		elapsedMillis = elapsed,
		sinceStepMillis = 0L,
		crash = crash,
	)

	private fun copy(
		cells: IntArray = this.cells,
		segments: IntArray = this.segments,
		heading: SnakeDirection = this.heading,
		pendingTurns: List<SnakeDirection> = this.pendingTurns,
		food: Int = this.food,
		status: SnakeStatus = this.status,
		score: Int = this.score,
		elapsedMillis: Long = this.elapsedMillis,
		sinceStepMillis: Long = this.sinceStepMillis,
		stepCount: Int = this.stepCount,
		lastStep: SnakeStep? = this.lastStep,
		crash: SnakeCrash? = this.crash,
	) = SnakeState(board, seed, cells, segments, heading, pendingTurns, food, status, score, elapsedMillis, sinceStepMillis, stepCount, lastStep, crash)

	override fun toString(): String =
		"SnakeState(${board.width}x${board.height}, $status, length=$length, head=$head, heading=$heading, food=$food, score=$score, elapsed=${elapsedMillis}ms)"

	companion object {
		const val START_LENGTH: Int = 3

		/** Buffered direction changes; a third key press before the next step is dropped. */
		const val MAX_QUEUED_TURNS: Int = 2

		/** A day; keeps a forgotten open screen from overflowing anything downstream. */
		const val MAX_ELAPSED_MILLIS: Long = 86_400_000L

		fun create(variant: SnakeVariant, random: Random): SnakeState = create(variant.board, random)

		/** A new game: a [START_LENGTH] snake in the left part of the middle row, facing right, and one food. */
		fun create(board: SnakeBoard, random: Random): SnakeState {
			require(board.width > START_LENGTH) { "The board is too narrow for the starting snake: ${board.width}" }
			val row = board.height / 2
			val headCol = START_LENGTH - 1 + (board.width - START_LENGTH) / 4
			val body = List(START_LENGTH) { board.index(headCol - it, row) }
			return of(board, body, food = null, heading = SnakeDirection.RIGHT, seed = random.nextLong())
		}

		/**
		 * A READY game from explicit parts (tests, replays). [body] lists orthogonally connected cells, head first;
		 * the heading defaults to the neck → head direction. Null [food] spawns one from [seed].
		 */
		internal fun of(board: SnakeBoard, body: List<Int>, food: Int? = null, heading: SnakeDirection? = null, seed: Long = 0L): SnakeState {
			require(body.isNotEmpty() && body.size < board.cells && body.all(board::contains) && body.toSet().size == body.size) {
				"Expected distinct cells on the board with room for food, got $body"
			}
			require(body.zipWithNext().all { (a, b) -> board.direction(a, b) != null }) { "Body segments must touch: $body" }
			val neck = body.getOrNull(1)
			val facing = heading ?: neck?.let { board.direction(it, body[0]) } ?: SnakeDirection.RIGHT
			require(neck == null || board.neighbour(body[0], facing) != neck) { "The snake cannot face its own neck" }
			val cells = body.toIntArray()
			val occupancy = occupancy(board, cells)
			require(food == null || (board.contains(food) && occupancy[food] < 0)) { "Food must lie on a free cell: $food" }
			return SnakeState(
				board, seed, cells, occupancy, facing, emptyList(), food ?: SnakeFood.spawn(occupancy, seed, spawnIndex = 0),
				SnakeStatus.READY, score = 0, elapsedMillis = 0L, sinceStepMillis = 0L, stepCount = 0, lastStep = null, crash = null,
			)
		}

		private fun occupancy(board: SnakeBoard, cells: IntArray): IntArray {
			val occupancy = IntArray(board.cells) { -1 }
			cells.forEachIndexed { segment, cell -> occupancy[cell] = segment }
			return occupancy
		}
	}
}
