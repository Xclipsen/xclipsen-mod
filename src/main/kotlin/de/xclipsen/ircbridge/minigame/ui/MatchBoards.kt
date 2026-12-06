package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchHandle
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import java.util.WeakHashMap

/**
 * The board of each match, shared by every match screen opened for it, so UI state in progress (e.g. Battleship's
 * fleet placement) survives leaving the match screen for the hub and coming back. The keys are weak: a board is
 * dropped together with its match handle. Client thread only.
 */
internal object MatchBoards {
	private val boards = WeakHashMap<MatchHandle, BoardView>()

	fun boardFor(handle: MatchHandle, definition: VersusGameDefinition<*, *>): BoardView = boards.getOrPut(handle) { definition.createBoard() }
}
