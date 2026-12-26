package de.xclipsen.ircbridge.divan

import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.Autostep
import de.xclipsen.ircbridge.automation.travel.EtherwarpHops
import de.xclipsen.ircbridge.automation.travel.EtherwarpStep
import de.xclipsen.ircbridge.automation.travel.TravelKeys
import de.xclipsen.ircbridge.automation.travel.TravelRays
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkFollower
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.automation.travel.WalkPath
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import de.xclipsen.ircbridge.automation.travel.WalkSteering
import de.xclipsen.ircbridge.hideonleaf.HideonleafWalkLook
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * The Divan Treasure Macro's way to a feet cell ([start]): an etherwarp straight onto it when its floor block is in sight
 * and range, else a walk ([WalkSearch] in slices over the loaded world, [WalkFollower] and [WalkSteering] on [WalkKeys] and [HumanRotation])
 * with etherwarp hops along the path ([EtherwarpHops]) and a check for the direct warp every [HOP_CHECK_TICKS]. A goal
 * in chunks the client has not loaded yet is reached leg by leg: each plan walks to the loaded cell nearest it.
 * Hypixel turning a warp down for want of mana waits [MANA_WAIT_TICKS] and tries again; other refusals skip that target.
 * Stalls back off once, then plan around the stalled step; a teleport the warp did not make is [surprise]. Only real
 * keys and the shared [EtherwarpStep]; client thread.
 */
internal class DivanTravel(private val log: (String) -> Unit) {
	enum class Status { RUNNING, ARRIVED, FAILED }

	private enum class Phase { IDLE, SEARCH, WALK, BACK_OFF, WARP, MANA_WAIT }

	private var phase = Phase.IDLE
	private var goal = EtherwarpRays.NONE
	private var radius = 1.0
	private var ticks = 0L
	private var phaseTicks = 0
	private val step = EtherwarpStep(log)
	private var warpTarget = EtherwarpRays.NONE
	private var search: WalkSearch? = null
	private var follower: WalkFollower? = null
	private val banned = LongOpenHashSet()
	private val badTargets = LongOpenHashSet()
	private var bestProgress = 0.0
	private var stallTicks = 0
	private var stalls = 0
	private var replans = 0
	private var warpFails = 0
	private var manaWaits = 0
	private var noStandTicks = 0
	private var nextHopCheck = 0L
	private var aimYaw = Float.NaN
	private var aimPitch = Float.NaN
	private var cells: WarpCells = UNKNOWN_CELLS
	private val steering = WalkSteering(WarpCells { x, y, z -> cells.info(x, y, z) })
	private val body = WalkSteering.Body()
	/** The Autostep talisman through every sneak, and the body the way is planned with. */
	private val autostep = Autostep.Tracker()
	private var physics = WalkPhysics.VANILLA
	/** Height of the last ground under the feet. */
	private var groundY = 0.0

	/** Why the last trip failed ([Status.FAILED]). */
	var failure = ""
		private set

	/** The failed trip ended in a teleport the warp did not make (a failsafe for the caller). */
	var surprise = false
		private set

	/** An etherwarp is under way: sneak, the AOTV and its click belong to the step. */
	val isWarping: Boolean get() = phase == Phase.WARP

	/** Waiting for mana after Hypixel turned a warp down. */
	val isWaitingForMana: Boolean get() = phase == Phase.MANA_WAIT

	val isActive: Boolean get() = phase != Phase.IDLE

	/** Tick of the last etherwarp click (the caller's own-move window), or -1. */
	val lastClickTick: Long get() = step.clickTick

	/** Starts a trip to feet cell [goal]; it arrives once the feet stand within [radius] blocks of its middle. */
	fun start(goal: Long, radius: Double) {
		stop()
		this.goal = goal
		this.radius = radius
		ticks = 0
		banned.clear()
		badTargets.clear()
		stalls = 0
		replans = 0
		warpFails = 0
		manaWaits = 0
		noStandTicks = 0
		failure = ""
		surprise = false
		WalkKeys.activate()
		setPhase(Phase.SEARCH)
		search = null
	}

	/** Lets go of the keys, sneak and the camera. */
	fun stop() {
		if (phase == Phase.IDLE) return
		step.finish()
		WalkKeys.deactivate()
		HumanRotation.clear()
		search = null
		follower = null
		setPhase(Phase.IDLE)
	}

	fun onMessage(text: String) {
		if (phase == Phase.WARP) step.onMessage(text)
	}

	fun tick(client: Minecraft, slot: Int, range: Double): Status {
		if (phase == Phase.IDLE) return Status.FAILED
		val player = client.player ?: return fail("no player")
		val level = client.level ?: return fail("no world")
		ticks++
		phaseTicks++
		cells = EtherwarpRays.levelCells(level)
		if (player.onGround()) groundY = player.y
		autostep.sample(player.maxUpStep().toDouble(), player.lastSentInput.shift())
		physics = WalkPhysics.read(player, autostep.planned(player.maxUpStep().toDouble())).withDrops(WalkPhysics.SHORT_DROP)
		if (phase != Phase.WARP && arrived(player)) return arrive("arrived")
		if (phase == Phase.WALK && follower?.physics?.let(physics::movesDiffer) == true) return replan("attributes changed", setback = false)
		return when (phase) {
			Phase.IDLE -> Status.FAILED
			Phase.SEARCH -> tickSearch(player, slot, range)
			Phase.WALK -> tickWalk(player, slot, range)
			Phase.BACK_OFF -> tickBackOff(player)
			Phase.WARP -> tickWarp(client, player)
			Phase.MANA_WAIT -> {
				WalkKeys.release()
				if (phaseTicks >= MANA_WAIT_TICKS) setPhase(Phase.SEARCH)
				Status.RUNNING
			}
		}
	}

	private fun tickSearch(player: LocalPlayer, slot: Int, range: Double): Status {
		WalkKeys.release()
		val planner = search ?: run {
			if (player.onGround() && tryDirectWarp(player, slot, range)) return Status.RUNNING
			val start = standingCell(player)
			if (start == null) {
				if (++noStandTicks > MAX_NO_STAND_TICKS) return fail("no walkable cell under the feet")
				return Status.RUNNING
			}
			noStandTicks = 0
			WalkSearch(cells, start, goal, maxNodes = SEARCH_NODES, bannedEdges = banned, physics = physics).also { search = it }
		}
		if (planner.run(SEARCH_SLICE) == WalkSearch.Status.RUNNING) return Status.RUNNING
		search = null
		val raw = planner.partialPath()?.takeIf { it.cells.size > 1 } ?: return fail("no path from ${short(planner.start)} to ${short(goal)}")
		val path = WalkPath.smooth(cells, raw)
		follower = WalkFollower(cells, path, physics = planner.physics)
		bestProgress = 0.0
		stallTicks = 0
		aimYaw = Float.NaN
		nextHopCheck = ticks
		log("WALK ${path.cells.size} cells, ${AutomationDebug.d2(path.length)} blocks${if (planner.found) "" else " (towards ${short(goal)})"}")
		setPhase(Phase.WALK)
		return Status.RUNNING
	}

	private fun tickWalk(player: LocalPlayer, slot: Int, range: Double): Status {
		val follower = follower ?: return replan("no path")
		val motion = player.deltaMovement
		val friction = frictionUnder(player)
		val steer = follower.update(player.x, player.y, player.z, motion.x, motion.z, player.onGround(), friction)
		// The end of a leg towards an unloaded goal: plan the next one from here.
		if (steer.arrived) return replan("leg done", setback = false)
		if (steer.offPath > OFF_PATH && player.onGround()) return replan("off the path by ${AutomationDebug.d2(steer.offPath)}")
		if (steer.progress > bestProgress + PROGRESS_STEP) {
			bestProgress = steer.progress
			stallTicks = 0
		} else if (!steering.waits && ++stallTicks > STALL_TICKS) { // Feet that stand for the camera do not stall.
			if (++stalls > MAX_STALLS) return fail("stuck at ${AutomationDebug.xyz(player.x, player.y, player.z)}")
			banStalledStep(player, follower.path, steer.segment)
			log("STALL $stalls at ${AutomationDebug.xyz(player.x, player.y, player.z)}: backing off")
			setPhase(Phase.BACK_OFF)
			return Status.RUNNING
		}
		if (ticks >= nextHopCheck && player.onGround()) {
			nextHopCheck = ticks + HOP_CHECK_TICKS
			if (slot >= 0 && (tryDirectWarp(player, slot, range) || tryHop(player, follower, slot, range))) return Status.RUNNING
		}
		steerCamera(player, steer)
		steerKeys(player, steer, friction)
		return Status.RUNNING
	}

	/** A few ticks away from where the feet were heading, then a new plan around the stalled step. */
	private fun tickBackOff(player: LocalPlayer): Status {
		val follower = follower ?: return replan("backed off")
		WalkKeys.release()
		if (phaseTicks <= BACK_OFF_TICKS) {
			val steer = follower.update(player.x, player.y, player.z, 0.0, 0.0, player.onGround())
			val dx = player.x - steer.targetX
			val dz = player.z - steer.targetZ
			val distance = sqrt(dx * dx + dz * dz)
			if (distance > 0.05) setKeys(TravelKeys.keyAxes(player.yRot, dx, dz, distance * TravelKeys.KEY_DEADZONE))
			return Status.RUNNING
		}
		if (!player.onGround() && phaseTicks < BACK_OFF_TICKS * 3) return Status.RUNNING
		return replan("backed off")
	}

	private fun tickWarp(client: Minecraft, player: LocalPlayer): Status {
		WalkKeys.release()
		return when (val result = step.tick(client)) {
			EtherwarpStep.Result.Running -> Status.RUNNING
			is EtherwarpStep.Result.Landed -> {
				step.finish()
				log("LANDED after ${result.ticks}t at ${AutomationDebug.xyz(player.x, player.y, player.z)}")
				if (arrived(player)) return arrive("warped there")
				replan("landed", setback = false)
			}
			is EtherwarpStep.Result.Failed -> {
				step.finish()
				if (result.surprise) {
					surprise = true
					return fail(result.reason)
				}
				if (result.noMana) {
					if (++manaWaits > MAX_MANA_WAITS) return fail("no mana for ${MAX_MANA_WAITS * MANA_WAIT_TICKS / 20} s")
					log("NO MANA: waiting ${MANA_WAIT_TICKS / 20} s")
					search = null
					setPhase(Phase.MANA_WAIT)
					return Status.RUNNING
				}
				badTargets.add(warpTarget)
				if (++warpFails > MAX_WARP_FAILS) return fail("too many failed warps (${result.reason})")
				replan("warp failed: ${result.reason}")
			}
		}
	}

	/** The etherwarp straight onto the goal's floor block, when it is in range and a robust ray reaches it. */
	private fun tryDirectWarp(player: LocalPlayer, slot: Int, range: Double): Boolean {
		if (slot < 0) return false
		val target = EtherwarpHops.floorTarget(cells, goal)
		if (target == EtherwarpRays.NONE || badTargets.contains(target)) return false
		val eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
		val dx = BlockPos.getX(target) + 0.5 - player.x
		val dy = BlockPos.getY(target) + 0.5 - eyeY
		val dz = BlockPos.getZ(target) + 0.5 - player.z
		if (dx * dx + dy * dy + dz * dz > range * range) return false
		val aim = EtherwarpRays.aimAt(cells, player.x, eyeY, player.z, target, range) ?: return false
		if (!EtherwarpRays.hitsRobustly(cells, player.x, eyeY, player.z, aim[0], aim[1], target, range)) return false
		beginWarp(slot, target, EtherwarpRays.etherwarpLanding(cells, target), range, "WARP onto the goal ${short(goal)}")
		return true
	}

	/** A hop onto the path cell furthest along that saves at least [HOP_MIN_BLOCKS] of walking. */
	private fun tryHop(player: LocalPlayer, follower: WalkFollower, slot: Int, range: Double): Boolean {
		val path = follower.path
		if (path.waypoints.size < 2) return false
		val segment = follower.segment.coerceIn(1, path.waypoints.size - 1)
		if (path.segmentKind(segment) != WalkCells.WALK) return false
		val from = EtherwarpHops.nearestIndex(path, player.x, player.z, path.waypoints[segment - 1], path.waypoints[segment])
		val hop = EtherwarpHops.find(
			cells, player.x, player.y + EtherwarpRays.SNEAK_EYE_HEIGHT, player.z, path, from, range, HOP_MIN_BLOCKS,
			skip = { badTargets.contains(it) },
		) ?: return false
		beginWarp(slot, hop.target, hop.landing, range, "HOP onto ${short(hop.target)} saves ${AutomationDebug.d2(hop.saved)} blocks")
		return true
	}

	private fun beginWarp(slot: Int, target: Long, landing: Long, range: Double, line: String) {
		WalkKeys.release()
		HumanRotation.clear()
		warpTarget = target
		log(line)
		step.begin(slot, target, landing, range)
		setPhase(Phase.WARP)
	}

	/** A new plan from where the feet are; a [setback] (off the path, a stall, a failed warp) counts towards [MAX_PLANS]. */
	private fun replan(reason: String, setback: Boolean = true): Status {
		if (setback && ++replans > MAX_PLANS) return fail("too many new plans without arriving ($reason)")
		log("REPLAN ($reason)")
		follower = null
		search = null
		WalkKeys.release()
		setPhase(Phase.SEARCH)
		return Status.RUNNING
	}

	private fun arrived(player: LocalPlayer): Boolean {
		if (!player.onGround()) return false
		val dx = BlockPos.getX(goal) + 0.5 - player.x
		val dz = BlockPos.getZ(goal) + 0.5 - player.z
		return dx * dx + dz * dz <= radius * radius && abs(player.y - BlockPos.getY(goal)) < ARRIVE_Y_TOLERANCE
	}

	private fun arrive(reason: String): Status {
		log("ARRIVED at ${short(goal)} ($reason)")
		stop()
		return Status.ARRIVED
	}

	private fun fail(reason: String): Status {
		failure = reason
		log("TRAVEL FAILED: $reason")
		stop()
		return Status.FAILED
	}

	private fun steerCamera(player: LocalPlayer, steer: WalkFollower.Steer) {
		val dx = steer.lookX - player.x
		val dz = steer.lookZ - player.z
		val horizontal = sqrt(dx * dx + dz * dz)
		if (horizontal < 0.5) return
		val yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
		val eyeY = player.y + player.eyeHeight
		val pitch = Math.toDegrees(atan2(eyeY - (steer.lookY + LOOK_POINT_HEIGHT), horizontal)).toFloat()
			.coerceIn(HideonleafWalkLook.MIN_PITCH, HideonleafWalkLook.MAX_PITCH)
		if (aimYaw.isNaN() || abs(Mth.wrapDegrees(yaw - aimYaw)) > REAIM_DEGREES || abs(pitch - aimPitch) > REAIM_DEGREES || !HumanRotation.isActive) {
			aimYaw = yaw
			aimPitch = pitch
			HumanRotation.setTarget(player, yaw, pitch, track = true, slack = HumanRotation.WALK_SLACK)
		}
	}

	private fun steerKeys(player: LocalPlayer, steer: WalkFollower.Steer, friction: Double) {
		body.read(player, physics, friction, (groundY - player.y).coerceAtLeast(0.0), HumanRotation.yawSpeed, aimYaw)
		steering.update(steer, body)
		setKeys(intArrayOf(steering.forward, steering.left))
		AutomationInput.sneak = steering.sneak
		WalkKeys.sprint = steering.sprint
		WalkKeys.jump = steering.jump ||
			(!steering.sneak && !steering.waits && player.horizontalCollision && player.onGround() && stallTicks > BUMP_JUMP_TICKS && !body.waitsForAutostep)
	}

	private fun setKeys(keys: IntArray) {
		WalkKeys.forward = keys[0] > 0
		WalkKeys.back = keys[0] < 0
		WalkKeys.left = keys[1] > 0
		WalkKeys.right = keys[1] < 0
	}

	/** Bans the grid step the feet stalled on, so the next plan goes around it. */
	private fun banStalledStep(player: LocalPlayer, path: WalkPath, segment: Int) {
		val from = path.waypoints[(segment - 1).coerceAtLeast(0)]
		val to = path.waypoints[segment.coerceAtMost(path.waypoints.size - 1)]
		val nearest = EtherwarpHops.nearestIndex(path, player.x, player.z, from, to)
		val next = (nearest + 1).coerceAtMost(path.cells.size - 1)
		if (next == nearest) return
		banned.add(WalkSearch.edgeKey(path.cells[nearest], path.cells[next]))
		val feet = standingCell(player)
		if (feet != null && feet != path.cells[next]) banned.add(WalkSearch.edgeKey(feet, path.cells[next]))
	}

	/** The standing cell under the feet; on an edge, the standable column the body overlaps nearest the feet. */
	private fun standingCell(player: LocalPlayer): Long? {
		val feet = TravelRays.feetCell(cells, player.x, player.y, player.z)
		if (WalkCells.standable(cells, feet)) return feet
		val y = BlockPos.getY(feet)
		var best: Long? = null
		var bestDistance = Double.MAX_VALUE
		for (cx in floor(player.x - WalkCells.BODY_HALF_WIDTH).toInt()..floor(player.x + WalkCells.BODY_HALF_WIDTH).toInt()) {
			for (cz in floor(player.z - WalkCells.BODY_HALF_WIDTH).toInt()..floor(player.z + WalkCells.BODY_HALF_WIDTH).toInt()) {
				for (cy in y - 1..y) {
					if (!WalkCells.standable(cells, cx, cy, cz)) continue
					val distance = (cx + 0.5 - player.x) * (cx + 0.5 - player.x) + (cz + 0.5 - player.z) * (cz + 0.5 - player.z)
					if (distance < bestDistance) {
						bestDistance = distance
						best = BlockPos.asLong(cx, cy, cz)
					}
				}
			}
		}
		return best
	}

	private fun frictionUnder(player: LocalPlayer): Double =
		player.level().getBlockState(player.blockPosBelowThatAffectsMyMovement).block.friction.toDouble()

	private fun setPhase(next: Phase) {
		// The sneak that held the feet at an edge; a warp holds its own.
		if (phase == Phase.WALK && next != Phase.WARP) AutomationInput.sneak = false
		phase = next
		phaseTicks = 0
	}

	fun statusLine(): String =
		"phase=$phase goal=${if (goal == EtherwarpRays.NONE) "-" else short(goal)} plans=$replans stalls=$stalls warpFails=$warpFails " +
			"bad=${badTargets.size} failure=${failure.ifEmpty { "-" }}${if (phase == Phase.WARP) " warp(${step.statusLine()})" else ""}"

	companion object {
		fun short(cell: Long): String = "${BlockPos.getX(cell)},${BlockPos.getY(cell)},${BlockPos.getZ(cell)}"

		private val UNKNOWN_CELLS = WarpCells { _, _, _ -> de.xclipsen.ircbridge.automation.WarpBlocks.UNKNOWN_INFO }
		private const val SEARCH_NODES = 40_000
		private const val SEARCH_SLICE = 3_000
		private const val MAX_PLANS = 20
		private const val MAX_NO_STAND_TICKS = 60
		private const val STALL_TICKS = 25
		private const val MAX_STALLS = 4
		private const val PROGRESS_STEP = 0.15
		private const val BACK_OFF_TICKS = 6
		private const val BUMP_JUMP_TICKS = 6
		private const val OFF_PATH = 1.8
		private const val HOP_CHECK_TICKS = 10L
		private const val HOP_MIN_BLOCKS = 8.0
		private const val MAX_WARP_FAILS = 6
		/** Hypixel refills mana over seconds; a refused warp waits this long before the next try. */
		const val MANA_WAIT_TICKS = 60
		/** About a minute of mana waits in one trip before it fails. */
		const val MAX_MANA_WAITS = 20
		private const val ARRIVE_Y_TOLERANCE = 1.0
		private const val REAIM_DEGREES = 2.5f
		private const val LOOK_POINT_HEIGHT = 0.1
	}
}
