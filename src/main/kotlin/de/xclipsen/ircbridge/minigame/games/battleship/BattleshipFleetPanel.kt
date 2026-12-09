package de.xclipsen.ircbridge.minigame.games.battleship

import de.xclipsen.ircbridge.XclipsenAccentPalette
import de.xclipsen.ircbridge.XclipsenNebulaChrome
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.FLEET
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget

/**
 * The setup panel beside your grid: one row per fleet slot (click or press 1-5 to take that ship) and the Rotate,
 * Random, Clear and Ready buttons. The buttons are the shared Nebula buttons ([XclipsenNebulaChrome.drawButton]), drawn
 * and hit-tested here because a board cannot add widgets to the match screen; their keys (R, X, C, Enter) do the same.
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

	private val rotate = PanelButton(Command.ROTATE, "Rotate", XclipsenNebulaChrome.ButtonStyle.SECONDARY)
	private val random = PanelButton(Command.RANDOM, "Random", XclipsenNebulaChrome.ButtonStyle.SECONDARY)
	private val clear = PanelButton(Command.CLEAR, "Clear", XclipsenNebulaChrome.ButtonStyle.SECONDARY)
	private val ready = PanelButton(Command.READY, "Ready", XclipsenNebulaChrome.ButtonStyle.PRIMARY)
	private val buttons = arrayOf(rotate, random, clear, ready)

	/** Places the buttons; call after [BattleshipLayout.fit]. */
	fun layout() {
		val width = layout.buttonWidth
		val left = layout.panelLeft
		val right = left + width + BattleshipLayout.BUTTON_GAP
		val secondRow = layout.buttonTop + BattleshipLayout.BUTTON_HEIGHT + BattleshipLayout.BUTTON_GAP
		rotate.place(left, layout.buttonTop, width)
		random.place(right, layout.buttonTop, width)
		clear.place(left, secondRow, width)
		ready.place(right, secondRow, width)
	}

	/** [waitingText] is shown instead of the buttons once the fleet is placed, e.g. "Waiting for Steve…". */
	fun render(context: GuiGraphicsExtractor, font: Font, mode: Mode, waitingText: String, mouseX: Int, mouseY: Int) {
		this.mode = mode
		val left = layout.panelLeft
		val right = layout.panelRight
		val placed = if (mode == Mode.READY) FLEET.size else editor.placedCount
		context.text(font, CAPTION, left, layout.panelTop + 1, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
		val count = PLACED_LABELS[placed]
		context.text(font, count, right - font.width(count), layout.panelTop + 1, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
		val accent = BoardPainter.accent()
		val hovered = if (mode == Mode.EDIT) slotAt(mouseX.toDouble(), mouseY.toDouble()) else -1
		for (slot in FLEET.indices) drawRow(context, font, slot, hovered == slot, accent)
		if (mode == Mode.READY) {
			val y = layout.buttonTop + 2
			context.text(font, READY_TEXT, left, y, XclipsenUiTokens.NEBULA_SUCCESS, false)
			val waiting = XclipsenNebulaChrome.trim(font, waitingText, right - left)
			context.text(font, waiting, left, y + font.lineHeight + 3, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
			return
		}
		val editing = mode == Mode.EDIT
		rotate.active = editing && editor.held >= 0
		random.active = editing
		clear.active = editing && editor.placedCount > 0
		ready.active = editing && editor.isComplete
		// Hover as on a vanilla widget: an active button under the cursor, inside the current scissor; it switches at once.
		val pointerShown = context.containsPointInScissor(mouseX, mouseY)
		for (button in buttons) {
			val hover = if (button.active && pointerShown && button.contains(mouseX.toDouble(), mouseY.toDouble())) 1f else 0f
			XclipsenNebulaChrome.drawButton(
				context, font, button.left, button.top, button.right, button.bottom, button.label(font), null,
				button.style, hover, button.active, false, accent,
			)
		}
		if (!editing) return
		var y = layout.helpTop
		for (line in HELP_LINES) {
			if (y + font.lineHeight > layout.panelBottom) break
			context.text(font, XclipsenNebulaChrome.trim(font, line, right - left), left, y, BoardPainter.HINT_TEXT, false)
			y += font.lineHeight + 1
		}
	}

	/** The button command under the cursor (with its click sound), or null. Only active buttons respond. */
	fun commandAt(mouseX: Double, mouseY: Double): Command? {
		if (mode == Mode.READY) return null
		for (button in buttons) {
			if (!button.active || !button.contains(mouseX, mouseY)) continue
			AbstractWidget.playButtonClickSound(Minecraft.getInstance().soundManager)
			return button.command
		}
		return null
	}

	/** The fleet slot whose row is under the cursor, or -1. */
	fun slotAt(mouseX: Double, mouseY: Double): Int {
		if (mouseX < layout.panelLeft || mouseX >= layout.panelRight || mouseY < layout.rowsTop) return -1
		val slot = ((mouseY - layout.rowsTop) / layout.rowHeight).toInt()
		return slot.takeIf { it in FLEET.indices } ?: -1
	}

	private fun drawRow(context: GuiGraphicsExtractor, font: Font, slot: Int, hovered: Boolean, accent: XclipsenAccentPalette) {
		val left = layout.panelLeft
		val right = layout.panelRight
		val top = layout.rowsTop + slot * layout.rowHeight
		val bottom = top + layout.rowHeight - 1
		val held = mode == Mode.EDIT && editor.held == slot
		val placed = mode == Mode.READY || editor.ship(slot) != null
		XclipsenNebulaChrome.drawNavRow(context, left, top, right, bottom, held, if (hovered) 1f else 0f, accent)
		val textY = top + (layout.rowHeight - font.lineHeight) / 2 + 1
		if (mode == Mode.EDIT) context.text(font, KEYS[slot], left + KEY_LEFT, textY, BoardPainter.HINT_TEXT, false)
		val unit = (layout.rowHeight / 4).coerceIn(2, 4)
		val pillHeight = (layout.rowHeight / 3).coerceIn(3, 5)
		val pillLeft = left + PILL_LEFT
		val pillTop = top + (layout.rowHeight - 1 - pillHeight) / 2
		val pillRight = pillLeft + FLEET[slot] * unit
		// Fleet colour: on the board; light: in hand; faint track: still to place.
		val pillColor = when {
			placed -> BattleshipPainter.OWN_HULL
			held -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
			else -> XclipsenUiTokens.NEBULA_TRACK
		}
		BoardPainter.roundedRect(context, pillLeft.toFloat(), pillTop.toFloat(), pillRight.toFloat(), (pillTop + pillHeight).toFloat(), pillHeight / 2f, pillColor)
		val nameColor = when {
			held -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
			placed -> XclipsenUiTokens.NEBULA_TEXT_MUTED
			else -> XclipsenUiTokens.NEBULA_TEXT_PRIMARY
		}
		val nameLeft = pillLeft + LONGEST * unit + NAME_GAP
		context.text(font, XclipsenNebulaChrome.trim(font, BattleshipCommentary.shipName(slot), right - nameLeft - 2), nameLeft, textY, nameColor, false)
	}

	/**
	 * One panel button: its rectangle, its label trimmed to the button on the first render after a layout, and whether
	 * it takes clicks. Active until the first render decides, like the vanilla widgets it replaces.
	 */
	private class PanelButton(val command: Command, private val text: String, val style: XclipsenNebulaChrome.ButtonStyle) {
		var left = 0
			private set
		var top = 0
			private set
		var right = 0
			private set
		var bottom = 0
			private set
		var active = true
		private var trimmed = text
		private var trimmedValid = false

		fun place(left: Int, top: Int, width: Int) {
			this.left = left
			this.top = top
			right = left + width
			bottom = top + BattleshipLayout.BUTTON_HEIGHT
			trimmedValid = false
		}

		/** The label trimmed to the button; trims only after a layout change, so rendering allocates nothing. */
		fun label(font: Font): String {
			if (!trimmedValid) {
				trimmed = XclipsenNebulaChrome.trim(font, text, right - left - LABEL_INSET)
				trimmedValid = true
			}
			return trimmed
		}

		fun contains(mouseX: Double, mouseY: Double): Boolean = mouseX >= left && mouseY >= top && mouseX < right && mouseY < bottom
	}

	private companion object {
		const val CAPTION = "FLEET"
		const val READY_TEXT = "Fleet ready"
		const val KEY_LEFT = 4
		const val PILL_LEFT = 13
		const val NAME_GAP = 5
		/** Horizontal room kept free around a button label, as the classic chip buttons did. */
		const val LABEL_INSET = 8
		val LONGEST = FLEET.max()
		val HELP_LINES = listOf("R or right-click: rotate", "X random · C clear", "1-5 takes a ship", "Arrows + Enter: place")
		val KEYS = Array(FLEET.size) { (it + 1).toString() }
		val PLACED_LABELS = Array(FLEET.size + 1) { "$it/${FLEET.size}" }
	}
}
