package de.xclipsen.ircbridge.automation.travel

import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LiquidBlock
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The ground under water as a place to stand ([LiquidCells.ground]), and [Dive]'s keys on the game's body ([BlockBody]) down to it and back up for air. */
class DiveTest {
	init {
		BlockWorld.boot()
	}

	private val stone = Blocks.STONE.defaultBlockState()
	private val water = Blocks.WATER.defaultBlockState()

	/** A lake [depth] deep with its shore at y 100: the surface cells are at y 99, the ground is at 100 - [depth]. */
	private fun lake(depth: Int): BlockWorld = BlockWorld().box(-9, 70, -9, 9, 99, 9, stone).box(-6, 100 - depth, -6, 6, 99, 6, water)

	private fun BlockWorld.ground(x: Int = 0, z: Int = 0): Long? = LiquidCells.ground(cells, BlockPos.asLong(x, 99, z))

	@Test
	fun `the ground under a surface cell and back`() {
		for (depth in 1..10) {
			val world = lake(depth)
			val ground = BlockPos.asLong(0, 100 - depth, 0)
			assertEquals(ground, world.ground(), "$depth deep")
			assertEquals(BlockPos.asLong(0, 99, 0), LiquidCells.surface(world.cells, ground), "$depth deep")
		}
		assertNull(lake(20).ground(), "too deep")
		assertNull(LiquidCells.surface(lake(5).cells, BlockPos.asLong(0, 97, 0)), "in the middle of the water")
		assertNull(LiquidCells.ground(lake(5).cells, BlockPos.asLong(8, 100, 0)), "dry")
	}

	@Test
	fun `no ground where it burns, blows or something hangs over it`() {
		assertNull(lake(4).set(0, 95, 0, Blocks.MAGMA_BLOCK.defaultBlockState()).ground())
		assertNull(lake(4).box(0, 96, 0, 0, 99, 0, Blocks.BUBBLE_COLUMN.defaultBlockState()).ground())
		val ledge = lake(4).set(0, 98, 0, stone)
		assertNull(LiquidCells.surface(ledge.cells, BlockPos.asLong(0, 96, 0)))
		assertEquals(BlockPos.asLong(0, 99, 0), ledge.ground(), "on the ledge")
		// Under a pier, and with a lily pad on the water.
		assertNull(LiquidCells.surface(lake(4).set(0, 100, 0, stone).cells, BlockPos.asLong(0, 96, 0)))
		assertNull(LiquidCells.surface(lake(4).set(0, 100, 0, Blocks.LILY_PAD.defaultBlockState()).cells, BlockPos.asLong(0, 96, 0)))
	}

	@Test
	fun `plants and a floor of slabs or mud are ground`() {
		assertEquals(BlockPos.asLong(0, 97, 0), lake(3).box(0, 97, 0, 0, 98, 0, Blocks.KELP_PLANT.defaultBlockState()).ground())
		assertEquals(BlockPos.asLong(0, 97, 0), lake(3).set(0, 96, 0, Blocks.SOUL_SAND.defaultBlockState()).ground())
	}

	@Test
	fun `a current at the feet or the head is no place to stand`() {
		fun flowing(level: Int): BlockState = water.setValue(LiquidBlock.LEVEL, level)
		assertNull(lake(3).set(0, 97, 0, flowing(1)).ground())
		assertNull(lake(3).set(1, 98, 0, flowing(2)).ground(), "pulls at the head")
		assertNotNull(lake(4).set(1, 98, 0, flowing(2)).ground(), "over the head")
		// It falls off the rim beside it.
		assertNull(lake(1).box(1, 98, 0, 1, 98, 0, water).set(1, 99, 0, Blocks.AIR.defaultBlockState()).ground())
	}

	private class Diver(val world: BlockWorld, val body: BlockBody, val physics: LiquidPhysics, cell: Long) {
		val dive = Dive(world.cells, cell)
		val gauge = AirGauge()
		private val input = WalkSteering.Body()
		var lowest = Int.MAX_VALUE
		val trace = StringBuilder()

		fun tick(): Dive.State {
			gauge.sample(body.air, body.eyesInWater)
			input.x = body.x; input.y = body.y; input.z = body.z
			input.vx = body.vx; input.vy = body.vy; input.vz = body.vz
			input.onGround = body.onGround
			input.water = body.waterHeight; input.eyesUnder = body.eyesInWater
			input.yaw = body.yaw
			val state = dive.update(input, physics, gauge.ticks)
			trace.append("%s %.2f,%.2f,%.2f v %.3f,%.3f ground %b air %d spare %.0f keys %d %d jump %b sneak %b\n".format(state, body.x, body.y, body.z, hypot(body.vx, body.vz), body.vy, body.onGround, body.air, dive.spare, dive.forward, dive.left, dive.jump, dive.sneak))
			body.tick(dive.forward, dive.left, dive.jump, false, dive.sneak)
			lowest = minOf(lowest, body.air)
			return state
		}

		fun untilStands(limit: Int = 400): Int {
			for (tick in 1..limit) if (tick() == Dive.State.STANDS) return tick
			error("does not stand\n$trace")
		}
	}

	private class Player(val speed: Double, val depthStrider: Int = 0) {
		val name = "Speed ${(speed * 1000).toInt()}, Depth Strider $depthStrider"
	}

	private val players = listOf(Player(0.1), Player(0.4), Player(0.5), Player(0.4, 1), Player(0.4, 3), Player(0.1, 3))

	/** Where a swim to the cell over the ground ends: up to 0.6 beside its middle, still with its speed. */
	private fun diver(world: BlockWorld, player: Player, x: Double = 0.95, z: Double = 0.2, yaw: Float = -70f, y: Double = 99.5): Diver {
		val body = BlockBody(world, x, y, z, player.speed, waterEfficiency = player.depthStrider / 3.0).apply { this.yaw = yaw; vx = 0.05 }
		return Diver(world, body, LiquidPhysics(player.speed, player.depthStrider / 3.0), checkNotNull(world.ground()))
	}

	@Test
	fun `sinks onto the middle of the cell and stays there`() {
		for (player in players) for (depth in 1..11) {
			val diver = diver(lake(depth), player)
			val ticks = diver.untilStands()
			val name = "${player.name}, $depth deep"
			assertTrue(ticks <= 30 + depth * 6, "$name: $ticks ticks\n${diver.trace}")
			assertTrue(hypot(diver.body.x - 0.5, diver.body.z - 0.5) < 0.3 && abs(diver.body.y - (100 - depth)) < 0.1, "$name\n${diver.trace}")
		}
	}

	@Test
	fun `down a shaft as narrow as the cell and past a ledge beside it`() {
		val shaft = lake(6).box(-6, 94, -6, 6, 97, 6, stone).box(0, 94, 0, 0, 97, 0, water)
		for (player in players) diver(shaft, player).let { it.untilStands(); assertEquals(94.0, it.body.y, 0.1, player.name) }
	}

	@Test
	fun `off a lily pad or a rim beside the cell it gets into the water however fast it is`() {
		val pad = Blocks.LILY_PAD.defaultBlockState()
		val worlds = mapOf(
			"pads all around" to lake(4).box(-1, 100, -1, 1, 100, 1, pad).set(0, 100, 0, Blocks.AIR.defaultBlockState()),
			"pads on one side" to lake(4).box(1, 100, -2, 2, 100, 2, pad),
			"a hole in stone" to lake(4).box(-1, 96, -1, 1, 99, 1, stone).box(0, 96, 0, 0, 99, 0, water),
		)
		for ((name, world) in worlds) for (speed in listOf(0.1, 0.25, 0.4, 0.5)) for (x in listOf(-0.4, 0.1, 0.6, 1.1, 1.4)) for (z in listOf(-0.2, 0.3, 0.8, 1.3)) for (yaw in -170..150 step 40) {
			val diver = diver(world, Player(speed), x, z, yaw.toFloat(), y = 101.0)
			// Slid into the open water too far from the cell the walk brings it back.
			val ends = (1..200).firstNotNullOfOrNull { diver.tick().takeIf { it == Dive.State.STANDS || it == Dive.State.OFF && diver.body.y < 100.0 } }
			assertNotNull(ends, "$name, speed $speed, from $x,$z, yaw $yaw\n${diver.trace}")
		}
	}

	@Test
	fun `held under on its way up it lets go in time for other air`() {
		// A wall between the shaft it is to stand in and the one it is in, which is shut.
		val world = lake(6).box(-6, 94, -6, 6, 99, 6, stone).box(0, 94, 0, 0, 99, 0, water).box(2, 94, 0, 2, 98, 0, water)
		val diver = diver(world, players[1], x = 2.3, z = 0.5, y = 95.0)
		assertTrue((1..400).any { diver.tick() == Dive.State.OFF }, "${diver.trace}")
		assertTrue(diver.body.air in 1..30, "${diver.body.air} of air left")
	}

	@Test
	fun `goes up for air in time, breathes in and comes back, again and again`() {
		for (player in players) for (depth in listOf(2, 4, 8, 11)) {
			val diver = diver(lake(depth), player)
			var stood = 0
			val total = 2000
			repeat(total) { if (diver.tick() == Dive.State.STANDS) stood++ }
			val name = "${player.name}, $depth deep"
			assertTrue(diver.lowest >= 20, "$name: ${diver.lowest} of air left\n${diver.trace}")
			assertTrue(stood > total * if (depth > 8) 0.25 else 0.4, "$name: stands $stood of $total ticks")
		}
	}

	@Test
	fun `head out it stays for good`() {
		val diver = diver(lake(1), players[1])
		diver.untilStands()
		repeat(1000) { assertEquals(Dive.State.STANDS, diver.tick()) }
		assertEquals(Double.MAX_VALUE, diver.dive.spare)
	}

	@Test
	fun `pushed off the cell it comes back, pushed further it says so`() {
		val diver = diver(lake(3), players[1])
		diver.untilStands()
		diver.body.vx = 0.2
		diver.body.vy = 0.2
		assertTrue((1..10).any { diver.tick() == Dive.State.SINKS }, "${diver.trace}")
		diver.untilStands(60)
		diver.body.vx = 0.8
		assertTrue((1..20).any { diver.tick() == Dive.State.OFF }, "${diver.trace}")
	}

	@Test
	fun `the air counts as it falls`() {
		val gauge = AirGauge()
		gauge.sample(300, false)
		assertEquals(300.0, gauge.ticks)
		// Nothing falls: Water Breathing. Then it ends.
		repeat(100) { gauge.sample(300, true) }
		assertTrue(gauge.ticks > 5000, "${gauge.ticks}")
		var air = 300
		repeat(40) { gauge.sample(--air, true) }
		assertTrue(gauge.ticks in 230.0..270.0, "${gauge.ticks} with $air")
		// Every fourth tick one: Respiration III.
		repeat(160) { gauge.sample(if (it % 4 == 0) --air else air, true) }
		assertTrue(gauge.ticks in 600.0..900.0, "${gauge.ticks} with $air")
	}
}
