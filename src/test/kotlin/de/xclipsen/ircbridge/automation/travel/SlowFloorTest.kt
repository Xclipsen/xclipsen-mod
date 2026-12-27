package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.floor
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A way over soul sand costs what the body takes for it, in the search, in what leads it, in the straight lines and for the warps. */
class SlowFloorTest {
	@BeforeTest
	fun boot() = BlockWorld.boot()

	/** A road of 60 blocks along z, its floor at y 99 with [on] on it. */
	private fun road(floor: BlockState, on: BlockState? = null): BlockWorld =
		BlockWorld().box(-1, 99, 0, 1, 99, 60, floor).apply { if (on != null) box(-1, 100, 0, 1, 100, 60, on) }

	/** Blocks a tick of a body that has run over [world] for a while. */
	private fun pace(world: BlockWorld, y: Int): Double {
		val body = BlockBody(world, 0.5, WalkCells.feetY(world.cells, 0, y, 1), 1.5, 0.2)
		repeat(30) { body.tick(1, 0, false, true, false) }
		val from = body.z
		repeat(20) { body.tick(1, 0, false, true, false) }
		return (body.z - from) / 20
	}

	@Test
	fun `a slow floor costs as much more as a run over it takes longer`() {
		val sand = Blocks.SOUL_SAND.defaultBlockState()
		val stone = Blocks.STONE.defaultBlockState()
		val slab = Blocks.STONE_SLAB.defaultBlockState()
		val carpet = Blocks.MOSS_CARPET.defaultBlockState()
		val free = pace(road(stone), 100)
		for ((name, world, y) in listOf(
			Triple("soul sand", road(sand), 100), Triple("honey", road(Blocks.HONEY_BLOCK.defaultBlockState()), 100), Triple("soul soil", road(Blocks.SOUL_SOIL.defaultBlockState()), 100),
			Triple("a carpet on soul sand", road(sand, carpet), 100), Triple("a slab on soul sand", road(sand, slab), 101), Triple("stone on soul sand", road(sand, stone), 101),
			Triple("a slab", road(stone, slab), 101),
		)) {
			assertEquals(free / pace(world, y) - 1.0, WalkCells.slowness(world.cells, 0, y, 30), 0.01, name)
		}
		assertEquals(0.72, WalkCells.slowness(road(sand).cells, 0, 100, 30), 0.01)
		assertEquals(0.0, WalkCells.slowness(road(sand).set(0, 100, 30, Blocks.WATER.defaultBlockState()).cells, 0, 100, 30), "in water")
	}

	/** Soul sand 24 long and [wide] across to both sides of the straight way, stone all around. */
	private fun field(wide: Int): WalkGrid =
		WalkGrid(90).box(-6, 99, -20, 36, 99, 20).box(3, 99, -wide, 26, 99, wide, WalkGrid.SOUL_SAND)

	private fun way(grid: WalkGrid, stands: StandMap? = null): WalkPath {
		val search = WalkSearch(grid, cell(0, 100, 0), cell(30, 100, 0), stands = stands?.let { StandSource { it } }, guideFrom = 1)
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		return WalkPath.smooth(grid, assertNotNull(search.partialPath()))
	}

	/** Blocks of soul sand under the straight lines of [path]. */
	private fun slow(grid: WalkGrid, path: WalkPath): Double {
		val point = DoubleArray(3)
		return (0..(path.length * 10).toInt()).count {
			path.pointAt(it / 10.0, point)
			grid.info(floor(point[0]).toInt(), 99, floor(point[2]).toInt()) === WalkGrid.SOUL_SAND
		} / 10.0
	}

	@Test
	fun `a way goes around soul sand where that is quicker, and its straight lines too`() {
		// A corner may be cut where that is as quick.
		for (wide in listOf(1, 3, 5)) assertTrue(slow(field(wide), way(field(wide))) < 3.0, "$wide blocks to either side: ${slow(field(wide), way(field(wide)))}")
		// Around this much it would run longer than straight on.
		assertTrue(slow(field(16), way(field(16))) > 20.0)
	}

	@Test
	fun `the way around soul sand is walked quicker than the way over it`() {
		fun ticks(grid: WalkGrid): Int = assertNotNull(walk(grid, WalkBody(grid, 0.5, 100.0, 0.5, 0.1), cell(30, 100, 0))).also { assertTrue(it.arrived) }.ticks
		val around = field(3)
		val over = field(3).box(-6, 100, -20, 36, 101, -4).box(-6, 100, 4, 36, 101, 20)
		assertTrue(ticks(around) < ticks(over) - 20, "${ticks(around)} around, ${ticks(over)} over it")
	}

	@Test
	fun `what leads the search knows the price of soul sand`() {
		for (wide in listOf(3, 16)) {
			val grid = field(wide)
			val map = StandMap(grid, WalkPhysics.VANILLA, -1, -2, 4, Array(16) { ChunkStands.read(grid, it % 4 - 1, it / 4 - 2, 90, 130) })
			val field = GoalField(map, WalkPhysics.VANILLA, null, climbs = null, leaps = null).also { it.begin(cell(30, 100, 0), 0.0) }
			field.run()
			val alone = way(grid)
			assertEquals(alone.cost, field.least(cell(0, 100, 0)), 0.2)
			assertEquals(alone.cost, way(grid, map).cost, 1.0E-6)
		}
	}

	@Test
	fun `warps count the time a way takes over soul sand`() {
		val physics = WalkPhysics(speed = 0.2)
		val way = way(field(16))
		val sand = way.cells.count { field(16).info(BlockPos.getX(it), 99, BlockPos.getZ(it)) === WalkGrid.SOUL_SAND }
		assertEquals(sand * 0.72 / physics.runSpeed, way.slowed(field(16), physics).last(), 0.5)
	}
}
