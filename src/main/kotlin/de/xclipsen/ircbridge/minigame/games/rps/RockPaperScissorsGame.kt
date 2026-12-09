package de.xclipsen.ircbridge.minigame.games.rps

import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.client.OptionChoice
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsAction
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsAi
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsRules
import de.xclipsen.ircbridge.minigame.games.rps.logic.RockPaperScissorsState
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/**
 * Rock Paper Scissors in the hub and the match screen. The game has no pieces, so the board is drawn from the local
 * seat's side: you are always sky cyan on the left, the opponent coral on the right. Choices are shown as Minecraft
 * items: cobblestone, paper and shears.
 */
object RockPaperScissorsGame : VersusGameDefinition<RockPaperScissorsState, RockPaperScissorsAction> {
	/** Your side and the opponent's: cool sky cyan against warm coral, apart for the common colour blindnesses. */
	const val YOU_COLOR = 0xFF5CC8F5.toInt()
	const val RIVAL_COLOR = 0xFFFF8A65.toInt()

	/** Face-up cards are pearl, so the item icons read clearly on the dark violet window. */
	const val CARD_FACE = 0xFFEDE8F7.toInt()

	/** The choice's name printed on a face-up card: a dark violet-grey ink on the pearl face. */
	const val CARD_INK = 0xFF3A3354.toInt()

	/** Face-down cards are deep indigo with a lighter violet trim, clearly apart from the empty slot of your own card. */
	const val CARD_BACK = 0xFF2A2350.toInt()
	const val CARD_BACK_TRIM = 0xFF5A4C9A.toInt()

	/** Trophy gold: a match is a short best-of race; it also keeps the hub accent apart from the other games. */
	private const val ACCENT = 0xFFE2B44F.toInt()

	override val id: String = RockPaperScissorsRules.id
	override val displayName: String = "Rock Paper Scissors"
	override val tagline: String = "Pick in secret, outguess your rival"
	override val ruleLines: List<String> = listOf(
		"Both players pick rock, paper or scissors at the same time; picks stay hidden until both have chosen.",
		"Rock crushes scissors, scissors cut paper, paper covers rock. A tie scores nobody.",
		"The first to 2, 3 or 4 points wins the match.",
	)
	override val accent: Int = ACCENT
	override val rules = RockPaperScissorsRules
	override val ai = RockPaperScissorsAi

	// Items need the registries, so the stacks are created on first use.
	private val icon by lazy { ItemStack(Items.SHEARS) }
	private val choiceIcons by lazy { arrayOf(ItemStack(Items.COBBLESTONE), ItemStack(Items.PAPER), ItemStack(Items.SHEARS)) }

	private val winsChoice = OptionChoice(
		key = "winsNeeded",
		label = "First to",
		values = RockPaperScissorsRules.WINS_NEEDED_CHOICES.map { OptionChoice.OptionValue(it.toString(), JsonPrimitive(it)) },
		defaultIndex = RockPaperScissorsRules.WINS_NEEDED_CHOICES.indexOf(RockPaperScissorsRules.DEFAULT_WINS_NEEDED),
	)

	override fun icon(): ItemStack = icon

	override fun createBoard(): BoardView = RockPaperScissorsBoard()

	/** Both seats play the same hand, so there is no piece name; see the snapshot overload. */
	override fun seatLabel(seat: Int): String = ""

	override fun seatColor(seat: Int): Int = if (seat == 0) YOU_COLOR else RIVAL_COLOR

	/** The player bar's label slot shows who has locked in this round, the only thing known about a hidden pick. */
	override fun seatLabel(seat: Int, snapshot: MatchSnapshot): String {
		if (snapshot.status != MatchStatus.ACTIVE) return ""
		val side = if (seat == snapshot.mySeat) 0 else 1
		return if (RockPaperScissorsView.of(snapshot).chosen[side]) READY_LABEL else ""
	}

	override fun seatColor(seat: Int, snapshot: MatchSnapshot): Int = if (seat == snapshot.mySeat) YOU_COLOR else RIVAL_COLOR

	override fun defaultOptions(): JsonObject = RockPaperScissorsRules.options(RockPaperScissorsRules.DEFAULT_WINS_NEEDED)

	override fun optionChoices(): List<OptionChoice> = listOf(winsChoice)

	/** The item shown for [choice] on cards, tiles and in the history. */
	fun choiceIcon(choice: RpsChoice): ItemStack = choiceIcons[choice.ordinal]

	private const val READY_LABEL = "ready"
}
