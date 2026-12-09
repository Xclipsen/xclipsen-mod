package de.xclipsen.ircbridge.minigame.games.ultimatettt

import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import de.xclipsen.ircbridge.minigame.games.tictactoe.TicTacToeGame
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeAction
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeAi
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeRules
import de.xclipsen.ircbridge.minigame.games.ultimatettt.logic.UltimateTicTacToeState
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/**
 * Ultimate Tic-Tac-Toe in the hub and the match screen. As in Tic-Tac-Toe the starting seat plays X, so labels and
 * colours follow the view's `marks`; the player bar's score counts the small boards each seat has won.
 */
object UltimateTicTacToeGame : VersusGameDefinition<UltimateTicTacToeState, UltimateTicTacToeAction> {
	/** The marks keep Tic-Tac-Toe's warm X and cool O, so players read both games the same way. */
	const val X_COLOR = TicTacToeGame.X_COLOR
	const val O_COLOR = TicTacToeGame.O_COLOR

	override val id: String = UltimateTicTacToeRules.id
	override val displayName: String = "Ultimate Tic-Tac-Toe"
	override val tagline: String = "Nine boards, one big game"
	override val ruleLines: List<String> = listOf(
		"Nine small Tic-Tac-Toe boards make up one big board.",
		"The cell you mark sends your opponent to the board in the same spot: a top-right cell means the top-right board.",
		"If that board is already won or full, they may play in any open board.",
		"Win a small board to claim it; three claimed boards in a row win. Drawn boards count for nobody.",
		"X always moves first; the first move swaps every game.",
	)

	/** O's cyan, while Tic-Tac-Toe shows X's colour, so the two related games sit side by side as a pair in the hub. */
	override val accent: Int = O_COLOR
	override val rules = UltimateTicTacToeRules
	override val ai = UltimateTicTacToeAi

	// The crafter is the bigger relative of Tic-Tac-Toe's crafting table; created lazily because items need the registries.
	private val icon by lazy { ItemStack(Items.CRAFTER) }

	override fun icon(): ItemStack = icon

	override fun createBoard(): BoardView = UltimateTicTacToeBoard()

	override fun seatLabel(seat: Int): String = if (seat == 0) "X" else "O"

	override fun seatColor(seat: Int): Int = markColor(seatLabel(seat))

	override fun seatLabel(seat: Int, snapshot: MatchSnapshot): String = UltimateTicTacToeView.of(snapshot).markOf(seat)

	override fun seatColor(seat: Int, snapshot: MatchSnapshot): Int = UltimateTicTacToeView.of(snapshot).colorOf(seat)

	/** Small boards won per seat. */
	override fun scores(snapshot: MatchSnapshot): IntArray = UltimateTicTacToeView.of(snapshot).wonCounts.copyOf()

	fun markColor(mark: String): Int = if (mark == "O") O_COLOR else X_COLOR
}
