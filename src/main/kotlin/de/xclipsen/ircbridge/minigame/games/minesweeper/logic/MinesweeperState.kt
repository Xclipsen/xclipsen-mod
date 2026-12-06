package de.xclipsen.ircbridge.minigame.games.minesweeper.logic

import kotlin.random.Random

/**
 * One Minesweeper game as an immutable value: every input returns the next game, or `this` when it changes
 * nothing (game over, index off the grid, flagged or already open cell, unsatisfied chord). The UI keeps the
 * current instance, feeds it clicks and elapsed time, and draws it through [tile] and [number].
 *
 * Mines are placed at the first reveal, sparing the clicked cell and its neighbours, from a seed drawn at
 * [create]. The game is won once every safe cell is open; the mines are then flagged automatically.
 */
class MinesweeperState private constructor(
	val grid: MinesweeperGrid,
	private val seed: Long,
	private val minefield: MinesweeperMinefield?,
	private val covers: ByteArray,
	val status: MinesweeperStatus,
	/** Play time so far; only runs between the first reveal and the end of the game. The best-time score on a win. */
	val elapsedMillis: Long,
	/** Open safe cells. */
	val revealedCount: Int,
	val flagCount: Int,
	/** Mines the player opened (one, or several after a chord around a wrong flag). */
	val explodedCells: Set<Int>,
	val lastMove: MinesweeperMove?,
	/** Inputs that changed the game (reveals, chords, flag toggles); also tells the UI that a new move happened. */
	val moveCount: Int,
) {
	val isOver: Boolean get() = status.isOver

	val isWon: Boolean get() = status == MinesweeperStatus.WON

	val isLost: Boolean get() = status == MinesweeperStatus.LOST

	/** The classic mine counter: mines minus flags, negative when there are too many flags. */
	val minesRemaining: Int get() = grid.mines - flagCount

	val safeCellsLeft: Int get() = grid.safeCells - revealedCount

	/** Allocation-free, so the UI may call it for every cell each frame. */
	fun tile(index: Int): MinesweeperTile {
		val cover = covers[index]
		val lost = status == MinesweeperStatus.LOST
		return when {
			cover == REVEALED -> MinesweeperTile.REVEALED
			cover == EXPLODED -> MinesweeperTile.EXPLODED
			lost && cover == FLAGGED && !isMine(index) -> MinesweeperTile.WRONG_FLAG
			lost && cover == HIDDEN && isMine(index) -> MinesweeperTile.MINE
			cover == FLAGGED -> MinesweeperTile.FLAGGED
			else -> MinesweeperTile.HIDDEN
		}
	}

	/** Mines around a revealed cell (0..8); 0 for every cell that is not revealed. */
	fun number(index: Int): Int = if (covers[index] == REVEALED) minefield?.count(index) ?: 0 else 0

	/** Every mine once the game is over (for end-of-game animations), else an empty list. */
	fun mineCells(): List<Int> = if (isOver) minefield?.mineCells().orEmpty() else emptyList()

	/** Hidden, unflagged neighbours of a revealed number: the cells a chord would open (for the pressed look). */
	fun chordTargets(index: Int): List<Int> {
		if (isOver || !grid.contains(index) || covers[index] != REVEALED) return emptyList()
		return grid.neighbours(index).filter { covers[it] == HIDDEN }
	}

	/** True when a chord on [index] would open cells: a revealed number with exactly that many flags around it. */
	fun canChord(index: Int): Boolean {
		if (isOver || !grid.contains(index) || covers[index] != REVEALED) return false
		val count = number(index)
		val neighbours = grid.neighbourArray(index)
		return count > 0 && neighbours.count { covers[it] == FLAGGED } == count && neighbours.any { covers[it] == HIDDEN }
	}

	/** Opens a hidden, unflagged cell; flood-fills from cells without neighbouring mines. */
	fun reveal(index: Int): MinesweeperState {
		if (isOver || !grid.contains(index) || covers[index] != HIDDEN) return this
		val field = minefield ?: MinesweeperMinefield.generate(grid, index, Random(seed))
		return open(field, MinesweeperMove(MinesweeperMoveKind.REVEAL, index), listOf(index), firstWave = 0)
	}

	/** Opens every hidden, unflagged neighbour of a satisfied number; wrong flags make this lose the game. */
	fun chord(index: Int): MinesweeperState {
		if (!canChord(index)) return this
		return open(checkNotNull(minefield), MinesweeperMove(MinesweeperMoveKind.CHORD, index), chordTargets(index), firstWave = 1)
	}

	/** The usual left click: reveal a hidden cell, chord on a revealed number. */
	fun primaryClick(index: Int): MinesweeperState = when {
		!grid.contains(index) -> this
		covers[index] == REVEALED -> chord(index)
		else -> reveal(index)
	}

	/** Puts a flag on a hidden cell or removes it. Allowed before the first reveal; flags are not limited to the mine count. */
	fun toggleFlag(index: Int): MinesweeperState {
		if (isOver || !grid.contains(index) || covers[index] == REVEALED) return this
		val flag = covers[index] == HIDDEN
		return copy(
			covers = covers.copyOf().also { it[index] = if (flag) FLAGGED else HIDDEN },
			flagCount = flagCount + if (flag) 1 else -1,
			lastMove = MinesweeperMove(if (flag) MinesweeperMoveKind.FLAG else MinesweeperMoveKind.UNFLAG, index),
			moveCount = moveCount + 1,
		)
	}

	/** Adds play time while the game runs; call it with the client's frame or tick delta and skip it to pause. */
	fun advanceTime(deltaMillis: Long): MinesweeperState {
		if (status != MinesweeperStatus.PLAYING || deltaMillis <= 0L) return this
		val next = elapsedMillis + minOf(deltaMillis, MAX_ELAPSED_MILLIS - elapsedMillis)
		return if (next == elapsedMillis) this else copy(elapsedMillis = next)
	}

	internal fun isMine(index: Int): Boolean = minefield?.isMine(index) == true

	private fun open(field: MinesweeperMinefield, move: MinesweeperMove, starts: List<Int>, firstWave: Int): MinesweeperState {
		val next = covers.copyOf()
		val waves = IntArray(grid.cells)
		val queued = BooleanArray(grid.cells)
		val queue = ArrayDeque<Int>()
		val revealed = ArrayList<MinesweeperReveal>()
		val exploded = ArrayList<Int>()
		var opened = 0
		for (start in starts) {
			waves[start] = firstWave
			queued[start] = true
			queue.addLast(start)
		}
		// Breadth-first, so cells come out ordered by wave.
		while (queue.isNotEmpty()) {
			val cell = queue.removeFirst()
			revealed += MinesweeperReveal(cell, waves[cell])
			if (field.isMine(cell)) {
				next[cell] = EXPLODED
				exploded += cell
				continue
			}
			next[cell] = REVEALED
			opened++
			if (field.count(cell) != 0) continue
			for (neighbour in grid.neighbourArray(cell)) {
				// A zero never borders a mine; flagged cells stay closed like in the classic game.
				if (queued[neighbour] || next[neighbour] != HIDDEN) continue
				waves[neighbour] = waves[cell] + 1
				queued[neighbour] = true
				queue.addLast(neighbour)
			}
		}
		val revealedCount = revealedCount + opened
		val status = when {
			exploded.isNotEmpty() -> MinesweeperStatus.LOST
			revealedCount == grid.safeCells -> MinesweeperStatus.WON
			else -> MinesweeperStatus.PLAYING
		}
		if (status == MinesweeperStatus.WON) field.mineCells().forEach { next[it] = FLAGGED }
		return copy(
			minefield = field,
			covers = next,
			status = status,
			revealedCount = revealedCount,
			flagCount = if (status == MinesweeperStatus.WON) grid.mines else flagCount,
			explodedCells = exploded.toSet(),
			lastMove = move.copy(revealed = revealed, exploded = exploded),
			moveCount = moveCount + 1,
		)
	}

	private fun copy(
		minefield: MinesweeperMinefield? = this.minefield,
		covers: ByteArray = this.covers,
		status: MinesweeperStatus = this.status,
		elapsedMillis: Long = this.elapsedMillis,
		revealedCount: Int = this.revealedCount,
		flagCount: Int = this.flagCount,
		explodedCells: Set<Int> = this.explodedCells,
		lastMove: MinesweeperMove? = this.lastMove,
		moveCount: Int = this.moveCount,
	) = MinesweeperState(grid, seed, minefield, covers, status, elapsedMillis, revealedCount, flagCount, explodedCells, lastMove, moveCount)

	override fun toString(): String =
		"MinesweeperState(${grid.width}x${grid.height}/${grid.mines}, $status, revealed=$revealedCount, flags=$flagCount, elapsed=${elapsedMillis}ms)"

	companion object {
		/** A day; keeps a forgotten open screen from overflowing anything downstream. */
		const val MAX_ELAPSED_MILLIS: Long = 86_400_000L

		private const val HIDDEN: Byte = 0
		private const val FLAGGED: Byte = 1
		private const val REVEALED: Byte = 2
		private const val EXPLODED: Byte = 3

		fun create(variant: MinesweeperVariant, random: Random): MinesweeperState = create(variant.grid, random)

		fun create(grid: MinesweeperGrid, random: Random): MinesweeperState = fresh(grid, random.nextLong(), null)

		/** A game with fixed mines (tests, replays); the first reveal is then not guaranteed to be safe. */
		internal fun withMines(grid: MinesweeperGrid, mines: Collection<Int>): MinesweeperState {
			require(mines.size == grid.mines && mines.toSet().size == mines.size && mines.all(grid::contains)) {
				"Expected ${grid.mines} distinct mines on the grid, got $mines"
			}
			return fresh(grid, 0L, MinesweeperMinefield.of(grid, mines))
		}

		private fun fresh(grid: MinesweeperGrid, seed: Long, minefield: MinesweeperMinefield?) =
			MinesweeperState(grid, seed, minefield, ByteArray(grid.cells), MinesweeperStatus.READY, 0L, 0, 0, emptySet(), null, 0)
	}
}
