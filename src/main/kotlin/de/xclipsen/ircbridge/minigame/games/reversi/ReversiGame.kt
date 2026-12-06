package de.xclipsen.ircbridge.minigame.games.reversi

import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiAction
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiAi
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiRules
import de.xclipsen.ircbridge.minigame.games.reversi.logic.ReversiState
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/**
 * Reversi in the hub and the match screen. Seat 0 plays Black and seat 1 White (the engine's start position puts
 * them on the classic squares); whoever starts moves first regardless of colour, and the start swaps every game.
 */
object ReversiGame : VersusGameDefinition<ReversiState, ReversiAction> {
	/** The classic disc colours, kept just off pure black and white so both still read on the green felt. */
	const val BLACK_DISC = 0xFF1B1B1B.toInt()
	const val WHITE_DISC = 0xFFF0F0F0.toInt()

	/** Black's player-bar swatch is lifted to graphite: a true black square would vanish on the near-black window. */
	const val BLACK_SWATCH = 0xFF5A5A5A.toInt()

	/** The felt of a real Othello board, muted to sit inside the monochrome window; lines are the same green, darker. */
	const val FELT = 0xFF2E6B4D.toInt()
	const val FELT_LINE = 0xFF1B4432.toInt()

	/** The usual red dot on the last placed disc; it reads on black and on white discs alike. */
	const val LAST_MOVE_MARK = 0xFFE5604C.toInt()

	/** The felt green lifted so the hub's thin accent bar stays visible on the dark window. */
	private const val ACCENT = 0xFF57A97E.toInt()

	override val id: String = ReversiRules.id
	override val displayName: String = "Reversi"
	override val tagline: String = "Outflank and flip the board"
	override val ruleLines: List<String> = listOf(
		"Place a disc so it traps a straight line of your opponent's discs.",
		"Every trapped disc, in all eight directions, flips to your colour.",
		"No legal move? Your turn is skipped automatically.",
		"When neither side can move, the most discs wins. The first move swaps every game.",
	)
	override val accent: Int = ACCENT
	override val rules = ReversiRules
	override val ai = ReversiAi

	// A panda's black-and-white patches stand for the two disc colours; created lazily because items need the registries.
	private val icon by lazy { ItemStack(Items.PANDA_SPAWN_EGG) }

	override fun icon(): ItemStack = icon

	override fun createBoard(): BoardView = ReversiBoard()

	override fun seatLabel(seat: Int): String = if (seat == 0) "Black" else "White"

	override fun seatColor(seat: Int): Int = if (seat == 0) BLACK_SWATCH else WHITE_DISC

	/** Disc counts from the view's `counts`. */
	override fun scores(snapshot: MatchSnapshot): IntArray = ReversiView.of(snapshot).counts.copyOf()

	fun discColor(seat: Int): Int = if (seat == 0) BLACK_DISC else WHITE_DISC
}
