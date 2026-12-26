package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.PadFixtures.SLIME
import de.xclipsen.ircbridge.automation.travel.PadFixtures.distance
import de.xclipsen.ircbridge.automation.travel.PadFixtures.field
import de.xclipsen.ircbridge.automation.travel.PadFixtures.pad
import de.xclipsen.ircbridge.automation.travel.PadFixtures.path
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import java.util.Random
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The keys near a pad ([PadKeys]) with the walk tests' body on the small worlds of [PadFixtures]. */
class PadKeysTest {
	@Test
	fun `a body that starts beside a pad arrives without touching it`() {
		val grid = field()
		for (speed in listOf(0.1, 0.25, 0.4, 0.5)) for (beside in listOf(0.7, 1.5, 2.5)) for (yaw in listOf(-90.0f, 0.0f, 90.0f, 180.0f)) {
			for (goal in listOf(cell(24, 100, 0), cell(-8, 100, 0), cell(11, 100, 10), cell(11, 100, -10))) {
				val body = WalkBody(grid, 10.0 - beside, 100.0, 0.5, speed)
				body.yaw = yaw
				val end = walk(grid, body, goal)
				assertEquals(End.ARRIVED, end, "at speed $speed from $beside blocks beside it with yaw $yaw to ${BlockPos.of(goal).toShortString()}")
			}
		}
	}

	@Test
	fun `a goal two blocks from a pad is walked to, one right beside it never ends on the pad`() {
		val grid = field()
		for (speed in listOf(0.1, 0.25, 0.4, 0.5)) for (goal in listOf(cell(9, 100, 0), cell(8, 100, 0), cell(13, 100, 1), cell(11, 100, 3))) {
			val body = WalkBody(grid, 24.5, 100.0, 0.5, speed)
			body.yaw = 90.0f
			val end = walk(grid, body, goal)
			val text = "at speed $speed to ${BlockPos.of(goal).toShortString()}"
			// Right beside it a fast body stops up to a block short: each step would carry it onto the pad.
			if (distance(BlockPos.getX(goal) + 0.5, BlockPos.getZ(goal) + 0.5) > 1.0) assertEquals(End.ARRIVED, end, text) else assertTrue(end != End.TOUCHED, text)
			assertTrue(hypot(BlockPos.getX(goal) + 0.5 - body.x, BlockPos.getZ(goal) + 0.5 - body.z) < 1.3, text)
		}
	}

	@Test
	fun `a body thrown towards a pad steers off it`() {
		val grid = field()
		val random = Random(3)
		var touchedWithout = 0
		repeat(600) { run ->
			val far = 0.8 + random.nextDouble() * 1.5
			val x = if (random.nextBoolean()) 10.0 - far else 10.0 + random.nextDouble() * 3.0
			val z = if (x < 10.0) -1.0 + random.nextDouble() * 3.0 else 2.0 + far
			val angle = random.nextDouble() * Math.PI * 2
			// Ground of 0.6 stops a throw of 0.55 blocks per tick after 1.2 blocks; on ice only a body at rest is safe.
			val ice = run % 4 == 0
			val throwSpeed = if (ice) 0.0 else random.nextDouble() * 0.55
			val yaw = random.nextFloat() * 360.0f
			val goal = listOf(cell(24, 100, 0), cell(-8, 100, 0), cell(11, 100, 10), cell(11, 100, -10))[random.nextInt(4)]
			fun body() = WalkBody(grid, x, 100.0, z, listOf(0.25, 0.4, 0.5)[run % 3]).also {
				it.yaw = yaw
				it.vx = throwSpeed * cos(angle)
				it.vz = throwSpeed * sin(angle)
				if (ice) it.friction = 0.98
			}
			assertTrue(walk(grid, body(), goal) != End.TOUCHED, "from $x $z thrown $throwSpeed at $angle, ice $ice")
			if (walk(grid, body(), goal, guarded = false) == End.TOUCHED) touchedWithout++
		}
		assertTrue(touchedWithout > 5, "without the rule only $touchedWithout walks touch it")
	}

	@Test
	fun `the rule only speaks up near a pad`() {
		val guard = PadGuard(listOf(pad()))
		fun keys(x: Double, vx: Double, forward: Int, y: Double = 100.0) = guard.keys(
			field().box(-20, y.toInt() - 1, -20, 9, y.toInt() - 1, 20).also { if (y > 100.0) it.box(10, y.toInt() - 1, -20, 40, y.toInt() - 1, 20) }, body(x, y, 0.5, vx = vx, yaw = -90.0f), PadKeys.Keys(forward, 0, sprint = true),
		)
		assertNull(keys(2.0, 0.6, 1), "eight blocks before it")
		assertNull(keys(7.0, 0.0, 1), "a first step three blocks before it")
		assertEquals(-1, assertNotNull(keys(8.0, 0.6, 1)).forward, "back")
		assertNull(keys(8.0, -0.6, -1), "on its way off")
		assertNull(keys(11.5, 0.0, 1), "on it already")
		assertNull(keys(8.0, 0.6, 1, y = 110.0), "on a floor ten above it")
		assertNull(keys(8.0, 0.6, 1, y = 102.0), "on a floor two above it that covers it")
		// Standing still three and a half blocks before it: a step may go down, a sprinting leap ends on it.
		fun step(jump: Boolean) = guard.keys(field(), body(6.5, 100.0, 0.5, yaw = -90.0f), PadKeys.Keys(1, 0, sprint = true, jump = jump))
		assertNull(step(jump = false))
		assertNotNull(step(jump = true))
	}

	@Test
	fun `a slide off a ledge onto a pad below stops at the edge`() {
		// The ledge ends at x 9 or 7; the patch lies at its foot, 4 to 20 below, past the 3 blocks a pad closes above itself.
		var touchedWithout = 0
		for (depth in listOf(4, 6, 12, 20)) for (speed in listOf(0.1, 0.4, 0.5)) for (gap in listOf(0, 2)) {
			val grid = WalkGrid(60).box(-20, 99, -20, 9 - gap, 99, 20).box(-20, 99 - depth, -20, 40, 99 - depth, 20).box(10, 99 - depth, -1, 12, 99 - depth, 1, SLIME)
			val guard = PadGuard(listOf(pad(dy = -depth)))
			fun run(guarded: Boolean): Boolean {
				val body = WalkBody(grid, 5.0 - gap, 100.0, 0.5, speed)
				body.yaw = -90.0f
				var touched = false
				repeat(120) {
					val wanted = PadKeys.Keys(1, 0, sprint = true)
					press(body, (if (guarded) guard.keys(grid, feet(body), wanted) else null) ?: wanted)
					if (body.y < 104 - depth && distance(body.x, body.z) <= 0.3) touched = true
					// Two blocks further back a slow body falls in front of the patch, which is the steering's business.
					if (guarded && gap == 0) assertEquals(100.0, body.y, "it left the ledge, $depth deep at speed $speed")
				}
				return touched
			}
			assertTrue(!run(guarded = true), "$depth deep at speed $speed, the ledge $gap blocks back")
			if (run(guarded = false)) touchedWithout++
		}
		assertTrue(touchedWithout >= 5, "without the rule only $touchedWithout runs end on it")
	}

	@Test
	fun `away from a pad is never over an edge or into lava`() {
		// The patch on an island of its own with 1 to 3 blocks of floor around it, void or lava beyond.
		val random = Random(5)
		var spoke = 0
		var leftWithout = 0
		repeat(1_500) { run ->
			val rim = 1 + run % 3
			val grid = WalkGrid().box(10 - rim, 99, -1 - rim, 12 + rim, 99, 1 + rim).box(10, 99, -1, 12, 99, 1, SLIME)
			if (run % 2 == 0) for (x in 0..22) for (z in -10..10) if (grid.info(x, 99, z).name == "air") grid.set(x, 98, z).set(x, 99, z, WalkGrid.LAVA)
			val guard = PadGuard(listOf(pad(if (run % 4 < 2) PadKind.EXIT else PadKind.PAD_INSIDE)))
			// Beside the patch on its west side, thrown towards it as fast as the ground can stop within the way there.
			val far = 0.6 + random.nextDouble() * (rim - 0.6)
			val speed = listOf(0.1, 0.25, 0.4, 0.5)[random.nextInt(4)]
			val throwSpeed = random.nextDouble() * ((far - 0.5) / 2.2 + 0.7 * speed)
			val angle = (random.nextDouble() - 0.5) * Math.PI
			val body = WalkBody(grid, 10.0 - far, 100.0, random.nextDouble() * 3.0 - 1.0, speed)
			body.yaw = random.nextFloat() * 360.0f
			body.vx = throwSpeed * cos(angle)
			body.vz = throwSpeed * sin(angle)
			val text = "run $run from ${body.x} ${body.z} thrown $throwSpeed at $angle"
			var sneaking = false
			repeat(30) {
				// The walk stands still, with the sneak the steering puts down near an edge.
				val sneak = !WalkEdges.staysOn(grid, body.x, body.y, body.z, body.vx * 1.3, body.vz * 1.3)
				val keys = guard.keys(grid, feet(body, sneaking = sneaking), PadKeys.Keys(0, 0, sneak = sneak))
				if (keys != null) {
					spoke++
					// The same keys without the edge in mind, as far from the pad as they get.
					if (!WalkEdges.staysOn(grid, body.x, body.y, body.z, body.vx * 2.2 - body.speed * 2.2, body.vz * 2.2)) leftWithout++
				}
				press(body, keys ?: PadKeys.Keys(0, 0, sneak = sneak))
				sneaking = keys?.sneak ?: sneak
				assertTrue(distance(body.x, body.z) > 0.3, "$text touched the pad")
				assertEquals(100.0, body.y, "$text left the island")
			}
		}
		assertTrue(spoke > 200, "it spoke $spoke times")
		assertTrue(leftWithout > 10, "a step straight away left the floor $leftWithout times")
	}

	@Test
	fun `what a body no key can stop meets, best first`() {
		// A way one block wide that ends in the pad; the body runs at its edge, too fast to stop before the pad.
		fun chosen(kind: PadKind, below: WalkGrid.() -> Unit): PadKeys.Keys {
			val grid = WalkGrid(60).box(-10, 99, 0, 9, 99, 0).box(10, 99, 0, 12, 99, 0, SLIME)
			grid.below()
			val pad = TravelPad(pad().island, kind, 10, 99, 0, 12, 99, 0, null, null, "terrain")
			return assertNotNull(PadGuard(listOf(pad)).keys(grid, body(7.8, 100.0, 0.1, vx = 1.4, yaw = -90.0f, speed = 0.5), PadKeys.Keys(1, 0, sprint = true)))
		}
		val floor: WalkGrid.() -> Unit = { box(-20, 96, -20, 40, 96, 20) }
		val lava: WalkGrid.() -> Unit = { box(-20, 95, -20, 40, 95, 20).box(-20, 96, -20, 40, 96, 20, WalkGrid.LAVA) }
		val deep: WalkGrid.() -> Unit = { box(-20, 85, -20, 40, 85, 20) }
		// Left is north for a camera that looks east: off the way.
		val hop = chosen(PadKind.EXIT, floor)
		assertEquals(1, hop.left, "a hop down three blocks rather than an exit")
		assertEquals(false, hop.sneak)
		for (below in listOf(lava, deep)) assertEquals(0, chosen(PadKind.EXIT, below).left, "an exit rather than lava or a deep fall")
		assertEquals(0, chosen(PadKind.PAD_INSIDE, floor).left, "a ride rather than the edge")
	}

	@Test
	fun `the sneak at an edge stays down`() {
		// A way whose north side is an edge, the pad at its end.
		val grid = WalkGrid(60).box(-10, 99, 0, 9, 99, 1).box(10, 99, -1, 12, 99, 1, SLIME)
		val guard = PadGuard(listOf(pad()))
		val keys = assertNotNull(guard.keys(grid, body(9.3, 100.0, 0.1, vx = 0.3, yaw = -90.0f, sneaking = true), PadKeys.Keys(1, 0, sneak = true)))
		assertTrue(keys.sneak)
		// Nothing asked for a sneak, but no key alone keeps it on the ground.
		val thrown = guard.keys(grid, body(8.6, 100.0, 0.2, vx = 0.5, vz = -0.4, yaw = -90.0f, speed = 0.1), PadKeys.Keys(1, 0))
		assertTrue(assertNotNull(thrown).sneak)
	}

	private enum class End { ARRIVED, TOUCHED, UNDER_WAY }

	private fun body(
		x: Double, y: Double, z: Double, vx: Double = 0.0, vz: Double = 0.0, yaw: Float = 0.0f, speed: Double = 0.4, sneaking: Boolean = false,
	) = PadKeys.Body().also {
		it.x = x
		it.y = y
		it.z = z
		it.vx = vx
		it.vz = vz
		it.yaw = yaw
		it.speed = speed
		it.sneaking = sneaking
	}

	/** What the rule reads from a simulated player. */
	private fun feet(body: WalkBody, aim: Float = Float.NaN, sneaking: Boolean = false) = body(
		body.x, body.y, body.z, body.vx, body.vz, body.yaw, body.speed / if (body.sprinting) WalkSteering.SPRINT_FACTOR else 1.0, sneaking,
	).also {
		it.sprinting = body.sprinting
		it.friction = body.friction
		it.vy = body.vy
		it.onGround = body.onGround
		it.aim = aim
	}

	private fun press(body: WalkBody, keys: PadKeys.Keys) = body.tick(keys.forward, keys.left, jump = false, sprint = keys.sprint, sneak = keys.sneak)

	/** The walk of the walker's own follower and steering to [goal]; [guarded]: with [PadGuard.keys]. */
	private fun walk(grid: WalkGrid, body: WalkBody, goal: Long, guarded: Boolean = true): End {
		val guard = PadGuard(listOf(pad()))
		val start = assertNotNull(WalkCells.standingCell(grid, body.x, body.y, body.z))
		val cells = guard.plan(grid, start, goal)
		val path = assertNotNull(path(cells, start, goal))
		val follower = WalkFollower(cells, path)
		val steering = WalkSteering()
		val input = WalkSteering.Body()
		var resting = 0
		repeat(400) {
			val steer = follower.update(body.x, body.y, body.z, body.vx, body.vz, body.onGround, body.friction)
			if (steer.arrived && ++resting > 40) return End.ARRIVED
			val aim = EtherwarpRays.yawOf(steer.lookX - body.x, steer.lookZ - body.z)
			val speed = body.speed / if (body.sprinting) WalkSteering.SPRINT_FACTOR else 1.0
			input.x = body.x
			input.y = body.y
			input.z = body.z
			input.vx = body.vx
			input.vz = body.vz
			input.onGround = body.onGround
			input.friction = body.friction
			input.speed = speed
			input.yaw = body.yaw
			input.yawSpeed = body.yawSpeed
			input.targetYaw = aim
			steering.update(grid, steer, input, release = steer.arrived)
			val wanted = PadKeys.Keys(steering.forward, steering.left, steering.sprint, steering.sneak, steering.jump)
			val keys = if (guarded) guard.keys(grid, feet(body, aim), wanted) else null
			body.turn(aim, 12.0)
			if (keys != null) press(body, keys) else body.tick(steering.forward, steering.left, steering.jump, steering.sprint, steering.sneak)
			if (distance(body.x, body.z) <= 0.3) return End.TOUCHED
		}
		return End.UNDER_WAY
	}
}
