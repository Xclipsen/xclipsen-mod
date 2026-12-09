package de.xclipsen.ircbridge.minigame.games.rps

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component

/**
 * The strip of past rounds under the arena: one chip per round (your choice | theirs) tinted and underlined in the
 * colour of who scored, muted for a tie, newest on the right. A new chip waits for the reveal's flip, then pops in
 * while the older chips slide aside. Hovering a chip explains that round in a tooltip.
 */
internal class RockPaperScissorsHistory(private val layout: RockPaperScissorsLayout, private val painter: RockPaperScissorsPainter) {
	private var tooltipRound: RockPaperScissorsView.Round? = null
	private var tooltip: Component? = null

	fun draw(context: GuiGraphicsExtractor, font: Font, view: RockPaperScissorsView, motion: RockPaperScissorsMotion, mouseX: Int, mouseY: Int) {
		val history = view.history
		val available = history.size - if (motion.hidesNewest) 1 else 0
		val count = available.coerceAtMost(layout.maxChips)
		if (count <= 0) return
		val first = available - count
		val newest = history.size - 1
		val sliding = !motion.hidesNewest && motion.result < 1f
		// The others move half a slot while the centred strip grows, a whole slot once it is full and scrolls.
		val slot = (layout.chipWidth + RockPaperScissorsLayout.CHIP_GAP).toFloat()
		val shift = if (sliding) (1f - motion.result) * slot * (if (available - 1 >= layout.maxChips) 1f else 0.5f) else 0f
		val top = layout.historyTop.toFloat()
		for (index in 0 until count) {
			val roundIndex = first + index
			val popping = sliding && roundIndex == newest
			val left = layout.chipLeft(index, count) + if (popping) 0f else shift
			drawChip(context, history[roundIndex], left, top, if (popping) motion.result else 1f)
		}
		val hovered = layout.chipAt(mouseX, mouseY, count)
		if (hovered >= 0) showTooltip(context, font, history[first + hovered], mouseX, mouseY)
	}

	private fun drawChip(context: GuiGraphicsExtractor, round: RockPaperScissorsView.Round, left: Float, top: Float, scale: Float) {
		val halfWidth = layout.chipWidth * scale / 2f
		val halfHeight = layout.chipHeight * scale / 2f
		val centerX = left + layout.chipWidth / 2f
		val centerY = top + layout.chipHeight / 2f
		val l = centerX - halfWidth
		val t = centerY - halfHeight
		val r = centerX + halfWidth
		val b = centerY + halfHeight
		val color = RockPaperScissorsPainter.outcomeColor(round.outcome)
		BoardPainter.roundedRect(context, l, t, r, b, RADIUS, BoardPainter.CELL)
		BoardPainter.roundedRect(context, l, t, r, b, RADIUS, XclipsenMotion.fade(color, TINT))
		BoardPainter.roundedRect(context, l, b - RockPaperScissorsLayout.CHIP_BAR * scale, r, b, 0f, color)
		val icon = layout.chipIcon * scale
		val padding = RockPaperScissorsLayout.CHIP_PADDING * scale
		val iconY = t + padding + icon / 2f
		painter.icon(context, RockPaperScissorsGame.choiceIcon(round.mine), l + padding + icon / 2f, iconY, icon)
		painter.icon(context, RockPaperScissorsGame.choiceIcon(round.theirs), r - padding - icon / 2f, iconY, icon)
	}

	private fun showTooltip(context: GuiGraphicsExtractor, font: Font, round: RockPaperScissorsView.Round, mouseX: Int, mouseY: Int) {
		if (round !== tooltipRound) {
			tooltipRound = round
			tooltip = Component.literal(round.tooltip)
		}
		tooltip?.let { context.setTooltipForNextFrame(font, it, mouseX, mouseY) }
	}

	private companion object {
		const val RADIUS = 2f
		const val TINT = 0.18f
	}
}
