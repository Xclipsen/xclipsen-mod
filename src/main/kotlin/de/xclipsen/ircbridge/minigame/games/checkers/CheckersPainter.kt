package de.xclipsen.ircbridge.minigame.games.checkers

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Draws Checkers pieces: a round top face with a groove over a darker side, seen slightly from above, so the pieces
 * read as tokens standing on the board. Kings wear a crown. Pieces are dimmed by blending towards the playable
 * square colour instead of alpha, which keeps the stacked shapes opaque and clean; only ghosts are translucent.
 */
internal object CheckersPainter {
	/** The two-tone board: a warm hint in the greys suggests wood while staying within the monochrome UI. */
	const val LIGHT_SQUARE = 0xFF383532.toInt()
	const val DARK_SQUARE = 0xFF1C1B19.toInt()

	/** Shadow under a lifted piece. */
	private const val LIFT_SHADOW = 0x70000000

	/** Marks a piece that the previewed move would capture: dark, so it reads on red and on white pieces. */
	private const val CAPTURE_MARK = XclipsenUiTokens.TEXT_ON_ACCENT

	private const val DEPTH_SHARE = 0.2f
	private const val GROOVE_SHARE = 0.64f
	private const val GROOVE_STROKE_SHARE = 0.1f
	private const val GROOVE_MIX = 0.5f
	private const val CROWN_SHARE = 0.5f
	private const val CROWN_HEIGHT_SHARE = 1.3f
	private const val CROWN_BAND_SHARE = 0.34f
	private const val CROWN_VALLEY = 0.42f
	private const val MARK_SHARE = 0.4f
	private const val MARK_STROKE_SHARE = 0.2f
	private const val MARK_ALPHA = 0.85f

	/** Visible thickness of a piece of [radius]; the top face sits this much above the side's centre. */
	fun depth(radius: Float): Float = (radius * DEPTH_SHARE).coerceAtLeast(1f)

	/**
	 * A piece centred on ([centerX], [centerY]). [dim] 1 is full colour, lower values blend into the board;
	 * [lift] raises it above a shadow (selected); [crownScale] animates a new king's crown.
	 */
	fun piece(
		context: GuiGraphicsExtractor,
		centerX: Float,
		centerY: Float,
		radius: Float,
		seat: Int,
		king: Boolean,
		dim: Float = 1f,
		lift: Float = 0f,
		crownScale: Float = 1f,
	) {
		if (radius <= 0f) return
		val depth = depth(radius)
		val faceY = centerY - depth / 2f - lift
		val face = blend(CheckersGame.seatColor(seat), dim)
		val side = blend(CheckersGame.edgeColor(seat), dim)
		if (lift > 0f) BoardPainter.disc(context, centerX, centerY + depth / 2f, radius, LIFT_SHADOW)
		BoardPainter.disc(context, centerX, faceY + depth, radius, side)
		BoardPainter.disc(context, centerX, faceY, radius, face)
		BoardPainter.ring(context, centerX, faceY, radius * GROOVE_SHARE, grooveStroke(radius), XclipsenMotion.lerpColor(face, side, GROOVE_MIX))
		if (king && crownScale > 0f) crown(context, centerX, faceY, radius * CROWN_SHARE * crownScale, blend(CheckersGame.crownColor(seat), dim))
	}

	/** A flat translucent piece: the preview of a move or the own move awaiting the server. */
	fun ghost(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, radius: Float, seat: Int, king: Boolean, alpha: Float) {
		if (radius <= 0f) return
		val faceY = centerY - depth(radius) / 2f
		BoardPainter.disc(context, centerX, faceY, radius, XclipsenMotion.fade(CheckersGame.seatColor(seat), alpha))
		BoardPainter.ring(context, centerX, faceY, radius * GROOVE_SHARE, grooveStroke(radius), XclipsenMotion.fade(CheckersGame.edgeColor(seat), alpha))
		if (king) crown(context, centerX, faceY, radius * CROWN_SHARE, XclipsenMotion.fade(CheckersGame.crownColor(seat), alpha))
	}

	/** A cross over a piece of [radius] that the previewed or pending move captures. */
	fun captureMark(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, radius: Float) {
		val faceY = centerY - depth(radius) / 2f
		val stroke = (radius * MARK_STROKE_SHARE).coerceAtLeast(1.5f)
		BoardPainter.cross(context, centerX, faceY, radius * MARK_SHARE, stroke, XclipsenMotion.fade(CAPTURE_MARK, MARK_ALPHA))
	}

	/**
	 * A three-pointed crown of [halfWidth] centred on the face: a solid band below three spikes whose valleys sit at
	 * [CROWN_VALLEY] of the spike height. Filled row by row in physical pixels so it stays crisp at every GUI scale.
	 */
	private fun crown(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, halfWidth: Float, color: Int) {
		if (halfWidth < 1f) return
		val height = halfWidth * CROWN_HEIGHT_SHARE
		val top = centerY - height * 0.55f
		val bottom = top + height
		val bandTop = bottom - height * CROWN_BAND_SHARE
		val left = centerX - halfWidth
		val right = centerX + halfWidth
		inPhysicalPixels(context) { scale ->
			for (row in floor(top * scale).toInt() until ceil(bottom * scale).toInt()) {
				val y = (row + 0.5f) / scale
				if (y < top || y >= bottom) continue
				val reach = if (y >= bandTop) 0f else (bandTop - y) / (bandTop - top)
				if (reach <= CROWN_VALLEY) {
					span(context, left, right, row, scale, color)
					continue
				}
				val spread = (1f - reach) / (1f - CROWN_VALLEY) * halfWidth / 2f
				span(context, left, left + spread, row, scale, color)
				span(context, centerX - spread, centerX + spread, row, scale, color)
				span(context, right - spread, right, row, scale, color)
			}
		}
	}

	private fun span(context: GuiGraphicsExtractor, from: Float, to: Float, row: Int, scale: Float, color: Int) {
		val left = Math.round(from * scale)
		val right = Math.round(to * scale)
		if (right > left) context.fill(left, row, right, row + 1, color)
	}

	private fun grooveStroke(radius: Float): Float = (radius * GROOVE_STROKE_SHARE).coerceAtLeast(1f)

	private fun blend(color: Int, dim: Float): Int = if (dim >= 1f) color else XclipsenMotion.lerpColor(DARK_SQUARE, color, dim)

	/** Runs [draw] in physical pixels, like [BoardPainter]'s shapes, so custom shapes match their crispness. */
	private inline fun inPhysicalPixels(context: GuiGraphicsExtractor, draw: (scale: Float) -> Unit) {
		val scale = Minecraft.getInstance().window.guiScale.coerceAtLeast(1)
		val pose = context.pose()
		pose.pushMatrix()
		pose.scale(1f / scale, 1f / scale)
		draw(scale.toFloat())
		pose.popMatrix()
	}
}
