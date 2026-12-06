package de.xclipsen.ircbridge.minigame.games.dotsandboxes

import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesGeometry

/*
 * Row and column of a line in the engine's numbering (docs/minigames.md, section 5): horizontal lines first,
 * row-major ((size + 1) rows of size lines), then vertical lines (size rows of size + 1 lines). A line starts at
 * dot (row, col) and runs right (horizontal) or down (vertical).
 */

internal fun DotsAndBoxesGeometry.isHorizontal(line: Int): Boolean = line < horizontalCount

internal fun DotsAndBoxesGeometry.lineRow(line: Int): Int =
	if (isHorizontal(line)) line / size else (line - horizontalCount) / (size + 1)

internal fun DotsAndBoxesGeometry.lineCol(line: Int): Int =
	if (isHorizontal(line)) line % size else (line - horizontalCount) % (size + 1)

/** Horizontal line from dot (row, col) to (row, col + 1); row 0..size, col 0 until size. */
internal fun DotsAndBoxesGeometry.horizontal(row: Int, col: Int): Int = row * size + col

/** Vertical line from dot (row, col) to (row + 1, col); row 0 until size, col 0..size. */
internal fun DotsAndBoxesGeometry.vertical(row: Int, col: Int): Int = horizontalCount + row * (size + 1) + col
