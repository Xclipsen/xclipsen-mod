package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.TrackerFormat
import de.xclipsen.ircbridge.TrackerHud
import de.xclipsen.ircbridge.Tuple
import de.xclipsen.ircbridge.XclipsenHudElement
import de.xclipsen.ircbridge.loot.LootHud
import de.xclipsen.ircbridge.loot.LootScope
import de.xclipsen.ircbridge.loot.LootTracker
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * What Mob Killing is doing, its mob, the slayer quest and the Rift Time left, above the session's kills, coins or Motes and drops ([LootHud]). Shown
 * while the bot runs, and the loot for a while after.
 */
internal object MobKillingHudElement : XclipsenHudElement(id = "mob_killing", displayName = "Mob Killing") {
	private val hud = TrackerHud.Cache { example ->
		if (example) {
			layout("Fighting", "Crypt Ghoul", null, -1, example = true)
		} else {
			layout(MobKillingBot.doing, MobKillingBot.targetLabel, MobKillingBot.questLabel, MobKillingBot.riftSeconds, example = false)
		}
	}

	override fun isEnabled(config: BridgeConfig): Boolean = config.mobKillingModuleEnabled && config.mobKillingHudEnabled

	override fun shouldDraw(config: BridgeConfig): Boolean = isEnabled(config) && (MobKillingBot.isRunning || LootTracker.hudVisible())

	override fun defaultX(context: GuiGraphicsExtractor): Float = 4f

	override fun defaultY(context: GuiGraphicsExtractor): Float = 120f

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> = hud.draw(context, example)

	private fun layout(doing: String, target: String?, quest: String?, riftSeconds: Int, example: Boolean): TrackerHud.Layout {
		val loot = if (example) LootHud.EXAMPLE else LootTracker.snapshot(LootScope.Session, sellOffer = false)
		val rows = ArrayList<TrackerHud.Row>()
		if (example || MobKillingBot.isRunning) {
			rows += row("Doing", doing, ChatFormatting.AQUA)
			if (target != null) rows += row("Mob", target, ChatFormatting.RED)
			if (quest != null) rows += row("Slayer", quest, ChatFormatting.DARK_PURPLE)
			if (riftSeconds >= 0) rows += row("Rift Time", TrackerFormat.duration(riftSeconds * 1000L), ChatFormatting.GREEN)
		}
		return TrackerHud.layout(TrackerHud.title(MobKillingBot.LABEL, loot.running), rows + LootHud.rows(loot))
	}

	private fun row(label: String, value: String, color: ChatFormatting) = TrackerHud.Row(TrackerHud.label(label), TrackerHud.text(value, color))
}
