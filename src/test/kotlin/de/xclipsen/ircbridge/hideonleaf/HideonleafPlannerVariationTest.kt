package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The planner with the macro's variation on a synthetic field: plans stay complete, deterministic per seed, about as
 * cheap to search and about as fast to fly as without variation, while the routes differ between searches.
 */
class HideonleafPlannerVariationTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0))
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
	)

	/** Stone ground with its top at y 100, a 6-high wall across x 60..62 (gap at z 30..33) and a few pillars. */
	private val field = WarpCells { x, y, z ->
		val top = when {
			x in 60..62 && z !in 30..33 && z in -40..40 -> 106
			((x * 7 + z * 13) and 63) == 0 -> 102
			else -> 100
		}
		if (y in 90..top) stone else air
	}

	private val goalX = 140
	private val goalZ = 9

	private fun request(seed: Long, variation: Double) = HideonleafPlanRequest(
		1L,
		BlockPos.asLong(0, 101, 0),
		0.5,
		101.0,
		0.5,
		HideonleafGoal(HideonleafGoal.Kind.ETHER_ONTO, goalX, 100, goalZ, 0.0),
		57.0,
		12.0,
		allowEther = true,
		allowAotv = true,
		blocked = LongOpenHashSet().apply { add(BlockPos.asLong(goalX, 101, goalZ)) },
		// No time cut on a busy machine: the expansion cap keeps every search deterministic.
		budgetMs = 60_000L,
		routeSeed = seed,
		routeVariation = variation,
	)

	private fun route(plan: HideonleafPlan): List<Long> = plan.steps.flatMap { listOf(it.kind.ordinal.toLong(), it.to, it.target) }

	@Test
	fun `a search is deterministic for its seed and variation`() {
		for (variation in doubleArrayOf(0.0, 0.5, 1.0)) {
			val first = HideonleafPathPlanner.plan(request(77L, variation), field)
			val second = HideonleafPathPlanner.plan(request(77L, variation), field)
			assertEquals(route(first), route(second))
			assertEquals(first.ticks, second.ticks)
			assertEquals(first.expanded, second.expanded)
		}
	}

	@Test
	fun `variation keeps the routes complete, about as cheap to search and about as fast, but varied`() {
		val seeds = 1L..12L
		val expanded = HashMap<Double, Double>()
		val ticks = HashMap<Double, Double>()
		val routes = HashMap<Double, Int>()
		for (variation in doubleArrayOf(0.0, 0.5, 1.0)) {
			var expandedSum = 0.0
			var ticksSum = 0.0
			val distinct = HashSet<List<Long>>()
			for (seed in seeds) {
				val plan = HideonleafPathPlanner.plan(request(seed, variation), field)
				assertTrue(plan.complete, "seed $seed variation $variation: ${plan.note}, ${plan.steps.size} steps")
				assertTrue(plan.ticks > 0.0)
				expandedSum += plan.expanded
				ticksSum += plan.ticks
				distinct += route(plan)
			}
			expanded[variation] = expandedSum / seeds.count()
			ticks[variation] = ticksSum / seeds.count()
			routes[variation] = distinct.size
		}
		for (variation in doubleArrayOf(0.5, 1.0)) {
			assertTrue(expanded.getValue(variation) <= expanded.getValue(0.0) * 1.5 + 20.0, "search size $expanded")
			assertTrue(ticks.getValue(variation) <= ticks.getValue(0.0) * 1.15, "route cost $ticks")
		}
		assertTrue(routes.getValue(0.5) > 1, "routes vary: $routes")
	}
}
