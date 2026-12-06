package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.XclipsenControlRenderer
import de.xclipsen.ircbridge.XclipsenScreenChrome
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.MinigameCatalog
import de.xclipsen.ircbridge.minigame.client.MinigameDefinition
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.client.input.InputWithModifiers
import net.minecraft.network.chat.Component

/** The hub's left pane: VERSUS and SOLO sections of focusable game rows in a scrolled, clipped list. */
internal class HubGameList(
	private val selectedId: () -> String?,
	private val isRunning: (String) -> Boolean,
	private val onSelect: (MinigameDefinition) -> Unit,
) {
	private class Caption(val text: String, var contentY: Int)

	val area = ScrollArea(scrollStep = ROW_HEIGHT)
	private val rows = MinigameCatalog.all.map { definition -> GameRow(definition) }
	private val captions = ArrayList<Caption>()

	fun widgets(): List<AbstractWidget> = rows

	init {
		rows.forEach(area::own)
	}

	fun layout(left: Int, top: Int, right: Int, bottom: Int) {
		area.setViewport(left, top, right, bottom)
		do {
			captions.clear()
			area.beginLayout()
			var y = 0
			for ((title, solo) in SECTIONS) {
				val sectionRows = rows.filter { it.definition.solo == solo }
				if (sectionRows.isEmpty()) continue
				captions += Caption(title, y + CAPTION_TOP)
				y += CAPTION_HEIGHT
				for (row in sectionRows) {
					area.place(row, left, y, right - left - ScrollArea.SCROLLBAR_SPACE, ROW_HEIGHT)
					y += ROW_HEIGHT + ROW_GAP
				}
			}
		} while (area.endLayout(y))
	}

	/** Scrolls the selected row into view, e.g. after opening the hub with a game id. */
	fun revealSelected(): Boolean = rows.firstOrNull { it.definition.id == selectedId() }?.let(::reveal) == true

	/**
	 * Scrolls [widget] (a game row, e.g. one focused with Tab) fully into view. A section caption that the top edge
	 * would then cut in half is shown or hidden completely: shown when the row is the first of its section, hidden
	 * otherwise. Returns true when the offset changed; the caller lays out again.
	 */
	fun reveal(widget: AbstractWidget): Boolean {
		if (rows.none { it === widget }) return false
		// Content y of the row, from its position in the last layout pass.
		val rowContentY = widget.y - area.top + area.scroll
		val moved = area.reveal(widget)
		val snapped = HubListScroll.snapCaption(area.scroll, captions.map { it.contentY - CAPTION_TOP }, CAPTION_HEIGHT, rowContentY, ROW_HEIGHT, area.viewportHeight)
		return (snapped != area.scroll && area.scrollTo(snapped)) || moved
	}

	fun render(context: GuiGraphicsExtractor, font: Font, mouseX: Int, mouseY: Int, delta: Float) {
		area.beginClip(context)
		if (rows.isEmpty()) {
			context.centeredText(font, "No games available", (area.left + area.right) / 2, area.top + XclipsenUiTokens.SPACING_MD, XclipsenUiTokens.TEXT_MUTED)
		}
		for (caption in captions) XclipsenScreenChrome.drawCaption(context, font, caption.text, area.left + XclipsenUiTokens.SPACING_XS, area.screenY(caption.contentY))
		area.renderWidgets(context, mouseX, mouseY, delta)
		area.endClip(context)
	}

	private inner class GameRow(val definition: MinigameDefinition) :
		AbstractButton(0, 0, 100, ROW_HEIGHT, Component.literal(definition.displayName)) {
		// Trimmed texts, recomputed only when the available width changes.
		private var trimmedFor = -1
		private var name = ""
		private var tagline = ""

		override fun onPress(input: InputWithModifiers) {
			onSelect(definition)
		}

		override fun extractContents(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
			val font = Minecraft.getInstance().font
			val selected = definition.id == selectedId()
			XclipsenScreenChrome.drawRow(context, x, y, right, bottom, selected, isHovered())
			if (isFocused && Minecraft.getInstance().lastInputType.isKeyboard) context.outline(x, y, width, height, XclipsenUiTokens.ACCENT)
			context.item(definition.icon(), x + ICON_LEFT, y + (height - 16) / 2)
			val running = isRunning(definition.id)
			val textWidth = right - (x + TEXT_LEFT) - XclipsenUiTokens.SPACING_SM - if (running) RUNNING_MARK + XclipsenUiTokens.SPACING_XS else 0
			if (textWidth != trimmedFor) {
				trimmedFor = textWidth
				name = XclipsenControlRenderer.trimToWidth(font, definition.displayName, textWidth)
				tagline = XclipsenControlRenderer.trimToWidth(font, definition.tagline, textWidth)
			}
			val nameColor = if (selected || isHovered()) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_PRIMARY
			context.text(font, name, x + TEXT_LEFT, y + 3, nameColor, false)
			context.text(font, tagline, x + TEXT_LEFT, y + 13, XclipsenUiTokens.TEXT_MUTED, false)
			if (running) {
				val markX = right - XclipsenUiTokens.SPACING_SM - RUNNING_MARK
				val markY = y + (height - RUNNING_MARK) / 2
				context.fill(markX, markY, markX + RUNNING_MARK, markY + RUNNING_MARK, definition.accent)
			}
		}

		override fun updateWidgetNarration(output: NarrationElementOutput) {
			defaultButtonNarrationText(output)
		}
	}

	companion object {
		const val ROW_HEIGHT = 24
		private const val ROW_GAP = 1
		private const val CAPTION_HEIGHT = 14
		private const val CAPTION_TOP = 4
		private const val ICON_LEFT = 4
		private const val TEXT_LEFT = 24
		private const val RUNNING_MARK = 4
		private val SECTIONS = listOf("VERSUS" to false, "SOLO" to true)
	}
}

/** Pure scroll maths of [HubGameList], unit-tested without Minecraft. */
internal object HubListScroll {
	/**
	 * The scroll offset after a row at [rowContentY] ([rowHeight] high) was revealed at [scroll]: when the top edge
	 * cuts a section caption block (content tops [captionTops], each [captionHeight] high), the caption is shown
	 * completely if the row is the first one below it, and hidden completely otherwise. Returns [scroll] unchanged
	 * when no caption is cut or when snapping would push the row out of a [viewportHeight] high view. The caller
	 * clamps the result to the scroll range.
	 */
	fun snapCaption(scroll: Int, captionTops: List<Int>, captionHeight: Int, rowContentY: Int, rowHeight: Int, viewportHeight: Int): Int {
		val cut = captionTops.firstOrNull { scroll > it && scroll < it + captionHeight } ?: return scroll
		val hidden = cut + captionHeight
		val target = if (rowContentY == hidden) cut else hidden
		val rowVisible = rowContentY >= target && rowContentY + rowHeight <= target + viewportHeight
		return if (rowVisible) target else scroll
	}
}
