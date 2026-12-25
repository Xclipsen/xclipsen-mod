package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.TravelRays
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The walk off the open shell (live 18:37 and 18:38 at the pit [-596,112,-39]): the shulker sits one block down in a
 * 1×1 shaft whose only opening is a corridor at the feet, bending away, so no teleport gets out and only one stand of
 * the corridor sees the shulker. The walk leads there, step by step, and without such a stand there is none.
 */
class HideonleafEscapeShellWalkTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0))
	private val solid = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
	)

	/** Corridor cells (feet at y 101) from the shell's west side, like the live one: west, then two south, then west. */
	private val corridor = setOf(-1 to 0, -1 to -1, -1 to -2, -2 to -2, -3 to -2, -3 to -3)

	/**
	 * Solid up to y 100 (stands at y 101); the shulker's cell (0, 100, 0) is a pit with the shaft open above it; walls
	 * from y 101 to 104 everywhere but the shaft and the [open] corridor cells; air above.
	 */
	private fun world(open: Set<Pair<Int, Int>>) = WarpCells { x, y, z ->
		val shaft = x == 0 && z == 0
		when {
			shaft -> if (y >= 100) air else solid
			y <= 100 -> solid
			y <= 104 && (x to z) !in open -> solid
			else -> air
		}
	}

	private val blocked = LongOpenHashSet().apply {
		add(BlockPos.asLong(0, 100, 0))
		add(BlockPos.asLong(0, 101, 0))
	}

	@Test
	fun `the walk leads along the corridor to the first stand that sees the shulker`() {
		val cells = world(corridor)
		val path = assertNotNull(HideonleafEscape.shellWalk(cells, SHULKER_X, SHULKER_Y, SHULKER_Z, blocked))
		// Every step is one cell to a walkable neighbour, starting beside the shell.
		var px = 0
		var pz = 0
		for (cell in path) {
			val x = BlockPos.getX(cell)
			val z = BlockPos.getZ(cell)
			assertTrue(abs(x - px) <= 1 && abs(z - pz) <= 1, "jump to $x,$z from $px,$pz")
			assertTrue(HideonleafEscape.walkable(cells, x, BlockPos.getY(cell), z))
			px = x
			pz = z
		}
		val last = path.last()
		val distance = hypot(BlockPos.getX(last) + 0.5 - SHULKER_X, BlockPos.getZ(last) + 0.5 - SHULKER_Z)
		assertTrue(distance >= HideonleafEscape.MIN_LANDING_DISTANCE, "ends at d=$distance, still at the shell")
		val eyeY = TravelRays.feetY(cells, BlockPos.getX(last), BlockPos.getY(last), BlockPos.getZ(last)) + EtherwarpRays.STAND_EYE_HEIGHT
		assertTrue(TravelRays.lineOfSight(cells, BlockPos.getX(last) + 0.5, eyeY, BlockPos.getZ(last) + 0.5, SHULKER_X, SHULKER_Y, SHULKER_Z))
		// The corridor's bend: (-2, -2) sees the shulker past the shaft's corner; (-1, -1) is closer than 1.5.
		assertEquals(BlockPos.asLong(-2, 101, -2), last)
	}

	@Test
	fun `a correction into the shaft needs the first exit again and only grounded feet below it jump`() {
		val shell = BlockPos.asLong(0, 100, 0)
		val top = BlockPos.offset(shell, 0, 1, 0)
		val path = assertNotNull(HideonleafEscape.shellWalk(world(corridor), SHULKER_X, SHULKER_Y, SHULKER_Z, blocked))
		val first = path.first()
		assertEquals(HideonleafEscape.ShellExit.CLEAR, HideonleafEscape.shellExit(shell, first, first, true))
		assertEquals(HideonleafEscape.ShellExit.WALK, HideonleafEscape.shellExit(shell, top, first, true))
		assertEquals(HideonleafEscape.ShellExit.WALK, HideonleafEscape.shellExit(shell, shell, first, false))
		assertEquals(HideonleafEscape.ShellExit.JUMP, HideonleafEscape.shellExit(shell, shell, first, true))
		assertEquals(HideonleafEscape.ShellExit.WALK, HideonleafEscape.shellExit(shell, shell, BlockPos.offset(first, 0, -1, 0), true))
	}

	@Test
	fun `without a stand that sees the shulker there is no walk`() {
		// Only the cell right beside the shell (1.0 away) is open.
		assertNull(HideonleafEscape.shellWalk(world(setOf(-1 to 0)), SHULKER_X, SHULKER_Y, SHULKER_Z, blocked))
	}

	/** The search as the bot runs it on the open shell: from the server's position on the closed shell top. */
	private fun findFromTop(open: Set<Pair<Int, Int>>, aotvRange: Double = AOTV_RANGE) = HideonleafEscape.find(
		world(open), SHULKER_X, 101.0, SHULKER_Z, EtherwarpRays.STAND_EYE_HEIGHT, SHULKER_X, SHULKER_Y, SHULKER_Z,
		aotvRange, ETHER_RANGE, blocked, budget = HideonleafEscapeBudget(UNLIMITED_NANOS, UNLIMITED_NANOS, UNLIMITED_NANOS),
	)

	@Test
	fun `a transmission against the wall gets out of the shaft and the walk goes on to the stand`() {
		val aim = assertNotNull(findFromTop(corridor).aim, "no escape out of the shaft")
		assertEquals(HideonleafEscape.EXIT, aim.band)
		assertEquals(HideonleafStepKind.AOTV, aim.kind)
		// Into the corridor cell beside the shell, level with the shell top: out of the shell's column.
		assertEquals(-1, floor(aim.landingX).toInt())
		assertEquals(0, floor(aim.landingZ).toInt())
		assertEquals(101.0, aim.landingY, 1.0E-6)
		val distance = hypot(aim.landingX - SHULKER_X, aim.landingZ - SHULKER_Z)
		assertTrue(distance >= HideonleafEscape.EXIT_MIN_DISTANCE && distance < HideonleafEscape.MIN_LANDING_DISTANCE, "d=$distance")
		// From there on to the same stand the walk off the shell picks.
		val walk = assertNotNull(aim.walkPath)
		assertEquals(BlockPos.asLong(-2, 101, -2), walk.last())
		var px = -1
		var pz = 0
		for (cell in walk) {
			assertTrue(abs(BlockPos.getX(cell) - px) <= 1 && abs(BlockPos.getZ(cell) - pz) <= 1, "jump to $cell")
			px = BlockPos.getX(cell)
			pz = BlockPos.getZ(cell)
		}
		// The look stays a transmission along the corridor, not up the shaft.
		assertTrue(abs(aim.pitch) <= 20.0f, "pitch ${aim.pitch}")
	}

	@Test
	fun `without a stand to walk on to the exit does not count either`() {
		// Another range: find keeps its grid per spot for a few seconds, and the corridor test searched from here too.
		assertNull(findFromTop(setOf(-1 to 0), aotvRange = 10.0).aim)
	}

	@Test
	fun `the exit band needs a neighbouring column and a walk`() {
		val cells = world(corridor)
		val beside = doubleArrayOf(-0.5, 101.0, 0.5)
		assertTrue(HideonleafEscape.qualifies(cells, beside, SHULKER_X, SHULKER_Y, SHULKER_Z, HideonleafEscape.EXIT, blocked))
		// Every other band rejects the cell beside the shell (closer than 1.5).
		for (band in HideonleafEscape.BANDS.filter { it !== HideonleafEscape.EXIT }) {
			assertTrue(!HideonleafEscape.qualifies(cells, beside, SHULKER_X, SHULKER_Y, SHULKER_Z, band, blocked), band.name)
		}
		// The shell's own column never.
		assertTrue(!HideonleafEscape.qualifies(cells, doubleArrayOf(0.5, 101.0, 0.5), SHULKER_X, SHULKER_Y, SHULKER_Z, HideonleafEscape.EXIT, blocked))
	}

	private companion object {
		const val AOTV_RANGE = 12.0
		const val ETHER_RANGE = 61.0
		const val UNLIMITED_NANOS = 60_000_000_000L
		const val SHULKER_X = 0.5
		const val SHULKER_Y = 100.5
		const val SHULKER_Z = 0.5
	}
}
