package de.xclipsen.ircbridge.minigame.games.snake

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenShapes
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeBoard
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDeath
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeDirection
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeState
import de.xclipsen.ircbridge.minigame.games.snake.logic.SnakeVariant
import de.xclipsen.ircbridge.minigame.ui.BoardGrid
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import de.xclipsen.ircbridge.minigame.ui.MinigameUi
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.roundToInt

/**
 * Draws the Snake field: a checkered board, the apple (the Minecraft item, or a red dot on tiny cells), the snake
 * as one continuous rounded band that slides between cells, its head with eyes and the crash marker.
 *
 * The snake is drawn in physical pixels (GUI coordinates times the GUI scale), so the band keeps an exact width
 * and the head and tail slide one physical pixel at a time at every GUI scale. Only the head and the tail end
 * move during a step; every other joint sits on a cell centre, so the body costs one fill per segment plus a
 * rounded joint at each bend.
 */
internal class SnakePainter {
	val grid = BoardGrid(SnakeVariant.DEFAULT.board.width, SnakeVariant.DEFAULT.board.height, gap = 0)

	// Sizes in physical pixels, derived from the cell size and the GUI scale.
	private var scale = 0
	private var metricsCell = -1
	private var cellPx = 0
	private var bodyPx = 0
	private var bodyInset = 0
	private var bodyMid = 0
	private var headPx = 0
	private var headInset = 0

	fun layout(left: Int, top: Int, width: Int, height: Int, board: SnakeBoard) {
		grid.resize(board.width, board.height)
		grid.fit(left + PADDING, top + PADDING, width - PADDING * 2, height - PADDING * 2, MAX_CELL, MIN_CELL)
	}

	/** Call once per frame before drawing the snake; recomputes the pixel sizes when the cell or GUI scale changed. */
	fun prepare(guiScale: Int) {
		val nextScale = guiScale.coerceAtLeast(1)
		if (nextScale == scale && grid.cellSize == metricsCell) return
		scale = nextScale
		metricsCell = grid.cellSize
		cellPx = grid.cellSize * scale
		bodyPx = centred((cellPx * BODY_SHARE).roundToInt())
		bodyInset = (cellPx - bodyPx) / 2
		bodyMid = bodyInset + bodyPx / 2
		headPx = centred((cellPx * HEAD_SHARE).roundToInt())
		headInset = (cellPx - headPx) / 2
	}

	// ── Field ────────────────────────────────────────────────────────────────

	fun drawField(context: GuiGraphicsExtractor) {
		BoardPainter.frame(context, grid, PADDING)
		context.fill(grid.left, grid.top, grid.right, grid.bottom, BoardPainter.CELL)
		val size = grid.cellSize
		for (row in 0 until grid.rows) {
			val top = grid.cellTop(row)
			var col = (row + 1) % 2
			while (col < grid.cols) {
				val left = grid.cellLeft(col)
				context.fill(left, top, left + size, top + size, CHECKER)
				col += 2
			}
		}
	}

	/** A coloured border around the whole field, e.g. a pulsing gold one after a win. */
	fun drawFieldOutline(context: GuiGraphicsExtractor, color: Int) {
		XclipsenShapes.roundedFrame(context, grid.left - PADDING, grid.top - PADDING, grid.right + PADDING, grid.bottom + PADDING, BoardPainter.FRAME_RADIUS, color)
	}

	/** Lights up what the snake crashed into: the strip of wall in front of the head, or the bitten body cell. */
	fun drawCrash(context: GuiGraphicsExtractor, game: SnakeState, alpha: Float) {
		val crash = game.crash ?: return
		val color = XclipsenMotion.fade(SnakeGame.CRASH_COLOR, alpha)
		val size = grid.cellSize
		if (crash.cause == SnakeDeath.SELF) {
			if (crash.cell < 0) return
			val left = grid.cellLeftOf(crash.cell)
			val top = grid.cellTopOf(crash.cell)
			BoardPainter.outline(context, left, top, left + size, top + size, color, thickness = if (size >= THICK_RING_CELL) 2 else 1)
			return
		}
		val left = grid.cellLeftOf(game.head)
		val top = grid.cellTopOf(game.head)
		val glow = XclipsenMotion.fade(SnakeGame.CRASH_COLOR, alpha * WALL_GLOW_ALPHA)
		when (crash.direction) {
			SnakeDirection.UP -> wallStrip(context, grid.left, grid.top - PADDING, grid.right, grid.top, left, left + size, horizontal = true, glow, color)
			SnakeDirection.DOWN -> wallStrip(context, grid.left, grid.bottom, grid.right, grid.bottom + PADDING, left, left + size, horizontal = true, glow, color)
			SnakeDirection.LEFT -> wallStrip(context, grid.left - PADDING, grid.top, grid.left, grid.bottom, top, top + size, horizontal = false, glow, color)
			SnakeDirection.RIGHT -> wallStrip(context, grid.right, grid.top, grid.right + PADDING, grid.bottom, top, top + size, horizontal = false, glow, color)
		}
	}

	/** The whole wall side glows faintly; the part in front of the head is solid. */
	private fun wallStrip(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int, from: Int, to: Int, horizontal: Boolean, glow: Int, color: Int) {
		context.fill(left, top, right, bottom, glow)
		if (horizontal) context.fill(from, top, to, bottom, color) else context.fill(left, from, right, to, color)
	}

	// ── Apple ────────────────────────────────────────────────────────────────

	/** A soft red halo under the apple that breathes with [pulse], so the food is easy to find on a busy field. */
	fun drawFoodGlow(context: GuiGraphicsExtractor, cell: Int, scale: Float, pulse: Float) {
		if (cell < 0 || scale <= 0f) return
		val alpha = XclipsenMotion.lerp(GLOW_MIN_ALPHA, GLOW_MAX_ALPHA, pulse)
		BoardPainter.disc(context, centerX(cell), centerY(cell), grid.cellSize * GLOW_SHARE * scale, XclipsenMotion.fade(SnakeGame.APPLE_COLOR, alpha))
	}

	fun drawApple(context: GuiGraphicsExtractor, cell: Int, scale: Float) {
		if (cell < 0 || scale <= MIN_VISIBLE_SCALE) return
		val size = grid.cellSize
		if (size < ICON_MIN_CELL) {
			BoardPainter.disc(context, centerX(cell), centerY(cell), size * DOT_SHARE * scale, SnakeGame.APPLE_COLOR)
			return
		}
		val itemScale = size * APPLE_SHARE / ITEM_SIZE * scale
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(centerX(cell), centerY(cell))
		pose.scale(itemScale, itemScale)
		context.item(SnakeGame.appleIcon, -ITEM_SIZE.toInt() / 2, -ITEM_SIZE.toInt() / 2)
		pose.popMatrix()
	}

	// ── Snake ────────────────────────────────────────────────────────────────

	/**
	 * Draws [game]'s snake [progress] (0..1) of the way through its last step. Every colour is blended
	 * [tintAmount] towards [tint] (grey after a crash, gold after a win); [headTint] colours the head on its own.
	 */
	fun drawSnake(
		context: GuiGraphicsExtractor,
		game: SnakeState,
		progress: Float,
		tint: Int,
		tintAmount: Float,
		headTint: Int,
		headTintAmount: Float,
		eyes: Eyes,
	) {
		if (cellPx <= 0) return
		val length = game.length
		val slide = game.lastStep?.takeIf { progress < 1f }
		val headCell = game.head
		val tailCell = game.tail
		val headX = if (slide != null) XclipsenMotion.lerp(pxLeft(slide.from), pxLeft(slide.to), progress) else pxLeft(headCell)
		val headY = if (slide != null) XclipsenMotion.lerp(pxTop(slide.from), pxTop(slide.to), progress) else pxTop(headCell)
		val vacated = slide?.vacated ?: -1
		val tailX = if (vacated >= 0) XclipsenMotion.lerp(pxLeft(vacated), pxLeft(tailCell), progress) else pxLeft(tailCell)
		val tailY = if (vacated >= 0) XclipsenMotion.lerp(pxTop(vacated), pxTop(tailCell), progress) else pxTop(tailCell)

		val pose = context.pose()
		pose.pushMatrix()
		pose.scale(1f / scale, 1f / scale)
		// From the tail towards the head, so the segments nearer the head lie on top.
		val tailColor = bodyColor(length - 1, length, tint, tintAmount)
		roundedSquare(context, tailX, tailY, bodyInset, bodyPx, bodyPx / 2f, tailColor)
		if (vacated >= 0) connector(context, pxLeft(tailCell), pxTop(tailCell), tailX, tailY, tailColor)
		for (index in length - 1 downTo 1) {
			val cell = game.segment(index)
			val x = pxLeft(cell)
			val y = pxTop(cell)
			val color = bodyColor(index, length, tint, tintAmount)
			if (index == 1) connector(context, x, y, headX, headY, color) else connector(context, x, y, pxLeft(game.segment(index - 1)), pxTop(game.segment(index - 1)), color)
			val behind = if (index < length - 1) game.segment(index + 1) else vacated
			if (behind >= 0 && isBend(game.board, game.segment(index - 1), behind)) roundedSquare(context, x, y, bodyInset, bodyPx, bodyPx / 2f, color)
		}
		val headColor = XclipsenMotion.lerpColor(XclipsenMotion.lerpColor(SnakeGame.HEAD_COLOR, tint, tintAmount), headTint, headTintAmount)
		roundedSquare(context, headX, headY, headInset, headPx, headPx * HEAD_RADIUS_SHARE, headColor)
		val facing = if (game.isOver) game.heading else game.nextDirection
		drawEyes(context, headX + cellPx / 2f, headY + cellPx / 2f, facing, eyes)
		pose.popMatrix()
	}

	enum class Eyes { OPEN, BLINK, CROSSED }

	/** Two eyes on the front half of the head, looking where the snake will turn next. */
	private fun drawEyes(context: GuiGraphicsExtractor, centerX: Float, centerY: Float, facing: SnakeDirection, eyes: Eyes) {
		if (headPx < EYES_MIN_PX) return
		val forwardX = facing.dCol.toFloat()
		val forwardY = facing.dRow.toFloat()
		val eyeX = centerX + forwardX * headPx * EYE_FORWARD_SHARE
		val eyeY = centerY + forwardY * headPx * EYE_FORWARD_SHARE
		// The side axis is the forward axis turned by 90°.
		val sideX = -forwardY * headPx * EYE_SIDE_SHARE
		val sideY = forwardX * headPx * EYE_SIDE_SHARE
		val radius = (headPx * EYE_SHARE).coerceAtLeast(1f)
		drawEye(context, eyeX + sideX, eyeY + sideY, radius, forwardX, forwardY, eyes)
		drawEye(context, eyeX - sideX, eyeY - sideY, radius, forwardX, forwardY, eyes)
	}

	private fun drawEye(context: GuiGraphicsExtractor, x: Float, y: Float, radius: Float, forwardX: Float, forwardY: Float, eyes: Eyes) {
		when (eyes) {
			Eyes.OPEN -> {
				BoardPainter.disc(context, x, y, radius, EYE_WHITE, fine = false)
				val look = radius * PUPIL_LOOK_SHARE
				BoardPainter.disc(context, x + forwardX * look, y + forwardY * look, (radius * PUPIL_SHARE).coerceAtLeast(PUPIL_MIN_PX), PUPIL, fine = false)
			}
			// A closed eye is a short lid line across the look direction.
			Eyes.BLINK -> {
				val half = radius
				val thickness = (radius * LID_SHARE).coerceAtLeast(1f)
				BoardPainter.line(context, x - forwardY * half, y - forwardX * half, x + forwardY * half, y + forwardX * half, thickness, PUPIL, fine = false)
			}
			Eyes.CROSSED -> BoardPainter.cross(context, x, y, radius * CROSS_SHARE, (radius * LID_SHARE).coerceAtLeast(1f), PUPIL, fine = false)
		}
	}

	// ── Texts on the field ───────────────────────────────────────────────────

	/** A short message on a dark pill in the lower part of the field, e.g. how to start; left out when it does not fit. */
	fun drawHint(context: GuiGraphicsExtractor, font: Font, text: String, alpha: Float) {
		val halfWidth = font.width(text) / 2 + HINT_PADDING_X
		// A tiny field would cut the pill off; the status line below the board says the same.
		if (halfWidth * 2 > grid.width + PADDING * 2) return
		val centerX = (grid.left + grid.right) / 2
		val top = grid.top + (grid.height * HINT_POSITION_SHARE).toInt()
		BoardPainter.roundedRect(
			context,
			(centerX - halfWidth).toFloat(),
			(top - HINT_PADDING_Y).toFloat(),
			(centerX + halfWidth).toFloat(),
			(top + font.lineHeight + HINT_PADDING_Y - 1).toFloat(),
			HINT_RADIUS,
			XclipsenMotion.fade(BoardPainter.VEIL, alpha),
		)
		context.centeredText(font, text, centerX, top, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_TEXT_PRIMARY, alpha))
	}

	/** A label popping in near the top of the field, e.g. "Faster! Level 4". */
	fun drawBanner(context: GuiGraphicsExtractor, font: Font, text: String, scale: Float, alpha: Float) {
		if (alpha <= 0f) return
		MinigameUi.drawScaledCentered(context, font, text, (grid.left + grid.right) / 2, grid.top + BANNER_TOP, scale, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_TEXT_PRIMARY, alpha), shadow = true)
	}

	// ── Pixel helpers ────────────────────────────────────────────────────────

	/** A straight piece of the band from the middle of one cell box to the middle of another (same row or column). */
	private fun connector(context: GuiGraphicsExtractor, ax: Int, ay: Int, bx: Int, by: Int, color: Int) {
		if (ay == by) {
			val from = minOf(ax, bx) + bodyMid
			val to = maxOf(ax, bx) + bodyMid
			if (to > from) context.fill(from, ay + bodyInset, to, ay + bodyInset + bodyPx, color)
		} else if (ax == bx) {
			val from = minOf(ay, by) + bodyMid
			val to = maxOf(ay, by) + bodyMid
			context.fill(ax + bodyInset, from, ax + bodyInset + bodyPx, to, color)
		}
	}

	private fun roundedSquare(context: GuiGraphicsExtractor, x: Int, y: Int, inset: Int, size: Int, radius: Float, color: Int) {
		val left = (x + inset).toFloat()
		val top = (y + inset).toFloat()
		BoardPainter.roundedRect(context, left, top, left + size, top + size, radius, color, fine = false)
	}

	/** The neighbours on both sides of a joint differ in row and column only when the snake turns there. */
	private fun isBend(board: SnakeBoard, towardsHead: Int, behind: Int): Boolean =
		board.col(towardsHead) != board.col(behind) && board.row(towardsHead) != board.row(behind)

	private fun bodyColor(index: Int, length: Int, tint: Int, tintAmount: Float): Int {
		val along = if (length <= 2) 0f else (index - 1).toFloat() / (length - 2)
		val base = XclipsenMotion.lerpColor(SnakeGame.BODY_COLOR, SnakeGame.TAIL_COLOR, along)
		return if (tintAmount <= 0f) base else XclipsenMotion.lerpColor(base, tint, tintAmount)
	}

	/** Rounds a size inside the cell to the cell's parity, so the band sits exactly in the middle of it. */
	private fun centred(size: Int): Int {
		val clamped = size.coerceIn(1, cellPx.coerceAtLeast(1))
		if ((cellPx - clamped) % 2 == 0) return clamped
		return if (clamped > 1) clamped - 1 else clamped + 1
	}

	private fun pxLeft(cell: Int): Int = grid.cellLeftOf(cell) * scale

	private fun pxTop(cell: Int): Int = grid.cellTopOf(cell) * scale

	private fun centerX(cell: Int): Float = grid.cellLeftOf(cell) + grid.cellSize / 2f

	private fun centerY(cell: Int): Float = grid.cellTopOf(cell) + grid.cellSize / 2f

	companion object {
		/** Space between the cells and the frame; the wall crash marker lights up this strip. */
		const val PADDING = 3

		/** 4 px still shows the snake in a tiny window; 24 px keeps a 20×15 field compact on big screens. */
		const val MIN_CELL = 4
		const val MAX_CELL = 24

		/** Below this the apple item is unreadable and a red dot is drawn instead. */
		const val ICON_MIN_CELL = 9

		private const val THICK_RING_CELL = 12
		private const val BODY_SHARE = 0.66f
		private const val HEAD_SHARE = 0.86f
		private const val HEAD_RADIUS_SHARE = 0.34f
		private const val EYES_MIN_PX = 6
		private const val EYE_FORWARD_SHARE = 0.14f
		private const val EYE_SIDE_SHARE = 0.22f
		private const val EYE_SHARE = 0.14f
		private const val PUPIL_SHARE = 0.55f
		private const val PUPIL_MIN_PX = 0.75f
		private const val PUPIL_LOOK_SHARE = 0.35f
		private const val LID_SHARE = 0.5f
		private const val CROSS_SHARE = 0.85f
		private const val APPLE_SHARE = 0.92f
		private const val ITEM_SIZE = 16f
		private const val DOT_SHARE = 0.36f
		private const val GLOW_SHARE = 0.62f
		private const val GLOW_MIN_ALPHA = 0.08f
		private const val GLOW_MAX_ALPHA = 0.2f
		private const val WALL_GLOW_ALPHA = 0.3f
		private const val MIN_VISIBLE_SCALE = 0.02f
		private const val HINT_POSITION_SHARE = 0.72f
		private const val HINT_PADDING_X = 6
		private const val HINT_PADDING_Y = 4
		private const val HINT_RADIUS = 3f
		private const val BANNER_TOP = 6

		/** Every other cell is lifted by a faint white wash, a calm checkerboard that still shows the grid. */
		private val CHECKER = XclipsenMotion.fade(XclipsenUiTokens.NEBULA_TEXT_PRIMARY, 0.035f)

		private const val EYE_WHITE = XclipsenUiTokens.NEBULA_TEXT_PRIMARY

		/** Pupils and lids: a Purple Sky night ink, dark on the light eye and on the green head. */
		private const val PUPIL = 0xFF16112A.toInt()
	}
}
