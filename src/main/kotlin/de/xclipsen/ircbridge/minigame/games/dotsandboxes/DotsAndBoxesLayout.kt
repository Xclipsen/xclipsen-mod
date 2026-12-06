package de.xclipsen.ircbridge.minigame.games.dotsandboxes

import de.xclipsen.ircbridge.minigame.games.dotsandboxes.logic.DotsAndBoxesGeometry
import kotlin.math.floor

/**
 * Where everything of a Dots and Boxes board sits, in GUI pixels, and which line the pointer means. Dots lie
 * [pitch] apart on whole pixels; each dot owns a [stroke] × [stroke] square, and a line is a [stroke]-wide strip
 * from one dot centre to the next, so lines, dots and box tiles stay pixel-aligned at every size.
 */
internal class DotsAndBoxesLayout {
	var geometry: DotsAndBoxesGeometry = requireNotNull(DotsAndBoxesGeometry.of(DotsAndBoxesGeometry.DEFAULT_SIZE))
		private set
	var pitch = 0
		private set
	var stroke = 0
		private set

	/** Space between the outer dots and the frame; the pointer still selects border lines there. */
	var margin = 0
		private set

	/** Gap between a box tile and the line strips around it. */
	var tileGap = 0
		private set

	/** Left and top edge of the first dot's square. */
	var left = 0
		private set
	var top = 0
		private set

	val size: Int get() = geometry.size

	/** Width and height of the dot lattice, from the first dot's square to the last one's. */
	val span: Int get() = size * pitch + stroke
	val frameLeft: Int get() = left - margin
	val frameTop: Int get() = top - margin
	val frameRight: Int get() = left + span + margin
	val frameBottom: Int get() = top + span + margin
	val tileSize: Int get() = pitch - stroke - tileGap * 2

	/** Picks the largest pitch whose framed board fits the area, clamped to a readable range, and centres it. */
	fun fit(areaLeft: Int, areaTop: Int, areaWidth: Int, areaHeight: Int, geometry: DotsAndBoxesGeometry) {
		this.geometry = geometry
		val room = minOf(areaWidth, areaHeight)
		var candidate = MAX_PITCH
		while (candidate > MIN_PITCH && geometry.size * candidate + strokeFor(candidate) + marginFor(candidate) * 2 > room) candidate--
		pitch = candidate
		stroke = strokeFor(candidate)
		margin = marginFor(candidate)
		tileGap = if (candidate >= WIDE_GAP_PITCH) 2 else 1
		left = areaLeft + (areaWidth - span) / 2
		top = areaTop + (areaHeight - span) / 2
	}

	fun dotX(col: Int): Int = left + col * pitch

	fun dotY(row: Int): Int = top + row * pitch

	fun dotCenterX(col: Int): Float = dotX(col) + stroke / 2f

	fun dotCenterY(row: Int): Float = dotY(row) + stroke / 2f

	fun tileLeft(box: Int): Int = dotX(box % size) + stroke + tileGap

	fun tileTop(box: Int): Int = dotY(box / size) + stroke + tileGap

	/** The strip of [line] from dot centre to dot centre; the dots drawn on top round its ends. */
	fun strokeLeft(line: Int): Int = dotX(geometry.lineCol(line)) + if (geometry.isHorizontal(line)) stroke / 2 else 0

	fun strokeTop(line: Int): Int = dotY(geometry.lineRow(line)) + if (geometry.isHorizontal(line)) 0 else stroke / 2

	fun strokeRight(line: Int): Int = if (geometry.isHorizontal(line)) strokeLeft(line) + pitch else strokeLeft(line) + stroke

	fun strokeBottom(line: Int): Int = if (geometry.isHorizontal(line)) strokeTop(line) + stroke else strokeTop(line) + pitch

	/** The gap a line fills between its two dots' squares, e.g. for its pencil guide. */
	fun gapLeft(line: Int): Int = if (geometry.isHorizontal(line)) dotX(geometry.lineCol(line)) + stroke else strokeLeft(line)

	fun gapTop(line: Int): Int = if (geometry.isHorizontal(line)) strokeTop(line) else dotY(geometry.lineRow(line)) + stroke

	fun gapRight(line: Int): Int = if (geometry.isHorizontal(line)) dotX(geometry.lineCol(line) + 1) else strokeRight(line)

	fun gapBottom(line: Int): Int = if (geometry.isHorizontal(line)) strokeBottom(line) else dotY(geometry.lineRow(line) + 1)

	/**
	 * The line a click at ([mouseX], [mouseY]) draws, or -1. Inside a box it is the nearest side still open, so a
	 * click anywhere in a box with three sides closes it; pointing right at a drawn line or into a finished box selects
	 * nothing. In the margin around the dots only the border line next to the pointer counts.
	 */
	fun lineAt(mouseX: Double, mouseY: Double, view: DotsAndBoxesView): Int {
		if (pitch <= 0) return -1
		val gridX = ((mouseX - dotCenterX(0)) / pitch).toFloat()
		val gridY = ((mouseY - dotCenterY(0)) / pitch).toFloat()
		val reach = (margin + stroke / 2f) / pitch
		if (gridX < -reach || gridY < -reach || gridX > size + reach || gridY > size + reach) return -1
		val col = floor(gridX).toInt().coerceIn(0, size - 1)
		val row = floor(gridY).toInt().coerceIn(0, size - 1)
		val sides = geometry.boxLines[row * size + col]
		val beyondX = if (gridX < 0f) -gridX else if (gridX > size) gridX - size else 0f
		val beyondY = if (gridY < 0f) -gridY else if (gridY > size) gridY - size else 0f
		if (beyondX > 0f || beyondY > 0f) {
			val border = when {
				beyondX >= beyondY -> if (gridX < 0f) sides[LEFT] else sides[RIGHT]
				else -> if (gridY < 0f) sides[TOP] else sides[BOTTOM]
			}
			return if (view.isOpen(border)) border else -1
		}
		val u = gridX - col
		val v = gridY - row
		var nearest = -1
		var nearestDistance = Float.MAX_VALUE
		var best = -1
		var bestDistance = Float.MAX_VALUE
		for (side in 0 until 4) {
			val distance = when (side) {
				TOP -> v
				BOTTOM -> 1f - v
				LEFT -> u
				else -> 1f - u
			}
			if (distance < nearestDistance) {
				nearest = sides[side]
				nearestDistance = distance
			}
			if (distance < bestDistance && view.isOpen(sides[side])) {
				best = sides[side]
				bestDistance = distance
			}
		}
		if (nearest != best && nearestDistance * pitch <= stroke) return -1
		return best
	}

	private companion object {
		// Order of DotsAndBoxesGeometry.boxLines.
		const val TOP = 0
		const val BOTTOM = 1
		const val LEFT = 2
		const val RIGHT = 3

		const val MIN_PITCH = 8
		const val MAX_PITCH = 56
		const val WIDE_GAP_PITCH = 24
		const val STROKE_SHARE = 0.1f
		const val MIN_STROKE = 2
		const val MAX_STROKE = 6
		const val MARGIN_SHARE = 0.3f
		const val MIN_MARGIN = 5

		fun strokeFor(pitch: Int): Int = Math.round(pitch * STROKE_SHARE).coerceIn(MIN_STROKE, MAX_STROKE)

		fun marginFor(pitch: Int): Int = Math.round(pitch * MARGIN_SHARE).coerceAtLeast(MIN_MARGIN)
	}
}
