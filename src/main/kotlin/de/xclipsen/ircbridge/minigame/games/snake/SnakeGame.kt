package de.xclipsen.ircbridge.minigame.games.snake

import de.xclipsen.ircbridge.minigame.client.MinigameController
import de.xclipsen.ircbridge.minigame.client.SoloGameDefinition
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeSpeed
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeState
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeVariant
import net.minecraft.client.gui.screens.Screen
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/** Snake in the hub: a solo game on the classic 20×15 field with one best score (apples eaten). */
object SnakeGame : SoloGameDefinition {
	/** Snake green, bright behind the head and darker towards the tail, so the direction reads at a glance. */
	const val HEAD_COLOR = 0xFF9BE870.toInt()
	const val BODY_COLOR = 0xFF5FC44E.toInt()
	const val TAIL_COLOR = 0xFF2C7A38.toInt()

	/** The apple red, used for the small-cell apple and its glow. */
	const val APPLE_COLOR = 0xFFE5534B.toInt()

	/** The wall or body part the snake crashed into; brighter than the apple so it reads as an alarm. */
	const val CRASH_COLOR = 0xFFFF5A4E.toInt()

	/** A crashed snake fades to this dusky grey-violet, the Nebula disabled tone, so it reads as switched off. */
	const val DEAD_COLOR = 0xFF5E5878.toInt()

	/** A snake that fills the whole field shimmers in gold. */
	const val GOLD_COLOR = 0xFFF2C94C.toInt()

	const val ID = "snake"

	override val id: String = ID
	override val displayName: String = "Snake"
	override val tagline: String = "Eat apples, grow, don't crash"
	override val ruleLines: List<String> = SnakeVariant.DEFAULT.board.let { board ->
		listOf(
			"Steer with the arrow keys or WASD; your first key starts the run.",
			"Every apple makes the snake one longer. Walls and its own body end the run.",
			"Every ${SnakeSpeed.LENGTH_PER_LEVEL} apples it gets faster. Fill the whole ${board.width}×${board.height} field to win.",
			"Space or P pauses; leaving the window pauses too.",
		)
	}
	override val accent: Int = BODY_COLOR

	// Created lazily because items need the registries.
	private val icon by lazy { ItemStack(Items.APPLE) }

	/** The food on the field; the apple is what every Snake eats. */
	internal val appleIcon: ItemStack get() = icon

	override fun icon(): ItemStack = icon

	override fun createScreen(parent: Screen?, controller: MinigameController): Screen = SnakeScreen(parent, controller)

	override fun bestSummary(controller: MinigameController): String? =
		SnakeTexts.bestSummary(controller.bestSolo(ID, SnakeVariant.DEFAULT.id))

	override fun resetSession() = SnakeSession.reset()
}

/**
 * What survives closing the Snake screen while the client runs: an unfinished game, kept paused, so an accidental
 * Escape or a trip to the hub does not end a long run.
 */
internal object SnakeSession {
	var game: SnakeState? = null

	/** The stored best when [game] started, so "New best!" means beating earlier runs, not an earlier save of this one. */
	var bestAtStart: Long? = null

	/** The run belongs to the account that played it: forgotten when the account changes. */
	fun reset() {
		game = null
		bestAtStart = null
	}
}
