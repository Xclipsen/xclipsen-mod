package de.xclipsen.ircbridge.automation.travel

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LiquidBlock
import net.minecraft.world.level.block.SnowLayerBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [LiquidCells], [LavaEdges] and [LiquidPhysics] on the game's blocks, against the body that really moves there ([BlockBody]). */
class LiquidCellsTest {
	init {
		BlockWorld.boot()
	}

	private val stone = Blocks.STONE.defaultBlockState()
	private val water = Blocks.WATER.defaultBlockState()
	private val lava = Blocks.LAVA.defaultBlockState()

	/** Floor with its top at y 100 and a pool [depth] deep in it from x 0 to 5; [top] is its topmost layer. */
	private fun pool(depth: Int, liquid: BlockState = water, top: BlockState = liquid): BlockWorld =
		BlockWorld().box(-20, 90, -3, 20, 99, 3, stone).box(0, 100 - depth, -3, 5, 99, 3, liquid).box(0, 99, -3, 5, 99, 3, top)

	private fun BlockWorld.kind(y: Int): Int = LiquidCells.kind(cells, 2, y, 0)

	@Test
	fun `only the surface is a place, and only where a body comes out of it`() {
		assertEquals(LiquidCells.DRY, LiquidCells.kind(pool(1).cells, -2, 100, 0))
		assertEquals(LiquidCells.WADE, pool(1).kind(99))
		for (depth in listOf(2, 5)) {
			assertEquals(LiquidCells.FLOAT, pool(depth).kind(99))
			assertEquals(LiquidCells.NONE, pool(depth).kind(98))
			assertEquals(LiquidCells.NONE, pool(depth).kind(100))
		}
		assertEquals(LiquidCells.NONE, pool(1, lava).kind(99))
		assertEquals(LiquidCells.NONE, pool(3).box(0, 100, -3, 5, 100, 3, stone).kind(99))
		assertEquals(LiquidCells.NONE, pool(3).box(0, 90, 0, 5, 110, 0, water.setValue(LiquidBlock.LEVEL, 8)).kind(99))
		assertEquals(LiquidCells.NONE, pool(3, Blocks.BUBBLE_COLUMN.defaultBlockState()).kind(99))
	}

	@Test
	fun `what stands in the water or on it`() {
		val pad = pool(3).set(2, 100, 0, Blocks.LILY_PAD.defaultBlockState())
		assertEquals(LiquidCells.PAD, pad.kind(100))
		assertEquals(LiquidCells.NONE, pad.kind(99))
		assertEquals(LiquidCells.WADE, pool(1, Blocks.SEAGRASS.defaultBlockState()).kind(99))
		val tall = Blocks.TALL_SEAGRASS.defaultBlockState()
		assertEquals(LiquidCells.FLOAT, pool(2, tall, tall.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER)).kind(99))
		assertEquals(LiquidCells.WADE, pool(1, wet(Blocks.STONE_SLAB.defaultBlockState())).kind(100))
		assertEquals(LiquidCells.DRY, pool(1, wet(Blocks.STONE_STAIRS.defaultBlockState())).kind(100))
	}

	@Test
	fun `a body on mud under water stands in the water over it`() {
		val cells = pool(1).box(0, 98, -3, 5, 98, 3, Blocks.MUD.defaultBlockState()).cells
		for (y in listOf(98.875, 98.95, 99.0, 99.4, 99.9, 100.1)) assertEquals(BlockPos.asLong(2, 99, 0), LiquidCells.standingCell(cells, 2.5, y, 0.5), "at $y")
	}

	@Test
	fun `a stair under water is as good as dry`() {
		fun climb(stair: BlockState, speed: Double): Int {
			val world = BlockWorld().box(-9, 90, -3, 20, 99, 3, stone)
			for (i in 0..5) world.box(i, 100, -3, 20, 99 + i, 3, stone).box(i, 100 + i, -3, i, 100 + i, 3, stair)
			world.box(6, 100, -3, 20, 105, 3, stone)
			val body = BlockBody(world, -3.5, 100.0, 0.5, speed).apply { yaw = -90f }
			return (1..200).first {
				body.tick(forward = 1, sprint = true)
				body.x > 6.3
			}
		}
		val stair = Blocks.STONE_STAIRS.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST)
		for (speed in listOf(0.1, 0.2, 0.4)) {
			val lost = climb(wet(stair), speed) - climb(stair, speed)
			assertTrue(lost <= 14, "Speed ${(speed * 1000).toInt()}: $lost ticks lost on 6 stairs")
		}
	}

	private fun wet(state: BlockState): BlockState = state.setValue(BlockStateProperties.WATERLOGGED, true)

	/** Whether a body in the pool gets onto the far shore from any place in it, with the keys of [LiquidSteering]. */
	private fun leaves(world: BlockWorld, bottom: Double, bank: Double, physics: WalkPhysics): Boolean = (0..4).all { start ->
		val body = BlockBody(world, 3.1 + start * 0.4, bottom, 0.5, 0.4, physics.stepHeight, jumpStrength = physics.jumpStrength).apply { yaw = -90f }
		val swimmer = Swimmer(body)
		(1..200).any {
			swimmer.tick(wades = bottom >= 99.0, long = false, left = 5.7 - body.x, rise = bank - bottom)
			body.x > 6.3 && body.onGround
		}
	}

	@Test
	fun `no way out is planned over a bank a body does not climb`() {
		val wrong = ArrayList<String>()
		val pools = listOf(water, lava).flatMap { liquid -> (0..7).flatMap { level -> (0..3).map { Triple(liquid, level, it) } } }
		for ((liquid, level, depth) in pools) for (step in listOf(0.6, 1.2)) for (jump in listOf(0.42, 0.82)) for (layers in 1..9) {
			// 0 deep: over a slab in the water.
			if (depth == 0 && (liquid === lava || level > 0)) continue
			val world = if (depth == 0) pool(1, wet(Blocks.STONE_SLAB.defaultBlockState())) else pool(depth, liquid, liquid.setValue(LiquidBlock.LEVEL, level))
			if (layers > 1) world.box(6, 100, -3, 20, 100, 3, if (layers == 9) stone else Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, layers))
			val cell = if (WalkCells.standable(world.cells, 6, 100, 0)) 100 else 101
			if (!WalkCells.standable(world.cells, 6, cell, 0)) continue
			val physics = WalkPhysics(stepHeight = step, jumpStrength = jump)
			val planned = LiquidCells.climbs(world.cells, 5, if (depth == 0) 100 else 99, 0, 6, cell, 0, physics)
			val bank = WalkCells.feetY(world.cells, 6, cell, 0)
			val walked = leaves(world, if (depth == 0) 99.5 else 100.0 - depth, bank, physics)
			if (planned && !walked) wrong += "${liquid.block} level $level, $depth deep, bank $bank, step $step, jump $jump"
			// What goes, but only just or after many tries, is not planned; these banks always are.
			if (layers == 1 && level <= 4 || level == 0 && depth > 0 && bank <= 100.75) assertTrue(planned, "${liquid.block} level $level, $depth deep, bank $bank")
		}
		assertTrue(wrong.isEmpty(), "${wrong.size}:\n" + wrong.joinToString("\n"))
	}

	@Test
	fun `no way out under a ceiling over the water`() {
		assertTrue(LiquidCells.climbs(pool(3).cells, 5, 99, 0, 6, 100, 0, WalkPhysics.VANILLA))
		assertFalse(LiquidCells.climbs(pool(3).set(5, 101, 0, stone).cells, 5, 99, 0, 6, 100, 0, WalkPhysics.VANILLA))
	}

	@Test
	fun `the way up from under a lid`() {
		fun up(world: BlockWorld, y: Double, to: Long? = null) = LiquidCells.wayUp(world.cells, 2.5, y, 0.5, to)?.map { BlockPos.getX(it) to BlockPos.getZ(it) }
		assertEquals(listOf(2 to 0), up(pool(4), 97.0))
		val pads = pool(4).box(1, 100, -3, 3, 100, 3, Blocks.LILY_PAD.defaultBlockState())
		assertTrue(LiquidCells.lid(pads.cells, 2, 97, 0))
		assertEquals(3, up(pads, 98.2)?.size)
		// A dive is to come up over its own cell, if that is not under a lid too.
		for (x in listOf(0, 4)) assertEquals(x to 0, up(pads, 98.2, BlockPos.asLong(x, 96, 0))?.last())
		assertEquals(3, up(pads, 98.2, BlockPos.asLong(1, 96, 0))?.size)
		// A wall under water on the one side leaves the other; a ledge over all of it leaves nothing.
		assertEquals(listOf(2 to 0, 1 to 0, 0 to 0), up(pads.box(3, 96, -3, 3, 99, 3, stone), 98.2))
		assertEquals(null, up(pool(4).box(0, 100, -3, 5, 100, 3, stone), 98.2))
		// How long that takes: 4 blocks up without the pads, 2 aside first with them.
		val straight = LiquidCells.ticksUp(pool(4).cells, 2.5, 96.0, 0.5, 0.1)!!
		assertEquals((100.0 - 96.0 - WalkCells.EYE_HEIGHT) / LiquidCells.RISE, straight, 0.01)
		assertEquals(straight + 20.0, LiquidCells.ticksUp(pads.cells, 2.5, 96.0, 0.5, 0.1)!!, 0.01)
		assertEquals(null, LiquidCells.ticksUp(pool(4).box(0, 100, -3, 5, 100, 3, stone).cells, 2.5, 96.0, 0.5, 0.1))
		// It is out only with all of the body, a wall right beside it holds nothing down.
		fun pressed(x: Double, y: Double = 98.2) = LiquidCells.pressed(pads.cells, x, y, 0.5)
		assertTrue(pressed(1.5) && pressed(0.75) && !pressed(0.65) && !pressed(1.5, 98.0))
		assertFalse(LiquidCells.pressed(pool(4).box(3, 96, -3, 3, 102, 3, stone).cells, 2.7, 98.2, 0.5))
	}

	@Test
	fun `the prices are what the body needs`() {
		val long = BlockWorld().box(-20, 90, -3, 400, 99, 3, stone)
		val shallow = BlockWorld().box(-20, 90, -3, 400, 98, 3, stone).box(0, 99, -3, 400, 99, 3, water)
		val deep = long.box(0, 95, -3, 400, 99, 3, water)
		fun speed(world: BlockWorld, y: Double, speed: Double, efficiency: Double, keys: BlockBody.() -> Unit): Double {
			val body = BlockBody(world, 1.5, y, 0.5, speed, waterEfficiency = efficiency).apply { yaw = -90f }
			repeat(100) { body.keys() }
			val from = body.x
			repeat(100) { body.keys() }
			return (body.x - from) / 100
		}
		for (speed in listOf(0.1, 0.2, 0.3, 0.4, 0.5)) for (level in 0..3) {
			val physics = LiquidPhysics(speed, level / 3.0)
			val name = "Speed ${(speed * 1000).toInt()}, Depth Strider $level"
			fun check(what: String, tolerance: Double, planned: Double, measured: Double) =
				assertTrue(abs(planned / measured - 1.0) < tolerance, "$name, $what: planned $planned, measured $measured")
			check("wading", 0.01, physics.wade, speed(shallow, 99.0, speed, level / 3.0) { tick(forward = 1) })
			check("floating", 0.1, physics.float, speed(deep, 98.8, speed, level / 3.0) { tick(forward = 1, jump = true) })
			check("swimming", 0.03, physics.swim, speed(deep, 98.0, speed, level / 3.0) {
				pitch = if (!swimming) 25f else ((1.05 - waterHeight) * 60).coerceIn(-30.0, 35.0).toFloat()
				tick(forward = 1, sprint = true)
			})
		}
	}

	@Test
	fun `a long stretch is priced as a swim, a current twice`() {
		val physics = LiquidPhysics(0.4)
		assertEquals(10.2, physics.ticks(LiquidCells.WADE, 1.0, before = 30.0), 0.05)
		assertEquals(8.6, physics.ticks(LiquidCells.FLOAT, 1.0), 0.1)
		assertFalse(physics.swims(10.0))
		assertTrue(physics.swims(12.0))
		assertEquals(5.1 * 40 + 36.0, physics.ticks(LiquidCells.FLOAT, 40.0), 0.5)
		assertEquals(5.1, physics.ticks(LiquidCells.FLOAT, 1.0, before = 20.0), 0.05)
		// Depth Strider III floats fast enough for all but the longest way.
		assertFalse(LiquidPhysics(0.4, waterEfficiency = 1.0).swims(30.0))
		assertEquals(20.4, physics.ticks(LiquidCells.WADE, 1.0, flowing = true), 0.1)
		assertEquals(0.49, LiquidPhysics(0.4, dolphinsGrace = true).swim, 0.005)
	}

	@Test
	fun `how near the lava is`() {
		fun ring(x: Int, z: Int = 0, y: Int = 100, build: BlockWorld.() -> Unit): Int =
			LavaEdges(BlockWorld().box(-9, 60, -9, 9, 99, 9, stone).apply(build).cells).ring(x, y, z)
		for (depth in listOf(1, 2, 3, 11)) {
			val lake: BlockWorld.() -> Unit = { box(0, 101 - depth, -9, 9, 99, 9, Blocks.AIR.defaultBlockState()).box(0, 88, -9, 9, 100 - depth, 9, lava) }
			assertEquals(1, ring(-1, build = lake), "$depth down")
			assertEquals(2, ring(-2, build = lake), "$depth down")
			assertEquals(0, ring(-3, build = lake), "$depth down")
		}
		assertEquals(1, ring(1, 1) { set(0, 99, 0, lava) })
		assertEquals(2, ring(2, 1) { set(0, 99, 0, lava) })
		// Behind a wall, over a floor of slabs, under water, more than a fall deep.
		assertEquals(0, ring(-2) { box(0, 99, -9, 9, 99, 9, lava).box(-1, 100, -9, -1, 101, 9, stone) })
		assertEquals(0, ring(-1) { box(0, 90, -9, 9, 98, 9, lava).box(0, 99, -9, 9, 99, 9, Blocks.STONE_SLAB.defaultBlockState()) })
		assertEquals(0, ring(-1) { box(0, 90, -9, 9, 98, 9, lava).box(0, 99, -9, 9, 99, 9, water) })
		assertEquals(0, ring(-1) { box(0, 65, -9, 9, 99, 9, Blocks.AIR.defaultBlockState()).box(0, 60, -9, 9, 64, 9, lava) })
		// It flows down over the edge beside.
		assertEquals(1, ring(-1) { box(0, 101, -9, 0, 101, 9, lava) })
	}

	@Test
	fun `what it remembers of a column is right at every height`() {
		val random = Random(7)
		val kinds = listOf(stone, lava, water, Blocks.STONE_SLAB.defaultBlockState())
		val world = BlockWorld()
		repeat(300) { world.set(random.nextInt(-6, 7), random.nextInt(60, 101), random.nextInt(-6, 7), kinds.random(random)) }
		val edges = LavaEdges(world.cells)
		repeat(20_000) {
			val x = random.nextInt(-5, 6)
			val y = random.nextInt(58, 103)
			val z = random.nextInt(-5, 6)
			assertEquals(LavaEdges(world.cells).ring(x, y, z), edges.ring(x, y, z), "$x $y $z")
		}
	}

	@Test
	fun `a way keeps off the lava where there is room`() {
		val shore = BlockWorld().box(-9, 90, -9, 40, 99, 9, stone).box(0, 99, -9, 30, 99, 0, lava)
		for (speed in listOf(0.1, 0.25, 0.4)) {
			fun way(world: BlockWorld, x: Int): List<Long> =
				WalkSearch(world.cells, BlockPos.asLong(-1, 100, 1), BlockPos.asLong(x, 100, 1), physics = WalkPhysics(speed = speed)).also { it.runAll() }.partialPath()!!.cells.toList()
			// Along the lake it walks two columns of floor away, on a rim that is all there is it goes on.
			val away = way(shore, 31).count { LavaEdges(shore.cells).ring(it) == 0 }
			assertTrue(away >= 25, "Speed ${(speed * 1000).toInt()}: $away of 33")
			val rim = BlockWorld().box(-9, 90, -9, 40, 99, 9, lava).box(-9, 99, 1, 40, 99, 1, stone)
			assertEquals(33, way(rim, 31).size)
		}
	}
}
