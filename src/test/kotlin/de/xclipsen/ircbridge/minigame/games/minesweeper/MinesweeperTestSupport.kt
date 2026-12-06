package de.xclipsen.ircbridge.minigame.games.minesweeper

import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperGrid
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperState
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperTile

/** A game with fixed mines from rows of '*' (mine) and '.' (safe). */
internal fun minefield(vararg rows: String): MinesweeperState {
	require(rows.all { it.length == rows[0].length }) { "Ragged layout" }
	val mines = rows.joinToString("").withIndex().filter { it.value == '*' }.map { it.index }
	return MinesweeperState.withMines(MinesweeperGrid(rows[0].length, rows.size, mines.size), mines)
}

/** What the player sees: '#' hidden, 'F' flag, '.' open zero, '1'..'8' open number, '*' mine, 'X' exploded, '!' wrong flag. */
internal fun MinesweeperState.picture(): List<String> = (0 until grid.height).map { row ->
	(0 until grid.width).joinToString("") { col ->
		val index = grid.index(col, row)
		when (tile(index)) {
			MinesweeperTile.HIDDEN -> "#"
			MinesweeperTile.FLAGGED -> "F"
			MinesweeperTile.REVEALED -> if (number(index) == 0) "." else number(index).toString()
			MinesweeperTile.MINE -> "*"
			MinesweeperTile.EXPLODED -> "X"
			MinesweeperTile.WRONG_FLAG -> "!"
		}
	}
}

internal fun MinesweeperState.cells(tile: MinesweeperTile): List<Int> = (0 until grid.cells).filter { tile(it) == tile }

internal fun MinesweeperState.trueMines(): List<Int> = (0 until grid.cells).filter { isMine(it) }
