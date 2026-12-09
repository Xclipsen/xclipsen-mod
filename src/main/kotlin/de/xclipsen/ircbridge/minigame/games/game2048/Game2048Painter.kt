package de.xclipsen.ircbridge.minigame.games.game2048

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenShapes
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.games.game2048.logic.Game2048Direction
import de.xclipsen.ircbridge.minigame.ui.BoardGrid
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.floor

/**
 * Draws the 2048 board: rounded slots and tiles in the classic colours with heavy numbers. Number sizes are derived
 * once per layout in [resize]; a resting tile's number sits on whole physical pixels at a whole-pixel scale, so it
 * stays crisp at every GUI scale, and numbers shrink with their digit count like in the original game. The weight
 * comes from a second pass one physical pixel to the right: Minecraft's bold adds a font pixel per digit, which
 * would cost four-digit tiles a whole size step.
 */
internal class Game2048Painter {
	private var cell = 1
	private var guiScale = 1
	private var radius = 1f
	private var halo = 1f
	private val labels = Array(LABELS) { exponent -> (1L shl exponent).toString() }
	private val labelWidth = IntArray(LABELS)
	private val labelScale = FloatArray(LABELS)
	private val labelLeft = FloatArray(LABELS)
	private val labelTop = FloatArray(LABELS)

	fun resize(cellSize: Int, guiScale: Int, font: Font) {
		cell = cellSize.coerceAtLeast(1)
		this.guiScale = guiScale.coerceAtLeast(1)
		val scale = this.guiScale
		radius = (cell * RADIUS_SHARE).coerceAtLeast(1f)
		halo = (cell * HALO_SHARE).coerceAtLeast(1f)
		val physical = (cell * scale).toFloat()
		for (exponent in 1 until LABELS) {
			// The advance of the last digit includes one pixel of spacing that is never drawn.
			val width = (font.width(labels[exponent]) - 1).coerceAtLeast(1)
			val byHeight = Math.round(physical * heightShare(exponent) / DIGIT_HEIGHT).coerceAtLeast(1)
			// The emboldening pass adds one physical pixel to the drawn width.
			val byWidth = (physical * WIDTH_SHARE - 1f) / width
			// Whole physical pixels per font pixel; only a cell too small for that gets a fitted, slightly soft scale.
			val pixels = minOf(byHeight.toFloat(), floor(byWidth)).takeIf { it >= 1f } ?: byWidth.coerceAtLeast(MIN_TEXT_PIXELS)
			labelWidth[exponent] = width
			labelScale[exponent] = pixels / scale
			labelLeft[exponent] = floor((physical - width * pixels - 1f) / 2f) / scale
			labelTop[exponent] = floor((physical - DIGIT_HEIGHT * pixels) / 2f) / scale
		}
	}

	/** The board backdrop with its border, tinted by [outline] (won or lost) when that is not 0. */
	fun frame(context: GuiGraphicsExtractor, grid: BoardGrid, padding: Int, outline: Int) {
		BoardPainter.frame(context, grid, padding)
		if (outline != 0) XclipsenShapes.roundedFrame(context, grid.left - padding, grid.top - padding, grid.right + padding, grid.bottom + padding, BoardPainter.FRAME_RADIUS, outline)
	}

	fun slot(context: GuiGraphicsExtractor, left: Int, top: Int) {
		BoardPainter.roundedRect(context, left.toFloat(), top.toFloat(), (left + cell).toFloat(), (top + cell).toFloat(), radius, BoardPainter.CELL)
	}

	/** A bar inside the frame along the wall the pointed move would push the tiles against. */
	fun wall(context: GuiGraphicsExtractor, grid: BoardGrid, padding: Int, direction: Game2048Direction, color: Int) {
		val inner = 1
		val outer = (padding - 1).coerceAtLeast(inner + 1)
		val inset = Math.round(radius)
		when (direction) {
			Game2048Direction.LEFT -> context.fill(grid.left - outer, grid.top + inset, grid.left - inner, grid.bottom - inset, color)
			Game2048Direction.RIGHT -> context.fill(grid.right + inner, grid.top + inset, grid.right + outer, grid.bottom - inset, color)
			Game2048Direction.UP -> context.fill(grid.left + inset, grid.top - outer, grid.right - inset, grid.top - inner, color)
			Game2048Direction.DOWN -> context.fill(grid.left + inset, grid.bottom + inner, grid.right - inset, grid.bottom + outer, color)
		}
	}

	/**
	 * A tile of [value] whose cell's top-left corner is at ([left], [top]), [scale]d around its centre and faded by
	 * [alpha]. [highlight] 0..1 brightens it, e.g. for a pair that the previewed move would merge.
	 */
	fun tile(context: GuiGraphicsExtractor, font: Font, left: Float, top: Float, value: Int, scale: Float, alpha: Float, highlight: Float = 0f) {
		if (scale < MIN_SCALE || alpha <= 0f) return
		val exponent = Integer.numberOfTrailingZeros(value).coerceIn(1, LABELS - 1)
		val color = Game2048Game.tileColor(exponent)
		val size = cell * scale
		val x = left + (cell - size) / 2f
		val y = top + (cell - size) / 2f
		if (exponent >= GLOW_FROM_EXPONENT) {
			val glow = halo * scale
			val strength = (GLOW_BASE_ALPHA + (exponent - GLOW_FROM_EXPONENT) * GLOW_STEP_ALPHA).coerceAtMost(GLOW_MAX_ALPHA)
			BoardPainter.roundedRect(context, x - glow, y - glow, x + size + glow, y + size + glow, radius * scale + glow,XclipsenMotion.fade(color, strength * alpha))
		}
		BoardPainter.roundedRect(context, x, y, x + size, y + size, radius * scale, XclipsenMotion.fade(color, alpha))
		if (highlight > 0f) BoardPainter.roundedRect(context, x, y, x + size, y + size, radius * scale, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_TEXT_PRIMARY, highlight))
		// Minecraft draws nearly transparent text fully opaque, so a fading number is left out at the very end.
		if (alpha >= MIN_TEXT_ALPHA) label(context, font, exponent, left, top, scale, XclipsenMotion.fade(Game2048Game.digitColor(exponent), alpha))
	}

	private fun label(context: GuiGraphicsExtractor, font: Font, exponent: Int, left: Float, top: Float, scale: Float, color: Int) {
		val textScale = labelScale[exponent] * scale
		val x: Float
		val y: Float
		if (scale == 1f) {
			x = left + labelLeft[exponent]
			y = top + labelTop[exponent]
		} else {
			x = left + (cell - labelWidth[exponent] * textScale) / 2f
			y = top + (cell - DIGIT_HEIGHT * textScale) / 2f
		}
		val onePixel = 1f / guiScale
		for (pass in 0..1) {
			val pose = context.pose()
			pose.pushMatrix()
			pose.translate(x + pass * onePixel, y)
			pose.scale(textScale, textScale)
			context.text(font, labels[exponent], 0, 0, color, false)
			pose.popMatrix()
		}
	}

	/** Digit height as a share of the tile, close to the original game's font sizes per digit count. */
	private fun heightShare(exponent: Int): Float = when (labels[exponent].length) {
		1, 2 -> 0.38f
		3 -> 0.32f
		4 -> 0.26f
		else -> 0.21f
	}

	private companion object {
		/** Labels up to the largest coloured tile; nothing bigger fits on a 4×4 board. */
		val LABELS = Game2048Game.MAX_EXPONENT + 1

		/** Rows of a digit glyph in the Minecraft font. */
		const val DIGIT_HEIGHT = 7

		/** A number never takes more than this share of the tile's width. */
		const val WIDTH_SHARE = 0.8f
		const val RADIUS_SHARE = 0.08f
		const val HALO_SHARE = 0.05f
		const val MIN_SCALE = 0.02f
		const val MIN_TEXT_ALPHA = 0.06f
		const val MIN_TEXT_PIXELS = 0.25f

		/** 128 and up glow faintly, a little more with every doubling, as in the original game. */
		const val GLOW_FROM_EXPONENT = 7
		const val GLOW_BASE_ALPHA = 0.18f
		const val GLOW_STEP_ALPHA = 0.06f
		const val GLOW_MAX_ALPHA = 0.45f
	}
}
