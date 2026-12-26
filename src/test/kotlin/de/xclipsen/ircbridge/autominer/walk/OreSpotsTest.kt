package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.PlayerCells
import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.server.Bootstrap
import net.minecraft.world.phys.AABB
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [OreSpots]: the spot with the best goal rate, its reach and line of sight, past other players too, excluded spots; [PickobulusPolicy]. */
class OreSpotsTest {
	init {
		// HypixelOres (the Pickobulus values) reads the block registry.
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	/** Two ores next to the start and a 4×3 wall of twelve ores 20 blocks east. */
	private fun twoClusters(): Pair<WalkGrid, LongArray> {
		val grid = WalkGrid.floor()
		val ores = ArrayList<Long>()
		for (y in 100..101) ores += cell(3, y, 0)
		for (z in -1..2) for (y in 100..102) ores += cell(20, y, z)
		for (ore in ores) grid.set(BlockPos.getX(ore), BlockPos.getY(ore), BlockPos.getZ(ore))
		return grid to ores.toLongArray()
	}

	private fun request(grid: WalkGrid, ores: LongArray, excluded: (Long) -> Boolean = { false }): OreSpots.Request {
		val search = WalkSearch(grid, cell(0, 100, 0), maxBlocks = 40.0)
		search.runAll()
		return OreSpots.Request(grid, search, ores, ticksPerOre = 70.0, ticksPerBlock = 1.0, overheadTicks = 20.0, excluded = excluded)
	}

	@Test
	fun `a bigger cluster wins when it costs less walking per ore`() {
		val (grid, ores) = twoClusters()
		val choice = assertNotNull(OreSpots.choose(request(grid, ores)))
		assertEquals(12, choice.ores)
		assertTrue(BlockPos.getX(choice.cell) in 16..19, "spot ${BlockPos.getX(choice.cell)}")
		assertTrue(choice.evaluated <= 48)
	}

	@Test
	fun `walking per ore decides, not the mining time`() {
		// The rate n / (w + n·t) prefers the spot with less walk w per ore n for every mining time t.
		val (grid, ores) = twoClusters()
		val slow = assertNotNull(OreSpots.choose(request(grid, ores)))
		val search = WalkSearch(grid, cell(0, 100, 0), maxBlocks = 40.0).also { it.runAll() }
		val fast = assertNotNull(OreSpots.choose(OreSpots.Request(grid, search, ores, 4.0, 1.0, 20.0)))
		assertEquals(slow.ores, fast.ores)
	}

	@Test
	fun `excluded spots are skipped`() {
		val (grid, ores) = twoClusters()
		val choice = assertNotNull(OreSpots.choose(request(grid, ores) { BlockPos.getX(it) >= 12 }))
		assertEquals(2, choice.ores)
	}

	@Test
	fun `ores behind a wall or out of reach do not count`() {
		val grid = WalkGrid.floor().set(3, 100, 0)
		val ores = longArrayOf(cell(3, 100, 0))
		val open = request(grid, ores)
		assertEquals(1, OreSpots.visibleOres(open, cell(0, 100, 0)))
		// Out of reach (eye to centre over 4.5).
		assertEquals(0, OreSpots.visibleOres(open, cell(-2, 100, 0)))
		grid.box(2, 100, 0, 2, 101, 0)
		assertEquals(0, OreSpots.visibleOres(request(grid, ores), cell(0, 100, 0)))
	}

	@Test
	fun `no ores, no spot`() {
		val grid = WalkGrid.floor()
		assertNull(OreSpots.choose(request(grid, LongArray(0))))
	}

	// ── Pickobulus ──────────────────────────────────────────────────────

	private val speed = 2466.0

	@Test
	fun `one Glacite block is worth about twelve gray Mithril`() {
		val glacite = PickobulusPolicy.blastValue(intArrayOf(6000), booleanArrayOf(true), speed)
		val mithril = PickobulusPolicy.blastValue(IntArray(12) { 500 }, BooleanArray(12) { true }, speed)
		assertEquals(73.0, glacite, 1e-9)
		assertEquals(HypixelOres.miningTicks(500, speed) * 12.0, mithril, 1e-9)
		assertTrue(abs(glacite - mithril) < 10.0)
		// Off-goal blocks count a tenth.
		assertEquals(7.3, PickobulusPolicy.blastValue(intArrayOf(6000), booleanArrayOf(false), speed), 1e-9)
	}

	private fun abs(value: Double) = kotlin.math.abs(value)

	@Test
	fun `a good throw goes at once, a weak one waits a little, nothing is none`() {
		val state = PickobulusPolicy.State()
		val cooldown = PickobulusPolicy.DEFAULT_COOLDOWN_TICKS
		// No average yet: the threshold is minTicks (200): three Glacite (219) go, one (73) waits.
		assertEquals(PickobulusPolicy.Decision.THROW, PickobulusPolicy.decide(219.0, 0, cooldown, state))
		assertEquals(PickobulusPolicy.Decision.HOLD, PickobulusPolicy.decide(73.0, 0, cooldown, state))
		// Held long enough: anything above the floor goes.
		assertEquals(PickobulusPolicy.Decision.THROW, PickobulusPolicy.decide(73.0, 300, cooldown, state))
		assertEquals(PickobulusPolicy.Decision.HOLD, PickobulusPolicy.decide(10.0, 300, cooldown, state))
		assertEquals(PickobulusPolicy.Decision.NONE, PickobulusPolicy.decide(0.0, 300, cooldown, state))
	}

	@Test
	fun `the threshold follows the average thrown`() {
		val state = PickobulusPolicy.State()
		repeat(10) { state.observeThrow(600.0) }
		assertEquals(600.0, state.average, 1.0)
		val cooldown = PickobulusPolicy.DEFAULT_COOLDOWN_TICKS
		assertEquals(PickobulusPolicy.Decision.HOLD, PickobulusPolicy.decide(300.0, 0, cooldown, state))
		assertEquals(PickobulusPolicy.Decision.THROW, PickobulusPolicy.decide(400.0, 0, cooldown, state))
	}

	@Test
	fun `a much better throw ahead is worth the wait, a slightly better one is not`() {
		val state = PickobulusPolicy.State()
		repeat(5) { state.observeThrow(400.0) }
		val cooldown = PickobulusPolicy.DEFAULT_COOLDOWN_TICKS
		// 100 ticks of waiting cost 100 · 400 / 800 = 50 ticks of value.
		assertEquals(PickobulusPolicy.Decision.HOLD, PickobulusPolicy.decide(300.0, 0, cooldown, state, aheadValue = 500.0, aheadTicks = 100.0))
		assertEquals(PickobulusPolicy.Decision.THROW, PickobulusPolicy.decide(300.0, 0, cooldown, state, aheadValue = 330.0, aheadTicks = 100.0))
		// Nothing here, something ahead: hold.
		assertEquals(PickobulusPolicy.Decision.HOLD, PickobulusPolicy.decide(0.0, 0, cooldown, state, aheadValue = 300.0, aheadTicks = 100.0))
	}

	@Test
	fun `the next spot is a step aside where the ore shows past the player`() {
		// Ore straight ahead at eye height; a player stands between it and the feet.
		val ore = cell(3, 101, 0)
		val grid = WalkGrid.floor().set(3, 101, 0).set(3, 100, 0)
		val players = PlayerCells()
		players.set(listOf(AABB(1.4, 100.0, 0.2, 2.0, 101.8, 0.8)), AABB(0.2, 100.0, 0.2, 0.8, 101.8, 0.8))
		fun choose(cells: WarpCells): OreSpots.Choice {
			val reachable = WalkSearch(grid, cell(0, 100, 0), maxBlocks = 20.0).also { it.runAll() }
			return assertNotNull(OreSpots.choose(OreSpots.Request(cells, reachable, longArrayOf(ore), 70.0, 1.0, 20.0)))
		}
		assertEquals(cell(0, 100, 0), choose(grid).cell)
		val aside = choose(players.over(grid))
		assertNotEquals(cell(0, 100, 0), aside.cell)
		assertTrue(aside.walkTicks <= 3.0, "a block or two, not ${aside.walkTicks}")
	}
}
