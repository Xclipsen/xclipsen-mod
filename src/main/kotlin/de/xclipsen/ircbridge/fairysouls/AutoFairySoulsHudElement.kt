package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.TrackerHud
import de.xclipsen.ircbridge.Tuple
import de.xclipsen.ircbridge.XclipsenHudElement
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.GuiGraphicsExtractor

/** What Auto Fairy Souls is doing, the island, its soul and the island's count, while the bot runs. */
internal object AutoFairySoulsHudElement : XclipsenHudElement(id = "auto_fairy_souls", displayName = "Auto Fairy Souls") {
	private val hud = TrackerHud.Cache { example ->
		if (example) layout("On the way", "Hub, 2 of 9", "92 84 36", "80/81") else layout(AutoFairySoulsBot.doing, AutoFairySoulsBot.placeLabel, AutoFairySoulsBot.soulLabel, AutoFairySoulsBot.countLabel)
	}

	override fun isEnabled(config: BridgeConfig): Boolean = config.autoFairySoulsModuleEnabled && config.autoFairySoulsHudEnabled

	override fun shouldDraw(config: BridgeConfig): Boolean = isEnabled(config) && AutoFairySoulsBot.isRunning

	override fun defaultX(context: GuiGraphicsExtractor): Float = 4f

	override fun defaultY(context: GuiGraphicsExtractor): Float = 120f

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> = hud.draw(context, example)

	private fun layout(doing: String, place: String?, soul: String?, count: String?): TrackerHud.Layout {
		val rows = ArrayList<TrackerHud.Row>()
		rows += row("Doing", doing, ChatFormatting.AQUA)
		if (place != null) rows += row("Island", place, ChatFormatting.YELLOW)
		if (soul != null) rows += row("Soul", soul, ChatFormatting.LIGHT_PURPLE)
		if (count != null) rows += row("Found", count, ChatFormatting.GREEN)
		return TrackerHud.layout(TrackerHud.title(AutoFairySoulsBot.LABEL, running = true), rows)
	}

	private fun row(label: String, value: String, color: ChatFormatting) = TrackerHud.Row(TrackerHud.label(label), TrackerHud.text(value, color))
}
