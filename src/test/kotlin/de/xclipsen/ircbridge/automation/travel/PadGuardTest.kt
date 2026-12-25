package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import java.util.Random
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pads as walls ([PadGuard]) and as rides ([PadRides]) on small worlds: a slime patch flush with a floor of top y 100. */
class PadGuardTest {
	private val slime = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "slime_block",
	)
	private val portal = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "nether_portal")

	/** The patch at x 10..12, z -1..1. */
	private fun pad(kind: PadKind = PadKind.PAD_INSIDE, lands: Long? = cell(30, 100, 0)) =
		TravelPad(IslandType.HUB, kind, 10, 99, -1, 12, 99, 1, null, lands, "terrain")

	private fun field(): WalkGrid = WalkGrid.floor().box(10, 99, -1, 12, 99, 1, slime)

	/** What a live level reports for the blocks of [grid]; sections from x [loadedTo] on are not loaded. */
	private fun blocksOf(grid: WalkGrid, loadedTo: () -> Int = { Int.MAX_VALUE }) = PadBlocks { sx, sy, sz ->
		if (sx shl 4 >= loadedTo()) return@PadBlocks null
		val found = ArrayList<Long>()
		for (x in 0 until 16) for (y in 0 until 16) for (z in 0 until 16) {
			val name = grid.info((sx shl 4) + x, (sy shl 4) + y, (sz shl 4) + z).name
			if (name == "slime_block" || name == "nether_portal") found += BlockPos.asLong((sx shl 4) + x, (sy shl 4) + y, (sz shl 4) + z)
		}
		found.toLongArray()
	}

	private fun path(cells: WarpCells, from: Long, to: Long): WalkPath? {
		val search = WalkSearch(cells, from, to)
		if (search.runAll() != WalkSearch.Status.FOUND) return null
		return WalkPath.smooth(cells, search.partialPath()!!)
	}

	/** Closest the middle of the body comes to the patch on the smoothed [path], in blocks. */
	private fun clearance(path: WalkPath): Double {
		var best = Double.MAX_VALUE
		var arc = 0.0
		val point = DoubleArray(3)
		while (arc <= path.length) {
			path.pointAt(arc, point)
			best = minOf(best, distance(point[0], point[2]))
			arc += 0.05
		}
		return best
	}

	private fun distance(x: Double, z: Double): Double = hypot(maxOf(10.0 - x, 0.0, x - 13.0), maxOf(-1.0 - z, 0.0, z - 2.0))

	@Test
	fun `the walk keeps two blocks off a pad on its line`() {
		val grid = field()
		assertEquals(0.0, clearance(assertNotNull(path(grid, cell(0, 100, 0), cell(24, 100, 0)))), "without the guard the way runs over it")
		val guard = PadGuard(listOf(pad()))
		val around = assertNotNull(path(guard.plan(grid), cell(0, 100, 0), cell(24, 100, 0)))
		assertTrue(clearance(around) >= 2.3, "${clearance(around)} blocks beside it")
		assertTrue(around.length < 27.0, "${around.length} blocks")
	}

	@Test
	fun `a pad that fills the way closes it, and a floor above or a cellar below stays open`() {
		val corridor = field().box(-20, 100, -3, 40, 103, -3).box(-20, 100, 3, 40, 103, 3)
		assertNotNull(path(corridor, cell(0, 100, 0), cell(24, 100, 0)))
		assertNull(path(PadGuard(listOf(pad())).plan(corridor), cell(0, 100, 0), cell(24, 100, 0)))
		for (height in listOf(95, 104)) {
			val floors = field().box(-5, height - 1, -2, 30, height - 1, 2)
			assertNotNull(path(PadGuard(listOf(pad())).plan(floors), cell(0, height, 0), cell(24, height, 0)), "feet at $height")
		}
	}

	@Test
	fun `nobody drops onto a pad`() {
		// A ledge two up that ends one block before the patch, the floor below on both sides of it.
		val grid = field().box(0, 100, -20, 9, 101, 20)
		val onto = assertNotNull(path(grid, cell(5, 102, 0), cell(24, 100, 0)))
		assertTrue(clearance(onto) < 1.0)
		val beside = assertNotNull(path(PadGuard(listOf(pad())).plan(grid), cell(5, 102, 0), cell(24, 100, 0)))
		assertTrue(clearance(beside) >= 2.0, "${clearance(beside)}")
	}

	@Test
	fun `landings near a pad are refused`() {
		val guard = PadGuard(listOf(pad()))
		for (x in listOf(8, 9, 11, 14)) assertTrue(guard.closed(cell(x, 100, 0)), "x $x")
		assertFalse(guard.closed(cell(7, 100, 0)))
		assertFalse(guard.closed(cell(15, 100, 0)))
		assertFalse(guard.closed(cell(11, 110, 0)))
		// The rays of a warp see the world as it is: slime, not a wall of nothing.
		assertEquals("slime_block", guard.plan(field()).info(11, 99, 0).name)
	}

	@Test
	fun `a trip that begins beside a pad leads away from it`() {
		val grid = field()
		val guard = PadGuard(listOf(pad()))
		for (x in listOf(9, 8)) {
			val start = cell(x, 100, 0)
			assertNull(path(guard.plan(grid), start, cell(24, 100, 0)), "the start is closed without its stand")
			val cells = guard.plan(grid, start)
			for (goal in listOf(cell(24, 100, 0), cell(0, 100, 0), cell(11, 100, 12))) {
				val away = assertNotNull(path(cells, start, goal))
				// Never closer than it began, and out of the margin once it is under way.
				assertTrue(clearance(away) >= 10 - x - 0.5 - 1.0E-6, "${clearance(away)} from x $x")
			}
			assertFalse(WalkCells.standable(cells, 10, 100, 0), "the pad itself")
			assertEquals(x == 9, WalkCells.standable(cells, 9, 100, 0))
		}
		// On the pad already (it did nothing): the way off it is open.
		assertNotNull(path(guard.plan(grid, cell(11, 100, 0)), cell(11, 100, 0), cell(24, 100, 0)))
	}

	@Test
	fun `a goal beside a pad is reached`() {
		val grid = field()
		val guard = PadGuard(listOf(pad()))
		val goal = cell(9, 100, 0)
		assertNull(path(guard.plan(grid), cell(24, 100, 0), goal))
		assertTrue(clearance(assertNotNull(path(guard.plan(grid, cell(24, 100, 0), goal), cell(24, 100, 0), goal))) >= 0.5 - 1.0E-6)
	}

	@Test
	fun `slime and portals in no list are closed too, on any island`() {
		val grid = WalkGrid.floor().box(10, 99, -1, 12, 99, 1, slime).box(-10, 100, 5, -10, 103, 9, portal)
		val guard = TravelPads.guard(IslandType.UNKNOWN, blocksOf(grid))
		assertTrue(guard.closed(8, 100, 0))
		assertTrue(guard.closed(-12, 100, 7))
		assertTrue(clearance(assertNotNull(path(guard.plan(grid), cell(0, 100, 0), cell(24, 100, 0)))) >= 2.3)
		// Straight through the portal, were it not for the guard.
		assertFalse(WalkCells.standable(guard.plan(grid), -10, 100, 7))
		assertTrue(WalkCells.standable(grid, -10, 100, 7))
	}

	@Test
	fun `a pad in a section that loads later is seen on the next plan`() {
		val grid = WalkGrid.floor().box(17, 99, -1, 19, 99, 1, slime)
		var loadedTo = 16
		val guard = PadGuard(emptyList(), blocksOf(grid) { loadedTo })
		assertFalse(guard.closed(15, 100, 0))
		loadedTo = Int.MAX_VALUE
		assertFalse(guard.closed(15, 100, 0), "asked once per plan")
		guard.refresh()
		assertTrue(guard.closed(15, 100, 0))
		assertTrue(guard.closed(18, 100, 0))
	}

	@Test
	fun `a ride starts from the cells around the margin with a straight way onto the pad`() {
		val grid = field()
		val link = PadLink(pad(), cell(30, 100, 0))
		val rides = PadRides(grid, listOf(link))
		assertEquals(listOf(link), rides.from(cell(7, 100, 0)))
		assertEquals(cell(10, 100, 0), link.board(grid, 7, 100, 0))
		assertTrue(rides.from(cell(8, 100, 0)).isEmpty(), "inside the margin")
		assertTrue(rides.from(cell(5, 100, 0)).isEmpty())
		assertFalse(PadGuard(listOf(link.pad)).closed(cell(7, 100, 0)))
		// A wall between them, a pad on a pedestal.
		assertTrue(PadRides(field().box(8, 100, -5, 8, 102, 5), listOf(link)).from(cell(7, 100, 0)).isEmpty())
		assertTrue(PadRides(WalkGrid.floor(), listOf(PadLink(TravelPad(IslandType.HUB, PadKind.LIFT, 10, 101, -1, 12, 101, 1, null, null, "graph"), 0L))).from(cell(7, 100, 0)).isEmpty())
	}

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
	fun `the rule for the keys only speaks up near a pad`() {
		val guard = PadGuard(listOf(pad()))
		fun keys(x: Double, vx: Double, forward: Int) =
			guard.keys(x, 100.0, 0.5, vx, 0.0, 0.6, 0.4, -90.0f, Float.NaN, forward, 0, sprint = true)
		assertNull(keys(2.0, 0.6, 1), "eight blocks before it")
		assertNull(keys(7.0, 0.0, 1), "a first step three blocks before it")
		assertEquals(-1, assertNotNull(keys(8.0, 0.6, 1))[0], "back")
		assertNull(keys(8.0, -0.6, -1), "on its way off")
		assertNull(keys(11.5, 0.0, 1), "on it already")
		assertNull(guard.keys(8.0, 110.0, 0.5, 0.6, 0.0, 0.6, 0.4, -90.0f, Float.NaN, 1, 0, sprint = true), "ten above it")
	}

	private enum class End { ARRIVED, TOUCHED, UNDER_WAY }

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
			val keys = if (guarded) {
				guard.keys(body.x, body.y, body.z, body.vx, body.vz, body.friction, speed, body.yaw, aim, steering.forward, steering.left, steering.sprint)
			} else {
				null
			}
			body.turn(aim, 12.0)
			if (keys != null) body.tick(keys[0], keys[1], jump = false, sprint = false, sneak = false)
			else body.tick(steering.forward, steering.left, steering.jump, steering.sprint, steering.sneak)
			if (distance(body.x, body.z) <= 0.3) return End.TOUCHED
		}
		return End.UNDER_WAY
	}
}
