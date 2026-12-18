package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.Transmission
import de.xclipsen.ircbridge.automation.travel.TravelRays
import de.xclipsen.ircbridge.automation.travel.TravelStepKind
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Galatea 2026-12-08 (shulker at -629 116 -39 on a small ledge): the escape look 146.3/56.0 was predicted onto the ledge
 * beside the shell (the close-floor rule stops the march there), but Hypixel teleported one step further, beside the
 * ledge into the air, twice, and the bot fell 7 blocks. The same corner rebuilt here: the shulker sits on a narrow ledge
 * in front of a wall, the ground beside the ledge lies [DROP] blocks lower.
 */
class HideonleafEscapeOvershootTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0))
	/** Stone or leaves: both are plain full-cube ground for the escape. */
	private val solid = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
	)

	/**
	 * A narrow ledge (top at [FLOOR_Y], two rows deep: the shulker's row and the edge row in front of it, [LEDGE_HALF]
	 * cells to each side) before a stone wall [WALL_HEIGHT] high; everywhere else the ground lies [DROP] lower.
	 */
	private val ledge = WarpCells { x, y, z ->
		when {
			z > OZ && abs(x - OX) <= RADIUS -> if (y <= FLOOR_Y + WALL_HEIGHT) solid else air
			z >= OZ - 1 && abs(x - OX) <= LEDGE_HALF -> if (y <= FLOOR_Y) solid else air
			else -> if (y <= FLOOR_Y - DROP) solid else air
		}
	}

	private val blocked = LongOpenHashSet().apply { add(BlockPos.asLong(OX, FLOOR_Y + 1, OZ)) }

	@Test
	fun `the logged look lands on the ledge by the model but beside it without the close-floor stop`() {
		val look = EtherwarpRays.look(LOGGED_YAW, LOGGED_PITCH)
		val modelled = assertNotNull(Transmission.predict(ledge, FEET_X, FEET_Y, FEET_Z, EYE_HEIGHT, look[0], look[1], look[2], AOTV_RANGE))
		assertContentEquals(doubleArrayOf(OX - 0.5, FLOOR_Y + 1.0, OZ - 0.5), modelled)
		val overshoot = assertNotNull(
			Transmission.predict(ledge, FEET_X, FEET_Y, FEET_Z, EYE_HEIGHT, look[0], look[1], look[2], AOTV_RANGE, closeFloor = false),
		)
		// Where Hypixel really put the player (-629.5 115 -40.5 in the log): in the air beside the ledge.
		assertContentEquals(doubleArrayOf(OX - 0.5, FLOOR_Y.toDouble(), OZ - 1.5), overshoot)
		assertFalse(
			HideonleafEscape.lookSafe(ledge, FEET_X, FEET_Y, FEET_Z, EYE_HEIGHT, SHULKER_Y, AOTV_RANGE, LOGGED_YAW, LOGGED_PITCH),
			"a look whose overshoot falls must not count as safe",
		)
	}

	@Test
	fun `the escape never picks a look that falls when it goes one step past the ledge`() {
		val result = HideonleafEscape.find(
			ledge, FEET_X, FEET_Y, FEET_Z, EYE_HEIGHT, OX + 0.5, SHULKER_Y, OZ + 0.5, AOTV_RANGE, ETHER_RANGE, blocked,
			lookYaw = LOGGED_YAW, lookPitch = LOGGED_PITCH,
			budget = HideonleafEscapeBudget(UNLIMITED_NANOS, UNLIMITED_NANOS, UNLIMITED_NANOS),
		)
		val aim = assertNotNull(result.aim, result.stats)
		if (aim.kind != TravelStepKind.AOTV) return
		val look = EtherwarpRays.look(aim.yaw, aim.pitch)
		val overshoot = assertNotNull(
			Transmission.predict(ledge, FEET_X, FEET_Y, FEET_Z, EYE_HEIGHT, look[0], look[1], look[2], AOTV_RANGE, closeFloor = false),
			"aim ${aim.yaw}/${aim.pitch} (${result.stats})",
		)
		val bx = floor(overshoot[0]).toInt()
		val bz = floor(overshoot[2]).toInt()
		val standY = TravelRays.settle(ledge, bx, floor(overshoot[1] + 1.0E-6).toInt(), bz, aim.band.maxFall, HideonleafNoGoZones)
		assertTrue(standY != null, "aim ${aim.yaw}/${aim.pitch} lands on the ledge but its overshoot ${overshoot.toList()} falls (${result.stats})")
	}

	private companion object {
		const val OX = 300
		const val OZ = 300
		const val FLOOR_Y = 70
		const val DROP = 8
		const val RADIUS = 8
		const val LEDGE_HALF = 3
		const val WALL_HEIGHT = 4
		/** Server feet on the closed shell top, as in the log (feet 117.00 on a shell at 116). */
		const val FEET_X = OX + 0.5
		const val FEET_Y = FLOOR_Y + 2.0
		const val FEET_Z = OZ + 0.5
		const val SHULKER_Y = FLOOR_Y + 1.5
		const val LOGGED_YAW = 146.3f
		const val LOGGED_PITCH = 56.0f
		const val EYE_HEIGHT = 1.62
		const val AOTV_RANGE = 12.0
		const val ETHER_RANGE = 61.0
		const val UNLIMITED_NANOS = 60_000_000_000L
	}
}
