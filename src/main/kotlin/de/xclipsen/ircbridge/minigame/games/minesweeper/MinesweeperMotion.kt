package de.xclipsen.ircbridge.minigame.games.minesweeper

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperMoveKind
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperState
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperStatus
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperTile
import kotlin.math.abs

/**
 * Start times of every cell animation, derived once per move so rendering only reads [XclipsenMotion.progress]:
 * opened cells ripple outwards by flood-fill wave, flags pop in, mines appear in a chain reaction around the
 * explosion after a loss, and the auto-placed flags of a win ripple out from the last click. Ripples are compressed
 * so even a huge opening or Expert's 99 mines settle quickly.
 */
internal class MinesweeperMotion {
	private var revealAt = LongArray(0)
	private var flagAt = LongArray(0)
	private var mineAt = LongArray(0)

	/** When the losing move exploded; 0 while no mine went off. */
	var explodedAt: Long = 0L
		private set

	/** When the end-of-game overlay starts fading in (after the end animations); 0 while the game runs. */
	var overlayAt: Long = 0L
		private set

	fun reset(cells: Int) {
		if (revealAt.size != cells) {
			revealAt = LongArray(cells)
			flagAt = LongArray(cells)
			mineAt = LongArray(cells)
		} else {
			revealAt.fill(0L)
			flagAt.fill(0L)
			mineAt.fill(0L)
		}
		explodedAt = 0L
		overlayAt = 0L
	}

	/** Schedules the animations of the move that turned [previous] into [game] at [now]. */
	fun onMove(previous: MinesweeperState, game: MinesweeperState, now: Long) {
		val move = game.lastMove ?: return
		when (move.kind) {
			MinesweeperMoveKind.FLAG -> flagAt[move.cell] = now
			MinesweeperMoveKind.UNFLAG -> flagAt[move.cell] = 0L
			MinesweeperMoveKind.REVEAL, MinesweeperMoveKind.CHORD -> {
				val lastWave = move.revealed.lastOrNull()?.wave ?: 0
				val step = rippleStep(lastWave, REVEAL_STEP_MILLIS, REVEAL_RIPPLE_MILLIS)
				for (reveal in move.revealed) revealAt[reveal.index] = now + reveal.wave * step
				val settled = now + lastWave * step + REVEAL_MILLIS
				when (game.status) {
					MinesweeperStatus.LOST -> scheduleExplosion(game, move.exploded, now)
					MinesweeperStatus.WON -> scheduleVictory(previous, game, move.cell, settled)
					else -> Unit
				}
			}
		}
	}

	fun revealProgress(index: Int, now: Long): Float = XclipsenMotion.progress(revealAt[index], REVEAL_MILLIS, now)

	fun flagProgress(index: Int, now: Long): Float = XclipsenMotion.progress(flagAt[index], XclipsenMotion.STANDARD_MILLIS, now)

	fun mineProgress(index: Int, now: Long): Float = XclipsenMotion.progress(mineAt[index], XclipsenMotion.STANDARD_MILLIS, now)

	fun explosionProgress(now: Long): Float = XclipsenMotion.progress(explodedAt, XclipsenMotion.SLOW_MILLIS, now)

	private fun scheduleExplosion(game: MinesweeperState, exploded: List<Int>, now: Long) {
		explodedAt = now
		val start = now + EXPLOSION_PAUSE_MILLIS
		val mines = game.mineCells()
		val reach = mines.maxOfOrNull { distance(game, it, exploded) } ?: 0
		val step = rippleStep(reach, MINE_STEP_MILLIS, MINE_RIPPLE_MILLIS)
		for (mine in mines) mineAt[mine] = start + distance(game, mine, exploded) * step
		overlayAt = start + reach * step + XclipsenMotion.STANDARD_MILLIS + OVERLAY_PAUSE_MILLIS
	}

	/** Only flags the win placed itself ripple in; the player's own flags stay put. */
	private fun scheduleVictory(previous: MinesweeperState, game: MinesweeperState, origin: Int, settled: Long) {
		val placed = game.mineCells().filter { previous.tile(it) != MinesweeperTile.FLAGGED }
		val reach = placed.maxOfOrNull { chebyshev(game, it, origin) } ?: 0
		val step = rippleStep(reach, MINE_STEP_MILLIS, MINE_RIPPLE_MILLIS)
		for (mine in placed) flagAt[mine] = settled + chebyshev(game, mine, origin) * step
		overlayAt = settled + reach * step + XclipsenMotion.STANDARD_MILLIS + OVERLAY_PAUSE_MILLIS
	}

	private fun distance(game: MinesweeperState, cell: Int, origins: List<Int>): Int =
		origins.minOfOrNull { chebyshev(game, cell, it) } ?: 0

	private fun chebyshev(game: MinesweeperState, a: Int, b: Int): Int {
		val grid = game.grid
		return maxOf(abs(grid.col(a) - grid.col(b)), abs(grid.row(a) - grid.row(b)))
	}

	companion object {
		/** One opened cell's cover shrinking away. */
		const val REVEAL_MILLIS = XclipsenMotion.FAST_MILLIS
		const val REVEAL_STEP_MILLIS = 16L
		const val REVEAL_RIPPLE_MILLIS = 320L
		const val MINE_STEP_MILLIS = 45L
		const val MINE_RIPPLE_MILLIS = 650L
		const val EXPLOSION_PAUSE_MILLIS = 180L
		const val OVERLAY_PAUSE_MILLIS = 350L

		/** The delay between ripple rings: [step] per ring, compressed so [reach] rings take at most [total]. */
		fun rippleStep(reach: Int, step: Long, total: Long): Long = if (reach <= 0) 0L else minOf(step, total / reach)
	}
}
