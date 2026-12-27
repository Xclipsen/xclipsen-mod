package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The human-looking travel: straight lines over small steps, rounded corners, edges and ice at speed, and the look ahead for warps. */
class WalkTravelTest {
	private fun plan(grid: WalkGrid, from: Long, to: Long): WalkPath {
		val search = WalkSearch(grid, from, to)
		assertEquals(WalkSearch.Status.FOUND, search.runAll())
		return WalkPath.smooth(grid, assertNotNull(search.partialPath()))
	}

	private class Run(val ticks: Int, val maxOffPath: Double, val maxTurn: Double, val points: List<DoubleArray>)

	/** A body with vanilla's ground physics that always runs straight at the follower's target, until it arrives. */
	private fun run(grid: WalkGrid, path: WalkPath, push: Double, maxTicks: Int = 400): Run {
		val follower = WalkFollower(grid, path)
		var x = path.pointX(0)
		var z = path.pointZ(0)
		var vx = 0.0
		var vz = 0.0
		var maxOff = 0.0
		var maxTurn = 0.0
		var heading = Double.NaN
		val points = ArrayList<DoubleArray>()
		for (tick in 1..maxTicks) {
			val steer = follower.update(x, path.pointFeet(0), z, vx, vz, true)
			if (steer.arrived) return Run(tick, maxOff, maxTurn, points)
			maxOff = maxOf(maxOff, steer.offPath)
			val dx = steer.targetX - x
			val dz = steer.targetZ - z
			val distance = hypot(dx, dz)
			vx *= KEEP
			vz *= KEEP
			if (!steer.brake && distance > 0.05) {
				vx += dx / distance * push
				vz += dz / distance * push
			}
			x += vx
			z += vz
			points += doubleArrayOf(x, z)
			val look = Math.toDegrees(atan2(steer.lookZ - z, steer.lookX - x))
			if (!heading.isNaN() && steer.remaining > 3.0) maxTurn = maxOf(maxTurn, abs((look - heading + 540.0) % 360.0 - 180.0))
			heading = look
		}
		error("not arrived after $maxTicks ticks at $x, $z")
	}

	// ── Lines over small steps ──────────────────────────────────────────

	@Test
	fun `a line goes over slabs and snow but not over an edge or a full block`() {
		val grid = WalkGrid.floor().box(3, 100, -5, 5, 100, 5, WalkGrid.SNOW_4).box(8, 100, -5, 9, 100, 5, WalkGrid.SLAB)
		assertTrue(WalkCells.lineWalkable(grid, 0.5, 0.5, 12.5, 2.5, 100, 100.0, endY = 100))
		// It ends on the slab, which is the cell above.
		assertTrue(WalkCells.lineWalkable(grid, 0.5, 0.5, 8.5, 0.5, 100, 100.0, endY = 101))
		assertFalse(WalkCells.lineWalkable(grid, 0.5, 0.5, 8.5, 0.5, 100, 100.0, endY = 100))
		grid.set(6, 100, 0)
		assertFalse(WalkCells.lineWalkable(grid, 0.5, 0.5, 12.5, 0.5, 100, 100.0))
		assertTrue(WalkCells.lineWalkable(grid, 0.5, 0.5, 6.5, 0.5, 100, 100.0, stepUp = 1.0), "with the Autostep talisman")
		// One block of the floor missing beside the line's middle: the body would hang over the edge.
		val ledge = WalkGrid.floor().clear(4, 99, 0)
		assertFalse(WalkCells.lineWalkable(ledge, 0.5, 0.5, 8.5, 0.5, 100, 100.0))
		assertTrue(WalkCells.lineWalkable(ledge, 0.5, 2.5, 8.5, 2.5, 100, 100.0))
	}

	@Test
	fun `a step up needs head room`() {
		val grid = WalkGrid.floor().box(3, 100, -5, 5, 100, 5, WalkGrid.SLAB).box(0, 102, -5, 5, 102, 5)
		assertFalse(WalkCells.lineWalkable(grid, 0.5, 0.5, 4.5, 0.5, 100, 100.0))
	}

	@Test
	fun `a ceiling the head touches from the higher floor beside it blocks the line`() {
		// Four snow layers next to bare ground, under a ceiling only the bare ground leaves room for.
		val grid = WalkGrid().box(-5, 98, -5, 15, 98, 5).box(-5, 99, -5, 5, 99, 5, WalkGrid.SNOW_4)
		assertTrue(WalkCells.lineWalkable(grid, 0.5, 0.5, 10.5, 0.5, 100, 99.375))
		grid.box(6, 101, -5, 6, 101, 0)
		assertFalse(WalkCells.lineWalkable(grid, 0.5, 0.5, 10.5, 0.5, 100, 99.375))
		assertTrue(WalkCells.lineWalkable(grid, 0.5, 2.5, 10.5, 2.5, 100, 99.375))
	}

	@Test
	fun `up to a block down is the next step of a slope, deeper is a drop the walk plans`() {
		val grid = WalkGrid.floor(x1 = 3).box(4, 98, -20, 20, 98, 20)
		val out = LongArray(1)
		assertEquals(WalkCells.WALK, WalkCells.move(grid, 3, 100, 0, 0, out))
		assertEquals(cell(4, 99, 0), out[0])
		val path = plan(grid, cell(0, 100, 0), cell(6, 99, 0))
		assertEquals(0, path.drops)
		assertEquals(2, path.waypoints.size)
		// Three quarters of a block and one more.
		val deeper = WalkGrid.floor(x1 = 3).box(4, 98, -20, 8, 98, 20, SNOW_3).box(4, 97, -20, 20, 97, 20)
		assertEquals(WalkCells.DROP, WalkCells.move(deeper, 3, 100, 0, 0, out))
		assertEquals(1, plan(deeper, cell(0, 100, 0), cell(6, 99, 0)).drops)
	}

	@Test
	fun `patches of snow leave the path one straight line`() {
		val grid = WalkGrid.floor().box(3, 100, -5, 5, 100, 5, WalkGrid.SNOW_4).box(8, 100, -5, 9, 100, 5, WalkGrid.SNOW_4)
		val path = plan(grid, cell(0, 100, 0), cell(13, 100, 3))
		assertEquals(2, path.waypoints.size, "waypoints ${path.waypoints.toList()}")
		assertEquals(0, path.drops)
		assertEquals(path.length, path.cellArc(path.cells.size - 1), 1e-9)
		assertEquals(path.cells.size / 2, path.cellAt(path.cellArc(path.cells.size / 2)))
	}

	// ── Corners, edges, ice ─────────────────────────────────────────────

	@Test
	fun `corners come out round, fast and on the ground`() {
		// Two right angles on a two-wide ledge over a pit.
		val grid = WalkGrid().box(-1, 99, -1, 14, 99, 1).box(12, 99, -1, 14, 99, 14).box(12, 99, 12, 30, 99, 14)
		val path = plan(grid, cell(0, 100, 0), cell(28, 100, 13))
		for (push in listOf(0.1, 0.25, 0.4)) {
			val run = run(grid, path, push)
			assertTrue(run.maxOffPath < 1.6, "off the path by ${run.maxOffPath} at push $push")
			assertTrue(run.maxTurn < 60.0, "the look point turns ${run.maxTurn} degrees in a tick at push $push")
			for (point in run.points) {
				assertTrue(WalkCells.standable(grid, floor(point[0]).toInt(), 100, floor(point[1]).toInt()), "left the ledge at ${point.toList()} (push $push)")
			}
		}
	}

	@Test
	fun `a run off an edge must land where the way goes on`() {
		// One block down onto a ledge two wide, then six deep.
		val ledges = WalkGrid(60).box(-5, 99, -5, 0, 99, 5).box(1, 98, -5, 2, 98, 5).box(3, 92, -5, 30, 92, 5)
		assertEquals(WalkEdges.Rest.LANDS, slide(ledges, cell(2, 99, 0), 0.3))
		assertEquals(WalkEdges.Rest.FALLS, slide(ledges, cell(2, 99, 0), 1.4))
		assertEquals(WalkEdges.Rest.STAYS, slide(ledges, cell(2, 99, 0), 0.01))
		// Down onto open ground any speed is fine, away from the way none, and none into lava.
		val open = WalkGrid().box(-5, 99, -5, 0, 99, 5).box(1, 98, -5, 30, 98, 5)
		assertEquals(WalkEdges.Rest.LANDS, slide(open, cell(12, 99, 0), 1.4))
		assertEquals(WalkEdges.Rest.FALLS, slide(open, cell(-4, 100, 0), 1.4))
		open.box(2, 99, -5, 30, 99, 5, WalkGrid.LAVA)
		assertEquals(WalkEdges.Rest.HARMS, slide(open, cell(1, 99, 0), 0.8))
	}

	@Test
	fun `over lava beside its block a body hangs unharmed until its middle comes near it`() {
		val rim = WalkGrid(60).box(-5, 98, -5, 30, 98, 5).box(-5, 99, -5, 30, 99, 5, WalkGrid.LAVA).box(-5, 99, 0, 30, 99, 0)
		fun rest(z: Double): WalkEdges.Rest = WalkEdges.slide(rim, WalkBody(rim, 0.5, 100.0, z, 0.4).also { it.vx = 0.6 }, 100.0, null)
		for (z in listOf(0.2, 0.5, 0.8)) assertEquals(WalkEdges.Rest.STAYS, rest(z), "at $z")
		for (z in listOf(0.1, 0.9)) assertEquals(WalkEdges.Rest.HARMS, rest(z), "at $z")
		// At the height of the feet it burns as soon as the body touches it.
		rim.box(-5, 100, 1, 30, 100, 1, WalkGrid.LAVA)
		assertEquals(WalkEdges.Rest.STAYS, rest(0.65))
		assertEquals(WalkEdges.Rest.HARMS, rest(0.75))
	}

	@Test
	fun `a move that touches harm on its turn or ends right beside it counts too`() {
		fun grazes(vx: Double, vz: Double, x: Double = 0.5, info: WarpBlockInfo = WalkGrid.LAVA): Boolean {
			val grid = WalkGrid.floor().set(1, 100, -1, info)
			val body = WalkBody(grid, x, 100.0, 0.15, 0.4)
			body.vx = vx
			body.vz = vz
			var grazes = false
			assertEquals(WalkEdges.Rest.STAYS, WalkEdges.slide(grid, body, 100.0, null) { grazes = true })
			return grazes
		}
		// The body goes along x first and touches the lava's corner before it goes along z; the other way round it passes.
		assertEquals(true, grazes(0.45, 0.4))
		assertEquals(false, grazes(0.35, 0.45))
		// About as far along both, a hair of the camera decides which one is first.
		assertEquals(true, grazes(0.44, 0.45))
		assertEquals(true, grazes(0.4, 0.45))
		// Past its side: with the camera a little further than expected the body would be in it.
		assertEquals(true, grazes(0.0, -0.3, 0.68))
		assertEquals(false, grazes(0.0, -0.3, 0.64))
		// On a short way that is less.
		assertEquals(false, grazes(0.0, -0.1, 0.68))
		// Magma burns the feet on top of it, not a body beside it.
		assertEquals(true, grazes(0.0, 0.45, 0.696))
		assertEquals(false, grazes(0.0, 0.45, 0.696, WalkGrid.MAGMA))
	}

	@Test
	fun `off a step a slide past harm keeps more distance`() {
		// What the camera is off adds up in the air: on Critter Safari a run came down 0.1 further beside and slid onto a cactus.
		for (step in 0..1) {
			val grid = WalkGrid.floor()
			for (x in 0..9) grid.set(x, 100, -1, WalkGrid.LAVA)
			val body = WalkBody(grid, 0.5, 100.0 + step, 0.4, 0.4)
			body.vx = 0.5
			body.onGround = step == 0
			var grazes = false
			assertEquals(if (step == 0) WalkEdges.Rest.STAYS else WalkEdges.Rest.FALLS, WalkEdges.slide(grid, body, 100.0 + step, null) { grazes = true })
			assertEquals(step == 1, grazes, "$step down")
		}
	}

	@Test
	fun `a body comes down before it goes across, into a fire it leaves in the same tick`() {
		val fire = WarpBlockInfo(WarpBlocks.HARMFUL, TransmissionFlags.PASSABLE, DoubleArray(0), "fire")
		val grid = WalkGrid.floor().set(0, 100, 0, fire)
		fun burns(z: Double): Boolean {
			val body = WalkBody(grid, 0.5, 101.2, z, 0.4)
			body.onGround = false
			body.vy = -0.38
			body.vz = 0.45
			var harm = false
			WalkEdges.slide(grid, body, 101.2, null) { harm = harm || it }
			return harm
		}
		assertEquals(true, burns(1.1))
		assertEquals(false, burns(1.4))
	}

	@Test
	fun `a step up beside a way down is seen from where the body started`() {
		// Down a block every block; beside the way a ledge begins, a block above the step the body has just landed on.
		fun feet(x: Int) = 120 - (x - 2).coerceIn(0, 18)
		var steps = 0
		for (ledge in 8..14) for (at in 0..20) {
			val grid = WalkGrid()
			for (x in -5..30) grid.box(x, 98, -3, x, feet(x) - 1, 3)
			for (x in ledge..18) grid.box(x, 98, 1, x, feet(x) + 1, 1)
			val x = 3.3 + at * 0.1
			val y = feet(floor(x - 0.3).toInt()).toDouble()
			fun body() = WalkBody(grid, x, y, 0.75, 0.4).also {
				it.stepHeight = 1.2
				it.vx = 1.4
				it.tick(0.0, 0.0)
			}
			val seen = body()
			var rises = false
			repeat(30) {
				val before = seen.y
				val runs = hypot(seen.vx, seen.vz) > 0.1
				seen.tick(0.0, 0.0)
				if (runs && seen.y > before + WalkEdges.RISE) rises = true
			}
			if (!rises) continue
			steps++
			val follower = WalkFollower(grid, plan(grid, cell(0, 120, 0), cell(25, 102, 0)), physics = WalkPhysics(stepHeight = 1.2, featherFalling = 10))
			follower.update(x, y, 0.75, 1.4, 0.0, true)
			var grazes = false
			WalkEdges.slide(grid, body(), y, follower) { grazes = true }
			assertTrue(grazes, "from $x to $ledge")
		}
		assertTrue(steps > 0)
	}

	@Test
	fun `a body over an edge goes back until its middle is over the ground and takes nothing behind a wall`() {
		// The ground ends at z 0; the way along it goes around a wall.
		val grid = WalkGrid.floor(z0 = 0).box(4, 100, 0, 4, 102, 3)
		fun follower() = WalkFollower(grid, plan(grid, cell(0, 100, 0), cell(10, 100, 0)), physics = WalkPhysics(stepHeight = 1.2, speed = 0.4))
		val back = follower()
		back.update(1.5, 100.0, -0.2, 0.3, 0.0, true).held = true
		for ((held, z) in listOf(true to -0.25, false to -0.2, false to -0.1)) {
			val steer = back.update(1.6, 100.0, z, 0.2, 0.1, true)
			assertEquals(listOf(1.5, 0.5), listOf(steer.targetX, steer.targetZ), "held $held at $z")
			steer.held = false
		}
		// A new way that goes on from here goes on with that too.
		assertEquals(0.5, back.goOn(grid, back.path, back.physics, shared = true).update(1.6, 100.0, -0.1, 0.2, 0.1, true).targetZ)
		assertTrue(back.update(1.6, 100.0, 0.1, 0.2, 0.1, true).targetZ > 0.6)
		val along = follower()
		repeat(8) {
			val steer = along.update(2.5, 100.0, -0.2, 0.3, 0.0, true)
			assertTrue(!steer.clear || steer.targetX < 4.0, "clear to ${steer.targetX} ${steer.targetZ}")
		}
	}

	/** A run at [speed] along x off the edge at x 1, keys released, on the way to [goal]. */
	private fun slide(grid: WalkGrid, goal: Long, speed: Double): WalkEdges.Rest {
		val follower = WalkFollower(grid, plan(grid, cell(0, 100, 0), goal))
		follower.update(1.25, 100.0, 0.5, speed, 0.0, true)
		val body = WalkBody(grid, 1.25, 100.0, 0.5, 0.1)
		body.vx = speed
		return WalkEdges.slide(grid, body, 100.0, follower)
	}

	@Test
	fun `on ice the pace follows the clear ground ahead, and a run slows down before it`() {
		assertEquals(WalkFollower.SLIPPERY_MAX_SPEED, WalkFollower.iceSpeed(1.0, 0.98), 1e-9)
		assertTrue(WalkFollower.iceSpeed(4.0, 0.98) > 0.4)
		val grid = WalkGrid.floor()
		val path = plan(grid, cell(0, 100, 0), cell(15, 100, 0))
		assertFalse(WalkFollower(grid, path).update(3.5, 100.0, 0.5, 0.35, 0.0, true, friction = 0.98).brake, "eleven clear blocks ahead")
		val onto = WalkFollower(grid.box(6, 99, -20, 40, 99, 20, WalkGrid.ICE), path)
		assertTrue(onto.update(4.5, 100.0, 0.5, 0.9, 0.0, true).brake)
		assertFalse(onto.update(4.5, 100.0, 0.5, 0.3, 0.0, true).brake)
	}

	@Test
	fun `feet that flew past a stair go on from where they landed`() {
		val grid = WalkGrid(80).box(-5, 99, -2, 2, 99, 2).box(3, 98, -2, 4, 98, 2).box(5, 97, -2, 20, 97, 2)
		val path = plan(grid, cell(0, 100, 0), cell(15, 98, 0))
		val follower = WalkFollower(grid, path)
		follower.update(2.5, 100.0, 0.5, 0.3, 0.0, true)
		follower.update(4.5, 99.2, 0.5, 0.3, 0.0, false)
		val steer = follower.update(7.5, 98.0, 0.5, 0.3, 0.0, true)
		assertTrue(steer.offPath < 0.1, "off the path by ${steer.offPath}")
		assertTrue(steer.targetX > 8.0)
	}

	// ── Warps ahead ─────────────────────────────────────────────────────

	private val pace = HopScan.Pace(ticksPerBlock = 1.2, etherwarpTicks = 11.0, transmissionTicks = 8.0)
	private val gear = WarpGear(0, 57.0, 0, 12.0)

	private fun scan(grid: WalkGrid, path: WalkPath, gear: WarpGear = this.gear, pace: HopScan.Pace = this.pace, before: EtherwarpHops.Hop? = null, skip: (Long) -> Boolean = { false }): HopScan.Launch? {
		val scan = HopScan(grid, path, before)
		var steps = 0
		do scan.step(0.0, 0.0, gear, pace, skip) while (++steps < 12)
		assertTrue(scan.isReady)
		return scan.best(0.0, pace, gear)
	}

	@Test
	fun `from above a long tunnel the etherwarp goes to its far end`() {
		// Twelve stairs down, then fifty level blocks in plain sight.
		val grid = WalkGrid(60).box(-3, 80, -3, 70, 112, 3).carve(-1, 100, -1, 0, 103, 1)
		for (step in 1..12) grid.carve(step, 100 - step, -1, step, 104, 1)
		grid.carve(13, 88, -1, 62, 104, 1)
		val path = plan(grid, cell(0, 100, 0), cell(60, 88, 0))
		val best = assertNotNull(scan(grid, path))
		assertFalse(best.hop.isTransmission)
		assertTrue(best.arc < 3.0, "launch at ${best.arc}")
		assertTrue(best.landingArc > 35.0, "landing at ${best.landingArc}")
		assertNull(scan(grid, path) { true })
	}

	@Test
	fun `on a flat floor the transmission goes further per tick than the grazing etherwarp`() {
		val grid = WalkGrid().box(-1, 99, -2, 61, 103, 2).carve(0, 100, -1, 60, 102, 1)
		val best = assertNotNull(scan(grid, plan(grid, cell(0, 100, 0), cell(60, 100, 0))))
		assertTrue(best.hop.isTransmission)
		assertTrue(best.arc < 3.0, "launch at ${best.arc}")
	}

	@Test
	fun `a small warp the view has to turn for is left out, unless it looks that way already`() {
		// Six blocks along x and six along z around a hole: straight over it is quicker than running, but not by much.
		val grid = WalkGrid().box(0, 99, 0, 6, 99, 0).box(6, 99, 0, 6, 99, 6)
		val path = plan(grid, cell(0, 100, 0), cell(6, 100, 6))
		val transmission = WarpGear(-1, 0.0, 0, 12.0)
		assertNull(scan(grid, path, transmission))
		val over = assertNotNull(scan(grid, path, transmission, pace = HopScan.Pace(ticksPerBlock = 2.4, etherwarpTicks = 11.0, transmissionTicks = 8.0))).hop
		assertNotNull(scan(grid, path, transmission, before = over))
	}

	@Test
	fun `a corner of the way takes the run some ticks`() {
		val physics = WalkPhysics(speed = 0.4)
		val floor = WalkGrid().box(-4, 99, -4, 46, 99, 46)
		for (goal in listOf(cell(42, 100, 0), cell(42, 100, 42))) assertEquals(0.0, plan(floor, cell(0, 100, 0), goal).slowed(floor, physics).max(), 0.001)
		val corner = WalkGrid().box(0, 99, 0, 6, 99, 0).box(6, 99, 0, 6, 99, 6)
		assertEquals(4.0, plan(corner, cell(0, 100, 0), cell(6, 100, 6)).slowed(corner, physics).last(), 0.5)
	}

	@Test
	fun `from the edge of a drop the scan looks down, wherever its launch points happen to lie`() {
		for (length in 8..12) {
			// A corridor that ends twenty blocks over a floor, which only shows from the edge.
			val grid = WalkGrid().box(0, 119, -1, length, 119, 1).box(length + 1, 99, -1, length + 22, 99, 1)
			val physics = WalkPhysics(speed = 0.4, safeFallDistance = 30.0)
			val search = WalkSearch(grid, cell(0, 120, 0), cell(length + 22, 100, 0), physics = physics)
			assertEquals(WalkSearch.Status.FOUND, search.runAll())
			val path = WalkPath.smooth(grid, assertNotNull(search.partialPath()))
			val pace = HopScan.Pace(ticksPerBlock = 1.0, etherwarpTicks = 11.0, transmissionTicks = 8.0, physics = physics)
			val best = assertNotNull(scan(grid, path, pace = pace), "corridor of $length")
			assertEquals(length.toDouble(), best.arc, 0.6, "corridor of $length")
			assertTrue(best.hop.replaces)
		}
	}

	@Test
	fun `around a corner the scan finds the launch point from which the long stretch shows`() {
		// Eight blocks along x, then fifty along z.
		val grid = WalkGrid().box(-1, 99, -2, 11, 103, 61).carve(0, 100, -1, 10, 102, 1).carve(8, 100, -1, 10, 102, 60)
		val path = plan(grid, cell(0, 100, 0), cell(9, 100, 58))
		val best = assertNotNull(scan(grid, path))
		assertTrue(best.arc in 4.0..12.0, "launch at ${best.arc}")
		assertTrue(best.landingArc > 18.0, "landing at ${best.landingArc}")
	}

	@Test
	fun `short ways are walked`() {
		val grid = WalkGrid().box(-1, 99, -2, 9, 103, 2).carve(0, 100, -1, 8, 102, 1)
		assertNull(scan(grid, plan(grid, cell(0, 100, 0), cell(8, 100, 0))))
	}

	@Test
	fun `a warp is prepared earlier for a bigger turn and an item switch`() {
		val still = HopScan.prepareTicks(held = true, turning = 0.0)
		assertTrue(HopScan.prepareTicks(held = false, turning = 0.0) > still)
		assertEquals(still + 8.0, HopScan.prepareTicks(held = false, turning = 8.0), 1e-9, "the key is pressed during the turn")
		assertEquals(10.0, HopScan.turn(175.0f, 0.0f, -175.0f, 0.0f), 1e-4)
	}

	@Test
	fun `the feet cover less while they run up, sneak or slide`() {
		val run = HopScan.covers(6.0, now = 1.0, run = 1.0, keep = KEEP, slow = 0.0)
		assertEquals(6.0, run, 1e-9)
		assertEquals(5.5, HopScan.covers(5.5, now = 1.0, run = 1.0, keep = KEEP, slow = 0.0), 1e-9)
		assertTrue(HopScan.covers(6.0, now = 0.0, run = 1.0, keep = KEEP, slow = 0.0) in 4.5..5.0, "from a stand")
		val creeps = HopScan.covers(6.0, now = 1.0, run = 1.0, keep = KEEP, slow = 3.0, creep = 0.3)
		assertTrue(creeps in 4.4..5.2, "the last three sneaking: $creeps")
		assertEquals(KEEP / (1.0 - KEEP), HopScan.covers(20.0, now = 1.0, run = 1.0, keep = KEEP, slow = 20.0), 1e-3, "the whole slide without the keys")
	}

	@Test
	fun `nobody sneaks to a warp's click beside a cactus`() {
		// A corridor one wide with the cactus in its wall: the feet slide on past the launch, and an edge right beside may hold them.
		val cactus = WarpBlockInfo(WarpBlocks.HARMFUL, TransmissionFlags.PASSABLE, DoubleArray(0), "cactus")
		for (at in 0..12) {
			val grid = WalkGrid().box(-1, 99, -1, 61, 103, 1).carve(0, 100, 0, 60, 102, 0).set(at, 100, 1, cactus)
			val scan = HopScan(grid, plan(grid, cell(0, 100, 0), cell(60, 100, 0)))
			val launches = ArrayList<HopScan.Launch>()
			repeat(12) { scan.step(0.0, 0.0, WarpGear(0, 57.0), pace) { false } }
			scan.best(0.0, pace, WarpGear(0, 57.0)) {
				launches += it
				0.0
			}
			assertTrue(launches.size > 1, "cactus at $at")
			// Beside it lie the cells from the one before to the one behind it.
			for (launch in launches) assertTrue(launch.arc > at + 1.0 || launch.arc < at - 2.0 && launch.last < at - 1.0, "cactus at $at, launch from ${launch.arc} to ${launch.last}")
		}
	}

	@Test
	fun `a launch lasts as long as its target stays in sight`() {
		// On a terrace along a wall, down some steps and back behind it; a gap over a pit shows the end of the way for three blocks.
		val grid = WalkGrid().box(-5, 99, -3, 25, 99, 30).box(-5, 100, -3, 14, 103, 1).box(-5, 100, 2, 20, 107, 8).carve(3, 99, 2, 5, 107, 8)
		for (step in 0..2) grid.box(15 + step, 100, -3, 15 + step, 102 - step, 1)
		val scan = HopScan(grid, plan(grid, cell(0, 104, 0), cell(4, 100, 20)))
		repeat(4) { scan.step(0.0, 0.0, WarpGear(0, 57.0), pace) { false } }
		val launches = ArrayList<HopScan.Launch>()
		scan.best(0.0, pace, WarpGear(0, 57.0)) {
			launches += it
			0.0
		}
		val edge = assertNotNull(launches.firstOrNull { BlockPos.getZ(it.hop.target) > 8 }, launches.joinToString { "${it.arc} to ${it.landingArc}" })
		assertTrue(edge.last in 3.5..5.5, "from ${edge.arc} until ${edge.last}, the gap ends at 5.5")
		// Feet that would have to stand for one take another, or none that they get past.
		assertNull(scan.best(0.0, pace, WarpGear(0, 57.0)) { null })
		assertTrue(scan.best(0.0, pace, WarpGear(0, 57.0)) { if (it === edge) 0.0 else 40.0 } === edge)
	}

	private companion object {
		/** Three snow layers: collision top 0.25. */
		val SNOW_3 = snow(0.25)
		/** Vanilla keeps this much of the run per tick on normal ground. */
		const val KEEP = 0.546

		fun snow(top: Double) = WarpBlockInfo(WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.PASSABLE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, top, 1.0), "snow")
	}
}
