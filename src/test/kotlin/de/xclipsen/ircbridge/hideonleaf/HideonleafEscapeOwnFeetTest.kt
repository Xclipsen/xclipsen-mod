package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Galatea 2026-12-08 (shells at -532 121 41, -693 119 85, -629 116 -39): the escape landed on a diagonal neighbour of the
 * shulker cell (1.41 away) as predicted, the bot took that for "landed at the shell" (it needs 1.5), and every retry
 * aimed at its own feet: "There are blocks in the way!", no teleport, hit at the shell. No band may land closer than
 * the landed check accepts (from 1.5, or from [HideonleafEscape.EXIT_MIN_DISTANCE] for an exit out of a walled-in
 * shell), and no escape may land in the feet's own column.
 */
class HideonleafEscapeOwnFeetTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0))
	private val solid = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
	)

	/** Flat ground at [FLOOR_Y] all around (leaves or stone: the same full-cube ground). */
	private val flat = WarpCells { _, y, _ -> if (y <= FLOOR_Y) solid else air }

	private val blocked = LongOpenHashSet().apply { add(BlockPos.asLong(OX, FLOOR_Y + 1, OZ)) }

	@Test
	fun `a diagonal neighbour of the shulker cell is no escape landing`() {
		val diagonal = doubleArrayOf(OX - 0.5, FLOOR_Y + 1.0, OZ - 0.5)
		for (band in HideonleafEscape.BANDS) {
			// The exit out of a walled-in shell counts as landed from EXIT_MIN_DISTANCE on, so 1.41 is a landing for it;
			// closer in the neighbouring cell it is none.
			if (band.shellExit) {
				assertTrue(HideonleafEscape.qualifies(flat, diagonal, SHULKER_X, SHULKER_Y, SHULKER_Z, band, blocked), band.name)
				val near = doubleArrayOf(OX - 0.05, FLOOR_Y + 1.0, OZ + 0.5)
				assertTrue(hypot(near[0] - SHULKER_X, near[2] - SHULKER_Z) < HideonleafEscape.EXIT_MIN_DISTANCE)
				assertFalse(HideonleafEscape.qualifies(flat, near, SHULKER_X, SHULKER_Y, SHULKER_Z, band, blocked), band.name)
				continue
			}
			assertFalse(HideonleafEscape.qualifies(flat, diagonal, SHULKER_X, SHULKER_Y, SHULKER_Z, band, blocked), band.name)
		}
	}

	@Test
	fun `standing beside the shell the escape never aims at the own feet`() {
		// The bot stands on the diagonal neighbour (where the first escape had put it), looking at the feet.
		val feetX = OX - 0.5
		val feetZ = OZ - 0.5
		val result = HideonleafEscape.find(
			flat, feetX, FLOOR_Y + 1.0, feetZ, EYE_HEIGHT, SHULKER_X, SHULKER_Y, SHULKER_Z, AOTV_RANGE, ETHER_RANGE, blocked,
			lookYaw = -123.8f, lookPitch = 68.0f,
			budget = HideonleafEscapeBudget(UNLIMITED_NANOS, UNLIMITED_NANOS, UNLIMITED_NANOS),
		)
		val aim = assertNotNull(result.aim, result.stats)
		val landing = doubleArrayOf(aim.landingX, aim.landingY, aim.landingZ)
		assertFalse(HideonleafEscape.landsAtFeet(landing, feetX, feetZ), "aim lands at the feet: ${landing.toList()} (${result.stats})")
		val distance = hypot(aim.landingX - SHULKER_X, aim.landingZ - SHULKER_Z)
		assertTrue(distance >= HideonleafEscape.MIN_LANDING_DISTANCE, "landing at d=$distance (${result.stats})")
	}

	private companion object {
		const val OX = 500
		const val OZ = 500
		const val FLOOR_Y = 80
		const val SHULKER_X = OX + 0.5
		const val SHULKER_Y = FLOOR_Y + 1.5
		const val SHULKER_Z = OZ + 0.5
		const val EYE_HEIGHT = 1.62
		const val AOTV_RANGE = 12.0
		const val ETHER_RANGE = 61.0
		const val UNLIMITED_NANOS = 60_000_000_000L
	}
}
