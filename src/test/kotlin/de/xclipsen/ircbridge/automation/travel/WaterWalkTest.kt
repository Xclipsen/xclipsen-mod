package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LiquidBlock
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Whole walks into, through and out of water, with the walker's own search, follower and keys on the game's body ([BlockBody]). */
class WaterWalkTest {
	init {
		BlockWorld.boot()
	}

	private val stone = Blocks.STONE.defaultBlockState()
	private val water = Blocks.WATER.defaultBlockState()
	private val air = Blocks.AIR.defaultBlockState()

	private class Walk(val ticks: Int, val planned: Double, val wet: Int, val highest: Double, val sneaked: Int, val trace: String)

	private class Player(val speed: Double, val step: Double = 1.2) {
		val name = "Speed ${(speed * 1000).toInt()}, step $step"
	}

	private val players = listOf(Player(0.1), Player(0.1, 0.6), Player(0.2), Player(0.4), Player(0.5))

	/** A river 6 wide and [depth] deep between two banks with their tops at y 100. */
	private fun river(depth: Int = 3, width: Int = 6): BlockWorld =
		BlockWorld().box(-25, 85, -12, 40, 99, 12, stone).box(0, 100 - depth, -12, width - 1, 99, 12, water)

	/** The walk of a body at [from] to cell [goal]; it fails when it does not arrive, or when the net ([WalkRescue]) would take it for stuck. */
	private fun walk(world: BlockWorld, player: Player, from: DoubleArray, goal: Long, yaw: Float = -90f, motion: Double = 0.0, safeFall: Double = 3.0): Walk {
		val physics = WalkPhysics(stepHeight = player.step, speed = player.speed, safeFallDistance = safeFall)
		val liquid = LiquidPhysics(player.speed)
		val body = BlockBody(world, from[0], from[1], from[2], player.speed, player.step).apply { this.yaw = yaw; vx = motion }
		val start = assertNotNull(LiquidCells.standingCell(world.cells, body.x, body.y, body.z), "nothing at ${from.toList()}")
		val search = WalkSearch(world.cells, start, goal, physics = physics, water = WaterWay(liquid))
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		val path = WalkPath.smooth(world.cells, search.partialPath()!!)
		val follower = WalkFollower(world.cells, path, physics = physics)
		val steering = WalkSteering(world.cells, Random(1))
		val swimming = WaterSteering(world.cells)
		val net = WalkRescue()
		var goes = false
		val input = WalkSteering.Body()
		var groundY = body.y
		var aim = yaw
		var yawSpeed = 0.0
		var wet = 0
		var sneaked = 0
		var highest = 0.0
		val trace = StringBuilder("${path.cells.map { "${BlockPos.getX(it)},${BlockPos.getY(it)},${BlockPos.getZ(it)}" }} ${(1 until path.waypoints.size).map(path::segmentKind)}\n")
		for (tick in 1..900) {
			assertTrue(!body.onGround || groundY - body.y < maxOf(4.0, safeFall) || body.waterHeight > 0.0, "${player.name}: beside the water\n$trace")
			if (body.onGround || body.waterHeight > 0.0) groundY = body.y
			input.x = body.x; input.y = body.y; input.z = body.z
			input.vx = body.vx; input.vy = body.vy; input.vz = body.vz
			input.onGround = body.onGround
			input.fallen = (groundY - body.y).coerceAtLeast(0.0)
			input.sprinting = body.sprinting
			input.stopsSprint = body.pushes && !body.grazes
			input.friction = body.friction
			input.stepHeight = body.stepHeight
			input.physics = physics
			input.water = body.waterHeight; input.eyesUnder = body.eyesInWater; input.swimming = body.swimming
			input.yaw = body.yaw; input.yawSpeed = yawSpeed; input.targetYaw = aim
			val afloat = swimming.look(input)
			val steer = follower.update(body.x, body.y, body.z, body.vx, body.vz, body.onGround, body.friction)
			trace.append("%d %.2f,%.2f,%.2f v %.2f water %.2f seg %d/%d yaw %.0f aim %.0f".format(tick, body.x, body.y, body.z, hypot(body.vx, body.vz), body.waterHeight, follower.segment, path.waypoints.size - 1, body.yaw, aim))
			// [Traveler] plans anew where the way does not lead through the water the body is in: only where it is far beside it.
			assertTrue(!afloat || body.waterHeight <= 0.0 || steer.arrived || steer.offPath > 2.0 || steer.water > 0.0 || follower.throughWater(body.x, body.y, body.z), "${player.name}: no way on from the water\n$trace")
			if (steer.arrived) return Walk(tick, search.costOf(goal) / physics.runSpeed, wet, highest, sneaked, trace.toString())
			val turns = abs(Mth.wrapDegrees(aim - body.yaw)) > Traveler.TURNING || (if (afloat) swimming.waits else steering.waits)
			if (net.stands(steer.progress, body.y, keys = goes, turns = turns, sneaks = steering.sneak, floats = afloat)) {
				throw AssertionError("${player.name}: a stall for the net\n" + trace.lines().let { it.take(3) + it.takeLast(60) }.joinToString("\n"))
			}
			if (body.waterHeight > 0.0) wet++
			highest = maxOf(highest, body.y)
			if (hypot(steer.lookX - body.x, steer.lookZ - body.z) > 1.2) aim = EtherwarpRays.yawOf(steer.lookX - body.x, steer.lookZ - body.z)
			input.targetYaw = aim
			repeat(10) {
				val error = Mth.wrapDegrees(aim - body.yaw).toDouble()
				yawSpeed = (yawSpeed + (144.0 * error - 24.0 * yawSpeed) * 0.005).coerceIn(-900.0, 900.0)
				body.yaw += (yawSpeed * 0.005).toFloat()
			}
			if (afloat) {
				swimming.update(steer, input, liquid)
				if (!swimming.pitch.isNaN()) body.pitch = swimming.pitch
				goes = !swimming.waits
				trace.append(" S ${swimming.forward}${swimming.left}${if (swimming.jump) "J" else "-"}${if (swimming.sprint) "R" else "-"}\n")
				body.tick(swimming.forward, swimming.left, swimming.jump, swimming.sprint)
			} else {
				steering.update(steer, input)
				if (steering.sneak) sneaked++
				goes = steering.forward != 0 || steering.left != 0 || steering.jump
				trace.append(" G ${steering.forward}${steering.left}${if (steering.jump) "J" else ""}${if (steering.sprint) "R" else ""}${if (steering.sneak) "N" else ""}\n")
				body.tick(steering.forward, steering.left, steering.jump, steering.sprint, steering.sneak)
			}
		}
		throw AssertionError("${player.name}: not there\n" + trace.lines().let { it.take(3) + it.takeLast(60) }.joinToString("\n"))
	}

	private fun at(x: Double, y: Double = 100.0, z: Double = 0.5) = doubleArrayOf(x, y, z)

	@Test
	fun `across a river from a run and out on the other side`() {
		for (player in players) for (depth in 1..3) {
			val way = walk(river(depth), player, at(-6.5), BlockPos.asLong(12, 100, 0))
			assertTrue(way.ticks < way.planned * 1.15 + 12, "${player.name}, $depth deep: ${way.ticks} ticks, planned ${way.planned}\n${way.trace}")
			assertTrue(way.highest < 101.3 && way.sneaked == 0, "${player.name}, $depth deep: ${way.highest}, sneaked ${way.sneaked}\n${way.trace}")
		}
	}

	@Test
	fun `out of the water it fell into, whichever way it looks`() {
		for (player in players) for (depth in listOf(1, 3, 8)) for (yaw in listOf(-90f, 0f, 90f, 180f)) {
			val way = walk(river(depth), player, at(3.0, 100.0 - depth), BlockPos.asLong(12, 100, 6), yaw)
			assertTrue(way.ticks < way.planned + 45 + depth * 6, "${player.name}, $depth deep, yaw $yaw: ${way.ticks} ticks, planned ${way.planned}\n${way.trace}")
		}
	}

	@Test
	fun `a long way is swum`() {
		for (player in players) {
			val way = walk(river(4, width = 30), player, at(-6.5), BlockPos.asLong(33, 100, 0))
			assertTrue(way.ticks < way.planned * 1.15 + 12, "${player.name}: ${way.ticks} ticks, planned ${way.planned}\n${way.trace}")
		}
	}

	@Test
	fun `off a cliff into the water below`() {
		for (player in players) for (depth in 1..2) for (pool in listOf(3, 25)) {
			// Beside a pool only a few blocks wide there is stone.
			val world = BlockWorld().box(-25, 40, -12, -1, 99, 12, stone).box(0, 40, -12, 40, 99 - depth, 12, stone).box(0, 97 - depth, -1, pool, 99 - depth, 1, water)
			val way = walk(world, player, at(-8.5), BlockPos.asLong(30, 100 - depth, 0))
			assertTrue(way.ticks < way.planned * 1.25 + 15, "${player.name}, $depth down, pool $pool: ${way.ticks} ticks, planned ${way.planned}\n${way.trace}")
			assertEquals(0, way.sneaked, way.trace)
		}
	}

	@Test
	fun `off a cliff into deep water and out on the other side, higher than the water`() {
		for (player in players) for (down in listOf(2, 5, 12)) {
			val top = 100 - down
			val world = BlockWorld().box(-25, 60, -12, -1, 99, 12, stone).box(0, 60, -12, 40, top - 1, 12, stone).box(0, top - 6, -12, 5, top - 1, 12, water)
				.box(6, top, -12, 40, top, 12, Blocks.STONE_SLAB.defaultBlockState())
			walk(world, player, at(-8.5), BlockPos.asLong(12, top + 1, 0), safeFall = 53.0)
		}
	}

	@Test
	fun `down onto a dry rim beside water it just walks`() {
		for (player in players) for (rim in 1..2) {
			val world = BlockWorld().box(-25, 85, -12, 40, 97, 12, stone).box(-25, 98, -12, -1, 99, 12, stone).box(rim, 95, -12, 5, 97, 12, water)
			val way = walk(world, player, at(-8.5), BlockPos.asLong(12, 98, 0))
			assertEquals(0, way.sneaked, "${player.name}, rim $rim\n${way.trace}")
			assertTrue(way.ticks < way.planned * 1.25 + 15, "${player.name}, rim $rim: ${way.ticks} ticks, planned ${way.planned}\n${way.trace}")
		}
	}

	@Test
	fun `out of a stream over its waterfall into the pool below, and off its edge onto the ground`() {
		for (player in players) for (down in listOf(2, 5, 12)) for (pool in listOf(true, false)) {
			val top = 100 - down
			val world = BlockWorld().box(-25, 60, -12, -1, 99, 12, stone).box(0, 60, -12, 40, top - 1, 12, stone).box(-25, 99, -2, -1, 99, 2, water)
				.box(-25, 100, 3, -1, 103, 3, stone).box(-25, 100, -3, -1, 103, -3, stone)
			if (pool) world.box(0, top - 4, -4, 6, top - 1, 4, water).box(0, top, -2, 0, 99, 2, water.setValue(LiquidBlock.LEVEL, 8))
			walk(world, player, doubleArrayOf(-8.5, 99.5, 0.5), BlockPos.asLong(12, top, 0), safeFall = 53.0)
		}
	}

	@Test
	fun `against a current it gets on slowly`() {
		for (player in players) for (depth in 1..3) {
			val world = river(depth, width = 7)
			for (x in 0..6) world.box(x, 99, -12, x, 99, 12, water.setValue(LiquidBlock.LEVEL, 7 - x))
			walk(world, player, at(-6.5), BlockPos.asLong(12, 100, 0))
		}
	}

	@Test
	fun `along the water it stays dry`() {
		for (player in players) {
			val world = river(3).box(0, 97, 6, 5, 99, 12, stone)
			val way = walk(world, player, at(-10.5, z = 4.5), BlockPos.asLong(14, 100, 4))
			if (player.speed > 0.1) assertEquals(0, way.wet, "${player.name}\n${way.trace}")
		}
	}

	@Test
	fun `a way may end in the water`() {
		for (player in players) for (depth in 1..3) {
			val way = walk(river(depth, width = 12), player, at(-6.5), BlockPos.asLong(6, 99, 2))
			assertTrue(way.ticks < way.planned * 1.15 + 20, "${player.name}, $depth deep: ${way.ticks} ticks, planned ${way.planned}\n${way.trace}")
		}
	}

	@Test
	fun `an end in the water right below an edge needs no careful step`() {
		for (player in players) for (down in listOf(1, 2, 5, 12)) for (depth in listOf(1, 3)) for (off in 0..1) for (from in listOf(-4.5, -0.6)) {
			val top = 100 - down
			val world = BlockWorld().box(-25, 60, -12, -1, 99, 12, stone).box(0, 60, -12, 40, top - 1, 12, stone).box(0, top - depth, -12, 5, top - 1, 12, water)
			val way = walk(world, player, at(from), BlockPos.asLong(off, top - 1, 0), safeFall = 53.0)
			assertEquals(0, way.sneaked, "${player.name}, $down down, $depth deep, $off off the edge, from $from\n${way.trace}")
			assertTrue(way.ticks < way.planned * 1.5 + 30, "${player.name}, $down down, $depth deep, $off off the edge, from $from: ${way.ticks} ticks, planned ${way.planned}\n${way.trace}")
		}
	}

	@Test
	fun `with its back to an end in the water close by it does not wait for the camera`() {
		for (player in players) for (depth in 1..3) for (yaw in listOf(-90f, 0f, 90f, 180f)) for (off in listOf(0.55, 0.7, 1.1)) {
			val way = walk(river(depth, width = 12), player, at(6.5 + off, 99.2, 2.5), BlockPos.asLong(6, 99, 2), yaw)
			assertTrue(way.ticks < 30, "${player.name}, $depth deep, yaw $yaw, $off away: ${way.ticks} ticks\n${way.trace}")
		}
	}

	@Test
	fun `beside an end it fell to the keys go there although the height of the drop is left`() {
		val world = river(5, width = 12)
		val end = WalkFollower.Steer().apply { targetX = 6.5; targetZ = 0.5; lookX = 6.5; lookZ = 0.5; remaining = 3.2; water = 3.2; bank = 0.6 }
		// The camera looks along +z, the end is to its right.
		val body = WalkSteering.Body().apply { x = 7.05; y = 99.2; z = 0.3; water = 0.8; stepHeight = 1.2; yaw = 0f; targetYaw = 0f }
		val steering = WaterSteering(world.cells)
		assertTrue(steering.look(body))
		steering.update(end, body, LiquidPhysics(0.1))
		assertEquals(-1, steering.left, "forward ${steering.forward}")
	}

	@Test
	fun `where the camera looks aside of the way for good the other keys go on`() {
		val steering = WaterSteering(river(5, width = 12).cells)
		// The way goes on behind the body, the camera looks at a point beside it that is too near to turn for, or has come round to one.
		for ((x, targetYaw, forward) in listOf(Triple(7.05, 0f, -1), Triple(9.5, 0f, -1), Triple(9.5, 90f, 0))) {
			val steer = WalkFollower.Steer().apply { targetX = 7.05; targetZ = -1.2; lookX = x; lookZ = 0.5 }
			val body = WalkSteering.Body().apply { this.x = 7.05; y = 99.2; z = 0.3; water = 0.8; stepHeight = 1.2; yaw = 0f; this.targetYaw = targetYaw }
			assertTrue(steering.look(body))
			steering.update(steer, body, LiquidPhysics(0.1))
			assertEquals(forward, steering.forward, "look at $x, turning to $targetYaw")
			assertEquals(forward == 0, steering.waits)
		}
	}

	@Test
	fun `a quarter block away a key goes there whatever the camera looks at`() {
		val steering = WaterSteering(river(5, width = 12).cells)
		for (yaw in -180 until 180 step 5) {
			val steer = WalkFollower.Steer().apply { targetX = 7.5; targetZ = 0.5; lookX = 7.5; lookZ = 0.5 }
			val body = WalkSteering.Body().apply { x = 7.25; y = 99.2; z = 0.5; water = 0.8; stepHeight = 1.2; this.yaw = yaw.toFloat(); targetYaw = yaw.toFloat() }
			assertTrue(steering.look(body))
			steering.update(steer, body, LiquidPhysics(0.1))
			assertTrue(TravelKeys.keyPush(body.yaw, steering.forward, steering.left, 1.0)[0] > 0.9, "yaw $yaw")
		}
	}

	@Test
	fun `past a lily pad it swam under it does not go back for it`() {
		val world = BlockWorld().box(-5, 90, -5, 20, 100, 5, stone).box(0, 97, 0, 10, 99, 0, water).box(0, 100, 0, 10, 100, 0, Blocks.AIR.defaultBlockState())
			.set(4, 100, 0, Blocks.LILY_PAD.defaultBlockState())
		val search = WalkSearch(world.cells, BlockPos.asLong(2, 99, 0), BlockPos.asLong(8, 99, 0), water = WaterWay(LiquidPhysics(0.1)))
		search.runAll()
		val path = WalkPath.smooth(world.cells, assertNotNull(search.partialPath()))
		assertTrue(BlockPos.asLong(4, 100, 0) in path.cells.toList(), "over the pad: ${path.cells.map { BlockPos.of(it) }}")
		val follower = WalkFollower(world.cells, path, 5.0)
		assertTrue(follower.update(2.5, 99.3, 0.5, 0.0, 0.0, false).targetX > 2.5)
		assertTrue(follower.update(5.5, 98.6, 0.5, 0.0, 0.0, false).targetX > 5.6)
	}

	@Test
	fun `fallen into the last water cell past the first one it is there`() {
		// The way goes in beside the shore and along it; the run went straight on over the shore to the same cell.
		val world = BlockWorld().box(-5, 90, -5, 9, 99, 9, stone).box(1, 97, 0, 1, 99, 2, water).box(0, 97, 3, 1, 99, 3, water)
		val cells = longArrayOf(BlockPos.asLong(0, 100, 0), BlockPos.asLong(1, 99, 0), BlockPos.asLong(1, 99, 1), BlockPos.asLong(1, 99, 2), BlockPos.asLong(0, 99, 3))
		val path = WalkPath.smooth(world.cells, WalkPath.Raw(cells, ByteArray(5) { if (it == 0) WalkCells.WALK.toByte() else LiquidCells.SWIM.toByte() }, 4.4, 1.2))
		val follower = WalkFollower(world.cells, path, 5.0)
		follower.update(0.6, 100.0, 1.5, 0.0, 0.5, true)
		follower.update(0.6, 99.4, 3.3, 0.0, 0.1, false)
		assertTrue(follower.update(0.6, 99.3, 3.4, 0.0, 0.1, false).arrived, "at waypoint ${follower.segment} of ${path.waypoints.toList()}")
	}

	@Test
	fun `a way of one cell leads through no water`() {
		val world = river()
		val search = WalkSearch(world.cells, BlockPos.asLong(-2, 100, 0), BlockPos.asLong(-2, 100, 0))
		search.runAll()
		val follower = WalkFollower(world.cells, WalkPath.smooth(world.cells, assertNotNull(search.partialPath())))
		assertFalse(follower.throughWater(0.5, 99.4, 0.5))
	}
}
