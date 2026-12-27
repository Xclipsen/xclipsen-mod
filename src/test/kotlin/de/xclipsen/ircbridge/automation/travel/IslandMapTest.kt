package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ChunkPos
import java.util.concurrent.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What is remembered of an island says where the way goes on beyond the loaded world, and what was loaded says it better. */
class IslandMapTest {
	/** Two lanes from the start to the goal four chunks further, the one at z 2 to 6 straight, the other at z 10 to 14; chunks 0 and 1 are loaded. */
	private fun lanes(): WalkGrid = WalkGrid.floor(x0 = 0, x1 = 63, z0 = 0, z1 = 15)
		.box(0, 100, 0, 63, 103, 1).box(0, 100, 15, 63, 103, 15).box(8, 100, 7, 55, 103, 9).box(0, 100, 0, 0, 103, 15).box(63, 100, 0, 63, 103, 15)

	private fun walled(): WalkGrid = lanes().box(40, 100, 2, 40, 103, 6)

	private val start = cell(4, 100, 4)
	private val goal = cell(60, 100, 4)

	private fun known(grid: WarpCells): List<IslandMap.Known> {
		val stands = Array<ChunkStands?>(4) { ChunkStands.read(grid, it, 0, 90, 110) }
		val map = StandMap(grid, WalkPhysics.VANILLA, 0, 0, 4, stands)
		return stands.indices.map { IslandMap.Known(stands[it]!!, map.laddersFrom(it)) }
	}

	private fun loaded(grid: WalkGrid, chunks: Int = 2) = WarpCells { x, y, z -> if (x shr 4 in 0 until chunks && z shr 4 == 0) grid.info(x, y, z) else WarpBlocks.UNKNOWN_INFO }

	/** The search from the start in chunks 0 and 1 of [grid]; it has to lead out of them. */
	private fun search(grid: WalkGrid, map: IslandMap?, beyondPrice: Double = WalkSearch.BEYOND_COST): WalkSearch = searchFor(grid, map, beyondPrice).also { it.runAll() }

	private fun searchFor(grid: WalkGrid, map: IslandMap?, beyondPrice: Double = WalkSearch.BEYOND_COST): WalkSearch =
		WalkSearch(loaded(grid), start, goal, stands = map?.let { StandSource(it) { error("not for so short a way") } }, beyondPrice = beyondPrice)

	private fun leavesAt(search: WalkSearch): Int {
		assertTrue(search.leadsOn)
		val end = assertNotNull(search.partialPath()).cells.last()
		assertEquals(31, BlockPos.getX(end))
		return BlockPos.getZ(end)
	}

	@Test
	fun `the way leaves the loaded world where the island is known to go on`() {
		assertTrue(leavesAt(search(lanes(), null)) < 8, "nothing is known: straight on")
		assertTrue(leavesAt(search(lanes(), IslandMap(known(lanes())))) < 8)
		val round = search(lanes(), IslandMap(known(walled())))
		assertTrue(leavesAt(round) > 8, "there is a wall behind it")
		assertNull(round.promise, "it is known to lead there: one look does not end it")
	}

	/** A door in the wall leads into a chunk nobody remembers: it may be shorter that way, but it is only hoped for. */
	@Test
	fun `a way that is known goes before one that is only hoped for`() {
		val grid = walled().carve(9, 100, 0, 11, 103, 1)
		val map = IslandMap(known(grid))
		assertTrue(leavesAt(search(grid, map, beyondPrice = 1.0)) > 8)
		// While the map of the whole island is missing, that nobody knows the chunk says nothing: the shorter way counts, as without any memory.
		map.lacksMap = true
		val hoped = search(grid, map, beyondPrice = 1.0)
		assertTrue(hoped.leadsOn && BlockPos.getX(assertNotNull(hoped.partialPath()).cells.last()) in 9..11, "through the door")
		assertTrue(leavesAt(search(lanes(), IslandMap(known(walled())).also { it.lacksMap = true })) > 8, "what is known to end at a wall is no way without the map, either")
	}

	/** From chunk 2 on the goal's floor lies three blocks lower. On the straight lane the upper one goes on over it, up to a wall; only the other one leads down. */
	@Test
	fun `a floor under the next one is none to step onto`() {
		val lower = lanes().carve(32, 97, 2, 62, 99, 14).box(32, 96, 1, 63, 96, 15).box(32, 97, 1, 63, 103, 1).box(32, 97, 15, 63, 103, 15).box(32, 97, 7, 55, 103, 9)
		fun leaves(grid: WalkGrid): Int = leavesAt(WalkSearch(loaded(grid), start, cell(60, 97, 4), stands = StandSource(IslandMap(known(grid))) { error("not for so short a way") }).also { it.runAll() })
		assertTrue(leaves(lower) < 8, "both lead down")
		assertTrue(leaves(lower.box(32, 99, 2, 44, 99, 6).box(45, 99, 2, 45, 103, 6)) > 8, "the straight one goes on above")
	}

	/** The island was rebuilt since: free before and a wall now, and the other way round. */
	@Test
	fun `what was loaded counts, not what is remembered`() {
		val key = 2
		for (isWhole in listOf(true, false)) {
			val free = IslandMap(known(lanes()))
			assertTrue(leavesAt(search(lanes(), free)) < 8)
			free.put(known(walled())[key].stands, cameNew = true, isWhole)
			assertTrue(leavesAt(search(walled(), free)) > 8, "a wall by now")

			val shut = IslandMap(known(walled()))
			assertTrue(leavesAt(search(walled(), shut)) > 8)
			shut.put(known(lanes())[key].stands, cameNew = true, isWhole)
			assertTrue(leavesAt(search(lanes(), shut)) < 8, "no wall any more")
		}
	}

	@Test
	fun `what comes from a file later does not count against what was loaded`() {
		for (again in listOf(false, true)) {
			val map = IslandMap()
			map.put(known(walled())[2].stands, cameNew = true, isWhole = true)
			map.recall(known(lanes()), again)
			assertTrue(leavesAt(search(walled(), map)) > 8)
			assertEquals(listOf(2), map.learned().map { it.stands.chunkX })
		}
		// At the edge of the loaded world a chunk is judged half blind: the places count, and what the file knows better besides.
		val file = known(lanes())
		val map = IslandMap()
		map.put(file[1].stands, cameNew = true, isWhole = false)
		map.put(known(walled())[2].stands, cameNew = true, isWhole = false)
		map.recall(file)
		assertTrue(map.known(ChunkPos.pack(1, 0)) === file[1])
		assertFalse(map.known(ChunkPos.pack(2, 0)) === file[2])
		assertTrue(map.learned().isEmpty())
	}

	@Test
	fun `a newer map takes the place of an older one`() {
		val map = IslandMap(known(lanes()))
		map.recall(known(walled()))
		assertTrue(leavesAt(search(lanes(), map)) < 8, "the first one counts")
		map.recall(known(walled()), again = true)
		assertTrue(leavesAt(search(lanes(), map)) > 8)
	}

	@Test
	fun `of the wrong island only what was loaded stays`() {
		val map = IslandMap()
		map.put(known(lanes())[1].stands, cameNew = true, isWhole = true)
		map.recall(known(walled()))
		assertEquals(4, map.size)
		assertTrue(leavesAt(search(lanes(), map)) > 8)
		map.forget()
		assertEquals(1, map.size)
		assertTrue(leavesAt(search(lanes(), map)) < 8)
	}

	/** Another goal, or none: the planner has one thread, and the next plan does not wait for the price of a way over a whole island. */
	@Test
	fun `a plan nobody waits for ends while the memory is asked, and nothing half done is kept`() {
		val whole = assertNotNull(search(walled(), IslandMap(known(walled()))).partialPath()).cost
		for (rows in listOf(1, 5, 20, 50)) {
			val map = IslandMap(known(walled()))
			var left = rows
			val search = searchFor(walled(), map).also { it.pause = { if (--left == 0) throw CancellationException() } }
			assertFailsWith<CancellationException>("$rows") { search.runAll() }
			val next = search(walled(), map)
			assertTrue(leavesAt(next) > 8)
			assertEquals(whole, assertNotNull(next.partialPath()).cost)
		}
		val job = TravelPlanner.Job {
			cancel()
			search(searchFor(walled(), IslandMap(known(walled()))))
		}
		job.run()
		assertTrue(job.result == null && !job.failed)
	}

	/** An old memory may send the feet wrong, but it does not end a trip: that takes what was loaded. */
	@Test
	fun `nothing is given up for what is only remembered`() {
		val shut = walled().box(40, 100, 10, 40, 103, 14)
		val search = search(lanes(), IslandMap(known(shut)))
		assertTrue(search.leadsOn && !search.nowhere)
		leavesAt(search)
		// The price it tells is that of an unknown way, not a dearer one: only then a trip goes on looking.
		val unknown = search(lanes(), null)
		assertEquals(assertNotNull(unknown.promise), assertNotNull(search.promise), 1.0E-6)
	}
}
