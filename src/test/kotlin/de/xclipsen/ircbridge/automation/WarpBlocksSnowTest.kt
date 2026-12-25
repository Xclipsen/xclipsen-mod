package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.automation.travel.EtherwarpHops
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Snow layers: Hypixel's etherwarp ray stops on every one of them, a single layer without collision too, and lands the
 * player on top. The two places are from live runs in the Glacite Tunnels that ended in the teleport failsafe.
 */
class WarpBlocksSnowTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	/** One layer: no collision, so the caller passes `emptyCollision = false` for it ([WarpBlocks]). */
	private val snow = WarpBlockInfo(
		WarpBlocks.PASSABLE or WarpBlocks.etherFlags(
			thinTarget = false, etherPassable = false, rayHitNoCollision = false, alwaysBlocksClearance = false, emptyCollision = false,
		),
		TransmissionFlags.PASSABLE, DoubleArray(0), "snow",
	)
	private val solid = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "snow_block",
	)

	private fun pos(x: Int, y: Int, z: Int): Long = BlockPos.asLong(x, y, z)

	/** A snow block floor at y 120 with single snow layers at (11, 121, 248) and (11, 121, 249), none at (11, 121, 250). */
	private val floor = WarpCells { x, y, z ->
		when {
			y <= 120 -> solid
			y == 121 && x == 11 && (z == 248 || z == 249) -> snow
			else -> air
		}
	}

	private fun hit(cells: WarpCells, eye: DoubleArray, to: DoubleArray): Long {
		val aim = EtherwarpRays.rotationTo(eye[0], eye[1], eye[2], to[0], to[1], to[2])
		val look = EtherwarpRays.look(aim[0], aim[1])
		return EtherwarpRays.etherwarpTarget(cells, eye[0], eye[1], eye[2], look[0], look[1], look[2], RANGE)
	}

	@Test
	fun `a flat ray over single snow layers stops on the first one`() {
		// The live case: aimed at the floor block 11,120,250, the warp went to 11.50,122.05,248.50.
		val eye = doubleArrayOf(11.5, 124.3, 236.5)
		val target = hit(floor, eye, doubleArrayOf(11.5, 121.0, 250.3))
		assertEquals(pos(11, 121, 248), target)
		assertEquals(pos(11, 122, 248), EtherwarpRays.etherwarpLanding(floor, target))
		// So no aim reaches that floor block from there, and the hop search leaves it out instead of missing it.
		val aim = EtherwarpRays.aimAt(floor, eye[0], eye[1], eye[2], pos(11, 120, 250), RANGE)
		if (aim != null) assertTrue(EtherwarpRays.etherwarpLanding(floor, pos(11, 120, 250)) == pos(11, 121, 250))
	}

	@Test
	fun `a walk cell with thin snow is warped onto through its snow`() {
		// The live case: 39,119,388 is a snow layer over 39,118,388; the warp onto the block below went to 39.50,120.05,388.50.
		assertEquals(pos(11, 121, 248), EtherwarpHops.floorTarget(floor, pos(11, 121, 248)))
		assertEquals(pos(11, 120, 250), EtherwarpHops.floorTarget(floor, pos(11, 121, 250)))
		val eye = doubleArrayOf(11.5, 126.3, 238.5)
		val aim = assertNotNull(EtherwarpRays.aimAt(floor, eye[0], eye[1], eye[2], pos(11, 121, 248), RANGE))
		val look = EtherwarpRays.look(aim[0], aim[1])
		assertEquals(pos(11, 121, 248), EtherwarpRays.etherwarpTarget(floor, eye[0], eye[1], eye[2], look[0], look[1], look[2], RANGE))
	}

	@Test
	fun `a low ceiling over thin snow leaves no room for the landing on top`() {
		val low = WarpCells { x, y, z -> if (y == 123) solid else floor.info(x, y, z) }
		assertEquals(EtherwarpRays.NONE, EtherwarpHops.floorTarget(low, pos(11, 121, 248)))
		assertEquals(pos(11, 120, 250), EtherwarpHops.floorTarget(low, pos(11, 121, 250)))
	}

	@Test
	fun `a floor block under thin snow is warped onto through the snow`() {
		assertEquals(pos(11, 121, 248), EtherwarpRays.coverOf(floor, pos(11, 120, 248)))
		assertEquals(pos(11, 120, 250), EtherwarpRays.coverOf(floor, pos(11, 120, 250)))
		// Already the snow itself.
		assertEquals(pos(11, 121, 248), EtherwarpRays.coverOf(floor, pos(11, 121, 248)))
	}

	@Test
	fun `a landing on another block along the ray is the click's own`() {
		val eye = doubleArrayOf(11.5, 124.3, 236.5)
		val aim = EtherwarpRays.rotationTo(eye[0], eye[1], eye[2], 11.5, 121.0, 250.3)
		val look = EtherwarpRays.look(aim[0], aim[1])
		fun off(x: Double, y: Double, z: Double) = EtherwarpRays.landingOffRay(eye[0], eye[1], eye[2], look[0], look[1], look[2], RANGE, x, y, z)
		assertTrue(off(11.5, 122.05, 248.5) < 1.0, "the snow before the target")
		assertTrue(off(11.5, 121.05, 250.5) < 1.0, "the target itself")
		assertTrue(off(14.5, 122.05, 248.5) > 1.0, "three blocks to the side")
		assertTrue(off(11.5, 122.05, 226.5) > 1.0, "behind the eye")
	}

	private companion object {
		const val RANGE = 57.0
	}
}
