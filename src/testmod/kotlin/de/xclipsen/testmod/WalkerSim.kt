package de.xclipsen.testmod

import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.PickobulusHelperFeature
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.autominer.walk.CommissionWalker
import de.xclipsen.ircbridge.autominer.walk.PickobulusPolicy
import de.xclipsen.ircbridge.autominer.walk.WalkPath
import de.xclipsen.ircbridge.autominer.walk.WalkPhysics
import de.xclipsen.ircbridge.autominer.walk.WalkSearch
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.Properties
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Sim harness of the commission walker on its own (scripts/sim-walk-to-ore.sh runs the Auto Miner with it): during a
 * mining AutoTest run with `XCLIPSEN_SIM_MINER=none` and a `walker-sim.properties` in the run directory (written by
 * scripts/sim-walker.sh) it runs [CommissionWalker] for the goal families, mines at each spot with [ScriptedMiner]
 * restricted to them, throws a simulated Pickobulus ([SimPickobulus]) by the configured policy, and logs every trip with
 * the measures the walker is judged by: walked distance against an unbounded shortest path, stalls, back-offs, replans,
 * falls, detours, and the goal blocks per minute. scripts/sim-walker-report.py turns the log into a table. Client thread
 * only.
 */
object WalkerSim {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/walker")
	const val CONFIG_FILE = "walker-sim.properties"

	/** The miner found no goal block in reach this many ticks in a row: the spot is done. */
	private const val MINE_IDLE_TICKS = 8
	/** Walking without moving a block for this long is stuck beyond the walker's own recovery. */
	private const val HARD_STUCK_TICKS = 300
	/** Ticks the miner pauses for a throw (turn, right click). */
	private const val THROW_PAUSE_TICKS = 10
	private const val THROW_EVAL_INTERVAL = 5
	private const val THROW_RADIUS = 5
	private const val THROW_CANDIDATES = 160
	/** Extra ticks per ore beyond the break: the turn to the next one and the round trip. */
	private const val PER_ORE_OVERHEAD = 6.0
	/** Trips shorter than this (reference length) are not judged for detours. */
	private const val DETOUR_MIN_LENGTH = 4.0
	const val DETOUR_FACTOR = 1.5

	private class Config(
		val families: Set<String>,
		val pickobulus: String,
		val cooldownTicks: Int,
		val options: PickobulusPolicy.Options,
		val properties: Properties,
	)

	private class Blast(val impact: BlockPos, val face: Vec3, val positions: List<BlockPos>, val value: Double, val goal: Int, val blocks: Int)

	private var loaded = false
	private var config: Config? = null
	private var walker: CommissionWalker? = null
	private var running = false
	private var done = false
	private var simTick = 0

	private var walkTicks = 0
	private var searchTicks = 0
	private var mineTicks = 0
	private var noSpotTicks = 0
	private var breaksAtStart = 0
	private var mineIdle = 0
	private var pauseTicks = 0
	private var spotsDone = 0
	private var hardStuck = 0
	private var anchor: Vec3? = null
	private var anchorTick = 0

	private var readyAt = 0
	private val policy = PickobulusPolicy.State()
	private var throws = 0
	private var thrownValue = 0.0
	private var pickoGoal = 0
	private var pickoBlocks = 0
	private var holds = 0

	private var trips = 0
	private var arrived = 0
	private var stuckTrips = 0
	private var stalls = 0
	private var backOffs = 0
	private var replans = 0
	private var falls = 0
	private var offPaths = 0
	private var detours = 0
	private var judged = 0
	private var walkedTotal = 0.0
	private var refTotal = 0.0
	private var straightTotal = 0.0
	private var refLength = HashMap<Int, Double>()

	fun onEndTick(client: Minecraft) {
		if (WalkerTrips.running) return WalkerTrips.onEndTick(client)
		if (SimVideo.running) return SimVideo.onEndTick()
		if (done) return
		if (!loaded) {
			loaded = true
			config = load()
			if (config == null) {
				done = true
				return
			}
		}
		val config = config ?: return
		if (!running) {
			if (!AutoTest.forcesMouseGrab) return
			if (SimVideo.start(config.properties) || WalkerTrips.start(config.properties)) {
				done = true
				return
			}
			start(client, config)
			return
		}
		if (!AutoTest.forcesMouseGrab) {
			finish(client)
			return
		}
		tick(client, config)
	}

	private fun load(): Config? {
		val file = Path.of(CONFIG_FILE)
		if (!Files.isRegularFile(file)) return null
		val properties = Properties()
		Files.newBufferedReader(file).use(properties::load)
		val families = properties.getProperty("families", "glacite").split(',').mapNotNull { familyName(it.trim()) }.toSet()
		if (families.isEmpty()) {
			LOGGER.warn("[WalkerSim] no known goal family in {}", properties.getProperty("families"))
			return null
		}
		val defaults = PickobulusPolicy.Options()
		return Config(
			families,
			properties.getProperty("pickobulus", "rule").trim().lowercase(Locale.ROOT),
			properties.getProperty("cooldown")?.toIntOrNull()?.coerceIn(100, 2400) ?: COOLDOWN_TICKS,
			PickobulusPolicy.Options(
				minShare = properties.getProperty("minShare")?.toDoubleOrNull() ?: defaults.minShare,
				minTicks = properties.getProperty("minTicks")?.toDoubleOrNull() ?: defaults.minTicks,
				maxHoldTicks = properties.getProperty("maxHold")?.toIntOrNull() ?: defaults.maxHoldTicks,
				floorTicks = properties.getProperty("floor")?.toDoubleOrNull() ?: defaults.floorTicks,
			),
			properties,
		)
	}

	/** Commission names (and family ids) to [HypixelOres] families. */
	private fun familyName(name: String): String? = when (name.lowercase(Locale.ROOT)) {
		"glacite", "umber", "tungsten" -> name.lowercase(Locale.ROOT)
		"aquamarine" -> HypixelOres.GEMSTONE_PREFIX + "blue"
		"citrine" -> HypixelOres.GEMSTONE_PREFIX + "brown"
		"peridot" -> HypixelOres.GEMSTONE_PREFIX + "green"
		"onyx" -> HypixelOres.GEMSTONE_PREFIX + "black"
		else -> name.takeIf { it.startsWith(HypixelOres.GEMSTONE_PREFIX) }
	}

	private fun familyOf(state: BlockState): String? = HypixelOres.family(state.block, IslandType.DWARVEN_MINES, true)

	private fun strength(family: String): Int = HypixelOres.strength(if (family == "glacite") Blocks.PACKED_ICE else Blocks.AIR, family)

	private fun start(client: Minecraft, config: Config) {
		val speed = MiningBridge.miningSpeed.toDouble()
		val ticksPerOre = config.families.map { HypixelOres.miningTicks(strength(it), speed) }.average() + PER_ORE_OVERHEAD
		val walker = CommissionWalker(::familyOf) { LOGGER.info("[Walker t={}] {}", simTick, it) }
		walker.listener = ::onEvent
		this.walker = walker
		ScriptedMiner.filter = { state -> familyOf(state) in config.families }
		breaksAtStart = ScriptedMiner.breakCount
		running = true
		walker.start(CommissionWalker.Settings(config.families, ticksPerOre))
		LOGGER.info(
			"[WalkerSim] START families={} speed={} ticksPerOre={} pickobulus={} cooldown={}t minShare={} minTicks={} maxHold={}t floor={}",
			config.families, speed, fmt(ticksPerOre), config.pickobulus, config.cooldownTicks, config.options.minShare,
			config.options.minTicks, config.options.maxHoldTicks, config.options.floorTicks,
		)
	}

	private fun tick(client: Minecraft, config: Config) {
		val walker = walker ?: return
		val player = client.player ?: return
		val level = client.level ?: return
		simTick++
		walker.onFrame(player)
		walker.tick(client)
		when (walker.phase) {
			CommissionWalker.Phase.WALKING, CommissionWalker.Phase.BACKING_OFF, CommissionWalker.Phase.REPLANNING,
			CommissionWalker.Phase.WARPING -> walkTicks++
			CommissionWalker.Phase.SEARCHING -> searchTicks++
			CommissionWalker.Phase.NO_SPOT -> noSpotTicks++
			CommissionWalker.Phase.ARRIVED -> mineTicks++
			CommissionWalker.Phase.IDLE, CommissionWalker.Phase.PAUSED -> Unit
		}
		watchStuck(player, walker)
		if (walker.phase == CommissionWalker.Phase.ARRIVED) {
			mine(client, walker)
			pickobulus(client, player, level, config, walker)
		} else if (ScriptedMiner.running) {
			ScriptedMiner.stop(client)
		}
		if (simTick % 200 == 0) {
			LOGGER.info(
				"[WalkerSim t={}] goal={} picko={} throws={} | {} | miner {}",
				simTick, ScriptedMiner.breakCount - breaksAtStart, pickoGoal, throws, walker.statusLine(), ScriptedMiner.statusLine(),
			)
		}
	}

	private fun watchStuck(player: LocalPlayer, walker: CommissionWalker) {
		if (!walker.isWalking) {
			anchor = null
			return
		}
		val position = player.position()
		val last = anchor
		if (last == null || last.distanceTo(position) > 1.0) {
			anchor = position
			anchorTick = simTick
		} else if (simTick - anchorTick > HARD_STUCK_TICKS) {
			hardStuck++
			anchorTick = simTick
			LOGGER.warn("[WalkerSim t={}] HARD STUCK at {} | {}", simTick, position, walker.statusLine())
		}
	}

	private fun mine(client: Minecraft, walker: CommissionWalker) {
		if (pauseTicks > 0) {
			pauseTicks--
			if (ScriptedMiner.running) ScriptedMiner.stop(client)
			return
		}
		if (!ScriptedMiner.running) {
			ScriptedMiner.start(client)
			mineIdle = 0
		}
		ScriptedMiner.tick(client)
		if (ScriptedMiner.hasTarget) {
			mineIdle = 0
		} else if (++mineIdle >= MINE_IDLE_TICKS) {
			ScriptedMiner.stop(client)
			spotsDone++
			walker.requestSpot()
		}
	}

	// ── Pickobulus ──────────────────────────────────────────────────────

	private fun pickobulus(client: Minecraft, player: LocalPlayer, level: ClientLevel, config: Config, walker: CommissionWalker) {
		if (config.pickobulus == "off" || simTick < readyAt || pauseTicks > 0 || simTick % THROW_EVAL_INTERVAL != 0) return
		val best = bestThrow(player, level, config) ?: return
		val readyFor = simTick - readyAt
		val decision = when (config.pickobulus) {
			"always" -> if (best.goal > 0) PickobulusPolicy.Decision.THROW else PickobulusPolicy.Decision.NONE
			else -> PickobulusPolicy.decide(best.value, readyFor, config.cooldownTicks.toDouble(), policy, config.options)
		}
		if (decision != PickobulusPolicy.Decision.THROW) {
			if (decision == PickobulusPolicy.Decision.HOLD) holds++
			return
		}
		throws++
		thrownValue += best.value
		pickoGoal += best.goal
		pickoBlocks += best.blocks
		policy.observeThrow(best.value)
		readyAt = simTick + config.cooldownTicks
		pauseTicks = THROW_PAUSE_TICKS
		ScriptedMiner.stop(client)
		look(player, best.face)
		val server = client.singleplayerServer
		server?.execute { SimPickobulus.blast(server, best.impact, best.positions) }
		LOGGER.info(
			"[WalkerSim t={}] PICKOBULUS THROW at {} value={}t goal={} blocks={} readyFor={}t average={}t spot={}",
			simTick, best.impact.toShortString(), fmt(best.value), best.goal, best.blocks, readyFor, fmt(policy.average),
			walker.trip?.spot?.let(CommissionWalker::short),
		)
	}

	/** The throw with the most goal mining time among the blocks the crosshair can hit near the player. */
	private fun bestThrow(player: LocalPlayer, level: ClientLevel, config: Config): Blast? {
		val start = PickobulusHelperFeature.throwStart(player)
		val origin = BlockPos.containing(start)
		val speed = MiningBridge.miningSpeed.toDouble()
		val candidates = ArrayList<Pair<BlockPos, Double>>()
		for (pos in BlockPos.betweenClosed(origin.offset(-THROW_RADIUS, -THROW_RADIUS, -THROW_RADIUS), origin.offset(THROW_RADIUS, THROW_RADIUS, THROW_RADIUS))) {
			val state = level.getBlockState(pos)
			if (state.isAir || state.`is`(Blocks.BEDROCK)) continue
			if (Direction.entries.none { level.getBlockState(pos.relative(it)).isAir }) continue
			candidates += pos.immutable() to start.distanceToSqr(Vec3.atCenterOf(pos))
		}
		candidates.sortBy { it.second }
		var best: Blast? = null
		val blast = LinkedHashSet<BlockPos>()
		var tried = 0
		for ((pos, _) in candidates) {
			if (tried >= THROW_CANDIDATES) break
			val face = visibleFace(player, level, start, pos) ?: continue
			tried++
			PickobulusHelperFeature.calculate(level::getBlockState, pos, blast)
			val strengths = ArrayList<Int>()
			val goal = ArrayList<Boolean>()
			for (target in blast) {
				val block = level.getBlockState(target).block
				val family = MiningOreRules.mineableFamily(block, target.z) ?: continue
				strengths += HypixelOres.strength(block, family)
				goal += family in config.families
			}
			if (strengths.isEmpty()) continue
			val value = PickobulusPolicy.blastValue(strengths.toIntArray(), goal.toBooleanArray(), speed)
			if (best == null || value > best.value) best = Blast(pos, face, blast.toList(), value, goal.count { it }, strengths.size)
		}
		return best
	}

	/** A face centre of [pos] the throw ray from [start] hits first, or null. */
	private fun visibleFace(player: LocalPlayer, level: ClientLevel, start: Vec3, pos: BlockPos): Vec3? {
		val center = Vec3.atCenterOf(pos)
		for (direction in Direction.entries) {
			if (!level.getBlockState(pos.relative(direction)).isAir) continue
			val normal = Vec3(direction.stepX.toDouble(), direction.stepY.toDouble(), direction.stepZ.toDouble())
			val point = center.add(normal.scale(0.45))
			if (start.subtract(point).dot(normal) <= 0.0) continue
			val hit = level.clip(ClipContext(start, point.add(normal.scale(-0.1)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
			if (hit.type == HitResult.Type.BLOCK && hit.blockPos == pos) return point
		}
		return null
	}

	private fun look(player: LocalPlayer, point: Vec3) {
		val delta = point.subtract(player.eyePosition)
		val horizontal = sqrt(delta.x * delta.x + delta.z * delta.z)
		player.yRot = Math.toDegrees(atan2(delta.z, delta.x)).toFloat() - 90f
		player.xRot = (-Math.toDegrees(atan2(delta.y, horizontal))).toFloat()
		player.yRotO = player.yRot
		player.xRotO = player.xRot
	}

	// ── Trips ───────────────────────────────────────────────────────────

	private fun onEvent(event: CommissionWalker.Event) {
		val trip = event.trip
		when (event.kind) {
			"TRIP" -> if (trip != null && event.detail == "start") tripStarted(trip) else if (trip != null) tripEnded(trip, event.detail)
			else -> LOGGER.info("[WalkerSim t={}] EVENT {} trip={} {}", simTick, event.kind, trip?.id, event.detail)
		}
	}

	private fun tripStarted(trip: CommissionWalker.Trip) {
		trips++
		val level = Minecraft.getInstance().level ?: return
		val cells = EtherwarpRays.levelCells(level)
		// The reference: an unbounded shortest walk from the same cell to the same spot.
		val reference = WalkSearch(cells, trip.from, trip.spot, maxNodes = 400_000, physics = walker?.physics ?: WalkPhysics.VANILLA)
		reference.runAll()
		val refPath = if (reference.found) reference.partialPath()?.let { WalkPath.smooth(cells, it) } else null
		val ref = refPath?.length ?: Double.NaN
		refLength[trip.id] = ref
		val straight = horizontal(trip.from, trip.spot)
		LOGGER.info(
			"[WalkerSim t={}] TRIP #{} start {} -> {} ores={} rate={}/min planned={} ({}) ref={} ({}) straight={} jumps={} drops={}",
			simTick, trip.id, CommissionWalker.short(trip.from), CommissionWalker.short(trip.spot), trip.choice?.ores,
			fmt((trip.choice?.rate ?: 0.0) * 1200), fmt(trip.plannedLength), fmt(trip.plannedCost), fmt(ref),
			fmt(if (reference.found) reference.costOf(trip.spot) else Double.NaN), fmt(straight), trip.path.jumps, trip.path.drops,
		)
	}

	private fun tripEnded(trip: CommissionWalker.Trip, detail: String) {
		if (trip.outcome == "here") {
			LOGGER.info("[WalkerSim t={}] TRIP #{} end here", simTick, trip.id)
			return
		}
		if (trip.outcome == "arrived") arrived++
		if (trip.outcome == "stuck" || trip.outcome == "gave up") stuckTrips++
		stalls += trip.stalls
		backOffs += trip.backOffs
		replans += trip.replans
		falls += trip.falls
		offPaths += trip.offPaths
		val ref = refLength.remove(trip.id) ?: Double.NaN
		var detour = false
		if (trip.outcome == "arrived" && !ref.isNaN() && ref >= DETOUR_MIN_LENGTH) {
			judged++
			walkedTotal += trip.walked
			refTotal += ref
			straightTotal += horizontal(trip.from, trip.spot)
			detour = trip.walked > ref * DETOUR_FACTOR
			if (detour) detours++
		}
		LOGGER.info(
			"[WalkerSim t={}] TRIP #{} end {} ticks={} walked={} planned={} ref={} stalls={} backoffs={} replans={} falls={} offpaths={} detour={} ({})",
			simTick, trip.id, trip.outcome, trip.endTick - trip.startTick, fmt(trip.walked), fmt(trip.plannedLength), fmt(ref),
			trip.stalls, trip.backOffs, trip.replans, trip.falls, trip.offPaths, detour, detail,
		)
	}

	private fun finish(client: Minecraft) {
		val walker = walker
		running = false
		done = true
		walker?.stop()
		ScriptedMiner.stop(client)
		ScriptedMiner.filter = null
		val minutes = simTick / 1200.0
		val goal = ScriptedMiner.breakCount - breaksAtStart
		val total = (goal + pickoGoal).toDouble()
		LOGGER.info(
			"[WalkerSim] RUN minutes={} goalMined={} pickoGoal={} goalPerMin={} walk={}% search={}% noSpot={}% mine={}% trips={} arrived={} stuck={} " +
				"spotsDone={} stalls={} backoffs={} replans={} falls={} offpaths={} hardStuck={} judged={} detours={} walkedPerRef={} refPerStraight={} " +
				"throws={} avgThrow={}t pickoBlocks={} holds={}",
			fmt(minutes), goal, pickoGoal, fmt(if (minutes > 0) total / minutes else 0.0), pct(walkTicks), pct(searchTicks), pct(noSpotTicks), pct(mineTicks),
			trips, arrived, stuckTrips, spotsDone, stalls, backOffs, replans, falls, offPaths, hardStuck, judged, detours,
			fmt(if (refTotal > 0) walkedTotal / refTotal else Double.NaN), fmt(if (straightTotal > 0) refTotal / straightTotal else Double.NaN),
			throws, fmt(if (throws > 0) thrownValue / throws else 0.0), pickoBlocks, holds,
		)
		walker?.let { LOGGER.info("[WalkerSim] RUN walker {}", it.statusLine()) }
	}

	private fun pct(ticks: Int): String = fmt(if (simTick > 0) ticks * 100.0 / simTick else 0.0)

	private fun horizontal(a: Long, b: Long): Double {
		val dx = (BlockPos.getX(b) - BlockPos.getX(a)).toDouble()
		val dz = (BlockPos.getZ(b) - BlockPos.getZ(a)).toDouble()
		return sqrt(dx * dx + dz * dz)
	}

	private fun fmt(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

	/** Pickobulus cooldown of la's trace (2026-12-19: 35.5 to 36 s from use to ready). */
	private const val COOLDOWN_TICKS = 720
}
