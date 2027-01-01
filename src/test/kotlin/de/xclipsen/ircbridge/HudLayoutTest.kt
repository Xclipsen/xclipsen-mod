package de.xclipsen.ircbridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HudLayoutTest {
	private val box = HudBox(100f, 100f, 140f, 120f)

	private fun drag(x: Float, y: Float, others: List<HudBox> = emptyList(), snap: Boolean = true) = HudLayout.drag(box, x, y, others, 400, 300, snap)

	@Test
	fun `a dragged box jumps onto the edge of another and says where`() {
		val other = HudBox(200f, 50f, 260f, 70f)
		val near = drag(97f, 60f, listOf(other))
		assertEquals(100f, near.x)
		assertEquals(200f, near.lineX)
		assertEquals(60f, near.y)
		assertNull(near.lineY)
		// Its right edge, and its middle on the middle of the screen.
		assertEquals(120f, drag(118f, 30f, listOf(other)).x)
		assertEquals(40f, drag(0f, 38f, listOf(other)).y)
		assertNull(drag(97f, 60f, listOf(other), snap = false).lineX)
		assertEquals(97f, drag(97f, 60f, listOf(other), snap = false).x)
	}

	@Test
	fun `a dragged box stays on the screen`() {
		val far = drag(-500f, 900f)
		assertEquals(-100f, far.x)
		assertEquals(180f, far.y)
		val all = HudBox.around(listOf(box, HudBox(300f, 10f, 380f, 30f)))
		assertEquals(HudBox(100f, 10f, 380f, 120f), all)
		assertEquals(20f, HudLayout.drag(all, 90f, 0f, emptyList(), 400, 300, snap = false).x)
	}

	@Test
	fun `a corner scales the element and the opposite one stays`() {
		val corner = HudCorner.TOP_LEFT
		val scale = corner.scaleFor(box, 40f, 20f, 60f, 95f, 400, 300)
		assertEquals(2f, scale)
		assertEquals(60f to 80f, corner.originFor(box, 40f, 20f, scale))
		assertEquals(1.5f, HudCorner.BOTTOM_RIGHT.scaleFor(box, 40f, 20f, 150f, 130f, 400, 300))
		assertEquals(100f to 100f, HudCorner.BOTTOM_RIGHT.originFor(box, 40f, 20f, 1.5f))
		// At the edge of the screen it stops.
		assertEquals(2.5f, HudCorner.BOTTOM_RIGHT.scaleFor(box, 40f, 20f, 900f, 130f, 200, 300))
		// Past the opposite corner it stays at the smallest size.
		assertEquals(HudElementPlacement.MIN_SCALE, HudCorner.BOTTOM_RIGHT.scaleFor(box, 40f, 20f, 0f, 0f, 400, 300))
	}

	@Test
	fun `an element goes below whatever stands at its default place`() {
		val first = HudBox(90f, 90f, 200f, 110f)
		val second = HudBox(90f, 112f, 200f, 130f)
		assertEquals(0f, HudLayout.stackBelow(box, emptyList(), 300))
		assertEquals(14f, HudLayout.stackBelow(box, listOf(first), 300))
		assertEquals(34f, HudLayout.stackBelow(box, listOf(first, second), 300))
		// No room below: it stays rather than leave the screen.
		assertEquals(0f, HudLayout.stackBelow(box, listOf(first, second), 140))
	}
}
