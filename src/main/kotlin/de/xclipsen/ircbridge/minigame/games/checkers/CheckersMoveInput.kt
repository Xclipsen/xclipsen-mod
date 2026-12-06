package de.xclipsen.ircbridge.minigame.games.checkers

import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersRules

/**
 * Multi-step move entry of the Checkers board. The player picks a piece, then its landing squares one by one until
 * a single legal path remains, which [click] returns for submission. Two shortcuts keep it quick: when the rest of
 * a jump is forced, the first landing completes it, and clicking the final square of exactly one path plays that
 * path. Works on board indices (never screen cells), so the board can be flipped freely; free of Minecraft classes.
 */
internal class CheckersMoveInput {
	private var legal: Array<IntArray> = NO_PATHS
	private val selection = IntArray(CheckersRules.MAX_PATH_LENGTH)
	private val movable = BooleanArray(CheckersRules.CELLS)
	private val targets = BooleanArray(CheckersRules.CELLS)
	private var previewSquare = -1
	private var previewVersion = -1
	private var previewPath: IntArray? = null

	/** Selected squares: 0 nothing, 1 a piece, more while a multi-jump is entered square by square. */
	var size: Int = 0
		private set

	/** Increases on every selection change, so the board can time its selection animations. */
	var version: Int = 0
		private set

	/** The last click hit the end of several routes; the player has to click the squares in between. */
	var ambiguous: Boolean = false
		private set

	val piece: Int get() = if (size > 0) selection[0] else -1
	val last: Int get() = if (size > 0) selection[size - 1] else -1

	fun squareAt(index: Int): Int = selection[index]

	/** A piece that has at least one legal path. */
	fun isMovable(square: Int): Boolean = square in 0 until CheckersRules.CELLS && movable[square]

	/** A square that continues the current selection. */
	fun isTarget(square: Int): Boolean = square in 0 until CheckersRules.CELLS && targets[square]

	/** Takes the paths the player may choose from now (none when it is not their turn); a change clears the selection. */
	fun update(paths: Array<IntArray>) {
		if (paths === legal) return
		val same = paths.size == legal.size && paths.indices.all { paths[it].contentEquals(legal[it]) }
		legal = paths
		if (same) return
		movable.fill(false)
		for (path in paths) movable[path[0]] = true
		clear()
	}

	fun clear() {
		size = 0
		changed()
	}

	/** Steps back one square (right click, Backspace); false when nothing was selected. */
	fun back(): Boolean {
		if (size == 0) return false
		size--
		changed()
		return true
	}

	/** Handles a click on board [square] (-1 = outside the board) and returns the complete path to submit, or null. */
	fun click(square: Int): IntArray? {
		if (square !in 0 until CheckersRules.CELLS) {
			clear()
			return null
		}
		if (size == 0) {
			if (movable[square]) push(square)
			return null
		}
		if (square == last) {
			back()
			return null
		}
		val continuing = countContinuing(square)
		if (continuing == 1) return complete(firstContinuing(square))
		if (continuing > 1) {
			push(square)
			return null
		}
		val ending = countEnding(square)
		if (ending == 1) return complete(firstEnding(square))
		if (ending > 1) {
			ambiguous = true
			return null
		}
		if (movable[square]) {
			size = 0
			push(square)
		} else {
			clear()
		}
		return null
	}

	/**
	 * What a click on [square] would lead to: the full path it would play, or the longer selection while the route is
	 * still open; null when the click would not move. Cached per square and selection, so it is cheap per frame.
	 */
	fun preview(square: Int): IntArray? {
		if (square == previewSquare && version == previewVersion) return previewPath
		previewSquare = square
		previewVersion = version
		previewPath = when {
			size == 0 || square !in 0 until CheckersRules.CELLS || square == last -> null
			countContinuing(square) == 1 -> firstContinuing(square)
			countContinuing(square) > 1 -> selection.copyOf(size + 1).also { it[size] = square }
			countEnding(square) == 1 -> firstEnding(square)
			else -> null
		}
		return previewPath
	}

	private fun push(square: Int) {
		if (size >= selection.size) return
		selection[size++] = square
		changed()
	}

	private fun complete(path: IntArray): IntArray {
		clear()
		return path
	}

	private fun changed() {
		ambiguous = false
		version++
		targets.fill(false)
		if (size == 0) return
		for (path in legal) if (extendsSelection(path)) targets[path[size]] = true
	}

	/** True for paths that start with the selection and go on from it. */
	private fun extendsSelection(path: IntArray): Boolean {
		if (path.size <= size) return false
		for (index in 0 until size) if (path[index] != selection[index]) return false
		return true
	}

	private fun continues(path: IntArray, square: Int): Boolean = extendsSelection(path) && path[size] == square

	private fun ends(path: IntArray, square: Int): Boolean = extendsSelection(path) && path[path.size - 1] == square

	private fun countContinuing(square: Int): Int = legal.count { continues(it, square) }

	private fun firstContinuing(square: Int): IntArray = legal.first { continues(it, square) }

	private fun countEnding(square: Int): Int = legal.count { ends(it, square) }

	private fun firstEnding(square: Int): IntArray = legal.first { ends(it, square) }

	companion object {
		val NO_PATHS: Array<IntArray> = emptyArray()
	}
}
