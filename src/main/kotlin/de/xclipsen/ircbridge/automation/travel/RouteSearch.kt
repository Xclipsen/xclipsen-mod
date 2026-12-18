package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks.CLEARANCE_BLOCK
import de.xclipsen.ircbridge.automation.WarpBlocks.ETHER_PASS
import de.xclipsen.ircbridge.automation.WarpBlocks.HARMFUL
import de.xclipsen.ircbridge.automation.WarpBlocks.NO_TARGET
import de.xclipsen.ircbridge.automation.WarpBlocks.PASSABLE
import de.xclipsen.ircbridge.automation.WarpBlocks.SUPPORT
import de.xclipsen.ircbridge.automation.WarpBlocks.UNKNOWN
import de.xclipsen.ircbridge.automation.WarpBlocks.WATER
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.TravelTiming.AOTV_CLICK
import de.xclipsen.ircbridge.automation.travel.TravelTiming.CORRECTION
import de.xclipsen.ircbridge.automation.travel.TravelTiming.DROP_PER_BLOCK
import de.xclipsen.ircbridge.automation.travel.TravelTiming.ETHER_CLICK
import de.xclipsen.ircbridge.automation.travel.TravelTiming.GROUND
import de.xclipsen.ircbridge.automation.travel.TravelTiming.JUMP
import de.xclipsen.ircbridge.automation.travel.TravelTiming.PRETURN_OVERLAP
import de.xclipsen.ircbridge.automation.travel.TravelTiming.SNEAK
import de.xclipsen.ircbridge.automation.travel.TravelTiming.TELEPORT_LATENCY
import de.xclipsen.ircbridge.automation.travel.TravelTiming.WALK_REST
import de.xclipsen.ircbridge.automation.travel.TravelTiming.WALK_START
import de.xclipsen.ircbridge.automation.travel.TravelTiming.WALK_TURN_LIMIT
import de.xclipsen.ircbridge.automation.travel.TravelTiming.WALK_TURN_SHARE
import de.xclipsen.ircbridge.automation.travel.TravelTiming.SNAG_WALK
import de.xclipsen.ircbridge.automation.travel.TravelTiming.WATER_FACTOR
import it.unimi.dsi.fastutil.ints.IntArrays
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One planner search (see [TravelPlanner]; docs/travel-planner.md). A* over standing cells in two modes:
 * at rest (the start, teleport landings) and moving (reached by walking, the feet still coasting). Edges are walks,
 * etherwarps and instant transmissions, priced in ticks by [TravelTiming] the way the bot executes them: a hop's
 * aim waits for the camera turn from the rotation the node was reached with (pre-turned during the previous teleport,
 * or the walk direction), a walk run pays its start-up and its coast to rest, a transmission its fall.
 *
 * Nodes are expanded in stages, the cheap and promising edges first, and re-queued with a higher key for the next:
 *  0. walks, the goal shot, rays at the goal's vantage cells and along the goal direction;
 *  1. the etherwarp fan (the fine fan at the start);
 *  2. the instant-transmission fan (its predictor is the most expensive edge).
 * Most searches end before the later stages of most nodes ever run. Etherwarp edges are verified with the bot's own aim
 * ([EtherwarpRays.aimAt]) when their node is expanded, so a planned route never needs an aim the bot cannot find.
 *
 * Single-threaded; all state lives in primitive arrays and fastutil maps, so the hot loops do not allocate.
 */
internal class RouteSearch(
	private val request: TravelPlanRequest,
	private val cells: WarpCells,
	private val startedAt: Long,
	/** Reused storage; [run] takes it over for the search (one search at a time per arena). */
	private val arena: SearchArena = SearchArena(),
) {
	private val goal = request.goal
	private val blocked = request.blocked

	/** Collision a coasting body steps onto without a jump: a full block with the Autostep Talisman. */
	private val stepHeight = if (request.autostep) Autostep.AUTOSTEP_HEIGHT else STEP_HEIGHT
	private val banned = request.bannedEdges
	private val etherOnto = goal.kind == TravelGoal.Kind.ETHER_ONTO
	private val goalTarget = if (etherOnto) BlockPos.asLong(goal.x, goal.y, goal.z) else EtherwarpRays.NONE
	private val goalCell = if (etherOnto) EtherwarpRays.etherwarpLanding(cells, goalTarget) else EtherwarpRays.NONE
	private val goalCenterX = goal.x + 0.5
	private val goalCenterZ = goal.z + 0.5
	private val allowEther = request.allowEther
	private val allowAotv = request.allowAotv
	private val weight = request.heuristicWeight

	/** Route noise share of this search ([routeNoise]) and the part of it the host's variation adds. */
	private val noiseShare = RouteNoise.routeNoiseShare(request.routeVariation)
	private val variationNoiseShare = RouteNoise.variationNoiseShare(request.routeVariation)
	private val noGo = request.noGo

	/** [WalkProfile.FOLLOW]: turn cost for moving runs, diagonal step-ups, string-pulled legs in the plan. */
	private val follow = request.walkProfile == WalkProfile.FOLLOW

	private val walkPerBlock = request.walkTicksPerBlock
	private val etherMana = request.etherwarpManaCost * TravelPlanRequest.MANA_TICKS
	private val manaAware = request.manaAware
	private val manaCap = if (request.maxMana > 0) request.maxMana.toDouble() else Double.MAX_VALUE
	private val aotvMana = request.transmissionManaCost * TravelPlanRequest.MANA_TICKS
	/** The host's extra ticks per teleport ([TravelPlanRequest.teleportSurchargeTicks]; 0 for the Hideonleaf bot). */
	private val teleportSurcharge = request.teleportSurchargeTicks

	/** The final etherwarp onto the goal at its cheapest: click, teleport, flat mana price (the pre-turn hides the aim). */
	private val finalShot = ETHER_CLICK + TELEPORT_LATENCY + GROUND + etherMana + teleportSurcharge

	private val cameraKnown = !request.cameraYaw.isNaN() && !request.cameraPitch.isNaN()
	/** Camera turns take 1 / look speed as long ([TravelPlanRequest.lookSpeed] time-scales the whole turn). */
	private val turnScale = 1.0 / request.lookSpeed
	private val correction = CORRECTION * turnScale
	private val unknownTurn = turn(TravelTiming.UNKNOWN_TURN_DEGREES)

	/**
	 * Heuristic ticks per block of remaining distance ([hopBound]): the cheapest hop over its farthest feet-to-feet
	 * reach (etherwarp when allowed, else transmission; a walk-only search walks every block), times the heuristic
	 * weight. The variation's route noise raises every hop by half its share on average; the rate rises with it, so the
	 * search is as greedy at every variation as at 0 (otherwise the noise would lower the effective weight and the
	 * search would expand more).
	 */
	private val hopRate = weight * noiseCompensation(request.routeVariation) * when {
		allowEther -> (request.etherwarpCost + teleportSurcharge) / (request.etherRange + ETHER_REACH_SLACK)
		allowAotv -> (request.transmissionCost + teleportSurcharge) / (request.aotvRange + AOTV_REACH_SLACK)
		else -> walkPerBlock
	}

	/** Verified vantage cells (packed) and their feet positions; see [findVantages]. */
	private var vantageCells = LongArray(0)
	private var vantageX = DoubleArray(0)
	private var vantageY = DoubleArray(0)
	private var vantageZ = DoubleArray(0)
	private var vantageMs = 0L

	// ── Nodes: parallel primitive arrays indexed by node id, owned by the arena (bound in [run]) ──

	private val restIndex = arena.restIndex
	private val movingIndex = arena.movingIndex
	private var count = 0
	private var pos = arena.pos
	private var moving = arena.moving
	private var g = arena.g
	private var h = arena.h
	private var parent = arena.parent
	private var kind = arena.kind
	private var target = arena.target

	/** Teleport-reached: the click rotation (where the camera is on landing). Walk-reached: the walk yaw, pitch NaN. */
	private var yaw = arena.yaw
	private var pitch = arena.pitch

	/** Instant transmission: the predicted feet position right after the teleport, before falling. */
	private var landX = arena.landX
	private var landY = arena.landY
	private var landZ = arena.landZ

	/** Next expansion stage; a node is closed (its g and parent final) once stage 0 ran. */
	private var stage = arena.stage
	private var closed = arena.closed

	/** Whether the incoming etherwarp edge was confirmed with the bot's aim (walks and transmissions need none). */
	private var verified = arena.verified

	/** Etherwarp landings the node's own rays offered: where there are many, its transmission fan is not cast. */
	private var etherOffers = arena.etherOffers

	/** Mana spent on the way to the node and the mana surcharge ticks included in its g. */
	private var spent = arena.spent
	private var surcharge = arena.surcharge

	/** Mana on arrival at the node (known mana only): regenerated along the way, capped at the maximum, minus spends. */
	private var balance = arena.balance

	// ── Open list: binary heap of (key, node, g at push, stage at push) with lazy deletion ──

	private var heapSize = 0
	private var heapNode = arena.heapNode
	private var heapF = arena.heapF
	private var heapG = arena.heapG
	private var heapStage = arena.heapStage

	/** Per stage expansion: landing cells already offered, so a node gets one edge per landing. */
	private val landings = arena.landings

	/** Etherwarp target block -> safe landing cell or [EtherwarpRays.NONE]; many rays from many nodes share targets. */
	private val landingCache = arena.landingCache

	/** Cells whose etherwarp or transmission fan ran -> the fan's start cost (see [covered]). */
	private val etherFanned = arena.etherFanned
	private val aotvFanned = arena.aotvFanned
	private var skippedFans = 0

	/** Teleport edges that failed verification in this search (see [TravelPlanner.edgeKey]). */
	private val failedEdges = arena.failedEdges

	/** This search's instant-transmission fan (yaw phase and pitch nudge from the route seed); filled in [run]. */
	private val aotvFanYaw = arena.aotvFanYaw
	private val aotvFanPitch = arena.aotvFanPitch
	private val aotvFanDir = arena.aotvFanDir

	// Scratch, so the hot loops allocate nothing.
	private val aim = FloatArray(2)
	private val look = DoubleArray(3)
	private val predicted = DoubleArray(3)

	private var best = 0
	private var closest = 0

	/** Like [best] and [closest] among expanded nodes, whose paths are all verified: the fallback partial plans. */
	private var bestClosed = 0
	private var closestClosed = 0
	private var goalNode = -1
	private var expanded = 0
	private var stageExpansions = 0
	private val stageCounts = IntArray(STAGE_COUNT)
	private var movingExpansions = 0
	private var verifyChecks = 0
	private var verifyFails = 0
	private var note = ""

	/** Runs the search once; the arena is this search's until it returns. */
	fun run(): TravelPlan {
		arena.begin()
		try {
			bindNodes()
			bindHeap()
			restIndex.defaultReturnValue(-1)
			movingIndex.defaultReturnValue(-1)
			landingCache.defaultReturnValue(UNCHECKED)
			etherFanned.defaultReturnValue(Double.MAX_VALUE)
			aotvFanned.defaultReturnValue(Double.MAX_VALUE)
			fillAotvFan()
			return search()
		} finally {
			arena.end()
		}
	}

	/** Lays out this search's transmission fan: the route seed turns its yaw phase and nudges its pitches. */
	private fun fillAotvFan() {
		val random = java.util.Random(request.routeSeed)
		val yawPhase = random.nextFloat() * AOTV_FAN_YAW_STEP
		val pitchOffset = (random.nextFloat() - 0.5f) * 2.0f * AOTV_FAN_PITCH_JITTER
		// Never exactly straight up: a hand does not stop on -90.0.
		aotvFanYaw[0] = random.nextFloat() * 360.0f - 180.0f
		aotvFanPitch[0] = AOTV_UP_PITCH_MIN + random.nextFloat() * (AOTV_UP_PITCH_MAX - AOTV_UP_PITCH_MIN)
		var index = 1
		for (basePitch in AOTV_FAN_PITCHES) {
			for (column in 0 until AOTV_FAN_COLUMNS) {
				aotvFanYaw[index] = -180.0f + yawPhase + column * AOTV_FAN_YAW_STEP
				aotvFanPitch[index] = basePitch + pitchOffset
				index++
			}
		}
		for (i in 0 until AOTV_FAN_RAYS) {
			EtherwarpRays.lookInto(aotvFanYaw[i], aotvFanPitch[i], look)
			aotvFanDir[i * 3] = look[0]
			aotvFanDir[i * 3 + 1] = look[1]
			aotvFanDir[i * 3 + 2] = look[2]
		}
	}

	private fun search(): TravelPlan {
		// A direct shot from the exact start eye needs no search at all.
		if (etherOnto && allowEther && !isBanned(request.start, goalTarget) &&
			EtherwarpRays.aimAtInto(
				cells, request.startX, request.startY + EtherwarpRays.SNEAK_EYE_HEIGHT, request.startZ, goalTarget, request.etherRange, 0L, aim, look,
			)
		) {
			note = "direct"
			val ticks = startAimDelay(aim[0], aim[1], ether = true) + finalShot
			return finish(
				listOf(TravelStep(TravelStepKind.ETHER, goalCell, goalTarget, aim[0], aim[1])), true, request.etherwarpManaCost, 0.0, ticks,
			)
		}
		if (etherOnto && allowEther) findVantages()

		val deadline = startedAt + request.budgetMs * 1_000_000L
		val start = addNode(request.start, false)
		g[start] = 0.0
		parent[start] = -1
		verified[start] = true
		balance[start] = if (request.maxMana > 0) min(request.mana, request.maxMana).toDouble() else request.mana.toDouble()
		push(start, h[start], 0.0, 0)
		if (isGoalCell(request.start)) goalNode = start
		var reached = -1
		while (heapSize > 0) {
			if (System.nanoTime() > deadline || request.cancelled.get()) break
			if (stageExpansions >= request.maxExpansions || count >= MAX_NODES) break
			val node = pop()
			if (node < 0) continue
			val current = stage[node].toInt()
			// The incoming etherwarp is confirmed with the bot's aim before the node is expanded or ends the search.
			if (current == 0 && !verify(node)) continue
			// A walked cell the run would coast off is only walked through: no teleport from it, no plan ending there.
			val rests = comesToRest(node)
			// A goal node's heuristic is 0, so the first one popped where the feet rest is the cheapest: not only the
			// one [goalNode] tracks, which may since have failed its check.
			if (current == 0 && rests && isGoalCell(pos[node])) {
				reached = node
				break
			}
			if (current == 0) {
				closed[node] = true
				expanded++
				if (rests) {
					if (h[node] < h[bestClosed] || (h[node] == h[bestClosed] && g[node] < g[bestClosed])) bestClosed = node
					if (goalDistance(pos[node]) < goalDistance(pos[closestClosed])) closestClosed = node
				}
			}
			stageExpansions++
			stageCounts[current]++
			if (moving[node] && current == 0) movingExpansions++
			expandStage(node, current, rests)
			val next = if (rests) nextStage(current) else -1
			if (next >= 0) {
				stage[node] = next.toByte()
				push(node, g[node] + h[node] + (if (node == 0) START_STAGE_DELAY[next] else STAGE_DELAY[next]), g[node], next)
			}
		}

		// A generated goal is a valid (if not proven best) complete path; otherwise use the best progress, and when
		// even that is the start, the node nearest the goal: a partial plan must always move somewhere useful. Generated
		// nodes may hold an etherwarp the aim check rejects, or have been reached since by a walk that cannot stop there;
		// expanded ones never change, so they are the fallback.
		val end = when {
			reached >= 0 -> reached.also { note = "goal" }
			goalNode >= 0 && verifyPath(goalNode) -> goalNode.also { note = "goal(unproven)" }
			best != 0 && comesToRest(best) && verifyPath(best) -> best.also { note = "best-h" }
			bestClosed != 0 -> bestClosed.also { note = "best-h" }
			closest != 0 && gains(closest) && comesToRest(closest) && verifyPath(closest) -> closest.also { note = "nearest" }
			closestClosed != 0 && gains(closestClosed) -> closestClosed.also { note = "nearest" }
			else -> 0.also { note = "none" }
		}
		val steps = reconstruct(end)
		return finish(steps, end == reached || end == goalNode, spent[end], surcharge[end].toDouble(), g[end] - variationNoise(steps))
	}

	/** Whether a partial plan to [node] gets at least [MIN_PARTIAL_GAIN] blocks closer to the goal. */
	private fun gains(node: Int): Boolean = goalDistance(pos[node]) < goalDistance(pos[0]) - MIN_PARTIAL_GAIN

	private fun finish(steps: List<TravelStep>, complete: Boolean, manaSpent: Int, manaSurcharge: Double, ticks: Double): TravelPlan {
		val followWalks = if (follow && steps.any { it.kind == TravelStepKind.WALK }) {
			FollowWalks.build(followTerrain, steps, request.start, request.startX, request.startZ, FollowWalks.coastReach(request.walkSpeed))
		} else {
			emptyList()
		}
		return TravelPlan(
			request.id, steps, complete, expanded, (System.nanoTime() - startedAt) / 1_000_000L, vantageCells.size, vantageMs,
			if (note == "direct" || note == "none") note else
				"$note stages=${stageCounts.joinToString("/")} moving=$movingExpansions skipped=$skippedFans nodes=$count " +
					"aims=$verifyChecks/$verifyFails",
			manaSpent, manaSurcharge, ticks, followWalks,
		)
	}

	/** The search's own cell rules for the follow walks' corridors and coasts ([FollowWalks]). */
	internal val followTerrain: FollowTerrain = object : FollowTerrain {
		override fun standable(x: Int, y: Int, z: Int): Boolean = this@RouteSearch.standable(x, y, z)

		override fun dry(x: Int, y: Int, z: Int): Boolean = this@RouteSearch.dry(x, y, z)

		override fun coastHolds(x: Int, y: Int, z: Int): Boolean = this@RouteSearch.coastHolds(x, y, z)

		override fun flags(x: Int, y: Int, z: Int): Int = cells.flags(x, y, z)
	}

	/** The stage after [current] that this search runs, or -1. */
	private fun nextStage(current: Int): Int {
		var next = current + 1
		while (next < STAGE_COUNT) {
			if (next == STAGE_ETHER_FAN && allowEther) return next
			if (next == STAGE_AOTV_FAN && allowAotv) return next
			next++
		}
		return -1
	}

	/** Runs stage [current] of [node]; teleports start only from a node the feet [rests] on ([comesToRest]). */
	private fun expandStage(node: Int, current: Int, rests: Boolean) {
		val cell = pos[node]
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		val isStart = node == 0
		val originX = if (isStart) request.startX else x + 0.5
		val originY = if (isStart) request.startY else TravelRays.feetY(cells, x, y, z)
		val originZ = if (isStart) request.startZ else z + 0.5
		landings.clear()
		when (current) {
			STAGE_NEAR -> {
				expandWalk(node, x, y, z, originX, originZ)
				// The goal check runs on every node: one block can decide whether the goal block is visible.
				if (etherOnto && allowEther && !isStart && rests) tryGoalShot(node, originX, originY, originZ)
				// Aimed rays from where the feet rest; a walked cell casts them with its fan, if it ever gets that far.
				if (allowEther && !moving[node]) expandEtherAimed(node, originX, originY, originZ)
			}
			STAGE_ETHER_FAN -> {
				if (moving[node]) expandEtherAimed(node, originX, originY, originZ)
				if (isStart || !covered(etherFanned, node, x, y, z)) {
					markFanned(etherFanned, node, cell)
					expandEtherFan(node, originX, originY, originZ, if (isStart) TravelRays.FAN else TravelRays.COARSE_FAN)
				} else {
					skippedFans++
				}
			}
			STAGE_AOTV_FAN -> if (isStart || (etherOffers[node] < AOTV_MAX_ETHER_OFFERS || manaShort(node)) && !covered(aotvFanned, node, x, y, z)) {
				markFanned(aotvFanned, node, cell)
				expandAotv(node, originX, originY, originZ)
			} else {
				skippedFans++
			}
		}
	}

	// ── Costs ──────────────────────────────────────────────────────────────

	/**
	 * Ticks from reaching [node] until the camera rests on the aim ([aimYaw], [aimPitch]) of the next teleport and its
	 * click can come: from the start a full turn from the camera; after a teleport the part of the turn the pre-turn
	 * did not hide, but at least one precise re-settle ([CORRECTION]) unless the hop is a [final] shot whose aim the
	 * pre-turn already went to; after a walk the coast to rest, the camera turning meanwhile. An etherwarp that does
	 * not follow another one also waits for the sneak.
	 */
	private fun aimDelay(node: Int, aimYaw: Float, aimPitch: Float, ether: Boolean, final: Boolean): Double {
		val delay = when {
			node == 0 -> return startAimDelay(aimYaw, aimPitch, ether)
			moving[node] -> max(WALK_REST, turn(TravelTiming.yawAngle(yaw[node], aimYaw)))
			else -> {
				val left = turn(TravelTiming.angle(yaw[node], pitch[node], aimYaw, aimPitch)) - PRETURN_OVERLAP
				if (final) max(0.0, left) else max(correction, left)
			}
		}
		return if (ether && kind[node] != ETHER_KIND) max(delay, SNEAK) else delay
	}

	/** Ticks until a precise camera turn of [degrees] has settled at this search's look speed. */
	private fun turn(degrees: Double): Double = TravelTiming.turnTicks(degrees) * turnScale

	private fun startAimDelay(aimYaw: Float, aimPitch: Float, ether: Boolean): Double {
		val turn = if (cameraKnown) {
			turn(TravelTiming.angle(request.cameraYaw, request.cameraPitch, aimYaw, aimPitch))
		} else {
			unknownTurn
		}
		return if (ether) max(turn, SNEAK) else turn
	}

	/**
	 * Extra ticks for spending [manaCost] after [node] on top of the flat price already in the edge cost: the real wait
	 * when the path has not got that much mana by then (the start's mana plus the regeneration during the path's ticks,
	 * minus what it spent), and every point it takes out of the reserve kept for the escape priced like waiting for it
	 * ([TravelPlanRequest.manaReserve]). Above the reserve mana is only the flat price: between fights the bot
	 * regenerates more than it spends, so a route that keeps mana it would not have waited for is not faster.
	 */
	private fun manaSurcharge(node: Int, manaCost: Int): Double {
		if (!request.manaAware) return 0.0
		val regen = request.manaRegenPerTick
		val available = balance[node]
		val after = available - manaCost
		val wait = if (after < 0.0) -after / regen else 0.0
		val reserve = request.manaReserve.toDouble()
		val dip = min(available, reserve) - max(after, 0.0)
		return wait + if (dip > 0.0) dip / regen else 0.0
	}

	/** Whether mana at [node] would not cover two more etherwarps above the reserve: transmissions may save the wait. */
	private fun manaShort(node: Int): Boolean {
		if (!request.manaAware) return false
		return balance[node] < request.manaReserve + 2.0 * request.etherwarpManaCost
	}

	/**
	 * Small positive per-landing noise on teleport costs: near-equal routes alternate between searches, more so with
	 * the host's variation ([RouteNoise.routeNoise], deterministic per search seed and landing cell).
	 */
	private fun routeNoise(cell: Long, base: Double): Double = RouteNoise.routeNoise(cell, request.routeSeed, base, noiseShare)

	/** Ticks the variation's share of [routeNoise] added along [steps]: no travel time, so the plan's cost leaves it out. */
	private fun variationNoise(steps: List<TravelStep>): Double {
		if (variationNoiseShare == 0.0) return 0.0
		var total = 0.0
		for (step in steps) {
			// Every transmission and every etherwarp except the goal shot carries the noise of its landing cell.
			val base = when {
				step.kind == TravelStepKind.AOTV -> request.transmissionCost
				step.kind == TravelStepKind.ETHER && step.target != goalTarget -> request.etherwarpCost
				else -> continue
			}
			total += RouteNoise.routeNoise(step.to, request.routeSeed, base, variationNoiseShare)
		}
		return total
	}

	private fun isBanned(from: Long, to: Long): Boolean {
		if (banned.isEmpty() && failedEdges.isEmpty()) return false
		val key = TravelPlanner.edgeKey(from, to)
		return banned.contains(key) || failedEdges.contains(key)
	}

	// ── Vantages ─────────────────────────────────────────────────────────

	/**
	 * Collects up to [MAX_VANTAGES] cells from which an etherwarp onto the goal block is verified with the bot's own
	 * aim: rays are marched backwards from the goal's top face through ray-passable cells; every standable cell whose
	 * sneaking eye sits on such a ray is a candidate, nearest to the start first, verified with [EtherwarpRays.aimAt].
	 */
	private fun findVantages() {
		val began = System.nanoTime()
		val goalInfo = cells.info(goal.x, goal.y, goal.z)
		val originX = goalCenterX
		val originY = goal.y + (if (goalInfo.top > 0.0) min(goalInfo.top, 1.0) else 1.0) + 1.0E-3
		val originZ = goalCenterZ
		val maxLength = request.etherRange - 1.0
		val seen = arena.vantageSeen
		val candidates = arena.vantageCandidates
		val candidateFeet = arena.vantageFeet
		for (ray in VANTAGE_RAYS) {
			var lastX = Int.MIN_VALUE
			var lastY = Int.MIN_VALUE
			var lastZ = Int.MIN_VALUE
			var t = VANTAGE_MIN_DISTANCE
			while (t <= maxLength) {
				val px = originX + ray[0] * t
				val py = originY + ray[1] * t
				val pz = originZ + ray[2] * t
				t += VANTAGE_STEP
				val bx = floor(px).toInt()
				val by = floor(py).toInt()
				val bz = floor(pz).toInt()
				if (bx == lastX && by == lastY && bz == lastZ) continue
				lastX = bx
				lastY = by
				lastZ = bz
				val flags = cells.flags(bx, by, bz)
				if (flags and UNKNOWN != 0 || flags and ETHER_PASS == 0) break
				// The sneaking eye sits 0.77–1.47 above the feet cell's floor (slab to carpet): two feet cells qualify.
				for (feetCellY in floor(py - 1.47).toInt()..floor(py - 0.77).toInt()) {
					val cell = BlockPos.asLong(bx, feetCellY, bz)
					if (!seen.add(cell) || cell == goalCell || !standable(bx, feetCellY, bz) || !dry(bx, feetCellY, bz)) continue
					if (isBanned(cell, goalTarget)) continue
					candidates.add(cell)
					candidateFeet.put(cell, TravelRays.feetY(cells, bx, feetCellY, bz))
				}
			}
			if (candidates.size >= MAX_VANTAGE_CANDIDATES) break
		}
		// Nearest to the start first.
		val size = candidates.size
		arena.ensureVantageCapacity(size)
		val distances = arena.vantageDistance
		val indices = arena.vantageOrder
		for (i in 0 until size) {
			distances[i] = distance(candidates.getLong(i), request.start)
			indices[i] = i
		}
		IntArrays.quickSort(indices, 0, size) { a, b -> distances[a].compareTo(distances[b]) }
		val accepted = arena.vantageAccepted
		var checks = 0
		for (k in 0 until size) {
			if (accepted.size >= MAX_VANTAGES || checks >= MAX_VANTAGE_CHECKS) break
			checks++
			val cell = candidates.getLong(indices[k])
			val eyeY = candidateFeet.get(cell) + EtherwarpRays.SNEAK_EYE_HEIGHT
			if (EtherwarpRays.aimAtInto(cells, BlockPos.getX(cell) + 0.5, eyeY, BlockPos.getZ(cell) + 0.5, goalTarget, request.etherRange, 0L, aim, look)) {
				accepted.add(cell)
			}
		}
		vantageCells = accepted.toLongArray()
		vantageX = DoubleArray(vantageCells.size) { BlockPos.getX(vantageCells[it]) + 0.5 }
		vantageY = DoubleArray(vantageCells.size) { candidateFeet.get(vantageCells[it]) }
		vantageZ = DoubleArray(vantageCells.size) { BlockPos.getZ(vantageCells[it]) + 0.5 }
		vantageMs = (System.nanoTime() - began) / 1_000_000L
	}

	// ── Verification and reconstruction ────────────────────────────────────

	/**
	 * Confirms [node]'s incoming etherwarp with the bot's aim from its parent (the ray found the target, but the bot
	 * aims at face points): keeps the aim's rotation, or forgets the node's path and bans the edge for this search.
	 */
	private fun verify(node: Int): Boolean {
		if (verified[node]) return true
		verifyChecks++
		val from = parent[node]
		val fromCell = pos[from]
		val eyeX: Double
		val eyeY: Double
		val eyeZ: Double
		if (from == 0) {
			eyeX = request.startX
			eyeY = request.startY + EtherwarpRays.SNEAK_EYE_HEIGHT
			eyeZ = request.startZ
		} else {
			eyeX = BlockPos.getX(fromCell) + 0.5
			eyeY = TravelRays.feetY(cells, fromCell) + EtherwarpRays.SNEAK_EYE_HEIGHT
			eyeZ = BlockPos.getZ(fromCell) + 0.5
		}
		if (EtherwarpRays.aimAtInto(cells, eyeX, eyeY, eyeZ, target[node], request.etherRange, 0L, aim, look)) {
			verified[node] = true
			yaw[node] = aim[0]
			pitch[node] = aim[1]
			return true
		}
		verifyFails++
		failedEdges.add(TravelPlanner.edgeKey(fromCell, target[node]))
		g[node] = Double.MAX_VALUE
		parent[node] = -1
		if (best == node) best = 0
		if (closest == node) closest = 0
		if (goalNode == node) goalNode = -1
		return false
	}

	/** Verifies every unverified etherwarp on the path to [end] (a node the search did not expand). */
	private fun verifyPath(end: Int): Boolean {
		var cursor = end
		var guard = 0
		while (cursor > 0 && guard++ < count) {
			if (parent[cursor] < 0 || !verify(cursor)) return false
			cursor = parent[cursor]
		}
		return true
	}

	private fun reconstruct(end: Int): List<TravelStep> {
		val steps = ArrayList<TravelStep>()
		var cursor = end
		while (parent[cursor] >= 0 && steps.size < count) {
			val stepKind = STEP_KINDS[kind[cursor].toInt()]
			steps += TravelStep(
				stepKind, pos[cursor], target[cursor],
				if (stepKind == TravelStepKind.WALK) 0.0f else yaw[cursor],
				if (stepKind == TravelStepKind.WALK) 0.0f else pitch[cursor],
				if (stepKind == TravelStepKind.AOTV) doubleArrayOf(landX[cursor], landY[cursor], landZ[cursor]) else null,
			)
			cursor = parent[cursor]
		}
		steps.reverse()
		return steps
	}

	// ── Edges ────────────────────────────────────────────────────────────

	/**
	 * The final hop: a cheap distance check, then the same face-point aim the bot uses before clicking. The goal cell
	 * may be an occupied cell in [blocked] (a mob standing on the goal block); this is the only edge that may land there. A robust aim (the bot's
	 * direct check accepts it) is pre-turned to during the previous teleport and needs no re-settle.
	 */
	private fun tryGoalShot(node: Int, originX: Double, originY: Double, originZ: Double) {
		val eyeY = originY + EtherwarpRays.SNEAK_EYE_HEIGHT
		val dx = goalCenterX - originX
		val dy = goal.y + 0.5 - eyeY
		val dz = goalCenterZ - originZ
		val reach = request.etherRange + GOAL_AIM_SLACK
		val squared = dx * dx + dy * dy + dz * dz
		if (squared > reach * reach) return
		if (isBanned(pos[node], goalTarget)) return
		if (!EtherwarpRays.aimAtInto(cells, originX, eyeY, originZ, goalTarget, request.etherRange, 0L, aim, look)) return
		val shotYaw = aim[0]
		val shotPitch = aim[1]
		val robust = robustShot(originX, eyeY, originZ, shotYaw, shotPitch, sqrt(squared))
		val extra = manaSurcharge(node, request.etherwarpManaCost)
		val cost = aimDelay(node, shotYaw, shotPitch, ether = true, final = robust) + finalShot + extra
		relax(node, goalCell, false, cost, ETHER_KIND, goalTarget, shotYaw, shotPitch, request.etherwarpManaCost, extra, verifiedEdge = true)
	}

	/** The bot's direct check: looks [DIRECT_ROBUST_BLOCKS] (at most [DIRECT_ROBUST_MAX_DEG]) off the aim still hit the goal. */
	private fun robustShot(eyeX: Double, eyeY: Double, eyeZ: Double, shotYaw: Float, shotPitch: Float, distance: Double): Boolean {
		val margin = Math.toDegrees(DIRECT_ROBUST_BLOCKS / distance.coerceAtLeast(1.0)).toFloat().coerceAtMost(DIRECT_ROBUST_MAX_DEG)
		return hits(eyeX, eyeY, eyeZ, shotYaw + margin, shotPitch, goalTarget) &&
			hits(eyeX, eyeY, eyeZ, shotYaw - margin, shotPitch, goalTarget) &&
			hits(eyeX, eyeY, eyeZ, shotYaw, shotPitch + margin, goalTarget) &&
			hits(eyeX, eyeY, eyeZ, shotYaw, shotPitch - margin, goalTarget)
	}

	private fun hits(eyeX: Double, eyeY: Double, eyeZ: Double, rayYaw: Float, rayPitch: Float, block: Long): Boolean {
		EtherwarpRays.lookInto(rayYaw, rayPitch, look)
		return EtherwarpRays.etherwarpTarget(cells, eyeX, eyeY, eyeZ, look[0], look[1], look[2], request.etherRange) == block
	}

	private fun expandWalk(node: Int, x: Int, y: Int, z: Int, originX: Double, originZ: Double) {
		val swimCapped = cells.flags(x, y, z) and WATER != 0 && TravelRays.swimCapped(cells, x, y, z)
		for (direction in DIRECTIONS) {
			val nx = x + direction[0]
			val nz = z + direction[1]
			val diagonal = direction[0] != 0 && direction[1] != 0
			if (diagonal && follow && diagonalStepUp(node, x, y, z, nx, nz, swimCapped, originX, originZ)) continue
			if (diagonal && (!cornerHolds(x + direction[0], y, z) || !cornerHolds(x, y, z + direction[1]))) continue
			if (standable(nx, y, nz)) {
				walkEdge(node, nx, y, nz, y, originX, originZ)
				continue
			}
			if (isOpen(nx, y, nz)) {
				// Walk off the edge and drop up to MAX_DROP blocks.
				var drop = 1
				while (drop <= MAX_DROP) {
					val feet = cells.flags(nx, y - drop, nz)
					if (feet and UNKNOWN != 0 || feet and PASSABLE == 0 || blocked.contains(BlockPos.asLong(nx, y - drop, nz))) break
					if (standable(nx, y - drop, nz)) {
						if (!follow || flightLands(x, y, z, nx, y - drop, nz)) walkEdge(node, nx, y - drop, nz, y, originX, originZ)
						break
					}
					drop++
				}
				continue
			}
			// Jump up one block, orthogonal only, with head room above the start. Never out of water under a lily pad:
			// the body cannot rise through it. With the Autostep Talisman a rise of up to a full block is walked up
			// unsneaked instead, the same edge at a step's price.
			if (!diagonal && standable(nx, y + 1, nz) && cells.flags(x, y + 2, z) and PASSABLE != 0 && !swimCapped) {
				walkEdge(node, nx, y + 1, nz, y, originX, originZ, autostepUp(node, x, y, z, nx, nz))
			}
		}
	}

	/**
	 * Follow profile: whether the flight off the edge of (x, y, z) down into (nx, ny, nz) lands within [MAX_DROP] of the
	 * take-off's feet (slabs and stairs count). A run cannot step down slowly: at Speed 400 even a walking start from
	 * the edge flies about two blocks while it falls two, so the flight passes a narrow landing and comes down where
	 * the ground under its way ([RUN_OUT_CELLS] cells on in the drop's direction, for a diagonal also beside it) is.
	 * Each of those columns must catch it within the limit, unless a wall at the landing's height stops the flight
	 * first. A staircase of single steps keeps its path; the careful profile walks cell by cell and is not limited.
	 */
	private fun flightLands(x: Int, y: Int, z: Int, nx: Int, ny: Int, nz: Int): Boolean {
		val takeoff = TravelRays.feetY(cells, x, y, z)
		if (takeoff - TravelRays.feetY(cells, nx, ny, nz) > MAX_DROP) return false
		val dx = nx - x
		val dz = nz - z
		for (k in 1..RUN_OUT_CELLS) {
			val catch = runOutCatch(nx + dx * k, ny, nz + dz * k, takeoff)
			if (catch == RUN_OUT_FALLS) return false
			if (catch == RUN_OUT_WALL) break
		}
		if (dx != 0 && dz != 0) {
			if (runOutCatch(nx + dx, ny, nz, takeoff) == RUN_OUT_FALLS || runOutCatch(nx, ny, nz + dz, takeoff) == RUN_OUT_FALLS) return false
		}
		return true
	}

	/**
	 * A flight's run-out column (cx, cz) below a landing at cell height [landing]: [RUN_OUT_WALL] when a block at the
	 * landing's height stops the flight, [RUN_OUT_LANDS] when ground lies within [MAX_DROP] of the [takeoff] feet,
	 * else [RUN_OUT_FALLS] (also for unknown cells).
	 */
	private fun runOutCatch(cx: Int, landing: Int, cz: Int, takeoff: Double): Int {
		var feetY = landing
		while (takeoff - feetY < MAX_DROP + 1) {
			val feet = cells.flags(cx, feetY, cz)
			if (feet and UNKNOWN != 0) return RUN_OUT_FALLS
			if (feet and PASSABLE == 0) return if (feetY == landing) RUN_OUT_WALL else if (takeoff - feetY - 1 <= MAX_DROP) RUN_OUT_LANDS else RUN_OUT_FALLS
			val below = cells.flags(cx, feetY - 1, cz)
			if (below and UNKNOWN != 0) return RUN_OUT_FALLS
			if (below and SUPPORT != 0) return if (takeoff - TravelRays.feetY(cells, cx, feetY, cz) <= MAX_DROP) RUN_OUT_LANDS else RUN_OUT_FALLS
			feetY--
		}
		return RUN_OUT_FALLS
	}

	/**
	 * Follow profile: the diagonal walk up from [node] at (x, y, z) onto (nx, y + 1, nz) with the Autostep Talisman
	 * ([autostepUp]), where that cell is a step (not open at the walk level): head room above the start, and the body
	 * passes both corners, each open at the walk level with room for the head as it rises ([cornerHolds]) or itself a
	 * step it walks up. True when the edge was offered (the diagonal needs no other rule then).
	 */
	private fun diagonalStepUp(node: Int, x: Int, y: Int, z: Int, nx: Int, nz: Int, swimCapped: Boolean, originX: Double, originZ: Double): Boolean {
		if (!request.autostep || swimCapped || isOpen(nx, y, nz) || !standable(nx, y + 1, nz)) return false
		if (cells.flags(x, y + 2, z) and PASSABLE == 0) return false
		if (!stepCorner(nx, y, z) || !stepCorner(x, y, nz)) return false
		if (!autostepUp(node, x, y, z, nx, nz)) return false
		walkEdge(node, nx, y + 1, nz, y, originX, originZ, stepUp = true)
		return true
	}

	/** A corner a diagonal step-up passes: open and holding at the walk level with head room above, or a step itself. */
	private fun stepCorner(x: Int, y: Int, z: Int): Boolean =
		(cornerHolds(x, y, z) && cells.flags(x, y + 2, z) and PASSABLE != 0) || standable(x, y + 1, z)

	/**
	 * One walked cell from [node] to (nx, ny, nz): sprinting ticks for the distance (water slows it), jumps and drops,
	 * and from a node at rest the run's start-up plus half of a turn the camera must make first.
	 */
	private fun walkEdge(node: Int, nx: Int, ny: Int, nz: Int, fromY: Int, originX: Double, originZ: Double, stepUp: Boolean = false) {
		if (!turnHolds(node, nx, nz)) return
		// A walked cell whose walk stalled there twice in the bot (see WalkStalls) is banned like a teleport edge.
		if (isBanned(pos[node], BlockPos.asLong(nx, ny, nz))) return
		val dx = nx + 0.5 - originX
		val dz = nz + 0.5 - originZ
		val length = sqrt(dx * dx + dz * dz)
		val water = cells.flags(nx, fromY, nz) and WATER != 0
		var cost = length * walkPerBlock * (if (water) WATER_FACTOR else 1.0)
		// Through or into sugar cane, tall plants or vines only when no way around is shorter by a few cells.
		if (TravelRays.isSnagged(cells, nx, ny, nz)) cost += SNAG_WALK
		cost += if (ny > fromY) (if (stepUp) Autostep.STEP_UP_TICKS else (ny - fromY) * JUMP) else (fromY - ny) * DROP_PER_BLOCK
		val walkYaw = EtherwarpRays.yawOf(dx, dz)
		if (follow && moving[node] && parent[node] >= 0) cost += turnSteps(node, nx, nz) * FOLLOW_TURN_TICKS
		if (!moving[node]) {
			cost += WALK_START
			val cameraYaw = if (node == 0) (if (cameraKnown) request.cameraYaw else Float.NaN) else yaw[node]
			if (!cameraYaw.isNaN()) {
				val turn = TravelTiming.yawAngle(cameraYaw, walkYaw)
				if (turn > WALK_TURN_LIMIT) cost += turn(turn) * WALK_TURN_SHARE
			}
		}
		relax(node, BlockPos.asLong(nx, ny, nz), true, cost, WALK_KIND, EtherwarpRays.NONE, walkYaw, Float.NaN, 0, 0.0, verifiedEdge = true)
	}

	/** Follow profile: the 45° steps between the run's direction into [node] and its step on to (nx, nz) (0..4). */
	private fun turnSteps(node: Int, nx: Int, nz: Int): Int {
		val cell = pos[node]
		val from = pos[parent[node]]
		val inX = Integer.signum(BlockPos.getX(cell) - BlockPos.getX(from))
		val inZ = Integer.signum(BlockPos.getZ(cell) - BlockPos.getZ(from))
		val outX = Integer.signum(nx - BlockPos.getX(cell))
		val outZ = Integer.signum(nz - BlockPos.getZ(cell))
		if ((inX == 0 && inZ == 0) || (outX == 0 && outZ == 0)) return 0
		val difference = abs(OCTANT[(inX + 1) * 3 + inZ + 1] - OCTANT[(outX + 1) * 3 + outZ + 1])
		return min(difference, 8 - difference)
	}

	/**
	 * Whether the walk up from [node] at (x, y, z) into (nx, y + 1, nz) is an autostep ([Autostep.plannedStepUp]):
	 * the rise between the two standing heights (slabs, snow and carpets included) is at most a full block. The follow
	 * profile plans none while the sneak may still hold the step height down ([TravelPlanRequest.sinceSneakTicks]).
	 */
	private fun autostepUp(node: Int, x: Int, y: Int, z: Int, nx: Int, nz: Int): Boolean {
		if (!request.autostep) return false
		if (follow && request.sinceSneakTicks < Autostep.SETTLE_TICKS && g[node] + request.sinceSneakTicks < Autostep.SETTLE_TICKS) return false
		val rise = TravelRays.feetY(cells, nx, y + 1, nz) - TravelRays.feetY(cells, x, y, z)
		return Autostep.plannedStepUp(true, rise, dry(x, y, z), kind[node] == ETHER_KIND)
	}

	/**
	 * Whether the feet come to rest on [node]: always after a teleport. On a walked cell forward is released and the run
	 * coasts on about a block in its direction (further while it drops), so the cell beyond must hold the feet
	 * ([coastHolds]), and along a diagonal both cells beside it as well. Teleports wait for that rest, and a walk ends
	 * there; a cell the run would coast off is only walked through. In water the feet float instead of resting: walks
	 * pass through it but never end in it.
	 */
	private fun comesToRest(node: Int): Boolean {
		if (!moving[node] || parent[node] < 0) return true
		val cell = pos[node]
		val from = pos[parent[node]]
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		if (!dry(x, y, z)) return false
		val dx = Integer.signum(x - BlockPos.getX(from))
		val dz = Integer.signum(z - BlockPos.getZ(from))
		if (!coastHolds(x + dx, y, z + dz)) return false
		return dx == 0 || dz == 0 || (coastHolds(x + dx, y, z) && coastHolds(x, y, z + dz))
	}

	/**
	 * Whether a walk may turn on [node] towards (nx, nz): the run overshoots the corner by about a block in its old
	 * direction, so that cell must hold the feet ([coastHolds]). Going straight on, and walks starting at rest, need no
	 * check.
	 */
	private fun turnHolds(node: Int, nx: Int, nz: Int): Boolean {
		if (!moving[node] || parent[node] < 0) return true
		val cell = pos[node]
		val from = pos[parent[node]]
		val x = BlockPos.getX(cell)
		val z = BlockPos.getZ(cell)
		val dx = Integer.signum(x - BlockPos.getX(from))
		val dz = Integer.signum(z - BlockPos.getZ(from))
		if (nx - x == dx && nz - z == dz) return true
		return coastHolds(x + dx, BlockPos.getY(cell), z + dz)
	}

	/**
	 * Whether coasting feet that reach (x, y, z) stay up: a wall or a [blocked] cell stops them, a low block with a full floor
	 * (a slab, snow layers, a stair from its low side) is stepped onto and holds them, or dry ground at most one block
	 * lower catches them (in water they would float on). Nothing harmful may be there: fire or a berry bush is no wall
	 * but walked into. An unknown cell counts as an edge.
	 */
	internal fun coastHolds(x: Int, y: Int, z: Int): Boolean {
		val info = cells.info(x, y, z)
		val feet = info.flags
		val head = cells.flags(x, y + 1, z)
		if ((feet or head) and UNKNOWN != 0) return false
		if ((feet or head or cells.flags(x, y - 1, z)) and HARMFUL != 0) return false
		if (blocked.contains(BlockPos.asLong(x, y, z)) || blocked.contains(BlockPos.asLong(x, y + 1, z))) return true
		if (head and PASSABLE == 0) return true
		if (feet and PASSABLE == 0) {
			// Too high to step onto (or a stair, whose high half is), or a floor the body steps onto: either holds. A
			// small low block (a pot, a candle) is stepped over or passed: only the ground under it holds the feet.
			if (info.top > stepHeight || TravelRays.hasFullFloor(info)) return true
			return cells.flags(x, y - 1, z) and SUPPORT != 0 && dry(x, y, z)
		}
		return (TravelRays.isStandable(cells, x, y, z, noGo) && dry(x, y, z)) ||
			(TravelRays.isStandable(cells, x, y - 1, z, noGo) && dry(x, y - 1, z))
	}

	/**
	 * Whether a diagonal step may pass the corner cell (x, y, z): open for the body, and holding the feet
	 * ([coastHolds]), since the run drifts into a corner it cuts (further right after a turn or a drop).
	 */
	private fun cornerHolds(x: Int, y: Int, z: Int): Boolean = isOpen(x, y, z) && coastHolds(x, y, z)

	/** What a fan from [node] costs before its first click: its g, plus the coast to rest for a moving node. */
	private fun fanBase(node: Int): Double = g[node] + if (moving[node]) WALK_REST else 0.0

	/**
	 * Whether a fan was already cast from [x], [y], [z] or a cell right beside it at about the same start cost
	 * ([fanBase]): its landings are nearly the same, so a neighbour's fan is not worth repeating (the walk between them
	 * costs about as much as the different turns save). A clearly dearer fan (one from a still moving node beside a node
	 * at rest) does not count.
	 */
	private fun covered(fanned: Long2DoubleOpenHashMap, node: Int, x: Int, y: Int, z: Int): Boolean {
		if (fanned.isEmpty()) return false
		val limit = fanBase(node) + FAN_COVER_SLACK
		for (dx in -FAN_COVER..FAN_COVER) {
			for (dz in -FAN_COVER..FAN_COVER) {
				if (fanned.get(BlockPos.asLong(x + dx, y, z + dz)) <= limit) return true
			}
		}
		return false
	}

	private fun markFanned(fanned: Long2DoubleOpenHashMap, node: Int, cell: Long) {
		val base = fanBase(node)
		if (base < fanned.get(cell)) fanned.put(cell, base)
	}

	/** The rays at the vantages and along the goal direction. */
	private fun expandEtherAimed(node: Int, originX: Double, originY: Double, originZ: Double) {
		expandEtherVantages(node, originX, originY, originZ)
		expandEtherDirected(node, originX, originY, originZ)
	}

	/** One ray at the ground block of every vantage cell in range: the hop that makes the goal shot possible. */
	private fun expandEtherVantages(node: Int, originX: Double, originY: Double, originZ: Double) {
		if (vantageCells.isEmpty()) return
		val eyeY = originY + EtherwarpRays.SNEAK_EYE_HEIGHT
		val reach = request.etherRange + 0.5
		for (i in vantageCells.indices) {
			val cell = vantageCells[i]
			if (cell == pos[node]) continue
			val dx = vantageX[i] - originX
			val dy = vantageY[i] - eyeY
			val dz = vantageZ[i] - originZ
			if (dx * dx + dy * dy + dz * dz > reach * reach) continue
			directedRay(node, originX, eyeY, originZ, BlockPos.getX(cell), BlockPos.getY(cell) - 1, BlockPos.getZ(cell))
		}
	}

	private fun expandEtherFan(node: Int, originX: Double, originY: Double, originZ: Double, fan: List<TravelRays.FanRay>) {
		val eyeY = originY + EtherwarpRays.SNEAK_EYE_HEIGHT
		val goalDx = goalCenterX - originX
		val goalDz = goalCenterZ - originZ
		val goalHorizontal = sqrt(goalDx * goalDx + goalDz * goalDz)
		val prune = goalHorizontal > PRUNE_MIN_DISTANCE
		val gx = if (goalHorizontal > 1.0E-6) goalDx / goalHorizontal else 0.0
		val gz = if (goalHorizontal > 1.0E-6) goalDz / goalHorizontal else 0.0
		for (i in fan.indices) {
			val ray = fan[i]
			if (prune && abs(ray.pitch) < PRUNE_MAX_PITCH && ray.hx * gx + ray.hz * gz < PRUNE_MIN_DOT) continue
			val hit = EtherwarpRays.etherwarpTarget(cells, originX, eyeY, originZ, ray.dx, ray.dy, ray.dz, request.etherRange)
			if (hit != EtherwarpRays.NONE) etherEdge(node, hit, ray.yaw, ray.pitch)
		}
	}

	/**
	 * Extra etherwarp rays at standable surface tops along and beside the goal direction, out to the full range. The
	 * uniform fan is 6–10° apart, which leaves gaps of several blocks at long range, exactly where long hops land. Per
	 * column the highest surface and the one closest to the start-to-goal height line are tried.
	 */
	private fun expandEtherDirected(node: Int, originX: Double, originY: Double, originZ: Double) {
		val eyeY = originY + EtherwarpRays.SNEAK_EYE_HEIGHT
		val toGoalX = goalCenterX - originX
		val toGoalZ = goalCenterZ - originZ
		val horizontal = sqrt(toGoalX * toGoalX + toGoalZ * toGoalZ)
		if (horizontal < DIRECTED_MIN_DISTANCE) return
		val ux = toGoalX / horizontal
		val uz = toGoalZ / horizontal
		val reach = min(request.etherRange - 1.0, horizontal + DIRECTED_OVERSHOOT)
		val goalFeetY = if (etherOnto) goal.y + 1.0 else goal.y.toDouble()
		for (fraction in DIRECTED_FRACTIONS) {
			val along = reach * fraction
			if (along < DIRECTED_MIN_DISTANCE) continue
			val lineFeetY = originY + (goalFeetY - originY) * min(1.0, along / horizontal)
			for (lateral in DIRECTED_LATERALS) {
				val side = along * lateral
				val columnX = floor(originX + ux * along - uz * side).toInt()
				val columnZ = floor(originZ + uz * along + ux * side).toInt()
				directedColumn(node, originX, eyeY, originZ, columnX, columnZ, lineFeetY)
			}
		}
	}

	private fun directedColumn(node: Int, originX: Double, eyeY: Double, originZ: Double, columnX: Int, columnZ: Int, lineFeetY: Double) {
		val top = floor(max(eyeY, lineFeetY)).toInt() + DIRECTED_SCAN_UP
		val bottom = floor(min(eyeY, lineFeetY)).toInt() - DIRECTED_SCAN_DOWN
		var highest = Int.MIN_VALUE
		var nearest = Int.MIN_VALUE
		var nearestGap = Double.MAX_VALUE
		var above = cells.flags(columnX, top + 1, columnZ)
		var aboveTwo = cells.flags(columnX, top + 2, columnZ)
		var y = top
		while (y >= bottom) {
			val flags = cells.flags(columnX, y, columnZ)
			if (isSurface(flags, above, aboveTwo)) {
				if (highest == Int.MIN_VALUE) highest = y
				val gap = abs(y + 1 - lineFeetY)
				if (gap < nearestGap) {
					nearestGap = gap
					nearest = y
				}
			}
			aboveTwo = above
			above = flags
			y--
		}
		if (highest != Int.MIN_VALUE) directedRay(node, originX, eyeY, originZ, columnX, highest, columnZ)
		if (nearest != Int.MIN_VALUE && nearest != highest) directedRay(node, originX, eyeY, originZ, columnX, nearest, columnZ)
	}

	/** A solid, targetable top with two free, dry landing cells above: what an etherwarp can stand on. */
	private fun isSurface(flags: Int, above: Int, aboveTwo: Int): Boolean =
		(flags or above or aboveTwo) and UNKNOWN == 0 &&
			flags and ETHER_PASS == 0 && flags and SUPPORT != 0 && flags and NO_TARGET == 0 &&
			above and PASSABLE != 0 && aboveTwo and PASSABLE != 0 &&
			(above or aboveTwo) and CLEARANCE_BLOCK == 0 && (above or aboveTwo) and WATER == 0

	/**
	 * Casts one ray at the top-face centre (aimAt's first point) at the block's real collision top, so a slab is aimed
	 * at its surface rather than the air above it; whatever it really hits becomes the edge.
	 */
	private fun directedRay(node: Int, originX: Double, eyeY: Double, originZ: Double, x: Int, y: Int, z: Int) {
		val top = cells.info(x, y, z).top
		val dx = x + 0.5 - originX
		val dy = y + (if (top > 0.0) min(top, 1.0) - (1.0 - TOP_FACE) else TOP_FACE) - eyeY
		val dz = z + 0.5 - originZ
		val length = sqrt(dx * dx + dy * dy + dz * dz)
		if (length < 1.0E-6 || length > request.etherRange) return
		val hit = EtherwarpRays.etherwarpTarget(cells, originX, eyeY, originZ, dx / length, dy / length, dz / length, request.etherRange)
		if (hit == EtherwarpRays.NONE) return
		etherEdge(node, hit, EtherwarpRays.yawOf(dx, dz), EtherwarpRays.pitchOf(dx, dy, dz))
	}

	private fun etherEdge(node: Int, hit: Long, rayYaw: Float, rayPitch: Float) {
		// The goal block is only taken through tryGoalShot, whose aim the bot can reproduce.
		if (hit == goalTarget) return
		val cell = safeLanding(hit)
		if (cell == EtherwarpRays.NONE || cell == pos[node] || isBanned(pos[node], hit) || !landings.add(cell)) return
		etherOffers[node]++
		val extra = manaSurcharge(node, request.etherwarpManaCost)
		val cost = aimDelay(node, rayYaw, rayPitch, ether = true, final = false) + ETHER_CLICK + TELEPORT_LATENCY + GROUND + etherMana +
			routeNoise(cell, request.etherwarpCost) + extra + teleportSurcharge
		relax(node, cell, false, cost, ETHER_KIND, hit, rayYaw, rayPitch, request.etherwarpManaCost, extra, verifiedEdge = false)
	}

	/**
	 * Landing cell of an etherwarp onto [hit], or NONE when the bot would not stand there safely: no support (tall
	 * blocks drop the player), water at feet or head (swimming stalls the next aim), [blocked] cells, or the goal cell.
	 */
	private fun safeLanding(hit: Long): Long {
		val cached = landingCache.get(hit)
		if (cached != UNCHECKED) return cached
		val cell = EtherwarpRays.etherwarpLanding(cells, hit)
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		val safe = cell != goalCell && standable(x, y, z) && dry(x, y, z)
		val result = if (safe) cell else EtherwarpRays.NONE
		landingCache.put(hit, result)
		return result
	}

	/**
	 * Instant transmission edges. The landing must settle within [MAX_TELEPORT_FALL] blocks and stay dry, and never
	 * sit beside a void gap; the fall is charged with its real duration. Far from the goal only rays within ±80° of it
	 * are cast (±60° beyond two ranges): sideways hops rarely help there.
	 */
	private fun expandAotv(node: Int, originX: Double, originY: Double, originZ: Double) {
		val goalDx = goalCenterX - originX
		val goalDz = goalCenterZ - originZ
		val goalHorizontal = sqrt(goalDx * goalDx + goalDz * goalDz)
		val prune = goalHorizontal > PRUNE_MIN_DISTANCE
		val minDot = if (goalHorizontal > AOTV_TIGHT_PRUNE_RANGES * request.aotvRange) AOTV_TIGHT_PRUNE_DOT else PRUNE_MIN_DOT
		val gx = if (goalHorizontal > 1.0E-6) goalDx / goalHorizontal else 0.0
		val gz = if (goalHorizontal > 1.0E-6) goalDz / goalHorizontal else 0.0
		val extra = manaSurcharge(node, request.transmissionManaCost)
		for (i in aotvFanYaw.indices) {
			val dx = aotvFanDir[i * 3]
			val dy = aotvFanDir[i * 3 + 1]
			val dz = aotvFanDir[i * 3 + 2]
			if (prune && abs(aotvFanPitch[i]) < PRUNE_MAX_PITCH) {
				val horizontal = sqrt(dx * dx + dz * dz)
				if (horizontal > 1.0E-6 && (dx * gx + dz * gz) / horizontal < minDot) continue
			}
			if (!Transmission.predictInto(cells, originX, originY, originZ, EtherwarpRays.STAND_EYE_HEIGHT, dx, dy, dz, request.aotvRange, predicted)) {
				continue
			}
			val lx = floor(predicted[0]).toInt()
			val lz = floor(predicted[2]).toInt()
			val fromY = floor(predicted[1]).toInt()
			val ly = settle(lx, fromY, lz)
			if (ly == NO_SETTLE) continue
			val cell = BlockPos.asLong(lx, ly, lz)
			if (cell == pos[node] || cell == goalCell || isBanned(pos[node], cell) || !landings.add(cell)) continue
			if (blocked.contains(cell) || blocked.contains(BlockPos.offset(cell, 0, 1, 0)) || !dry(lx, ly, lz)) continue
			// A transmission landing is only predicted to about half a block: never beside a void gap (or unknown cells).
			if (TravelRays.edgeColumns(cells, lx, ly, lz, AOTV_EDGE_DEPTH, AOTV_VOID_DEPTH) == TravelRays.VOID_EDGE) continue
			// Nor beside a lily pad: a block off, it drops into the water under the pad, where no swim gets out.
			if (TravelRays.besideSwimLid(cells, lx, ly, lz)) continue
			val fall = predicted[1] - TravelRays.feetY(cells, lx, ly, lz)
			val cost = aimDelay(node, aotvFanYaw[i], aotvFanPitch[i], ether = false, final = false) + AOTV_CLICK + TELEPORT_LATENCY +
				TravelTiming.fallTicks(fall) + GROUND + aotvMana + routeNoise(cell, request.transmissionCost) + extra + teleportSurcharge
			val landed = relax(
				node, cell, false, cost, AOTV_KIND, EtherwarpRays.NONE, aotvFanYaw[i], aotvFanPitch[i], request.transmissionManaCost, extra,
				verifiedEdge = true,
			)
			if (landed >= 0) {
				landX[landed] = predicted[0]
				landY[landed] = predicted[1]
				landZ[landed] = predicted[2]
			}
		}
	}

	/** [TravelRays.settle] without boxing: the standing y after falling at most [MAX_TELEPORT_FALL], or [NO_SETTLE]. */
	private fun settle(x: Int, y: Int, z: Int): Int {
		if (noGo.contains(x, z)) return NO_SETTLE
		var feetY = y
		for (fall in 0..MAX_TELEPORT_FALL) {
			val feet = cells.flags(x, feetY, z)
			val head = cells.flags(x, feetY + 1, z)
			if ((feet or head) and UNKNOWN != 0) return NO_SETTLE
			if (feet and PASSABLE == 0 || head and PASSABLE == 0) return NO_SETTLE
			val below = cells.flags(x, feetY - 1, z)
			if (below and UNKNOWN != 0) return NO_SETTLE
			if (below and SUPPORT != 0) return feetY
			if (below and PASSABLE == 0) return NO_SETTLE
			feetY--
		}
		return NO_SETTLE
	}

	// ── Open list and node bookkeeping ─────────────────────────────────────

	/**
	 * Offers the path through [from] to [to] (at rest, or [toMoving] after a walk); returns the node when it improved,
	 * else -1. A moving node is not created where the resting one is already cheaper by a walk start-up, unless that
	 * resting node still waits for its etherwarp check: should the check fail, the walk would be lost.
	 */
	private fun relax(
		from: Int,
		to: Long,
		toMoving: Boolean,
		cost: Double,
		stepKind: Byte,
		stepTarget: Long,
		stepYaw: Float,
		stepPitch: Float,
		stepMana: Int,
		stepSurcharge: Double,
		verifiedEdge: Boolean,
	): Int {
		val candidate = g[from] + cost
		val index = if (toMoving) movingIndex else restIndex
		var node = index.get(to)
		if (node >= 0) {
			if (closed[node] || candidate >= g[node]) return -1
		} else {
			if (toMoving) {
				val rest = restIndex.get(to)
				if (rest >= 0 && verified[rest] && g[rest] + WALK_START <= candidate) return -1
			}
			node = addNode(to, toMoving)
		}
		g[node] = candidate
		parent[node] = from
		kind[node] = stepKind
		target[node] = stepTarget
		yaw[node] = stepYaw
		pitch[node] = stepPitch
		verified[node] = verifiedEdge
		spent[node] = spent[from] + stepMana
		surcharge[node] = (surcharge[from] + stepSurcharge).toFloat()
		if (manaAware) {
			// Spent at the click (after waiting for it if short), regenerated over the edge's real time.
			val travel = cost - stepSurcharge - stepMana * TravelPlanRequest.MANA_TICKS
			balance[node] = min(manaCap, max(balance[from] - stepMana, 0.0) + request.manaRegenPerTick * travel)
		}
		push(node, candidate + h[node], candidate, 0)
		// A walk only ends (on the goal, or as a partial plan) where the run comes to rest.
		val rests = comesToRest(node)
		if (isGoalCell(to)) {
			if (!rests) {
				if (goalNode == node) goalNode = -1
			} else if (goalNode < 0 || goalNode == node || candidate < g[goalNode]) {
				goalNode = node
			}
		}
		if (rests) {
			if (h[node] < h[best] || (h[node] == h[best] && candidate < g[best])) best = node
			if (goalDistance(to) < goalDistance(pos[closest])) closest = node
		}
		return node
	}

	private fun addNode(cell: Long, isMoving: Boolean): Int {
		if (count == pos.size) growNodes()
		val node = count++
		pos[node] = cell
		moving[node] = isMoving
		g[node] = Double.MAX_VALUE
		h[node] = heuristic(cell, isMoving)
		parent[node] = -1
		kind[node] = WALK_KIND
		target[node] = EtherwarpRays.NONE
		yaw[node] = Float.NaN
		pitch[node] = Float.NaN
		landX[node] = Double.NaN
		landY[node] = Double.NaN
		landZ[node] = Double.NaN
		stage[node] = 0
		closed[node] = false
		verified[node] = false
		spent[node] = 0
		surcharge[node] = 0.0f
		balance[node] = 0.0
		etherOffers[node] = 0
		(if (isMoving) movingIndex else restIndex).put(cell, node)
		return node
	}

	private fun growNodes() {
		arena.growNodes()
		bindNodes()
	}

	private fun bindNodes() {
		pos = arena.pos
		moving = arena.moving
		g = arena.g
		h = arena.h
		parent = arena.parent
		kind = arena.kind
		target = arena.target
		yaw = arena.yaw
		pitch = arena.pitch
		landX = arena.landX
		landY = arena.landY
		landZ = arena.landZ
		stage = arena.stage
		closed = arena.closed
		verified = arena.verified
		spent = arena.spent
		surcharge = arena.surcharge
		balance = arena.balance
		etherOffers = arena.etherOffers
	}

	private fun bindHeap() {
		heapNode = arena.heapNode
		heapF = arena.heapF
		heapG = arena.heapG
		heapStage = arena.heapStage
	}

	/** Heap order: lower key first, deeper (higher g) first on ties so equal-key plateaus resolve towards the goal. */
	private fun before(f1: Double, g1: Double, f2: Double, g2: Double): Boolean = f1 < f2 || (f1 == f2 && g1 > g2)

	private fun push(node: Int, f: Double, gAtPush: Double, atStage: Int) {
		if (heapSize == heapNode.size) {
			arena.growHeap()
			bindHeap()
		}
		var i = heapSize++
		while (i > 0) {
			val up = (i - 1) ushr 1
			if (!before(f, gAtPush, heapF[up], heapG[up])) break
			heapNode[i] = heapNode[up]
			heapF[i] = heapF[up]
			heapG[i] = heapG[up]
			heapStage[i] = heapStage[up]
			i = up
		}
		heapNode[i] = node
		heapF[i] = f
		heapG[i] = gAtPush
		heapStage[i] = atStage.toByte()
	}

	/** Pops the heap top; returns -1 for stale entries (superseded by a cheaper push, or a stage already run). */
	private fun pop(): Int {
		val node = heapNode[0]
		val gAtPush = heapG[0]
		val atStage = heapStage[0]
		val last = --heapSize
		if (last > 0) {
			val lastNode = heapNode[last]
			val lastF = heapF[last]
			val lastG = heapG[last]
			val lastStage = heapStage[last]
			var i = 0
			while (true) {
				var child = 2 * i + 1
				if (child >= last) break
				if (child + 1 < last && before(heapF[child + 1], heapG[child + 1], heapF[child], heapG[child])) child++
				if (!before(heapF[child], heapG[child], lastF, lastG)) break
				heapNode[i] = heapNode[child]
				heapF[i] = heapF[child]
				heapG[i] = heapG[child]
				heapStage[i] = heapStage[child]
				i = child
			}
			heapNode[i] = lastNode
			heapF[i] = lastF
			heapG[i] = lastG
			heapStage[i] = lastStage
		}
		return if (atStage != stage[node] || gAtPush != g[node]) -1 else node
	}

	// ── Cells ────────────────────────────────────────────────────────────

	private fun isOpen(x: Int, y: Int, z: Int): Boolean {
		val feet = cells.flags(x, y, z)
		val head = cells.flags(x, y + 1, z)
		if ((feet or head) and UNKNOWN != 0) return false
		if (feet and PASSABLE == 0 || head and PASSABLE == 0) return false
		return !blocked.contains(BlockPos.asLong(x, y, z)) && !blocked.contains(BlockPos.asLong(x, y + 1, z))
	}

	private fun standable(x: Int, y: Int, z: Int): Boolean =
		TravelRays.isStandable(cells, x, y, z, noGo) &&
			!blocked.contains(BlockPos.asLong(x, y, z)) &&
			!blocked.contains(BlockPos.asLong(x, y + 1, z))

	private fun dry(x: Int, y: Int, z: Int): Boolean = (cells.flags(x, y, z) or cells.flags(x, y + 1, z)) and WATER == 0

	private fun isGoalCell(cell: Long): Boolean = when (goal.kind) {
		TravelGoal.Kind.ETHER_ONTO -> cell == goalCell
		TravelGoal.Kind.NEAR -> distanceTo(cell, horizontal = false) <= goal.radius
		TravelGoal.Kind.NEAR_COLUMN -> distanceTo(cell, horizontal = true) <= goal.radius
	}

	// ── Heuristic ────────────────────────────────────────────────────────

	/**
	 * Tick estimate of the rest of the way, already weighted (the open list's key is g + h). For an etherwarp goal: the
	 * final shot plus [hopBound] of the distance to the nearest verified vantage (without vantages: to etherwarp range
	 * of the goal), plus a small distance term that tilts the plateaus of the hop bound towards the goal; a walked
	 * cell adds the coast to rest that its next teleport waits for. Not admissible in general (the vantages are a
	 * sample of the cells that see the goal, and the hop count is weighted).
	 */
	private fun heuristic(cell: Long, isMoving: Boolean): Double {
		val estimate = estimate(cell)
		return if (isMoving && etherOnto && allowEther && cell != goalCell) estimate + WALK_REST else estimate
	}

	private fun estimate(cell: Long): Double = when (goal.kind) {
		TravelGoal.Kind.ETHER_ONTO -> if (cell == goalCell) {
			0.0
		} else {
			val remaining = goalDistance(cell)
			if (!allowEther) {
				hopBound(remaining)
			} else if (vantageCells.isNotEmpty()) {
				finalShot + hopBound(nearestVantage(cell) - VANTAGE_SLACK) + remaining * TIE_TICKS_PER_BLOCK
			} else {
				finalShot + hopBound(remaining - request.etherRange - GOAL_REACH_SLACK) + remaining * TIE_TICKS_PER_BLOCK
			}
		}
		TravelGoal.Kind.NEAR -> hopBound(distanceTo(cell, horizontal = false) - goal.radius)
		TravelGoal.Kind.NEAR_COLUMN -> hopBound(distanceTo(cell, horizontal = true) - goal.radius)
	}

	/**
	 * Ticks to cover [distance] blocks: a hop's cost per hop reach, linear so that every hop towards the goal lowers
	 * the estimate (a step-shaped hop count is flat within a ring and turns the search into a breadth-first flood over
	 * all landings), inflated by [TravelPlanRequest.heuristicWeight]. Its slope stays well below the walking cost
	 * per block, so a weighted search never walks greedily instead of looking for hops.
	 */
	private fun hopBound(distance: Double): Double = if (distance <= 0.0) 0.0 else distance * hopRate

	private fun nearestVantage(cell: Long): Double {
		val x = BlockPos.getX(cell) + 0.5
		val y = BlockPos.getY(cell).toDouble()
		val z = BlockPos.getZ(cell) + 0.5
		var nearest = Double.MAX_VALUE
		for (i in vantageCells.indices) {
			val dx = vantageX[i] - x
			val dy = vantageY[i] - y
			val dz = vantageZ[i] - z
			val squared = dx * dx + dy * dy + dz * dz
			if (squared < nearest) nearest = squared
		}
		return sqrt(nearest)
	}

	/** Distance from the cell's feet to the goal block centre (or the goal point). */
	private fun goalDistance(cell: Long): Double {
		val dx = BlockPos.getX(cell) + 0.5 - goalCenterX
		val dy = BlockPos.getY(cell) - (goal.y + 0.5)
		val dz = BlockPos.getZ(cell) + 0.5 - goalCenterZ
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	private fun distanceTo(cell: Long, horizontal: Boolean): Double {
		val dx = (BlockPos.getX(cell) - goal.x).toDouble()
		val dy = if (horizontal) 0.0 else (BlockPos.getY(cell) - goal.y).toDouble()
		val dz = (BlockPos.getZ(cell) - goal.z).toDouble()
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	private fun distance(a: Long, b: Long): Double {
		val dx = (BlockPos.getX(a) - BlockPos.getX(b)).toDouble()
		val dy = (BlockPos.getY(a) - BlockPos.getY(b)).toDouble()
		val dz = (BlockPos.getZ(a) - BlockPos.getZ(b)).toDouble()
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	companion object {
		/**
		 * Factor on the heuristic's hop cost that keeps its weight against the noisy edge costs: mean hop cost with the
		 * route noise of [variation] over that at variation 0 (1 at 0, 1.06 at 0.5, 1.12 at 1).
		 */
		fun noiseCompensation(variation: Double): Double =
			(1.0 + RouteNoise.routeNoiseShare(variation) / 2.0) / (1.0 + RouteNoise.routeNoiseShare(0.0) / 2.0)

		const val STAGE_NEAR = 0
		const val STAGE_ETHER_FAN = 1
		const val STAGE_AOTV_FAN = 2
		private const val STAGE_COUNT = 3

		/**
		 * Key added when a node is re-queued for a stage: its fans run only once the cheap edges of nodes this many ticks
		 * worse have had their turn; the start's fans (the fine etherwarp fan) come sooner. Benchmark-tuned
		 * (docs/travel-planner.md).
		 */
		private val STAGE_DELAY = doubleArrayOf(0.0, 5.0, 12.0)
		private val START_STAGE_DELAY = doubleArrayOf(0.0, 1.0, 3.0)

		private val WALK_KIND = TravelStepKind.WALK.ordinal.toByte()
		private val ETHER_KIND = TravelStepKind.ETHER.ordinal.toByte()
		private val AOTV_KIND = TravelStepKind.AOTV.ordinal.toByte()
		private val STEP_KINDS = TravelStepKind.entries.toTypedArray()

		/** Max feet-to-feet distance of one etherwarp beyond its range: eye height, block extent, start offset. */
		private const val ETHER_REACH_SLACK = 5.0

		/** Max feet-to-feet distance of one instant transmission beyond its range, including the allowed fall. */
		private const val AOTV_REACH_SLACK = 8.0

		/** Feet-cell-to-goal-block-centre distance beyond range from which the final etherwarp may still connect. */
		private const val GOAL_REACH_SLACK = 3.2

		/** Eye-to-goal-centre distance beyond range at which aiming at the goal block is still worth trying. */
		private const val GOAL_AIM_SLACK = 0.9

		/** A host's direct-shot check (the Hideonleaf bot's directAim): looks this far off at the goal block must still hit it. */
		private const val DIRECT_ROBUST_BLOCKS = 0.2
		private const val DIRECT_ROBUST_MAX_DEG = 0.5f
		private const val MAX_DROP = 3
		/** Follow profile: the cells past a drop's landing its flight may carry to ([flightLands]). */
		private const val RUN_OUT_CELLS = 2
		private const val RUN_OUT_WALL = 0
		private const val RUN_OUT_LANDS = 1
		private const val RUN_OUT_FALLS = 2

		/**
		 * A node whose etherwarp rays offered this many landings casts no transmission fan (unless mana runs short):
		 * where etherwarps work, a transmission is slower (two settle ticks, 12 blocks) and rarely part of a route.
		 */
		private const val AOTV_MAX_ETHER_OFFERS = 24

		/** Chebyshev radius in which an earlier fan at most [FAN_COVER_SLACK] ticks dearer makes a node's own fan redundant. */
		private const val FAN_COVER = 1
		private const val FAN_COVER_SLACK = 2.0
		private const val MAX_NODES = 400_000
		private const val PRUNE_MIN_DISTANCE = 10.0
		/** A player steps onto collision up to this high without jumping. */
		private const val STEP_HEIGHT = 0.6

		/** Follow profile: ticks a moving run's walk costs per 45° it turns (prefers straight runs among equal ones). */
		private const val FOLLOW_TURN_TICKS = 0.25

		/** Octant (0..7, 45° each, around the compass) of a step direction, indexed by (dx + 1) * 3 + dz + 1. */
		private val OCTANT = intArrayOf(5, 6, 7, 4, 0, 0, 3, 2, 1)
		private const val PRUNE_MAX_PITCH = 65.0f
		private const val PRUNE_MIN_DOT = 0.17

		/** Instant transmissions are cast only within ±60° of the goal once it is this many ranges away. */
		private const val AOTV_TIGHT_PRUNE_RANGES = 2.0
		private const val AOTV_TIGHT_PRUNE_DOT = 0.5

		/** Longest fall accepted after a teleport; deeper drops are slow and often end somewhere unplanned. */
		private const val MAX_TELEPORT_FALL = 3
		private const val NO_SETTLE = Int.MIN_VALUE

		/** Void-gap check around transmission landings (see [TravelRays.edgeColumns]); only the void result is used. */
		private const val AOTV_EDGE_DEPTH = 6
		private const val AOTV_VOID_DEPTH = 24

		/** Ticks per block of goal distance added to the etherwarp heuristic so equal-h plateaus lean towards the goal. */
		private const val TIE_TICKS_PER_BLOCK = 0.02

		/** Within this distance of a vantage a cell counts as standing on it (the next walk or hop covers the rest). */
		private const val VANTAGE_SLACK = 1.5

		/** A fallback partial plan to the node nearest the goal must gain at least this many blocks. */
		private const val MIN_PARTIAL_GAIN = 3.0
		private const val MAX_VANTAGES = 16
		private const val MAX_VANTAGE_CHECKS = 48
		private const val MAX_VANTAGE_CANDIDATES = 800
		private const val VANTAGE_MIN_DISTANCE = 1.5
		private const val VANTAGE_STEP = 0.3

		/** Backward vantage rays from the goal's top face: elevation 3–87° in 6° rows, yaw 8°/cos(elevation) apart. */
		private val VANTAGE_RAYS: List<DoubleArray> = buildList {
			var elevation = 3.0
			while (elevation < 90.0) {
				val cos = kotlin.math.cos(Math.toRadians(elevation))
				val sin = kotlin.math.sin(Math.toRadians(elevation))
				val yawStep = (8.0 / cos).coerceAtMost(120.0)
				var yaw = 0.0
				while (yaw < 360.0) {
					val radians = Math.toRadians(yaw)
					add(doubleArrayOf(kotlin.math.cos(radians) * cos, sin, kotlin.math.sin(radians) * cos))
					yaw += yawStep
				}
				elevation += 6.0
			}
		}

		/** Landing-cache marker for a target not yet checked; NONE means checked and unsafe. */
		private const val UNCHECKED = Long.MIN_VALUE + 1
		private const val TOP_FACE = 0.999
		private const val DIRECTED_MIN_DISTANCE = 6.0
		private const val DIRECTED_OVERSHOOT = 4.0
		private const val DIRECTED_SCAN_UP = 20
		private const val DIRECTED_SCAN_DOWN = 16
		private val DIRECTED_FRACTIONS = doubleArrayOf(1.0, 0.85, 0.7, 0.55, 0.4, 0.25)

		/** Sideways offsets as a fraction of the distance along the goal direction (about ±8.5° and ±17°). */
		private val DIRECTED_LATERALS = doubleArrayOf(0.0, -0.15, 0.15, -0.3, 0.3)
		private val DIRECTIONS = arrayOf(
			intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1),
			intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1),
		)

		/** Transmission fan: yaw step, the per-search pitch nudge, and the near-vertical "hop up" ray's pitch range. */
		private const val AOTV_FAN_YAW_STEP = 22.5f
		private const val AOTV_FAN_PITCH_JITTER = 2.0f
		private const val AOTV_UP_PITCH_MIN = -89.5f
		private const val AOTV_UP_PITCH_MAX = -87.5f
		private val AOTV_FAN_PITCHES = floatArrayOf(-70.0f, -50.0f, -32.0f, -16.0f, -4.0f, 10.0f, 28.0f, 50.0f)
		private val AOTV_FAN_COLUMNS = (360.0f / AOTV_FAN_YAW_STEP).toInt()

		/** Rays in the transmission fan: the "hop up" ray and one per yaw column and pitch row. */
		@JvmField
		internal val AOTV_FAN_RAYS = 1 + AOTV_FAN_PITCHES.size * AOTV_FAN_COLUMNS
	}
}
