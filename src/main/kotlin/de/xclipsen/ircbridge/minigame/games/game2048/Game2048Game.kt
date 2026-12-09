package de.xclipsen.ircbridge.minigame.games.game2048

import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.SoloGameDefinition
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048State
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Variant
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.gui.screens.Screen
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/** 2048 in the hub: a solo game on the classic 4×4 board with the best score and the biggest tile per account. */
object Game2048Game : SoloGameDefinition {
	const val ID = "2048"

	/** The gold of the 2048 tile; also the hub accent, the win banner and the frame of a won board. */
	const val GOAL_COLOR = 0xFFEDC22E.toInt()

	/** A dusky violet ink for the digits on the pearl 2 and 4 tiles; every bigger tile uses light digits. */
	const val DARK_DIGIT_COLOR = 0xFF4A4166.toInt()

	/**
	 * Tile colours by exponent (2 = 2¹ … 131072 = 2¹⁷, the largest tile a 4×4 board can hold): pearl and lavender
	 * for 2 and 4 so the small tiles sit in the Purple Sky family, then the classic orange-to-gold ramp every player
	 * knows. The classic near-black beyond 2048 would vanish on the dark board, so bigger tiles continue in violet,
	 * blue and teal. Exponent 0 (no tile) is the empty slot.
	 */
	private val TILE_COLORS = intArrayOf(
		BoardPainter.CELL,
		0xFFEDE8F7.toInt(),
		0xFFE2D8F5.toInt(),
		0xFFF2B179.toInt(),
		0xFFF59563.toInt(),
		0xFFF67C5F.toInt(),
		0xFFF65E3B.toInt(),
		0xFFEDCF72.toInt(),
		0xFFEDCC61.toInt(),
		0xFFEDC850.toInt(),
		0xFFEDC53F.toInt(),
		GOAL_COLOR,
		0xFFB884E8.toInt(),
		0xFF9A6CF0.toInt(),
		0xFF7B61F2.toInt(),
		0xFF5B7CF0.toInt(),
		0xFF3E9CE6.toInt(),
		0xFF2FB5C9.toInt(),
	)

	/** Exponent of the largest tile with its own colour. */
	val MAX_EXPONENT: Int = TILE_COLORS.lastIndex

	override val id: String = ID
	override val displayName: String = "2048"
	override val tagline: String = "Slide, merge, reach 2048"
	override val ruleLines: List<String> = listOf(
		"Slide every tile with the arrow keys, WASD, a mouse swipe or a click near a board edge.",
		"Two equal tiles that collide merge into one; the new tile's value is added to your score.",
		"Every move adds a 2 or a 4. Build the 2048 tile, then keep going for a bigger one.",
		"U, Backspace or Ctrl+Z takes back the last move. The game ends when no move is left.",
	)
	override val accent: Int = GOAL_COLOR

	// The gold block is the golden 2048 tile; created lazily because items need the registries.
	private val icon by lazy { ItemStack(Items.GOLD_BLOCK) }

	override fun icon(): ItemStack = icon

	override fun createScreen(parent: Screen?, controller: MinigameController): Screen = Game2048Screen(parent, controller)

	override fun bestSummary(controller: MinigameController): String? = Game2048Texts.bestSummary(
		controller.bestSolo(ID, scoreKey(Game2048Variant.DEFAULT)),
		controller.bestSolo(ID, tileKey(Game2048Variant.DEFAULT)),
	)

	override fun resetSession() = Game2048Session.reset()

	/** Progress key of the best score; the logic's permanent variant id. */
	fun scoreKey(variant: Game2048Variant): String = variant.id

	/** Progress key of the biggest tile ever built on [variant]. */
	fun tileKey(variant: Game2048Variant): String = "${variant.id}_tile"

	fun tileColor(exponent: Int): Int = TILE_COLORS[exponent.coerceIn(0, MAX_EXPONENT)]

	fun digitColor(exponent: Int): Int = if (exponent <= 2) DARK_DIGIT_COLOR else XclipsenUiTokens.NEBULA_TEXT_PRIMARY
}

/**
 * What survives closing the 2048 screen while the client runs: the game in progress, so leaving for the hub or an
 * accidental Escape keeps a long run, plus what the best-score bookkeeping needs across those visits.
 */
internal object Game2048Session {
	var game: Game2048State? = null

	/** Highest score [game] reached; undo can lower the score, but the best must keep what was achieved. */
	var peakScore: Int = 0

	/** Highest tile [game] reached, for the same reason. */
	var peakTile: Int = 0

	/** The stored best when [game] started, so "New best!" means beating earlier games, not an earlier save of this one. */
	var bestAtStart: Long? = null

	/** The run belongs to the account that played it: forgotten when the account changes. */
	fun reset() {
		game = null
		peakScore = 0
		peakTile = 0
		bestAtStart = null
	}
}
