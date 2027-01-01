package de.xclipsen.ircbridge

import kotlin.math.abs
import kotlin.math.max

/** Where a HUD element is on the screen, in GUI pixels. */
internal data class HudBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
	val width: Float get() = right - left
	val height: Float get() = bottom - top

	fun moved(x: Float, y: Float): HudBox = HudBox(left + x, top + y, right + x, bottom + y)

	fun overlaps(other: HudBox): Boolean = left < other.right && other.left < right && top < other.bottom && other.top < bottom

	fun contains(x: Double, y: Double): Boolean = x >= left && x <= right && y >= top && y <= bottom

	companion object {
		/** The box around all of [boxes]. */
		fun around(boxes: Collection<HudBox>): HudBox =
			HudBox(boxes.minOf { it.left }, boxes.minOf { it.top }, boxes.maxOf { it.right }, boxes.maxOf { it.bottom })
	}
}

/** The corners of a [HudBox]; dragging one scales the element while the opposite corner stays. */
internal enum class HudCorner(val isRight: Boolean, val isBottom: Boolean) {
	TOP_LEFT(false, false),
	TOP_RIGHT(true, false),
	BOTTOM_LEFT(false, true),
	BOTTOM_RIGHT(true, true);

	fun x(box: HudBox): Float = if (isRight) box.right else box.left

	fun y(box: HudBox): Float = if (isBottom) box.bottom else box.top

	private val opposite: HudCorner get() = entries.first { it.isRight != isRight && it.isBottom != isBottom }

	/**
	 * The scale of an element at [start], [width] x [height] pixels before scaling, when this corner is dragged to
	 * ([x], [y]). It grows no further than to the edge of the screen, which would push the opposite corner away.
	 */
	fun scaleFor(start: HudBox, width: Float, height: Float, x: Float, y: Float, screenWidth: Int, screenHeight: Int): Float {
		val awayX = (x - opposite.x(start)) * if (isRight) 1f else -1f
		val awayY = (y - opposite.y(start)) * if (isBottom) 1f else -1f
		val roomX = if (isRight) screenWidth - start.left else start.right
		val roomY = if (isBottom) screenHeight - start.top else start.bottom
		return HudElementPlacement.safeScale(minOf(max(awayX / width, awayY / height), roomX / width, roomY / height))
	}

	/** Where the top left corner goes with [scale], so that the opposite corner of [start] stays. */
	fun originFor(start: HudBox, width: Float, height: Float, scale: Float): Pair<Float, Float> =
		(if (isRight) start.left else start.right - width * scale) to (if (isBottom) start.top else start.bottom - height * scale)
}

/** How a dragged box snaps: the move to make, and the lines it then stands on (null: none). */
internal class HudSnap(val x: Float, val y: Float, val lineX: Float?, val lineY: Float?)

internal object HudLayout {
	/** So close to a line a dragged element jumps onto it. */
	private const val SNAP_DISTANCE = 4f
	/** The gap left between elements that are stacked. */
	private const val STACK_GAP = 4f

	/**
	 * Moves [box] by ([x], [y]), kept on the screen. With [snap] its edges and its middle jump onto the edges and middles of
	 * [others] and of the screen when they are close.
	 */
	fun drag(box: HudBox, x: Float, y: Float, others: List<HudBox>, screenWidth: Int, screenHeight: Int, snap: Boolean): HudSnap {
		val moveX = keep(x, box.left, box.right, screenWidth)
		val moveY = keep(y, box.top, box.bottom, screenHeight)
		if (!snap) return HudSnap(moveX, moveY, null, null)
		val screen = HudBox(0f, 0f, screenWidth.toFloat(), screenHeight.toFloat())
		val (snapX, lineX) = snapTo(box.left + moveX, box.right + moveX, (others + screen).map { it.left to it.right })
		val (snapY, lineY) = snapTo(box.top + moveY, box.bottom + moveY, (others + screen).map { it.top to it.bottom })
		// A line that would push the box off the screen does not count.
		val fitsX = keep(moveX + snapX, box.left, box.right, screenWidth) == moveX + snapX
		val fitsY = keep(moveY + snapY, box.top, box.bottom, screenHeight) == moveY + snapY
		return HudSnap(if (fitsX) moveX + snapX else moveX, if (fitsY) moveY + snapY else moveY, lineX.takeIf { fitsX }, lineY.takeIf { fitsY })
	}

	private fun keep(move: Float, start: Float, end: Float, screen: Int): Float = move.coerceIn(-start, (screen - end).coerceAtLeast(-start))

	/** The shortest way from an edge or the middle of [start]..[end] to one of [spans], and the line there. */
	private fun snapTo(start: Float, end: Float, spans: List<Pair<Float, Float>>): Pair<Float, Float?> {
		var best = 0f
		var line: Float? = null
		for (own in listOf(start, end, (start + end) / 2f)) {
			for ((from, to) in spans) {
				for (target in listOf(from, to, (from + to) / 2f)) {
					val way = target - own
					if (abs(way) <= SNAP_DISTANCE && (line == null || abs(way) < abs(best))) {
						best = way
						line = target
					}
				}
			}
		}
		return best to line
	}

	/** How far down [box] has to go to stand below everything of [taken] in its way; 0 where it never fits above [screenHeight]. */
	fun stackBelow(box: HudBox, taken: List<HudBox>, screenHeight: Int): Float {
		var shift = 0f
		while (true) {
			val blocker = taken.firstOrNull { it.overlaps(box.moved(0f, shift)) } ?: return shift
			shift = blocker.bottom + STACK_GAP - box.top
			if (box.bottom + shift > screenHeight) return 0f
		}
	}
}
