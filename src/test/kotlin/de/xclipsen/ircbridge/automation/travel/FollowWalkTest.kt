package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The follow walk profile: the string-pulled legs, corridors, coasts and brake marks of [FollowWalks.build], the coast
 * classification, the follow-only planner rules (diagonal step-ups, no step-up right after a sneak, the turn cost) and
 * the steering helpers. The careful profile staying unchanged is [CarefulProfileGoldenTest]'s job.
 */
class FollowWalkTest {
	// ── FollowWalks.build on a hand-made terrain ─────────────────────────

	@Test
	fun straightRunOnFlatGroundIsOneLeg() {
		val terrain = Terrain(ground = { x, z -> if (x in -5..20 && z in -5..5) 100 else null })
		val walk = build(terrain, run((0..10).map { cell(it, 101, 0) }))
		assertArrayEquals(doubleArrayOf(0.5, 10.5), walk.xs)
		assertArrayEquals(intArrayOf(-1, 9), walk.cellIndex)
		assertFalse(walk.brake.any { it })
		assertTrue(walk.corridorClear(walk.xs[0], walk.zs[0], walk.xs[1], walk.zs[1]))
		assertTrue(walk.coast.containsAll(walk.corridor))
	}

	@Test
	fun voidAheadOfTheEndBrakesAndStaysOutOfTheCoast() {
		val terrain = Terrain(ground = { x, z -> if (x in -5..11 && z in -5..5) 100 else null })
		val walk = build(terrain, run((0..10).map { cell(it, 101, 0) }))
		assertTrue(walk.brake.last(), "the void two blocks past the end lies within the coast")
		assertFalse(walk.coasts(12.5, 0.5))
		assertTrue(walk.coasts(11.5, 0.5))
		// A slow coast stays on the ground, a fast one would carry the feet into the void.
		assertTrue(WalkModel.coastStays(walk, 10.5, 0.5, 0.3, 0.0))
		assertFalse(WalkModel.coastStays(walk, 10.5, 0.5, 1.0, 0.0))
	}

	@Test
	fun wallForcesACornerAndAHarmfulDropStraightOnBrakes() {
		val walk = build(lTerrain(dropTop = null), lRun())
		assertEquals(3, walk.size, "start, the corner beside the wall, the end")
		assertEquals(5.5, walk.xs[1])
		assertEquals(0.5, walk.zs[1])
		assertTrue(walk.brake[1], "straight on from the corner lies the void")
		assertFalse(walk.brake[2])
		for (x in 7..9) for (z in -1..1) assertFalse(walk.coast.contains(WalkModel.column(x, z)), "void column $x,$z in the coast")
		assertTrue(walk.coast.contains(WalkModel.column(6, 0)))
		assertLegsClear(walk)
		for (x in 0..4) for (z in 1..6) assertFalse(walk.corridor.contains(WalkModel.column(x, z)), "wall column $x,$z in the corridor")
	}

	@Test
	fun harmlessDropStraightOnJoinsTheCoast() {
		val walk = build(lTerrain(dropTop = 98), lRun())
		assertFalse(walk.brake[1], "a fall of two blocks is harmless")
		assertTrue(walk.coast.contains(WalkModel.column(7, 0)))
	}

	@Test
	fun deepFallStraightOnBrakes() {
		val walk = build(lTerrain(dropTop = 95), lRun())
		assertTrue(walk.brake[1], "a fall of five blocks hurts")
		assertFalse(walk.coast.contains(WalkModel.column(7, 0)))
	}

	@Test
	fun holeBesideTheLegStaysOutOfTheCoast() {
		val hole = WalkModel.column(4, 1)
		val terrain = Terrain(ground = { x, z -> if (x in -5..20 && z in -5..5 && WalkModel.column(x, z) != hole) 100 else null })
		val walk = build(terrain, run((0..10).map { cell(it, 101, 0) }))
		assertEquals(2, walk.size, "the hole beside the line does not break the leg")
		assertFalse(walk.coast.contains(hole))
		assertTrue(walk.coast.contains(WalkModel.column(4, -1)))
	}

	@Test
	fun stepDownIsPartOfALeg() {
		val terrain = Terrain(ground = { x, z -> if (x !in -5..20 || z !in -5..5) null else if (x < 4) 100 else 99 })
		val cells = (0..3).map { cell(it, 101, 0) } + (4..9).map { cell(it, 100, 0) }
		val walk = build(terrain, run(cells))
		assertEquals(2, walk.size)
		assertTrue(walk.corridor.contains(WalkModel.column(4, 0)))
	}

	@Test
	fun riseIsALegOfItsOwn() {
		val terrain = Terrain(ground = { x, z -> if (x !in -5..20 || z !in -5..5) null else if (x < 4) 100 else 101 })
		val cells = (0..3).map { cell(it, 101, 0) } + (4..8).map { cell(it, 102, 0) }
		val walk = build(terrain, run(cells))
		assertArrayEquals(doubleArrayOf(0.5, 3.5, 4.5, 8.5), walk.xs)
		assertArrayEquals(intArrayOf(-1, 2, 3, 7), walk.cellIndex)
	}

	@Test
	fun teleportStepsSplitTheRuns() {
		val terrain = Terrain(ground = { x, z -> if (x in -5..30 && z in -5..5) 100 else null })
		val steps = (1..4).map { TravelStep(TravelStepKind.WALK, cell(it, 101, 0)) } +
			TravelStep(TravelStepKind.ETHER, cell(12, 101, 0)) +
			(13..15).map { TravelStep(TravelStepKind.WALK, cell(it, 101, 0)) }
		val walks = FollowWalks.build(terrain, steps, cell(0, 101, 0), 0.5, 0.5, REACH)
		assertEquals(2, walks.size)
		assertEquals(0, walks[0].firstStep)
		assertEquals(4, walks[0].endStep)
		assertEquals(5, walks[1].firstStep)
		assertEquals(8, walks[1].endStep)
		assertEquals(12.5, walks[1].xs[0])
	}

	// ── The coast classification ─────────────────────────────────────────

	@Test
	fun coastClassification() {
		val lavaAt = WalkModel.column(2, 0)
		val lavaBelow = WalkModel.column(6, 0)
		val water = WalkModel.column(5, 0)
		val terrain = Terrain(
			ground = { x, z ->
				when (x) {
					0 -> 100
					1 -> 99
					2 -> 100
					3 -> 97
					4 -> 96
					5 -> 96
					6 -> 97
					else -> null
				}
			},
			walls = LongOpenHashSet(longArrayOf(WalkModel.column(8, 0))),
			lava = LongOpenHashSet(longArrayOf(lavaAt, lavaBelow)),
			water = LongOpenHashSet(longArrayOf(water)),
		)
		fun at(x: Int) = FollowWalks.classify(terrain, x, 101, 0)
		assertEquals(FollowWalks.Coast.HOLDS, at(0), "level ground")
		assertEquals(FollowWalks.Coast.HOLDS, at(1), "one block lower")
		assertEquals(FollowWalks.Coast.HARMFUL, at(2), "lava at the feet")
		assertEquals(FollowWalks.Coast.HARMLESS, at(3), "a fall of three blocks")
		assertEquals(FollowWalks.Coast.HARMFUL, at(4), "a fall of four blocks")
		assertEquals(FollowWalks.Coast.HARMLESS, at(5), "water four blocks down")
		assertEquals(FollowWalks.Coast.HARMFUL, at(6), "lava three blocks down")
		assertEquals(FollowWalks.Coast.HARMFUL, at(7), "void")
	}

	// ── The planner ──────────────────────────────────────────────────────

	@Test
	fun onlyFollowPlansShipFollowWalks() {
		val course = course { x, z -> if (x in -5..20 && z in -6..12) 100 else VOID }
		assertTrue(plan(course, 0, 0, 14, 6, WalkProfile.CAREFUL).followWalks.isEmpty())
		val plan = plan(course, 0, 0, 14, 6, WalkProfile.FOLLOW)
		assertTrue(plan.complete)
		assertEquals(1, plan.followWalks.size)
		val walk = plan.followWalks[0]
		assertEquals(0, walk.firstStep)
		assertEquals(plan.steps.size, walk.endStep)
		assertEquals(2, walk.size, "open ground: one straight leg")
	}

	@Test
	fun followLegsStayOffHolesAndWalls() {
		val hole = { x: Int, z: Int -> x in 6..7 && z in -1..1 }
		val wall = { x: Int, z: Int -> x in 10..11 && z in -2..0 }
		val course = course(walls = wall) { x, z -> if (x in -5..20 && z in -6..6 && !hole(x, z)) 100 else VOID }
		val plan = plan(course, 0, 0, 16, 0, WalkProfile.FOLLOW)
		assertTrue(plan.complete)
		val walk = plan.followWalks.single()
		assertTrue(walk.size > 2, "the holes and walls on the line force corners")
		assertLegsClear(walk)
		for (x in -5..20) for (z in -6..6) {
			val column = WalkModel.column(x, z)
			if (hole(x, z)) assertFalse(walk.coast.contains(column), "hole column $x,$z in the coast")
			if (hole(x, z) || wall(x, z)) assertFalse(walk.corridor.contains(column), "column $x,$z in the corridor")
		}
	}

	@Test
	fun diagonalStepUpsOnlyWithTheFollowProfile() {
		val course = stepCourse()
		assertTrue(diagonalRises(plan(course, 0, 0, 6, 6, WalkProfile.FOLLOW, autostep = true)) > 0)
		assertEquals(0, diagonalRises(plan(course, 0, 0, 6, 6, WalkProfile.CAREFUL, autostep = true)))
		assertEquals(0, diagonalRises(plan(course, 0, 0, 6, 6, WalkProfile.FOLLOW, autostep = false)))
	}

	@Test
	fun noStepUpRightAfterASneak() {
		val plan = plan(stepCourse(), 0, 0, 6, 6, WalkProfile.FOLLOW, autostep = true, sinceSneakTicks = 0)
		assertTrue(plan.complete)
		assertEquals(0, diagonalRises(plan), "the step height may still be the sneaking one")
	}

	@Test
	fun followDropsLandWithinThreeBlocksOfTheTakeOff() {
		// A 3-block drop onto a one-wide ledge (x 3, top 97) and 2 more onto the floor (top 95); beside it (z 2..4) a
		// staircase of single steps down to the same floor. A run dropping onto the ledge flies over it and falls five
		// blocks: the follow plan takes the stairs, the careful one walks cell by cell.
		val course = course { x, z ->
			when {
				x !in -5..12 || z !in -2..4 -> VOID
				x <= 2 -> 100
				z <= 1 -> if (x == 3) 97 else 95
				else -> maxOf(95, 102 - x)
			}
		}
		val follow = plan(course, 0, 0, 8, 0, WalkProfile.FOLLOW)
		assertTrue(follow.complete, follow.note)
		assertFalse(dropsOntoLedge(follow), "follow plan ${follow.steps.map { BlockPos.of(it.to) }}")
		assertTrue(follow.steps.any { BlockPos.getZ(it.to) >= 2 && BlockPos.getY(it.to) in 97..99 }, "the staircase's single steps stay walkable")
		val careful = plan(course, 0, 0, 8, 0, WalkProfile.CAREFUL)
		assertTrue(careful.complete, careful.note)
		assertTrue(dropsOntoLedge(careful), "the careful profile keeps its way over the ledge")
	}

	@Test
	fun followDropsCountTheGroundTheFlightCarriesOnTo() {
		// Two, one and one more down (the crypt tunnel's other way, x 3..5) beside a staircase of single steps (z 2..4):
		// from the edge of the two a run flies over both one-wide steps and falls four.
		val course = course { x, z ->
			when {
				x !in -5..12 || z !in -2..4 -> VOID
				x <= 2 -> 100
				z <= 1 -> when (x) { 3 -> 98; 4 -> 97; else -> 96 }
				else -> maxOf(96, 102 - x)
			}
		}
		val follow = plan(course, 0, 0, 8, 0, WalkProfile.FOLLOW)
		assertTrue(follow.complete, follow.note)
		assertFalse(dropsOntoLedge(follow), "follow plan ${follow.steps.map { BlockPos.of(it.to) }}")
		val careful = plan(course, 0, 0, 8, 0, WalkProfile.CAREFUL)
		assertTrue(dropsOntoLedge(careful), "the careful profile keeps its way down the steps")
	}

	@Test
	fun followDropChainsCountSlabs() {
		// Two down onto a one-wide ledge (x 3, feet 99), then one cell down onto bottom slabs (feet 97.5): three cells in
		// whole blocks, three and a half for the feet. Beside it (z 2..4) single steps down to the same slab floor.
		val slab = WarpBlockInfo(
			WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.5, 1.0), "slab",
		)
		val top = { x: Int, z: Int ->
			when {
				x !in -5..12 || z !in -2..4 -> VOID
				x <= 2 -> 100
				z <= 1 -> if (x == 3) 98 else 96
				else -> if (x <= 5) 102 - x else 96
			}
		}
		val slabFloor = { x: Int, z: Int -> x >= 4 && (z <= 1 || x >= 6) }
		val cells = WarpCells { x, y, z ->
			val t = top(x, z)
			when {
				t == VOID -> air
				y in 90..t -> stone
				y == t + 1 && slabFloor(x, z) -> slab
				else -> air
			}
		}
		val start = cell(0, 101, 0)
		fun plan(profile: WalkProfile): TravelPlan {
			val request = TravelPlanRequest(
				1L, start, 0.5, 101.0, 0.5, TravelGoal(TravelGoal.Kind.NEAR, 8, 98, 0, 0.5), 57.0, 12.0,
				allowEther = false, allowAotv = false, blocked = LongOpenHashSet(), budgetMs = 60_000L, mana = -1, maxMana = -1,
				manaRegenPerTick = 1.0, routeSeed = 11L, movementSpeed = 0.4, walkProfile = profile,
			)
			return RouteSearch(request, cells, System.nanoTime()).run()
		}
		// From the ledge itself the step down onto the slabs is harmless; from the top the flight carries on over them.
		val follow = plan(WalkProfile.FOLLOW)
		assertTrue(follow.complete, follow.note)
		assertFalse(dropsOntoLedge(follow), "follow plan ${follow.steps.map { BlockPos.of(it.to) }}")
		val careful = plan(WalkProfile.CAREFUL)
		assertTrue(careful.complete, careful.note)
		assertTrue(dropsOntoLedge(careful), "the careful plan drops onto the ledge")
	}

	@Test
	fun followRoutesTurnLessOnOpenGround() {
		val course = course { x, z -> if (x in -5..20 && z in -6..12) 100 else VOID }
		var careful = 0
		var follow = 0
		for ((gx, gz) in listOf(9 to 3, 4 to 9, 12 to 2, 15 to 7, 7 to 11, 13 to -4)) for (seed in 1L..4L) {
			careful += turns(plan(course, 0, 0, gx, gz, WalkProfile.CAREFUL, seed = seed), cell(0, 101, 0))
			follow += turns(plan(course, 0, 0, gx, gz, WalkProfile.FOLLOW, seed = seed), cell(0, 101, 0))
		}
		assertTrue(follow < careful, "follow routes turn $follow times, careful ones $careful")
	}

	// ── The descent guard ────────────────────────────────────────────────

	/** Walk cells one block apart along the legs (cell i at arc i + 1), the start at arc 0. */
	private fun descent(
		cellY: DoubleArray, startY: Double, progress: Double, y: Double, speed: Double, push: Double, safeFall: Double = WalkModel.SAFE_FALL,
	): Boolean =
		WalkModel.descentSafe(
			DoubleArray(cellY.size) { it + 1.0 }, cellY, startY, 0, cellY.size.toDouble(), progress, y, 0.0, speed, true, 0.0, push, safeFall,
		)

	@Test
	fun descentGuardOnAStandingStartAtSpeed400() {
		// Speed 400: a sprinting press from rest pushes 0.51 blocks per tick, a walking one 0.39.
		val sprint = WalkModel.acceleration(0.4, true)
		val walk = WalkModel.acceleration(0.4, false)
		// One step then two (a chain the planner allows): close to the edge even the walking start flies over both
		// steps, three blocks in all, which still lands without damage.
		val chain = doubleArrayOf(100.0, 100.0, 99.0, 97.0, 97.0, 97.0, 97.0)
		assertTrue(descent(chain, 100.0, 2.0, 100.0, 0.0, walk))
		assertFalse(descent(chain, 100.0, 2.2, 100.0, 0.0, sprint), "the sprinting start flies over both steps")
		assertTrue(descent(chain, 100.0, 2.2, 100.0, 0.0, walk), "the walking start lands on the first")
		assertFalse(descent(chain, 100.0, 2.4, 100.0, 0.0, walk))
		assertTrue(descent(chain, 100.0, 2.4, 100.0, 0.0, walk, WalkModel.PLANNED_FALL_MAX), "three blocks in all land without damage")
		// Two then two more (the crypt ledge's shape, no longer planned): no start from the edge lands safely.
		val ledge = doubleArrayOf(100.0, 100.0, 98.0, 96.0, 96.0, 96.0, 96.0)
		assertFalse(descent(ledge, 100.0, 2.2, 100.0, 0.0, walk, WalkModel.PLANNED_FALL_MAX))
	}

	@Test
	fun descentGuardOnFlatGround() {
		assertTrue(descent(DoubleArray(10) { 100.0 }, 100.0, 0.0, 100.0, 1.0, 0.5))
	}

	@Test
	fun descentGuardStopsAFastRunDownAStaircase() {
		val stairs = DoubleArray(10) { 99.0 - it }
		assertFalse(descent(stairs, 100.0, 0.3, 100.0, 0.6, 0.5), "a fast run flies over several steps")
		assertTrue(descent(stairs, 100.0, 0.3, 100.0, 0.0, 0.0), "a standing run flies off nothing")
	}

	@Test
	fun descentGuardKeepsFlightsWithinTheWalk() {
		val endDrop = doubleArrayOf(100.0, 100.0, 100.0, 100.0, 98.0, 98.0)
		assertFalse(descent(endDrop, 100.0, 3.0, 100.0, 1.0, 0.5), "a fast flight off the drop lands past the walk's end")
		assertTrue(descent(endDrop, 100.0, 4.4, 100.0, 0.0, 0.5), "a press from standing at its edge lands in the walk's last cell")
	}

	@Test
	fun descentGuardWithoutHeightsYet() {
		// The careful end can start on a follow walk's first tick, before the cells' heights are read.
		assertTrue(WalkModel.descentSafe(doubleArrayOf(1.0, 2.0), DoubleArray(0), 100.0, 0, 2.0, 0.0, 100.0, 0.0, 1.0, true, 0.0, 0.5))
	}

	@Test
	fun descentGuardTakesAPlannedDropOfThreeBlocks() {
		val drop = doubleArrayOf(100.0, 100.0, 100.0, 97.0, 97.0, 97.0, 97.0, 97.0)
		assertTrue(descent(drop, 100.0, 3.3, 100.0, 0.0, 0.5))
		val deep = doubleArrayOf(100.0, 100.0, 100.0, 96.0, 96.0, 96.0, 96.0, 96.0)
		assertFalse(descent(deep, 100.0, 3.3, 100.0, 0.0, 0.5), "a fall of four blocks hurts, planned or not")
	}

	// ── Steering ─────────────────────────────────────────────────────────

	@Test
	fun steerKeys() {
		assertEquals(SteerKeys.FORWARD, SteerKeys.keys(0.0))
		assertEquals(SteerKeys.FORWARD, SteerKeys.keys(-15.0))
		assertEquals(SteerKeys.FORWARD or SteerKeys.RIGHT, SteerKeys.keys(45.0))
		assertEquals(SteerKeys.FORWARD or SteerKeys.LEFT, SteerKeys.keys(-75.0))
		assertEquals(SteerKeys.RIGHT, SteerKeys.keys(100.0))
		assertEquals(0, SteerKeys.keys(-150.0))
	}

	@Test
	fun steerDirections() {
		val out = DoubleArray(2)
		assertFalse(SteerKeys.direction(0, 0.0f, out))
		assertTrue(SteerKeys.direction(SteerKeys.FORWARD, 0.0f, out))
		assertArrayEquals(doubleArrayOf(0.0, 1.0), out, 1.0E-9, "yaw 0 faces south (+z)")
		SteerKeys.direction(SteerKeys.LEFT, 0.0f, out)
		assertArrayEquals(doubleArrayOf(1.0, 0.0), out, 1.0E-9, "facing south, left is east")
		SteerKeys.direction(SteerKeys.FORWARD or SteerKeys.RIGHT, 90.0f, out)
		val half = Math.sqrt(0.5)
		assertArrayEquals(doubleArrayOf(-half, -half), out, 1.0E-9, "facing west, forward and right push north-west")
	}

	// ── Helpers ──────────────────────────────────────────────────────────

	private fun assertLegsClear(walk: FollowWalk) {
		for (i in 0 until walk.size - 1) {
			assertTrue(walk.corridorClear(walk.xs[i], walk.zs[i], walk.xs[i + 1], walk.zs[i + 1]), "leg $i leaves its corridor")
		}
	}

	private fun cell(x: Int, y: Int, z: Int): Long = BlockPos.asLong(x, y, z)

	private class Run(val start: Long, val steps: List<TravelStep>)

	private fun run(cells: List<Long>): Run = Run(cells[0], cells.drop(1).map { TravelStep(TravelStepKind.WALK, it) })

	private fun build(terrain: FollowTerrain, run: Run): FollowWalk =
		FollowWalks.build(terrain, run.steps, run.start, BlockPos.getX(run.start) + 0.5, BlockPos.getZ(run.start) + 0.5, REACH).single()

	/** An L: east along z 0 to x 5, then north to z 6, a wall inside the L, and straight on from the corner [dropTop] (null: void). */
	private fun lTerrain(dropTop: Int?): Terrain {
		val walls = LongOpenHashSet()
		for (x in 0..4) for (z in 1..6) walls.add(WalkModel.column(x, z))
		return Terrain(
			ground = { x, z ->
				when {
					x !in -5..15 || z !in -5..12 -> null
					x >= 7 && z <= 1 -> dropTop
					else -> 100
				}
			},
			walls = walls,
		)
	}

	private fun lRun(): Run = run((0..5).map { cell(it, 101, 0) } + (1..6).map { cell(5, 101, it) })

	/**
	 * Ground at y [top] per column (null: void), with a two-high wall on [walls], lava or water in the feet block of
	 * [lava] and [water] columns: the same answers [RouteSearch.followTerrain] gives for such a course.
	 */
	private class Terrain(
		val ground: (Int, Int) -> Int?,
		val walls: LongOpenHashSet = LongOpenHashSet(),
		val lava: LongOpenHashSet = LongOpenHashSet(),
		val water: LongOpenHashSet = LongOpenHashSet(),
	) : FollowTerrain {
		override fun flags(x: Int, y: Int, z: Int): Int {
			val top = ground(x, z) ?: return WarpBlocks.AIR
			val column = WalkModel.column(x, z)
			return when {
				y <= top -> SOLID
				y <= top + 2 && walls.contains(column) -> SOLID
				y == top + 1 && lava.contains(column) -> WarpBlocks.PASSABLE or WarpBlocks.HARMFUL
				y == top + 1 && water.contains(column) -> WarpBlocks.AIR or WarpBlocks.WATER
				else -> WarpBlocks.AIR
			}
		}

		override fun standable(x: Int, y: Int, z: Int): Boolean {
			val feet = flags(x, y, z)
			return feet and WarpBlocks.PASSABLE != 0 && feet and WarpBlocks.HARMFUL == 0 &&
				flags(x, y + 1, z) and WarpBlocks.PASSABLE != 0 && flags(x, y - 1, z) and WarpBlocks.SUPPORT != 0
		}

		override fun dry(x: Int, y: Int, z: Int): Boolean = (flags(x, y, z) or flags(x, y + 1, z)) and WarpBlocks.WATER == 0

		override fun coastHolds(x: Int, y: Int, z: Int): Boolean {
			val feet = flags(x, y, z)
			if (feet and WarpBlocks.PASSABLE == 0) return true
			if (feet and WarpBlocks.HARMFUL != 0) return false
			return standable(x, y, z) || standable(x, y - 1, z)
		}
	}

	// ── The planner's course ─────────────────────────────────────────────

	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "stone",
	)

	private class Course(val cells: WarpCells, val top: (Int, Int) -> Int)

	/** Ground tops per column ([VOID]: none) and two-high [walls] on them. */
	private fun course(walls: (Int, Int) -> Boolean = { _, _ -> false }, top: (Int, Int) -> Int): Course =
		Course(
			WarpCells { x, y, z ->
				val t = top(x, z)
				when {
					t == VOID -> air
					y in 90..t -> stone
					y in t + 1..t + 2 && walls(x, z) -> stone
					else -> air
				}
			},
			top,
		)

	/** Ground at 100, one block higher where x and z are both at least 2: the way to (6, 6) rises on the diagonal. */
	private fun stepCourse(): Course = course { x, z -> if (x !in -5..12 || z !in -5..12) VOID else if (x >= 2 && z >= 2) 101 else 100 }

	private fun plan(
		course: Course, sx: Int, sz: Int, gx: Int, gz: Int, profile: WalkProfile, autostep: Boolean = false, sinceSneakTicks: Int = Int.MAX_VALUE,
		seed: Long = 11L,
	): TravelPlan {
		val start = cell(sx, course.top(sx, sz) + 1, sz)
		val goal = TravelGoal(TravelGoal.Kind.NEAR, gx, course.top(gx, gz) + 1, gz, 0.5)
		val request = TravelPlanRequest(
			1L, start, sx + 0.5, BlockPos.getY(start).toDouble(), sz + 0.5, goal, 57.0, 12.0,
			allowEther = false, allowAotv = false, blocked = LongOpenHashSet(), budgetMs = 60_000L, mana = -1, maxMana = -1,
			manaRegenPerTick = 1.0, routeSeed = seed, movementSpeed = 0.4, autostep = autostep, walkProfile = profile,
			sinceSneakTicks = sinceSneakTicks,
		)
		return RouteSearch(request, course.cells, System.nanoTime()).run()
	}

	/** The plan's walk steps (from the start (0, 101, 0)) that rise a block while moving diagonally. */
	private fun diagonalRises(plan: TravelPlan): Int {
		var previous = cell(0, 101, 0)
		var count = 0
		for (step in plan.steps) {
			val dx = BlockPos.getX(step.to) - BlockPos.getX(previous)
			val dz = BlockPos.getZ(step.to) - BlockPos.getZ(previous)
			if (step.kind == TravelStepKind.WALK && dx != 0 && dz != 0 && BlockPos.getY(step.to) > BlockPos.getY(previous)) count++
			previous = step.to
		}
		return count
	}

	/** Whether the plan's walk (from the start (0, 101, 0)) drops from the top straight onto the ledge at x 3, z ≤ 1. */
	private fun dropsOntoLedge(plan: TravelPlan): Boolean {
		var previous = cell(0, 101, 0)
		for (step in plan.steps) {
			if (step.kind == TravelStepKind.WALK && BlockPos.getY(previous) == 101 && BlockPos.getX(step.to) == 3 && BlockPos.getZ(step.to) <= 1) return true
			previous = step.to
		}
		return false
	}

	/** Direction changes along the plan's walk from [start]. */
	private fun turns(plan: TravelPlan, start: Long): Int {
		var previous = start
		var lastX = 0
		var lastZ = 0
		var count = 0
		for (step in plan.steps) {
			val dx = Integer.signum(BlockPos.getX(step.to) - BlockPos.getX(previous))
			val dz = Integer.signum(BlockPos.getZ(step.to) - BlockPos.getZ(previous))
			if ((lastX != 0 || lastZ != 0) && (dx != lastX || dz != lastZ)) count++
			lastX = dx
			lastZ = dz
			previous = step.to
		}
		return count
	}

	companion object {
		private const val VOID = Int.MIN_VALUE
		private const val REACH = 3.0
		private const val SOLID = WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK
	}
}
