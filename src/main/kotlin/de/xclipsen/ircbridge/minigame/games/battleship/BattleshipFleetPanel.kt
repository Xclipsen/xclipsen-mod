package de.xclipsen.ircbridge.minigame.games.battleship

import de.xclipsen.ircbridge.XclipsenChipButton
import de.xclipsen.ircbridge.XclipsenControlRenderer
import de.xclipsen.ircbridge.XclipsenScreenChrome
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.FLEET
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * The setup panel beside your grid: one row per fleet slot (click or press 1-5 to take that ship) and the Rotate,
 * Random, Clear and Ready buttons. The buttons are the shared [XclipsenChipButton]s, drawn and hit-tested here
 * because a board cannot add widgets to the match screen; their keys (R, X, C, Enter) do the same.
 */
internal class BattleshipFleetPanel(private val layout: BattleshipLayout, private val editor: BattleshipFleetEditor) {
	enum class Mode {
		/** The player arranges the fleet. */
		EDIT,

		/** The fleet was sent and awaits confirmation, or the game ended during setup. */
		LOCKED,

		/** The fleet is placed; waiting for the opponent. */
		READY,
	}

	enum class Command { ROTATE, RANDOM, CLEAR, READY }

	private var mode = Mode.EDIT

	private val rotate = XclipsenChipButton.text("Rotate") {}
	private val random = XclipsenChipButton.text("Random") {}
	private val clear = XclipsenChipButton.text("Clear") {}
	private val ready = XclipsenChipButton(
		{ "Ready" },
		{},
		selected = { mode == Mode.EDIT && editor.isComplete },
		style = XclipsenChipButton.Style.PRIMARY,
	)
	private val buttons = listOf(rotate to Command.ROTATE, random to Command.RANDOM, clear to Command.CLEAR, ready to Command.READY)

	/** Places the buttons; call after [BattleshipLayout.fit]. */
	fun layout() {
		val width = layout.buttonWidth
		val left = layout.panelLeft
		val right = left + width + BattleshipLayout.BUTTON_GAP
		val secondRow = layout.buttonTop + BattleshipLayout.BUTTON_HEIGHT + BattleshipLayout.BUTTON_GAP
		rotate.setRectangle(width, BattleshipLayout.BUTTON_HEIGHT, left, layout.buttonTop)
		random.setRectangle(width, BattleshipLayout.BUTTON_HEIGHT, right, layout.buttonTop)
		clear.setRectangle(width, BattleshipLayout.BUTTON_HEIGHT, left, secondRow)
		ready.setRectangle(width, BattleshipLayout.BUTTON_HEIGHT, right, secondRow)
	}

	/** [waitingText] is shown instead of the buttons once the fleet is placed, e.g. "Waiting for Steve…". */
	fun render(context: GuiGraphicsExtractor, font: Font, mode: Mode, waitingText: String, mouseX: Int, mouseY: Int, partialTick: Float) {
		this.mode = mode
		val left = layout.panelLeft
		val right = layout.panelRight
		val placed = if (mode == Mode.READY) FLEET.size else editor.placedCount
		context.text(font, CAPTION, left, layout.panelTop + 1, XclipsenUiTokens.TEXT_MUTED, false)
		val count = PLACED_LABELS[placed]
		context.text(font, count, right - font.width(count), layout.panelTop + 1, XclipsenUiTokens.TEXT_DISABLED, false)
		val hovered = if (mode == Mode.EDIT) slotAt(mouseX.toDouble(), mouseY.toDouble()) else -1
		for (slot in FLEET.indices) drawRow(context, font, slot, hovered == slot)
		if (mode == Mode.READY) {
			val y = layout.buttonTop + 2
			context.text(font, READY_TEXT, left, y, XclipsenUiTokens.TEXT_SUCCESS, false)
			val waiting = XclipsenControlRenderer.trimToWidth(font, waitingText, right - left)
			context.text(font, waiting, left, y + font.lineHeight + 3, XclipsenUiTokens.TEXT_MUTED, false)
			return
		}
		val editing = mode == Mode.EDIT
		rotate.active = editing && editor.held >= 0
		random.active = editing
		clear.active = editing && editor.placedCount > 0
		ready.active = editing && editor.isComplete
		for ((button, _) in buttons) button.extractRenderState(context, mouseX, mouseY, partialTick)
		if (!editing) return
		var y = layout.helpTop
		for (line in HELP_LINES) {
			if (y + font.lineHeight > layout.panelBottom) break
			context.text(font, XclipsenControlRenderer.trimToWidth(font, line, right - left), left, y, BoardPainter.HINT_TEXT, false)
			y += font.lineHeight + 1
		}
	}

	/** The button command under the cursor (with its click sound), or null. Only active buttons respond. */
	fun commandAt(mouseX: Double, mouseY: Double): Command? {
		if (mode == Mode.READY) return null
		val (button, command) = buttons.firstOrNull { (button, _) -> button.active && button.isMouseOver(mouseX, mouseY) } ?: return null
		button.playDownSound(Minecraft.getInstance().soundManager)
		return command
	}

	/** The fleet slot whose row is under the cursor, or -1. */
	fun slotAt(mouseX: Double, mouseY: Double): Int {
		if (mouseX < layout.panelLeft || mouseX >= layout.panelRight || mouseY < layout.rowsTop) return -1
		val slot = ((mouseY - layout.rowsTop) / layout.rowHeight).toInt()
		return slot.takeIf { it in FLEET.indices } ?: -1
	}

	private fun drawRow(context: GuiGraphicsExtractor, font: Font, slot: Int, hovered: Boolean) {
		val left = layout.panelLeft
		val right = layout.panelRight
		val top = layout.rowsTop + slot * layout.rowHeight
		val bottom = top + layout.rowHeight - 1
		val held = mode == Mode.EDIT && editor.held == slot
		val placed = mode == Mode.READY || editor.ship(slot) != null
		XclipsenScreenChrome.drawRow(context, left, top, right, bottom, held, hovered)
		val textY = top + (layout.rowHeight - font.lineHeight) / 2 + 1
		if (mode == Mode.EDIT) context.text(font, KEYS[slot], left + KEY_LEFT, textY, BoardPainter.HINT_TEXT, false)
		val unit = (layout.rowHeight / 4).coerceIn(2, 4)
		val pillHeight = (layout.rowHeight / 3).coerceIn(3, 5)
		val pillLeft = left + PILL_LEFT
		val pillTop = top + (layout.rowHeight - 1 - pillHeight) / 2
		val pillRight = pillLeft + FLEET[slot] * unit
		// Blue: on the board; white: in hand; grey: still to place.
		val pillColor = when {
			placed -> BattleshipPainter.OWN_HULL
			held -> XclipsenUiTokens.TEXT_WHITE
			else -> XclipsenUiTokens.SWITCH_TRACK_OFF
		}
		BoardPainter.roundedRect(context, pillLeft.toFloat(), pillTop.toFloat(), pillRight.toFloat(), (pillTop + pillHeight).toFloat(), pillHeight / 2f, pillColor)
		val nameColor = when {
			held -> XclipsenUiTokens.TEXT_WHITE
			placed -> XclipsenUiTokens.TEXT_MUTED
			else -> XclipsenUiTokens.TEXT_PRIMARY
		}
		val nameLeft = pillLeft + LONGEST * unit + NAME_GAP
		context.text(font, XclipsenControlRenderer.trimToWidth(font, BattleshipCommentary.shipName(slot), right - nameLeft - 2), nameLeft, textY, nameColor, false)
	}

	private companion object {
		const val CAPTION = "FLEET"
		const val READY_TEXT = "Fleet ready"
		const val KEY_LEFT = 4
		const val PILL_LEFT = 13
		const val NAME_GAP = 5
		val LONGEST = FLEET.max()
		val HELP_LINES = listOf("R or right-click: rotate", "X random · C clear", "1-5 takes a ship", "Arrows + Enter: place")
		val KEYS = Array(FLEET.size) { (it + 1).toString() }
		val PLACED_LABELS = Array(FLEET.size + 1) { "$it/${FLEET.size}" }
	}
}
