package de.xclipsen.ircbridge.minigame

import de.xclipsen.ircbridge.minigame.client.MinigameDefinition
import de.xclipsen.ircbridge.minigame.client.SoloGameDefinition
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import de.xclipsen.ircbridge.minigame.games.battleship.BattleshipGame
import de.xclipsen.ircbridge.minigame.games.checkers.CheckersGame
import de.xclipsen.ircbridge.minigame.games.connectfour.ConnectFourGame
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.DotsAndBoxesGame
import de.xclipsen.ircbridge.minigame.games.game2048.Game2048Game
import de.xclipsen.ircbridge.minigame.games.memory.MemoryGame
import de.xclipsen.ircbridge.minigame.games.minesweeper.MinesweeperGame
import de.xclipsen.ircbridge.minigame.games.reversi.ReversiGame
import de.xclipsen.ircbridge.minigame.games.rps.RockPaperScissorsGame
import de.xclipsen.ircbridge.minigame.games.snake.SnakeGame
import de.xclipsen.ircbridge.minigame.games.tictactoe.TicTacToeGame
import de.xclipsen.ircbridge.minigame.games.ultimatettt.UltimateTicTacToeGame

/** Every game the client offers. Registration order is the hub order: versus games first, then solo games. */
object MinigameCatalog {
	val all: List<MinigameDefinition> = listOf(
		TicTacToeGame,
		ConnectFourGame,
		UltimateTicTacToeGame,
		ReversiGame,
		CheckersGame,
		BattleshipGame,
		DotsAndBoxesGame,
		RockPaperScissorsGame,
		MemoryGame,
		MinesweeperGame,
		Game2048Game,
		SnakeGame,
	)

	private val byId: Map<String, MinigameDefinition> = all.associateBy { it.id }

	val versusGames: List<VersusGameDefinition<*, *>> = all.filterIsInstance<VersusGameDefinition<*, *>>()

	val soloGames: List<SoloGameDefinition> = all.filterIsInstance<SoloGameDefinition>()

	fun find(id: String): MinigameDefinition? = byId[id]

	fun versus(id: String): VersusGameDefinition<*, *>? = byId[id] as? VersusGameDefinition<*, *>

	fun solo(id: String): SoloGameDefinition? = byId[id] as? SoloGameDefinition

	/** The display name, or the raw id for games this client does not know (e.g. from a newer client). */
	fun displayName(id: String): String = byId[id]?.displayName ?: id
}
