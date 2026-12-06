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
	fun revealSelected(): Boolean = rows.firstOrNull { it.definition.id == selectedId() }?.let(area::reveal) == true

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
