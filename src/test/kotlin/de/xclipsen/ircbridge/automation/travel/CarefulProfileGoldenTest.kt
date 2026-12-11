package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The careful walk profile (the default, which the Hideonleaf bot and the planner benchmark use) plans and walks byte
 * for byte as before the follow profile came: fingerprints of the plans on a fixed synthetic course (terraces, steps,
 * drops, cliffs, holes, walls, water and lava; walk-only and teleport requests, with and without the Autostep
 * Talisman) and of [WalkModel.forward]'s decisions over a grid of walk states, taken on the planner and walk model
 * before the follow profile. A change to the careful profile shows up here; update the fingerprints only on purpose.
 */
class CarefulProfileGoldenTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val water = WarpBlockInfo(WarpBlocks.AIR or WarpBlocks.WATER, TransmissionFlags.PASSABLE, DoubleArray(0), "water")
	private val lava = WarpBlockInfo(WarpBlocks.PASSABLE or WarpBlocks.HARMFUL, TransmissionFlags.PASSABLE, DoubleArray(0), "lava")
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "stone",
	)

	@Test
	fun carefulPlansAreUnchanged() {
		val plans = PLAN_CASES.map { plan(it) }
		// The course must give each case a real route: a fingerprint of nothing would prove nothing.
		plans.forEachIndexed { index, plan ->
			assertTrue(plan.steps.size >= if (PLAN_CASES[index].teleports) 1 else 3, "case ${index + 1} has only ${plan.steps.size} steps")
		}
		val actual = plans.map { fingerprint(it) }
		assertEquals(EXPECTED_PLANS, actual, "careful plans changed: ${actual.joinToString { "0x" + java.lang.Long.toHexString(it) + "L" }}")
	}

	@Test
	fun carefulWalkDecisionsAreUnchanged() {
		val actual = WALK_PATHS.map { decisions(it) }
		assertEquals(EXPECTED_WALK, actual, "careful walk decisions changed: ${actual.joinToString { "0x" + java.lang.Long.toHexString(it) + "L" }}")
	}

	// ── The course ────────────────────────────────────────────────────────

	/** Ground top (the highest stone) of column x, z, or [VOID] for a column without ground. */
	private fun groundTop(x: Int, z: Int): Int {
		if (x !in -40..40 || z !in -40..40) return VOID
		if (hash(x, z, 1) % 37 == 0) return VOID
		val level = TERRACES[hash(Math.floorDiv(x, 8), Math.floorDiv(z, 8), 0) % TERRACES.size]
		return 100 + level - if (pool(x, z) != POOL_NONE) 1 else 0
	}

	private fun pool(x: Int, z: Int): Int = when {
		hash(Math.floorDiv(x, 5), Math.floorDiv(z, 5), 3) % 11 == 0 -> POOL_WATER
		hash(x, z, 4) % 61 == 0 -> POOL_LAVA
		else -> POOL_NONE
	}

	private val course = WarpCells { x, y, z ->
		val top = groundTop(x, z)
		when {
			top == VOID -> air
			y in 90..top -> stone
			y == top + 1 && pool(x, z) == POOL_WATER -> water
			y == top + 1 && pool(x, z) == POOL_LAVA -> lava
			y in top + 1..top + 2 && pool(x, z) == POOL_NONE && hash(x, z, 2) % 23 == 0 -> stone
			else -> air
		}
	}

	/** The feet cell standing on column x, z (its ground top + 1). */
	private fun feet(x: Int, z: Int): Long = BlockPos.asLong(x, groundTop(x, z) + 1, z)

	private class Case(
		val startX: Int, val startZ: Int, val goal: (CarefulProfileGoldenTest) -> TravelGoal, val teleports: Boolean, val autostep: Boolean,
		val cameraYaw: Float = Float.NaN, val speed: Double = 0.4,
	)

	private fun plan(case: Case): TravelPlan {
		val start = feet(case.startX, case.startZ)
		val goal = case.goal(this)
		val request = TravelPlanRequest(
			1L, start, case.startX + 0.5, BlockPos.getY(start).toDouble(), case.startZ + 0.5, goal, 57.0, 12.0,
			allowEther = case.teleports, allowAotv = case.teleports,
			blocked = LongOpenHashSet().apply { if (goal.kind == TravelGoal.Kind.ETHER_ONTO) add(BlockPos.asLong(goal.x, goal.y + 1, goal.z)) },
			budgetMs = 60_000L, mana = if (case.teleports) 600 else -1, maxMana = if (case.teleports) 1_000 else -1, manaRegenPerTick = 1.0,
			routeSeed = 11L, cameraYaw = case.cameraYaw, cameraPitch = if (case.cameraYaw.isNaN()) Float.NaN else 10.0f,
			movementSpeed = case.speed, autostep = case.autostep,
		)
		return RouteSearch(request, course, System.nanoTime()).run()
	}

	private fun near(x: Int, z: Int, radius: Double): TravelGoal = TravelGoal(TravelGoal.Kind.NEAR, x, groundTop(x, z) + 1, z, radius)

	private fun column(x: Int, z: Int, radius: Double): TravelGoal = TravelGoal(TravelGoal.Kind.NEAR_COLUMN, x, groundTop(x, z) + 1, z, radius)

	private fun ether(x: Int, z: Int): TravelGoal = TravelGoal(TravelGoal.Kind.ETHER_ONTO, x, groundTop(x, z), z, 0.0)

	private fun fingerprint(plan: TravelPlan): Long {
		var h = mix(plan.steps.size.toLong(), if (plan.complete) 1L else 0L)
		for (step in plan.steps) {
			h = mix(h, step.kind.ordinal.toLong())
			h = mix(h, step.to)
			h = mix(h, step.target)
			h = mix(h, step.yaw.toRawBits().toLong())
			h = mix(h, step.pitch.toRawBits().toLong())
		}
		return mix(h, plan.ticks.toRawBits())
	}

	// ── The walk model ────────────────────────────────────────────────────

	/** All [WalkModel.forward] results for [path] (from the cell west of its first) over a grid of feet, motion, facing and keys. */
	private fun decisions(path: List<Long>): Long {
		val start = BlockPos.asLong(BlockPos.getX(path[0]) - 1, 101, BlockPos.getZ(path[0]))
		val scratch = DoubleArray(2)
		var h = path.size.toLong()
		for (index in path.indices) {
			val cell = path[index]
			for (ox in -2..2) for (oz in -2..2) {
				val x = BlockPos.getX(cell) + 0.5 + ox * 0.45
				val z = BlockPos.getZ(cell) + 0.5 + oz * 0.45
				for (vxStep in -2..2) for (vzStep in -2..2) {
					val vx = vxStep * 0.3
					val vz = vzStep * 0.3
					for (yaw in YAWS) for (speed in SPEEDS) for (keys in 0 until 4) for (crouch in CROUCHES) {
						val decision = WalkModel.forward(
							path, index, start, x, z, vx, vz, yaw, speed, keys and 1 != 0, keys and 2 != 0, keys == 1, crouch, scratch,
						)
						h = mix(h, decision.toLong())
					}
				}
			}
		}
		return h
	}

	companion object {
		private const val VOID = Int.MIN_VALUE
		private const val POOL_NONE = 0
		private const val POOL_WATER = 1
		private const val POOL_LAVA = 2
		private val TERRACES = intArrayOf(0, 1, -1, 2, -2, 0, 1, 3, -4, 0, -3, 1)

		private val YAWS = floatArrayOf(0.0f, 45.0f, -90.0f, 180.0f, 300.0f)
		private val SPEEDS = doubleArrayOf(0.1, 0.4)
		private val CROUCHES = doubleArrayOf(1.0, 0.3)

		private fun hash(x: Int, z: Int, salt: Int): Int {
			var h = x * 73_856_093 xor z * 19_349_663 xor salt * 83_492_791
			h = h xor (h ushr 13)
			h *= 0x5bd1e995
			h = h xor (h ushr 15)
			return h and 0x7fffffff
		}

		private fun mix(h: Long, value: Long): Long {
			var x = h * -0x61c8864680b583ebL + value
			x = x xor (x ushr 31)
			x *= -0x40a7b892e31b1a47L
			return x xor (x ushr 29)
		}

		private fun cells(vararg xz: Int): List<Long> = (xz.indices step 2).map { BlockPos.asLong(xz[it], 101, xz[it + 1]) }

		private val PLAN_CASES = listOf(
			Case(0, 0, { it.near(20, 3, 1.0) }, teleports = false, autostep = false),
			Case(0, 0, { it.near(20, 3, 1.0) }, teleports = false, autostep = true),
			Case(0, 0, { it.near(-18, 22, 2.0) }, teleports = false, autostep = false, cameraYaw = 90.0f),
			Case(0, 0, { it.near(-18, 22, 2.0) }, teleports = false, autostep = true, cameraYaw = -45.0f),
			Case(5, -12, { it.near(31, 30, 1.5) }, teleports = false, autostep = true),
			Case(5, -12, { it.column(-30, -30, 2.0) }, teleports = false, autostep = false),
			Case(-20, 10, { it.near(12, -25, 1.0) }, teleports = false, autostep = true, speed = 0.1),
			Case(-20, 10, { it.near(12, -25, 1.0) }, teleports = false, autostep = false, speed = 0.5),
			Case(0, 0, { it.near(30, 30, 1.0) }, teleports = true, autostep = false),
			Case(0, 0, { it.near(30, 30, 1.0) }, teleports = true, autostep = true, cameraYaw = 200.0f),
			Case(-33, 4, { it.ether(25, -20) }, teleports = true, autostep = false),
			Case(-33, 4, { it.ether(25, -20) }, teleports = true, autostep = true),
			Case(14, 14, { it.near(-25, -35, 2.0) }, teleports = true, autostep = true),
			Case(14, 14, { it.column(-5, 37, 2.0) }, teleports = true, autostep = false, cameraYaw = 0.0f),
		)

		/** Straight on, an L-turn, a diagonal run into a straight, a zigzag and a reversal. */
		private val WALK_PATHS = listOf(
			cells(1, 0, 2, 0, 3, 0, 4, 0, 5, 0),
			cells(1, 0, 2, 0, 3, 0, 3, 1, 3, 2, 3, 3),
			cells(1, 1, 2, 2, 3, 3, 4, 3, 5, 3),
			cells(1, 0, 2, 1, 3, 1, 4, 2, 5, 2, 6, 3),
			cells(1, 0, 2, 0, 2, 1, 1, 1, 0, 1),
		)

		private val EXPECTED_PLANS = ulongArrayOf(
			0x15dacbaf680df5d7UL, 0x5823bb358b237113UL, 0x28f958504ebe7193UL, 0xaf220541171ce383UL, 0xb9a70b07384ae98UL,
			0x6aa17824115b7f37UL, 0x14c72c69fb759ef4UL, 0x7d7fac67b9d137eaUL, 0xc4112b6e6a7d741dUL, 0x8b00adb77efcf3a6UL,
			0x71e87578a0f4ae35UL, 0x71e87578a0f4ae35UL, 0x7882eba7cbfd055dUL, 0x3f0ace226c5dd78aUL,
		).map { it.toLong() }

		private val EXPECTED_WALK = ulongArrayOf(
			0x7b31c1938ea52b18UL, 0xdfd6b9d14c2cc05eUL, 0xdcc5f5a8a6674196UL, 0xd8fcfbaf60e46be7UL, 0xfee1db6cda29129dUL,
		).map { it.toLong() }
	}
}
