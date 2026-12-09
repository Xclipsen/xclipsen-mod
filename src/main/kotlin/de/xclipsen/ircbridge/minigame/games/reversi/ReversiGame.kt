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
	/** Night and pearl discs, the Purple Sky take on black and white; both keep their full contrast on the teal felt. */
	const val BLACK_DISC = 0xFF16112A.toInt()
	const val WHITE_DISC = 0xFFF2EEFA.toInt()

	/** Black's player-bar swatch is lifted to a dusky violet: a night-black square would vanish on the dark card. */
	const val BLACK_SWATCH = 0xFF4D4670.toInt()

	/** A deep teal felt, so the board is not yet another violet surface; lines are the same teal, darker. */
	const val FELT = 0xFF1C4E4B.toInt()
	const val FELT_LINE = 0xFF10332F.toInt()

	/** A coral dot on the last placed disc; it reads on night and pearl discs and stands apart from the teal felt. */
	const val LAST_MOVE_MARK = 0xFFFF7A6B.toInt()

	/** The felt teal lifted so the hub's thin accent bar stays visible on the dark window. */
	private const val ACCENT = 0xFF3FB8A8.toInt()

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
