package de.xclipsen.ircbridge.minigame.games.checkers

import com.google.gson.JsonElement
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersRules
import de.xclipsen.ircbridge.minigame.ui.ViewCache
import de.xclipsen.ircbridge.minigame.ui.ViewJson

/**
 * The parsed Checkers view (docs/minigames.md, section 5). [board] holds -1 (empty), 0/1 (man of seat 0/1) or 2/3
 * (king of seat 0/1) per board index; [legal] are the paths of the seat to move; [lastJumped] the squares the last
 * move captured; [pendingPath] the own move still awaiting the server. Malformed parts degrade to empty values.
 */
internal class CheckersView(
	val board: IntArray,
	val legal: Array<IntArray>,
	val lastPath: IntArray?,
	val lastJumped: IntArray,
	val quietPlies: Int,
	val pendingPath: IntArray?,
) {
	/** Captures are mandatory, so either every legal path is a jump or none is. */
	val captureRequired: Boolean = legal.isNotEmpty() && jumpedBetween(legal[0][0], legal[0][1]) >= 0

	/** Pieces on the board per seat. */
	val pieceCounts: IntArray = IntArray(2).also { counts -> board.forEach { if (it >= 0) counts[ownerOf(it)]++ } }

	companion object {
		const val PIECES_PER_SIDE = 12
		private const val HIGHEST_PIECE = 3

		private val cache = ViewCache(::parse)

		fun of(snapshot: MatchSnapshot): CheckersView = cache.get(snapshot)

		fun parse(snapshot: MatchSnapshot): CheckersView {
			val view = snapshot.view
			val cells = ViewJson.ints(view, "board")
			val board = IntArray(CheckersRules.CELLS) { index ->
				cells?.getOrNull(index)?.takeIf { it in CheckersRules.EMPTY..HIGHEST_PIECE } ?: CheckersRules.EMPTY
			}
			val legal = ViewJson.array(view, "legal")?.mapNotNull(::path)?.toTypedArray() ?: CheckersMoveInput.NO_PATHS
			val lastPath = path(view.get("lastPath"))
			return CheckersView(
				board = board,
				legal = legal,
				lastPath = lastPath,
				lastJumped = lastPath?.let(::jumped) ?: IntArray(0),
				quietPlies = ViewJson.int(view, "quietPlies")?.coerceIn(0, CheckersRules.QUIET_PLY_LIMIT) ?: 0,
				pendingPath = path(snapshot.pendingAction?.get("path")),
			)
		}

		fun ownerOf(piece: Int): Int = piece % 2

		fun isKing(piece: Int): Boolean = piece >= 2

		/** The square jumped when moving from [from] to [to], or -1 for a single step. */
		fun jumpedBetween(from: Int, to: Int): Int {
			val rows = to / CheckersRules.SIZE - from / CheckersRules.SIZE
			return if (rows == 2 || rows == -2) (from + to) / 2 else -1
		}

		private fun jumped(path: IntArray): IntArray =
			(1 until path.size).map { jumpedBetween(path[it - 1], path[it]) }.filter { it >= 0 }.toIntArray()

		private fun path(element: JsonElement?): IntArray? =
			ViewJson.ints(element)?.takeIf { squares -> squares.size >= 2 && squares.all { it in 0 until CheckersRules.CELLS } }
	}
}
