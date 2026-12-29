package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.PadFixtures.PORTAL
import de.xclipsen.ircbridge.automation.travel.PadFixtures.SLIME
import de.xclipsen.ircbridge.automation.travel.PadFixtures.blocksOf
import de.xclipsen.ircbridge.automation.travel.PadFixtures.clearance
import de.xclipsen.ircbridge.automation.travel.PadFixtures.field
import de.xclipsen.ircbridge.automation.travel.PadFixtures.pad
import de.xclipsen.ircbridge.automation.travel.PadFixtures.path
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pads as walls ([PadGuard]) and as rides ([PadRides]) on the small worlds of [PadFixtures]. */
class PadGuardTest {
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
	fun `a search leads past a pad along its rim only where nothing else leads on`() {
		val guard = PadGuard(listOf(pad()))
		fun past(grid: WalkGrid, from: Long, to: Long): WalkPath? {
			val cells = guard.past(grid, from, to)
			val search = WalkSearch(cells, from, to, floorCost = cells::price)
			if (search.runAll() != WalkSearch.Status.FOUND) return null
			val raw = search.partialPath()!!
			return WalkPath.smooth(cells.along(raw.cells), raw)
		}
		val from = cell(0, 100, 0)
		val to = cell(24, 100, 0)
		val round = assertNotNull(past(field(), from, to))
		assertTrue(clearance(round) >= 2.3 && round.length < 27.0, "the way round it is no other: ${clearance(round)} beside it, ${round.length} blocks")
		// Between walls: a whole block stays free beside the pad, or only half of one.
		fun corridor(wide: Int) = field().box(-20, 100, -wide - 1, 40, 103, -wide - 1).box(-20, 100, wide + 1, 40, 103, wide + 1)
		assertNull(path(guard.plan(corridor(3)), from, to))
		assertTrue(clearance(assertNotNull(past(corridor(3), from, to))) >= 1.3)
		assertNull(past(corridor(2), from, to))
	}

	@Test
	fun `a fall through the rim costs as much as standing there`() {
		// A platform ten up that ends beside the pad, which hangs halfway down: off its end the fall goes along it.
		val guard = PadGuard(listOf(pad(dy = 6)))
		val from = cell(8, 110, -6)
		val to = cell(8, 100, 1)
		fun way(grid: WalkGrid): LongArray? {
			val cells = guard.past(grid, from, to)
			val search = WalkSearch(cells, from, to, floorCost = cells::price, passing = cells::passing, physics = WalkPhysics(safeFallDistance = 20.0))
			return if (search.runAll() == WalkSearch.Status.FOUND) search.partialPath()!!.cells else null
		}
		assertFalse(fellAt(assertNotNull(way(WalkGrid.floor().box(5, 100, -8, 8, 109, -2))), 8), "a step aside is not that far")
		val narrow = WalkGrid.floor().box(8, 100, -8, 8, 109, -2).box(7, 100, -9, 7, 115, -2).box(9, 100, -9, 9, 115, -2).box(8, 100, -9, 8, 115, -9)
		assertTrue(fellAt(assertNotNull(way(narrow)), 8), "nowhere else")
	}

	/** The way [cells] drops several blocks into the column at [x]. */
	private fun fellAt(cells: LongArray, x: Int): Boolean =
		(1 until cells.size).any { BlockPos.getX(cells[it]) == x && BlockPos.getY(cells[it - 1]) - BlockPos.getY(cells[it]) > 3 }

	@Test
	fun `feet that fall through the rim of a pad under way see it open, and only there`() {
		// The pad hangs halfway down beside the fall: feet and landing are outside of its margin.
		val guard = PadGuard(listOf(pad(dy = 4)))
		val cells = guard.along(field(), longArrayOf(cell(7, 110, 0), cell(8, 100, 0)))
		fun isOpen(cells: WarpCells, x: Int): Boolean = cells.info(x, 104, 0) !== WarpBlocks.UNKNOWN_INFO
		assertFalse(isOpen(guard.plan(field()), 8))
		assertTrue(isOpen(cells, 8))
		assertFalse(isOpen(cells, 9), "closer to it")
		assertFalse(isOpen(cells, 14), "the other side")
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
	fun `a deep drop inside a pad's margin counts what a miss comes down on`() {
		// The only ways off a ledge three up are the drops along the pad.
		fun leaves(dx: Int, beside: WarpBlockInfo = WalkGrid.STONE): Boolean {
			val grid = WalkGrid.floor().box(9, 99, -4, 9, 99, 4, beside).box(10 + dx, 100, -1, 12 + dx, 100, 1, SLIME).box(8, 100, 0, 8, 102, 0).box(7, 100, -1, 7, 105, 1)
			val start = cell(8, 103, 0)
			return path(PadGuard(listOf(pad(dx = dx, dy = 1))).plan(grid, start), start, cell(0, 100, 0)) != null
		}
		assertTrue(leaves(0), "a miss ends on the floor beside the pad")
		assertFalse(leaves(-1), "a miss ends on the pad")
		assertFalse(leaves(0, WalkGrid.LAVA))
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
	fun `feet on a way beside a pad keep what the way opened, and nothing more`() {
		val guard = PadGuard(listOf(pad()))
		val way = longArrayOf(cell(9, 100, 0), cell(8, 100, 0), cell(7, 100, 0), cell(0, 100, 0))
		// The feet are out of the margin by now: the way behind and before them is still one.
		val cells = guard.along(field(), way)
		for (x in 7..9) assertTrue(WalkCells.standable(cells, x, 100, 0), "x $x")
		for (x in 10..12) assertFalse(WalkCells.standable(cells, x, 100, 0), "x $x")
		assertFalse(WalkCells.standable(guard.along(field(), longArrayOf(cell(0, 100, 0))), 9, 100, 0), "no way leads there")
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
		val grid = WalkGrid.floor().box(10, 99, -1, 12, 99, 1, SLIME).box(-10, 100, 5, -10, 103, 9, PORTAL)
		val guard = TravelPads.guard(IslandType.UNKNOWN, blocksOf(grid))
		assertTrue(guard.closed(8, 100, 0))
		assertTrue(guard.closed(-12, 100, 7))
		assertTrue(clearance(assertNotNull(path(guard.plan(grid), cell(0, 100, 0), cell(24, 100, 0)))) >= 2.3)
		// Straight through the portal, were it not for the guard.
		assertFalse(WalkCells.standable(guard.plan(grid), -10, 100, 7))
		assertTrue(WalkCells.standable(grid, -10, 100, 7))
	}

	@Test
	fun `only the pad a trip begins beside gives way, and only as far as the feet are from it`() {
		// A ride at x 10..12 and an exit at 15..17: the cells between them are in both margins.
		val grid = field().box(15, 99, -1, 17, 99, 1, SLIME)
		val guard = PadGuard(listOf(pad(), pad(PadKind.EXIT, lands = null, dx = 5)))
		for (start in listOf(cell(9, 100, 0), cell(11, 100, 0))) {
			val cells = guard.plan(grid, start)
			for (x in 13..19) assertFalse(WalkCells.standable(cells, x, 100, 0), "x $x, start $start")
			assertNull(path(cells, start, cell(16, 100, 0)))
		}
		assertFalse(WalkCells.standable(guard.plan(grid, cell(9, 100, 0)), 10, 100, 0), "beside the ride: not onto it")
		assertTrue(WalkCells.standable(guard.plan(grid, cell(11, 100, 0)), 10, 100, 0), "on the ride: off it")
		// Two boxes of the list over each other are one pad (the ship in the Hub).
		val ship = PadGuard(listOf(pad(PadKind.EXIT, null), pad(PadKind.EXIT, null, dx = 1)))
		assertNotNull(path(ship.plan(field(), cell(9, 100, 0)), cell(9, 100, 0), cell(0, 100, 0)))
		assertNotNull(path(ship.plan(field(), cell(12, 100, 2)), cell(12, 100, 2), cell(0, 100, 0)))
	}

	@Test
	fun `an exit never gives way itself`() {
		val grid = field()
		val guard = PadGuard(listOf(pad(PadKind.EXIT, lands = null)))
		assertNull(path(guard.plan(grid, cell(24, 100, 0), cell(11, 100, 0)), cell(24, 100, 0), cell(11, 100, 0)), "a goal on it")
		// Feet on it: their own cell and the ones beside the pad, never another of its cells.
		val inside = guard.plan(grid, cell(11, 100, 0))
		assertTrue(WalkCells.standable(inside, 11, 100, 0))
		for ((x, z) in listOf(10 to 0, 12 to 0, 11 to -1, 11 to 1)) assertFalse(WalkCells.standable(inside, x, 100, z), "$x $z")
		// From its edge they get off it.
		assertNotNull(path(guard.plan(grid, cell(10, 100, 0)), cell(10, 100, 0), cell(0, 100, 0)))
		// A goal on a ride is one the player set there.
		assertNotNull(path(PadGuard(listOf(pad())).plan(grid, cell(24, 100, 0), cell(11, 100, 0)), cell(24, 100, 0), cell(11, 100, 0)))
	}

	@Test
	fun `a trip that begins on a ledge above a pad does not lead down onto it`() {
		// A ledge two above the floor whose edge is over the patch.
		val grid = field().box(0, 101, -20, 10, 101, 20)
		val guard = PadGuard(listOf(pad()))
		val start = cell(10, 102, 0)
		val cells = guard.plan(grid, start)
		assertTrue(WalkCells.standable(cells, start))
		for (x in 10..12) assertFalse(WalkCells.standable(cells, x, 100, 0), "x $x")
		val down = assertNotNull(path(cells, start, cell(24, 100, 0)))
		val point = DoubleArray(3)
		var arc = 0.0
		while (arc <= down.length) {
			down.pointAt(arc, point)
			assertTrue(point[1] > 101.0 || PadFixtures.distance(point[0], point[2]) >= 0.5, "${point.toList()}")
			arc += 0.05
		}
	}

	@Test
	fun `slime in no list gives way only to feet that stand on it now`() {
		val grid = field()
		val guard = PadGuard(emptyList(), blocksOf(grid))
		assertNotNull(path(guard.plan(grid, cell(11, 100, 0)), cell(11, 100, 0), cell(24, 100, 0)), "it did nothing")
		assertNull(path(guard.plan(grid, cell(24, 100, 0), cell(11, 100, 0)), cell(24, 100, 0), cell(11, 100, 0)), "a goal on it")
		// The patch is one pad although every block came alone.
		assertNotNull(path(guard.plan(grid, cell(9, 100, 0)), cell(9, 100, 0), cell(24, 100, 0)))
		// A floor over it, as over a square in the Rift.
		val covered = field().box(-20, 100, -20, 40, 100, 20)
		val under = PadGuard(emptyList(), blocksOf(covered))
		assertNotNull(path(under.plan(covered, cell(11, 101, 0)), cell(11, 101, 0), cell(24, 101, 0)), "over it")
		assertNull(path(under.plan(covered, cell(24, 101, 0), cell(11, 101, 0)), cell(24, 101, 0), cell(11, 101, 0)), "a goal over it")
	}

	@Test
	fun `a pad in a section that loads later is seen in the next tick`() {
		val grid = WalkGrid.floor().box(17, 99, -1, 19, 99, 1, SLIME)
		var loadedTo = 16
		var asked = 0
		val guard = PadGuard(emptyList(), blocksOf(grid, { loadedTo }) { asked++ })
		assertFalse(guard.closed(15, 100, 0))
		assertFalse(guard.closed(14, 100, 0))
		// Nothing but the end of the loaded world changed: neither another plan nor another section is needed.
		loadedTo = 32
		guard.refresh()
		assertTrue(guard.closed(15, 100, 0))
		assertTrue(guard.closed(18, 100, 0))
		// Sections that are there are read once.
		for (x in 0..15) guard.closed(x, 100, 0)
		asked = 0
		repeat(3) {
			guard.refresh()
			for (x in 0..15) guard.closed(x, 100, 0)
		}
		assertEquals(0, asked)
	}

	@Test
	fun `without the list every cell is closed`() {
		val guard = PadGuard(null)
		assertTrue(guard.closed(0, 100, 0))
		assertNull(path(guard.plan(field(), cell(0, 100, 0), cell(-10, 100, 0)), cell(0, 100, 0), cell(-10, 100, 0)))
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
}
