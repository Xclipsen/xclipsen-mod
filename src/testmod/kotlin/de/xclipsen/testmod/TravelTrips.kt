package de.xclipsen.testmod

import com.google.gson.JsonParser
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.automation.HumanRotation
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Locale
import java.util.concurrent.CompletableFuture
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Drives the fixed trips of [TripList] in the running travel world (scripts/sim-travel.sh): for each one it sets the player
 * profile and the trip's disturbances, puts the player at the start, lets the mod's walker ([TripWalker]) travel to the goal
 * and logs every tick, warp and fall. Around the trip [TripReference] says how fast a body could have been: the whole way
 * on foot before it, the parts between the warps the walker took after it. scripts/sim-travel-report.py judges the log.
 * Environment: `XCLIPSEN_TRIP_PROFILE` (P1; several, comma-separated, run one after the other), `XCLIPSEN_TRIP_TRIPS` (all), `XCLIPSEN_TRIP_REPEATS` (1), `XCLIPSEN_TRIP_SEED` (1),
 * `XCLIPSEN_TRIP_SET` (more sim settings, key=value,...). Client thread only.
 */
object TravelTrips {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/trips")

	/** Ticks the player stands at the start before the trip begins, and the longest wait for the chunks around it. */
	private const val STAND_TICKS = 40
	private const val SETTLE_LIMIT = 600
	private const val START_REACHED = 1.5
	private const val START_CHUNKS = 4
	private const val COAST_TICKS = 20
	private const val FRAME_MS = 15L
	private const val STILL = 0.03
	private const val LIMIT_FACTOR = 4.0
	private const val LIMIT_EXTRA = 300
	private const val LIMIT_MAX = 2400
	private const val DEEP_FALL = 2.0
	private const val DANGER_RADIUS = 3
	private const val MAX_REPEATS = 20

	private enum class Step { SETUP, SETTLE, TRAVEL, STAND, COAST, RESULT, DONE }

	private class Run(val profile: String, val trip: TravelTrip, val number: Int) {
		val id = "${trip.id}#$number"
	}

	/** One warp click: where the feet were, what they had done before it, and what came of it. */
	private class Warp(val number: Int, val clickTick: Long, val still: Int, val sneaking: Boolean, val launch: Vec3) {
		var landTick = -1L
		var landing: Vec3? = null
	}

	private var step = Step.DONE
	private var stepTicks = 0
	private var runs: List<Run> = emptyList()
	private var pads: List<TravelPad> = emptyList()
	/** Whether this trip has touched one of the [pads]. */
	private var thrown = false
	private var index = 0
	/** Logs the start of a profile's trips. */
	private var announce: (String) -> Unit = {}
	private var profile = ""
	private var seed = 1
	private var extraSettings: List<Pair<String, String>> = emptyList()
	private val walker = TripWalker { line -> LOGGER.info("[Trips t={}] {}", now(), line) }

	private var stand: TripStand? = null
	private var setup: CompletableFuture<Double>? = null
	private var result: CompletableFuture<Void>? = null
	private var limit = 0
	private var standing = 0
	private var outcome = ""
	private var walked = 0.0
	private var still = 0
	private val warps = ArrayList<Warp>()
	/** The walker's last warp click when the trip began; it belongs to the trip before. */
	private var oldClick = -1L
	private var droppedClicks = 0
	private var serverPositions = 0
	private var lagBacks = 0
	private var landings = 0
	/** How often the server's own movement check (vanilla's "moved wrongly") put the player back. */
	private var setBacks = 0
	private var last: Vec3? = null
	private var lastGround = Vec3.ZERO
	private var wasOnGround = true

	val running: Boolean get() = step != Step.DONE

	/** Every trip is over: the run may end early. */
	var finished = false
		private set

	/**
	 * From the first trip until the client closes: a frame after minutes without one crashes the software renderer. With pictures
	 * (`XCLIPSEN_SIM_RENDER=1`) every frame is drawn.
	 */
	val drawsNothing: Boolean get() = (running || finished) && !AutoTest.RENDER_WORLD

	fun register() {
		// Hypixel's word on a warp reaches the walker as in the modules that use it.
		ClientReceiveMessageEvents.GAME.register { message, _ -> if (step == Step.TRAVEL) walker.onMessage(message.string) }
	}

	fun start(island: TravelIsland) {
		val profiles = env("PROFILE", "p1").lowercase(Locale.ROOT).split(',').map(String::trim).filter(String::isNotEmpty)
		seed = env("SEED", "1").toIntOrNull() ?: 1
		extraSettings = env("SET", "").split(',').filter { '=' in it }.map { entry -> entry.split('=', limit = 2).let { it[0].trim() to it[1].trim() } }
		val repeats = (env("REPEATS", "1").toIntOrNull() ?: 1).coerceIn(1, MAX_REPEATS)
		val trips = TripList.select(island.trips, env("TRIPS", "").split(',', ' ').filter(String::isNotEmpty))
		val unknown = profiles.filter { SimSettings.preset(it) == null }
		if (unknown.isNotEmpty()) LOGGER.error("[Trips] there is no profile {}", unknown)
		runs = (profiles - unknown.toSet()).flatMap { name -> (1..repeats).flatMap { number -> trips.map { Run(name, it, number) } } }
		pads = island.pads
		index = 0
		profile = ""
		announce = { name -> LOGGER.info("[Trips] START island={} profile={} seed={} repeats={} trips={}", island.name, name, seed, repeats, trips.joinToString(",") { it.id }) }
		if (runs.isEmpty()) return finish()
		setStep(Step.SETUP)
		SimClock.begin()
	}

	/** Instead of each frame, or before it ([de.xclipsen.testmod.mixin.MinecraftRenderFrameMixin]): the smooth camera at about 60 fps. */
	fun onFrame() {
		if (!running && !finished) return
		val client = Minecraft.getInstance()
		if (SimClock.running) SimClock.frame(client) else Thread.sleep(FRAME_MS)
		val player = client.player ?: return
		if (step == Step.TRAVEL || step == Step.STAND) walker.onFrame(player)
		// On its stand the camera is the module's, not the walker's.
		if (step == Step.STAND && walker.outcome != null) HumanRotation.onFrame(player)
	}

	/** From the packet mixin: the server moved the player (a landing, a lag back). */
	fun onServerPosition() {
		serverPositions++
	}

	fun tick(client: Minecraft) {
		if (!running) return
		val player = client.player ?: return
		stepTicks++
		val run = runs[index]
		when (step) {
			Step.SETUP -> {
				if (run.profile != profile) {
					profile = run.profile
					announce(profile)
				}
				if (stepTicks == 1) setup = onServer(client) { server, target -> prepare(server, target, run) }
				val ready = setup ?: return
				if (!ready.isDone) return
				if (ready.isCompletedExceptionally) {
					LOGGER.error("[Trips] trip {} cannot be set up", run.id, runCatching { ready.join() }.exceptionOrNull())
					return next()
				}
				limit = ((ready.join() * LIMIT_FACTOR).toInt() + LIMIT_EXTRA).coerceAtMost(LIMIT_MAX)
				setStep(Step.SETTLE)
			}
			Step.SETTLE -> settle(client, player, run)
			Step.TRAVEL -> {
				walker.tick(client)
				trace(player, run)
				if (step != Step.TRAVEL) return
				val end = walker.outcome ?: if (stepTicks >= limit) "timeout" else null
				if (end != null) end(client, run, end)
			}
			Step.STAND -> {
				walker.tick(client)
				trace(player, run)
				if (stand?.tick(client, player, walker.outcome == "arrived") != false) rest()
			}
			Step.COAST -> {
				trace(player, run)
				if (stepTicks >= COAST_TICKS || still >= 2) conclude(client, player, run)
			}
			Step.RESULT -> {
				val open = result
				if (open != null && !open.isDone) return
				if (open?.isCompletedExceptionally == true) LOGGER.error("[Trips] trip {} has no result", run.id, runCatching { open.join() }.exceptionOrNull())
				next()
			}
			Step.DONE -> Unit
		}
	}

	// ── Before the trip ─────────────────────────────────────────────────

	/** Server thread: profile, disturbances, teleport to the start; the answer is the best time on foot (or as the crow flies). */
	private fun prepare(server: MinecraftServer, player: ServerPlayer, run: Run): Double {
		val trip = run.trip
		SimSettings.applyPreset(checkNotNull(SimSettings.preset(run.profile)))
		(listOf("travelSeed" to seed.toString()) + trip.settings + extraSettings).forEach { (key, value) ->
			val setting = requireNotNull(SimSettings.byKey(key)) { "there is no sim setting '$key'" }
			require(setting.load(JsonParser.parseString(value))) { "$key cannot be $value" }
		}
		SimSettings.applyLive(server)
		SkyblockItems.giveKit(player)
		if (trip.stand != null) TripStand.giveRod(player)
		AotvSimulation.teleport(player, Vec3.atBottomCenterOf(trip.start))
		val began = System.nanoTime()
		val reference = reference(server)
		val best = reference.way(trip.start, trip.goal)
		LOGGER.info(
			"[Trips] REF {} run={} step={} full={} way={} rise={} fall={} ms={}", run.id, fmt(reference.body.run), SimSettings.STEP_HEIGHT.value, fmt(best?.ticks ?: -1.0), fmt(best?.blocks ?: -1.0), fmt(best?.rise ?: 0.0),
			fmt(best?.deepest ?: 0.0), (System.nanoTime() - began) / 1_000_000L,
		)
		// Where the yardstick knows no way (through water, or none on purpose), the time as the crow flies sets the limit.
		return best?.ticks ?: (sqrt(trip.start.distSqr(trip.goal)) / reference.body.run)
	}

	private fun reference(server: MinecraftServer): TripReference = TripReference(
		TripTerrain(server.overworld()),
		TripReference.Body(
			SimSettings.SPEED.value, SimSettings.STEP_HEIGHT.value, SimSettings.JUMP_STRENGTH.value, SimSettings.JUMP_BOOST.value, SimSettings.GRAVITY.value,
			// Without fall damage nothing hurts, but nobody would plan a deeper fall than the game allows with it.
			SimSettings.SAFE_FALL.value,
		),
	)

	private fun settle(client: Minecraft, player: LocalPlayer, run: Run) {
		val trip = run.trip
		if (stepTicks == 1) {
			standing = 0
			walker.foot = trip.foot
			walker.prepare(player)
			trip.body?.let { SimBody.place(client, it) } ?: SimBody.remove(client)
		}
		val there = player.onGround() && distance(player.position(), trip.start) < START_REACHED && chunksAround(client, player)
		standing = if (there) standing + 1 else 0
		if (standing < STAND_TICKS && stepTicks < SETTLE_LIMIT) return
		if (standing < STAND_TICKS) {
			LOGGER.warn("[Trips] trip {} skipped: the player is at {} and not at {}", run.id, short(player.position()), trip.start.toShortString())
			walker.stop()
			return next()
		}
		onServer(client) { _, target -> TravelSimulation.beginTrip(target, seed * 1000L + run.number) }
		warps.clear()
		oldClick = walker.warpClickTick
		droppedClicks = 0
		walked = 0.0
		still = 0
		lagBacks = 0
		landings = 0
		setBacks = 0
		thrown = false
		serverPositions = 0
		last = player.position()
		lastGround = player.position()
		wasOnGround = true
		walker.begin(trip.goal, exact = trip.stand != null)
		LOGGER.info(
			"[Trips t={}] TRIP {} begin {} -> {} foot={} limit={} rules={} name={}", now(), run.id, short(trip.start), short(trip.goal), if (trip.foot) 1 else 0,
			limit, trip.rules.replace(' ', ';').ifEmpty { "-" }, trip.name,
		)
		setStep(Step.TRAVEL)
	}

	private fun chunksAround(client: Minecraft, player: LocalPlayer): Boolean {
		val level = client.level ?: return false
		val x = player.blockX shr 4
		val z = player.blockZ shr 4
		return (-START_CHUNKS..START_CHUNKS).all { dx -> (-START_CHUNKS..START_CHUNKS).all { dz -> level.chunkSource.hasChunk(x + dx, z + dz) } }
	}

	// ── The trip ────────────────────────────────────────────────────────

	private fun trace(player: LocalPlayer, run: Run) {
		val at = player.position()
		val before = last ?: at
		val moved = hypot(at.x - before.x, at.z - before.z)
		var died = false
		while (true) {
			val event = TravelSimulation.events.poll() ?: break
			if (event == TravelSimulation.WARP) {
				landings++
				continue
			}
			LOGGER.info("[Trips t={}] SIM {}", now(), event)
			if (event.startsWith("LAGBACK")) lagBacks++
			if (event.startsWith("DIED")) died = true
		}
		noteWarp(player, run)
		if (serverPositions > 0) {
			serverPositions = 0
			when {
				lagBacks > 0 -> lagBacks--
				landings > 0 -> {
					landings--
					warps.lastOrNull()?.takeIf { it.landTick < 0 }?.let { land(it, at, run) }
				}
				step == Step.TRAVEL -> {
					setBacks++
					LOGGER.info("[Trips t={}] SETBACK {} to {}: the server did not accept the movement", now(), run.id, short(at))
				}
			}
			lastGround = at
			still = 0
		} else {
			walked += moved
			still = if (moved < STILL && player.onGround()) still + 1 else 0
			noteFall(player, at, run)
		}
		last = at
		val level = player.level()
		LOGGER.info(
			"[Trips t={}] TICK {} {} {} {} {} {} {} {} slot={} ground={} fall={} click={} wall={} water={} lava={} hp={} inlava={}",
			now(), run.id, fmt(at.x), fmt(at.y), fmt(at.z), fmt(player.yRot.toDouble()), fmt(player.xRot.toDouble()),
			(walker.keys + if (player.isSprinting) "R" else "").ifEmpty { "-" }, if (step == Step.TRAVEL) walker.phase else step.name, player.inventory.selectedSlot,
			if (player.onGround()) 1 else 0, fmt(lastGround.y - at.y), walker.warpClickTick, if (player.horizontalCollision) 1 else 0,
			if (level.getFluidState(player.blockPosition()).`is`(FluidTags.WATER)) 1 else 0, fmt(lavaDistance(level, at)), fmt(player.health.toDouble()),
			if (player.isInLava) 1 else 0,
		)
		if (died && step == Step.TRAVEL) end(Minecraft.getInstance(), run, "died")
		notePad(at, run)
	}

	/** On Hypixel the trip is over here, also while the body coasts after it. */
	private fun notePad(at: Vec3, run: Run) {
		if (thrown) return
		val pad = pads.firstOrNull { it.touches(at.x, at.y, at.z) } ?: return
		thrown = true
		LOGGER.info("[Trips t={}] PAD {} {} at={} to={}", now(), run.id, pad.kind, short(at), pad.leadsTo)
		if (step == Step.TRAVEL) end(Minecraft.getInstance(), run, if (pad.kind == "exit") "left the island" else "thrown")
	}

	private fun noteWarp(player: LocalPlayer, run: Run) {
		warps.lastOrNull()?.takeIf { it.landTick < 0 && walker.dropped(it.clickTick) }?.let {
			warps.removeLast()
			droppedClicks++
			oldClick = it.clickTick
		}
		val click = walker.warpClickTick
		if (click < 0 || click == oldClick || click == warps.lastOrNull()?.clickTick || step != Step.TRAVEL) return
		warps.lastOrNull()?.takeIf { it.landTick < 0 }?.let { logWarp(it, run) }
		warps += Warp(warps.size + 1, click, still, player.isShiftKeyDown, if (player.onGround()) player.position() else lastGround)
	}

	private fun land(warp: Warp, at: Vec3, run: Run) {
		warp.landTick = now()
		warp.landing = at
		logWarp(warp, run)
	}

	private fun logWarp(warp: Warp, run: Run) {
		LOGGER.info(
			"[Trips t={}] WARPED {} n={} kind={} click={} still={} land={} answer={} from={} to={}", now(), run.id, warp.number,
			if (warp.sneaking) "etherwarp" else "transmission", warp.clickTick, warp.still, warp.landTick, if (warp.landTick < 0) -1 else warp.landTick - warp.clickTick,
			short(warp.launch), warp.landing?.let(::short) ?: "-",
		)
	}

	private fun noteFall(player: LocalPlayer, at: Vec3, run: Run) {
		// A body that sinks through water does not fall any more.
		val rests = player.onGround() || player.isInWater
		if (rests) {
			val depth = lastGround.y - at.y
			if (!wasOnGround && depth > DEEP_FALL) {
				LOGGER.info("[Trips t={}] FELL {} {} planned={} from={} to={}", now(), run.id, fmt(depth), if (walker.plannedFall(at)) 1 else 0, short(lastGround), short(at))
			}
			lastGround = at
			walker.noteTakeOff()
		}
		wasOnGround = rests
	}

	/** Blocks from the feet to the nearest lava, 9 when there is none within [DANGER_RADIUS]. */
	private fun lavaDistance(level: Level, at: Vec3): Double {
		var nearest = 9.0
		val feet = BlockPos.containing(at)
		for (pos in BlockPos.betweenClosed(feet.offset(-DANGER_RADIUS, -2, -DANGER_RADIUS), feet.offset(DANGER_RADIUS, 1, DANGER_RADIUS))) {
			if (!level.getFluidState(pos).`is`(FluidTags.LAVA)) continue
			val dx = maxOf(pos.x - at.x, 0.0, at.x - pos.x - 1.0)
			val dz = maxOf(pos.z - at.z, 0.0, at.z - pos.z - 1.0)
			nearest = minOf(nearest, hypot(dx, dz))
		}
		return nearest
	}

	// ── After the trip ──────────────────────────────────────────────────

	private fun end(client: Minecraft, run: Run, how: String) {
		outcome = how
		warps.lastOrNull()?.takeIf { it.landTick < 0 }?.let { logWarp(it, run) }
		LOGGER.info(
			"[Trips t={}] TRIP {} end {} ticks={} walked={} {} dropped={} setbacks={} fps={}", now(), run.id, how.replace(' ', '_'), stepTicks, fmt(walked), walker.counts,
			droppedClicks, setBacks, client.fps,
		)
		val yaw = run.trip.stand
		if (how != "arrived" || yaw == null) return rest()
		stand = TripStand(yaw) { kind, text -> LOGGER.info("[Trips t={}] {} {} {}", now(), kind, run.id, text) }
		setStep(Step.STAND)
	}

	private fun rest() {
		stand = null
		walker.stop()
		setStep(Step.COAST)
	}

	/** The body has come to rest: where, and how fast the same warps could have been. */
	private fun conclude(client: Minecraft, player: LocalPlayer, run: Run) {
		val goal = run.trip.goal
		val at = player.position()
		LOGGER.info("[Trips t={}] REST {} at={} off={} height={}", now(), run.id, short(at), fmt(hypot(at.x - goal.x - 0.5, at.z - goal.z - 0.5)), fmt(at.y - goal.y))
		SimBody.remove(client)
		val landed = warps.filter { it.landTick >= 0 }
		val answers = landed.sumOf { (it.landTick - it.clickTick).toInt() }
		val stops = buildList {
			var from = Vec3.atBottomCenterOf(run.trip.start)
			for (warp in landed) {
				add(from to warp.launch)
				from = warp.landing!!
			}
			add(from to at)
		}
		val arrived = outcome == "arrived"
		result = onServer(client) { server, _ ->
			TravelSimulation.endTrip()
			if (arrived) {
				val reference = reference(server)
				val parts = stops.map { (from, to) -> reference.way(feet(from), feet(to)) }
				LOGGER.info(
					"[Trips] BEST {} same={} foot={} answers={} sections={}", run.id, if (parts.any { it == null }) "-1" else fmt(parts.sumOf { it!!.ticks } + answers),
					fmt(parts.sumOf { it?.blocks ?: 0.0 }), answers, parts.joinToString("/") { it?.let { way -> fmt(way.ticks) } ?: "?" },
				)
			}
		}.thenAccept { }
		setStep(Step.RESULT)
	}

	private fun next() {
		if (++index < runs.size) return setStep(Step.SETUP)
		finish()
	}

	private fun finish() {
		SimClock.end()
		setStep(Step.DONE)
		finished = true
		LOGGER.info("[Trips] FINISHED")
	}

	// ── Helpers ─────────────────────────────────────────────────────────

	private fun <T> onServer(client: Minecraft, work: (MinecraftServer, ServerPlayer) -> T): CompletableFuture<T> {
		val server = checkNotNull(client.singleplayerServer)
		val id = checkNotNull(client.player).uuid
		return CompletableFuture.supplyAsync({ work(server, checkNotNull(server.playerList.getPlayer(id)) { "the player has left" }) }, server)
	}

	private fun setStep(next: Step) {
		step = next
		stepTicks = 0
	}

	private fun env(name: String, default: String): String = System.getenv("XCLIPSEN_TRIP_$name")?.trim()?.takeIf(String::isNotEmpty) ?: default

	private fun now(): Long = HotbarSwapGuard.currentTick()

	/** The feet cell, also on a slab or snow layer. */
	private fun feet(at: Vec3): BlockPos = BlockPos.containing(at.x, at.y + 1.0E-4, at.z)

	private fun distance(at: Vec3, cell: BlockPos): Double {
		val dx = cell.x + 0.5 - at.x
		val dy = cell.y - at.y
		val dz = cell.z + 0.5 - at.z
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	private fun short(pos: BlockPos): String = "${pos.x},${pos.y},${pos.z}"

	private fun short(at: Vec3): String = "%.1f,%.1f,%.1f".format(Locale.ROOT, at.x, at.y, at.z)

	private fun fmt(value: Double): String = String.format(Locale.ROOT, "%.3f", value)
}
