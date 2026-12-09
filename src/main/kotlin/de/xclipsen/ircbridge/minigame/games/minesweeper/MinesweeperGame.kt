package de.xclipsen.ircbridge.minigame.games.minesweeper

import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.SoloGameDefinition
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperState
import de.xclipsen.ircbridge.minigame.games.minesweeper.logic.MinesweeperVariant
import net.minecraft.client.gui.screens.Screen
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/** Minesweeper in the hub: a solo game with the three classic difficulties and best times per difficulty. */
object MinesweeperGame : SoloGameDefinition {
	/** The classic red flag; also the game's hub accent. */
	const val FLAG_COLOR = 0xFFE5534B.toInt()

	/** Background of the mine that went off: a deep red that keeps the light mine and the flash readable. */
	const val EXPLODED_COLOR = 0xFFB5302A.toInt()

	/** The cross over a flag that sat on a safe cell after a loss; brighter than the flag so it reads on top of it. */
	const val WRONG_FLAG_COLOR = 0xFFFF6B5E.toInt()

	/** Mines use the light Nebula text colour, so they stand out on the dark open cells and on the red explosion. */
	const val MINE_COLOR = XclipsenUiTokens.NEBULA_TEXT_PRIMARY

	/**
	 * Colours of the numbers 1-8: the classic Minesweeper hues (blue, green, red, navy, maroon, teal, black, grey),
	 * brightened for the dark board so every number keeps its familiar colour and stays readable.
	 */
	private val NUMBER_COLORS = intArrayOf(
		XclipsenUiTokens.NEBULA_TEXT_PRIMARY,
		0xFF6FAEFF.toInt(),
		0xFF79D279.toInt(),
		0xFFFF7468.toInt(),
		0xFFA98CFF.toInt(),
		0xFFF0A24E.toInt(),
		0xFF4FD1C5.toInt(),
		XclipsenUiTokens.NEBULA_TEXT_PRIMARY,
		XclipsenUiTokens.NEBULA_TEXT_MUTED,
	)

	const val ID = "minesweeper"

	override val id: String = ID
	override val displayName: String = "Minesweeper"
	override val tagline: String = "Clear the field without a bang"
	override val ruleLines: List<String> = listOf(
		"Open every safe cell. A number shows how many of its 8 neighbours hide a mine.",
		"Right-click, Shift-click or F flags a mine; the first cell you open is always safe.",
		"Click a number that has all its flags to open its other neighbours at once.",
		"Beat your best time on Beginner, Intermediate and Expert.",
	)
	override val accent: Int = FLAG_COLOR

	// Created lazily because items need the registries.
	private val icon by lazy { ItemStack(Items.TNT) }

	/** The mine face; TNT reads as "explosive" to every Minecraft player. */
	internal val mineIcon: ItemStack get() = icon

	override fun icon(): ItemStack = icon

	override fun createScreen(parent: Screen?, controller: MinigameController): Screen = MinesweeperScreen(parent, controller)

	override fun bestSummary(controller: MinigameController): String? = MinesweeperTexts.bestSummary(
		MinesweeperVariant.entries.mapNotNull { variant -> controller.bestSolo(ID, variant.id)?.let { variant.label to it } },
	)

	override fun resetSession() = MinesweeperSession.reset()

	fun numberColor(number: Int): Int = NUMBER_COLORS[number.coerceIn(0, NUMBER_COLORS.lastIndex)]
}

/**
 * What survives closing the Minesweeper screen while the client runs: the chosen difficulty and an unfinished game,
 * so an accidental Escape does not throw away a long Expert run. The timer does not run while the screen is closed,
 * and the field is not visible then either.
 */
internal object MinesweeperSession {
	var variant: MinesweeperVariant = MinesweeperVariant.DEFAULT
	var game: MinesweeperState? = null

	/** The field belongs to the account that played it; the chosen difficulty is only a UI preference and stays. */
	fun reset() {
		game = null
	}
}
