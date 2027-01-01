package de.xclipsen.ircbridge

import com.google.gson.Gson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A HUD element keeps its place when the window gets smaller and larger again, and stays at the edge it was put at. */
class HudElementPlacementTest {
	private class Element(val x: Float, val y: Float, val width: Float, val height: Float, scale: Float = 1f) {
		val placement = HudElementPlacement(x, y, scale)

		fun shownOn(screen: Pair<Int, Int>): Pair<Float, Float> {
			val shown = HudPosition()
			placement.showOn(screen.first, screen.second, shown)
			shown.keepOn(screen.first, screen.second, width, height)
			return shown.x to shown.y
		}

		fun setOn(screen: Pair<Int, Int>) = apply { placement.anchorTo(screen.first, screen.second, width, height) }
	}

	@Test
	fun `a smaller window for a while moves nothing for good`() {
		for (element in elements()) {
			element.setOn(FULL)
			for (screen in listOf(HALF, TILE, 320 to 240, 1 to 1, HALF)) element.shownOn(screen)
			assertEquals(element.x to element.y, element.shownOn(FULL))
			assertEquals(element.x to element.y, element.placement.x to element.placement.y)
		}
	}

	@Test
	fun `every element is on the screen in every window`() {
		for (element in elements()) {
			element.setOn(FULL)
			for ((width, height) in listOf(FULL, TILE, HALF, 480 to 270, 1920 to 1080)) {
				val (x, y) = element.shownOn(width to height)
				val scale = element.placement.scale
				assertTrue(x >= 0f && x + element.width * scale <= width + 0.01f, "x $x on $width")
				assertTrue(y >= 0f && y + element.height * scale <= height + 0.01f, "y $y on $height")
			}
		}
	}

	@Test
	fun `an element stays at the edge or the middle it was put at`() {
		// Bottom right: 40 pixels from the right, 37 from the bottom.
		assertEquals(471f - 40f - 176f to 515f - 37f - 80f, Element(744f, 423f, 176f, 80f).setOn(FULL).shownOn(HALF))
		// Top left: untouched.
		assertEquals(20f to 120f, Element(20f, 120f, 100f, 60f).setOn(FULL).shownOn(HALF))
		// The middle: an alert of 180 pixels is centred on both, to the pixel.
		assertEquals(145f, Element(390f, 151f, 180f, 9f).setOn(FULL).shownOn(HALF).first)
	}

	@Test
	fun `a place from before the anchors is kept and only shown on the screen`() {
		val element = Element(744f, 423f, 176f, 80f)
		assertFalse(element.placement.isAnchored())
		assertEquals(471f - 176f to 423f, element.shownOn(HALF))
		assertEquals(744f to 423f, element.shownOn(FULL))
		element.setOn(FULL)
		assertTrue(element.placement.isAnchored())
		assertEquals(744f to 423f, element.shownOn(FULL))
	}

	@Test
	fun `saving and copying keep the anchors, and an old config has none`() {
		val placement = Element(744f, 423f, 176f, 80f, scale = 1.2f).setOn(FULL).placement
		for (read in listOf(placement.copy(), GSON.fromJson(GSON.toJson(placement), HudElementPlacement::class.java))) {
			assertEquals(listOf<Any?>(744f, 423f, 1.2f, 960, 540, HudAnchor.END, HudAnchor.END), fields(read))
		}
		val old = GSON.fromJson("""{"x": 413.4, "y": 496.2, "scale": 1.2}""", HudElementPlacement::class.java)
		assertTrue(old.isValid())
		assertFalse(old.isAnchored())
		assertNull(GSON.fromJson("""{"x": 1, "y": 1, "anchorX": "MOON"}""", HudElementPlacement::class.java).anchorX)
	}

	@Test
	fun `a broken scale is shown as the nearest allowed one`() {
		assertEquals(1f, HudElementPlacement.safeScale(Float.NaN))
		assertEquals(0.5f, HudElementPlacement.safeScale(0f))
		assertEquals(4f, HudElementPlacement.safeScale(9f))
	}

	private fun elements() = listOf(
		Element(744f, 423f, 176f, 80f),
		Element(357f, 470f, 24f, 20f),
		Element(390f, 151.2f, 180f, 9f),
		Element(20f, 120f, 100f, 60f),
		Element(696.6f, 496.2f, 48f, 9f, scale = 1.2f),
		Element(0f, 0f, 400f, 250f),
	)

	private fun fields(placement: HudElementPlacement): List<Any?> = with(placement) { listOf(x, y, scale, screenWidth, screenHeight, anchorX, anchorY) }

	private companion object {
		val GSON = Gson()
		/** A full-screen window, one beside a bar and half a screen, all at GUI scale 2. */
		val FULL = 960 to 540
		val TILE = 948 to 515
		val HALF = 471 to 515
	}
}
