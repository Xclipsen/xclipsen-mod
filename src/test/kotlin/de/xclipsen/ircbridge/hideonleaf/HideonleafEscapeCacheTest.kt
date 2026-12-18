package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.TravelStepKind
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The escape cache file: entries of versions 1 to 3 (learned for the right-click fight 5.5–6.5 blocks out, then for
 * Click Distance 2 without the walk) are all dropped on load, version 4 loads as it is; a failed rally forgets its entry.
 */
class HideonleafEscapeCacheTest {
	private fun escape(landingY: Double, landingZ: Double = SPOT_Z + 5.5): HideonleafEscapeCache.EscapeDto =
		HideonleafEscapeCache.EscapeDto().apply {
			kind = TravelStepKind.AOTV.name
			band = HideonleafEscape.ANY.name
			yaw = 12.0f
			pitch = 40.0f
			landing = doubleArrayOf(SPOT_X + 0.5, landingY, landingZ)
			successes = 5
			source = "learned"
			updated = 1L
		}

	private fun file(version: Int, spot: IntArray, vararg escapes: HideonleafEscapeCache.EscapeDto) = HideonleafEscapeCache.FileDto().apply {
		this.version = version
		spots = listOf(
			HideonleafEscapeCache.SpotDto().apply {
				cell = spot
				this.escapes = escapes.toList()
			},
		)
	}

	@Test
	fun `versions 1 to 3 drop every entry`() {
		for (version in 1..3) {
			val decoded = assertNotNull(
				HideonleafEscapeCache.decode(file(version, intArrayOf(SPOT_X, SPOT_Y, SPOT_Z), escape(SPOT_Y.toDouble()), escape(SPOT_Y - 1.0, SPOT_Z + 4.5))),
			)
			assertEquals(2, decoded.dropped)
			assertTrue(decoded.spots.isEmpty())
		}
	}

	@Test
	fun `version 4 keeps its entries and unknown versions are ignored`() {
		val decoded = assertNotNull(
			HideonleafEscapeCache.decode(file(4, intArrayOf(SPOT_X, SPOT_Y, SPOT_Z), escape(SPOT_Y.toDouble(), SPOT_Z + 2.5), escape(SPOT_Y - 1.0, SPOT_Z + 3.5))),
		)
		assertEquals(0, decoded.dropped)
		assertEquals(2, decoded.spots.single().escapes.size)
		assertNull(HideonleafEscapeCache.decode(file(5, intArrayOf(SPOT_X, SPOT_Y, SPOT_Z), escape(SPOT_Y - 1.0))))
	}

	@Test
	fun `a failed rally forgets a well-proven entry at once`() {
		// Its own spot: the cache is one shared object for the whole test JVM.
		val spot = BlockPos.asLong(FORGET_X, SPOT_Y, FORGET_Z)
		val dto = escape(SPOT_Y - 1.0).apply { landing = doubleArrayOf(FORGET_X + 1.5, SPOT_Y - 1.0, FORGET_Z + 5.5) }
		HideonleafEscapeCache.onLoaded(HideonleafEscapeCache.decode(file(4, intArrayOf(FORGET_X, SPOT_Y, FORGET_Z), dto)))
		val aim = HideonleafEscapeAim(
			TravelStepKind.AOTV, 12.0f, 40.0f, FORGET_X + 1.5, SPOT_Y - 1.0, FORGET_Z + 5.5, EtherwarpRays.NONE, HideonleafEscape.ANY,
		)
		assertTrue(HideonleafEscapeCache.describeSpot(spot).startsWith("1 entries"), HideonleafEscapeCache.describeSpot(spot))
		assertNotNull(HideonleafEscapeCache.forget(spot, aim))
		assertEquals("no entries", HideonleafEscapeCache.describeSpot(spot))
		assertNull(HideonleafEscapeCache.forget(spot, aim))
	}

	private companion object {
		const val SPOT_X = -591
		const val SPOT_Y = 113
		const val SPOT_Z = 38
		const val FORGET_X = -4000
		const val FORGET_Z = 4000
	}
}
