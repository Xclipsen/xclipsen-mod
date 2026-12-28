package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkClimb.Climb
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LadderBlock
import net.minecraft.world.level.block.TrapDoorBlock
import net.minecraft.world.level.block.VineBlock
import net.minecraft.world.level.block.state.BlockState
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Climbs for the plan ([WalkClimb]) and the keys over them ([ClimbDrive]), driven by a [BlockBody] on the game's own shapes.
 *
 * The world of [BlockClimbTest]: a wall from x 1 eastwards with a platform on top, the climbable block on its west face in x 0.
 */
class WalkClimbTest {
	init {
		BlockWorld.boot()
	}

	private val stone = Blocks.STONE.defaultBlockState()
	private val air = Blocks.AIR.defaultBlockState()
	private val ladder = ladder(Direction.WEST)
	private val vine = Blocks.VINE.defaultBlockState().setValue(VineBlock.EAST, true)

	private fun ladder(facing: Direction): BlockState = Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, facing)

	private fun hatch(facing: Direction, open: Boolean): BlockState =
		Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.FACING, facing).setValue(TrapDoorBlock.OPEN, open)

	private fun wall(state: BlockState, high: Int = HIGH, from: Int = 0, to: Int = high - 1): BlockWorld = BlockWorld()
		.box(1, FLOOR, -3, 6, FLOOR + high - 1, 3, stone).box(-8, FLOOR - 1, -3, 6, FLOOR - 1, 3, stone)
		.box(0, FLOOR + from, 0, 0, FLOOR + to, 0, state)

	/** A hole of 1 by 1 in a block of stone, a room of two by one at its foot to the west. */
	private fun shaft(state: BlockState): BlockWorld = BlockWorld().box(-6, FLOOR - 1, -4, 6, TOP - 1, 4, stone).box(0, FLOOR, 0, 0, TOP - 1, 0, state)
		.box(-4, FLOOR, 0, -1, FLOOR + 1, 0, air)

	private fun cell(x: Int, y: Int, z: Int = 0): Long = BlockPos.asLong(x, y, z)

	private fun physics(step: Double = AUTOSTEP, safeFall: Double = 3.0, gravity: Double = WalkPhysics.VANILLA_GRAVITY, speed: Double = 0.4) =
		WalkPhysics(stepHeight = step, safeFallDistance = safeFall, gravity = gravity, speed = speed)

	private fun climbs(world: BlockWorld, from: Long, speed: Double = 0.4, physics: WalkPhysics = physics(speed = speed)): Map<Long, Climb> {
		val found = LinkedHashMap<Long, Climb>()
		WalkClimb(world.cells, physics).from(BlockPos.getX(from), BlockPos.getY(from), BlockPos.getZ(from)) { climb, price ->
			assertEquals(from, climb.from)
			assertEquals(climb.ticks * physics.runSpeed, price, 1.0E-6)
			assertTrue(WalkCells.standable(world.cells, climb.to))
			assertNull(found.put(climb.to, climb), "twice to ${climb.toY}")
		}
		return found
	}

	/** Where the transmissions along [climb] land the feet, one after the other from its start, with the camera at [yaw]; [cells]: the world they read. */
	private fun warpsAlong(world: BlockWorld, climb: Climb, yaw: Float, range: Double = 12.0, cells: WarpCells = world.cells): List<Int> {
		val warps = ClimbWarps(cells, climb)
		val landings = ArrayList<Int>()
		var hop = warps.first(yaw, range)
		while (hop != null) {
			assertEquals(cell(climb.x, BlockPos.getY(hop.landing), climb.z), hop.landing)
			assertTrue(warps.takes(hop.landing))
			assertTrue(90.0 - abs(hop.pitch) > 0.5, "right over the head: ${hop.pitch}")
			val y = BlockPos.getY(hop.landing)
			assertTrue(y == climb.toY && (climb.endsOverWall || !climb.isUp) || WalkClimb.climbs(world.cells, climb.x, y, climb.z), "nothing holds the feet at $y")
			assertTrue(landings.isEmpty() || climb.isUp == y > landings.last())
			landings += y
			hop = warps.find(climb.x + 0.5, y.toDouble(), climb.z + 0.5, yaw, range)
		}
		return landings
	}

	private val foot = cell(-1, FLOOR)
	private val top = cell(1, TOP)

	// ── By transmission ─────────────────────────────────────────────────

	@Test
	fun `transmissions along a ladder land on its rungs and never past its end`() {
		val high = 30
		val world = wall(ladder, high)
		val up = checkNotNull(climbs(world, foot)[cell(1, FLOOR + high)])
		val landings = warpsAlong(world, up, -90.0f)
		assertEquals(3, landings.size, "$landings")
		assertTrue(landings.last() in FLOOR + high - 3..FLOOR + high, "$landings")
		val down = checkNotNull(climbs(world, cell(1, FLOOR + high))[foot])
		assertTrue(warpsAlong(world, down, 90.0f).let { it.size == 3 && it.last() in FLOOR..FLOOR + 3 }, "${warpsAlong(world, down, 90.0f)}")
	}

	@Test
	fun `near a pad transmissions land only on the rungs the way itself opens`() {
		val high = 30
		val world = wall(ladder, high)
		val pads = PadGuard(listOf(TravelPad(IslandType.HUB, PadKind.EXIT, 2, FLOOR + high - 1, 0, 2, FLOOR + high - 1, 0, IslandType.THE_PARK, null, "test")))
		val up = checkNotNull(climbs(world, foot)[cell(1, FLOOR + high)])
		assertTrue(warpsAlong(world, up, -90.0f).any { pads.closed(0, it, 0) })
		val landings = warpsAlong(world, up, -90.0f, cells = pads.along(world.cells))
		assertTrue(landings.size >= 2 && landings.none { pads.closed(0, it, 0) }, "$landings")
		assertEquals(warpsAlong(world, up, -90.0f), warpsAlong(world, up, -90.0f, cells = pads.along(world.cells, longArrayOf(up.from, up.to))))
	}

	@Test
	fun `down a ladder that ends over the floor they stay on the rungs or go to the floor`() {
		val world = wall(ladder, 20, from = 2)
		val down = climbs(world, cell(1, FLOOR + 20)).values.single { BlockPos.getX(it.to) == 0 }
		assertTrue(warpsAlong(world, down, 90.0f).isNotEmpty())
	}

	@Test
	fun `a transmission makes a climb cheaper and a narrow shaft possible for fast feet`() {
		val world = wall(ladder, 20)
		fun price(world: BlockWorld, from: Long, to: Long, warps: ClimbWarps.Gear?, speed: Double = 0.4): Double? {
			var found: Double? = null
			val physics = physics(speed = speed)
			WalkClimb(world.cells, physics, warps).from(BlockPos.getX(from), BlockPos.getY(from), BlockPos.getZ(from)) { climb, price -> if (climb.to == to) found = price / physics.runSpeed }
			return found
		}
		val gear = ClimbWarps.Gear(12.0, 9.0, 60)
		val top = cell(1, FLOOR + 20)
		assertEquals(180.0, price(world, foot, top, null)!!, 1.0E-6)
		assertTrue(price(world, foot, top, gear)!! < 50.0)
		assertEquals(180.0, price(world, foot, top, ClimbWarps.Gear(12.0, 9.0, 0))!!, 1.0E-6)
		assertTrue(price(world, top, foot, gear)!! < 50.0)
		val shaft = shaft(ladder)
		assertNull(price(shaft, cell(-1, TOP), foot, null))
		assertNotNull(price(shaft, cell(-1, TOP), foot, gear))
	}

	@Test
	fun `no etherwarp needs a ray past a ladder`() {
		val lane = BlockWorld().box(0, FLOOR - 1, 0, 14, FLOOR - 1, 0, stone).box(0, FLOOR, -1, 14, FLOOR + 3, -1, stone).box(0, FLOOR, 1, 14, FLOOR + 3, 1, stone)
		val eye = FLOOR + EtherwarpRays.SNEAK_EYE_HEIGHT
		val target = cell(9, FLOOR - 1)
		assertTrue(EtherwarpHops.shows(lane.cells, 0.5, eye, 0.5, target, 57.0))
		lane.box(4, FLOOR, 0, 4, FLOOR + 3, 0, ladder(Direction.SOUTH))
		assertFalse(EtherwarpHops.shows(lane.cells, 0.5, eye, 0.5, target, 57.0))
	}

	@Test
	fun `a warp in place of a climb is marked, one along the floor is not`() {
		val world = wall(ladder).box(1, TOP - 1, -3, 30, TOP - 1, 3, stone)
		val search = WalkSearch(world.cells, cell(-4, FLOOR), cell(20, TOP), physics = physics(), climbs = WalkClimb(world.cells, physics()))
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		val path = WalkPath.smooth(world.cells, checkNotNull(search.partialPath()))
		assertTrue(path.movesBetween(0, path.ownAt))
		assertFalse(path.movesBetween(0, path.ownAt - 1))
		assertFalse(path.movesBetween(path.ownAt, path.cells.size - 1))
		val along = checkNotNull(EtherwarpHops.find(world.cells, 1.5, TOP + EtherwarpRays.SNEAK_EYE_HEIGHT, 0.5, path, path.ownAt, 57.0, 8.0))
		assertFalse(along.replaces)
		// From the air in front of the wall it sees over its edge.
		val up = checkNotNull(EtherwarpHops.find(world.cells, -3.5, TOP + 2.0, 0.5, path, 0, 57.0, 8.0))
		assertTrue(up.replaces)
		assertTrue(checkNotNull(ClimbWarps(world.cells, climbs(world, foot).values.first()).first(-90.0f, 12.0)).replaces)
	}

	// ── The plan ────────────────────────────────────────────────────────

	@Test
	fun `a warp over water behind a climb counts from the top of the climb`() {
		val world = wall(ladder).box(7, FLOOR, -3, 40, TOP - 1, 3, stone).box(8, TOP - 2, -3, 15, TOP - 1, 3, Blocks.WATER.defaultBlockState())
		val physics = physics()
		val pace = HopScan.Pace(Traveler.WALK_SLACK_FACTOR / physics.runSpeed, 12.0, 7.5, LiquidPhysics(0.4))
		val water = WaterWay(LiquidPhysics(0.4), WaterWay.Warps(WarpGear(slot = 0, range = 57.0), pace))
		val search = WalkSearch(world.cells, foot, cell(30, TOP), physics = physics, climbs = WalkClimb(world.cells, physics), water = water)
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		val path = WalkPath.smooth(world.cells, checkNotNull(search.partialPath()))
		assertEquals(WalkClimb.CLIMB, path.kindAt(path.ownAt))
		assertEquals(8, path.cells.count { LiquidCells.wet(world.cells, it) })
		assertFalse(water.again(world.cells, path))
	}

	@Test
	fun `the price for warps chooses between known ways, not against the unknown world`() {
		// A ladder up the wall, and 60 blocks behind the feet nothing is loaded any more.
		val physics = physics()
		fun plan(world: BlockWorld, leaps: Boolean = false): WalkSearch {
			val known = WarpCells { x, y, z -> if (x < -60) WarpBlocks.UNKNOWN_INFO else world.cells.info(x, y, z) }
			return WalkSearch(
				known, foot, top, physics = physics, climbs = WalkClimb(known, physics), leaps = if (leaps) WalkLeap(known, physics) else null, moveCost = 3.0,
			).also { it.runAll() }
		}
		fun hall() = wall(ladder).box(-70, FLOOR - 1, -3, -9, FLOOR - 1, 3, stone)
		for (leaps in listOf(false, true)) {
			val up = plan(hall(), leaps)
			assertEquals(WalkSearch.Status.FOUND, up.status, "leaps $leaps")
			assertEquals(listOf(foot, top), assertNotNull(up.partialPath()).cells.toList())
			assertTrue(checkNotNull(up.partialPath()).cost > 60 + 61 * WalkSearch.BEYOND_COST, "dearer than the way to the border and on from there")
		}
		// Stairs beside the wall that take longer than the ladder, but not three times as long.
		val stairs = hall()
		for (up in 0 until HIGH) stairs.box(-45 + up, FLOOR, -3, 0, FLOOR + up, -3, stone)
		val round = plan(stairs)
		assertEquals(WalkSearch.Status.FOUND, round.status)
		assertTrue(checkNotNull(round.partialPath()).kinds.none { it.toInt() == WalkClimb.CLIMB }, "climbs for ${checkNotNull(round.partialPath()).cost}")
		assertTrue(checkNotNull(round.partialPath()).cost > climbs(stairs, foot).getValue(top).ticks * physics.runSpeed, "the ladder is quicker")
	}

	@Test
	fun `one climb up and one down for a ladder or vines of every height`() {
		for (state in listOf(ladder, vine)) for (high in 2..30) {
			val world = wall(state, high)
			val start = if (state === vine) cell(0, FLOOR) else foot
			val up = assertNotNull(climbs(world, start)[cell(1, FLOOR + high)], "$state $high")
			assertEquals(10.0 + 8.5 * high, up.ticks, 1.0E-9)
			val down = climbs(world, cell(1, FLOOR + high))
			assertEquals(if (state === vine) setOf(start) else setOf(foot, cell(0, FLOOR, -1), cell(0, FLOOR, 1)), down.keys, "$state $high")
			assertEquals(25.0 + 6.7 * high, down.getValue(start).ticks, 1.0E-9)
		}
	}

	@Test
	fun `a gap ends it, and the upper end`() {
		assertNull(climbs(wall(ladder).set(0, FLOOR + 5, 0, air), foot)[top])
		assertNull(climbs(wall(vine).set(0, FLOOR + 5, 0, air), cell(0, FLOOR))[top])
		// Vines over a bare spot of the wall.
		assertNull(climbs(wall(vine).set(1, FLOOR + 5, 0, air), cell(0, FLOOR))[top])
		assertNotNull(climbs(wall(ladder).set(1, FLOOR + 5, 0, air), foot)[top])
		// One block short: from a ladder's upper edge with Autostep, never from vines.
		assertNotNull(climbs(wall(ladder, to = HIGH - 2), foot)[top])
		assertNull(climbs(wall(ladder, to = HIGH - 2), foot, physics = physics(step = 0.6))[top])
		assertNull(climbs(wall(ladder, to = HIGH - 3), foot)[top])
		assertNull(climbs(wall(vine, to = HIGH - 2), cell(0, FLOOR))[top])
		// No room for the body over it, or for the head on the platform.
		assertNull(climbs(wall(ladder).set(0, TOP + 1, 0, stone), foot)[top])
		assertNull(climbs(wall(ladder).set(1, TOP + 1, 0, stone), foot)[top])
		// Under water.
		assertNull(climbs(wall(ladder).set(0, FLOOR + 5, 0, Blocks.WATER.defaultBlockState()), foot)[top])
	}

	@Test
	fun `an open trapdoor on the same wall goes on, another or a closed one ends it`() {
		fun topped(state: BlockState) = climbs(wall(ladder).set(0, TOP - 1, 0, state), foot, physics = physics(step = 0.6))[top]
		assertNotNull(topped(hatch(Direction.WEST, true)))
		assertNull(topped(hatch(Direction.NORTH, true)))
		assertNull(topped(hatch(Direction.WEST, false)))
	}

	@Test
	fun `a ladder that starts one block up takes a jump that high`() {
		val world = wall(ladder, from = 1)
		assertNotNull(climbs(world, foot)[top])
		assertNull(climbs(world, foot, physics = physics(gravity = 0.12))[top], "Gravity Talisman")
		assertNull(climbs(wall(ladder, from = 2), foot)[top])
	}

	@Test
	fun `onto and off a floor beside it`() {
		val world = wall(ladder).box(-3, FLOOR + 4, 1, 0, FLOOR + 4, 3, stone)
		val side = cell(0, FLOOR + 5, 1)
		assertEquals(setOf(side, top), climbs(world, foot).keys)
		assertEquals(setOf(top, foot, cell(0, FLOOR, -1), cell(0, FLOOR, 1)), climbs(world, side).keys)
		assertTrue(side in climbs(world, top))
	}

	@Test
	fun `a fast body does not go down between a ladder and a wall`() {
		for (speed in SPEEDS) {
			for (world in listOf(wall(ladder), wall(vine), shaft(vine))) assertTrue(climbs(world, top, speed).isNotEmpty(), "at $speed")
			for (world in listOf(shaft(ladder), shaft(ladder(Direction.NORTH)))) for (start in listOf(top, cell(-1, TOP), cell(0, TOP, 1))) {
				assertEquals(speed <= 0.3, climbs(world, start, speed).isNotEmpty(), "at $speed from ${Traveler.short(start)}")
			}
		}
	}

	// ── The keys ────────────────────────────────────────────────────────

	private class Run(val body: BlockBody, val drive: ClimbDrive, val ticks: Int, val widest: Double, val changes: Int)

	/** Drives [body] over [climb]; the camera follows the drive's look with [turn] degrees a tick and [jitter] beside it. */
	private fun drive(
		world: BlockWorld, climb: Climb, body: BlockBody, seed: Long, jitter: Float = 0.0f, turn: Float = 25.0f, each: (BlockBody, ClimbDrive) -> Unit = { _, _ -> },
	): Run {
		val random = Random(seed)
		val drive = ClimbDrive(world.cells, climb, physics(step = body.stepHeight, speed = body.speed), random)
		var camera = body.yaw
		var ticks = 0
		var widest = 0.0
		var changes = 0
		var side = 0
		while (ticks++ < 1200) {
			val left = net.minecraft.util.Mth.wrapDegrees(drive.yaw - camera)
			camera += left.coerceIn(-turn, turn)
			body.yaw = camera + (random.nextFloat() * 2 - 1) * jitter
			val phase = drive.tick(body.x, body.y, body.z, body.vx, body.vy, body.vz, body.yaw, body.onGround, body.friction)
			if (phase == ClimbDrive.Phase.DONE || phase == ClimbDrive.Phase.FAILED) break
			if (drive.left != side) changes++
			side = drive.left
			val y = body.y
			body.tick(drive.forward, drive.left, drive.jump, false, drive.sneak)
			if (climb.isUp && phase == ClimbDrive.Phase.CLIMB && climb.wall < 2) widest = maxOf(widest, abs(body.z - climb.z - 0.5))
			assertTrue(y - body.y < 0.45 || y < climb.lowest + 0.5, "falls at ${body.x} ${body.y} ${body.z}, seed $seed")
			each(body, drive)
		}
		return Run(body, drive, ticks, widest, changes)
	}

	private fun assertThere(world: BlockWorld, climb: Climb, run: Run, what: String) {
		assertEquals(ClimbDrive.Phase.DONE, run.drive.phase, "$what: ${run.drive.failure} at ${run.body.x} ${run.body.y} ${run.body.z}")
		assertEquals(WalkCells.feetY(world.cells, climb.to), run.body.y, 0.05, what)
		assertTrue(run.ticks <= climb.ticks * 1.35 + 25, "$what took ${run.ticks} of ${climb.ticks}")
	}

	private fun bodyAt(world: BlockWorld, cell: Long, speed: Double, step: Double, offX: Double, offZ: Double): BlockBody =
		BlockBody(world, BlockPos.getX(cell) + 0.5 + offX, WalkCells.feetY(world.cells, cell), BlockPos.getZ(cell) + 0.5 + offZ, speed, step)

	@Test
	fun `every climb of these worlds, at every speed, from anywhere in the cell`() {
		val worlds = mapOf(
			"ladder" to wall(ladder), "vines" to wall(vine), "short ladder" to wall(ladder, to = HIGH - 2), "ladder one up" to wall(ladder, from = 1),
			"trapdoor" to wall(ladder).set(0, TOP - 1, 0, hatch(Direction.WEST, true)),
			"shaft with vines" to shaft(vine), "shaft, ladder at the side" to shaft(ladder(Direction.NORTH)), "shaft, ladder on the east side" to shaft(ladder),
			"shaft with a room two high half way" to shaft(ladder(Direction.NORTH)).box(-3, FLOOR + 5, 0, -1, FLOOR + 6, 0, air),
			"ladder with a floor beside it" to wall(ladder).box(-3, FLOOR + 4, 1, 0, FLOOR + 4, 3, stone),
			"vines with a floor beside them" to wall(vine).box(-3, FLOOR + 4, 1, 0, FLOOR + 4, 3, stone),
		)
		for ((name, world) in worlds) for (speed in SPEEDS) for (step in listOf(WalkPhysics.VANILLA_STEP_HEIGHT, AUTOSTEP)) {
			val starts = listOf(foot, cell(0, FLOOR), cell(0, FLOOR, 1), top, cell(-1, TOP), cell(0, TOP, 1), cell(0, FLOOR + 5, 1), cell(-1, FLOOR + 5)).filter { WalkCells.standable(world.cells, it) }
			var climbed = 0
			for (start in starts) for (climb in climbs(world, start, speed, physics(step = step, speed = speed)).values) for (seed in 0L until 6) {
				val random = Random(seed + 77)
				val body = bodyAt(world, start, speed, step, random.nextDouble() * 0.36 - 0.18, random.nextDouble() * 0.36 - 0.18)
				body.yaw = random.nextFloat() * 360
				val run = drive(world, climb, body, seed, jitter = 1.0f)
				assertThere(world, climb, run, "$name at $speed, step $step, ${Traveler.short(climb.from)} to ${Traveler.short(climb.to)}, seed $seed")
				climbed++
			}
			assertEquals(name != "short ladder" || step > 1.0, climbed > 0, "$name at $speed, step $step")
		}
	}

	@Test
	fun `over the ledge it came from by a hair it does not hang there`() {
		// Vines up to over the platform, whose edge is at x 1: sneak holds the feet over it, and above it as well.
		for (speed in SPEEDS) for (over in listOf(1.0E-8, 0.02, 0.1, 0.25)) for (height in listOf(0.0, 0.1, 0.15)) for (seed in 0L until 4) {
			val world = wall(vine, to = HIGH)
			val climb = climbs(world, top, speed).values.first { it.toY == FLOOR }
			val body = bodyAt(world, top, speed, AUTOSTEP, over - 0.8, 0.1)
			body.y += height
			body.yaw = -EAST
			assertThere(world, climb, drive(world, climb, body, seed), "$over over it, $height above it, at $speed, seed $seed")
		}
	}

	@Test
	fun `W and the camera stay until the body stands over the upper edge, without a sprint or a sneak`() {
		for (state in listOf(ladder, vine)) for (speed in SPEEDS) {
			val world = wall(state)
			val start = if (state === vine) cell(0, FLOOR) else foot
			val climb = climbs(world, start, speed).getValue(top)
			drive(world, climb, bodyAt(world, start, speed, AUTOSTEP, 0.1, 0.1), 3) { body, drive ->
				if (drive.phase == ClimbDrive.Phase.CLIMB && body.y > TOP - 2) {
					assertEquals(1, drive.forward)
					assertTrue(!drive.sneak && !drive.jump)
					assertTrue(abs(net.minecraft.util.Mth.wrapDegrees(drive.yaw - EAST)) <= 6.0f)
				}
				if (drive.phase == ClimbDrive.Phase.DONE) assertTrue(body.x >= 1.2)
			}
		}
	}

	@Test
	fun `off to the side it turns there on the ladder and walks off, without S, a hop or a stop`() {
		// The Wizard Tower: the floor lies behind the feet of whoever climbs to it, and beside them.
		val worlds = listOf(
			wall(ladder).box(-3, FLOOR + 4, 1, 0, FLOOR + 4, 3, stone),
			shaft(ladder).box(-3, FLOOR + 5, 0, -1, FLOOR + 6, 0, air),
			shaft(ladder(Direction.NORTH)).box(-3, FLOOR + 5, 0, -1, FLOOR + 6, 0, air),
			// The last rung lies a block below the floor.
			BlockWorld().box(1, FLOOR, -3, 6, FLOOR + 20, 3, stone).box(-8, FLOOR - 1, -3, 6, FLOOR - 1, 3, stone)
				.box(0, FLOOR, 0, 0, FLOOR + 3, 0, ladder).box(-8, FLOOR + 3, -3, -1, FLOOR + 3, 3, stone),
		)
		for ((index, world) in worlds.withIndex()) for (speed in SPEEDS) for (start in listOf(foot, top)) {
			for (climb in climbs(world, start, speed).values) {
				if (climb.to == top || climb.to == foot || BlockPos.getX(climb.to) == climb.x && BlockPos.getZ(climb.to) == climb.z || climb.toY == FLOOR) continue
				for (seed in 0L until 6) {
					var held = 0
					var highest = 0.0
					var grounded = true
					var peak = 0.0
					var sinks = 0.0
					var jumps = 0
					var jumped = false
					val body = bodyAt(world, start, speed, AUTOSTEP, 0.1, 0.05)
					body.yaw = EAST
					val what = "world $index at $speed, ${Traveler.short(climb.from)} to ${Traveler.short(climb.to)}, seed $seed"
					val run = drive(world, climb, body, seed, turn = 18.0f) { b, drive ->
						val wasGrounded = grounded
						grounded = b.onGround
						if (drive.phase != ClimbDrive.Phase.EXIT) return@drive
						assertTrue(drive.forward >= 0, "backwards, $what")
						assertTrue(!drive.jump || !wasGrounded, "jumps off, $what")
						if (drive.jump && !jumped) jumps++
						jumped = drive.jump
						peak = maxOf(peak, b.y)
						if (climb.isUp) sinks = maxOf(sinks, peak - b.y)
						if (drive.sneak) held++
						if (climb.isUp) highest = maxOf(highest, b.y - BlockPos.getY(climb.to))
					}
					assertThere(world, climb, run, what)
					assertTrue(held <= 3, "$held ticks of sneak, $what")
					assertTrue(highest < 0.3, "$highest over the floor, $what")
					assertTrue(sinks < 0.35, "sinks $sinks, $what")
					assertTrue(jumps <= 3, "the jump key $jumps times, $what")
				}
			}
		}
	}

	@Test
	fun `a restless camera does not leave the column`() {
		val world = wall(ladder, 23)
		for (speed in SPEEDS) for (seed in 0L until 10) {
			val climb = climbs(world, foot, speed).getValue(cell(1, FLOOR + 23))
			val run = drive(world, climb, bodyAt(world, foot, speed, AUTOSTEP, 0.0, 0.0), seed, jitter = 6.0f)
			assertThere(world, climb, run, "at $speed, seed $seed")
			assertTrue(run.widest < 0.35, "at $speed: ${run.widest}")
			assertTrue(run.changes < 36, "at $speed: ${run.changes} side keys")
		}
	}

	@Test
	fun `pushed out of the column it gives up within two ticks of falling`() {
		val world = wall(ladder)
		val climb = climbs(world, foot).getValue(top)
		var pushedAt = -1
		var ticks = 0
		val body = bodyAt(world, foot, 0.4, AUTOSTEP, 0.0, 0.0)
		val run = drive(world, climb, body, 1) { b, _ ->
			ticks++
			if (pushedAt < 0 && b.y > FLOOR + 5) {
				b.x -= 0.7
				pushedAt = ticks
			}
		}
		assertEquals(ClimbDrive.Phase.FAILED, run.drive.phase)
		assertTrue(run.drive.failure.startsWith("off the climb"), run.drive.failure)
		assertTrue(ticks - pushedAt <= 3, "${ticks - pushedAt} ticks")
	}

	/** A pillar two blocks wide with [state] on its west side in x 0, z 0; on the free side of it the floor ends behind the pillar's front, and beyond is nothing. */
	private fun pillar(state: BlockState): BlockWorld = BlockWorld().box(1, FLOOR - 1, -1, 6, TOP - 1, 0, stone).box(-3, FLOOR - 1, -1, 1, FLOOR - 1, 2, stone).box(0, FLOOR, 0, 0, TOP - 1, 0, state)

	@Test
	fun `from the side of its cell it does not run past the ladder over the edge`() {
		// Golemforge, onto the ladder at (-18, 78, -264): two hundredths of a block beside the next cell, the camera a little that way.
		for (state in listOf(ladder, vine)) for (speed in SPEEDS) for (step in listOf(WalkPhysics.VANILLA_STEP_HEIGHT, AUTOSTEP)) {
			val world = pillar(state)
			val climb = climbs(world, cell(0, FLOOR), speed, physics(step = step, speed = speed)).getValue(top)
			for (offX in listOf(-0.48, -0.37, 0.0)) for (offZ in listOf(-0.48, 0.35, 0.48)) for (seed in 0L until 8) {
				val body = bodyAt(world, cell(0, FLOOR), speed, step, offX, offZ)
				body.yaw = EAST
				val what = "$state at $speed, step $step, from $offX $offZ, seed $seed"
				val run = drive(world, climb, body, seed, jitter = 1.0f) { b, _ -> assertTrue(b.y > FLOOR - 0.1, "over the edge at ${b.x} ${b.y} ${b.z}, $what") }
				assertThere(world, climb, run, what)
			}
		}
	}

	@Test
	fun `pushed onto the floor beside the ladder it goes back to it, and never over the edge`() {
		var pushes = 0
		for (state in listOf(ladder, vine)) for (speed in SPEEDS) for (seed in 0L until 8) for (from in listOf(cell(0, FLOOR), foot)) {
			val world = pillar(state)
			val climb = climbs(world, from, speed)[top] ?: continue
			var pushed = false
			val what = "$state at $speed from ${Traveler.short(from)}, seed $seed"
			val run = drive(world, climb, bodyAt(world, from, speed, AUTOSTEP, 0.0, 0.1), seed) { b, drive ->
				if (!pushed && b.onGround && b.y < FLOOR + 0.1 && drive.phase == ClimbDrive.Phase.CLIMB && drive.forward > 0) {
					pushed = true
					b.z = 1.3
					b.vx = 0.0
				}
				assertTrue(b.y > FLOOR - 0.1, "over the edge at ${b.x} ${b.y} ${b.z}, $what")
			}
			if (pushed) pushes++
			assertEquals(ClimbDrive.Phase.DONE, run.drive.phase, "$what: ${run.drive.failure} at ${run.body.x} ${run.body.y} ${run.body.z}")
		}
		assertTrue(pushes > 60, "$pushes pushed")
	}

	@Test
	fun `where the ladder and its wall are gone no key takes it over the edge behind them`() {
		val floor = BlockWorld().box(-3, FLOOR - 1, -1, 1, FLOOR - 1, 2, stone)
		for (speed in SPEEDS) for (seed in 0L until 8) for (from in listOf(cell(0, FLOOR), foot)) {
			val climb = climbs(pillar(ladder), from, speed)[top] ?: continue
			val run = drive(floor, climb, bodyAt(floor, from, speed, AUTOSTEP, 0.0, 0.1), seed) { b, _ -> assertTrue(b.y > FLOOR - 0.1, "over the edge at ${b.x} ${b.y} ${b.z} at $speed, seed $seed") }
			assertEquals(ClimbDrive.Phase.FAILED, run.drive.phase)
		}
	}

	@Test
	fun `on vines with nothing under them it does not slide off their lower end`() {
		// Hub at (-261, 100, 66) up, Critter Safari at (19, 85, -53) down: two or three rungs over a hole.
		val side = cell(0, FLOOR, 1)
		val world = BlockWorld().box(1, FLOOR - 2, -3, 4, FLOOR + 1, 3, stone).box(-3, FLOOR - 1, 1, 0, FLOOR - 1, 3, stone).box(0, FLOOR - 1, 0, 0, FLOOR + 1, 0, vine)
		val below = BlockWorld().box(1, FLOOR - 2, -3, 4, FLOOR + 1, 3, stone).box(-3, FLOOR - 1, 1, 0, FLOOR - 1, 3, stone).box(0, FLOOR, 0, 0, FLOOR + 1, 0, vine)
		val over = cell(1, FLOOR + 2)
		for (speed in SPEEDS) for (seed in 0L until 30) for ((where, from, to) in listOf(Triple(world, side, over), Triple(below, over, side))) {
			val climb = climbs(where, from, speed).getValue(to)
			val random = Random(seed)
			val body = bodyAt(where, from, speed, AUTOSTEP, random.nextDouble() * 0.36 - 0.18, random.nextDouble() * 0.36 - 0.18)
			body.yaw = random.nextFloat() * 360
			val what = "${Traveler.short(from)} to ${Traveler.short(to)} at $speed, seed $seed"
			val run = drive(where, climb, body, seed, jitter = 1.0f) { b, _ -> assertTrue(b.y > FLOOR - 1.5, "fell to ${b.x} ${b.y} ${b.z}, $what") }
			assertEquals(ClimbDrive.Phase.DONE, run.drive.phase, "$what: ${run.drive.failure}")
		}
	}

	@Test
	fun `onto a wall one block wide, or a floor that wide beside it, it does not run on over it`() {
		for (state in listOf(ladder, vine)) for (speed in SPEEDS) for (seed in 0L until 12) {
			val world = BlockWorld().box(1, FLOOR, -3, 1, TOP - 1, 3, stone).box(-8, FLOOR - 1, -3, 6, FLOOR - 1, 3, stone).box(0, FLOOR, 0, 0, TOP - 1, 0, state).set(0, FLOOR + 4, 1, stone)
			for (climb in climbs(world, if (state === vine) cell(0, FLOOR) else foot, speed).values) {
				val what = "$state at $speed to ${Traveler.short(climb.to)}, seed $seed"
				val run = drive(world, climb, bodyAt(world, climb.from, speed, AUTOSTEP, 0.0, 0.1), seed)
				assertThere(world, climb, run, what)
				// The walk has the keys now and holds it by sneak.
				repeat(20) { run.body.tick(0, 0, false, false, it > 0) }
				assertEquals(BlockPos.getY(climb.to).toDouble(), run.body.y, 0.05, "over it to ${run.body.x} ${run.body.y} ${run.body.z}, $what")
			}
		}
	}

	@Test
	fun `held up on the way it lets go once, then gives up`() {
		// The plan believes in a free column, but there is a slab in it (a block of the server the plan has not seen).
		val world = wall(ladder)
		val climb = climbs(world, foot).getValue(top)
		val blocked = wall(ladder).set(-1, FLOOR + 7, 0, stone).set(0, FLOOR + 7, 0, stone)
		val run = drive(blocked, climb, bodyAt(blocked, foot, 0.4, AUTOSTEP, 0.0, 0.0), 1)
		assertEquals(ClimbDrive.Phase.FAILED, run.drive.phase)
		assertTrue(run.drive.failure.startsWith("no higher"), run.drive.failure)
		assertTrue(run.ticks < 110, "${run.ticks} ticks")
	}

	@Test
	fun `from the middle of the column, where a warp puts the body, it climbs on without sliding down`() {
		for (state in listOf(vine, ladder)) for (speed in SPEEDS) for (seed in 0L until 6) {
			val world = wall(state, 33)
			val climb = climbs(world, cell(0, FLOOR), speed).getValue(cell(1, FLOOR + 33))
			var landed = 0.0
			var warps = 0
			val run = drive(world, climb, bodyAt(world, cell(0, FLOOR), speed, AUTOSTEP, 0.0, 0.0), seed) { body, drive ->
				assertTrue(warps == 0 || body.y > landed - 0.2, "slides down to ${body.y} from $landed at $speed, seed $seed")
				if (warps == 3 || body.y < landed.coerceAtLeast(FLOOR + 0.0) + 1.5) return@drive
				// Straight up from where it is, a few blocks further, with the speed gone.
				landed = kotlin.math.floor(body.y) + 7
				body.x = 0.5
				body.y = landed
				body.z = 0.5
				body.vx = 0.0
				body.vy = 0.0
				body.vz = 0.0
				drive.warped()
				warps++
			}
			assertEquals(3, warps)
			assertThere(world, climb, run, "at $speed, seed $seed")
		}
	}

	@Test
	fun `under the column the camera goes up along the wall it climbs`() {
		val world = wall(vine, 20)
		val warps = ClimbWarps(world.cells, climbs(world, cell(0, FLOOR)).getValue(cell(1, FLOOR + 20)))
		assertEquals(EAST + 4.0f, checkNotNull(warps.findFrom(0.5, FLOOR + 0.0, 0.5, EAST + 4.0f, 12.0)).yaw)
		assertEquals(EAST, checkNotNull(warps.findFrom(-0.2, FLOOR + 0.0, 0.5, EAST + 4.0f, 12.0)).yaw, 0.01f)
	}

	private companion object {
		const val FLOOR = 100
		const val HIGH = 10
		const val TOP = FLOOR + HIGH
		const val AUTOSTEP = 1.2
		const val EAST = -90.0f

		/** The speed attribute at Speed 100 to 500. */
		val SPEEDS = listOf(0.1, 0.2, 0.3, 0.4, 0.5)
	}
}
