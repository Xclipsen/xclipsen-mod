package de.xclipsen.ircbridge.minigame.games.checkers

import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersAction
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersAi
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersRules
import de.xclipsen.ircbridge.minigame.games.checkers.logic.CheckersState
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/** English draughts in the hub and the match screen. Seat 0 plays Red from the bottom, seat 1 White from the top. */
object CheckersGame : VersusGameDefinition<CheckersState, CheckersAction> {
	/** Warm ruby against cool ivory: they differ in hue and in brightness, so they stay apart for colour blindness too. */
	const val RED = 0xFFE04A5A.toInt()

	/** Ivory with a violet tint rather than pure white, so White's pieces sit in the Purple Sky light without glaring. */
	const val WHITE = 0xFFF1EAF8.toInt()

	/** Darker sides of the pieces that give them visible thickness on the board. */
	const val RED_EDGE = 0xFF8A2433.toInt()
	const val WHITE_EDGE = 0xFF9A90B4.toInt()

	/** Crowns in bright gold on Red and in deeper gold on White, so a king stands out on both. */
	const val CROWN_ON_RED = 0xFFF6C945.toInt()
	const val CROWN_ON_WHITE = 0xFFC08A12.toInt()

	override val id: String = CheckersRules.id
	override val displayName: String = "Checkers"
	override val tagline: String = "Jump, capture, crown your kings"
	override val ruleLines: List<String> = listOf(
		"Move a piece one square diagonally forward onto a free dark square.",
		"Jump over an enemy piece to capture it. Captures are mandatory, and a multi-jump must be finished.",
		"A piece that reaches the far row becomes a king and may also move backwards.",
		"Leave your opponent without a move to win. 40 moves in a row (20 each) without a capture or a new king is a draw.",
	)
	override val accent: Int = RED
	override val rules = CheckersRules
	override val ai = CheckersAi

	// "King me": a golden helmet stands in for the crown; created lazily because items need the registries.
	private val icon by lazy { ItemStack(Items.GOLDEN_HELMET) }

	override fun icon(): ItemStack = icon

	override fun createBoard(): BoardView = CheckersBoard()

	override fun seatLabel(seat: Int): String = if (seat == 0) "Red" else "White"

	override fun seatColor(seat: Int): Int = if (seat == 0) RED else WHITE

	fun edgeColor(seat: Int): Int = if (seat == 0) RED_EDGE else WHITE_EDGE

	fun crownColor(seat: Int): Int = if (seat == 0) CROWN_ON_RED else CROWN_ON_WHITE

	/** The player bar shows how many enemy pieces each seat has captured. */
	override fun scores(snapshot: MatchSnapshot): IntArray {
		val counts = CheckersView.of(snapshot).pieceCounts
		return IntArray(2) { seat -> (CheckersView.PIECES_PER_SIDE - counts[1 - seat]).coerceAtLeast(0) }
	}
}
