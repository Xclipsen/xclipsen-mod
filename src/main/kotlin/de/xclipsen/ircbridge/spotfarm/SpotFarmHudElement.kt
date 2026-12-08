package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.Tuple
import de.xclipsen.ircbridge.XclipsenHudElement
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.loot.LootHud
import de.xclipsen.ircbridge.loot.LootScope
import de.xclipsen.ircbridge.loot.ProfitHudTable
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * The Spot Farming HUD: the shared loot layer's profit rows ([LootHud]: spot, kills per mob, coins, drops, profit, bot
 * time, price side) of the session, below the bot's state and target while it runs. Plain shadowed text in the shared
 * [ProfitHudTable] layout; the snapshot is built at most once per [REFRESH_MS] and a frame only draws the cached rows.
 * Shown while the bot runs and for [de.xclipsen.ircbridge.loot.LootTracker.HUD_LINGER_MS] after a stop.
 */
object SpotFarmHudElement : XclipsenHudElement(
	id = "spot_farm_stats",
	displayName = "Spot Farming",
) {
	private val table = ProfitHudTable(REFRESH_MS)

	override fun isEnabled(config: BridgeConfig): Boolean = config.spotFarmEnabled && config.spotFarmHudEnabled

	override fun shouldDraw(config: BridgeConfig): Boolean = isEnabled(config) && (SpotFarmBot.isRunning || SpotFarmStats.hudVisible())

	override fun defaultX(context: GuiGraphicsExtractor): Float = 4f

	override fun defaultY(context: GuiGraphicsExtractor): Float = 120f

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> =
		table.draw(context, example) { isExample -> content(isExample) }

	/** Rebuilds the rows on the next frame (a reset of the statistics). */
	fun invalidate() = table.invalidate()

	private fun content(example: Boolean): ProfitHudTable.Content {
		if (example) return withBotRows(LootHud.content(TITLE, LootHud.EXAMPLE), EXAMPLE_STATE, EXAMPLE_TARGET)
		val sellOffer = XclipsenIrcBridgeClient.instance?.config()?.spotFarmSellOfferPrices == true
		val content = LootHud.content(TITLE, SpotFarmStats.snapshot(LootScope.Session, sellOffer))
		if (!SpotFarmBot.isRunning) return content
		return withBotRows(content, stateText(SpotFarmBot.state), SpotFarmBot.targetLabel())
	}

	/** The bot's state and target above the loot rows. */
	private fun withBotRows(content: ProfitHudTable.Content, state: String, target: String): ProfitHudTable.Content {
		val rows = ArrayList<ProfitHudTable.Row>(content.rows.size + 2)
		rows += ProfitHudTable.Row(ProfitHudTable.label("State"), ProfitHudTable.text(state, ChatFormatting.AQUA), null)
		if (target.isNotEmpty()) rows += ProfitHudTable.Row(ProfitHudTable.label("Target"), ProfitHudTable.text(target, ChatFormatting.RED), null)
		rows += content.rows
		return ProfitHudTable.Content(content.title, rows)
	}

	internal fun stateText(state: SpotFarmBot.State): String = when (state) {
		SpotFarmBot.State.STOPPED -> "Stopped"
		SpotFarmBot.State.START -> "Starting"
		SpotFarmBot.State.WARP -> "Warping"
		SpotFarmBot.State.HOP -> "Changing lobby"
		SpotFarmBot.State.TRAVEL_TO_SPOT -> "Going to spot"
		SpotFarmBot.State.SEARCH -> "Searching"
		SpotFarmBot.State.APPROACH -> "Approaching"
		SpotFarmBot.State.ATTACK -> "Attacking"
		SpotFarmBot.State.PAUSE -> "On a break"
	}

	private const val TITLE = "Spot Farming"
	/** The snapshot (and so the rows) is rebuilt once a second. */
	private const val REFRESH_MS = 1_000L
	private const val EXAMPLE_STATE = "Attacking"
	private const val EXAMPLE_TARGET = "Golden Ghoul"
}
