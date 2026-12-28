package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.Tuple
import de.xclipsen.ircbridge.XclipsenHudElement
import de.xclipsen.ircbridge.XclipsenUiTokens
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * The status of one mining module while it runs: state, mode, blocks per minute, run time and the module's own lines
 * (the Tasty Mithril, the commission). Plain text with a shadow; the engine builds the lines on ticks
 * ([AutoMinerBot.hudLines]), and only the element of the running module draws them.
 */
internal open class MinerHudElement(
	id: String,
	displayName: String,
	private val module: MinerDriver,
	private val sample: List<String>,
	private val enabled: (BridgeConfig) -> Boolean,
) : XclipsenHudElement(id = id, displayName = displayName) {
	private var measuredLines: List<String>? = null
	private var measuredFont: Font? = null
	private var measuredWidth = 0

	override fun isEnabled(config: BridgeConfig): Boolean = enabled(config)

	override fun shouldDraw(config: BridgeConfig): Boolean =
		isEnabled(config) && AutoMinerBot.isRunning(module) && AutoMinerBot.hudLines.isNotEmpty()

	override fun defaultY(context: GuiGraphicsExtractor): Float = 120f

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val font = Minecraft.getInstance().font
		val lines = if (example) sample else AutoMinerBot.hudLines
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

	private companion object {
		const val LINE_GAP = 1
	}
}

internal object AutoMinerHudElement : MinerHudElement(
	id = "auto_miner_status",
	displayName = "Auto Miner Status",
	module = AutoMinerDriver,
	sample = listOf("Auto Miner: Mining", "Mode: Gourmand (Fastest)", "Blocks/min: 52.4 (418)", "Runtime: 7:59", "Tasty Mithril: 12"),
	enabled = { it.autoMinerModuleEnabled && it.autoMinerStatusHudEnabled },
)

internal object CommissionMacroHudElement : MinerHudElement(
	id = "commission_macro_status",
	displayName = "Commission Macro Status",
	module = CommissionMacro,
	sample = listOf("Commission Macro: Walking", "Commission: Onyx Gemstone Collector 61%", "Blocks/min: 48.9 (322)", "Runtime: 6:35"),
	enabled = { it.commissionMacroModuleEnabled && it.commissionMacroStatusHudEnabled },
)

internal object RouteMinerHudElement : MinerHudElement(
	id = "route_miner_status",
	displayName = "Route Miner Status",
	module = RouteMiner,
	sample = listOf("Route Miner: Mining", "Mode: Umber + Tungsten", "Spot: 4/13 Umber", "Round: 0:41 (last 2:54)", "Cold: 23", "Blocks/min: 61.2 (735)", "Runtime: 12:01"),
	enabled = { it.routeMinerModuleEnabled && it.routeMinerStatusHudEnabled },
)
