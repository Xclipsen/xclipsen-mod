package de.xclipsen.ircbridge.minigame.games.battleship

import de.xclipsen.ircbridge.minigame.client.BoardView
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.VersusGameDefinition
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipAction
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipAi
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipRules
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipState
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/**
 * Battleship in the hub and the match screen. Colours follow the local player's perspective: your fleet is always
 * cyan and the enemy's amber, whichever seat you play, so the two grids read the same in every match.
 */
object BattleshipGame : VersusGameDefinition<BattleshipState, BattleshipAction> {
	/** Your own fleet: a cool cyan that stays readable on the night-blue water and is never mistaken for the violet UI. */
	const val FRIENDLY_COLOR = 0xFF4FB6E8.toInt()

	/** The enemy fleet: warm amber, far from both the cyan fleet and the red hit markers. */
	const val ENEMY_COLOR = 0xFFF0A93E.toInt()

	override val id: String = BattleshipRules.id
	override val displayName: String = "Battleship"
	override val tagline: String = "Hide your fleet, sink theirs"
	override val ruleLines: List<String> = listOf(
		"Hide five ships (5, 4, 3, 3 and 2 long) on your 10×10 grid.",
		"Take turns firing at the enemy grid; a hit lets you fire again.",
		"Sink the whole enemy fleet before they sink yours.",
	)
	override val accent: Int = FRIENDLY_COLOR
	override val rules = BattleshipRules
	override val ai = BattleshipAi

	// Items need the registries, so the stacks are created on first use.
	private val icon by lazy { ItemStack(Items.OAK_BOAT) }

	/** Drawn on burning (hit but not yet sunk) ship cells when cells are large enough for a 16 px item. */
	internal val fireIcon by lazy { ItemStack(Items.FIRE_CHARGE) }

	override fun icon(): ItemStack = icon

	override fun createBoard(): BoardView = BattleshipBoard()

	override fun seatLabel(seat: Int): String = if (seat == 0) "Blue" else "Gold"

	override fun seatColor(seat: Int): Int = if (seat == 0) FRIENDLY_COLOR else ENEMY_COLOR

	/** "placing" / "ready" during setup, then how many of that seat's ships are still afloat. */
	override fun seatLabel(seat: Int, snapshot: MatchSnapshot): String = BattleshipView.of(snapshot).seatStatus(seat, snapshot.mySeat)

	override fun seatColor(seat: Int, snapshot: MatchSnapshot): Int = if (seat == snapshot.mySeat) FRIENDLY_COLOR else ENEMY_COLOR
}
