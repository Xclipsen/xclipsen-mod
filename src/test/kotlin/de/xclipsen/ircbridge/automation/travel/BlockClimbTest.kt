package de.xclipsen.ircbridge.automation.travel

import net.minecraft.core.Direction
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LadderBlock
import net.minecraft.world.level.block.TrapDoorBlock
import net.minecraft.world.level.block.VineBlock
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Ladders, vines and scaffolding on a [BlockBody]: how fast, how one gets on and off, and what does not work. The keys here
 * are the rules for a walker that climbs; today's leaves all of these blocks out.
 *
 * The world: a wall from x 1 eastwards, [HIGH] blocks high with a platform on top, the climbable block on its west face in x 0.
 */
class BlockClimbTest {
	init {
		BlockWorld.boot()
	}

	private val stone = Blocks.STONE.defaultBlockState()
	private val ladder = ladder(Direction.WEST)
	private val vine = Blocks.VINE.defaultBlockState().setValue(VineBlock.EAST, true)

	private fun ladder(facing: Direction): BlockState = Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, facing)

	private fun wall(state: BlockState, from: Int = 0, to: Int = HIGH - 1): BlockWorld = BlockWorld()
		.box(1, FLOOR, -3, 6, TOP - 1, 3, stone).box(-8, FLOOR - 1, -3, 6, FLOOR - 1, 3, stone)
		.box(0, FLOOR + from, 0, 0, FLOOR + to, 0, state)

	private fun shaft(state: BlockState): BlockWorld = BlockWorld().box(-6, FLOOR - 1, -4, 6, TOP - 1, 4, stone).box(0, FLOOR, 0, 0, TOP - 1, 0, state)

	private fun atFoot(world: BlockWorld, speed: Double, step: Double = AUTOSTEP, look: Float = EAST): BlockBody =
		BlockBody(world, 0.5, FLOOR.toDouble(), 0.5, speed, step).also { it.yaw = look }

	/** Ticks until the body stands on the platform with its middle over it, W held all the way; null when it does not get there. */
	private fun up(body: BlockBody, jump: (Int) -> Boolean = { false }): Int? {
		for (tick in 1..300) {
			body.tick(1, 0, jump(tick), false, false)
			if (body.onGround && body.y == TOP.toDouble() && body.x > 1.2) return tick
		}
		return null
	}

	/**
	 * From the platform into the climb cell: coast and sneak to the edge, then sneak off and on every other tick with the key
	 * outwards until nothing holds the feet, one tick without a key, then only corrections to the cell's middle.
	 * True when the body slid down, false when it fell or stayed.
	 */
	private fun slidesDown(world: BlockWorld, speed: Double, runUp: Double): Boolean {
		val body = BlockBody(world, 1.0 + runUp, TOP.toDouble(), 0.5, speed, AUTOSTEP)
		body.yaw = WEST
		var still = 0
		var sneak = false
		for (tick in 1..600) {
			val x = body.x
			val y = body.y
			if (still < 2) {
				sneak = body.x + body.vx * 2.2 < 2.0
				body.tick(if (sneak && body.vx < -0.15) 0 else 1, 0, false, false, sneak)
				still = if (sneak && x - body.x < 0.01) still + 1 else 0
			} else if (body.y > TOP - 0.1 && body.held(0.05)) {
				sneak = !sneak
				body.tick(1, 0, false, false, sneak)
			} else if (body.y > TOP - 0.1 && body.onGround) {
				body.tick(0, 0, false, false, false)
			} else {
				val ahead = body.x + body.vx * 3
				body.tick(if (ahead < 0.3) -1 else if (ahead > 0.6 && body.x > 0.6) 1 else 0, 0, false, false, false)
			}
			if (y - body.y > 0.3) return false
			if (body.onGround && body.y < FLOOR + 0.5) return true
		}
		return false
	}

	@Test
	fun `up at eight and a half ticks a block, whatever the speed`() {
		for (state in listOf(ladder, vine)) for (speed in SPEEDS) {
			val body = atFoot(wall(state), speed)
			while (body.y < FLOOR + 2) body.tick(1, 0, false, false, false)
			val from = body.y
			repeat(50) { body.tick(1, 0, false, true, false) }
			assertEquals(0.1176, (body.y - from) / 50, 0.0005, "$state at $speed")
		}
	}

	@Test
	fun `down without keys at 0,15 a tick, sneaking holds`() {
		for (state in listOf(ladder, vine)) {
			val body = BlockBody(wall(state), 0.5, FLOOR + 8.0, 0.5, 0.4, AUTOSTEP)
			repeat(10) { body.tick(0, 0, false, false, false) }
			val from = body.y
			repeat(20) { body.tick(0, 0, false, false, false) }
			assertEquals(0.15, (from - body.y) / 20, 0.0005)
			body.tick(0, 0, false, false, true)
			val held = body.y
			repeat(40) { body.tick(0, 0, false, false, true) }
			assertEquals(held, body.y, 1.0E-9)
		}
	}

	@Test
	fun `W held gets over the upper edge`() {
		val trapdoor = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.FACING, Direction.WEST).setValue(TrapDoorBlock.OPEN, true)
		for (speed in SPEEDS) for (step in listOf(WalkPhysics.VANILLA_STEP_HEIGHT, AUTOSTEP)) {
			for ((name, world) in listOf("ladder" to wall(ladder), "vines" to wall(vine), "trapdoor in the top cell" to wall(ladder).set(0, TOP - 1, 0, trapdoor))) {
				val ticks = up(atFoot(world, speed, step))
				assertTrue(ticks != null && ticks in 85..100, "$name at $speed, step $step: $ticks")
			}
		}
	}

	@Test
	fun `a ladder may end one block early, vines may not, and no gap is climbed`() {
		assertTrue(up(atFoot(wall(ladder, to = HIGH - 2), 0.4)) != null, "ladder, one short, Autostep")
		assertEquals(null, up(atFoot(wall(ladder, to = HIGH - 3), 0.4)), "ladder, two short")
		assertEquals(null, up(atFoot(wall(vine, to = HIGH - 2), 0.4)), "vines, one short")
		assertEquals(null, up(atFoot(wall(ladder).set(0, FLOOR + 5, 0, Blocks.AIR.defaultBlockState()), 0.4)), "one missing")
		val closed = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.FACING, Direction.WEST)
		assertEquals(null, up(atFoot(wall(ladder, to = HIGH - 2).set(0, TOP - 1, 0, closed), 0.4)), "closed trapdoor")
	}

	@Test
	fun `a ladder that starts one up takes a jump`() {
		assertEquals(null, up(atFoot(wall(ladder, from = 1), 0.4, WalkPhysics.VANILLA_STEP_HEIGHT)))
		assertTrue(up(atFoot(wall(ladder, from = 1), 0.4, WalkPhysics.VANILLA_STEP_HEIGHT)) { it <= 3 } != null)
	}

	@Test
	fun `a look beside the wall drifts off, side keys hold the middle`() {
		for (angle in listOf(-10.0f, -5.0f, 5.0f, 10.0f)) {
			assertEquals(null, up(atFoot(wall(ladder), 0.4, look = EAST + angle)), "$angle without side keys")
			val body = atFoot(wall(ladder), 0.4, look = EAST + angle)
			var ticks = 0
			while (body.y < TOP - 0.5 && ticks++ < 120) {
				// Only 0.02 a tick turns the body on a ladder and nine tenths of its drift stay, so the key looks eight ticks ahead.
				val ahead = body.z - 0.5 + body.vz * 8
				body.tick(1, if (ahead > 0.1) 1 else if (ahead < -0.1) -1 else 0, false, false, false)
				assertTrue(abs(body.z - 0.5) < 0.2, "$angle: z ${body.z} after $ticks")
			}
			assertTrue(ticks in 75..90, "$angle: $ticks")
		}
	}

	@Test
	fun `off to the side at a platform on the way`() {
		// A platform south of the ladder (z 1), its top at FLOOR + 5.
		val world = wall(ladder).box(-3, FLOOR + 4, 1, 0, FLOOR + 4, 3, stone)
		for (speed in SPEEDS) {
			val body = atFoot(world, speed)
			var ticks = 0
			while (!(body.onGround && body.y == FLOOR + 5.0) && ticks++ < 120) body.tick(1, if (body.y >= FLOOR + 5) -1 else 0, false, false, false)
			assertTrue(ticks in 42..70 && body.z > 0.7, "at $speed: $ticks, z ${body.z}")
		}
	}

	@Test
	fun `from above by a tap at the edge, not by walking off`() {
		for ((name, world) in listOf("ladder on a wall" to wall(ladder), "vines on a wall" to wall(vine), "shaft with vines" to shaft(vine), "shaft, ladder at the side" to shaft(ladder(Direction.NORTH)))) {
			for (speed in SPEEDS.filter { it <= 0.4 }) for (run in 0 until 20) {
				assertTrue(slidesDown(world, speed, 1.0 + run * 0.1), "$name at $speed, run-up ${1.0 + run * 0.1}")
			}
		}
		val body = BlockBody(wall(ladder), 4.0, TOP.toDouble(), 0.5, 0.4, AUTOSTEP)
		body.yaw = WEST
		var fastest = 0.0
		repeat(60) {
			val y = body.y
			body.tick(1, 0, false, true, false)
			fastest = maxOf(fastest, y - body.y)
		}
		assertTrue(fastest > 0.8, "walking off slid at $fastest")
	}

	@Test
	fun `scaffolding goes up with the jump key and down sneaking`() {
		val world = BlockWorld().box(-4, FLOOR - 1, -4, 4, FLOOR - 1, 4, stone).box(0, FLOOR, 0, 0, TOP - 1, 0, Blocks.SCAFFOLDING.defaultBlockState())
		val body = BlockBody(world, 0.5, FLOOR.toDouble(), 0.5, 0.4, AUTOSTEP)
		var ticks = 0
		while (body.y < TOP && ticks++ < 200) body.tick(0, 0, true, false, false)
		assertTrue(ticks in 80..95, "up in $ticks")
		repeat(10) { body.tick(0, 0, false, false, false) }
		assertEquals(TOP.toDouble(), body.y, 1.0E-6)
		ticks = 0
		while (body.y > FLOOR + 0.01 && ticks++ < 200) body.tick(0, 0, false, false, true)
		assertTrue(ticks in 64..75, "down in $ticks")
		assertFalse(body.pushes)
	}

	private companion object {
		const val FLOOR = 100
		const val HIGH = 10
		const val TOP = FLOOR + HIGH
		const val AUTOSTEP = 1.2
		const val EAST = -90.0f
		const val WEST = 90.0f

		/** The speed attribute at Speed 100 to 500. */
		val SPEEDS = listOf(0.1, 0.2, 0.3, 0.4, 0.5)
	}
}
