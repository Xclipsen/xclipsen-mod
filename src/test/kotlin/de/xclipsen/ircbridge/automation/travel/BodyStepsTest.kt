package de.xclipsen.ircbridge.automation.travel

import net.minecraft.core.Direction
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LadderBlock
import net.minecraft.world.level.block.LiquidBlock
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Lets the steps move [body] in [world], with a camera that needs [TURN_TICKS] for a turn. */
internal class BodyStepsRun(private val world: BlockWorld, val body: BlockBody, private val physics: WalkPhysics, private val water: LiquidPhysics, points: List<BodyStep>) {
	val steps = BodySteps(points)
	var ticks = 0
		private set

	/** The least air it had, and what it touched on the way. */
	var air = body.air
		private set
	var isHurt = false
		private set
	private val read = WalkSteering.Body()
	private var sneaked = false
	private var yaw = body.yaw
	private var pitch = body.pitch
	private var turns = 0

	fun tick() {
		ticks++
		if (turns > 0) {
			body.yaw += (yaw - body.yaw) / turns
			body.pitch += (pitch - body.pitch) / turns
			turns--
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
		read.sneaking = sneaked && !body.swimming
		read.water = body.waterHeight
		read.eyesUnder = body.eyesInWater
		read.swimming = body.swimming
		read.air = body.air.toDouble()
		steps.update(world.cells, read, water, isSettled = turns == 0)
		if (!steps.yaw.isNaN()) {
			yaw = body.yaw + net.minecraft.util.Mth.wrapDegrees(steps.yaw - body.yaw)
			if (!steps.pitch.isNaN()) pitch = steps.pitch
			turns = TURN_TICKS
		}
		val keys = steps.keys
		body.tick(keys.forward, keys.left, keys.jump, keys.sprint, keys.sneak)
		sneaked = keys.sneak
		air = minOf(air, body.air)
		isHurt = isHurt || body.hurt
	}

	/** Until it is there or gives up. */
	fun toEnd(): BodySteps.State {
		while (steps.state == BodySteps.State.RUNS) tick()
		return steps.state
	}

	private companion object {
		const val TURN_TICKS = 5
	}
}

class BodyStepsTest {
	private val stone get() = Blocks.STONE.defaultBlockState()
	private val still get() = Blocks.WATER.defaultBlockState()
	private val falling get() = still.setValue(LiquidBlock.LEVEL, 8)
	private val lava get() = Blocks.LAVA.defaultBlockState()
	private val random = Random(7)

	private fun world(): BlockWorld {
		BlockWorld.boot()
		return BlockWorld()
	}

	private fun run(world: BlockWorld, x: Double, y: Double, z: Double, speed: Double, vararg points: BodyStep, feathers: Int = 10, strider: Double = 0.0): BodyStepsRun {
		val body = BlockBody(world, x, y, z, speed, waterEfficiency = strider)
		body.yaw = random.nextFloat() * 360.0f - 180.0f
		return BodyStepsRun(world, body, WalkPhysics(speed = speed, featherFalling = feathers), LiquidPhysics(speed, strider), points.toList())
	}

	private fun assertThere(run: BodyStepsRun, to: BodyStep, what: String) {
		assertEquals(BodySteps.State.THERE, run.toEnd(), "$what: ${run.steps.problem} at ${run.body.x} ${run.body.y} ${run.body.z}")
		assertTrue(hypot(run.body.x - to.x, run.body.z - to.z) < 0.75 && abs(run.body.y - to.y) < 0.6, "$what: at ${run.body.x} ${run.body.y} ${run.body.z}")
		assertTrue(!run.isHurt, what)
	}

	@Test
	fun `off a cliff it lands on a ledge one block wide, from wherever it stands and however fast it is`() {
		val world = world().box(-2, 89, -2, 0, 89, 2, stone).set(1, 79, 0, stone)
		val to = BodyStep(1.5, 80.0, 0.5)
		for (speed in SPEEDS) repeat(40) {
			val run = run(world, random.nextDouble(), 90.0, random.nextDouble(), speed, to)
			assertThere(run, to, "speed $speed")
			assertTrue(run.body.landedFall < 10.1)
			// It stays there.
			repeat(40) { run.tick() }
			assertEquals(80.0, run.body.y)
		}
	}

	@Test
	fun `it does not leave the edge where the fall is too deep, or over nothing`() {
		val ledge = world().box(-2, 89, -2, 0, 89, 2, stone).set(1, 79, 0, stone)
		val void = world().box(-2, 89, -2, 0, 89, 2, stone)
		val burning = world().box(-2, 89, -2, 0, 89, 2, stone).set(1, 79, 0, lava)
		for ((world, feathers, problem) in listOf(Triple(ledge, 0, "the fall is too deep"), Triple(void, 10, STUCK), Triple(burning, 10, STUCK))) {
			val run = run(world, 0.5, 90.0, 0.5, 0.4, BodyStep(1.5, 80.0, 0.5), feathers = feathers)
			assertEquals(BodySteps.State.FAILED, run.toEnd())
			assertEquals(90.0, run.body.y)
			assertEquals(problem, run.steps.problem)
		}
	}

	@Test
	fun `down a fall that hangs in the air it stays in it, and gets out at the height of a floor`() {
		val world = world().box(-2, 89, -2, 0, 89, 2, stone).box(1, 70, 0, 1, 89, 0, falling).box(-2, 79, -2, 0, 79, 2, stone)
		val inside = BodyStep(1.5, 80.0, 0.5)
		val floor = BodyStep(-0.5, 80.0, 0.5)
		for (speed in SPEEDS) repeat(20) { assertThere(run(world, random.nextDouble(), 90.0, random.nextDouble(), speed, inside, floor), floor, "speed $speed") }
	}

	@Test
	fun `down a shaft with a fire at the bottom it stops on the ladder and stays there`() {
		val ladder = Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.EAST)
		val world = world().box(-2, 60, -2, 0, 89, 2, stone).box(1, 62, 0, 1, 89, 0, ladder).box(1, 60, -1, 3, 60, 1, stone).box(1, 61, -1, 3, 61, 1, Blocks.FIRE.defaultBlockState())
		val rung = BodyStep(1.5, 64.1, 0.5)
		for (speed in SPEEDS) repeat(20) {
			val run = run(world, random.nextDouble(), 90.0, random.nextDouble(), speed, rung)
			assertThere(run, rung, "speed $speed")
			val height = run.body.y
			repeat(100) { run.tick() }
			assertEquals(BodySteps.State.THERE, run.steps.state)
			assertTrue(abs(run.body.y - height) < 0.16 && !run.isHurt, "speed $speed: from $height to ${run.body.y}")
		}
	}

	@Test
	fun `down a ladder that ends on the floor it slides, however far that is, and goes on from there`() {
		val ladder = Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.EAST)
		val world = world().box(-2, 20, -2, 0, 89, 2, stone).box(1, 21, 0, 1, 89, 0, ladder).box(1, 20, -1, 5, 20, 1, stone)
		val foot = BodyStep(1.5, 21.0, 0.5)
		val on = BodyStep(3.5, 21.0, 0.5)
		for (speed in SPEEDS) repeat(10) {
			val run = run(world, random.nextDouble(), 90.0, random.nextDouble(), speed, foot, on, feathers = 0)
			assertThere(run, on, "speed $speed")
			assertTrue(run.body.landedFall < 4.0, "fell ${run.body.landedFall}")
		}
	}

	@Test
	fun `up a fall it holds the last point for as long as it is asked`() {
		val world = world().box(-2, 79, -2, 0, 79, 2, stone).box(1, 70, 0, 1, 89, 0, falling).set(1, 90, 0, still)
		val to = BodyStep(1.5, 88.0, 0.5)
		for (speed in SPEEDS) repeat(10) {
			val run = run(world, random.nextDouble(), 80.0, random.nextDouble(), speed, to)
			assertThere(run, to, "speed $speed")
			run.body.air = 300
			repeat(100) {
				run.tick()
				assertEquals(BodySteps.State.THERE, run.steps.state, run.steps.problem)
				assertTrue(abs(run.body.y - 88.2) < 0.6 && hypot(run.body.x - 1.5, run.body.z - 0.5) < 0.4, "at ${run.body.x} ${run.body.y} ${run.body.z}")
			}
		}
	}

	@Test
	fun `through a sheet of water on the level it comes out on the other side`() {
		val world = world().box(-2, 79, -2, 6, 79, 2, stone).box(2, 80, -2, 3, 85, 2, still)
		val to = BodyStep(4.5, 80.0, 0.5)
		for (speed in SPEEDS) repeat(20) { assertThere(run(world, random.nextDouble(), 80.0, random.nextDouble(), speed, to), to, "speed $speed") }
	}

	@Test
	fun `along a stream and over its rim it sinks down the fall, however fast it walks`() {
		// One block wide, one deep, with a corner before the rim; beside the fall there is nothing.
		val world = world().box(-2, 85, 0, 0, 85, 1, stone).box(-2, 86, 0, 0, 86, 1, still).box(1, 86, 1, 1, 86, 1, still).set(1, 85, 1, stone).box(1, 70, 0, 1, 85, 0, falling)
		val rim = BodyStep(1.5, 85.0, 0.5)
		val to = BodyStep(1.5, 72.0, 0.5)
		for (speed in SPEEDS) repeat(40) { assertThere(run(world, random.nextDouble(-1.7, 0.0), 86.0, random.nextDouble(0.3, 1.7), speed, BodyStep(0.5, 86.0, 0.5), rim, to), to, "speed $speed") }
	}

	@Test
	fun `with its breath running low it goes no further`() {
		val world = world().box(-1, 60, -1, 1, 89, 1, still)
		val run = run(world, 0.5, 88.0, 0.5, 0.1, BodyStep(0.5, 61.0, 0.5))
		repeat(30) { run.tick() }
		run.body.air = 61
		assertEquals(BodySteps.State.FAILED, run.toEnd())
		assertEquals("its breath ran low", run.steps.problem)
		assertEquals(0, run.steps.keys.forward)
	}

	@Test
	fun `a long way under water is not begun with Depth Strider`() {
		val world = world().box(-1, 60, -1, 1, 89, 1, still)
		val run = run(world, 0.5, 89.0, 0.5, 0.4, BodyStep(0.5, 61.0, 0.5), strider = 1.0)
		run.tick()
		assertEquals("Depth Strider is too fast for that long swim", run.steps.problem)
	}

	@Test
	fun `carried off it gives up`() {
		val world = world().box(-9, 79, -9, 9, 79, 9, stone).box(-3, 80, -3, 9, 89, 9, still)
		val run = run(world, 0.5, 86.0, 0.5, 0.4, BodyStep(0.5, 81.0, 0.5))
		repeat(5) { run.tick() }
		run.body.x += 4.0
		assertEquals(BodySteps.State.FAILED, run.toEnd())
		assertEquals("it came off the way", run.steps.problem)
	}

	private companion object {
		val SPEEDS = listOf(0.1, 0.25, 0.4, 0.5)
		const val STUCK = "it got no further on the way"
	}
}
