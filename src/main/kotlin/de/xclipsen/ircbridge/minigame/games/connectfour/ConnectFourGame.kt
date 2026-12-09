package de.xclipsen.ircbridge.minigame.games.connectfour

import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourAction
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourAi
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourRules
import de.xclipsen.ircbridge.minigame.games.connectfour.logic.ConnectFourState
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/**
 * Connect Four in the hub and the match screen. Colours stay with the seat for the whole match (seat 0 red, seat 1
 * yellow) while the starting seat swaps every game, so players keep their colour across rematches.
 */
object ConnectFourGame : VersusGameDefinition<ConnectFourState, ConnectFourAction> {
	/** The classic disc colours, saturated to glow on the indigo rack; they also differ strongly in lightness, so they stay apart for most colour blindness. */
	const val RED = 0xFFEF4B5E.toInt()
	const val YELLOW = 0xFFFFC94A.toInt()

	override val id: String = ConnectFourRules.id
	override val displayName: String = "Connect Four"
	override val tagline: String = "Drop discs, line up four"
	override val ruleLines: List<String> = listOf(
		"Take turns dropping a disc into one of the seven columns; it falls to the lowest free slot.",
		"Four of your discs in a row, column or diagonal win.",
		"A full board without four in a row is a draw. Who moves first swaps every game.",
	)
	override val accent: Int = RED
	override val rules = ConnectFourRules
	override val ai = ConnectFourAi

	// A dropper drops things into place, like a disc into a column; created lazily because items need the registries.
	private val icon by lazy { ItemStack(Items.DROPPER) }

	override fun icon(): ItemStack = icon

	override fun createBoard(): BoardView = ConnectFourBoard()

	override fun seatLabel(seat: Int): String = if (seat == 0) "Red" else "Yellow"

	override fun seatColor(seat: Int): Int = if (seat == 0) RED else YELLOW
}
