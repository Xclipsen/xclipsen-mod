package de.xclipsen.ircbridge

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [XclipsenShapeSpans] must cover exactly the pixels (and overlap counts) of the old painter, which issued one `fill`
 * per pixel row, while needing far fewer quads. The reference rasterisers below are the pre-batching BoardPainter code.
 */
class XclipsenShapeSpansTest {
	@Test
	fun `discs and rings cover the same pixels as one fill per row`() {
		for (scale in 1..4) {
			for ((cx, cy, radius) in listOf(Triple(37.5f, 21f, 9.6f), Triple(10.25f, 12.75f, 4.2f), Triple(100f, 80f, 13f), Triple(5f, 5f, 0.6f))) {
				for (thickness in listOf(radius, 1f, 2.5f)) {
					val outer = radius * scale
					val inner = (radius - thickness).coerceAtLeast(0f) * scale
					val spans = XclipsenShapeSpans().reset().also { it.ring(cx * scale, cy * scale, outer, inner) }
					val reference = oldRing(cx * scale, cy * scale, outer, inner)
					assertSameCoverage(reference, spans, "ring $cx,$cy r=$radius t=$thickness scale $scale")
					assertEquals(reference.size, spans.rows)
				}
			}
		}
	}

	@Test
	fun `lines cover the same pixels as one fill per row`() {
		val strokes = listOf(
			floatArrayOf(2f, 3f, 40f, 30f),
			floatArrayOf(40f, 3f, 2f, 30f),
			floatArrayOf(5f, 10f, 45f, 10f),
			floatArrayOf(12f, 2f, 12f, 40f),
			floatArrayOf(3.5f, 7.25f, 9f, 41f),
		)
		for (scale in 1..4) {
			for (stroke in strokes) {
				for (thickness in listOf(1f, 2f, 3.5f)) {
					val (x0, y0, x1, y1) = stroke.toList()
					val length = sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0))
					val dx = (x1 - x0) / length
					val dy = (y1 - y0) / length
					val half = thickness * scale / 2f
					val spans = XclipsenShapeSpans().reset().also { it.line(x0 * scale, y0 * scale, dx, dy, half, length * scale) }
					assertSameCoverage(oldLine(x0 * scale, y0 * scale, dx, dy, half, length * scale), spans, "line ${stroke.toList()} t=$thickness scale $scale")
				}
			}
		}
	}

	@Test
	fun `rounded rectangles keep even the overlapping rows of odd heights`() {
		// 0..5 with a corner of 2.5 rows: the old painter filled the middle row three times, and so must the spans.
		val cases = listOf(floatArrayOf(0f, 0f, 20f, 5f, 2.5f), floatArrayOf(3f, 4f, 50f, 30f, 6f), floatArrayOf(1.5f, 2.5f, 9.5f, 8f, 0f))
		for (case in cases) {
			val (l, t, r, b, corner) = case.toList()
			val spans = XclipsenShapeSpans().reset().also { it.roundedRect(l, t, r, b, corner) }
			assertSameCoverage(oldRoundedRect(l, t, r, b, corner), spans, "rounded ${case.toList()}")
		}
	}

	@Test
	fun `merged spans need far fewer quads than rows`() {
		// A Reversi disc at GUI scale 3: about 58 pixel rows become a fraction of the quads, all in one element.
		val disc = XclipsenShapeSpans().reset().also { it.ring(112.5f, 63f, 28.8f, 0f) }
		assertEquals(58, disc.rows)
		assertTrue(disc.count < disc.rows * 2 / 3, "a disc merges its straight flanks: ${disc.count} quads")
		assertEquals(Bounds(84, 34, 141, 92), Bounds(disc.minLeft, disc.minTop, disc.maxRight, disc.maxBottom))

		val ring = XclipsenShapeSpans().reset().also { it.ring(60f, 60f, 30f, 24f) }
		assertTrue(ring.count < ring.rows, "a ring merges both sides of its hole: ${ring.count} of ${ring.rows}")
	}

	@Test
	fun `reversed and empty rectangles behave like fill`() {
		val spans = XclipsenShapeSpans().reset()
		spans.add(10, 8, 2, 4)
		spans.add(5, 5, 5, 9)
		assertEquals(1, spans.count)
		assertEquals(listOf(2, 4, 10, 8), listOf(spans.left(0), spans.top(0), spans.right(0), spans.bottom(0)))
		assertEquals(2, spans.rows)
	}

	@Test
	fun `rounded frames cover their rectangle once and leave the hole empty`() {
		for ((l, t, r, b, corner) in listOf(floatArrayOf(0f, 0f, 40f, 24f, 6f), floatArrayOf(3f, 4f, 50f, 30f, 12f), floatArrayOf(2f, 2f, 30f, 12f, 0f))) {
			val filled = XclipsenShapeSpans().reset().also { it.roundedRect(l, t, r, b, corner) }
			// A frame as thick as the shape has no hole, so it must paint exactly the filled rectangle.
			val solid = XclipsenShapeSpans().reset().also { it.roundedFrame(l, t, r, b, corner, b - t) }
			assertSameCoverage(spanList(filled), solid, "solid frame $l $t $r $b $corner")

			val frame = XclipsenShapeSpans().reset().also { it.roundedFrame(l, t, r, b, corner, 2f) }
			val counts = coverage(spanList(frame))
			assertTrue(counts.values.all { it == 1 }, "a frame paints no pixel twice")
			val centre = ((l + r) / 2).toLong() shl 32 or ((t + b) / 2).toLong()
			assertTrue(centre !in counts, "the hole stays empty")
		}
	}

	private fun spanList(spans: XclipsenShapeSpans): List<IntArray> =
		(0 until spans.count).map { intArrayOf(spans.left(it), spans.top(it), spans.right(it), spans.bottom(it)) }

	private data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

	private fun assertSameCoverage(reference: List<IntArray>, spans: XclipsenShapeSpans, label: String) {
		val expected = coverage(reference)
		val actual = coverage((0 until spans.count).map { intArrayOf(spans.left(it), spans.top(it), spans.right(it), spans.bottom(it)) })
		assertEquals(expected, actual, label)
	}

	/** How often each pixel is painted, with `fill`'s corner normalisation. */
	private fun coverage(rects: List<IntArray>): Map<Long, Int> {
		val counts = HashMap<Long, Int>()
		for ((x0, y0, x1, y1) in rects) {
			for (y in minOf(y0, y1) until maxOf(y0, y1)) {
				for (x in minOf(x0, x1) until maxOf(x0, x1)) counts.merge(x.toLong() shl 32 or (y.toLong() and 0xFFFFFFFFL), 1, Int::plus)
			}
		}
		return counts
	}

	// ── The pre-batching BoardPainter rasterisers, one rectangle per former fill call ──

	private fun oldRing(cx: Float, cy: Float, outer: Float, inner: Float): List<IntArray> {
		val fills = ArrayList<IntArray>()
		val firstRow = floor(cy - outer).toInt()
		val lastRow = ceil(cy + outer).toInt()
		for (row in firstRow until lastRow) {
			val dy = abs(row + 0.5f - cy)
			if (dy >= outer) continue
			val outerHalf = sqrt(outer * outer - dy * dy)
			val left = Math.round(cx - outerHalf)
			val right = Math.round(cx + outerHalf)
			if (dy >= inner) {
				fills += intArrayOf(left, row, right, row + 1)
			} else {
				val innerHalf = sqrt(inner * inner - dy * dy)
				fills += intArrayOf(left, row, Math.round(cx - innerHalf), row + 1)
				fills += intArrayOf(Math.round(cx + innerHalf), row, right, row + 1)
			}
		}
		return fills
	}

	private fun oldLine(ax: Float, ay: Float, dx: Float, dy: Float, half: Float, span: Float): List<IntArray> {
		val fills = ArrayList<IntArray>()
		val nx = -dy
		val ny = dx
		val top = floor(minOf(ay + ny * half, ay - ny * half, ay + dy * span + ny * half, ay + dy * span - ny * half)).toInt()
		val bottom = ceil(maxOf(ay + ny * half, ay - ny * half, ay + dy * span + ny * half, ay + dy * span - ny * half)).toInt()
		for (row in top until bottom) {
			val y = row + 0.5f - ay
			var from = Float.NEGATIVE_INFINITY
			var to = Float.POSITIVE_INFINITY
			if (abs(nx) < 1e-6f) {
				if (y * ny < -half || y * ny > half) continue
			} else {
				val a = (-half - y * ny) / nx
				val b = (half - y * ny) / nx
				from = maxOf(from, minOf(a, b))
				to = minOf(to, maxOf(a, b))
			}
			if (abs(dx) < 1e-6f) {
				if (y * dy < 0f || y * dy > span) continue
			} else {
				val a = -y * dy / dx
				val b = (span - y * dy) / dx
				from = maxOf(from, minOf(a, b))
				to = minOf(to, maxOf(a, b))
			}
			if (to - from < 0.5f) continue
			fills += intArrayOf(Math.round(ax + from), row, Math.round(ax + to), row + 1)
		}
		return fills
	}

	private fun oldRoundedRect(l: Float, t: Float, r: Float, b: Float, radius: Float): List<IntArray> {
		val fills = ArrayList<IntArray>()
		val corner = radius.coerceIn(0f, minOf(r - l, b - t) / 2f)
		val cornerRows = ceil(corner).toInt()
		for (index in 0 until cornerRows) {
			val dy = corner - (index + 0.5f)
			val inset = corner - sqrt((corner * corner - dy * dy).coerceAtLeast(0f))
			val rowTop = Math.round(t) + index
			val rowBottom = Math.round(b) - index - 1
			fills += intArrayOf(Math.round(l + inset), rowTop, Math.round(r - inset), rowTop + 1)
			fills += intArrayOf(Math.round(l + inset), rowBottom, Math.round(r - inset), rowBottom + 1)
		}
		fills += intArrayOf(Math.round(l), Math.round(t) + cornerRows, Math.round(r), Math.round(b) - cornerRows)
		return fills
	}
}
