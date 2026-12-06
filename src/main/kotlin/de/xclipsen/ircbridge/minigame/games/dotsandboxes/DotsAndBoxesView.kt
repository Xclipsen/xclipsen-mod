package de.xclipsen.ircbridge.minigame.games.dotsandboxes

import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesGeometry
import de.xclipsen.ircbridge.minigame.ui.ViewCache
import de.xclipsen.ircbridge.minigame.ui.ViewJson

/**
 * The parsed Dots and Boxes view (docs/minigames.md, section 5) plus what the board derives from it once per
 * snapshot. [lines] and [boxes] hold the seat that drew or claimed each entry, -1 for none.
 */
internal class DotsAndBoxesView(
	val geometry: DotsAndBoxesGeometry,
	val lines: IntArray,
	val boxes: IntArray,
	/** The most recent line, -1 before the first move. */
	val lastLine: Int,
	/** The online move awaiting confirmation, -1 without one. */
	val pendingLine: Int,
	/** The winner's boxes (the result highlight); null while running and after a draw. */
	val winning: BooleanArray?,
	/** How many boxes [lastLine] closed; more than 0 means its seat moves again. */
	val lastClosed: Int,
) {
	val size: Int get() = geometry.size

	/** A line the local player may still draw: not drawn and not already sent. */
	fun isOpen(line: Int): Boolean = line in lines.indices && lines[line] < 0 && line != pendingLine

	/** True when drawing [line] would close [box]: its three other sides are drawn. */
	fun closes(line: Int, box: Int): Boolean {
		if (boxes[box] >= 0) return false
		for (side in geometry.boxLines[box]) {
			if (side != line && lines[side] < 0) return false
		}
		return true
	}

	companion object {
		private val cache = ViewCache(::parse)

		fun of(snapshot: MatchSnapshot): DotsAndBoxesView = cache.get(snapshot)

		fun parse(snapshot: MatchSnapshot): DotsAndBoxesView {
			val rawLines = ViewJson.ints(snapshot.view, "lines")
			val geometry = geometryOf(ViewJson.int(snapshot.view, "size"), rawLines?.size)
			val lines = owners(rawLines, geometry.lineCount)
			val boxes = owners(ViewJson.ints(snapshot.view, "boxes"), geometry.boxCount)
			val lastLine = ViewJson.int(snapshot.view, "lastLine")?.takeIf { it in lines.indices && lines[it] >= 0 } ?: -1
			val pending = snapshot.pendingAction?.let { ViewJson.int(it, "line") }?.takeIf { it in lines.indices && lines[it] < 0 } ?: -1
			val highlight = ViewJson.ints(snapshot.result?.highlight)?.filter { it in boxes.indices }
			val winning = if (highlight.isNullOrEmpty()) null else BooleanArray(geometry.boxCount) { it in highlight }
			// A box next to the newest line can only be complete because that line closed it.
			val lastClosed = if (lastLine < 0) 0 else geometry.lineBoxes[lastLine].count { boxes[it] >= 0 }
			return DotsAndBoxesView(geometry, lines, boxes, lastLine, pending, winning, lastClosed)
		}

		/** The view's size, else the size its line count implies, else the default board. */
		private fun geometryOf(size: Int?, lineCount: Int?): DotsAndBoxesGeometry =
			size?.let(DotsAndBoxesGeometry::of)
				?: DotsAndBoxesGeometry.SIZES.firstNotNullOfOrNull { candidate -> DotsAndBoxesGeometry.of(candidate)?.takeIf { it.lineCount == lineCount } }
				?: requireNotNull(DotsAndBoxesGeometry.of(DotsAndBoxesGeometry.DEFAULT_SIZE))

		/** Seat owners padded or cut to [count]; anything but 0 and 1 means "nobody". */
		private fun owners(raw: IntArray?, count: Int): IntArray = IntArray(count) { index ->
			raw?.getOrNull(index)?.takeIf { it == 0 || it == 1 } ?: -1
		}
	}
}
