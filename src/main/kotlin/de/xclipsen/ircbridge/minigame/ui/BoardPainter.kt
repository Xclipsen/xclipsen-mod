package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.XclipsenUiTokens
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Drawing primitives for game boards. Shapes take GUI coordinates (floats allowed for centres) but are rasterised
 * in physical pixels, so circles and diagonals stay smooth at every GUI scale. Each shape costs one fill per
 * physical pixel row at most; pass `fine = false` for boards that draw hundreds of shapes per frame.
 */
object BoardPainter {
	/** Board surfaces built from the shared tokens, so every game board sits in the same monochrome frame. */
	const val BOARD_BACKGROUND = XclipsenUiTokens.SURFACE_INPUT
	const val CELL = XclipsenUiTokens.SURFACE_SETTING
	const val CELL_HOVER = XclipsenUiTokens.SURFACE_HOVER
	const val CELL_SELECTED = XclipsenUiTokens.SURFACE_SELECTED
	const val GRID_LINE = XclipsenUiTokens.BORDER_SUBTLE
	const val MARKER = XclipsenUiTokens.ACCENT
	const val HINT_TEXT = XclipsenUiTokens.TEXT_DISABLED

	/** The backdrop behind a [BoardGrid]: a dark inset with a subtle border, [padding] GUI pixels around the cells. */
	fun frame(context: GuiGraphicsExtractor, grid: BoardGrid, padding: Int = 3) {
		frame(context, grid.left - padding, grid.top - padding, grid.right + padding, grid.bottom + padding)
	}

	fun frame(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int) {
		context.fill(left, top, right, bottom, BOARD_BACKGROUND)
		outline(context, left, top, right, bottom, GRID_LINE)
	}

	/** Fills cell [index] of [grid], optionally inset by [inset] GUI pixels. */
	fun cell(context: GuiGraphicsExtractor, grid: BoardGrid, index: Int, color: Int, inset: Int = 0) {
		val left = grid.cellLeftOf(index) + inset
		val top = grid.cellTopOf(index) + inset
		context.fill(left, top, left + grid.cellSize - inset * 2, top + grid.cellSize - inset * 2, color)
	}

	fun outline(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int, color: Int, thickness: Int = 1) {
		context.fill(left, top, right, top + thickness, color)
		context.fill(left, bottom - thickness, right, bottom, color)
		context.fill(left, top + thickness, left + thickness, bottom - thickness, color)
		context.fill(right - thickness, top + thickness, right, bottom - thickness, color)
	}

	/** A filled circle around ([centerX], [centerY]). */
	fun disc(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, radius: Float, color: Int, fine: Boolean = true) {
		ring(context, centerX, centerY, radius, radius, color, fine)
	}

	/** A circle outline of [thickness] GUI pixels whose outer edge has [radius]. */
	fun ring(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, radius: Float, thickness: Float, color: Int, fine: Boolean = true) {
		if (radius <= 0f) return
		withPixels(context, fine) { scale ->
			val cx = centerX * scale
			val cy = centerY * scale
			val outer = radius * scale
			val inner = (radius - thickness).coerceAtLeast(0f) * scale
			val firstRow = floor(cy - outer).toInt()
			val lastRow = ceil(cy + outer).toInt()
			for (row in firstRow until lastRow) {
				val dy = abs(row + 0.5f - cy)
				if (dy >= outer) continue
				val outerHalf = sqrt(outer * outer - dy * dy)
				val left = Math.round(cx - outerHalf)
				val right = Math.round(cx + outerHalf)
				if (dy >= inner) {
					context.fill(left, row, right, row + 1, color)
				} else {
					val innerHalf = sqrt(inner * inner - dy * dy)
					context.fill(left, row, Math.round(cx - innerHalf), row + 1, color)
					context.fill(Math.round(cx + innerHalf), row, right, row + 1, color)
				}
			}
		}
	}

	/** An X of two diagonal strokes inside a square of [halfSize] around the centre. */
	fun cross(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, halfSize: Float, thickness: Float, color: Int, fine: Boolean = true) {
		line(context, centerX - halfSize, centerY - halfSize, centerX + halfSize, centerY + halfSize, thickness, color, fine)
		line(context, centerX + halfSize, centerY - halfSize, centerX - halfSize, centerY + halfSize, thickness, color, fine)
	}

	/** A straight stroke of [thickness] GUI pixels with square ends, e.g. a winning line. */
	fun line(context: GuiGraphicsExtractor, x0: Float, y0: Float, x1: Float, y1: Float, thickness: Float, color: Int, fine: Boolean = true) {
		val length = sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0))
		if (length <= 0f || thickness <= 0f) return
		withPixels(context, fine) { scale ->
			val ax = x0 * scale
			val ay = y0 * scale
			val dx = (x1 - x0) / length
			val dy = (y1 - y0) / length
			val half = thickness * scale / 2f
			val span = length * scale
			// Corners of the stroke rectangle bound the rows to scan.
			val nx = -dy
			val ny = dx
			val top = floor(minOf(ay + ny * half, ay - ny * half, ay + dy * span + ny * half, ay + dy * span - ny * half)).toInt()
			val bottom = ceil(maxOf(ay + ny * half, ay - ny * half, ay + dy * span + ny * half, ay + dy * span - ny * half)).toInt()
			for (row in top until bottom) {
				val y = row + 0.5f - ay
				// Points (x, y) inside the stroke satisfy -half <= n·p <= half and 0 <= d·p <= span; solve both for x.
				var from = Float.NEGATIVE_INFINITY
				var to = Float.POSITIVE_INFINITY
				if (abs(nx) < EPSILON) {
					if (y * ny < -half || y * ny > half) continue
				} else {
					val a = (-half - y * ny) / nx
					val b = (half - y * ny) / nx
					from = maxOf(from, minOf(a, b))
					to = minOf(to, maxOf(a, b))
				}
				if (abs(dx) < EPSILON) {
					if (y * dy < 0f || y * dy > span) continue
				} else {
					val a = -y * dy / dx
					val b = (span - y * dy) / dx
					from = maxOf(from, minOf(a, b))
					to = minOf(to, maxOf(a, b))
				}
				if (to - from < 0.5f) continue
				context.fill(Math.round(ax + from), row, Math.round(ax + to), row + 1, color)
			}
		}
	}

	/** A rectangle with rounded corners of [radius] GUI pixels, e.g. a tile or a card. */
	fun roundedRect(context: GuiGraphicsExtractor, left: Float, top: Float, right: Float, bottom: Float, radius: Float, color: Int, fine: Boolean = true) {
		if (right <= left || bottom <= top) return
		withPixels(context, fine) { scale ->
			val l = left * scale
			val t = top * scale
			val r = right * scale
			val b = bottom * scale
			val corner = (radius * scale).coerceIn(0f, minOf(r - l, b - t) / 2f)
			val cornerRows = ceil(corner).toInt()
			for (index in 0 until cornerRows) {
				val dy = corner - (index + 0.5f)
				val inset = corner - sqrt((corner * corner - dy * dy).coerceAtLeast(0f))
				val rowTop = Math.round(t) + index
				val rowBottom = Math.round(b) - index - 1
				context.fill(Math.round(l + inset), rowTop, Math.round(r - inset), rowTop + 1, color)
				context.fill(Math.round(l + inset), rowBottom, Math.round(r - inset), rowBottom + 1, color)
			}
			context.fill(Math.round(l), Math.round(t) + cornerRows, Math.round(r), Math.round(b) - cornerRows, color)
		}
	}

	/** Runs [draw] in physical-pixel coordinates (scaled by the GUI scale) or in GUI pixels when not [fine]. */
	private inline fun withPixels(context: GuiGraphicsExtractor, fine: Boolean, draw: (scale: Float) -> Unit) {
		val scale = if (fine) Minecraft.getInstance().window.guiScale.coerceAtLeast(1) else 1
		if (scale == 1) {
			draw(1f)
			return
		}
		val pose = context.pose()
		pose.pushMatrix()
		pose.scale(1f / scale, 1f / scale)
		draw(scale.toFloat())
		pose.popMatrix()
	}

	private const val EPSILON = 1e-6f
}
