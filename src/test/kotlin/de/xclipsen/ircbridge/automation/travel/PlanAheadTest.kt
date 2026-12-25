package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.world.phys.AABB
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Planning while the feet go on: [TravelPlanner], ways joined ahead of the feet ([WalkPath.joined]) and what goes on along them. */
class PlanAheadTest {
	/** A way of slabs, steps and corners between walls, 60 blocks along x. */
	private val grid = WalkGrid.floor(x0 = -5, x1 = 70, z0 = -12, z1 = 12).also { grid ->
		for (x in 8..56 step 12) grid.box(x, 100, -12, x, 103, if (x % 24 == 8) 6 else -8).box(x, 100, if (x % 24 == 8) 10 else -4, x, 103, 12)
		grid.box(13, 100, -12, 15, 100, 12, WalkGrid.SLAB).box(38, 100, -12, 39, 100, 12, WalkGrid.SNOW_4)
	}
	private val start = cell(0, 100, 0)
	private val goal = cell(64, 100, 0)

	private fun way(from: Long, to: Long): WalkPath.Raw = assertNotNull(WalkSearch(grid, from, to).also { it.runAll() }.partialPath())

	private class Tick(val x: Double, val y: Double, val z: Double, val yaw: Float, val keys: List<Any>)

	/** The feet from the start of [path] on; in tick [swapAt] they go on along the way [swap] makes of theirs. */
	private fun walk(path: WalkPath, ticks: Int, swapAt: Int = -1, swap: ((WalkFollower) -> WalkFollower)? = null): List<Tick> {
		val body = WalkBody(grid, 0.5, 100.0, 0.5, 0.35)
		val steering = WalkSteering()
		val input = WalkSteering.Body()
		var follower = WalkFollower(grid, path)
		return (0 until ticks).map { tick ->
			if (tick == swapAt && swap != null) follower = swap(follower)
			val steer = follower.update(body.x, body.y, body.z, body.vx, body.vz, body.onGround, body.friction)
			val aim = EtherwarpRays.yawOf(steer.lookX - body.x, steer.lookZ - body.z)
			input.x = body.x
			input.y = body.y
			input.z = body.z
			input.vx = body.vx
			input.vz = body.vz
			input.onGround = body.onGround
			input.speed = body.speed / if (body.sprinting) WalkSteering.SPRINT_FACTOR else 1.0
			input.yaw = body.yaw
			input.yawSpeed = body.yawSpeed
			input.targetYaw = aim
			steering.update(grid, steer, input)
			body.turn(aim, 12.0)
			body.tick(steering.forward, steering.left, steering.jump, steering.sprint, steering.sneak)
			Tick(body.x, body.y, body.z, body.yaw, listOf(steering.forward, steering.left, steering.jump, steering.sprint, steering.sneak, steer.progress))
		}
	}

	@Test
	fun `a joined way keeps the old one up to shortly before the seam`() {
		val whole = way(start, goal)
		val seam = 40
		val leg = WalkPath.smooth(grid, WalkPath.Raw(whole.cells.copyOf(seam + 6), whole.kinds.copyOf(seam + 6), whole.cost))
		val rest = way(leg.cells[seam], goal)
		val joined = WalkPath.joined(grid, leg, seam, rest)
		assertEquals(goal, joined.cells.last())
		assertEquals(seam + rest.cells.size, joined.cells.size)
		assertContentEquals(leg.cells.copyOf(seam + 1), joined.cells.copyOf(seam + 1))
		val kept = leg.waypoints.count { it <= seam - WalkPath.MAX_SEGMENT }
		assertTrue(kept >= 3, "only $kept waypoints before the seam")
		assertContentEquals(leg.waypoints.copyOf(kept), joined.waypoints.copyOf(kept))
		for (i in 0 until kept) assertEquals(leg.arcs[i], joined.arcs[i], 1e-9)
		// Nothing more to add: the goal lay on the old way.
		assertEquals(seam + 1, WalkPath.joined(grid, leg, seam, way(leg.cells[seam], leg.cells[seam])).cells.size)
	}

	@Test
	fun `neither feet nor view notice a way that is joined ahead of them`() {
		val whole = way(start, goal)
		val cut = 50
		val leg = WalkPath.smooth(grid, WalkPath.Raw(whole.cells.copyOf(cut), whole.kinds.copyOf(cut), whole.cost))
		// How the feet go along the leg until its end comes near.
		val alone = walk(leg, 200)
		val near = alone.indexOfFirst { (it.keys.last() as Double) > leg.length - 12.0 }
		assertTrue(near > 40)
		for (swapAt in listOf(3, 10, 17, 25, 31)) {
			val progress = alone[swapAt - 1].keys.last() as Double
			val seam = leg.cellAt(progress + 12.0)
			val run = walk(leg, near, swapAt) { old ->
				val joined = WalkPath.joined(grid, leg, seam, way(leg.cells[seam], goal))
				old.goOn(grid, joined, WalkPhysics.VANILLA, shared = true)
			}
			// The new way may take another line from the seam on; up to 8 blocks before it, the view's look ahead, nothing changes.
			val same = alone.indexOfFirst { (it.keys.last() as Double) > leg.cellArc(seam) - 8.0 }
			for (tick in 0 until minOf(near, same)) {
				assertEquals(alone[tick].x, run[tick].x, 1e-6, "x in tick $tick, swapped in $swapAt")
				assertEquals(alone[tick].z, run[tick].z, 1e-6, "z in tick $tick, swapped in $swapAt")
				assertEquals(alone[tick].yaw, run[tick].yaw, 1e-3f, "view in tick $tick, swapped in $swapAt")
				assertEquals(alone[tick].keys.dropLast(1), run[tick].keys.dropLast(1), "keys in tick $tick, swapped in $swapAt")
			}
		}
	}

	@Test
	fun `a way that begins a little behind the feet is walked on from where they are`() {
		val path = WalkPath.smooth(grid, way(start, goal))
		val before = walk(path, 60)
		val run = walk(path, 60, swapAt = 14) { old ->
			val at = before[11]
			val from = assertNotNull(WalkCells.standingCell(grid, at.x, at.y, at.z))
			old.goOn(grid, WalkPath.smooth(grid, way(from, goal)), WalkPhysics.VANILLA, shared = false)
		}
		for (tick in 1 until 60) {
			val step = kotlin.math.hypot(run[tick].x - run[tick - 1].x, run[tick].z - run[tick - 1].z)
			val usual = kotlin.math.hypot(before[tick].x - before[tick - 1].x, before[tick].z - before[tick - 1].z)
			if (tick in 14..20) assertTrue(step > usual * 0.8, "slows down to $step in tick $tick, else $usual")
		}
		assertTrue((run.last().keys.last() as Double) > 20.0)
	}

	@Test
	fun `launches found before the seam stay when the way grows`() {
		// Forty blocks of tunnel, of which the first leg knows half.
		val tunnel = WalkGrid().box(-1, 99, -2, 61, 103, 2).carve(0, 100, -1, 60, 102, 1)
		val pace = HopScan.Pace(ticksPerBlock = 1.2, etherwarpTicks = 11.0, transmissionTicks = 8.0)
		val gear = WarpGear(-1, 0.0, 0, 12.0)
		val whole = assertNotNull(WalkSearch(tunnel, cell(0, 100, 0), cell(60, 100, 0)).also { it.runAll() }.partialPath())
		val leg = WalkPath.smooth(tunnel, WalkPath.Raw(whole.cells.copyOf(36), whole.kinds.copyOf(36), whole.cost))
		val scan = HopScan(tunnel, leg)
		repeat(6) { scan.step(0.0, 0.0, gear, pace) { false } }
		val found = assertNotNull(scan.best(0.0, pace))
		val joined = WalkPath.joined(tunnel, leg, 30, assertNotNull(WalkSearch(tunnel, leg.cells[30], cell(60, 100, 0)).also { it.runAll() }.partialPath()))
		val next = scan.goOn(joined, 30)
		assertTrue(next.isReady, "no need to look again")
		assertSame(found, next.best(0.0, pace))
		assertNull(scan.goOn(joined, found.hop.pathIndex - 1).best(0.0, pace) { it === found })
	}

	private fun await(job: TravelPlanner.Job): TravelPlanner.Job {
		val end = System.nanoTime() + 10_000_000_000L
		while (!job.isDone && System.nanoTime() < end) Thread.sleep(1)
		return job
	}

	@Test
	fun `the planner searches off the caller's thread`() {
		var thread = ""
		val job = await(
			TravelPlanner.submit {
				thread = Thread.currentThread().name
				WalkSearch(grid, start, goal)
			},
		)
		assertEquals("xclipsen-travel-planner", thread)
		val search = assertNotNull(job.result)
		assertTrue(search.found)
		assertEquals(way(start, goal).cost, search.costOf(goal), 1e-9)
	}

	@Test
	fun `a search that trips over a changing block is tried again, and one nobody wants ends`() {
		var tries = 0
		val job = await(
			TravelPlanner.submit {
				if (++tries < 3) throw IllegalStateException("palette changed")
				WalkSearch(grid, start, goal)
			},
		)
		assertNotNull(job.result)
		assertTrue(await(TravelPlanner.submit { throw IllegalStateException("always") }).failed)
		// One that would never end.
		val endless = TravelPlanner.submit { WalkSearch({ _, _, _ -> Thread.sleep(1).let { WalkGrid.AIR } }, start, goal) }
		endless.cancel()
		assertTrue(await(TravelPlanner.submit { WalkSearch(grid, start, goal) }).isDone, "the next one gets its turn")
		assertNull(endless.result)
	}

	@Test
	fun `the planner sees players where they were when it was asked`() {
		val players = PlayerCells()
		val nobody = AABB(-9.0, 0.0, -9.0, -8.0, 1.0, -8.0)
		players.set(listOf(AABB(1.2, 100.0, 0.2, 1.8, 101.8, 0.8)), nobody)
		val then = players.copy().over(grid)
		players.set(emptyList(), nobody)
		assertFalse(WalkCells.passable(then.flags(1, 100, 0)))
		assertTrue(WalkCells.passable(players.over(grid).flags(1, 100, 0)))
	}
}
