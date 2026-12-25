package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.TravelRays
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [HideonleafRouteSearch] on synthetic terrain: the cheapest way by the cost model (walk, etherwarp, transmission),
 * every landing safe, banned edges and mana respected, partial plans that still make progress, and an arena reused
 * between searches that changes nothing.
 */
class HideonleafRouteSearchTest {
	private val air = WarpBlockInfo(WarpBlocks.AIR, TransmissionFlags.PASSABLE, DoubleArray(0), "air")
	private val water = WarpBlockInfo(WarpBlocks.AIR or WarpBlocks.WATER, TransmissionFlags.PASSABLE, DoubleArray(0), "water")
	private val stone = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.FULL_CUBE, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "stone",
	)

	/** Stone ground with its top at y 100. */
	private val flat = WarpCells { _, y, _ -> if (y in 90..100) stone else air }

	/** The flat ground with a 40-wide band of water (feet level) across x 40..79 and a few 2-high pillars. */
	private val pond = WarpCells { x, y, z ->
		when {
			y in 90..100 -> stone
			y == 101 && x in 40..79 -> water
			y in 101..102 && ((x * 7 + z * 13) and 63) == 0 && x !in 40..79 -> stone
			else -> air
		}
	}

	/** A 41×41 stone platform around the start and a 5×5 pillar at x 148..152 with nothing in between or below. */
	private val islands = WarpCells { x, y, z ->
		val platform = x in -20..20 && z in -20..20
		val pillar = x in 148..152 && z in -2..2
		if (y in 90..100 && (platform || pillar)) stone else air
	}

	/** The flat ground cut by a trench across x 11..13 with nothing in it down to the void. */
	private val trench = WarpCells { x, y, _ -> if (y in 90..100 && x !in 11..13) stone else air }

	/** The flat ground with one bottomless 1×1 hole at x 1, z 0, beside the start. */
	private val hole = WarpCells { x, y, z -> if (y in 90..100 && (x != 1 || z != 0)) stone else air }

	private fun etherOnto(x: Int, z: Int) = HideonleafGoal(HideonleafGoal.Kind.ETHER_ONTO, x, 100, z, 0.0)

	private fun near(x: Int, z: Int, radius: Double = 1.0) = HideonleafGoal(HideonleafGoal.Kind.NEAR, x, 101, z, radius)

	private fun request(
		goal: HideonleafGoal,
		allowEther: Boolean = true,
		allowAotv: Boolean = true,
		blocked: LongOpenHashSet = LongOpenHashSet(),
		banned: LongOpenHashSet = LongOpenHashSet(),
		mana: Int = -1,
		cameraYaw: Float = Float.NaN,
		cameraPitch: Float = Float.NaN,
		seed: Long = 7L,
		movementSpeed: Double = 0.35,
		lookSpeed: Double = 1.0,
		startY: Double = 101.0,
	) = HideonleafPlanRequest(
		1L,
		START,
		0.5,
		startY,
		0.5,
		goal,
		ETHER_RANGE,
		AOTV_RANGE,
		allowEther = allowEther,
		allowAotv = allowAotv,
		// The goal of an etherwarp is a shulker's cell.
		blocked = blocked.apply { if (goal.kind == HideonleafGoal.Kind.ETHER_ONTO) add(BlockPos.asLong(goal.x, goal.y + 1, goal.z)) },
		bannedEdges = banned,
		// No time cut on a busy machine: the expansion cap keeps every search deterministic.
		budgetMs = 60_000L,
		mana = mana,
		maxMana = if (mana >= 0) 1_000 else -1,
		manaRegenPerTick = 1.0,
		routeSeed = seed,
		cameraYaw = cameraYaw,
		cameraPitch = cameraPitch,
		movementSpeed = movementSpeed,
		lookSpeed = lookSpeed,
	)

	/**
	 * Every step ends standing (feet and head open, support below) and off the shulkers but for the goal shot, every
	 * teleport lands dry, and every etherwarp lands where its target block puts the player.
	 */
	private fun assertSafe(plan: HideonleafPlan, cells: WarpCells, request: HideonleafPlanRequest) {
		val goalCell = if (request.goal.kind == HideonleafGoal.Kind.ETHER_ONTO) {
			BlockPos.asLong(request.goal.x, request.goal.y + 1, request.goal.z)
		} else {
			EtherwarpRays.NONE
		}
		for (step in plan.steps) {
			val x = BlockPos.getX(step.to)
			val y = BlockPos.getY(step.to)
			val z = BlockPos.getZ(step.to)
			val where = "${step.kind} to $x,$y,$z"
			assertTrue(HideonleafStands.isStandable(cells, x, y, z), "not standable: $where")
			if (step.to != goalCell) {
				assertFalse(request.blocked.contains(step.to) || request.blocked.contains(BlockPos.offset(step.to, 0, 1, 0)), "on a shulker: $where")
			}
			if (step.kind != HideonleafStepKind.WALK) assertTrue(TravelRays.isDry(cells, x, y, z), "wet landing: $where")
			if (step.kind == HideonleafStepKind.ETHER) assertEquals(step.to, EtherwarpRays.etherwarpLanding(cells, step.target), where)
		}
		assertCoastsSafely(plan, cells, request)
	}

	/**
	 * Walks stop (before a teleport or at the end) and turn only where the run, coasting about a block on in its
	 * direction, stays on its feet, and cut no corner it would drift off; a walk that starts at rest may set off in any
	 * direction.
	 */
	private fun assertCoastsSafely(plan: HideonleafPlan, cells: WarpCells, request: HideonleafPlanRequest) {
		var from = request.start
		for ((index, step) in plan.steps.withIndex()) {
			if (step.kind != HideonleafStepKind.WALK) {
				from = step.to
				continue
			}
			val x = BlockPos.getX(step.to)
			val y = BlockPos.getY(step.to)
			val z = BlockPos.getZ(step.to)
			val dx = Integer.signum(x - BlockPos.getX(from))
			val dz = Integer.signum(z - BlockPos.getZ(from))
			val next = plan.steps.getOrNull(index + 1)
			val where = "walk to $x,$y,$z heading $dx,$dz"
			if (dx != 0 && dz != 0) {
				val fromX = BlockPos.getX(from)
				val fromY = BlockPos.getY(from)
				val fromZ = BlockPos.getZ(from)
				assertTrue(coastHolds(cells, request, fromX + dx, fromY, fromZ) && coastHolds(cells, request, fromX, fromY, fromZ + dz), "cuts a corner over an edge: $where")
			}
			if (next == null || next.kind != HideonleafStepKind.WALK) {
				assertTrue(coastHolds(cells, request, x + dx, y, z + dz), "stops at an edge: $where")
				if (dx != 0 && dz != 0) {
					assertTrue(coastHolds(cells, request, x + dx, y, z) && coastHolds(cells, request, x, y, z + dz), "stops at an edge: $where")
				}
			} else if (Integer.signum(BlockPos.getX(next.to) - x) != dx || Integer.signum(BlockPos.getZ(next.to) - z) != dz) {
				assertTrue(coastHolds(cells, request, x + dx, y, z + dz), "turns at an edge: $where")
			}
			from = step.to
		}
	}

	/**
	 * The test's own coast model, read from the fixture blocks' names and collision boxes rather than the planner's
	 * flags: feet coasting into (x, y, z) stay up when a shulker stops them, a block at head height or one higher than a
	 * step stops the body, a low block over the whole cell is stepped onto, or solid ground holds them there or, through
	 * an open cell, one block lower. Nothing that hurts may be in the cell or under it, and in water the run floats on.
	 */
	private fun coastHolds(cells: WarpCells, request: HideonleafPlanRequest, x: Int, y: Int, z: Int): Boolean {
		val feet = cells.info(x, y, z)
		val head = cells.info(x, y + 1, z)
		val below = cells.info(x, y - 1, z)
		if (feet.name in HURTING || head.name in HURTING || below.name in HURTING) return false
		if (request.blocked.contains(BlockPos.asLong(x, y, z)) || request.blocked.contains(BlockPos.asLong(x, y + 1, z))) return true
		if (head.boxes.isNotEmpty() || collisionTop(feet) > STEP) return true
		if (spansCell(feet)) return true
		return restsAt(cells, x, y, z) || (feet.boxes.isEmpty() && below.boxes.isEmpty() && restsAt(cells, x, y - 1, z))
	}

	/** Feet at (x, y, z) stand out of water on solid ground that does not hurt. */
	private fun restsAt(cells: WarpCells, x: Int, y: Int, z: Int): Boolean {
		val ground = cells.info(x, y - 1, z)
		return ground.name !in HURTING && collisionTop(ground) >= 0.5 && spansCell(ground) &&
			cells.info(x, y, z).name != "water" && cells.info(x, y + 1, z).name != "water"
	}

	/** Highest collision box top of a fixture block (0 without collision). */
	private fun collisionTop(info: WarpBlockInfo): Double = info.boxes.toList().chunked(6).maxOfOrNull { it[4] } ?: 0.0

	/** One collision box of a fixture block covers its whole cell footprint. */
	private fun spansCell(info: WarpBlockInfo): Boolean =
		info.boxes.toList().chunked(6).any { it[0] <= 0.0 && it[2] <= 0.0 && it[3] >= 1.0 && it[5] >= 1.0 }

	/** The banned-edge keys ([HideonleafPathPlanner.edgeKey]) of the plan's teleports. */
	private fun edgeKeys(plan: HideonleafPlan): List<Long> {
		var from = START
		val keys = ArrayList<Long>()
		for (step in plan.steps) {
			when (step.kind) {
				HideonleafStepKind.ETHER -> keys += HideonleafPathPlanner.edgeKey(from, step.target)
				HideonleafStepKind.AOTV -> keys += HideonleafPathPlanner.edgeKey(from, step.to)
				HideonleafStepKind.WALK -> {}
			}
			from = step.to
		}
		return keys
	}

	private fun teleports(plan: HideonleafPlan) = plan.steps.count { it.kind != HideonleafStepKind.WALK }

	private fun distance(cell: Long, x: Int, z: Int): Double {
		val dx = (BlockPos.getX(cell) - x).toDouble()
		val dz = (BlockPos.getZ(cell) - z).toDouble()
		return sqrt(dx * dx + dz * dz)
	}

	private fun route(plan: HideonleafPlan): List<Long> = plan.steps.flatMap { listOf(it.kind.ordinal.toLong(), it.to, it.target) }

	@Test
	fun `a goal in view is one etherwarp, and the camera turn to it is priced`() {
		val goal = etherOnto(20, 0)
		val facing = HideonleafPathPlanner.plan(request(goal, cameraYaw = -90.0f, cameraPitch = 4.0f), flat)
		assertTrue(facing.complete)
		assertEquals(1, facing.steps.size)
		assertEquals(HideonleafStepKind.ETHER, facing.steps[0].kind)
		assertEquals(BlockPos.asLong(20, 100, 0), facing.steps[0].target)
		assertEquals("direct", facing.note)
		val away = HideonleafPathPlanner.plan(request(goal, cameraYaw = 90.0f, cameraPitch = 4.0f), flat)
		assertEquals(route(facing), route(away))
		// A half turn takes about 8.5 ticks longer than a glance, and twice as long at half the look speed.
		assertTrue(away.ticks > facing.ticks + 5.0, "facing ${facing.ticks}, away ${away.ticks}")
		val slow = HideonleafPathPlanner.plan(request(goal, cameraYaw = 90.0f, cameraPitch = 4.0f, lookSpeed = 0.5), flat)
		assertEquals(HideonleafTiming.turnTicks(180.0), slow.ticks - away.ticks, 0.5)
	}

	@Test
	fun `a few blocks are walked, not teleported`() {
		val plan = HideonleafPathPlanner.plan(request(near(5, 0)), flat)
		assertTrue(plan.complete, plan.note)
		assertTrue(plan.steps.isNotEmpty())
		assertTrue(plan.steps.all { it.kind == HideonleafStepKind.WALK }, "steps ${plan.steps.map { it.kind }}")
	}

	@Test
	fun `a walk never ends or turns where its run would coast over an edge`() {
		// The cell at the trench's rim is ten blocks away: a walk there would coast into the trench, so it is reached
		// with a teleport (the feet are at rest after one), or by walking along the rim, never by walking onto it.
		for (goal in listOf(near(10, 0, 0.5), etherOnto(10, 0))) {
			val request = request(goal, cameraYaw = -90.0f, cameraPitch = 0.0f)
			val plan = HideonleafPathPlanner.plan(request, trench)
			assertTrue(plan.complete, "$goal: ${plan.note}")
			assertSafe(plan, trench, request)
			assertEquals(BlockPos.asLong(10, 101, 0), plan.steps.last().to)
		}
		// Walking only, the rim is out of reach: the best the search finds stops short of it.
		val walking = request(near(10, 0, 0.5), allowEther = false, allowAotv = false)
		val plan = HideonleafPathPlanner.plan(walking, trench)
		assertFalse(plan.complete)
		assertSafe(plan, trench, walking)
		// On flat ground the same walk ends right on the cell.
		val flatPlan = HideonleafPathPlanner.plan(request(near(10, 0, 0.5), allowEther = false, allowAotv = false), flat)
		assertTrue(flatPlan.complete, flatPlan.note)
	}

	@Test
	fun `a deep drop with a walkable far rim loses to a wider way down`() {
		// At Tangleburg the route ran over the one-cell hole at [-605,128,21] instead of dropping
		// three blocks through it. Here the floor opens out to the south, so enter from there.
		val cells = WarpCells { x, y, z ->
			val lower = x == 1 && z == 0 || z > 0
			if (y <= (if (lower) 97 else 100)) stone else air
		}
		val goal = HideonleafGoal(HideonleafGoal.Kind.NEAR, 1, 98, 0, 0.1)
		val request = request(goal, allowEther = false, allowAotv = false)
		val plan = HideonleafPathPlanner.plan(request, cells)
		assertTrue(plan.complete, plan.note)
		assertSafe(plan, cells, request)
		assertEquals(BlockPos.asLong(0, 98, 1), plan.steps.first().to)
	}

	@Test
	fun `a lone drop stays available and a one-block step down costs the same with a rim`() {
		fun descent(depth: Int, narrow: Boolean): Double {
			val goal = HideonleafGoal(HideonleafGoal.Kind.NEAR, 1, 101 - depth, 0, 0.1)
			val request = request(goal, allowEther = false, allowAotv = false)
			val cells = WarpCells { x, y, _ ->
				val lower = x == 1 || x > 1 && !narrow
				if (y <= (if (lower) 100 - depth else 100)) stone else air
			}
			val plan = HideonleafPathPlanner.plan(request, cells)
			assertTrue(plan.complete, plan.note)
			assertSafe(plan, cells, request)
			assertEquals(1, plan.steps.size)
			return plan.ticks
		}
		assertTrue(descent(3, narrow = true) > descent(3, narrow = false))
		assertEquals(descent(1, narrow = true), descent(1, narrow = false))
	}

	@Test
	fun `a diagonal drop accounts for the rim beside its far corner`() {
		val goal = HideonleafGoal(HideonleafGoal.Kind.NEAR, 1, 98, 1, 0.1)
		val request = request(goal, allowEther = false, allowAotv = false)
		fun steps(rim: Boolean): Int {
			val cells = WarpCells { x, y, z ->
				val high = x <= 0 || z <= 0 || rim && x == 2 && z == 1
				if (y <= (if (high) 100 else 97)) stone else air
			}
			val plan = HideonleafPathPlanner.plan(request, cells)
			assertTrue(plan.complete, plan.note)
			assertSafe(plan, cells, request)
			return plan.steps.size
		}
		assertEquals(1, steps(rim = false))
		assertTrue(steps(rim = true) > 1)
	}

	@Test
	fun `a diagonal walk never cuts a corner over a drop`() {
		// On flat ground the walk to (3, 3) sets off along the diagonal; with a hole at (1, 0) that first step would cut
		// the hole's corner, and the run drifts into a corner it cuts, so the walk goes around it.
		val request = request(near(3, 3, 0.5), allowEther = false, allowAotv = false)
		val flatPlan = HideonleafPathPlanner.plan(request, flat)
		assertTrue(flatPlan.complete, flatPlan.note)
		assertEquals(BlockPos.asLong(1, 101, 1), flatPlan.steps.first().to)
		val plan = HideonleafPathPlanner.plan(request, hole)
		assertTrue(plan.complete, plan.note)
		assertSafe(plan, hole, request)
		assertTrue(plan.steps.first().to != BlockPos.asLong(1, 101, 1), "cut the hole's corner: ${plan.steps.map { BlockPos.of(it.to) }}")
	}

	@Test
	fun `walks go around shulkers`() {
		val blocked = LongOpenHashSet()
		for (z in -2..2) blocked.add(BlockPos.asLong(3, 101, z))
		val request = request(near(6, 0), allowEther = false, allowAotv = false, blocked = blocked)
		val plan = HideonleafPathPlanner.plan(request, flat)
		assertTrue(plan.complete, plan.note)
		assertSafe(plan, flat, request)
	}

	@Test
	fun `a long way is a few etherwarps ending on the goal, every landing safe`() {
		val request = request(etherOnto(150, 9))
		val plan = HideonleafPathPlanner.plan(request, pond)
		assertTrue(plan.complete, plan.note)
		assertSafe(plan, pond, request)
		val last = plan.steps.last()
		assertEquals(HideonleafStepKind.ETHER, last.kind)
		assertEquals(BlockPos.asLong(150, 100, 9), last.target)
		assertTrue(teleports(plan) in 3..5, "teleports ${teleports(plan)}")
		// The water band is flown over: nothing lands in it, not even a walk.
		assertTrue(plan.steps.none { BlockPos.getX(it.to) in 40..79 }, "steps ${plan.steps.map { BlockPos.getX(it.to) }}")
	}

	@Test
	fun `without etherwarp the way is made with transmissions`() {
		// At vanilla speed 40 blocks take about 140 ticks to walk, four transmissions about 55.
		val request = request(near(40, 0, 2.0), allowEther = false, movementSpeed = 0.1)
		val plan = HideonleafPathPlanner.plan(request, flat)
		assertTrue(plan.complete, plan.note)
		assertSafe(plan, flat, request)
		assertTrue(plan.steps.none { it.kind == HideonleafStepKind.ETHER })
		assertTrue(plan.steps.any { it.kind == HideonleafStepKind.AOTV })
		for (step in plan.steps.filter { it.kind == HideonleafStepKind.AOTV }) {
			val landing = step.landing!!
			assertEquals(3, landing.size)
		}
	}

	@Test
	fun `every planned etherwarp is the bot's own aim from where it stands`() {
		for (goal in listOf(etherOnto(150, 9), near(130, -20, 2.0))) {
			val request = request(goal)
			val plan = HideonleafPathPlanner.plan(request, pond)
			assertTrue(plan.complete, plan.note)
			var eyeX = request.startX
			var eyeY = request.startY + EtherwarpRays.SNEAK_EYE_HEIGHT
			var eyeZ = request.startZ
			val aim = FloatArray(2)
			val look = DoubleArray(3)
			for (step in plan.steps) {
				if (step.kind == HideonleafStepKind.ETHER) {
					assertTrue(EtherwarpRays.aimAtInto(pond, eyeX, eyeY, eyeZ, step.target, ETHER_RANGE, 0L, aim, look), "no aim for $goal")
					assertEquals(aim[0], step.yaw)
					assertEquals(aim[1], step.pitch)
				}
				eyeX = BlockPos.getX(step.to) + 0.5
				eyeY = TravelRays.feetY(pond, step.to) + EtherwarpRays.SNEAK_EYE_HEIGHT
				eyeZ = BlockPos.getZ(step.to) + 0.5
			}
		}
	}

	@Test
	fun `banned edges are never planned again`() {
		val first = HideonleafPathPlanner.plan(request(etherOnto(150, 9)), pond)
		val banned = LongOpenHashSet()
		banned.add(edgeKeys(first).first())
		val second = HideonleafPathPlanner.plan(request(etherOnto(150, 9), banned = banned), pond)
		assertTrue(second.complete, second.note)
		assertTrue(edgeKeys(second).none { banned.contains(it) })
		// Banning every edge of the route still leaves another one.
		val all = LongOpenHashSet(edgeKeys(first))
		val third = HideonleafPathPlanner.plan(request(etherOnto(150, 9), banned = all), pond)
		assertTrue(third.complete, third.note)
		assertTrue(edgeKeys(third).none { all.contains(it) })
	}

	@Test
	fun `out of mana, walking beats waiting for it`() {
		// 20 blocks: an etherwarp (about 15 ticks) beats the walk (about 22) with mana, but not after a 90-tick wait.
		val rich = HideonleafPathPlanner.plan(request(near(20, 0), mana = 1_000), flat)
		assertTrue(rich.complete, rich.note)
		assertTrue(teleports(rich) >= 1, "steps ${rich.steps.map { it.kind }}")
		val broke = HideonleafPathPlanner.plan(request(near(20, 0), mana = 0), flat)
		assertTrue(broke.complete, broke.note)
		assertEquals(0, teleports(broke), "steps ${broke.steps.map { it.kind }}")
		assertTrue(broke.ticks > rich.ticks)
	}

	@Test
	fun `an unreachable goal gives a partial plan that still gets closer`() {
		val request = request(etherOnto(150, 0))
		val plan = HideonleafPathPlanner.plan(request, islands)
		assertFalse(plan.complete)
		assertTrue(plan.steps.isNotEmpty(), plan.note)
		assertSafe(plan, islands, request)
		assertTrue(distance(plan.steps.last().to, 150, 0) < distance(START, 150, 0) - 10.0, "ends at ${BlockPos.getX(plan.steps.last().to)}")
	}

	/** The flat ground and a wall at x 60..61 from z -40 to 30, too high to etherwarp onto: the way leads around it. */
	private val barrier = WarpCells { x, y, z ->
		when {
			y in 90..100 -> stone
			x in 60..61 && z in -40..30 && y in 101..180 -> stone
			else -> air
		}
	}

	@Test
	fun `the variation's route noise does not make the search less greedy`() {
		assertEquals(1.0, HideonleafRouteSearch.noiseCompensation(0.0))
		assertTrue(HideonleafRouteSearch.noiseCompensation(1.0) > HideonleafRouteSearch.noiseCompensation(0.5))
		// Around the barrier the search expands thousands of nodes, as many as the heuristic's weight against the edge
		// costs lets it. At variation 1 the noise raises every hop by 12 % more on average than at 0: without the
		// compensation (emulated by lowering the weight by it) the search grows by about 8 % (2026-12-07); with it, it
		// stays at the size of variation 0.
		fun meanExpanded(variation: Double, weight: Double): Double = (1L..8L).sumOf { seed ->
			val goal = etherOnto(150 + (seed % 4).toInt() * 7, (seed % 5).toInt() * 6 - 12)
			val base = request(goal, seed = seed)
			val varied = HideonleafPlanRequest(
				base.id, base.start, base.startX, base.startY, base.startZ, base.goal, base.etherRange, base.aotvRange,
				allowEther = true, allowAotv = true, blocked = base.blocked, budgetMs = base.budgetMs, routeSeed = seed,
				routeVariation = variation, heuristicWeight = weight, movementSpeed = base.movementSpeed,
			)
			val plan = HideonleafPathPlanner.plan(varied, barrier)
			assertTrue(plan.complete, "seed $seed variation $variation weight $weight: ${plan.note}")
			plan.expanded.toDouble()
		} / 8.0
		val weight = HideonleafPlanRequest.DEFAULT_HEURISTIC_WEIGHT
		val unvaried = meanExpanded(0.0, weight)
		val compensated = meanExpanded(1.0, weight)
		val uncompensated = meanExpanded(1.0, weight / HideonleafRouteSearch.noiseCompensation(1.0))
		val sizes = "mean expansions at variation 0 / 1 / 1 uncompensated: $unvaried / $compensated / $uncompensated"
		assertTrue(uncompensated > unvaried * 1.04, "the field no longer shows the noise: $sizes")
		assertTrue(compensated < unvaried * 1.02, sizes)
	}

	@Test
	fun `a reused arena plans exactly like a fresh one`() {
		val long = request(etherOnto(150, 9), seed = 3L)
		val short = request(near(30, -12), seed = 4L)
		val fresh = HideonleafRouteSearch(long, pond, System.nanoTime(), HideonleafSearchArena()).run()
		val arena = HideonleafSearchArena()
		val other = HideonleafRouteSearch(short, pond, System.nanoTime(), arena).run()
		assertTrue(other.complete, other.note)
		val reused = HideonleafRouteSearch(long, pond, System.nanoTime(), arena).run()
		assertEquals(route(fresh), route(reused))
		assertEquals(fresh.ticks, reused.ticks)
		assertEquals(fresh.expanded, reused.expanded)
		assertEquals(fresh.note, reused.note)
	}

	@Test
	fun `an arena serves one search at a time`() {
		val arena = HideonleafSearchArena()
		arena.begin()
		assertFailsWith<IllegalStateException> { arena.begin() }
		arena.end()
		arena.begin()
		arena.end()
	}

	/** A 141×141 stone platform around the start with nothing around it. */
	private val platform = WarpCells { x, y, z -> if (y in 90..100 && x in -70..70 && z in -70..70) stone else air }

	@Test
	fun `an arena outlives a search that throws and one that outgrew what it keeps`() {
		val arena = HideonleafSearchArena()
		// A terrain read that fails mid-search hands the arena back all the same.
		var reads = 0
		val failing = WarpCells { x, y, z -> if (++reads > 2_000) throw IllegalStateException("terrain gone") else flat.info(x, y, z) }
		assertFailsWith<IllegalStateException> {
			HideonleafRouteSearch(request(near(40, 0), allowEther = false, allowAotv = false), failing, System.nanoTime(), arena).run()
		}
		// Walking only towards a goal off the platform, the search floods all of it: the node arrays grow past what the
		// arena keeps and are cut back to it.
		val flood = request(near(300, 0), allowEther = false, allowAotv = false)
		val flooded = HideonleafRouteSearch(flood, platform, System.nanoTime(), arena).run()
		assertFalse(flooded.complete)
		assertTrue(flooded.expanded > HideonleafSearchArena.RETAIN_NODES, "expanded ${flooded.expanded}")
		assertEquals(HideonleafSearchArena.RETAIN_NODES, arena.pos.size)
		// After both it plans like a fresh arena, the flood that grows it again included.
		for ((request, cells) in listOf(request(etherOnto(150, 9), seed = 3L) to pond, flood to platform)) {
			val fresh = HideonleafRouteSearch(request, cells, System.nanoTime(), HideonleafSearchArena()).run()
			val reused = HideonleafRouteSearch(request, cells, System.nanoTime(), arena).run()
			assertEquals(route(fresh), route(reused))
			assertEquals(fresh.ticks, reused.ticks)
			assertEquals(fresh.expanded, reused.expanded)
			assertEquals(fresh.note, reused.note)
		}
	}

	/** Flat ground with a strip of water at feet level across x 11..12. */
	private val wetStrip = WarpCells { x, y, _ ->
		when {
			y in 90..100 -> stone
			y == 101 && x in 11..12 -> water
			else -> air
		}
	}

	@Test
	fun `walks wade through water but never stop in it or coast into it`() {
		// Walking only, the way over the strip leads through it.
		val across = request(near(16, 0, 0.5), allowEther = false, allowAotv = false)
		val acrossPlan = HideonleafPathPlanner.plan(across, wetStrip)
		assertTrue(acrossPlan.complete, acrossPlan.note)
		assertSafe(acrossPlan, wetStrip, across)
		assertTrue(acrossPlan.steps.any { BlockPos.getX(it.to) in 11..12 }, "steps ${acrossPlan.steps.map { BlockPos.of(it.to) }}")
		// A walk never ends in the water: the feet would float on.
		val wet = request(near(11, 0, 0.5), allowEther = false, allowAotv = false)
		val wetPlan = HideonleafPathPlanner.plan(wet, wetStrip)
		assertFalse(wetPlan.complete, "ended in the water: ${wetPlan.steps.map { BlockPos.of(it.to) }}")
		assertSafe(wetPlan, wetStrip, wet)
		// Nor on the shore heading into it, where the run coasts on into the water: the shore cell is reached at rest.
		val shore = request(near(10, 0, 0.5), allowAotv = false, cameraYaw = -90.0f, cameraPitch = 0.0f)
		val shorePlan = HideonleafPathPlanner.plan(shore, wetStrip)
		assertTrue(shorePlan.complete, shorePlan.note)
		assertSafe(shorePlan, wetStrip, shore)
		val last = shorePlan.steps.last()
		val before = shorePlan.steps.getOrNull(shorePlan.steps.size - 2)?.to ?: START
		assertEquals(BlockPos.asLong(10, 101, 0), last.to)
		assertFalse(last.kind == HideonleafStepKind.WALK && BlockPos.getX(last.to) > BlockPos.getX(before), "walks on into the water from ${BlockPos.of(before)}")
	}

	private val lilyPad = WarpBlockInfo(
		WarpBlocks.PASSABLE or WarpBlocks.CLEARANCE_BLOCK or WarpBlocks.SWIM_LID, 0, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.09375, 1.0), "lily_pad",
	)

	/**
	 * The start floats in a one-cell pool (water at its feet, y 101) sunk into stone ground whose stands are at y 102,
	 * with a lily pad over it when [lid] (live 18:39 at -737,118,3).
	 */
	private fun pool(lid: Boolean) = WarpCells { x, y, z ->
		val pool = x == 0 && z == 0
		when {
			y in 90..100 -> stone
			y == 101 -> if (pool) water else stone
			y == 102 && pool && lid -> lilyPad
			else -> air
		}
	}

	private fun nearPoolBank() = HideonleafGoal(HideonleafGoal.Kind.NEAR, 5, 102, 0, 1.0)

	@Test
	fun `no walk climbs out of the water under a lily pad, a teleport gets out instead`() {
		// Without the lily pad the bank is one jump away.
		val open = HideonleafPathPlanner.plan(request(nearPoolBank(), allowEther = false, allowAotv = false), pool(lid = false))
		assertTrue(open.complete, open.note)
		assertEquals(HideonleafStepKind.WALK, open.steps.first().kind)
		// Under it no walk leads out of the pool.
		val capped = HideonleafPathPlanner.plan(request(nearPoolBank(), allowEther = false, allowAotv = false), pool(lid = true))
		assertFalse(capped.complete, "walked out under the lily pad: ${capped.steps.map { BlockPos.of(it.to) }}")
		assertTrue(capped.steps.none { it.kind == HideonleafStepKind.WALK })
		// With the teleports the way out starts with one: from the feet floating at 101.4 (live 118.4) a transmission
		// from the standing eye clears the lily pad (an etherwarp's sneaking eye is inside its cell, the ray stops on it).
		val out = HideonleafPathPlanner.plan(request(nearPoolBank(), startY = 101.4), pool(lid = true))
		assertTrue(out.complete, out.note)
		assertTrue(out.steps.first().kind != HideonleafStepKind.WALK, "steps ${out.steps.map { it.kind to BlockPos.of(it.to) }}")
		// No transmission lands beside the lily pad, where one a block off would drop back under it.
		for (step in out.steps.filter { it.kind == HideonleafStepKind.AOTV }) {
			assertFalse(TravelRays.besideSwimLid(pool(lid = true), BlockPos.getX(step.to), BlockPos.getY(step.to), BlockPos.getZ(step.to)))
		}
	}

	@Test
	fun `a walk edge banned after its walk stalled is not planned again`() {
		val goal = near(5, 0)
		val first = HideonleafPathPlanner.plan(request(goal, allowEther = false, allowAotv = false), flat)
		assertTrue(first.complete, first.note)
		val walked = first.steps.first()
		assertEquals(HideonleafStepKind.WALK, walked.kind)
		val banned = LongOpenHashSet()
		banned.add(HideonleafPathPlanner.edgeKey(START, walked.to))
		val second = HideonleafPathPlanner.plan(request(goal, allowEther = false, allowAotv = false, banned = banned), flat)
		assertTrue(second.complete, second.note)
		assertTrue(second.steps.first().to != walked.to, "walked into ${BlockPos.of(walked.to)} again")
	}

	private val vineCell = WarpBlockInfo(WarpBlocks.AIR or WarpBlocks.SNAG, TransmissionFlags.PASSABLE, DoubleArray(0), "vine")

	@Test
	fun `walks go around vines and sugar cane when a short detour exists`() {
		// A two-high band of vines across z 0 at x 3, with ground all around: straight on walks through it.
		val vines = WarpCells { x, y, z ->
			when {
				y in 90..100 -> stone
				y in 101..102 && x == 3 && z in -1..1 -> vineCell
				else -> air
			}
		}
		val walk = request(near(6, 0, 0.5), allowEther = false, allowAotv = false)
		val plan = HideonleafPathPlanner.plan(walk, vines)
		assertTrue(plan.complete, plan.note)
		assertTrue(
			plan.steps.none { TravelRays.isSnagged(vines, BlockPos.getX(it.to), BlockPos.getY(it.to), BlockPos.getZ(it.to)) },
			"walks through the vines: ${plan.steps.map { BlockPos.of(it.to) }}",
		)
	}

	private val fire = WarpBlockInfo(WarpBlocks.ETHER_PASS or WarpBlocks.HARMFUL, TransmissionFlags.PASSABLE, DoubleArray(0), "fire")
	private val flowerPot = WarpBlockInfo(
		WarpBlocks.ETHER_PASS or WarpBlocks.CLEARANCE_BLOCK, 0, doubleArrayOf(0.3125, 0.0, 0.3125, 0.6875, 0.375, 0.6875), "flower_pot",
	)
	private val bottomSlab = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, TransmissionFlags.BOTTOM_SLAB, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.5, 1.0), "stone_slab",
	)

	/** A stair rising to the east: a walk heading east meets its low half first. */
	private val stair = WarpBlockInfo(
		WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK, 0, doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.5, 1.0, 0.5, 0.5, 0.0, 1.0, 1.0, 1.0), "oak_stairs",
	)

	/** The flat ground with [block] at feet level at (11, 0), over a bottomless hole when [hole]. */
	private fun ahead(block: WarpBlockInfo, hole: Boolean = false) = WarpCells { x, y, z ->
		when {
			x == 11 && z == 0 && y == 101 -> block
			hole && x == 11 && z == 0 && y in 90..100 -> air
			y in 90..100 -> stone
			else -> air
		}
	}

	@Test
	fun `a walk never coasts into fire or past a small block over a drop, but onto a slab or a stair`() {
		for ((name, cells) in listOf("fire" to ahead(fire), "pot over a hole" to ahead(flowerPot, hole = true))) {
			// Walking only, the cell before it is out of reach: every walk there heads on into it.
			val walking = request(near(10, 0, 0.5), allowEther = false, allowAotv = false)
			val walked = HideonleafPathPlanner.plan(walking, cells)
			assertFalse(walked.complete, "$name: ${walked.steps.map { BlockPos.of(it.to) }}")
			assertSafe(walked, cells, walking)
			// With teleports it is reached at rest.
			val request = request(near(10, 0, 0.5), cameraYaw = -90.0f, cameraPitch = 0.0f)
			val plan = HideonleafPathPlanner.plan(request, cells)
			assertTrue(plan.complete, "$name: ${plan.note}")
			assertSafe(plan, cells, request)
			assertEquals(BlockPos.asLong(10, 101, 0), plan.steps.last().to)
		}
		// A slab, or a stair from its low side, is a floor the run steps onto: the walk ends right before it.
		for ((name, block) in listOf("slab" to bottomSlab, "stair" to stair)) {
			val request = request(near(10, 0, 0.5), allowEther = false, allowAotv = false)
			val plan = HideonleafPathPlanner.plan(request, ahead(block))
			assertTrue(plan.complete, "$name: ${plan.note}")
			assertSafe(plan, ahead(block), request)
		}
	}

	/**
	 * A goal on a pillar top at x [x] (top surface [top], rows [row] - 1 and [row]) whose etherwarp from the start the
	 * bot cannot aim: the start's fan ray [hidden] at pitch -41° hits the west face of the top block in [row] just under
	 * its top edge, while every face point the bot aims at hides behind an interactable block in front of it (nothing
	 * lands on that). The top block in [row] - 1 is in plain view of the fan ray [open]; a shulker north of the pillar
	 * top in [row] + 1 stops a run coasting there.
	 */
	private class Ledge(
		val cells: WarpCells, val x: Int, val top: Int, val row: Int, val hidden: TravelRays.FanRay, val open: TravelRays.FanRay,
	) {
		val hiddenTarget: Long = BlockPos.asLong(x, top - 1, row)
		val openTarget: Long = BlockPos.asLong(x, top - 1, row - 1)
		val blocked: LongOpenHashSet get() = LongOpenHashSet().apply { add(BlockPos.asLong(x, top, row + 1)) }

		fun goal(radius: Double) = HideonleafGoal(HideonleafGoal.Kind.NEAR, x, top, row, radius)
	}

	private fun ledge(): Ledge {
		val eyeY = 101.0 + EtherwarpRays.SNEAK_EYE_HEIGHT
		val pitched = TravelRays.FAN.filter { kotlin.math.abs(it.pitch + 41.0f) < 0.01f }
		val hidden = pitched.filter { it.dx > 0.0 && it.dz >= 0.0 }.minBy { it.dz }
		val open = pitched.filter { it.dx > 0.0 && it.dz < 0.0 }.maxBy { it.dz }
		val table = WarpBlockInfo(
			WarpBlocks.SUPPORT or WarpBlocks.CLEARANCE_BLOCK or WarpBlocks.NO_TARGET, TransmissionFlags.FULL_CUBE,
			doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), "crafting_table",
		)
		for (x in 5..16) {
			// Where the fan rays cross the pillar's west face.
			val height = eyeY + hidden.dy / hidden.dx * (x - 0.5)
			val top = kotlin.math.floor(height).toInt() + 1
			val row = kotlin.math.floor(0.5 + hidden.dz / hidden.dx * (x - 0.5)).toInt()
			val openRow = kotlin.math.floor(0.5 + open.dz / open.dx * (x - 0.5)).toInt()
			// The bot's aim points sit 0.2 to 0.8 up the face: their rays pass under the top of the block in front while
			// (top - 1 - eye) / (x - 1.5) is above 0.8, and the fan ray, higher up the face, passes over it.
			val threshold = (top - 1 - eyeY) / (x - 1.5)
			val fraction = height - (top - 1)
			if (threshold < 0.84 || fraction < threshold + 0.04 || fraction > 0.97 || openRow != row - 1) continue
			val cells = WarpCells { cx, cy, cz ->
				when {
					cx == x && cz in row - 1..row && cy in 101 until top -> stone
					cx == x - 1 && cz == row && cy == top - 2 -> table
					cy in 90..100 -> stone
					else -> air
				}
			}
			return Ledge(cells, x, top, row, hidden, open)
		}
		error("no ledge geometry for the fan rays at pitch -41")
	}

	/** The ledge's preconditions: the fan rays find both top blocks; the bot's aim finds only the open one. */
	private fun assertLedge(ledge: Ledge) {
		val eyeY = 101.0 + EtherwarpRays.SNEAK_EYE_HEIGHT
		val aim = FloatArray(2)
		val look = DoubleArray(3)
		for ((ray, target) in listOf(ledge.hidden to ledge.hiddenTarget, ledge.open to ledge.openTarget)) {
			assertEquals(target, EtherwarpRays.etherwarpTarget(ledge.cells, 0.5, eyeY, 0.5, ray.dx, ray.dy, ray.dz, ETHER_RANGE), "fan ray at yaw ${ray.yaw}")
		}
		assertFalse(EtherwarpRays.aimAtInto(ledge.cells, 0.5, eyeY, 0.5, ledge.hiddenTarget, ETHER_RANGE, 0L, aim, look), "hidden top block is aimable")
		assertTrue(EtherwarpRays.aimAtInto(ledge.cells, 0.5, eyeY, 0.5, ledge.openTarget, ETHER_RANGE, 0L, aim, look), "open top block is not aimable")
	}

	/** Failed etherwarp aim checks of the search, from its note ("aims=checks/fails"). */
	private fun aimFails(plan: HideonleafPlan): Int = Regex("aims=\\d+/(\\d+)").find(plan.note)?.groupValues?.get(1)?.toInt() ?: 0

	@Test
	fun `a goal node whose etherwarp fails its aim check does not hide the next one`() {
		// With the camera on the hidden fan ray the unaimable hop is the cheapest way into the goal area. Once its check
		// fails, the etherwarp onto the open top block (inside the goal radius too) is the plan, not a walk on from it.
		val ledge = ledge()
		assertLedge(ledge)
		val request = request(
			ledge.goal(1.5), allowAotv = false, blocked = ledge.blocked, cameraYaw = ledge.hidden.yaw, cameraPitch = ledge.hidden.pitch,
		)
		val plan = HideonleafPathPlanner.plan(request, ledge.cells)
		assertTrue(plan.complete, plan.note)
		assertTrue(plan.note.startsWith("goal "), plan.note)
		assertTrue(aimFails(plan) >= 1, "no failed aim check: ${plan.note}")
		assertEquals(listOf(HideonleafStepKind.ETHER to BlockPos.asLong(ledge.x, ledge.top, ledge.row - 1)), plan.steps.map { it.kind to it.to })
	}

	@Test
	fun `a walk into a cell is kept while that cell's cheaper landing still waits for its aim check`() {
		// With the camera on the open fan ray that etherwarp comes first, and one step from there walks onto the goal.
		// The unaimable etherwarp straight onto the goal is cheaper than that walk until its check fails.
		val ledge = ledge()
		assertLedge(ledge)
		val request = request(
			ledge.goal(0.5), allowAotv = false, blocked = ledge.blocked, cameraYaw = ledge.open.yaw, cameraPitch = ledge.open.pitch,
		)
		val plan = HideonleafPathPlanner.plan(request, ledge.cells)
		assertTrue(plan.complete, plan.note)
		assertTrue(aimFails(plan) >= 1, "no failed aim check: ${plan.note}")
		assertEquals(
			listOf(
				HideonleafStepKind.ETHER to BlockPos.asLong(ledge.x, ledge.top, ledge.row - 1),
				HideonleafStepKind.WALK to BlockPos.asLong(ledge.x, ledge.top, ledge.row),
			),
			plan.steps.map { it.kind to it.to },
		)
	}

	private companion object {
		val START: Long = BlockPos.asLong(0, 101, 0)

		/** Fixture blocks that hurt or trap a body in or on them. */
		val HURTING = setOf("fire", "lava", "magma_block", "campfire", "cactus", "sweet_berry_bush", "cobweb", "powder_snow")

		/** A player steps onto collision up to this high without jumping. */
		const val STEP = 0.6
		const val ETHER_RANGE = 57.0
		const val AOTV_RANGE = 12.0
	}
}
