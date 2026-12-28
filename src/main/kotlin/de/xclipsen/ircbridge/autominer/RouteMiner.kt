package de.xclipsen.ircbridge.autominer

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.AutoMinerTargeting
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LauncherMacro
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.MiningScene
import de.xclipsen.ircbridge.MiningSpeedTracker
import de.xclipsen.ircbridge.MiningSpreadFeature
import de.xclipsen.ircbridge.WaypointFeature
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenKeys
import de.xclipsen.ircbridge.XclipsenWaypointGroup
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.automation.travel.TravelPlanner
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.autominer.walk.GlaciteSpots
import de.xclipsen.ircbridge.autominer.walk.MinerWalk
import de.xclipsen.ircbridge.autominer.walk.OreThrows
import de.xclipsen.ircbridge.autominer.walk.OreTrips
import de.xclipsen.ircbridge.autominer.walk.RoutePlanner
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.Locale
import kotlin.math.min

/**
 * The Route Miner (la 2026-12-28): mines the ticked ores ([RouteOre]) of the Glacite Tunnels on a fixed round of spots, long
 * enough that every spot has grown back when the run comes by again. The shared mining engine ([AutoMinerBot]) mines, this
 * driver leads from spot to spot.
 *
 * - The route: the waypoint group "Route Miner" ([MiningRoute]). Missing, or still as it was built but for other ores, the
 *   start plans a new one ([RoutePlanner], off the client thread) and saves it; an edited one is walked as it is.
 * - Start anywhere on SkyBlock: `/warp camp` first when it is away from the tunnels ([CampReturn]), then to the spot with the
 *   shortest way, and on in order ([RouteRun]). Nothing is mined on the way.
 * - At a spot it mines only that spot's ore, Pickobulus first when it is ready ([OreThrows]), until the next break is not worth it.
 * - A Mineshaft portal gets a chat line and a sound; the run goes on. At 85 Cold, after a freeze to death or a restart it warps
 *   to the camp, warms up and goes on with the spot that was next.
 *
 * Client thread only. Started through the Macro Launcher (its row, the toggle key, `/xclipsen routeminer start`).
 */
internal object RouteMiner : MinerDriver {
	/** Start/stop key, also in the module settings (Start/Stop Key); unbound by default. */
	override val toggleKey: KeyMapping = KeyMappingHelper.registerKeyMapping(
		KeyMapping("key.xclipsen.route_miner", InputConstants.Type.KEYBOARD, InputConstants.UNKNOWN.value, XclipsenKeys.CATEGORY),
	)

	override val settings: MinerSettings get() = RouteMinerOptions.engine
	override val launcher: LauncherMacro get() = MacroLauncher.routeMiner

	/** Forces class initialisation so the key mapping is registered during client init. */
	fun init() = Unit

	private val walk = MinerWalk(::walkFamily, { CampReturn.atCampOrTunnels() }, ::walkSettings, { RouteMinerOptions.aotvTravel })
	private val walker: OreTrips get() = walk.walker
	private val camp = CampReturn(::setOut) { AutoMinerBot.resumeTool("arrived at the Dwarven Base Camp") }
	private val throws = OreThrows()
	private val regrowth = RegrowthTimes()

	/** The run along the route, null until the route is there. */
	private var run: RouteRun? = null
	private var planning: TravelPlanner.Job<RoutePlanner.Route>? = null
	/** The ores and the [MiningRoute.pace] the route is planned for. */
	private var ores: List<RouteOre> = emptyList()
	private var pace = 0
	/** The walk is on its way to the run's spot. */
	private var underWay = false
	/** No way led to the run's spot itself: the walk takes the nearest cell beside it ([BESIDE_RADIUS]). */
	private var beside = false

	// ── Start / stop ─────────────────────────────────────────────────

	override fun startBlocker(): String? = if (RouteMinerOptions.ores.isEmpty()) "tick an ore in its settings first" else null

	override fun plan(island: IslandType?, gourmand: Boolean): AutoMinerPlan.Plan {
		val here = run?.takeIf { it.arrived }?.spot
		return AutoMinerPlan.route(here?.families.orEmpty(), island, CampReturn.atCampOrTunnels(), RouteMinerOptions.useAbility)
	}

	override fun modeLabel(plan: AutoMinerPlan.Plan): String {
		val ores = RouteMinerOptions.ores
		return if (ores.size <= MAX_NAMED_ORES) ores.joinToString(" + ") { it.label } else "${ores.size} ores"
	}

	override fun onStart(player: LocalPlayer, nowMs: Long): Boolean {
		clear()
		camp.reset()
		throws.reset()
		regrowth.reset()
		walk.reset()
		findRoute(player)
		if (hasNoRoute || !CampReturn.isNeeded()) return false
		camp.start(nowMs)
		return true
	}

	override fun onStop() {
		clear()
		walk.stop()
	}

	private fun clear() {
		planning?.cancel()
		planning = null
		run = null
		letGo()
	}

	private fun letGo() {
		walker.stop()
		walker.place = null
		underWay = false
		beside = false
	}

	// ── The route ────────────────────────────────────────────────────

	/** Neither a route nor one on its way: the stored one has no spot. */
	private val hasNoRoute: Boolean get() = run == null && planning == null

	/** Takes the stored route, or has a new one planned. */
	private fun findRoute(player: LocalPlayer) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		ores = RouteMinerOptions.ores
		val planned = ores.map { RoutePlanner.Ore(it.family, MinerWalk.oreTicks(it.family), MiningScene.expectedExtraOf(it.family), MiningRoute.regrowMs(it.family) / MS_PER_TICK) }
		// With another item in hand or a Mining Speed Boost the Mining Speed is not the one of the run: as good as unknown.
		val known = player.inventory.selectedSlot == AutoMinerBot.toolSlot && !MiningSpeedTracker.isBoosted() &&
			ores.all { MiningSpreadFeature.miningSpeed(it.family) != null && MiningScene.knowsExtraOf(it.family) }
		pace = if (known) MiningRoute.pace(planned) else 0
		val stored = MiningRoute.find(config.waypointGroups)
		val check = MiningRoute.check(stored, config.routeMinerBuiltRoute, ores, pace)
		if (stored != null && check != MiningRoute.Check.BUILD) {
			if (check != MiningRoute.Check.KEEP) {
				val otherOres = if (check == MiningRoute.Check.OTHER_ORES) ", though its ores are not the ticked ones" else ""
				AutoMinerBot.announce("taking the route you edited$otherOres. New Route in its settings has one planned instead.")
			}
			val far = stored.waypoints.count { it.enabled && !MiningRoute.isSpot(it) }
			if (far > 0) AutoMinerBot.announce("$far of its waypoints ${if (far == 1) "is" else "are"} far from any ore of the Glacite Tunnels: left out.")
			follow(stored)
			return
		}
		val onFoot = walker.traveler.ticksPerBlock()
		val ticksPerBlock = if (RouteMinerOptions.aotvTravel) min(onFoot, AOTV_TICKS_PER_BLOCK) else onFoot
		planning = TravelPlanner.submit { checkNotNull(RoutePlanner.plan(GlaciteSpots.list(), planned, ticksPerBlock)) { "no spots for $planned" } }
	}

	/** The planned route is saved as the waypoint group and walked. */
	private fun takePlanned() {
		val job = planning?.takeIf { it.isDone } ?: return
		planning = null
		val route = job.result ?: return AutoMinerBot.stop("found no route for the ticked ores", BotStopCause.END)
		val mod = XclipsenIrcBridgeClient.instance ?: return
		val config = mod.config()
		val group = MiningRoute.store(route, config.waypointGroups)
		config.routeMinerBuiltRoute = MiningRoute.stamp(group, ores, pace)
		try {
			mod.saveCurrentConfig()
		} catch (exception: IOException) {
			LOGGER.warn("Failed to save the Route Miner's route", exception)
		}
		WaypointFeature.onConfigChanged()
		AutoMinerDebug.log { "ROUTE planned in ${AutomationDebug.d2(job.millis)}ms: ${route.stops.size} spots, ${route.ticks.toInt()}t a round" }
		AutoMinerBot.announce("planned a route of ${route.stops.size} spots, about ${clock((route.ticks * MS_PER_TICK).toLong())} a round (waypoint group \"${MiningRoute.GROUP}\").")
		follow(group)
	}

	private fun follow(group: XclipsenWaypointGroup) {
		val spots = MiningRoute.spots(group, ores).ifEmpty { return }
		val regrowTicks = spots.flatMapTo(HashSet()) { it.families }.map { MiningRoute.regrowMs(it) / MS_PER_TICK }
		val longestStay = RoutePlanner.longestStayTicks(regrowTicks) * MS_PER_TICK
		run = RouteRun(spots, if (longestStay.isFinite()) longestStay.toLong() else Long.MAX_VALUE)
	}

	/** The spot of [run] with the shortest way from [player]. */
	private fun nearest(run: RouteRun, player: LocalPlayer): Int {
		val list = GlaciteSpots.list()
		return run.spots.indices.minBy { list.way(player.x, player.y, player.z, run.spots[it].cell) }
	}

	/** The next spot is highlighted among the waypoints. */
	private fun showNext(spot: RouteSpot) {
		val groups = XclipsenIrcBridgeClient.instance?.config()?.waypointGroups ?: return
		val group = MiningRoute.find(groups) ?: return
		val place = groups.filter { it.island == group.island }.indexOf(group)
		WaypointFeature.setOrderedProgress(IslandType.DWARVEN_MINES, place, group.name, spot.waypoint)
	}

	// ── At a spot ────────────────────────────────────────────────────

	override fun beforeMining(client: Minecraft, player: LocalPlayer): Boolean {
		if (camp.checkCold()) return false
		takePlanned()
		if (hasNoRoute) AutoMinerBot.stop("its route has no waypoint that is on and near ore: Edit Route or New Route in its settings", BotStopCause.END)
		if (!AutoMinerBot.isRunning(this)) return false
		val run = run ?: return true
		val now = System.currentTimeMillis()
		if (!run.isStarted) run.start(nearest(run, player), now)
		if (underWay && walker.place == null) {
			underWay = false
			run.arrive(now, player.blockPosition().asLong().takeIf { beside })
			beside = false
		}
		if (!run.arrived) return true
		if (MinerWalk.withinRadius(run.spot.cell, player.x, player.y, player.z, AWAY_RADIUS)) {
			run.tick(now)
		} else {
			run.lost()
			AutoMinerBot.dropTargets("away from the spot")
		}
		return true
	}

	/** Nothing is mined on the way, nor once the spot is done. */
	override fun pausesPicks(): Boolean = run?.let { !it.arrived || it.isDone } ?: true

	override fun takes(pick: AutoMinerTargeting.TargetPick?, after: BlockPos?): Boolean {
		val run = run ?: return false
		val fullBreak = pick?.let { RoutePlanner.fullBreak(MiningScene.expectedExtraOf(it.family)) } ?: 1.0
		return run.take(pick?.expectedBlocks, fullBreak, System.currentTimeMillis(), after?.asLong())
	}

	/** The run waits for ore it mined itself: no idle stop meanwhile. */
	override fun regrowthDue(nowMs: Long): Int = if (run?.waits(nowMs) == true) 1 else 0

	override fun onBlockChanged(pos: BlockPos, oldState: BlockState, newState: BlockState) {
		val now = System.currentTimeMillis()
		if (!MiningSpreadFeature.isMined(oldState, newState)) {
			if (walkFamily(newState) != null) regrowth.grew(pos.asLong(), now)
			return
		}
		val family = walkFamily(oldState) ?: return
		regrowth.mined(pos.asLong(), family, now)
		val run = run?.takeIf { it.arrived } ?: return
		if (family in run.spot.families && MinerWalk.withinRadius(run.spot.cell, pos.x + 0.5, pos.y.toDouble(), pos.z + 0.5, SPOT_RADIUS)) run.blockGone()
	}

	/** A step of the engine keeps to the spot. */
	override fun allowsStandingAt(x: Double, y: Double, z: Double): Boolean = run?.let { MinerWalk.withinRadius(it.spot.cell, x, y, z, STEP_RADIUS) } ?: true

	override fun holdsAbility(): Boolean = walk.holdsAbility()

	override fun throwHoldMs(aim: AutoMinerTargeting.PickobulusAim, plan: AutoMinerPlan.Plan, nowMs: Long, readySeenMs: Long, cooldownMs: Long): Long =
		throws.holdMs(aim.targetBlocks, plan.families, nowMs, readySeenMs, cooldownMs)

	override fun onThrowUsed() = throws.onUsed()

	// ── On to the next one ───────────────────────────────────────────

	private fun walkFamily(state: BlockState): String? = HypixelOres.family(state.block, IslandType.DWARVEN_MINES, true)

	private fun walkSettings(): OreTrips.Settings? = run?.spot?.families?.let { OreTrips.Settings(it, MinerWalk.ticksPerOre(it)) }

	/** Nothing to mine: at a spot that is not done yet the engine waits, else the walk goes to the next one. */
	override fun tickWaiting(client: Minecraft, nowMs: Long): Boolean {
		val run = run ?: return true
		if (run.arrived && !run.isDone) return false
		if (camp.isWarming(nowMs)) return true
		if (run.arrived) {
			if (!run.leave(nowMs)) return noSpotLeft()
			if (run.dryMs(nowMs) >= settings.idleTimeoutSeconds * 1000L) {
				AutoMinerBot.stop("found every spot empty for ${settings.idleTimeoutSeconds} s", BotStopCause.END)
				return true
			}
		}
		if (!underWay) {
			underWay = true
			walker.place = if (beside) OreTrips.Place(run.spot.cell, BESIDE_RADIUS) else OreTrips.Place(run.cell)
			walker.pause("the next spot")
			showNext(run.spot)
			AutoMinerDebug.log { "ROUTE to ${run.at + 1}/${run.spots.size} ${run.spot.label} at ${BlockPos.of(run.cell).toShortString()}${if (beside) " or beside it" else ""}" }
		}
		val walks = walk.tickWaiting(client, nowMs)
		if (walker.phase == OreTrips.Phase.NO_SPOT) {
			val tryBeside = !beside
			letGo()
			walk.forgetGiveUps()
			beside = tryBeside
			if (tryBeside) return walks
			AutoMinerBot.announce("no way to spot ${run.at + 1} (${run.spot.label}): leaving it out.")
			if (!run.noWay(nowMs)) return noSpotLeft()
		}
		return walks
	}

	private fun noSpotLeft(): Boolean {
		AutoMinerBot.stop("found no way to any spot of the route", BotStopCause.FAILSAFE)
		return true
	}

	override fun tickWalking(client: Minecraft, player: LocalPlayer) = walk.tickWalking(client, player)

	override fun movesBody(): Boolean = walk.movesBody()

	override fun holdsMovementKeys(): Boolean = walk.holdsMovementKeys()

	override fun onOreInReach() = walk.onOreInReach()

	override fun onHandOver(why: String) = walk.onHandOver(why)

	/** The walk's own warps, and Hypixel taking a frozen player to the Base Camp. */
	override fun expectsTeleport(tick: Long): Boolean = walk.expectsTeleport(tick) || camp.expectsTeleport()

	override fun describeTeleports(tick: Long): String? = walk.describeTeleports(tick)

	// ── The camp ─────────────────────────────────────────────────────

	/** The run warps to the camp. */
	private fun setOut() {
		letGo()
		run?.breakOff(System.currentTimeMillis())
	}

	override fun tickTravel(client: Minecraft) = camp.tickTravel(client)

	override fun onTravelWorldChange() {
		letGo()
		camp.onWorldChange()
		// Last: setting out for the camp counts the spot as mined.
		run?.forgetMined()
		regrowth.forgetMined()
	}

	override fun expectedWorldChange(): String? = if (camp.expectsWorldChange()) "the server restarted" else null

	override fun onMessage(text: String, overlay: Boolean) {
		walk.onMessage(text)
		camp.onMessage(text, overlay)
	}

	override fun onPortal() {
		AutoMinerBot.announce("a Glacite Mineshaft portal appeared: going on with the route.")
		if (RouteMinerOptions.mineshaftAlert) {
			AutoMinerBot.alarm(RouteMinerOptions.mineshaftSound, AutoMinerBot.PORTAL_ALERT_REPEATS, AutoMinerBot.PORTAL_ALERT_INTERVAL_TICKS)
		}
	}

	// ── HUD and status ───────────────────────────────────────────────

	override fun stateLabel(state: AutoMinerBot.State): String? = when {
		state == AutoMinerBot.State.TRAVEL -> "Warping to the Dwarven Base Camp"
		run == null -> "Planning the route"
		state == AutoMinerBot.State.WALKING && walker.traveler.phase == Traveler.Phase.WARPING -> "Teleporting to the next spot"
		state == AutoMinerBot.State.WALKING -> "Walking to the next spot"
		camp.isWarming(System.currentTimeMillis()) -> "Warming up"
		else -> null
	}

	override fun hudLines(lines: MutableList<String>) {
		val run = run ?: return
		lines += "Spot: ${run.at + 1}/${run.spots.size} ${run.spot.label}"
		lines += "Round: ${clock(run.roundMs(System.currentTimeMillis()))}${if (run.lastRoundMs > 0) " (last ${clock(run.lastRoundMs)})" else ""}"
		lines += "Cold: ${LocationTracker.currentCold}"
	}

	private fun clock(ms: Long): String = String.format(Locale.ROOT, "%d:%02d", ms / 60_000, ms / 1000 % 60)

	/** `/xclipsen dev routeminer status` (after the engine's part). */
	override fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config()
		return "ores=${RouteMinerOptions.ores.joinToString(",") { it.id }} built='${config?.routeMinerBuiltRoute.orEmpty()}' " +
			"route=${config?.let { MiningRoute.check(MiningRoute.find(it.waypointGroups), it.routeMinerBuiltRoute, RouteMinerOptions.ores, 0) }} " +
			"run(${run?.statusText(System.currentTimeMillis()) ?: "none"}) regrowth(${regrowth.statusText()}) " +
			"pickobulusAverage=${AutomationDebug.d2(throws.average)}t ${walk.statusText()} ${camp.statusText()} walker(${walker.statusLine()})"
	}

	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/autominer")
	private const val MS_PER_TICK = 50.0
	/** Up to so many ores are named in the mode, more are counted. */
	private const val MAX_NAMED_ORES = 3
	/** Ticks a block of the way between two spots takes with the AOTV (measured with the planned legs, 2026-12-28). */
	private const val AOTV_TICKS_PER_BLOCK = 0.85
	/** A player further from the spot (blocks) than this left it; a step of the engine stays within the smaller one. */
	private const val AWAY_RADIUS = 4.0
	private const val STEP_RADIUS = 2.5
	/** A spot without a standing place or a way to it, as an edited one may be, is taken from the nearest cell within so many blocks. */
	private const val BESIDE_RADIUS = 2.0
	/** Ore this close to the spot (blocks) is what the run mines there: its reach, the Mining Spread and Pickobulus. */
	private const val SPOT_RADIUS = 9.0
}
