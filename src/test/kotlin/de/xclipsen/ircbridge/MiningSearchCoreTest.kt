package de.xclipsen.ircbridge

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MiningSearchCoreTest {
	/** A small synthetic world: ore families by position, everything else air unless listed as [solid]. */
	private class World(val ores: Map<BlockPos, String>, val solid: Set<BlockPos> = emptySet()) {
		fun family(pos: BlockPos): String? = ores[pos]
		fun isAir(pos: BlockPos): Boolean = pos !in ores && pos !in solid
	}

	/** A Mithril floor at y 64 (x 0..6, z 0..4) on stone, open air above. */
	private fun floor(family: (BlockPos) -> String = { "mithril" }): World {
		val ores = HashMap<BlockPos, String>()
		val solid = HashSet<BlockPos>()
		for (x in -1..7) for (z in -1..5) {
			val pos = BlockPos(x, 64, z)
			if (x in 0..6 && z in 0..4) ores[pos] = family(pos) else solid += pos
			solid += BlockPos(x, 63, z)
		}
		return World(ores, solid)
	}

	private fun rings(world: World, center: BlockPos, playerY: Double = 65.0, stopAfter: Int = Int.MAX_VALUE) =
		MiningSearchCore.eligibleRings(center, world.family(center)!!, playerY, stopAfter, world::family, world::isAir)

	@Test
	fun `rings hold same-family blocks with a face in the air, nearest ring first`() {
		val world = floor { if (it.x == 4) "titanium" else "mithril" }
		val center = BlockPos(2, 64, 2)
		val rings = rings(world, center)
		assertEquals(3, rings.size)
		assertEquals(8, rings[0].size, "the eight floor blocks around it")
		// Ring 2 (16 floor blocks) loses the Titanium column at x 4.
		assertTrue(rings[1].none { it.x == 4 }, "other families never count")
		assertTrue(rings.flatten().all { abs(it.y - center.y) <= MiningSearchCore.MAX_SPREAD_DY })
		assertEquals(listOf(8), rings(world, center, stopAfter = 3).map { it.size }, "stops once enough blocks are found")
	}

	@Test
	fun `a covered face is no air and the feet rule drops blocks below the player`() {
		// Mithril enclosed in stone: (0,64,0) is mined, (1,64,0) beside it touches air only through its top.
		val ores = mapOf(BlockPos(0, 64, 0) to "mithril", BlockPos(1, 64, 0) to "mithril", BlockPos(0, 63, 1) to "mithril")
		val solid = HashSet<BlockPos>()
		for (x in -1..2) for (y in 62..65) for (z in -1..2) {
			val pos = BlockPos(x, y, z)
			if (pos !in ores) solid += pos
		}
		solid -= BlockPos(1, 65, 0) // opened above (1,64,0) ...
		solid -= BlockPos(0, 63, 2) // ... and beside (0,63,1)
		val open = World(ores, solid)
		assertEquals(setOf(BlockPos(1, 64, 0), BlockPos(0, 63, 1)), rings(open, BlockPos(0, 64, 0), playerY = 60.0).flatten().toSet())
		val covered = World(ores, solid + BlockPos(1, 65, 0))
		assertEquals(setOf(BlockPos(0, 63, 1)), rings(covered, BlockPos(0, 64, 0), playerY = 60.0).flatten().toSet())
		// Standing at y 64 (the mined block's height), the block one below the feet is never taken.
		assertEquals(setOf(BlockPos(1, 64, 0)), rings(open, BlockPos(0, 64, 0), playerY = 64.0).flatten().toSet())
	}

	@Test
	fun `the outcome splits the expected extra blocks evenly over the nearest rings`() {
		val ring1 = listOf(BlockPos(1, 0, 0), BlockPos(-1, 0, 0), BlockPos(0, 0, 1), BlockPos(0, 0, -1))
		val ring2 = listOf(BlockPos(2, 0, 0), BlockPos(-2, 0, 0))
		val values = mapOf(BlockPos(1, 0, 0) to 5.0).withDefault { 1.0 }
		// 5 extra blocks: ring 1 (4 blocks) fully, then half of ring 2's two blocks.
		val outcome = MiningSearchCore.spreadOutcome(2.0, 5.0, listOf(ring1, ring2)) { values.getValue(it) }
		assertEquals(6.0, outcome.blocks, 1e-12)
		assertEquals(2.0 + (5.0 + 1.0 + 1.0 + 1.0) + 0.5 * (1.0 + 1.0), outcome.value, 1e-12)
		// 1 extra block over four: a quarter of each.
		val small = MiningSearchCore.spreadOutcome(2.0, 1.0, listOf(ring1, ring2)) { values.getValue(it) }
		assertEquals(2.0, small.blocks, 1e-12)
		assertEquals(2.0 + 0.25 * 8.0, small.value, 1e-12)
		// Without a spread (gemstones, plain blocks) a break is just its own block.
		assertEquals(MiningSearchCore.Outcome(1.0, 2.0), MiningSearchCore.spreadOutcome(2.0, 0.0, listOf(ring1)) { 1.0 })
	}

	@Test
	fun `a break likely takes whole rings while each member has at least even odds`() {
		val ring1 = (0 until 8).map { BlockPos(it, 0, 0) }
		val ring2 = (0 until 16).map { BlockPos(it, 1, 0) }
		val pos = BlockPos(0, 5, 0)
		assertEquals(setOf(pos), MiningSearchCore.likelyTaken(pos, 3.0, listOf(ring1, ring2)), "3 of 8 is under even odds")
		assertEquals(setOf(pos) + ring1, MiningSearchCore.likelyTaken(pos, 4.0, listOf(ring1, ring2)))
		assertEquals(setOf(pos) + ring1 + ring2, MiningSearchCore.likelyTaken(pos, 16.0, listOf(ring1, ring2)), "8 left of 16")
		assertEquals(setOf(pos) + ring1, MiningSearchCore.likelyTaken(pos, 15.0, listOf(ring1, ring2)), "7 left of 16")
	}

	@Test
	fun `the follow-up never targets a block the current break's spread is expected to take`() {
		// Light blue Mithril (5 powder) right around the block being mined, gray (1) further out.
		val after = BlockPos(3, 64, 2)
		val world = floor()
		val powder = { pos: BlockPos -> if (abs(pos.x - after.x) <= 1 && abs(pos.z - after.z) <= 1) 5.0 else 1.0 }
		val taken = MiningSearchCore.likelyTaken(after, 5.0, rings(world, after))
		assertEquals(9, taken.size, "the mined block and its eight neighbours (5 of 8 each)")
		val candidates = world.ores.keys.filter { it != after }
		// Each candidate scores its own powder; the upper bound is the score itself (fully visible).
		val ranked = candidates.map { it to powder(it) }.sortedByDescending { it.second }
		fun pick(skip: (BlockPos) -> Boolean) = MiningSearchCore.scan(ranked, Int.MAX_VALUE, { 0.0 }, skip, { 1.0 }) { pos, visible ->
			MiningSearchCore.Scored(pos, MiningSearchCore.Outcome(1.0, powder(pos)), powder(pos), visible, 10.0)
		}.maxByOrNull { it.score }!!.item
		assertTrue(pick { false } in taken, "without the simulation the best block is one the spread takes anyway")
		val followUp = pick { it in taken }
		assertFalse(followUp in taken, "picked $followUp")
		assertEquals(1.0, powder(followUp))
	}

	@Test
	fun `the scan with no margin matches the advisor's former search and follow-up loops`() {
		val random = Random(17)
		repeat(4_000) {
			val size = random.nextInt(30)
			// Upper bounds with ties, a score at or under each bound, visibility with hidden blocks and a ray budget.
			val uppers = List(size) { Math.round(random.nextDouble() * 20.0 - 10.0).toDouble() / 2.0 }
			val ranked = uppers.indices.map { it to uppers[it] }.sortedByDescending { it.second }
			val drop = DoubleArray(size) { if (random.nextInt(3) == 0) 0.0 else random.nextDouble() * 6.0 }
			val visible = DoubleArray(size) { if (random.nextInt(5) == 0) 0.0 else 0.2 + random.nextDouble() * 0.8 }
			val skipped = (0 until size).filter { random.nextInt(4) == 0 }.toSet()
			val budget = 1 + random.nextInt(size + 2)
			val maxEvaluated = if (random.nextBoolean()) 16 else Int.MAX_VALUE
			fun score(item: Int, seen: Double) = uppers[item] - drop[item] - 4.7 * (1.0 - seen)
			class Budget {
				var used = 0
				val cache = HashMap<Int, Double>()
				fun visibility(item: Int): Double? = cache[item] ?: if (used >= budget) null else visible[item].also { used++; cache[item] = it }
			}

			// The advisor's main search before the refactor (no skipping there).
			val oldBudget = Budget()
			var chosen: Int? = null
			var chosenScore = Double.NEGATIVE_INFINITY
			var evaluated = 0
			val searched = ArrayList<Int>()
			for ((item, upper) in ranked) {
				if ((chosen != null && upper <= chosenScore) || evaluated >= maxEvaluated) break
				val seen = oldBudget.visibility(item) ?: break
				if (seen <= 0.0) continue
				evaluated++
				val s = score(item, seen)
				searched += item
				if (s > chosenScore) {
					chosen = item
					chosenScore = s
				}
			}
			val newBudget = Budget()
			val result = MiningSearchCore.scan(ranked, maxEvaluated, { 0.0 }, { false }, newBudget::visibility) { item, seen ->
				MiningSearchCore.Scored(item, MiningSearchCore.Outcome(1.0, 0.0), score(item, seen), seen, 0.0)
			}
			assertEquals(searched, result.map { it.item })
			assertEquals(chosen, result.maxByOrNull { it.score }?.item)
			assertEquals(oldBudget.used, newBudget.used)

			// The advisor's follow-up loop before the refactor (skips bedrock and non-targets, no evaluation cap).
			val oldFollowBudget = Budget()
			var bestItem: Int? = null
			var bestScore = 0.0
			for ((item, upper) in ranked) {
				if (bestItem != null && upper <= bestScore) break
				if (item in skipped) continue
				val seen = oldFollowBudget.visibility(item) ?: break
				if (seen <= 0.0) continue
				val s = score(item, seen)
				if (bestItem == null || s > bestScore) {
					bestItem = item
					bestScore = s
				}
			}
			val newFollowBudget = Budget()
			val follow = MiningSearchCore.scan(ranked, Int.MAX_VALUE, { 0.0 }, { it in skipped }, newFollowBudget::visibility) { item, seen ->
				MiningSearchCore.Scored(item, MiningSearchCore.Outcome(1.0, 0.0), score(item, seen), seen, 0.0)
			}.maxByOrNull { it.score }
			assertEquals(bestItem, follow?.item)
			assertEquals(oldFollowBudget.used, newFollowBudget.used)
		}
	}

	/**
	 * The pick of [scan] among blocks of one value with their break ticks and visible share, scored as the Auto Miner's
	 * scene does (blocks per tick, [MiningSearchCore.hiddenTicks] with the floor [minVisible]).
	 */
	private fun pickVisible(blocks: Map<String, Pair<Double, Double>>, minVisible: Double): String {
		val ranked = blocks.map { (name, block) -> name to 1.0 / (block.first + MiningSearchCore.hiddenTicks(1.0, minVisible)) }
			.sortedByDescending { it.second }
		val result = MiningSearchCore.scan(ranked, 16, { 0.0 }, { false }, { blocks.getValue(it).second }) { name, visible ->
			val time = blocks.getValue(name).first + MiningSearchCore.hiddenTicks(visible, minVisible)
			MiningSearchCore.Scored(name, MiningSearchCore.Outcome(1.0, 1.0), 1.0 / time, visible, time)
		}
		return result.maxBy { it.score }.item
	}

	@Test
	fun `a barely visible block is taken only without a clearer one in reach`() {
		// A quick block seen as a sliver (6 %) against a slower one in plain sight.
		val sliver = "sliver" to (8.0 to 0.06)
		val clear = "clear" to (14.0 to 0.8)
		val slowClear = "slowClear" to (40.0 to 0.5)
		assertEquals("clear", pickVisible(mapOf(sliver, clear), minVisible = 0.15))
		assertEquals("slowClear", pickVisible(mapOf(sliver, slowClear), minVisible = 0.15), "even a much slower block in sight")
		assertEquals("sliver", pickVisible(mapOf(sliver), minVisible = 0.15), "alone it is still mined")
		// Without a floor (the Next Block Advisor) the sliver's quicker break wins.
		assertEquals("sliver", pickVisible(mapOf(sliver, clear), minVisible = 0.0))
		assertEquals(4.7 * 0.94 + 40.0, MiningSearchCore.hiddenTicks(0.06, 0.15), 1e-9)
		assertEquals(4.7 * 0.85, MiningSearchCore.hiddenTicks(0.15, 0.15), 1e-9)
	}

	@Test
	fun `a margin keeps near-best options in the scan`() {
		val ranked = listOf("a" to 10.0, "b" to 9.5, "c" to 9.0, "d" to 5.0)
		fun run(margin: Double) = MiningSearchCore.scan(ranked, Int.MAX_VALUE, { margin }, { false }, { 1.0 }) { item, seen ->
			MiningSearchCore.Scored(item, MiningSearchCore.Outcome(1.0, 0.0), ranked.first { it.first == item }.second, seen, 0.0)
		}.map { it.item }
		assertEquals(listOf("a"), run(0.0))
		assertEquals(listOf("a", "b", "c"), run(1.5))
		assertEquals(listOf("a", "b", "c", "d"), run(6.0))
	}

	@Test
	fun `a line of sight is blocked through or close past another player's inflated hitbox`() {
		// A player at x 1.7..2.3, z -0.3..0.3, feet at y 64, inflated by the Auto Miner's clearance (0.3).
		val player = AABB(1.7, 64.0, -0.3, 2.3, 65.8, 0.3).inflate(AutoMinerTargeting.PLAYER_CLEARANCE)
		fun blocked(from: Vec3, to: Vec3) = MiningSearchCore.segmentBlocked(from, to, listOf(player))
		val eye = Vec3(0.5, 65.62, 0.0)
		assertTrue(blocked(eye, Vec3(4.0, 65.0, 0.0)), "straight through the body")
		assertTrue(blocked(Vec3(0.5, 65.0, 0.5), Vec3(4.0, 65.0, 0.5)), "0.2 beside the hitbox, inside the clearance")
		assertFalse(blocked(Vec3(0.5, 65.0, 0.7), Vec3(4.0, 65.0, 0.7)), "0.4 beside the hitbox")
		assertFalse(blocked(eye, Vec3(1.3, 65.0, 0.0)), "the block ends before the player")
		assertFalse(blocked(eye, Vec3(4.0, 68.0, 0.0)), "over the head")
		assertFalse(MiningSearchCore.segmentBlocked(eye, Vec3(4.0, 65.0, 0.0), emptyList()))
		// An eye inside the clearance (a player pressed against this one) blocks every line.
		val pressed = AABB(0.2, 64.0, -0.3, 0.8, 65.8, 0.3).inflate(AutoMinerTargeting.PLAYER_CLEARANCE)
		assertTrue(MiningSearchCore.segmentBlocked(eye, Vec3(-3.0, 65.0, 0.0), listOf(pressed)))
	}

	@Test
	fun `a vein holds the blocks connected through faces and edges, not corners`() {
		val vein = setOf(BlockPos(0, 0, 0), BlockPos(1, 0, 0), BlockPos(2, 1, 0), BlockPos(3, 2, 1), BlockPos(5, 0, 0))
		val start = BlockPos(0, 0, 0)
		val found = MiningSearchCore.connected(start, 64) { it in vein }
		// (2,1,0) is an edge neighbour of (1,0,0); (3,2,1) only touches it at a corner; (5,0,0) is apart.
		assertEquals(setOf(BlockPos(0, 0, 0), BlockPos(1, 0, 0), BlockPos(2, 1, 0)), found)
		assertEquals(18, MiningSearchCore.NEIGHBOURS_18.size)
		// The start counts even when it is no member (the block just mined), and the limit holds.
		val fromAir = MiningSearchCore.connected(BlockPos(-1, 0, 0), 64) { it in vein }
		assertTrue(BlockPos(-1, 0, 0) in fromAir && BlockPos(2, 1, 0) in fromAir)
		assertEquals(2, MiningSearchCore.connected(start, 2) { it in vein }.size)
	}
}
