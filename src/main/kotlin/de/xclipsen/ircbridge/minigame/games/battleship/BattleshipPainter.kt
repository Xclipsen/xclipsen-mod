package de.xclipsen.ircbridge.minigame.games.battleship

import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenUiTokens
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.FLEET
import de.xclipsen.ircbridge.minigame.games.battleship.logic.BattleshipBoard.SIZE
import de.xclipsen.ircbridge.minigame.games.battleship.logic.Ship
import de.xclipsen.ircbridge.minigame.ui.BoardGrid
import de.xclipsen.ircbridge.minigame.ui.BoardPainter
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * Drawing pieces of the Battleship grids: water, hulls, shot markers, the aiming reticle and the coordinates. All
 * shapes snap to whole GUI pixels or go through [BoardPainter]'s physical-pixel rasteriser, so they stay crisp.
 */
internal object BattleshipPainter {
	/** A night-blue sea tint for grid cells: the grids read as water within the Purple Sky frame. */
	const val WATER = 0xD0141A3A.toInt()

	/** Hit markers: a red-orange fire with a hot core, the classic red peg. */
	const val HIT = 0xFFE5533D.toInt()
	const val HIT_CORE = 0xFFFFC36B.toInt()

	/** Water where a hit landed on a ship that is not sunk yet; the dark wine red marks "damaged, keep firing here". */
	const val HIT_WATER = 0xD03A1830.toInt()

	/** Misses: a pale blue-white splash, the classic white peg, light enough on the night water. */
	const val MISS = 0xFFB4C3E0.toInt()

	/** Embers glowing on sunk wrecks. */
	const val EMBER = 0xFFB8432F.toInt()

	/** The burnt-out tone a sunk hull is mixed towards: a dark violet-grey that sits on the night water. */
	private const val WRECK = 0xFF241D38.toInt()
	private const val HULL_SHADE = 0.82f
	private const val TURRET_SHADE = 0.55f
	private const val WRECK_MIX = 0.68f

	val OWN_HULL: Int = shade(BattleshipGame.FRIENDLY_COLOR, HULL_SHADE)
	val ENEMY_HULL: Int = shade(BattleshipGame.ENEMY_COLOR, HULL_SHADE)
	val OWN_WRECK: Int = XclipsenMotion.lerpColor(OWN_HULL, WRECK, WRECK_MIX)
	val ENEMY_WRECK: Int = XclipsenMotion.lerpColor(ENEMY_HULL, WRECK, WRECK_MIX)

	private val COLUMN_NAMES = Array(SIZE) { ('A' + it).toString() }
	private val ROW_NAMES = Array(SIZE) { (it + 1).toString() }
	private val COORDINATES = Array(SIZE * SIZE) { COLUMN_NAMES[it % SIZE] + ROW_NAMES[it / SIZE] }

	/** "D4" for x = 3, y = 3. */
	fun coordinate(cell: Int): String = COORDINATES[cell]

	/** The grid's dark frame and water cells; [pulse] > 0 adds the turn outline in [accent]. */
	fun water(context: GuiGraphicsExtractor, grid: BoardGrid, accent: Int, pulse: Float) {
		BoardPainter.frame(context, grid, padding = BattleshipLayout.FRAME)
		if (pulse > 0f) {
			val pad = BattleshipLayout.FRAME
			BoardPainter.outline(context, grid.left - pad, grid.top - pad, grid.right + pad, grid.bottom + pad, XclipsenMotion.fade(accent, pulse))
		}
		for (cell in 0 until grid.cellCount) BoardPainter.cell(context, grid, cell, WATER)
	}

	/** Column letters above and row numbers left of [grid]; the coordinates of [focusCell] light up. */
	fun coordinates(context: GuiGraphicsExtractor, font: Font, grid: BoardGrid, focusCell: Int) {
		val size = grid.cellSize
		val focusCol = if (focusCell >= 0) focusCell % SIZE else -1
		val focusRow = if (focusCell >= 0) focusCell / SIZE else -1
		val labelY = grid.top - BattleshipLayout.FRAME - BattleshipLayout.LABEL_HEIGHT
		for (col in 0 until SIZE) {
			val text = COLUMN_NAMES[col]
			val x = grid.cellLeft(col) + (size - font.width(text) + 1) / 2
			context.text(font, text, x, labelY, if (col == focusCol) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else BoardPainter.HINT_TEXT, false)
		}
		for (row in 0 until SIZE) {
			val text = ROW_NAMES[row]
			val y = grid.cellTop(row) + (size - BattleshipLayout.GLYPH_HEIGHT) / 2
			val x = grid.left - BattleshipLayout.FRAME - LABEL_GAP - font.width(text) + 1
			context.text(font, text, x, y, if (row == focusRow) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else BoardPainter.HINT_TEXT, false)
		}
	}

	/**
	 * A grid title such as "YOUR FLEET" in the top row of [chrome]. With [sunk], that fleet's ships follow as small
	 * pills at the right end when they fit: afloat ships in [hull], sunk ones as struck-out wrecks.
	 */
	fun title(context: GuiGraphicsExtractor, font: Font, text: String, grid: BoardGrid, chrome: BattleshipLayout.Chrome, active: Boolean, hull: Int, wreck: Int, sunk: BooleanArray?) {
		val left = grid.left - BattleshipLayout.FRAME
		val right = grid.right + BattleshipLayout.FRAME
		val y = grid.top - chrome.above
		context.text(font, text, left, y, if (active) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
		if (sunk == null) return
		val unit = (grid.cellSize / 4).coerceIn(2, 4)
		val gap = unit - 1
		val width = FLEET.sum() * unit + (FLEET.size - 1) * gap
		if (left + font.width(text) + TITLE_PILL_GAP + width > right) return
		val height = (grid.cellSize / 3).coerceIn(3, 5)
		val top = y + (BattleshipLayout.GLYPH_HEIGHT - height) / 2
		var x = right - width
		for (slot in FLEET.indices) {
			val pillWidth = FLEET[slot] * unit
			val gone = sunk.getOrElse(slot) { false }
			BoardPainter.roundedRect(context, x.toFloat(), top.toFloat(), (x + pillWidth).toFloat(), (top + height).toFloat(), height / 2f, if (gone) wreck else hull)
			if (gone) context.fill(x - 1, top + height / 2, x + pillWidth + 1, top + height / 2 + 1, HIT)
			x += pillWidth + gap
		}
	}

	/** A cross-hair band through [cell]'s row and column, so the target's coordinates are easy to follow. */
	fun band(context: GuiGraphicsExtractor, grid: BoardGrid, cell: Int, color: Int) {
		val left = grid.cellLeftOf(cell)
		val top = grid.cellTopOf(cell)
		context.fill(grid.left, top, grid.right, top + grid.cellSize, color)
		context.fill(left, grid.top, left + grid.cellSize, top, color)
		context.fill(left, top + grid.cellSize, left + grid.cellSize, grid.bottom, color)
	}

	/**
	 * A ship seen from above: a pill-shaped hull with a turret on every segment. [scale] shrinks it around its
	 * centre (for pop-in animations); the turrets are left out while it animates.
	 */
	fun hull(context: GuiGraphicsExtractor, grid: BoardGrid, ship: Ship, color: Int, scale: Float = 1f) {
		val size = grid.cellSize
		val inset = (size / HULL_INSET_DIVISOR).coerceAtLeast(1)
		val lastX = if (ship.horizontal) ship.x + ship.length - 1 else ship.x
		val lastY = if (ship.horizontal) ship.y else ship.y + ship.length - 1
		var left = (grid.cellLeft(ship.x) + inset).toFloat()
		var top = (grid.cellTop(ship.y) + inset).toFloat()
		var right = (grid.cellLeft(lastX) + size - inset).toFloat()
		var bottom = (grid.cellTop(lastY) + size - inset).toFloat()
		if (scale != 1f) {
			val shrinkX = (right - left) * (1f - scale) / 2f
			val shrinkY = (bottom - top) * (1f - scale) / 2f
			left += shrinkX
			right -= shrinkX
			top += shrinkY
			bottom -= shrinkY
		}
		BoardPainter.roundedRect(context, left, top, right, bottom, minOf(right - left, bottom - top) / 2f, color)
		if (scale != 1f || size < TURRET_MIN_CELL) return
		val turret = (size / TURRET_DIVISOR).coerceAtLeast(2)
		val turretColor = shade(color, TURRET_SHADE)
		for (segment in 0 until ship.length) {
			val x = grid.cellLeft(if (ship.horizontal) ship.x + segment else ship.x) + (size - turret) / 2
			val y = grid.cellTop(if (ship.horizontal) ship.y else ship.y + segment) + (size - turret) / 2
			context.fill(x, y, x + turret, y + turret, turretColor)
		}
	}

	/** A small splash dot with cut corners; [scale] < 1 while it pops in. */
	fun miss(context: GuiGraphicsExtractor, grid: BoardGrid, cell: Int, scale: Float = 1f) {
		val size = Math.round((grid.cellSize / MISS_DIVISOR).coerceAtLeast(2) * scale.coerceAtLeast(0.3f)).coerceAtLeast(1)
		val left = grid.cellLeftOf(cell) + (grid.cellSize - size) / 2
		val top = grid.cellTopOf(cell) + (grid.cellSize - size) / 2
		if (size >= 4) {
			context.fill(left + 1, top, left + size - 1, top + size, MISS)
			context.fill(left, top + 1, left + 1, top + size - 1, MISS)
			context.fill(left + size - 1, top + 1, left + size, top + size - 1, MISS)
		} else {
			context.fill(left, top, left + size, top + size, MISS)
		}
	}

	/**
	 * A hit on a ship still afloat: a burning fire charge when cells fit the item (scaled down a little below
	 * 16 px), otherwise a red peg with a hot core. [scale] grows it in from the impact.
	 */
	fun fire(context: GuiGraphicsExtractor, grid: BoardGrid, cell: Int, scale: Float = 1f) {
		val size = grid.cellSize
		val centerX = grid.cellLeftOf(cell) + size / 2f
		val centerY = grid.cellTopOf(cell) + size / 2f
		if (size >= BattleshipLayout.ICON_MIN_CELL) {
			val itemScale = minOf(1f, size.toFloat() / BattleshipLayout.ICON_CELL) * scale
			val pose = context.pose()
			pose.pushMatrix()
			pose.translate(centerX, centerY)
			if (itemScale != 1f) pose.scale(itemScale, itemScale)
			context.item(BattleshipGame.fireIcon, -ICON_HALF, -ICON_HALF)
			pose.popMatrix()
			return
		}
		BoardPainter.disc(context, centerX, centerY, size * PEG_SHARE * scale, HIT)
		BoardPainter.disc(context, centerX, centerY, size * CORE_SHARE * scale, HIT_CORE)
	}

	/** A glowing ember on a segment of a sunk wreck. */
	fun ember(context: GuiGraphicsExtractor, grid: BoardGrid, cell: Int) {
		val size = (grid.cellSize / EMBER_DIVISOR).coerceAtLeast(2)
		val left = grid.cellLeftOf(cell) + (grid.cellSize - size) / 2
		val top = grid.cellTopOf(cell) + (grid.cellSize - size) / 2
		context.fill(left, top, left + size, top + size, EMBER)
		if (size >= 4) context.fill(left + 1, top + 1, left + size - 1, top + size - 1, HIT)
	}

	/** The aiming reticle: a thin ring with four ticks from the cell edges and a centre dot. */
	fun reticle(context: GuiGraphicsExtractor, grid: BoardGrid, cell: Int, color: Int) {
		val size = grid.cellSize
		val left = grid.cellLeftOf(cell)
		val top = grid.cellTopOf(cell)
		BoardPainter.ring(context, left + size / 2f, top + size / 2f, size * RETICLE_SHARE, 1f, color)
		// Even cells have no middle pixel, so the ticks are two pixels wide there and stay centred.
		val thickness = if (size % 2 == 0) 2 else 1
		val middle = (size - thickness) / 2
		val tick = (size / TICK_DIVISOR).coerceAtLeast(2)
		context.fill(left, top + middle, left + tick, top + middle + thickness, color)
		context.fill(left + size - tick, top + middle, left + size, top + middle + thickness, color)
		context.fill(left + middle, top, left + middle + thickness, top + tick, color)
		context.fill(left + middle, top + size - tick, left + middle + thickness, top + size, color)
		if (size >= TURRET_MIN_CELL) context.fill(left + middle, top + middle, left + middle + thickness, top + middle + thickness, color)
	}

	/** Corner brackets around [cell], e.g. for the last shot or the keyboard cursor. */
	fun brackets(context: GuiGraphicsExtractor, grid: BoardGrid, cell: Int, color: Int) {
		val left = grid.cellLeftOf(cell)
		val top = grid.cellTopOf(cell)
		val right = left + grid.cellSize
		val bottom = top + grid.cellSize
		val arm = (grid.cellSize / BRACKET_DIVISOR).coerceAtLeast(2)
		context.fill(left, top, left + arm, top + 1, color)
		context.fill(left, top + 1, left + 1, top + arm, color)
		context.fill(right - arm, top, right, top + 1, color)
		context.fill(right - 1, top + 1, right, top + arm, color)
		context.fill(left, bottom - 1, left + arm, bottom, color)
		context.fill(left, bottom - arm, left + 1, bottom - 1, color)
		context.fill(right - arm, bottom - 1, right, bottom, color)
		context.fill(right - 1, bottom - arm, right, bottom - 1, color)
	}

	/** An expanding, fading ring where a shot just landed; [progress] runs 0..1. */
	fun ripple(context: GuiGraphicsExtractor, grid: BoardGrid, cell: Int, color: Int, progress: Float) {
		val size = grid.cellSize
		val eased = XclipsenMotion.easeOutCubic(progress)
		val radius = XclipsenMotion.lerp(size * RIPPLE_START_SHARE, size * RIPPLE_END_SHARE, eased)
		val thickness = (size / RIPPLE_THICKNESS_DIVISOR).coerceAtLeast(1f)
		BoardPainter.ring(context, grid.cellLeftOf(cell) + size / 2f, grid.cellTopOf(cell) + size / 2f, radius, thickness, XclipsenMotion.fade(color, 1f - eased))
	}

	/** [color] with its red, green and blue scaled by [factor]; alpha is kept. */
	fun shade(color: Int, factor: Float): Int {
		val red = Math.round((color ushr 16 and 0xFF) * factor).coerceIn(0, 255)
		val green = Math.round((color ushr 8 and 0xFF) * factor).coerceIn(0, 255)
		val blue = Math.round((color and 0xFF) * factor).coerceIn(0, 255)
		return (color and ALPHA_MASK) or (red shl 16) or (green shl 8) or blue
	}

	/** [color] with its alpha replaced by [alpha] (0..1). */
	fun withAlpha(color: Int, alpha: Float): Int = XclipsenMotion.fade(color or ALPHA_MASK, alpha)

	private const val ALPHA_MASK = 0xFF shl 24
	private const val LABEL_GAP = 2
	private const val TITLE_PILL_GAP = 8
	private const val ICON_HALF = 8
	private const val HULL_INSET_DIVISOR = 8
	private const val TURRET_DIVISOR = 4
	private const val TURRET_MIN_CELL = 8
	private const val MISS_DIVISOR = 4
	private const val EMBER_DIVISOR = 3
	private const val TICK_DIVISOR = 5
	private const val BRACKET_DIVISOR = 4
	private const val PEG_SHARE = 0.3f
	private const val CORE_SHARE = 0.13f
	private const val RETICLE_SHARE = 0.36f
	private const val RIPPLE_START_SHARE = 0.2f
	private const val RIPPLE_END_SHARE = 0.85f
	private const val RIPPLE_THICKNESS_DIVISOR = 10f
}
