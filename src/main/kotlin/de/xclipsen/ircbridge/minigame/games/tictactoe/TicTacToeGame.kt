package de.xclipsen.ircbridge.minigame.games.tictactoe

import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import de.xclipsen.ircbridge.minigame.games.tictactoe.logic.TicTacToeAction
import de.xclipsen.ircbridge.minigame.games.tictactoe.logic.TicTacToeAi
import de.xclipsen.ircbridge.minigame.games.tictactoe.logic.TicTacToeRules
import de.xclipsen.ircbridge.minigame.games.tictactoe.logic.TicTacToeState
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/** Tic-Tac-Toe in the hub and the match screen. The starting seat plays X, so labels follow the view's `marks`. */
object TicTacToeGame : VersusGameDefinition<TicTacToeState, TicTacToeAction> {
	/** X is a warm rose and O a cool sky cyan: both stay off the violet board and apart from each other (also for most colour blindness). */
	const val X_COLOR = 0xFFFF7A90.toInt()
	const val O_COLOR = 0xFF5CC8F5.toInt()

	override val id: String = TicTacToeRules.id
	override val displayName: String = "Tic-Tac-Toe"
	override val tagline: String = "Three in a row wins"
	override val ruleLines: List<String> = listOf(
		"Take turns placing your mark on the 3×3 grid.",
		"Three marks in a row, column or diagonal win; a full board is a draw.",
		"X always moves first; the first move swaps every game.",
	)
	override val accent: Int = X_COLOR
	override val rules = TicTacToeRules
	override val ai = TicTacToeAi

	// The crafting table's 3×3 grid; created lazily because items need the registries.
	private val icon by lazy { ItemStack(Items.CRAFTING_TABLE) }

	override fun icon(): ItemStack = icon

	override fun createBoard(): BoardView = TicTacToeBoard()

	override fun seatLabel(seat: Int): String = if (seat == 0) "X" else "O"

	override fun seatColor(seat: Int): Int = markColor(seatLabel(seat))

	override fun seatLabel(seat: Int, snapshot: MatchSnapshot): String = TicTacToeView.of(snapshot).marks[seat.coerceIn(0, 1)]

	override fun seatColor(seat: Int, snapshot: MatchSnapshot): Int = markColor(seatLabel(seat, snapshot))

	fun markColor(mark: String): Int = if (mark == "O") O_COLOR else X_COLOR
}
