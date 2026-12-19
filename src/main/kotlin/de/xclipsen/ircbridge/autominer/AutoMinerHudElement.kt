package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.Tuple
import de.xclipsen.ircbridge.XclipsenHudElement
import de.xclipsen.ircbridge.XclipsenUiTokens
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * The Auto Miner's status while it runs: state, mode, blocks per minute, run time and, during the Mithril Gourmand, the
 * Tasty Mithril. Plain text with a shadow; the lines are built by the bot on ticks ([AutoMinerBot.hudLines]).
 */
object AutoMinerHudElement : XclipsenHudElement(
	id = "auto_miner_status",
	displayName = "Auto Miner Status",
) {
	private val SAMPLE = listOf("Auto Miner: Mining", "Mode: Gourmand (Fastest)", "Blocks/min: 52.4 (418)", "Runtime: 7:59", "Tasty Mithril: 12")

	private var measuredLines: List<String>? = null
	private var measuredFont: Font? = null
	private var measuredWidth = 0

	override fun isEnabled(config: BridgeConfig): Boolean = config.autoMinerModuleEnabled && config.autoMinerStatusHudEnabled

	override fun shouldDraw(config: BridgeConfig): Boolean = isEnabled(config) && AutoMinerBot.isRunning && AutoMinerBot.hudLines.isNotEmpty()

	override fun defaultY(context: GuiGraphicsExtractor): Float = 120f

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val font = Minecraft.getInstance().font
		val lines = if (example) SAMPLE else AutoMinerBot.hudLines
		if (lines !== measuredLines || font !== measuredFont) {
			measuredLines = lines
			measuredFont = font
			measuredWidth = lines.maxOfOrNull { font.width(it) } ?: 0
		}
		var y = 0
		for (index in lines.indices) {
			context.text(font, lines[index], 0, y, if (index == 0) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_PRIMARY, true)
			y += font.lineHeight + LINE_GAP
		}
		return measuredWidth.coerceAtLeast(1).toFloat() to (y - LINE_GAP).coerceAtLeast(font.lineHeight).toFloat()
	}

	private const val LINE_GAP = 1
}
