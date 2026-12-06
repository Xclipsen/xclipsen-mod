package de.xclipsen.ircbridge.minigame.games.rps

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.games.rps.logic.RpsChoice
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.floor

/**
 * The three choice tiles under the arena: item, name and key. Hover and the keyboard cursor light a tile, your pick
 * of the round stays edged in your colour, tiles you cannot use right now are dimmed and a pick presses its tile.
 * The keyboard cursor hides as soon as the mouse moves and then follows the hovered tile.
 */
internal class RockPaperScissorsTiles(private val layout: RockPaperScissorsLayout, private val painter: RockPaperScissorsPainter) {
	private var cursor = RpsChoice.PAPER.ordinal
	private var cursorVisible = false
	private var lastMouseX = Int.MIN_VALUE
	private var lastMouseY = Int.MIN_VALUE
	private var targetAt = 0L
	private var pressed = NONE
	private var pressedAt = 0L
	private var keyWidth = 0

	/** The tile the player points at (keyboard cursor or mouse) while they may pick, or -1; updated by [track]. */
	var target: Int = NONE
		private set

	fun measure(font: Font) {
		keyWidth = font.width(KEY_LABELS[2])
	}

	fun clearPress() {
		pressed = NONE
	}

	/** Follows the mouse and works out [target]; call once per frame before drawing. */
	fun track(snapshot: MatchSnapshot, mouseX: Int, mouseY: Int, nowMillis: Long) {
		if (mouseX != lastMouseX || mouseY != lastMouseY) {
			lastMouseX = mouseX
			lastMouseY = mouseY
			cursorVisible = false
			val hovered = layout.tileAt(mouseX, mouseY)
			if (hovered >= 0) cursor = hovered
		}
		val next = when {
			!snapshot.canAct -> NONE
			cursorVisible -> cursor
			else -> layout.tileAt(lastMouseX, lastMouseY)
		}
		if (next != target) {
			target = next
			targetAt = nowMillis
		}
	}

	/** Eased 0..1 since [target] last changed, for hover fades and the ghost card. */
	fun hover(nowMillis: Long): Float = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(targetAt, XclipsenMotion.FAST_MILLIS, nowMillis))

	/** The tile under a click, or -1; a clicked tile also becomes the cursor's position. */
	fun clicked(mouseX: Double, mouseY: Double): Int {
		val tile = layout.tileAt(floor(mouseX).toInt(), floor(mouseY).toInt())
		if (tile >= 0) {
			cursor = tile
			cursorVisible = false
		}
		return tile
	}

	/**
	 * Handles a key while a game runs and returns the tile it picks, or -1. 1-3 and R/P/S pick directly, Left/Right
	 * (A/D) move the cursor (the first press only shows it), Enter or Space pick the cursor's tile.
	 */
	fun keyPressed(keyCode: Int): Int {
		val direct = choiceForKey(keyCode)
		if (direct >= 0) {
			cursor = direct
			return direct
		}
		val step = stepFor(keyCode)
		if (step != 0) {
			if (cursorVisible) cursor = (cursor + step).coerceIn(0, 2) else cursorVisible = true
			return NONE
		}
		return if (isConfirmKey(keyCode) && cursorVisible) cursor else NONE
	}

	// Enter and Space belong to the tiles only while their cursor shows (a footer button showing the keyboard focus keeps them).
	fun usesKey(keyCode: Int): Boolean = choiceForKey(keyCode) >= 0 || stepFor(keyCode) != 0 || (isConfirmKey(keyCode) && cursorVisible)

	fun press(tile: Int, nowMillis: Long) {
		pressed = tile
		pressedAt = nowMillis
	}

	fun draw(context: GuiGraphicsExtractor, font: Font, snapshot: MatchSnapshot, view: RockPaperScissorsView, nowMillis: Long) {
		val active = snapshot.status == MatchStatus.ACTIVE
		val hover = hover(nowMillis)
		val textY = layout.tileTop + (layout.tileHeight - font.lineHeight) / 2 + 1
		for (index in 0..2) {
			val choice = CHOICES[index]
			val selected = active && view.myChoice == choice
			val hovered = index == target
			val press = if (index == pressed) {
				XclipsenMotion.lerp(PRESS_FROM, 1f, XclipsenMotion.easeOutBack(XclipsenMotion.progress(pressedAt, XclipsenMotion.STANDARD_MILLIS, nowMillis)))
			} else {
				1f
			}
			val tileLeft = layout.tileLeft[index]
			val centerX = tileLeft + layout.tileWidth / 2f
			val centerY = layout.tileTop + layout.tileHeight / 2f
			val l = centerX - layout.tileWidth * press / 2f
			val t = centerY - layout.tileHeight * press / 2f
			val r = centerX + layout.tileWidth * press / 2f
			val b = centerY + layout.tileHeight * press / 2f
			val border = when {
				selected -> RockPaperScissorsGame.YOU_COLOR
				cursorVisible && cursor == index && active -> BoardPainter.MARKER
				hovered -> XclipsenMotion.lerpColor(BoardPainter.GRID_LINE, BoardPainter.MARKER, hover * HOVER_BORDER)
				else -> BoardPainter.GRID_LINE
			}
			BoardPainter.roundedRect(context, l, t, r, b, RADIUS, border)
			BoardPainter.roundedRect(context, l + 1f, t + 1f, r - 1f, b - 1f, RADIUS - 1f, BoardPainter.CELL)
			when {
				selected -> BoardPainter.roundedRect(context, l + 1f, t + 1f, r - 1f, b - 1f, RADIUS - 1f, SELECTED_FILL)
				hovered -> BoardPainter.roundedRect(context, l + 1f, t + 1f, r - 1f, b - 1f, RADIUS - 1f, XclipsenMotion.fade(BoardPainter.CELL_HOVER, hover))
			}
			val icon = layout.tileIcon * press
			painter.icon(context, RockPaperScissorsGame.choiceIcon(choice), l + RockPaperScissorsLayout.TILE_PADDING + icon / 2f, centerY, icon)
			if (layout.showTileLabel) {
				val labelX = tileLeft + RockPaperScissorsLayout.TILE_PADDING * 2 + Math.round(layout.tileIcon)
				val labelColor = if (selected || hovered) XclipsenUiTokens.TEXT_WHITE else XclipsenUiTokens.TEXT_PRIMARY
				context.text(font, choice.label, labelX, textY, labelColor, false)
			}
			if (layout.showTileKey) {
				val keyX = tileLeft + layout.tileWidth - RockPaperScissorsLayout.TILE_PADDING - keyWidth
				context.text(font, KEY_LABELS[index], keyX, textY, BoardPainter.HINT_TEXT, false)
			}
			if (!snapshot.canAct && !selected) painter.dim(l, t, r, b, RADIUS, DISABLED_VEIL)
		}
	}

	private fun choiceForKey(keyCode: Int): Int = when (keyCode) {
		InputConstants.KEY_1, InputConstants.KEY_NUMPAD1, InputConstants.KEY_R -> 0
		InputConstants.KEY_2, InputConstants.KEY_NUMPAD2, InputConstants.KEY_P -> 1
		InputConstants.KEY_3, InputConstants.KEY_NUMPAD3, InputConstants.KEY_S -> 2
		else -> NONE
	}

	private fun stepFor(keyCode: Int): Int = when (keyCode) {
		InputConstants.KEY_LEFT, InputConstants.KEY_A -> -1
		InputConstants.KEY_RIGHT, InputConstants.KEY_D -> 1
		else -> 0
	}

	private fun isConfirmKey(keyCode: Int): Boolean =
		keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER || keyCode == InputConstants.KEY_SPACE

	private companion object {
		const val NONE = -1
		const val RADIUS = 3f
		const val PRESS_FROM = 0.92f
		const val HOVER_BORDER = 0.45f
		val CHOICES: List<RpsChoice> = RpsChoice.entries
		val KEY_LABELS = arrayOf("1", "2", "3")
		val SELECTED_FILL = XclipsenMotion.fade(RockPaperScissorsGame.YOU_COLOR, 0.2f)
		val DISABLED_VEIL = XclipsenMotion.fade(RockPaperScissorsPainter.VEIL, 0.55f)
	}
}
