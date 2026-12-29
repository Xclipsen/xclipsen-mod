package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.Direction
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.SlabBlock
import net.minecraft.world.level.block.StairBlock
import net.minecraft.world.level.block.state.properties.SlabType
import kotlin.math.hypot
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Lets the steps bring [body] to ([toX], [toZ]), with a camera that needs [TURN_TICKS] for a turn: after how many ticks it
 * rests at a good place, or -1 when it does not within [ticks].
 */
internal fun SpotSteps.bring(cells: WarpCells, body: BlockBody, physics: WalkPhysics, toX: Double, toZ: Double, ticks: Int = 80, isGood: (Double, Double, Double) -> Boolean): Int {
	val read = WalkSteering.Body()
	var turns = 0
	// The first tick only crouches.
	body.tick(sneak = true)
	for (tick in 1..ticks) {
		if (turns > 0) {
			turns--
			body.tick(sneak = true)
			continue
		}
		read.x = body.x
		read.y = body.y
		read.z = body.z
		read.vx = body.vx
		read.vy = body.vy
		read.vz = body.vz
		read.onGround = body.onGround
		read.friction = body.friction
		read.yaw = body.yaw
		read.physics = physics
		read.sneaking = true
		val keys = keys(cells, read, toX, toZ, isGood)
		if (isThere) return tick
		if (isStuck) {
			body.yaw += turn
			turns = TURN_TICKS
		}
		assertTrue(keys.sneak && !keys.jump && !keys.sprint)
		body.tick(keys.forward, keys.left, sneak = true)
	}
	return -1
}

private const val TURN_TICKS = 5

class SpotStepsTest {
	private val speeds = listOf(0.1, 0.25, 0.4, 0.5)
	private val stone get() = Blocks.STONE.defaultBlockState()

	private fun world(): BlockWorld {
		BlockWorld.boot()
		return BlockWorld()
	}

	@Test
	fun `on open ground the feet come to rest right at the spot, however fast they are`() {
		val world = world().box(-5, 99, -5, 5, 99, 5, stone)
		val random = Random(7)
		for (speed in speeds) repeat(100) {
			val toX = random.nextDouble(-0.5, 1.5)
			val toZ = random.nextDouble(-0.5, 1.5)
			val body = BlockBody(world, 0.5, 100.0, 0.5, speed)
			body.yaw = random.nextFloat() * 360.0f
			val ticks = SpotSteps().bring(world.cells, body, WalkPhysics(speed = speed), toX, toZ) { x, _, z -> hypot(x - toX, z - toZ) < 0.03 }
			assertTrue(ticks in 1..80, "speed $speed: $ticks ticks, ${hypot(body.x - toX, body.z - toZ)} off")
		}
	}

	@Test
	fun `crouched it gets into a gap one and a half blocks high, but not into one that is lower`() {
		for ((lid, isHigh) in listOf(Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP) to true, stone to false)) {
			val world = world().box(-3, 99, -3, 3, 99, 3, stone).box(-3, 101, -3, 3, 101, -1, lid)
			val random = Random(5)
			for (speed in speeds) repeat(30) {
				val body = BlockBody(world, random.nextDouble(), 100.0, 0.5, speed)
				body.yaw = random.nextFloat() * 360.0f
				val ticks = SpotSteps().bring(world.cells, body, WalkPhysics(speed = speed), 0.5, -1.0) { x, _, z -> hypot(x - 0.5, z + 1.0) < 0.1 }
				assertEquals(isHigh, ticks > 0, "speed $speed: ${body.x} ${body.z}")
			}
		}
	}

	@Test
	fun `it stops at the first good place on the way`() {
		val world = world().box(-5, 99, -5, 5, 99, 5, stone)
		val body = BlockBody(world, 0.5, 100.0, 0.5, 0.1)
		assertTrue(SpotSteps().bring(world.cells, body, WalkPhysics(speed = 0.1), 2.5, 0.5) { _, _, _ -> true } in 1..2)
		assertEquals(0.5, body.x)
		assertTrue(SpotSteps().bring(world.cells, body, WalkPhysics(speed = 0.1), 2.5, 0.5) { x, _, _ -> x > 1.0 } > 0)
		assertTrue(body.x in 1.0..1.2, "${body.x}")
	}

	@Test
	fun `leaning over an edge it never falls, and a spot beyond is given up`() {
		val world = world().set(0, 99, 0, stone)
		val random = Random(7)
		for (speed in speeds) repeat(50) {
			val body = BlockBody(world, random.nextDouble(), 100.0, random.nextDouble(), speed)
			body.yaw = random.nextFloat() * 360.0f
			val physics = WalkPhysics(speed = speed)
			// As far as sneaking goes over a rim, less a hair.
			val ticks = SpotSteps().bring(world.cells, body, physics, 1.22, 0.5) { x, _, z -> hypot(x - 1.22, z - 0.5) < 0.06 }
			assertTrue(ticks > 0, "speed $speed: at ${body.x} ${body.z}")
			assertEquals(-1, SpotSteps().bring(world.cells, body, physics, 2.5, 0.5) { x, _, _ -> x > 2.4 })
			assertEquals(100.0, body.y)
		}
	}

	@Test
	fun `it keeps out of what hurts and goes up no wall`() {
		val world = world().box(-5, 99, -5, 5, 99, 5, stone).box(2, 100, -5, 2, 100, 5, Blocks.FIRE.defaultBlockState()).box(-2, 100, -5, -2, 102, 5, stone)
		for (speed in speeds) for (yaw in 0 until 360 step 30) {
			val body = BlockBody(world, 1.2, 100.0, 0.5, speed)
			body.yaw = yaw.toFloat()
			assertEquals(-1, SpotSteps().bring(world.cells, body, WalkPhysics(speed = speed), 2.5, 0.5) { x, _, _ -> x > 2.4 })
			assertFalse(body.hurt)
			assertEquals(-1, SpotSteps().bring(world.cells, body, WalkPhysics(speed = speed), -1.5, 0.5) { x, _, _ -> x < -1.4 })
			assertEquals(100.0, body.y)
		}
	}

	@Test
	fun `half a step up is no hindrance`() {
		val world = world().box(-5, 99, -5, 5, 99, 5, stone).set(1, 100, 0, Blocks.QUARTZ_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST))
		for (speed in speeds) {
			val body = BlockBody(world, 0.5, 100.0, 0.5, speed)
			body.yaw = -90.0f
			assertTrue(SpotSteps().bring(world.cells, body, WalkPhysics(speed = speed), 1.2, 0.5) { x, y, z -> y > 100.4 && hypot(x - 1.2, z - 0.5) < 0.05 } > 0, "speed $speed: ${body.x} ${body.y}")
		}
	}
}
