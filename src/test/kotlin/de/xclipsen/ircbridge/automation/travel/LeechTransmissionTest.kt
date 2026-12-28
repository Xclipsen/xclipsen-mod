package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.SLAB
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Eight teleports of an Aspect of the Leech of tier 2, recorded in the Rift: it lands by the rule of the AOTV's transmission
 * ([Transmission]) with a range of four blocks. Feet and look are the last ones before the click, the blocks those around it.
 */
class LeechTransmissionTest {
	private class Click(val x: Double, val y: Double, val z: Double, val yaw: Float, val pitch: Float, val toX: Double, val toY: Double, val toZ: Double, val world: WalkGrid)

	private fun world() = WalkGrid(bottom = 40)

	private val clicks = listOf(
		// Along the ground.
		Click(-44.863, 71.0, 106.407, 20.84f, 0.10f, -46.5, 71.0, 110.5, world().box(-50, 70, 100, -40, 70, 115)),
		// Down a flight of slabs in a jump: it ends in the air, a block over them.
		Click(
			-54.396, 71.797, 123.632, 36.57f, 19.23f, -56.5, 71.0, 126.5,
			world().box(-58, 69, 122, -54, 69, 122).box(-57, 69, 123, -54, 69, 123).box(-56, 69, 124, -54, 69, 124).box(-55, 69, 125, -54, 69, 125).set(-54, 69, 126)
				.set(-58, 69, 123, SLAB).box(-58, 69, 124, -57, 69, 124, SLAB).box(-57, 69, 125, -56, 69, 125, SLAB).box(-56, 69, 126, -55, 69, 126, SLAB)
				.box(-55, 69, 127, -54, 69, 127, SLAB).box(-55, 70, 122, -54, 70, 122, SLAB).set(-54, 70, 123, SLAB).box(-56, 73, 123, -56, 74, 123).set(-55, 74, 125),
		),
		Click(-48.647, 71.0, 114.832, 202.10f, 3.08f, -47.5, 71.0, 111.5, world().box(-55, 70, 105, -40, 70, 120)),
		// Steeply up, into the air.
		Click(-47.5, 71.0, 111.5, 203.95f, -46.98f, -46.5, 74.0, 109.5, world().box(-55, 70, 105, -40, 70, 120)),
		// Past a tree.
		Click(
			-57.384, 71.252, 140.542, 440.62f, 20.77f, -61.5, 70.0, 141.5,
			world().box(-60, 71, 139, -60, 74, 139).set(-60, 68, 139).box(-60, 73, 140, -60, 74, 140).set(-59, 74, 139),
		),
		Click(-69.594, 65.121, 161.093, 158.19f, -3.19f, -71.5, 65.0, 157.5, world().box(-76, 64, 152, -65, 64, 166)),
		// From 69 up to 72, two blocks over the ledge: it does not come down onto that.
		Click(
			-82.746, 69.249, 171.333, 424.89f, -34.30f, -85.5, 72.0, 172.5,
			world().box(-90, 67, 168, -80, 67, 176).box(-87, 70, 173, -86, 70, 173).set(-87, 69, 171).box(-87, 69, 172, -85, 69, 172).box(-87, 69, 173, -82, 69, 173)
				.set(-87, 68, 170).box(-87, 68, 171, -85, 68, 171).box(-87, 68, 172, -83, 68, 172).box(-87, 68, 173, -82, 68, 173),
		),
		// Down a slope.
		Click(
			-93.589, 74.166, 173.337, 460.15f, 13.61f, -97.5, 73.0, 172.5,
			world().box(-99, 73, 173, -97, 73, 173).box(-99, 73, 174, -92, 73, 174).set(-99, 72, 171).box(-99, 72, 172, -96, 72, 172).box(-99, 72, 173, -92, 72, 174)
				.box(-99, 71, 171, -94, 71, 171).box(-99, 71, 172, -92, 71, 174),
		),
	)

	@Test
	fun `the recorded teleports land where the transmission rule says`() {
		for ((index, click) in clicks.withIndex()) {
			val look = EtherwarpRays.look(click.yaw, click.pitch)
			for (closeFloor in listOf(true, false)) {
				val landing = Transmission.predict(click.world, click.x, click.y, click.z, EtherwarpRays.STAND_EYE_HEIGHT, look[0], look[1], look[2], RANGE, closeFloor)
				assertEquals(listOf(click.toX, click.toY, click.toZ), assertNotNull(landing, "teleport ${index + 1}").toList(), "teleport ${index + 1}")
			}
			assertEquals(
				cell(click.toX.toCell(), click.toY.toInt(), click.toZ.toCell()), Transmission.landingCell(click.world, click.x, click.y, click.z, click.yaw, click.pitch, RANGE),
				"teleport ${index + 1}",
			)
		}
	}

	private fun Double.toCell(): Int = kotlin.math.floor(this).toInt()

	private companion object {
		const val RANGE = 4.0
	}
}
