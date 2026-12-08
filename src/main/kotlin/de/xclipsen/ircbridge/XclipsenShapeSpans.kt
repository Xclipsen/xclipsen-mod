package de.xclipsen.ircbridge

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * The rasterised form of one [XclipsenShapes] shape: axis-aligned pixel spans (left, top, right, bottom) in the
 * coordinates the shape was built in (physical pixels when fine). Kept free of Minecraft classes so the geometry is
 * unit tested; [XclipsenShapes] submits all spans of a shape as one GUI element.
 *
 * A span directly below an earlier span with the same left and right edge (the other half of a ring row sits in
 * between at most) grows that span instead of adding one, so a disc needs far fewer quads than it has rows. Spans are
 * normalised like `fill` does, so reversed edges still cover the same pixels; empty spans are dropped.
 */
internal class XclipsenShapeSpans {
	private var data = IntArray(INITIAL_SPANS * 4)

	/** Number of spans; span `i` is `data[4i until 4i + 4]` as left, top, right, bottom. */
	var count: Int = 0
		private set

	/** Rows rasterised since [reset], i.e. the `fill` calls the shape cost before spans were merged. */
	var rows: Int = 0
		private set

	var minLeft: Int = 0
		private set
	var minTop: Int = 0
		private set
	var maxRight: Int = 0
		private set
	var maxBottom: Int = 0
		private set

	fun reset(): XclipsenShapeSpans {
		count = 0
		rows = 0
		minLeft = Int.MAX_VALUE
		minTop = Int.MAX_VALUE
		maxRight = Int.MIN_VALUE
		maxBottom = Int.MIN_VALUE
		return this
	}

	fun left(index: Int): Int = data[index * 4]

	fun top(index: Int): Int = data[index * 4 + 1]

	fun right(index: Int): Int = data[index * 4 + 2]

	fun bottom(index: Int): Int = data[index * 4 + 3]

	/** A copy of the spans, 4 ints each, for a render state that outlives this builder. */
	fun copyData(): IntArray = data.copyOf(count * 4)

	/** The backing array (4 ints per span, [count] spans) for a builder that is kept and never changed again. */
	fun data(): IntArray = data

	/** Adds the rectangle between two corners, in either order. */
	fun add(x0: Int, y0: Int, x1: Int, y1: Int) {
		rows++
		val left = minOf(x0, x1)
		val right = maxOf(x0, x1)
		val top = minOf(y0, y1)
		val bottom = maxOf(y0, y1)
		if (left == right || top == bottom) return
		minLeft = minOf(minLeft, left)
		minTop = minOf(minTop, top)
		maxRight = maxOf(maxRight, right)
		maxBottom = maxOf(maxBottom, bottom)
		for (index in count - 1 downTo maxOf(0, count - MERGE_LOOKBACK)) {
			val offset = index * 4
			if (data[offset] == left && data[offset + 2] == right && data[offset + 3] == top) {
				data[offset + 3] = bottom
				return
			}
		}
		if (data.size < (count + 1) * 4) data = data.copyOf(data.size * 2)
		val offset = count * 4
		data[offset] = left
		data[offset + 1] = top
		data[offset + 2] = right
		data[offset + 3] = bottom
		count++
	}

	/** A ring between the radii [outer] and [inner] around ([cx], [cy]); [inner] 0 fills a disc. One span set per row. */
	fun ring(cx: Float, cy: Float, outer: Float, inner: Float) {
		val firstRow = floor(cy - outer).toInt()
		val lastRow = ceil(cy + outer).toInt()
		for (row in firstRow until lastRow) {
			val dy = abs(row + 0.5f - cy)
			if (dy >= outer) continue
			val outerHalf = sqrt(outer * outer - dy * dy)
			val left = Math.round(cx - outerHalf)
			val right = Math.round(cx + outerHalf)
			if (dy >= inner) {
				add(left, row, right, row + 1)
			} else {
				val innerHalf = sqrt(inner * inner - dy * dy)
				add(left, row, Math.round(cx - innerHalf), row + 1)
				add(Math.round(cx + innerHalf), row, right, row + 1)
			}
		}
	}

	/** A stroke from ([ax], [ay]) along the unit direction ([dx], [dy]) for [span] pixels, [half] pixels to each side. */
	fun line(ax: Float, ay: Float, dx: Float, dy: Float, half: Float, span: Float) {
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
			add(Math.round(ax + from), row, Math.round(ax + to), row + 1)
		}
	}

	/** A rectangle from ([l], [t]) to ([r], [b]) whose corners are rounded with [corner] pixels. */
	fun roundedRect(l: Float, t: Float, r: Float, b: Float, corner: Float) {
		val cornerRows = ceil(corner).toInt()
		for (index in 0 until cornerRows) {
			val dy = corner - (index + 0.5f)
			val inset = corner - sqrt((corner * corner - dy * dy).coerceAtLeast(0f))
			val rowTop = Math.round(t) + index
			val rowBottom = Math.round(b) - index - 1
			add(Math.round(l + inset), rowTop, Math.round(r - inset), rowTop + 1)
			add(Math.round(l + inset), rowBottom, Math.round(r - inset), rowBottom + 1)
		}
		add(Math.round(l), Math.round(t) + cornerRows, Math.round(r), Math.round(b) - cornerRows)
	}

	/**
	 * The border of [roundedRect] with the same corners: [thickness] pixels inside its edge, with an inner corner of
	 * [corner] minus [thickness]. Rows above and below the hole are full spans; rows beside it get two side spans.
	 */
	fun roundedFrame(l: Float, t: Float, r: Float, b: Float, corner: Float, thickness: Float) {
		val top = Math.round(t)
		val bottom = Math.round(b)
		val innerCorner = (corner - thickness).coerceAtLeast(0f)
		val innerTop = Math.round(t + thickness)
		val innerBottom = Math.round(b - thickness)
		for (row in top until bottom) {
			val outerInset = cornerInset(row - top, bottom - 1 - row, corner)
			val left = Math.round(l + outerInset)
			val right = Math.round(r - outerInset)
			if (row < innerTop || row >= innerBottom) {
				add(left, row, right, row + 1)
				continue
			}
			val innerInset = cornerInset(row - innerTop, innerBottom - 1 - row, innerCorner)
			add(left, row, Math.round(l + thickness + innerInset), row + 1)
			add(Math.round(r - thickness - innerInset), row, right, row + 1)
		}
	}

	/** How far a row [fromTop] rows below the top and [fromBottom] above the bottom is inset by a [corner]. */
	private fun cornerInset(fromTop: Int, fromBottom: Int, corner: Float): Float {
		val index = minOf(fromTop, fromBottom)
		if (index >= ceil(corner).toInt()) return 0f
		val dy = corner - (index + 0.5f)
		return corner - sqrt((corner * corner - dy * dy).coerceAtLeast(0f))
	}

	private companion object {
		const val INITIAL_SPANS = 64

		// A ring row adds two spans, so the matching span of the row above is at most two back.
		const val MERGE_LOOKBACK = 2
		const val EPSILON = 1e-6f
	}
}
