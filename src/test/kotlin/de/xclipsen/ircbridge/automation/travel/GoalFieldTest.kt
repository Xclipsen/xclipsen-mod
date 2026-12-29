package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import java.util.SplittableRandom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What a [GoalField] says of the rest of a way is never more than it costs, and the search that goes by it finds the same way. */
class GoalFieldTest {
	private val bodies = listOf(
		WalkPhysics.VANILLA,
		WalkPhysics(stepHeight = 1.2, jumpStrength = 0.82, safeFallDistance = 53.0, speed = 0.4),
		WalkPhysics(stepHeight = 0.6, jumpStrength = 0.62, safeFallDistance = 6.0, speed = 0.25),
	)

	/** All chunks of [grid] around the middle, those outside [chunks] in every direction unknown. */
	private fun known(grid: WalkGrid, chunks: Int = 1): WarpCells =
		WarpCells { x, y, z -> if (x shr 4 in -chunks..<chunks && z shr 4 in -chunks..<chunks) grid.info(x, y, z) else de.xclipsen.ircbridge.automation.WarpBlocks.UNKNOWN_INFO }

	/** Nothing to warp along ladders with, an Aspect of the Void, and one with little mana left. */
	private val gears = listOf(null, ClimbWarps.Gear(12.0, 4.0, 5), ClimbWarps.Gear(8.0, 4.0, 1))

	private fun map(cells: WarpCells, physics: WalkPhysics, chunks: Int = 1, warps: ClimbWarps.Gear? = null): StandMap =
		StandMap(cells, physics, -chunks, -chunks, 2 * chunks, Array(4 * chunks * chunks) { ChunkStands.read(cells, it % (2 * chunks) - chunks, it / (2 * chunks) - chunks, 90, 130) }, warps = warps)

	private val topSlab = WarpBlockInfo(WalkGrid.STONE.flags, WalkGrid.SLAB.aotv, doubleArrayOf(0.0, 0.5, 0.0, 1.0, 1.0, 1.0), "slab")

	/** Hills, pits, walls, water, lava, stairs, slabs, top slabs, snow, soul sand and vines, all in a heap. */
	private fun heap(random: SplittableRandom): WalkGrid {
		val grid = WalkGrid(90)
		val floors = listOf(WalkGrid.STONE, WalkGrid.STONE, WalkGrid.STONE, WalkGrid.SLAB, WalkGrid.SNOW_4, WalkGrid.SOUL_SAND, WalkGrid.WATER, WalkGrid.LAVA) + WalkGrid.STAIRS
		val height = Array(8) { IntArray(8) { 96 + random.nextInt(random.nextInt(1, 9)) } }
		for (x in -16..15) for (z in -16..15) {
			val top = height[(x + 16) / 4][(z + 16) / 4] + random.nextInt(8) / 7
			if (random.nextInt(60) > 0) grid.box(x, 92, z, x, top - 1, z)
			grid.set(x, top, z, if (random.nextInt(3) > 0) WalkGrid.STONE else floors[random.nextInt(floors.size)])
		}
		repeat(random.nextInt(60)) {
			val x = random.nextInt(-16, 14)
			val y = random.nextInt(97, 108)
			val z = random.nextInt(-16, 14)
			grid.box(x, y, z, x + random.nextInt(3), y + random.nextInt(2), z + random.nextInt(3), pick(random, WalkGrid.STONE, topSlab, WalkGrid.SLAB, WalkGrid.WATER))
		}
		repeat(random.nextInt(20)) {
			val x = random.nextInt(-16, 16)
			val z = random.nextInt(-16, 16)
			for (y in random.nextInt(95, 100)..random.nextInt(100, 110)) if (grid.info(x, y, z) === WalkGrid.AIR) grid.set(x, y, z, WalkGrid.VINE)
		}
		return grid
	}

	private fun describe(cells: WarpCells, cell: Long): String =
		"${BlockPos.of(cell).toShortString()} (${LiquidCells.kind(cells, cell)}, feet ${LiquidCells.feetY(cells, cell)})"

	private fun pick(random: SplittableRandom, vararg of: WarpBlockInfo): WarpBlockInfo = of[random.nextInt(of.size)]

	private fun cells(cells: WarpCells, swims: Boolean): List<Long> =
		(-16..15).flatMap { x -> (-16..15).flatMap { z -> (91..125).map { cell(x, it, z) } } }.filter { if (swims) LiquidCells.kind(cells, it) != LiquidCells.NONE else WalkCells.standable(cells, it) }

	@Test
	fun `every place of the world is on the map, with its feet`() {
		val random = SplittableRandom(1)
		repeat(20) {
			val cells = known(heap(random))
			val map = map(cells, WalkPhysics.VANILLA)
			val places = ArrayList<Long>()
			for (index in 0 until map.size) {
				val chunk = map.chunk(index)!!
				for (stand in 0 until chunk.size) {
					val at = cell((chunk.chunkX shl 4) + (chunk.column(stand) and 15), chunk.y(stand), (chunk.chunkZ shl 4) + (chunk.column(stand) shr 4))
					places += at
					assertEquals(LiquidCells.feetY(cells, at), chunk.feet(stand) / 16.0, 0.04)
					assertEquals(LiquidCells.wet(cells, at), chunk.has(stand, ChunkStands.WET))
				}
			}
			assertEquals(cells(cells, swims = true).toSet(), places.toSet())
		}
	}

	@Test
	fun `no move costs less than the field takes it for`() {
		val random = SplittableRandom(2)
		repeat(30) { round ->
			val cells = known(heap(random))
			val physics = bodies[round % bodies.size]
			val water = WaterWay(LiquidPhysics(physics.speed))
			val gear = gears[round / bodies.size % gears.size]
			val field = GoalField(map(cells, physics, warps = gear), physics, water.least(physics.runSpeed), climbs = 1.0, leaps = 1.0)
			val climbs = WalkClimb(cells, physics, gear)
			for (from in cells(cells, swims = true)) {
				// One step of the search: whatever it settles right behind its start.
				val search = WalkSearch(cells, from, maxNodes = 40, physics = physics, climbs = climbs, water = water)
				search.runAll()
				search.forEachSettled { to, cost ->
					if (to == from || assertNotNull(search.pathTo(to)).cells.size != 2) return@forEachSettled
					assertTrue(field.price(from, to) <= cost + 0.01, "round $round: ${describe(cells, from)} -> ${describe(cells, to)} by ${search.pathTo(to)!!.kinds[1]} costs $cost, for the field ${field.price(from, to)}")
				}
			}
		}
	}

	@Test
	fun `a field that runs towards a cell knows its way and takes none for dearer than it is`() {
		val random = SplittableRandom(6)
		var alike = 0
		repeat(40) { round ->
			val cells = known(heap(random))
			val physics = bodies[round % bodies.size]
			val map = map(cells, physics)
			val places = cells(cells, swims = false)
			val goal = places[random.nextInt(places.size)]
			val start = places[random.nextInt(places.size)]
			val whole = GoalField(map, physics, null, climbs = 1.0, leaps = 1.0).also { it.begin(goal, 0.0) }
			val led = GoalField(map, physics, null, climbs = 1.0, leaps = 1.0, towards = start).also { it.begin(goal, 0.0) }
			whole.run()
			led.runTo(start)
			assertEquals(whole.least(start), led.least(start), 0.01, "round $round")
			if (whole.least(start) < Double.POSITIVE_INFINITY) alike++
			for (cell in places) assertTrue(led.least(cell) <= whole.least(cell) + 0.01, "round $round: ${describe(cells, cell)} costs ${whole.least(cell)}, led ${led.least(cell)}")
		}
		assertTrue(alike > 10, "only $alike with a way")
	}

	@Test
	fun `no leap costs less than the field takes it for`() {
		val random = SplittableRandom(4)
		var flown = 0
		repeat(12) { round ->
			val cells = known(heap(random))
			val physics = bodies[round % bodies.size]
			val field = GoalField(map(cells, physics), physics, null, climbs = null, leaps = 1.0)
			val leaps = WalkLeap(cells, physics)
			val out = LongArray(1)
			for (edge in cells(cells, swims = false)) for (direction in 0 until 8) {
				val x = BlockPos.getX(edge)
				val y = BlockPos.getY(edge)
				val z = BlockPos.getZ(edge)
				var kind = WalkCells.move(cells, x, y, z, direction, out, physics)
				if (kind == WalkCells.NONE && direction >= 4) kind = WalkCells.corner(cells, x, y, z, direction, out, physics)
				// Where a step leads on the search looks for none.
				if (kind != WalkCells.NONE && BlockPos.getY(out[0]) >= y - 1) continue
				leaps.over(x, y, z, direction) { leap, price ->
					val whole = price + WalkCells.extra(cells, BlockPos.getX(leap.to), BlockPos.getY(leap.to), BlockPos.getZ(leap.to))
					flown++
					if (field.price(leap.from, leap.to) <= whole + 0.01 || !leaps.flies(leap)) return@over
					throw AssertionError("round $round: ${describe(cells, leap.from)} -> ${describe(cells, leap.to)} after ${leap.run} costs $whole, for the field ${field.price(leap.from, leap.to)}")
				}
			}
		}
		assertTrue(flown > 1000, "$flown leaps")
	}

	@Test
	fun `a search that is led finds the way that it finds alone, and looks at less`() {
		val random = SplittableRandom(3)
		var ways = 0
		var none = 0
		var others = 0
		var alone = 0
		var led = 0
		repeat(120) { round ->
			val cells = known(heap(random))
			val physics = bodies[round % bodies.size]
			val water = if (round % 2 == 0) WaterWay(LiquidPhysics(physics.speed)) else null
			val gear = gears[random.nextInt(gears.size)]
			val map = map(cells, physics, warps = gear)
			val places = cells(cells, swims = water != null)
			repeat(6) {
				val start = places[random.nextInt(places.size)]
				val goal = places[random.nextInt(places.size)]
				val moveCost = if (random.nextInt(2) == 0) 1.0 else 3.0
				val climbCost = if (gear == null) moveCost else (1.0 + moveCost) / 2.0
				fun search(stands: StandMap?) = WalkSearch(
					cells, start, goal, physics = physics, water = water, climbs = WalkClimb(cells, physics, gear), leaps = if (round % 3 > 0) WalkLeap(cells, physics) else null,
					moveCost = moveCost, climbCost = climbCost, stands = stands?.let { StandSource { it } }, guideFrom = 1,
				).also { it.runAll() }
				val plain = search(null)
				val guided = search(map)
				val name = "round $round, $moveCost: ${BlockPos.of(start)} -> ${BlockPos.of(goal)}"
				// A leap is only looked for where it saves this much, by what else is known then: with leaps one of them may know a better way.
				val gain = if (round % 3 == 0) 0.05 else moveCost * (WalkLeap(cells, physics).leastPrice + WalkSearch.LEAP_GAIN * WalkSearch.straight(start, goal) * 1.1)
				if (round % 3 > 0 && plain.found != guided.found) {
					assertTrue(guided.found || guided.leadsOn, name)
					return@repeat
				}
				assertEquals(plain.found, guided.found, name)
				if (!plain.found) {
					none++
					assertTrue(guided.isHopeless || guided.leadsOn, name)
					// The way as near as it goes ends before a drop without a way back, and of two ways as good only one may have one.
					if (plain.partialPath()?.cells?.last() != guided.partialPath()?.cells?.last()) others++
					return@repeat
				}
				ways++
				alone += plain.settled
				led += guided.settled
				val cost = assertNotNull(plain.partialPath()).cost
				val other = assertNotNull(guided.partialPath()).cost
				assertTrue(other < cost + gain, "$name: $cost, led $other")
			}
		}
		assertTrue(ways > 100 && none > 20, "$ways ways, $none without one")
		assertTrue(others * 20 < none, "$others of $none end elsewhere")
		assertTrue(led * 3 < alone, "$led cells instead of $alone")
	}

	@Test
	fun `a long search for a goal that is dearer than it looks comes to an end sooner, with a way little worse`() {
		val grid = WalkGrid(90).box(-128, 99, -128, 127, 99, 127)
		val random = SplittableRandom(7)
		val dear = DoubleArray(256 * 256) { 0.8 + random.nextInt(6) / 12.5 }
		val map = StandMap(grid, bodies[1], -8, -8, 16, Array(256) { ChunkStands.read(grid, it % 16 - 8, it / 16 - 8, 95, 105) })
		// The guide knows nothing of what these floors cost.
		fun search(stands: StandSource?, isUrgent: Boolean = true, limit: Double = Double.MAX_VALUE) = WalkSearch(
			grid, cell(-120, 100, -40), cell(120, 100, 40), floorCost = { x, _, z -> dear[(z + 128) * 256 + x + 128] }, physics = bodies[1], leaps = WalkLeap(grid, bodies[1]), stands = stands, guideFrom = 1, maxNodes = 100_000,
			isUrgent = isUrgent, limit = limit,
		).also { it.runAll() }
		val best = search(null)
		val hurried = search(StandSource { map })
		assertTrue(best.found && hurried.found)
		assertTrue(hurried.settled < best.settled * 0.8, "${hurried.settled} cells, all the way ${best.settled}")
		val cost = assertNotNull(best.partialPath()).cost
		assertTrue(assertNotNull(hurried.partialPath()).cost in cost - 0.01..cost * 1.1, "costs ${hurried.partialPath()?.cost} instead of $cost")
		// Nobody waits for the next ones: they find the best way, or say that there is none below a limit.
		assertTrue(hurried.isHurried)
		assertEquals(hurried.partialPath()?.cost, hurried.rest(hurried.start))
		for (calm in listOf(search(StandSource { map }, isUrgent = false), search(StandSource { map }, limit = cost + 1.0))) {
			assertTrue(calm.found && !calm.isHurried)
			assertEquals(cost, assertNotNull(calm.partialPath()).cost, 0.01)
		}
		assertFalse(search(StandSource { map }, limit = cost - 0.01).found)
	}

	@Test
	fun `a search below a limit does not end beside the goal instead, where that costs more`() {
		val grid = WalkGrid(40).box(-4, 99, -4, 24, 99, 4)
		val near = TravelGoal.Near(20.5, 100.0, 0.5, 6.0)
		fun search(limit: Double) = WalkSearch(grid, cell(0, 100, 0), cell(20, 100, 0), instead = near::detour, insteadWithin = near.reach, limit = limit).also { it.runAll() }
		val cost = search(Double.MAX_VALUE).let { it.rest(it.start) }
		assertEquals(cell(20, 100, 0), assertNotNull(search(cost + 0.1).partialPath()).cells.last())
		assertFalse(search(cost - 0.1).found)
	}

	@Test
	fun `kept cells say what the world says and ask it once`() {
		var asked = 0
		val grid = heap(SplittableRandom(8))
		val kept = KeptCells { x, y, z ->
			asked++
			grid.info(x, y, z)
		}
		val random = SplittableRandom(9)
		val blocks = HashSet<Long>()
		repeat(200_000) {
			// Far apart as well: those share their place among the cubes at hand.
			val x = random.nextInt(-20, 20) + random.nextInt(2) * 320
			val y = random.nextInt(85, 115)
			val z = random.nextInt(-20, 20) - random.nextInt(2) * 320
			blocks += cell(x, y, z)
			assertTrue(kept.info(x, y, z) === grid.info(x, y, z), "$x $y $z")
		}
		assertEquals(blocks.size, asked)
	}

	@Test
	fun `a goal that no way leads to is known at once by the few places around it`() {
		val random = SplittableRandom(10)
		var none = 0
		var known = 0
		var atOnce = 0
		repeat(150) { round ->
			// More of the world than has something in it: what lies beside a chunk nobody knows may have a way in from there.
			val cells = known(heap(random), chunks = 3)
			val physics = bodies[round % bodies.size]
			val water = if (round % 2 == 0) WaterWay(LiquidPhysics(physics.speed)) else null
			val gear = gears[random.nextInt(gears.size)]
			val map = map(cells, physics, chunks = 3, warps = gear)
			val places = cells(cells, swims = water != null)
			repeat(6) { turn ->
				val start = places[random.nextInt(places.size)]
				val place = places[random.nextInt(places.size)]
				// A position in the air or in a block, where the cells beside it will do.
				val near = if (turn > 1) null else TravelGoal.Near(BlockPos.getX(place) + 1.5, BlockPos.getY(place) + 1.0, BlockPos.getZ(place) + 0.5, 2.5)
				val goal = near?.cells?.first() ?: place
				fun search(stands: StandMap?) = WalkSearch(
					cells, start, goal, physics = physics, water = water, climbs = WalkClimb(cells, physics, gear), leaps = if (round % 3 > 0) WalkLeap(cells, physics) else null,
					instead = near?.let { it::detour }, insteadWithin = near?.reach ?: 0, stands = stands?.let { StandSource { it } }, guideFrom = 0,
				).also { it.runAll() }
				val plain = search(null)
				val led = search(map)
				val name = "round $round: ${BlockPos.of(start)} -> ${BlockPos.of(goal)}"
				if (!plain.found) none++
				val pocket = led.pocket ?: return@repeat
				known++
				assertTrue(!plain.found && led.nowhere && !led.found, name)
				assertTrue(place in pocket && start !in pocket, name)
				assertTrue(led.settled <= plain.settled, "$name: ${led.settled} cells instead of ${plain.settled}")
				if (led.settled == 0) atOnce++
				// Whether the feet are shut in only a search knows that went everywhere.
				assertEquals(led.settled == plain.settled, led.sawAll, name)
				// Nothing the feet get to is in there.
				plain.forEachSettled { cell, _ -> assertTrue(cell !in pocket, "$name: ${describe(cells, cell)}") }
			}
		}
		assertTrue(none > 100 && known > none * 0.75 && atOnce > known / 2, "$known of $none, $atOnce before the first step")
	}
}
