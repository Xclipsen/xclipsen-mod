package de.xclipsen.ircbridge.minigame.games.dotsandboxes

import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.OptionChoice
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesAction
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesAi
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesGeometry
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesRules
import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesState
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/**
 * Dots and Boxes in the hub and the match screen. Colours stay with the seat for the whole match (seat 0 blue, seat 1
 * red), like two pens on paper, so both players see the same board; claimed boxes carry the seat's gem.
 */
object DotsAndBoxesGame : VersusGameDefinition<DotsAndBoxesState, DotsAndBoxesAction> {
	/** Cyan and coral inks: they differ in hue for every common colour blindness, stay off the violet board and match the lapis and redstone gems. */
	const val BLUE = 0xFF5CC8F5.toInt()
	const val RED = 0xFFFF6B6B.toInt()

	override val id: String = DotsAndBoxesRules.id
	override val displayName: String = "Dots and Boxes"
	override val tagline: String = "Close a box, draw again"
	override val ruleLines: List<String> = listOf(
		"Take turns drawing a line between two neighbouring dots.",
		"Draw the fourth side of a box to claim it, then draw again.",
		"Once every line is drawn, the most boxes wins; equal boxes is a draw.",
		"Play on 3×3, 4×4 or 5×5 boxes. Who starts swaps every game.",
	)
	override val accent: Int = BLUE
	override val rules = DotsAndBoxesRules
	override val ai = DotsAndBoxesAi

	// A book and quill: the pencil-and-paper classic. Items need the registries, so the stacks are created on first use.
	private val icon by lazy { ItemStack(Items.WRITABLE_BOOK) }

	/** What each seat leaves in the boxes it claims: lapis for blue, redstone for red. */
	private val claimIcons by lazy { arrayOf(ItemStack(Items.LAPIS_LAZULI), ItemStack(Items.REDSTONE)) }

	private val sizeChoice = OptionChoice(
		key = "size",
		label = "Board",
		values = DotsAndBoxesGeometry.SIZES.map { OptionChoice.OptionValue("$it×$it", JsonPrimitive(it)) },
		defaultIndex = DotsAndBoxesGeometry.SIZES.indexOf(DotsAndBoxesGeometry.DEFAULT_SIZE),
	)

	override fun icon(): ItemStack = icon

	override fun createBoard(): BoardView = DotsAndBoxesBoard()

	override fun seatLabel(seat: Int): String = if (seat == 0) "Blue" else "Red"

	override fun seatColor(seat: Int): Int = if (seat == 0) BLUE else RED

	override fun defaultOptions(): JsonObject = DotsAndBoxesRules.options(DotsAndBoxesGeometry.DEFAULT_SIZE)

	override fun optionChoices(): List<OptionChoice> = listOf(sizeChoice)

	fun claimIcon(seat: Int): ItemStack = claimIcons[seat.coerceIn(0, 1)]
}
