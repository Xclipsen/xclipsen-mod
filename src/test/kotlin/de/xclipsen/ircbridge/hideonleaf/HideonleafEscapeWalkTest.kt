package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Teleport off, then walk (la, 2026-12-08): a landing closer than Click Distance carries a short walk to a good stand
 * at Click Distance or more, short enough to end before the first bullet; a landing that is a good stand itself needs
 * none, and a 1×1 shaft is no good stand.
 */
class HideonleafEscapeWalkTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0))
	private val solid = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
	)

	/** Flat ground at [FLOOR_Y]; a pocket walled in on all four sides (two blocks high) at [POCKET_X], [OZ]. */
	private val world = WarpCells { x, y, z ->
		val wall = y in FLOOR_Y + 1..FLOOR_Y + 2 && abs(x - POCKET_X) + abs(z - OZ) == 1
		if (y <= FLOOR_Y || wall) solid else air
	}

	private val blocked = LongOpenHashSet().apply { add(BlockPos.asLong(OX, FLOOR_Y + 1, OZ)) }

	@Test
	fun `a landing closer than Click Distance walks out to it, within the time before the first bullet`() {
		// Two cells beside the shulker, on the side away from the pocket.
		val landing = doubleArrayOf(OX - 1.5, FLOOR_Y + 1.0, OZ + 0.5)
		val path = assertNotNull(HideonleafEscape.fightWalk(world, landing, SHULKER_X, SHULKER_Y, SHULKER_Z, 3, blocked))
		val last = path.last()
		val distance = hypot(BlockPos.getX(last) + 0.5 - SHULKER_X, BlockPos.getZ(last) + 0.5 - SHULKER_Z)
		assertTrue(distance >= HideonleafMacroOptions.clickDistance - 1.0E-6, "walk ends at d=$distance")
		var length = 0.0
		var px = OX - 2
		var pz = OZ
		for (cell in path) {
			length += hypot((BlockPos.getX(cell) - px).toDouble(), (BlockPos.getZ(cell) - pz).toDouble())
			px = BlockPos.getX(cell)
			pz = BlockPos.getZ(cell)
		}
		assertTrue(length <= 2.5, "walk of $length blocks would not end before the first bullet")
	}

	@Test
	fun `a good stand at Click Distance needs no walk`() {
		val landing = doubleArrayOf(OX - 2.5, FLOOR_Y + 1.0, OZ + 0.5)
		assertNull(HideonleafEscape.fightWalk(world, landing, SHULKER_X, SHULKER_Y, SHULKER_Z, 3, blocked))
	}

	@Test
	fun `a landing in a walled-in pocket at Click Distance is no good stand and cannot walk out`() {
		val pocket = doubleArrayOf(POCKET_X + 0.5, FLOOR_Y + 1.0, OZ + 0.5)
		// Not a good stand (else no walk would be looked for), and no walk leaves it: it only counts with its flaws.
		assertNull(HideonleafEscape.fightWalk(world, pocket, SHULKER_X, SHULKER_Y, SHULKER_Z, 3, blocked))
		val result = HideonleafEscape.find(
			world, SHULKER_X, FLOOR_Y + 2.0, SHULKER_Z, EYE_HEIGHT, SHULKER_X, SHULKER_Y, SHULKER_Z, AOTV_RANGE, ETHER_RANGE, blocked,
			budget = HideonleafEscapeBudget(UNLIMITED_NANOS, UNLIMITED_NANOS, UNLIMITED_NANOS),
		)
		val aim = assertNotNull(result.aim, result.stats)
		val end = aim.walkPath?.lastOrNull()
		val endX = if (end != null) BlockPos.getX(end) else kotlin.math.floor(aim.landingX).toInt()
		val endZ = if (end != null) BlockPos.getZ(end) else kotlin.math.floor(aim.landingZ).toInt()
		assertTrue(endX != POCKET_X || endZ != OZ, "the escape ends in the pocket (${result.stats})")
	}

	private companion object {
		const val OX = 700
		const val OZ = 700
		/** Exactly Click Distance (default 3) east of the shulker cell. */
		const val POCKET_X = OX + 3
		const val FLOOR_Y = 64
		const val SHULKER_X = OX + 0.5
		const val SHULKER_Y = FLOOR_Y + 1.5
		const val SHULKER_Z = OZ + 0.5
		const val EYE_HEIGHT = 1.62
		const val AOTV_RANGE = 12.0
		const val ETHER_RANGE = 61.0
		const val UNLIMITED_NANOS = 60_000_000_000L
	}
}
