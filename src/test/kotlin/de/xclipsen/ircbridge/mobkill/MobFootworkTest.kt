package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.travel.WalkBody
import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.mobkill.MobFootwork.Companion.BACK
import de.xclipsen.ircbridge.mobkill.MobFootwork.Companion.FORWARD
import de.xclipsen.ircbridge.mobkill.MobFootwork.Companion.LEFT
import de.xclipsen.ircbridge.mobkill.MobFootwork.Companion.NONE
import de.xclipsen.ircbridge.mobkill.MobFootwork.Companion.RIGHT
import de.xclipsen.ircbridge.mobkill.MobFootwork.Companion.SNEAK
import de.xclipsen.ircbridge.mobkill.MobFootwork.Companion.SPRINT
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import java.util.Random
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MobFootworkTest {
	/** The keys of a body at rest at (0.5, 0.5) that looks at a mob [distance] blocks south of it. */
	private fun keys(distance: Double, grid: WalkGrid = WalkGrid.floor(), through: Boolean = false, speed: Double = 0.1, yaw: Float = 0.0f, y: Double = 100.0) =
		MobFootwork(Random(1)).keys(grid, MobFootwork.Body(0.5, y, 0.5, 0.0, 0.0, yaw, speed, 0.6), 0.5, 0.5 + distance + HALF_MOB, distance, REACH, through, 0)

	private fun isSide(keys: Int) = keys == LEFT or SNEAK || keys == RIGHT or SNEAK

	@Test
	fun `up to a mob that is far, back from one that is too near, sideways in between`() {
		assertEquals(FORWARD or SPRINT, keys(5.0))
		assertEquals(FORWARD, keys(2.9))
		assertTrue(isSide(keys(2.3)))
		assertEquals(BACK, keys(1.2))
		assertEquals(BACK or SNEAK, keys(1.2, speed = 0.4), "a fast body backs off sneaking")
	}

	@Test
	fun `one hit from the run goes on right up to the mob`() {
		assertEquals(FORWARD or SPRINT, keys(5.0, through = true))
		assertEquals(FORWARD or SPRINT, keys(2.3, through = true))
		assertEquals(NONE, keys(0.9, through = true))
	}

	@Test
	fun `no keys before the camera is there, and none in the air`() {
		assertEquals(NONE, keys(5.0, yaw = 90.0f))
		assertEquals(NONE, keys(5.0, yaw = -45.0f))
		assertEquals(FORWARD or SPRINT, keys(5.0, yaw = 30.0f))
		assertEquals(NONE, keys(5.0, y = 104.0))
	}

	@Test
	fun `a wall or an edge behind turns the way back into a step aside`() {
		assertTrue(isSide(keys(1.2, WalkGrid.floor().box(-3, 100, -1, 3, 101, -1))), "a wall")
		assertTrue(isSide(keys(1.2, WalkGrid.floor(z0 = 0))), "an edge")
		assertTrue(isSide(keys(1.2, WalkGrid.floor().box(-3, 99, -1, 3, 99, -1, WalkGrid.LAVA))), "lava")
		// On a pillar there is nowhere to go.
		assertEquals(NONE, keys(1.2, WalkGrid.floor(0, 0, 0, 0)))
		assertEquals(NONE, keys(5.0, WalkGrid.floor(0, 0, 0, 0), through = true))
	}

	@Test
	fun `turns and directions`() {
		assertEquals(0.0, MobFootwork.turnTo(0.0f, 0.0, 5.0), 1e-9)
		assertEquals(-90.0, MobFootwork.turnTo(0.0f, 5.0, 0.0), 1e-9)
		assertEquals(20.0, MobFootwork.turnTo(170.0f, -Math.sin(Math.toRadians(190.0)), Math.cos(Math.toRadians(190.0))), 1e-6)
		assertEquals(-20.0, MobFootwork.turnTo(550.0f, -Math.sin(Math.toRadians(170.0)), Math.cos(Math.toRadians(170.0))), 1e-6)
		assertNull(MobFootwork.direction(NONE, 0.0f))
		assertNull(MobFootwork.direction(SNEAK, 0.0f))
		assertContentEquals(doubleArrayOf(0.0, 1.0), MobFootwork.direction(FORWARD or SPRINT, 0.0f), "yaw 0 looks south")
		assertContentEquals(doubleArrayOf(1.0, 0.0), MobFootwork.direction(LEFT, 0.0f), "east is to the left then")
	}

	@Test
	fun `a tough mob is kept at the edge of the reach`() {
		for (speed in SPEEDS) for (seed in 1L..4L) {
			val fight = Fight(WalkGrid.floor(-30, 30, -30, 30), speed, seed, mobX = 0.5, mobZ = 6.5)
			repeat(100) { fight.tick() }
			val near = ArrayList<Double>()
			repeat(300) {
				fight.tick()
				near += fight.distance
			}
			val at = "speed $speed, seed $seed: ${near.min()}..${near.max()}"
			assertTrue(near.max() < REACH, "out of reach at $at")
			assertTrue(near.min() > MOB_REACH, "in the mob's reach at $at")
		}
	}

	@Test
	fun `a mob that walks up is backed away from`() {
		for (speed in SPEEDS) for (seed in 1L..4L) {
			val fight = Fight(WalkGrid.floor(-80, 80, -80, 80), speed, seed, mobX = 0.5, mobZ = 6.5, mobSpeed = 0.06)
			repeat(60) { fight.tick() }
			var hit = 0
			var reached = 0
			repeat(300) {
				fight.tick()
				if (fight.distance < MOB_REACH) hit++
				if (fight.distance < REACH) reached++
			}
			assertEquals(0, hit, "ticks in the mob's reach at speed $speed, seed $seed")
			assertTrue(reached >= 290, "only $reached of 300 ticks in reach at speed $speed, seed $seed")
		}
	}

	@Test
	fun `a one-hit mob is run up to without running it over`() {
		for (speed in SPEEDS) {
			val fight = Fight(WalkGrid.floor(-30, 30, -30, 30), speed, 1L, mobX = 0.5, mobZ = 6.5, through = true)
			var ticks = 0
			while (fight.distance > REACH - 0.1 && ticks < 60) {
				fight.tick()
				ticks++
			}
			assertTrue(ticks < 40, "in reach after $ticks ticks at speed $speed")
			repeat(60) { fight.tick() }
			assertTrue(fight.distance in 0.05..1.6, "came to rest ${fight.distance} before it at speed $speed")
		}
	}

	@Test
	fun `no fight leads over an edge or into lava`() {
		for (speed in SPEEDS) for (seed in 1L..12L) {
			val random = Random(seed)
			val grid = WalkGrid.floor(-4, 4, -4, 4)
			repeat(10) { grid.set(random.nextInt(9) - 4, 99, random.nextInt(9) - 4, if (random.nextBoolean()) WalkGrid.LAVA else WalkGrid.AIR) }
			grid.box(-1, 99, -1, 1, 99, 1)
			val fight = Fight(grid, speed, seed, mobX = random.nextInt(7) - 2.5, mobZ = random.nextInt(7) - 2.5, mobSpeed = if (seed % 2 == 0L) 0.06 else 0.0)
			repeat(400) { tick ->
				fight.tick()
				val at = "at %.2f, %.2f, %.2f in tick $tick, speed $speed, seed $seed".format(fight.body.x, fight.body.y, fight.body.z)
				assertTrue(fight.body.y > 99.9, "over the edge $at")
				val below = grid.info(floor(fight.body.x).toInt(), floor(fight.body.y).toInt(), floor(fight.body.z).toInt())
				assertTrue(below.flags and WarpBlocks.HARMFUL == 0, "into the lava $at")
			}
		}
	}

	@Test
	fun `feet that run on never stand, whatever way the camera looks`() {
		for (speed in SPEEDS) for (seed in 1L..4L) {
			val random = Random(seed)
			val run = Run(WalkGrid.floor(-40, 40, -40, 40), speed, seed)
			var stood = 0
			repeat(400) { tick ->
				if (tick % 20 == 0) run.look = random.nextFloat() * 360.0f
				val x = run.body.x
				val z = run.body.z
				run.tick(8.5, 8.5)
				if (tick > 4 && hypot(run.body.x - x, run.body.z - z) < 0.04) stood++
			}
			assertTrue(stood <= 8, "stood for $stood of 400 ticks at speed $speed, seed $seed")
			assertTrue(hypot(run.body.x - 8.5, run.body.z - 8.5) < 10.0, "away from the mob at speed $speed, seed $seed")
		}
	}

	@Test
	fun `feet that run on stay off edges and lava`() {
		for (speed in SPEEDS) for (seed in 1L..12L) {
			val random = Random(seed)
			val grid = WalkGrid.floor(-6, 6, -6, 6)
			repeat(14) { grid.set(random.nextInt(13) - 6, 99, random.nextInt(13) - 6, if (random.nextBoolean()) WalkGrid.LAVA else WalkGrid.AIR) }
			grid.box(-1, 99, -1, 1, 99, 1)
			val run = Run(grid, speed, seed)
			repeat(400) { tick ->
				if (tick % 20 == 0) run.look = random.nextFloat() * 360.0f
				run.tick(if (tick / 60 % 2 == 0) 5.5 else -5.5, 3.5)
				val at = "at %.2f, %.2f, %.2f in tick $tick, speed $speed, seed $seed".format(run.body.x, run.body.y, run.body.z)
				assertTrue(run.body.y > 99.9, "over the edge $at")
				assertTrue(grid.info(floor(run.body.x).toInt(), floor(run.body.y).toInt(), floor(run.body.z).toInt()).flags and WarpBlocks.HARMFUL == 0, "into the lava $at")
			}
		}
	}

	@Test
	fun `the cell to run up to lies straight ahead, or a little beside a wall`() {
		fun ahead(grid: WalkGrid, dz: Double = 20.0) = MobFootwork(Random(1)).ahead(grid, MobFootwork.Body(0.5, 100.0, 0.5, 0.0, 0.0, 0.0f, 0.4, 0.6), 0.0, dz, 5.0)
		assertEquals(BlockPos.asLong(0, 100, 5), ahead(WalkGrid.floor()))
		assertEquals(BlockPos.asLong(0, 100, 2), ahead(WalkGrid.floor(), dz = 2.0), "no farther than the mob")
		assertEquals(BlockPos.asLong(0, 100, 3), ahead(WalkGrid.floor(z1 = 3)), "half of it before an edge")
		assertNull(ahead(WalkGrid.floor(0, 0, 0, 0)))
		assertNull(ahead(WalkGrid.floor(), dz = 0.5), "there already")
	}

	/** A body whose feet run on ([MobFootwork.onward]) while its camera turns to [look]. */
	private class Run(private val grid: WalkGrid, speed: Double, seed: Long) {
		val body = WalkBody(grid, 0.5, 100.0, 0.5, speed)
		var look = 0.0f
		private val feet = MobFootwork(Random(seed))
		private var tick = 0L

		fun tick(x: Double, z: Double) {
			if (abs(Mth.wrapDegrees(look - body.yaw)) > 1.0f) body.turn(look, 12.0)
			val input = MobFootwork.Body(body.x, body.y, body.z, body.vx, body.vz, body.yaw, body.speed, body.stepHeight, body.friction)
			val keys = if (body.onGround) feet.onward(grid, input, x - body.x, z - body.z, tick++) else NONE
			fun share(plus: Int, minus: Int) = (if (keys and plus != 0) 1 else 0) - (if (keys and minus != 0) 1 else 0)
			body.tick(share(FORWARD, BACK), share(LEFT, RIGHT), jump = false, sprint = keys and SPRINT != 0, sneak = keys and SNEAK != 0)
		}
	}

	/** A body with vanilla's movement that fights a mob, its camera on it; the mob walks up at [mobSpeed] blocks per tick. */
	private class Fight(
		private val grid: WalkGrid, speed: Double, seed: Long, private var mobX: Double, private var mobZ: Double, private val mobSpeed: Double = 0.0,
		private val through: Boolean = false,
	) {
		val body = WalkBody(grid, 0.5, 100.0, 0.5, speed)
		private val feet = MobFootwork(Random(seed))
		private var tick = 0L

		init {
			body.yaw = EtherwarpRays.yawOf(mobX - body.x, mobZ - body.z)
		}

		/** From the eyes to the mob's body, whose head is above them. */
		val distance: Double get() = hypot((abs(mobX - body.x) - HALF_MOB).coerceAtLeast(0.0), (abs(mobZ - body.z) - HALF_MOB).coerceAtLeast(0.0))

		fun tick() {
			val wanted = EtherwarpRays.yawOf(mobX - body.x, mobZ - body.z)
			if (abs(Mth.wrapDegrees(wanted - body.yaw)) > 1.0f) body.turn(wanted, 12.0)
			val input = MobFootwork.Body(body.x, body.y, body.z, body.vx, body.vz, body.yaw, body.speed, body.stepHeight, body.friction)
			val keys = if (body.onGround) feet.keys(grid, input, mobX, mobZ, distance, REACH, through, tick++) else NONE
			fun share(plus: Int, minus: Int) = (if (keys and plus != 0) 1 else 0) - (if (keys and minus != 0) 1 else 0)
			body.tick(share(FORWARD, BACK), share(LEFT, RIGHT), jump = false, sprint = keys and SPRINT != 0, sneak = keys and SNEAK != 0)
			val dx = body.x - mobX
			val dz = body.z - mobZ
			val length = hypot(dx, dz)
			if (length > mobSpeed && mobSpeed > 0.0) {
				mobX += dx / length * mobSpeed
				mobZ += dz / length * mobSpeed
			}
		}
	}

	private companion object {
		const val REACH = 3.0

		/** Half the width of a mob as wide as a player. */
		const val HALF_MOB = 0.3

		/** From here on a mob's own hit reaches the player: 0.83 blocks between the bodies. */
		const val MOB_REACH = 1.13

		/** `minecraft:movement_speed` at SkyBlock's Speed 100 to 500. */
		val SPEEDS = listOf(0.1, 0.2, 0.3, 0.4, 0.5)
	}
}
