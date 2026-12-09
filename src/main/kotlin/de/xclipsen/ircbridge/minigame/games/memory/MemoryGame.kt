package de.xclipsen.ircbridge.minigame.games.memory

import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.OptionChoice
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryAction
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryAi
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryLayout
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryRules
import de.xclipsen.ircbridge.minigame.games.memory.logic.MemoryState
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/**
 * Memory in the hub and the match screen. Colours stay with the seat for the whole match, like Connect Four, so both
 * players see the same table; card values are shown as Minecraft items.
 */
object MemoryGame : VersusGameDefinition<MemoryState, MemoryAction> {
	/**
	 * Seat colours: a cool sky cyan against a warm orange, apart for the common colour blindnesses and clearly off the
	 * violet card backs and the Purple Sky board.
	 */
	const val BLUE = 0xFF5CC8F5.toInt()
	const val ORANGE = 0xFFFFA24A.toInt()

	/** Face-down cards are a deep Purple Sky violet, so the unknown cards read as one surface on the dark well. */
	const val CARD_BACK = 0xFF3B2F78.toInt()
	const val CARD_BACK_HOVER = 0xFF4E3F9C.toInt()

	/** The inner frame and diamond emblem of a card back: a lighter violet of the same hue. */
	const val CARD_BACK_TRIM = 0xFF7B68D0.toInt()

	/** Face-up cards are a violet-tinted pearl: items are drawn for light slots, and these are the cards to memorise. */
	const val CARD_FACE = 0xFFEDE8F7.toInt()

	/** Matched cards sink to a night-violet tile tinted with the taker's colour, so the cards still in play stand out. */
	const val MATCHED_FACE = 0xFF1E1934.toInt()

	/** The violet lifted so the hub's thin accent bar stays visible on the dark window. */
	private const val ACCENT = 0xFF8C7DDB.toInt()

	override val id: String = MemoryRules.id
	override val displayName: String = "Memory"
	override val tagline: String = "Remember the cards, find the pairs"
	override val ruleLines: List<String> = listOf(
		"Flip two cards per turn. A matching pair is yours and you flip again.",
		"No match: the turn passes, and both cards stay up until the next flip turns them face down.",
		"Remember every card you see. Most pairs wins; equal pairs is a draw.",
		"Play with 8, 12 or 18 pairs. Who starts swaps every game.",
	)
	override val accent: Int = ACCENT
	override val rules = MemoryRules
	override val ai = MemoryAi

	// An Eye of Ender: seeing and remembering. Items need the registries, so the stacks are created on first use.
	private val icon by lazy { ItemStack(Items.ENDER_EYE) }

	/**
	 * Card faces by value. Small tables use only the first values, so the first eight differ most in colour and
	 * shape, the next four come second. None of them depends on the world (no compass or clock).
	 */
	private val faces by lazy {
		arrayOf(
			ItemStack(Items.DIAMOND),
			ItemStack(Items.EMERALD),
			ItemStack(Items.GOLD_INGOT),
			ItemStack(Items.REDSTONE),
			ItemStack(Items.AMETHYST_SHARD),
			ItemStack(Items.CARROT),
			ItemStack(Items.FEATHER),
			ItemStack(Items.SLIME_BALL),
			ItemStack(Items.COOKIE),
			ItemStack(Items.HEART_OF_THE_SEA),
			ItemStack(Items.IRON_SWORD),
			ItemStack(Items.TNT),
			ItemStack(Items.NETHER_STAR),
			ItemStack(Items.TOTEM_OF_UNDYING),
			ItemStack(Items.BLAZE_ROD),
			ItemStack(Items.BOW),
			ItemStack(Items.CAKE),
			ItemStack(Items.PUFFERFISH),
		)
	}

	/** The main colour of each face item, used as a plain swatch when cards are too small for an icon. */
	private val faceColors = intArrayOf(
		0xFF4AEDD9.toInt(), 0xFF17C45A.toInt(), 0xFFF5D53B.toInt(), 0xFFD42A2A.toInt(), 0xFFA66FD9.toInt(), 0xFFF28B1A.toInt(),
		0xFFF4F4F4.toInt(), 0xFF84CC5C.toInt(), 0xFFA8683A.toInt(), 0xFF2D6CD2.toInt(), 0xFFA9A9A9.toInt(), 0xFFB8321F.toInt(),
		0xFFFFF7C8.toInt(), 0xFFD8C25A.toInt(), 0xFFFFB31F.toInt(), 0xFF7A5230.toInt(), 0xFFF3E4D6.toInt(), 0xFFE8C33C.toInt(),
	)

	private val pairsChoice = OptionChoice(
		key = "pairs",
		label = "Pairs",
		values = MemoryLayout.entries.map { OptionChoice.OptionValue(it.pairs.toString(), JsonPrimitive(it.pairs)) },
		defaultIndex = MemoryLayout.entries.indexOf(MemoryLayout.DEFAULT),
	)

	override fun icon(): ItemStack = icon

	override fun createBoard(): BoardView = MemoryBoard()

	override fun seatLabel(seat: Int): String = if (seat == 0) "Blue" else "Orange"

	override fun seatColor(seat: Int): Int = if (seat == 0) BLUE else ORANGE

	override fun defaultOptions(): JsonObject = MemoryRules.options(MemoryLayout.DEFAULT)

	override fun optionChoices(): List<OptionChoice> = listOf(pairsChoice)

	/** The item shown for card [value], or null for a value this client has no face for. */
	fun face(value: Int): ItemStack? = faces.getOrNull(value)

	fun faceColor(value: Int): Int = faceColors.getOrElse(value) { UNKNOWN_FACE }

	/** A muted lavender grey for values a newer server might send; the card still shows as face-up. */
	private const val UNKNOWN_FACE = 0xFF6E6690.toInt()
}
