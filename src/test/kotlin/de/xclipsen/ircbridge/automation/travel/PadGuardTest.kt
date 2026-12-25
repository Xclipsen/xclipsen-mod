package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import kotlin.math.floor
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

	private fun distance(x: Double, z: Double): Double = kotlin.math.hypot(maxOf(10.0 - x, 0.0, x - 13.0), maxOf(-1.0 - z, 0.0, z - 2.0))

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
			assertFalse(WalkCells.standable(guard.steer(grid, start), 10, 100, 0))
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
	fun `the feet walk onto the pad of their ride only`() {
		val grid = field()
		val link = PadLink(pad(), cell(30, 100, 0))
		val guard = PadGuard(listOf(link.pad, TravelPad(IslandType.HUB, PadKind.EXIT, 10, 99, 6, 12, 99, 8, IslandType.THE_PARK, null, "terrain")))
		val cells = guard.steer(grid, ride = link)
		assertTrue(WalkCells.standable(cells, 11, 100, 0))
		assertFalse(WalkCells.standable(cells, 11, 100, 7))
		assertFalse(WalkCells.standable(guard.steer(grid), 11, 100, 0))
		assertTrue(WalkCells.standable(guard.steer(grid), 9, 100, 0), "the steering only minds the pad itself")
	}

	@Test
	fun `at Speed 400 a body that starts beside a pad never touches it`() {
		val grid = field()
		val guard = PadGuard(listOf(pad()))
		for (speed in listOf(0.1, 0.25, 0.4, 0.5)) for (beside in listOf(1.0, 1.5, 2.5)) for (yaw in listOf(-90.0f, 0.0f, 90.0f, 180.0f)) {
			for (goal in listOf(cell(24, 100, 0), cell(-8, 100, 0), cell(11, 100, 10), cell(11, 100, -10))) {
				val body = WalkBody(grid, 10.0 - beside, 100.0, 0.5, speed)
				body.yaw = yaw
				assertTrue(walk(guard, grid, body, goal), "arrives at speed $speed from $beside with yaw $yaw")
			}
		}
	}

	/** The walk of the walker's own follower and steering; fails when the body touches the patch, false when it does not arrive. */
	private fun walk(guard: PadGuard, grid: WalkGrid, body: WalkBody, goal: Long): Boolean {
		val start = assertNotNull(WalkCells.standingCell(grid, body.x, body.y, body.z))
		val cells = guard.plan(grid, start)
		val path = assertNotNull(path(cells, start, goal))
		val steered = guard.steer(grid, start)
		val follower = WalkFollower(cells, path)
		val steering = WalkSteering()
		val input = WalkSteering.Body()
		fun check() = assertTrue(distance(body.x, body.z) > 0.3 || floor(body.y) > 103, "on the pad at ${body.x} ${body.z}")
		repeat(400) {
			val steer = follower.update(body.x, body.y, body.z, body.vx, body.vz, body.onGround, body.friction)
			if (steer.arrived) {
				repeat(40) {
					body.tick(0, 0, jump = false, sprint = false, sneak = false)
					check()
				}
				return true
			}
			val aim = EtherwarpRays.yawOf(steer.lookX - body.x, steer.lookZ - body.z)
			input.x = body.x
			input.y = body.y
			input.z = body.z
			input.vx = body.vx
			input.vz = body.vz
			input.onGround = body.onGround
			input.friction = body.friction
			input.speed = body.speed / if (body.sprinting) WalkSteering.SPRINT_FACTOR else 1.0
			input.yaw = body.yaw
			input.yawSpeed = body.yawSpeed
			input.targetYaw = aim
			steering.update(steered, steer, input)
			body.turn(aim, 12.0)
			body.tick(steering.forward, steering.left, steering.jump, steering.sprint, steering.sneak)
			check()
		}
		return false
	}
}
