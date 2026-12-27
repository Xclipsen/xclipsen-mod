package de.xclipsen.ircbridge.debug

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.BlockWorld
import de.xclipsen.ircbridge.automation.travel.WalkClimb
import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LadderBlock
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Where the course of `/xclipsen dev path course` finds its places, and where it leaves a stage out ([CoursePlaces]). */
class CoursePlacesTest {
	/** la's body: Speed 400, Autostep, Feather Falling X. */
	private val body = WalkPhysics(stepHeight = 1.2, speed = 0.4, featherFalling = 10)

	private fun find(cells: WarpCells, start: Long, stage: CourseStage, body: WalkPhysics = this.body): CoursePlace? {
		val survey = WalkSearch(cells, start, maxNodes = CoursePlaces.LOOK_NODES, maxBlocks = CoursePlaces.LOOK_BLOCKS, physics = body.withDrops(WalkPhysics.SHORT_DROP), climbs = WalkClimb(cells, body))
		survey.runAll()
		return CoursePlaces(survey, body, 61.0, 12.0, Random(1)).find(stage)
	}

	private fun x(cell: Long) = BlockPos.getX(cell)
	private fun y(cell: Long) = BlockPos.getY(cell)
	private fun z(cell: Long) = BlockPos.getZ(cell)

	// ── Run ─────────────────────────────────────────────────────────────

	/** A lane three wide between walls, [length] blocks long. */
	private fun lane(length: Int): WalkGrid = WalkGrid().box(-2, 99, -3, length + 1, 99, 3).box(-2, 100, -3, length + 1, 101, -2).box(-2, 100, 2, length + 1, 101, 3)
		.box(-2, 100, -1, -1, 101, 1).box(length, 100, -1, length + 1, 101, 1)

	@Test
	fun `the run takes the whole lane, and no more than forty blocks of a long one`() {
		val short = assertNotNull(find(lane(30), cell(5, 100, 0), CourseStage.RUN))
		assertEquals(29, abs(x(short.start) - x(short.end)))
		assertEquals(z(short.start), z(short.end))
		val long = assertNotNull(find(lane(70), cell(35, 100, 0), CourseStage.RUN))
		assertEquals(40, abs(x(long.start) - x(long.end)))
		assertNull(find(lane(24), cell(5, 100, 0), CourseStage.RUN), "24 blocks are too short")
	}

	@Test
	fun `no run over ice, over a step, along lava or along a drop without a bottom`() {
		val start = cell(5, 100, 0)
		assertNull(find(lane(30).box(14, 99, -1, 14, 99, 1, WalkGrid.ICE), start, CourseStage.RUN))
		assertNull(find(lane(30).box(14, 100, -1, 14, 100, 1), start, CourseStage.RUN))
		// Behind the wall lava harms nobody, in it it does.
		assertNotNull(find(lane(30).box(14, 100, 3, 14, 100, 3, WalkGrid.LAVA), start, CourseStage.RUN))
		assertNull(find(lane(30).box(14, 100, 2, 14, 101, 2, WalkGrid.LAVA).box(14, 100, -2, 14, 101, -2, WalkGrid.LAVA), start, CourseStage.RUN))
		assertNull(find(lane(30).carve(14, 99, 2, 15, 101, 3).carve(14, 99, -3, 15, 101, -2), start, CourseStage.RUN))
	}

	// ── Steps ───────────────────────────────────────────────────────────

	/** A block of stone [height] up from x 9 + [height] on, with a flight of steps onto it from x 10 at z -1..1. */
	private fun flight(height: Int): WalkGrid {
		val grid = WalkGrid.floor(-10, 60, -20, 20).box(9 + height, 100, -20, 60, 99 + height, 20)
		for (step in 1 until height) grid.box(9 + step, 100, -1, 9 + step, 99 + step, 1)
		return grid
	}

	@Test
	fun `the steps are one flight from its foot to its top`() {
		for (start in listOf(cell(0, 100, 0), cell(25, 107, 0))) {
			val place = assertNotNull(find(flight(7), start, CourseStage.STEPS))
			assertEquals(100 to 107, y(place.start) to y(place.end))
			assertEquals(7, abs(x(place.start) - x(place.end)))
		}
		assertNull(find(flight(3), cell(0, 100, 0), CourseStage.STEPS), "three blocks up are no flight")
	}

	// ── Drops ───────────────────────────────────────────────────────────

	@Test
	fun `a drop goes off an edge of the wanted height onto ground the feet get back up from`() {
		val place = assertNotNull(find(flight(10), cell(0, 100, 10), CourseStage.DROP))
		assertEquals(100, y(place.end))
		assertTrue(y(place.start) in 108..110, "over ten blocks, or eight or nine off the side of the steps")
		assertTrue(abs(x(place.start) - x(place.end)) + abs(z(place.start) - z(place.end)) in 2..5, "a few blocks to run up to the edge")
		assertNull(find(flight(10), cell(0, 100, 10), CourseStage.DEEP_DROP))
		assertNotNull(find(flight(20), cell(0, 100, 10), CourseStage.DEEP_DROP))
		assertNull(find(flight(6), cell(0, 100, 10), CourseStage.DROP), "six blocks tell little")
	}

	@Test
	fun `no drop deeper than the body takes, and none into or beside lava`() {
		val start = cell(0, 100, 10)
		assertNull(find(flight(10), start, CourseStage.DROP, WalkPhysics(stepHeight = 1.2, speed = 0.4)), "five blocks are the most without the boots")
		assertNull(find(flight(10).box(17, 99, -20, 18, 99, 20, WalkGrid.LAVA), start, CourseStage.DROP))
		assertNull(find(flight(10).box(16, 99, -20, 16, 99, 20, WalkGrid.LAVA), start, CourseStage.DROP))
		// Holes without a bottom four blocks from where the feet land beside the steps.
		val between = cell(0, 100, 0)
		assertNotNull(find(flight(8), between, CourseStage.DROP))
		assertNull(find(flight(8).carve(-10, 60, 6, 60, 99, 6).carve(-10, 60, -6, 60, 99, -6), between, CourseStage.DROP))
	}

	// ── Ladders ─────────────────────────────────────────────────────────

	/** A wall [height] up from x 1 on with a platform on top, and a ladder on its west face at z 0. */
	private fun wall(height: Int): BlockWorld {
		BlockWorld.boot()
		val stone = Blocks.STONE.defaultBlockState()
		return BlockWorld().box(-12, 63, -8, 12, 63, 8, stone).box(1, 64, -8, 12, 63 + height, 8, stone)
			.box(0, 64, 0, 0, 63 + height, 0, Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.WEST))
	}

	@Test
	fun `a ladder counts when the first warp up it ends on a rung`() {
		val place = assertNotNull(find(wall(20).cells, cell(-6, 64, 0), CourseStage.LADDER))
		assertEquals(64 to 84, y(place.start) to y(place.end))
		assertEquals(0, z(place.start))
		assertNull(find(wall(8).cells, cell(-6, 64, 0), CourseStage.LADDER), "one warp gets to the top of it")
		assertNull(find(wall(20).cells, cell(-6, 64, 0), CourseStage.LADDER, WalkPhysics(stepHeight = 1.2, speed = 0.4)), "a rung that does not hold is a fall of twenty blocks")
		val stone = Blocks.STONE.defaultBlockState()
		val wide = wall(14).box(-12, 63, 9, 0, 63, 16, stone).box(1, 63, 9, 12, 77, 16, stone)
		assertNotNull(find(wide.cells, cell(-6, 64, 0), CourseStage.LADDER))
		for (step in 1..14) wide.box(-1, 64, step, 0, 63 + step, step, stone)
		assertNull(find(wide.cells, cell(-6, 64, 0), CourseStage.LADDER), "the walker runs up the steps beside it")
	}

	@Test
	fun `the etherwarp goes for a block that shows only behind its ladder`() {
		val place = assertNotNull(find(wall(8).cells, cell(-6, 64, 0), CourseStage.LADDER_SIGHT))
		assertEquals(cell(1, 71, 0), place.target)
		assertEquals(cell(1, 72, 0), place.end)
		assertTrue(x(place.start) < 0)
	}

	// ── Warps ───────────────────────────────────────────────────────────

	@Test
	fun `the trip of the warps leads far enough`() {
		val start = cell(0, 100, 0)
		val place = assertNotNull(find(WalkGrid.floor(-10, 100, -10, 10), start, CourseStage.WARPS))
		assertEquals(start, place.start)
		assertTrue(hypot(x(place.end).toDouble(), z(place.end).toDouble()) >= 40.0)
		assertNull(find(WalkGrid.floor(), start, CourseStage.WARPS))
		assertEquals(EtherwarpRays.NONE, place.target)
	}
}
