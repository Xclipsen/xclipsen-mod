package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.AABB
import kotlin.math.hypot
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

	private fun raw(grid: WalkGrid, from: Long, to: Long): WalkPath.Raw = assertNotNull(WalkSearch(grid, from, to).also { it.runAll() }.partialPath())

	private fun way(from: Long, to: Long): WalkPath = WalkPath.smooth(grid, raw(grid, from, to))

	/** The first [size] cells of [raw], as a leg knows them. */
	private fun leg(grid: WalkGrid, raw: WalkPath.Raw, size: Int): WalkPath = WalkPath.smooth(grid, WalkPath.Raw(raw.cells.copyOf(size), raw.kinds.copyOf(size), raw.cost, raw.stepHeight))

	private class Tick(val x: Double, val y: Double, val z: Double, val yaw: Float, val keys: List<Any>)

	/** The feet from the start of [path] on, moving at [speed] along x; in tick [swapAt] they go on along the way [swap] makes of theirs. */
	private fun walk(path: WalkPath, ticks: Int, swapAt: Int = -1, grid: WalkGrid = this.grid, speed: Double = 0.0, swap: ((WalkFollower) -> WalkFollower)? = null): List<Tick> {
		val body = WalkBody(grid, 0.5, 100.0, 0.5, 0.35).also { it.vx = speed }
		val steering = WalkSteering(grid, java.util.Random(1L))
		val input = WalkSteering.Body()
		var follower = WalkFollower(grid, path)
		return (0 until ticks).map { tick ->
			if (tick == swapAt && swap != null) follower = swap(follower)
			val steer = follower.update(body.x, body.y, body.z, body.vx, body.vz, body.onGround, body.friction)
			val aim = EtherwarpRays.yawOf(steer.lookX - body.x, steer.lookZ - body.z)
			body.read(input, aim, WalkPhysics.VANILLA)
			steering.update(steer, input)
			body.turn(aim, 12.0)
			body.tick(steering.forward, steering.left, steering.jump, steering.sprint, steering.sneak)
			Tick(body.x, body.y, body.z, body.yaw, listOf(steering.forward, steering.left, steering.jump, steering.sprint, steering.sneak, steer.progress))
		}
	}

	@Test
	fun `a joined way keeps the old one up to shortly before the seam`() {
		val seam = 40
		val leg = leg(grid, raw(grid, start, goal), seam + 6)
		val rest = way(leg.cells[seam], goal)
		val joined = WalkPath.joined(grid, leg, seam, rest)
		assertEquals(goal, joined.cells.last())
		assertEquals(seam + rest.cells.size, joined.cells.size)
		assertContentEquals(leg.cells.copyOf(seam + 1), joined.cells.copyOf(seam + 1))
		val kept = leg.waypoints.count { it <= seam - WalkPath.MAX_SEGMENT }
		assertTrue(kept >= 3, "only $kept waypoints before the seam")
		assertContentEquals(leg.waypoints.copyOf(kept), joined.waypoints.copyOf(kept))
		for (i in 0 until kept) assertEquals(leg.arcs[i], joined.arcs[i], 1e-9)
		// Only around the seam it is smoothed again, with the same result as all of it.
		val whole = WalkPath.smooth(grid, WalkPath.Raw(joined.cells, joined.kinds, joined.cost, WalkPhysics.VANILLA.stepHeight))
		assertContentEquals(whole.waypoints, joined.waypoints)
		assertContentEquals(whole.feet, joined.feet)
		// Nothing more to add: the goal lay on the old way.
		assertEquals(seam + 1, WalkPath.joined(grid, leg, seam, way(leg.cells[seam], leg.cells[seam])).cells.size)
	}

	@Test
	fun `a new way that leads back turns off where it meets the old one`() {
		// A wall beside the line: the way to the goal behind it leaves the line at x 12 or before, the leg went on to x 30.
		val walled = WalkGrid.floor().box(13, 100, 2, 40, 103, 2)
		val leg = WalkPath.smooth(walled, raw(walled, start, cell(30, 100, 0)))
		val back = WalkPath.smooth(walled, raw(walled, leg.cells.last(), cell(20, 100, 6)))
		val seam = leg.cells.lastIndex
		val turn = assertNotNull(WalkPath.meeting(leg, 6, back))
		assertTrue(turn in 7..14, "turns off at cell $turn")
		val joined = WalkPath.joined(walled, leg, turn, back)
		assertEquals(cell(20, 100, 6), joined.cells.last())
		assertContentEquals(leg.cells.copyOf(7), joined.cells.copyOf(7))
		assertEquals(joined.cells.size, joined.cells.distinct().size, "no cell twice")
		assertTrue(joined.length < 30.0, "${joined.length} blocks")
		assertTrue(WalkPath.joined(walled, leg, seam, back).length > 50.0)
		// Faster than the search: from the first cell ahead on that both pass.
		val on = way(leg.cells[4], goal)
		assertEquals(9, WalkPath.meeting(way(start, goal), 9, on))
		assertNull(WalkPath.meeting(leg, 9, WalkPath.smooth(walled, raw(walled, cell(0, 100, 5), cell(9, 100, 5)))))
	}

	@Test
	fun `a way that leads back past the feet still turns off ahead of them`() {
		val open = WalkGrid.floor()
		val leg = WalkPath.smooth(open, raw(open, start, cell(30, 100, 0)))
		val back = WalkPath.smooth(open, raw(open, cell(12, 100, 0), cell(1, 100, 4)))
		val ahead = 7
		val turn = assertNotNull(WalkPath.meeting(leg, ahead, back))
		// The feet get there before they turn, and are not suddenly blocks off a line that never goes there.
		val joined = WalkPath.joined(open, leg, turn, back, ahead)
		assertTrue(turn in joined.waypoints.toList(), "waypoints ${joined.waypoints.toList()}")
		assertEquals(turn.toDouble(), joined.cellArc(turn), 1e-9)
		assertFalse(turn in WalkPath.joined(open, leg, turn, back).waypoints.toList(), "with no feet on it the line is pulled taut")
	}

	@Test
	fun `feet on a way that turns back over itself follow it back`() {
		// In the tunnel the look ahead ([WalkPace]) has walls to run into.
		val tunnel = WalkGrid.floor().box(-20, 100, 1, 40, 102, 1).box(-20, 100, -1, 40, 102, -1)
		for (open in listOf(WalkGrid.floor(), tunnel)) for (out in 1..6) for (speed in listOf(0.0, 0.3, 0.6)) {
			val leg = WalkPath.smooth(open, raw(open, start, cell(30, 100, 0)))
			val back = WalkPath.smooth(open, raw(open, leg.cells[out], cell(-20, 100, 0)))
			val ticks = walk(WalkPath.joined(open, leg, out, back, out), 200, grid = open, speed = speed)
			val there = ticks.indexOfFirst { it.x < -18.0 }
			assertTrue(there in 0..70, "$out blocks out at $speed: there in tick $there, at last at ${ticks.last().x}")
		}
	}

	@Test
	fun `feet beside their way go back onto it further on`() {
		val old = way(start, goal)
		val feet = cell(20, 100, -6)
		val back = WalkSearch(grid, feet, goals = LongOpenHashSet(old.cells, 22, old.cells.size - 22), maxBlocks = 24.0).also { it.runAll() }
		assertTrue(back.found)
		val short = WalkPath.smooth(grid, assertNotNull(back.partialPath()))
		val onto = old.cells.indexOf(short.cells.last())
		assertTrue(onto >= 22 && short.cells.size < 12, "onto cell $onto in ${short.cells.size} cells")
		val joined = WalkPath.joined(grid, short, short.cells.size - 1, old)
		assertEquals(feet, joined.cells.first())
		assertContentEquals(old.cells.copyOfRange(onto, old.cells.size), joined.cells.copyOfRange(short.cells.size - 1, joined.cells.size))
	}

	@Test
	fun `the rest of a way is the same as smoothed anew`() {
		val path = way(start, goal)
		for (from in 0 until path.cells.size) {
			val rest = path.cells.copyOfRange(from, path.cells.size)
			val kinds = path.kinds.copyOfRange(from, path.cells.size).also { it[0] = WalkCells.WALK.toByte() }
			assertContentEquals(WalkPath.smooth(grid, WalkPath.Raw(rest, kinds, 0.0, WalkPhysics.VANILLA.stepHeight)).waypoints, path.tail(grid, from).waypoints, "from cell $from")
		}
	}

	/** Nothing is known from x [border] on, as behind the last loaded chunk. */
	private fun knownUpTo(grid: WalkGrid, border: Int) = WarpCells { x, y, z ->
		if (x >= border) WarpBlocks.UNKNOWN_INFO else grid.info(x, y, z)
	}

	@Test
	fun `a leg ends where the whole way looks shortest, not where the goal is nearest`() {
		// The straight line to the goal runs into a dead end whose back wall stands just before the border; a way round leaves at z -12.
		val pocket = WalkGrid.floor(x0 = -5, x1 = 80, z0 = -20, z1 = 20).box(4, 100, 3, 30, 103, 3).box(4, 100, -3, 30, 103, -3).box(30, 100, -3, 30, 103, 20)
		val far = cell(70, 100, 0)
		val search = WalkSearch(knownUpTo(pocket, 32), cell(0, 100, 0), far)
		assertEquals(WalkSearch.Status.EXHAUSTED, search.runAll())
		assertTrue(search.leadsOn)
		val leg = assertNotNull(search.partialPath())
		assertEquals(31, BlockPos.getX(leg.cells.last()), "ends at the border")
		assertTrue(BlockPos.getZ(leg.cells.last()) <= -4, "outside the pocket")
		// The trip turned back from there before: the next best border, and the same one again when there is no other.
		val chunk = BlockPos.getZ(leg.cells.last()) shr 4
		fun turnedBack(vararg chunks: Int): Long {
			val seen = LongOpenHashSet(LongArray(chunks.size) { ChunkPos.pack(2, chunks[it]) })
			val again = WalkSearch(knownUpTo(pocket, 32), cell(0, 100, 0), far, seen = seen).also { it.runAll() }
			assertTrue(again.leadsOn)
			return assertNotNull(again.partialPath()).cells.last()
		}
		assertTrue(BlockPos.getZ(turnedBack(chunk, chunk + 1)) <= chunk shl 4)
		assertEquals(leg.cells.last(), turnedBack(-2, -1, 0, 1))
		// Nothing leads on from a closed room: as near to the goal as it goes.
		val room = WalkGrid.floor().box(-4, 100, -4, 20, 102, 4).carve(-3, 100, -3, 19, 102, 3)
		val shut = WalkSearch(knownUpTo(room, 32), cell(0, 100, 0), far).also { it.runAll() }
		assertFalse(shut.leadsOn)
		assertEquals(cell(19, 100, 0), assertNotNull(shut.partialPath()).cells.last())
	}

	@Test
	fun `a known way to a goal in the loaded world is worth a detour`() {
		// A wall between start and goal, and 18 blocks behind the start the world ends: by the straight line 48 blocks, by what such ways cost 73.
		fun search(end: Int, price: Double): WalkSearch {
			val grid = WalkGrid.floor(x0 = -40, x1 = 30, z0 = -60, z1 = 40).box(4, 100, end, 4, 104, 40)
			val known = WarpCells { x, y, z -> if (x < -16) WarpBlocks.UNKNOWN_INFO else grid.info(x, y, z) }
			return WalkSearch(known, cell(2, 100, 0), cell(7, 100, 0), beyondPrice = price).also { it.runAll() }
		}
		assertTrue(search(-25, WalkSearch.BEYOND_COST).leadsOn, "as to a goal out of sight")
		assertTrue(search(-25, WalkSearch.AROUND_COST).found, "round the wall it is about 60")
		val far = search(-50, WalkSearch.AROUND_COST)
		assertTrue(far.leadsOn, "but not 110")
		assertTrue(checkNotNull(far.promise) in 65.0..80.0, "${far.promise}")
		val round = search(-50, Double.POSITIVE_INFINITY)
		assertTrue(round.found && !round.nowhere, "unless only a known way will do")
	}

	@Test
	fun `a cut search goes on from its open edge`() {
		// The goal lies behind the closed end of the hall; the way to it is longer than the search may be.
		val grid = WalkGrid.floor(x0 = -100, x1 = 40, z0 = -30, z1 = 30).box(12, 100, -30, 12, 104, 29)
		val goal = cell(15, 100, -28)
		val search = WalkSearch(grid, cell(0, 100, -28), goal, maxNodes = 1_000).also { it.runAll() }
		assertTrue(search.isCut)
		val near = assertNotNull(search.partialPath()).cells.last()
		assertEquals(11, BlockPos.getX(near), "at the wall before the goal")
		search.endOpen()
		assertTrue(search.leadsOn && !search.isCut)
		val on = assertNotNull(search.partialPath()).cells.last()
		assertTrue(BlockPos.getZ(on) > BlockPos.getZ(near) + 10, "along the wall to ${BlockPos.getX(on)},${BlockPos.getZ(on)}")
	}

	@Test
	fun `a cell near the goal will do when no way leads onto it`() {
		val pillar = WalkGrid.floor().box(20, 100, 0, 20, 102, 0)
		val top = TravelGoal.Near(20.5, 103.0, 0.5, 4.0)
		fun search(goal: TravelGoal) = WalkSearch(pillar, start, goals = goal.cells, instead = goal::detour).also { it.runAll() }
		val near = search(top)
		assertTrue(near.found)
		assertTrue(top.contains(assertNotNull(near.partialPath()).cells.last()))
		assertFalse(search(TravelGoal.Near(20.5, 103.0, 0.5, 1.0)).found, "nothing within a block")
		// Where a way leads onto it, it goes there and does not stop beside it.
		val open = TravelGoal.Near(12.5, 100.0, 0.5, 4.0)
		assertEquals(cell(12, 100, 0), assertNotNull(search(open).partialPath()).cells.last())
	}

	@Test
	fun `neither feet nor view notice a way that is joined ahead of them`() {
		val leg = leg(grid, raw(grid, start, goal), 50)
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
		val path = way(start, goal)
		val before = walk(path, 60)
		val run = walk(path, 60, swapAt = 14) { old ->
			val at = before[11]
			val from = assertNotNull(WalkCells.standingCell(grid, at.x, at.y, at.z))
			old.goOn(grid, way(from, goal), WalkPhysics.VANILLA, shared = false)
		}
		for (tick in 1 until 60) {
			val step = hypot(run[tick].x - run[tick - 1].x, run[tick].z - run[tick - 1].z)
			val usual = hypot(before[tick].x - before[tick - 1].x, before[tick].z - before[tick - 1].z)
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
		val leg = leg(tunnel, raw(tunnel, cell(0, 100, 0), cell(60, 100, 0)), 36)
		val scan = HopScan(tunnel, leg)
		repeat(6) { scan.step(0.0, 0.0, gear, pace) { false } }
		val found = assertNotNull(scan.best(0.0, pace, gear))
		val joined = WalkPath.joined(tunnel, leg, 30, WalkPath.smooth(tunnel, raw(tunnel, leg.cells[30], cell(60, 100, 0))))
		val next = scan.goOn(joined, 30)
		assertTrue(next.isReady, "no need to look again")
		assertSame(found, next.best(0.0, pace, gear))
		assertNull(next.best(0.0, pace, WarpGear(0, 57.0)), "no mana for a transmission any more")
		assertNull(scan.goOn(joined, found.hop.pathIndex - 1).best(0.0, pace, gear) { if (it === found) 0.0 else null })
	}

	private fun <T : Any> await(job: TravelPlanner.Job<T>): TravelPlanner.Job<T> {
		val end = System.nanoTime() + 10_000_000_000L
		while (!job.isDone && System.nanoTime() < end) Thread.sleep(1)
		return job
	}

	@Test
	fun `the planner searches off the caller's thread`() {
		var thread = ""
		val job = await(
			TravelPlanner.submit<WalkSearch> {
				thread = Thread.currentThread().name
				search(WalkSearch(grid, start, goal))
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
			TravelPlanner.submit<WalkSearch> {
				if (++tries < 3) throw IllegalStateException("palette changed")
				search(WalkSearch(grid, start, goal))
			},
		)
		assertNotNull(job.result)
		assertTrue(await(TravelPlanner.submit<WalkSearch> { throw IllegalStateException("always") }).failed)
		// One over an endless floor.
		val endless = TravelPlanner.submit<WalkSearch> { search(WalkSearch({ _, y, _ -> grid.info(0, y, 0) }, start, cell(0, 200, 0), maxNodes = Int.MAX_VALUE)) }
		endless.cancel()
		assertTrue(await(TravelPlanner.submit<WalkSearch> { search(WalkSearch(grid, start, goal)) }).isDone, "the next one gets its turn")
		assertNull(endless.result)
	}

	@Test
	fun `a search that only makes something better gives way to the next one`() {
		val extra = TravelPlanner.submit<WalkSearch>(isExtra = true) { search(WalkSearch({ _, y, _ -> grid.info(0, y, 0) }, start, cell(0, 200, 0), maxNodes = Int.MAX_VALUE)) }
		assertFalse(extra.isCancelled)
		val next = TravelPlanner.submit<WalkSearch> { search(WalkSearch(grid, start, goal)) }
		assertTrue(extra.isCancelled)
		assertNotNull(await(next).result)
		TravelPlanner.submit<WalkSearch> { search(WalkSearch(grid, start, goal)) }
		assertFalse(next.isCancelled, "one that is waited for does not")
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
