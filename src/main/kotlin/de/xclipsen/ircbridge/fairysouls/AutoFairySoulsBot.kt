package de.xclipsen.ircbridge.fairysouls

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.EspSkins
import de.xclipsen.ircbridge.EtherwarpWaypointAssist
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.MacroRowState
import de.xclipsen.ircbridge.SkyBlockProfile
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenKeys
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.LoadedChunks
import de.xclipsen.ircbridge.automation.SentCommands
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.safety.BotChat
import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert
import de.xclipsen.ircbridge.automation.safety.BotOwnInput
import de.xclipsen.ircbridge.automation.safety.BotScreenPolicy
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.automation.travel.AirGauge
import de.xclipsen.ircbridge.automation.travel.BodyStep
import de.xclipsen.ircbridge.automation.travel.BodySteps
import de.xclipsen.ircbridge.automation.travel.IslandTrip
import de.xclipsen.ircbridge.automation.travel.LiquidPhysics
import de.xclipsen.ircbridge.automation.travel.PadKeys
import de.xclipsen.ircbridge.automation.travel.PortalTrip
import de.xclipsen.ircbridge.automation.travel.PortalWalk
import de.xclipsen.ircbridge.automation.travel.SpotSteps
import de.xclipsen.ircbridge.automation.travel.StayAfloat
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.TravelOptions
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import de.xclipsen.ircbridge.automation.travel.WalkSteering
import de.xclipsen.ircbridge.automation.travel.WarpPlace
import de.xclipsen.ircbridge.automation.travel.WarpWatch
import de.xclipsen.ircbridge.automation.travel.Warps
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.ChatFormatting
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Locale
import kotlin.math.floor
import kotlin.math.sqrt

/** The ways to the souls: with a `/warp` of the island, and by etherwarp where no way on foot leads, up a ledge or a tower. */
internal val SOUL_TRIPS = TravelOptions(scrolls = true, warpWays = true)

/**
 * The module Auto Fairy Souls (docs/auto-fairy-souls.md): goes to the Fairy Souls the player's profile still misses, on the
 * island they are on or on all of them in a row, and right-clicks them. What to do next is [IslandRun]'s and, on an island,
 * [SoulRun]'s; this is their [IslandBody] and [SoulBody] in the game: [IslandTrip] leads to another island, the shared
 * [Traveler] with its `/warp`s to a soul, [SoulStands] says from where it can be clicked, and [EntityClick] clicks it.
 * [FairySoulTracker] reads the answers and the counts.
 *
 * No fighting and no healing: a death is part of it ([DeathWatch]), as is an announced restart of the server. Wherever they
 * lead, the run goes back and on. [BotFailsafe] guards the rest. Client thread.
 */
internal object AutoFairySoulsBot : SoulBody, IslandBody {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/fairysouls")
	const val LABEL = "Auto Fairy Souls"

	internal val toggleKey: KeyMapping = KeyMappingHelper.registerKeyMapping(
		KeyMapping("key.xclipsen.auto_fairy_souls", InputConstants.Type.KEYBOARD, InputConstants.UNKNOWN.value, XclipsenKeys.CATEGORY),
	)

	private val trace = object : AutomationDebug.Sink {
		override val enabled: Boolean get() = LOGGER.isDebugEnabled

		override fun write(message: String) = LOGGER.debug(message)

		override fun writeThrottled(key: String, interval: Int, text: String) = LOGGER.debug(text)
	}
	private val traveler = Traveler(stepsRotation = false, log = { LOGGER.debug(it) }).also { it.listener = ::onTravelEvent }
	private val failsafe = BotFailsafe("Auto Fairy Souls", LOGGER, trace)
	private val alert = BotFailsafeAlert {
		config()?.let { BotFailsafeAlert.Sound(it.autoFairySoulsAlarmSoundId, it.autoFairySoulsAlarmSoundVolume, it.autoFairySoulsAlarmSoundPitch) }
	}
	private val wayOut = SoulExit(log = { LOGGER.debug(it) })
	private val deathWatch = DeathWatch()
	private val breaks = RandomBreaks()

	private var run: IslandRun? = null
	val isRunning: Boolean get() = run != null

	/** Where the souls of the moment are, and all islands of the run. */
	private var island = IslandType.NONE
	private var chosen: Set<IslandType> = emptySet()
	private var profile: String? = null
	private var startTick = 0L
	internal var lastStop = "-"
		private set

	/** Found in the running run; null while none runs. */
	internal val foundNow: Int? get() = run?.foundNow

	/** When the counts were last asked for and of which islands, and the way through the menus; it stays after the end, to close a menu that comes late. */
	private var askedAt = 0L
	private var asked: Set<IslandType> = emptySet()
	private val countWalk = SoulCountWalk { asked.filter { (FairySoulTracker.countedAt(it) ?: 0L) < askedAt } }

	/** The way to another island or another closed part of one ([Warps.pocket]): by `/warp`, or through portals where none leads. */
	private val islandTrip = PortalTrip(IslandTrip(log = { LOGGER.info(it) }), PortalWalk(traveler), say = ::announce) { LOGGER.info(it) }

	/** A trip was begun, and what follows from its end is still to be done ([onTripEnd]). */
	private var tripPending = false

	/** What a trip to another part of the island is for, why there is none, and the parts no trip got to in this run. */
	private var partGoal: Leg? = null
	private var partProblem = ""
	private val closedParts = HashMap<String, String>()
	private var asideTick = 0L

	/** The exchange at the end; it stays after it, to close a menu that comes late. */
	private var exchange: TiaExchange? = null

	/** The last tick's place, to see a jump before [BotFailsafe] judges it. */
	private var last: Vec3? = null
	private var awayTick = NEVER

	/** The armor stand of the soul it is after. */
	private var stand: Entity? = null

	/** The cells it is on the way to, and those of them no way leads to: no other kind of stand needs to try them again. */
	private var goals: Set<Long> = emptySet()
	private val noWay = HashSet<Long>()

	/** The exact spots of the way it is on by their cells, and the one it steps to or stands at ([step]). */
	private var spots: Map<Long, SoulSpot> = emptyMap()
	private var spot: SoulSpot? = null
	private var spotSteps = SpotSteps()

	/** The feet came to rest at [spot]: no more keys. */
	private var isPlaced = false

	/** The jump on the spot goes up or is about to ([hop]). */
	private var isHopping = false
	private val body = WalkSteering.Body()

	/** What the body does by itself ([move]), with its air. */
	private var moves: BodySteps? = null
	private var air = AirGauge()

	/** The etherwarps the recipes name ([etherwarp]). */
	private val warp = SoulWarp { LOGGER.info("Auto Fairy Souls etherwarp: {}", it) }

	/** The blocks it breaks ([dig]); [moves] may hold the body in the water meanwhile. */
	private var digs: DigSteps? = null

	/** For the log: the least since the body was last let go ([hold]). */
	private var leastAir = Int.MAX_VALUE
	private var leastHealth = Float.MAX_VALUE

	/** Waiting for the profile's id before a start ([askProfile]). */
	private var asking: Asking? = null

	/** A way on the island: next to a [soul], or to a place of the known way there. */
	private class Leg(val soul: FairySoul, at: BlockPos, val goal: TravelGoal, val isKnown: Boolean = false) {
		val part = IslandTrip.Target(soul.island, WarpPlace(at.x + 0.5, at.y.toDouble(), at.z + 0.5))
	}

	private class Asking(val onDone: (String?) -> Unit) {
		var ticks = 0
		var sent = false
	}

	private fun config(): BridgeConfig? = XclipsenIrcBridgeClient.instance?.config()

	/** Also forces class initialisation, so that the key mapping is registered during client init. */
	fun init() {
		FairySoulTracker.listener = { by, soul -> run?.onAnswer(by, soul) }
	}

	// ── For the HUD ───────────────────────────────────────────────────

	val doing: String
		get() = when {
			breaks.isOn(tick) -> "On a break"
			else -> islandTrip.restMinutes?.let { "Next warp in $it min" } ?: islandTrip.heldBy?.let { "No warp: $it" } ?: run?.label ?: "Off"
		}
	val placeLabel: String? get() = run?.place
	val soulLabel: String? get() = run?.souls?.current?.at?.let { "${it.x} ${it.y} ${it.z}" }

	/** Of the island [placeLabel] names. */
	val countLabel: String? get() = run?.island?.takeIf { it in FairySouls.islands }?.let { FairySoulTracker.souls(it).label }

	// ── Start and stop ─────────────────────────────────────────────────

	/** Why it cannot start now (a sentence without the final full stop), or null. */
	fun startBlocker(): String? {
		val config = config() ?: return "config unavailable"
		if (Minecraft.getInstance().player == null) return "join a world first"
		val here = LocationTracker.currentIsland
		return when {
			!config.autoFairySoulsModuleEnabled -> "enable the Auto Fairy Souls module first"
			EtherwarpWaypointAssist.isActive -> "wait until the etherwarp waypoint assist has finished"
			config.autoFairySoulsAllIslands -> rowBlocker(chosenIslands(config), here)
			here !in FairySouls.islands -> "no Fairy Souls with a fixed place here, go to an island that has some or turn on All Islands"
			FairySoulTracker.souls(here).left == 0 -> "all Fairy Souls with a fixed place here are found"
			else -> null
		}
	}

	private fun chosenIslands(config: BridgeConfig): Set<IslandType> = FairySouls.islands.filterTo(LinkedHashSet()) { it.name !in config.autoFairySoulsIslandsOff }

	/** The same for a run over the [islands] from [here]. */
	private fun rowBlocker(islands: Set<IslandType>, here: IslandType): String? {
		if (islands.isEmpty()) return "every island is switched off in the module's settings"
		val open = islands.filter { FairySoulTracker.souls(it).left != 0 }
		if (open.isEmpty()) return "all Fairy Souls with a fixed place on the chosen islands are found"
		if (!isKnown(here)) return "the island you are on is not known yet"
		val now = System.currentTimeMillis()
		var first: String? = null
		// The open Macro Launcher asks every tick: no further than to the first island a way leads to.
		for (island in open) {
			val problem = (if (island == here) null else islandTrip.blocker(IslandTrip.Target(island), now)) ?: return null
			if (first == null) first = problem
		}
		return first
	}

	private fun isKnown(island: IslandType): Boolean = island != IslandType.NONE && island != IslandType.UNKNOWN

	/** The step before a start: asks the server for the profile's id if it is unknown; [MacroLauncher]'s `prepare`. */
	fun askProfile(onDone: (String?) -> Unit): Boolean {
		if (SkyBlockProfile.id != null) return false
		asking = Asking(onDone)
		return true
	}

	fun cancelAsking() {
		asking = null
	}

	private fun askForProfile(client: Minecraft) {
		val asking = asking ?: return
		asking.ticks++
		val problem = when {
			SkyBlockProfile.id != null -> null
			client.player == null -> "you left the world"
			asking.ticks > PROFILE_TICKS -> "Hypixel did not say which SkyBlock profile this is (/profileid)"
			else -> {
				val now = System.currentTimeMillis()
				if (!asking.sent && client.gui.screen() == null && SentCommands.maySend(now)) {
					client.player?.connection?.sendCommand("profileid")
					SentCommands.onSent(now)
					asking.sent = true
				}
				return
			}
		}
		this.asking = null
		asking.onDone(problem)
	}

	/** Starts the run (through [MacroLauncher.start], or the simulation); why it does not, or null. */
	fun start(client: Minecraft): String? {
		if (isRunning) return null
		val problem = startBlocker() ?: if (SkyBlockProfile.id == null) "the SkyBlock profile is not known yet" else null
		if (problem != null) {
			announce("can't start: ${MacroRowState.sentence(problem)}.")
			return problem
		}
		val player = client.player ?: return "no player"
		val config = config() ?: return "config unavailable"
		island = LocationTracker.currentIsland
		val only = island.takeIf { !config.autoFairySoulsAllIslands }
		chosen = if (only != null) setOf(only) else chosenIslands(config)
		profile = SkyBlockProfile.id
		startTick = tick
		last = null
		awayTick = NEVER
		deathWatch.clear()
		stand = null
		// What the last run left behind, as a stop in a lobby, would rest this one's guards.
		islandTrip.stop()
		tripPending = false
		partGoal = null
		partProblem = ""
		closedParts.clear()
		EntityClick.reset(player)
		SoulMarks.clear()
		failsafe.start(player, failsafeOptions())
		AutomationInput.activate()
		if (AutomationDebug.sink == null) AutomationDebug.sink = trace
		traveler.options = SOUL_TRIPS
		wayOut.reset()
		breaks.start(tick, config.autoFairySoulsBreaksEnabled)
		val now = System.currentTimeMillis()
		val old = chosen.filter { FairySoulTracker.souls(it).left == null || now - (FairySoulTracker.countedAt(it) ?: 0L) > COUNT_FRESH_MS }
		val order = IslandOrder(FairySoulTracker::souls, { islandTrip.blocker(it, System.currentTimeMillis()) })
		run = IslandRun(this, only, chosen, order, readsCounts = old.isNotEmpty())
		LOGGER.info("Auto Fairy Souls started on {} for {}; reads the menu for {}", island, chosen.joinToString { "$it ${FairySoulTracker.souls(it).label}" }, old)
		val where = if (only != null) only.displayName else "${chosen.size} islands"
		announce("started on $where. Dying costs coins from your purse: coins in the bank are safe.")
		return null
	}

	fun stop(reason: String, cause: BotStopCause, disconnect: Boolean = false) {
		val run = run ?: return
		val summary = run.summary()
		if (!disconnect) run.souls?.let { SoulMarks.show(island, it.leftOut) }
		this.run = null
		lastStop = reason
		countWalk.cancel()
		exchange?.cancel()
		islandTrip.stop()
		traveler.stop()
		leaveSpot()
		noWay.clear()
		goals = emptySet()
		wayOut.cancel()
		AutomationInput.deactivate()
		HumanRotation.clear()
		if (cause != BotStopCause.USER) StayAfloat.begin()
		if (AutomationDebug.sink === trace) AutomationDebug.sink = null
		LOGGER.info("Auto Fairy Souls stopped ({}) after {} s: {}. {}", cause.name.lowercase(Locale.ROOT), (tick - startTick) / 20, reason, summary.joinToString(" "))
		SoulProbe.report()
		if (!run.isDone || run.problem.isNotEmpty()) announce(cause.announcement(reason))
		summary.forEach(::announce)
		if (run.isDone && !run.isSingle) UnplacedSouls.hints(FairySoulTracker.others).forEach(::announce)
		if (cause == BotStopCause.FAILSAFE && !disconnect) showTitle("Auto Fairy Souls Failsafe", reason)
		if (cause.alerts) alert.request(disconnect)
	}

	fun onWorldChange(disconnect: Boolean) {
		SoulProbe.clear()
		last = null
		stand = null
		if (disconnect) {
			SoulMarks.clear()
			stop("disconnected", BotScreenPolicy.disconnectCause(Minecraft.getInstance().gui.screen() is PauseScreen), disconnect = true)
			return
		}
		if (!isRunning) return
		islandTrip.onWorldChange(System.currentTimeMillis())
		when {
			// It may have brought the player back on another server.
			isComingBack || deathWatch.check(tick) == DeathWatch.Verdict.DEATH -> if (!isComingBack) died()
			// The trip's own `/warp`, or everyone is taken off a server that restarts: from there it goes back and on.
			islandTrip.expectsMove -> {
				failsafe.allowTeleports()
				failsafe.adoptLocation()
				failsafe.onWorldChange()
				if (islandTrip.state != IslandTrip.State.GOING) takenAway(if (WarpWatch.restart.movedPlayer) "the server restarted" else "a late warp")
			}
			// Its own `/warp`: on another server of the island it goes on.
			isWarping -> {
				// The answer to the command may come before the next tick allows it.
				failsafe.allowTeleports()
				failsafe.onWorldChange()
			}
			else -> stop(failsafe.onWorldChange() ?: "the world changed", BotStopCause.FAILSAFE)
		}
	}

	fun shutdown() = stop("client closing", BotStopCause.USER)

	// ── Hooks ─────────────────────────────────────────────────────────

	/** Per frame, before mouse turning: the eased camera. */
	fun onFrame() {
		if (isRunning) HumanRotation.onFrame(Minecraft.getInstance().player ?: return)
	}

	/** Mouse turning is ignored while the bot has the camera. */
	fun locksMouse(): Boolean = isRunning

	fun onGameMessage(message: Component, overlay: Boolean) {
		if (!isRunning) return
		val text = message.string
		traveler.onMessage(text)
		warp.onMessage(text)
		digs?.onMessage(text)
		if (overlay) return
		islandTrip.onMessage(text, System.currentTimeMillis())
		wayOut.onMessage(text, System.currentTimeMillis())
		onChat(text)
	}

	/** A server chat line, also one another mod hides (`GAME_CANCELED`): the player's death. */
	fun onServerLine(text: String) {
		if (isRunning && deathWatch.onMessage(text, tick)) LOGGER.info("Auto Fairy Souls: {}", BotChat.plain(text))
	}

	/** Chat of the server and of players: only the failsafe's checks. */
	fun onChat(text: String) {
		if (!isRunning) return
		val result = failsafe.onChat(text) ?: return
		if (result.stops) stop(result.message, BotStopCause.FAILSAFE) else announce(result.message)
	}

	fun onTick(client: Minecraft) {
		alert.tick(client)
		while (toggleKey.consumeClick()) {
			if (isRunning) stop("stopped by keybind", BotStopCause.USER) else MacroLauncher.startOrCancel(client, MacroLauncher.fairySouls)
		}
		askForProfile(client)
		// Also after the end: a menu that comes late is still closed.
		countWalk.tick()
		exchange?.tick()
		SoulMarks.onTick(client)
		SoulProbe.onTick(client)
		val run = run ?: return
		val config = config()
		if (config == null || !config.autoFairySoulsModuleEnabled) return stop("module disabled", BotStopCause.USER)
		// In the tick it arrives the trip expects nothing any more, but the teleport was its own.
		val expected = islandTrip.expectsMove
		islandTrip.tick(System.currentTimeMillis())
		if (tripPending && islandTrip.state == IslandTrip.State.FAILED && islandTrip.failure?.isFailsafe == true) {
			failsafe.record("island trip", islandTrip.failureText, "stop")
			return stop(islandTrip.failureText, BotStopCause.FAILSAFE)
		}
		// Every `/warp` and the way back from a death or a restart may change the server.
		val moved = isWarping || isComingBack || expected || islandTrip.expectsMove
		if (moved) failsafe.allowTeleports()
		// On the island of the next portal: right after the world change the tab list may still have named the old one.
		if (expected && isGoing && !islandTrip.expectsMove) failsafe.adoptLocation()
		val player = client.player
		if (player == null || client.level == null) {
			if (!moved && !islandTrip.skipsGuards) return stop("no player", BotStopCause.FAILSAFE)
			if (isComingBack) comeBack() else if (!isGoing) {
				traveler.tick(client)
				tickWayOut()
			}
			return
		}
		if (EtherwarpWaypointAssist.isActive) return stop("the etherwarp waypoint assist took over", BotStopCause.USER)
		screenStop(client, moved)?.let { (reason, cause) -> return stop(reason, cause) }
		watchJumps(player, moved)
		when (deathWatch.check(tick, isDying(player))) {
			DeathWatch.Verdict.DEATH -> died()
			DeathWatch.Verdict.FOREIGN -> {
				failsafe.record("teleport", deathWatch.reason, "stop")
				return stop(deathWatch.reason, BotStopCause.FAILSAFE)
			}
			DeathWatch.Verdict.WAITING -> {
				failsafe.resetPosition()
				guard(player, moveGuards = false)
				return
			}
			DeathWatch.Verdict.NOTHING -> if (player.isDeadOrDying && !isComingBack) died()
		}
		if (!guard(player, moveGuards = !(moved || isComingBack))) return
		if (isComingBack) {
			if (comeBack() && !isGoing) run.tick()
			return
		}
		if (!moved && SkyBlockProfile.id != profile) return stop("the SkyBlock profile changed", BotStopCause.END)
		if (tripPending && !isGoing) onTripEnd(player)
		if (isGoing && islandTrip.expectsMove) {
			// The keys are up before the teleport, and the next world is none of the traveler's.
			if (traveler.phase != Traveler.Phase.IDLE) traveler.stop()
			// The camera of the last steps onto a portal.
			HumanRotation.onTick(player)
			return
		}
		// Hypixel said no: it waits, and stays afloat meanwhile.
		if (isGoing && traveler.phase == Traveler.Phase.IDLE) traveler.hold()
		leastAir = minOf(leastAir, player.airSupply)
		leastHealth = minOf(leastHealth, player.health)
		HumanRotation.onTick(player)
		traveler.tick(client)
		tickWayOut()
		tickMoves(client, player)
		client.level?.let { warp.tick(client, player, EtherwarpRays.levelCells(it), tick) }
		if (warp.isForeign && warp.trip != null) {
			deathWatch.onJump(warp.problem, tick)
			hold()
			return
		}
		digs?.tick()
		if (traveler.status == Traveler.Status.FAILED && traveler.failure?.isFailsafe == true) {
			if (islandTrip.expectsMove) return takenAway("a late warp")
			// Falling to one's death is a bad fall first: the chat may still say so.
			deathWatch.onJump(traveler.failureText, tick)
			traveler.hold()
			return
		}
		// Its keys, hotbar slot and camera until the body is out and safe.
		if (traveler.phase == Traveler.Phase.LAVA) return
		// The trip to an island waits for its moment, or walks to a portal.
		if (isGoing || takesBreak(run)) return
		run.tick()
		if (run.isDone) stop(run.problem.ifEmpty { "nothing left to go to" }, BotStopCause.END)
	}

	/** A `/warp` on the way to a soul or out of a dead end has the player: a jump and another server of the island are its own. */
	private val isWarping: Boolean get() = traveler.isScrolling || wayOut.expectsMove(System.currentTimeMillis())

	private fun tickWayOut() {
		if (wayOut.isActive && wayOut.tick(System.currentTimeMillis()) == SoulBody.Exit.OUT) landed()
	}

	/** A `/warp` ended here, maybe on another server of the island: the run goes on from here. */
	private fun landed() {
		last = null
		failsafe.resetPosition()
		failsafe.adoptLocation()
	}

	/** The failsafe's own checks; false when one of them has stopped the run. */
	private fun guard(player: LocalPlayer, moveGuards: Boolean): Boolean {
		// For a moment after a world change the inventory is empty and the island the old one.
		if (islandTrip.skipsGuards) return true
		val problem = failsafe.check(player, moveGuards, nearbyPlayers = false) ?: return true
		stop(problem, BotStopCause.FAILSAFE)
		return false
	}

	private fun takesBreak(run: IslandRun): Boolean {
		if (breaks.isOn(tick)) return true
		if (!run.isBetween) return false
		val length = breaks.begin(tick) ?: return false
		announce("break for ${length / 20} s.")
		traveler.hold()
		return true
	}

	// ── Deaths and restarts ───────────────────────────────────────────

	/** After a death or a restart, until the player stands on an island again. */
	private val isComingBack: Boolean get() = awayTick != NEVER

	private fun ownTeleport(tick: Long): Boolean = traveler.ownTeleport(tick) || warp.ownTeleport(tick)

	/** A jump the bot did not make: a death, or a reason to stop once the chat has not said so ([DeathWatch]). */
	private fun watchJumps(player: LocalPlayer, moved: Boolean) {
		val before = last
		val here = player.position()
		last = here
		if (moved || before == null || before.distanceTo(here) <= JUMP_BLOCKS || ownTeleport(tick)) return
		deathWatch.onJump(String.format(Locale.ROOT, "unexpected teleport (%.1f blocks) not caused by the bot", before.distanceTo(here)), tick)
		moves?.stop("something took it off the way")
		warp.stop()
		digs?.stop("something took it off the way")
		letBodyGo()
		traveler.hold()
	}

	/** On the way to a death: falling, or in lava or on fire after it. */
	private fun isDying(player: LocalPlayer): Boolean =
		player.isInLava || player.isOnFire || !player.onGround() && !player.isInWater && player.deltaMovement.y < 0.0

	private fun died() {
		if (isComingBack) return
		LOGGER.info("Auto Fairy Souls: died at {} on the way to {}", last, run?.souls?.current?.id)
		away()
		islandTrip.onAway()
		run?.onDeath()
	}

	/** An announced restart, or a `/warp` nobody waited for any more, took the player somewhere else. */
	private fun takenAway(why: String) {
		if (isComingBack) return
		LOGGER.info("Auto Fairy Souls: moved off {}: {}", LocationTracker.currentIsland, why)
		away()
		run?.onAway()
	}

	private fun away() {
		awayTick = tick
		deathWatch.clear()
		failsafe.allowTeleports()
		traveler.hold()
	}

	/** Waits until the player stands on an island again; true once they do. Whether it is the right one is for [IslandRun]. */
	private fun comeBack(): Boolean {
		val waited = tick - awayTick
		if (waited > RESPAWN_TICKS) {
			failsafe.record("way back", "not back after ${RESPAWN_TICKS / 20} s", "stop")
			stop("you are not back on an island after ${RESPAWN_TICKS / 20} s", BotStopCause.FAILSAFE)
			return false
		}
		if (waited < SETTLE_TICKS || islandTrip.skipsGuards || !isKnown(LocationTracker.currentIsland) || !isStanding) return false
		awayTick = NEVER
		deathWatch.clear()
		last = null
		failsafe.resetPosition()
		failsafe.adoptLocation()
		islandTrip.onBack(System.currentTimeMillis())
		return true
	}

	private val isStanding: Boolean get() = Minecraft.getInstance().player?.let { !it.isDeadOrDying && (it.onGround() || it.isInWater) } == true

	override val isBack: Boolean get() = here == island && isStanding

	// ── From island to island ─────────────────────────────────────────

	private val isGoing: Boolean get() = islandTrip.state == IslandTrip.State.GOING

	override val here: IslandType?
		get() {
			if (isComingBack || islandTrip.skipsGuards || Minecraft.getInstance().player?.isDeadOrDying != false) return null
			return LocationTracker.currentIsland.takeIf(::isKnown)
		}

	override fun souls(island: IslandType): IslandSouls = FairySoulTracker.souls(island)

	override fun travel(target: IslandTrip.Target) {
		hold()
		tripPending = true
		islandTrip.start(target, System.currentTimeMillis())
	}

	override val travel: IslandTrip.State get() = islandTrip.state
	override val travelFailure: IslandTrip.Failure? get() = islandTrip.failure
	override val travelProblem: String get() = islandTrip.failureText

	private fun onTripEnd(player: LocalPlayer) {
		tripPending = false
		val leg = partGoal
		partGoal = null
		if (islandTrip.state == IslandTrip.State.ARRIVED) {
			// This island, server and hotbar from now on.
			failsafe.start(player, failsafeOptions())
			last = null
			traveler.hold()
			if (leg != null) walk(leg)
		} else if (leg != null) {
			partProblem = islandTrip.failureText
			// A fight is over some time; everything else would be the same for the next soul there.
			if (islandTrip.failure != IslandTrip.Failure.BLOCKED) closedParts[leg.part.label] = partProblem
		}
	}

	override fun stepAside() {
		asideTick = tick
		hold()
		val here = LocationTracker.currentIsland
		val pocket = Warps.pocket(here, x, y, z)
		val places = Warps.on(here).filter { it.usable }.mapNotNull { it.landing } + FairySouls.on(here).map { it.place }
		val quiet = places.filter { it.distance(x, y, z) >= ASIDE_BLOCKS && Warps.pocket(here, it.x, it.y, it.z) === pocket }.minByOrNull { it.distance(x, y, z) } ?: return
		traveler.goTo(TravelGoal.Near(quiet.x, quiet.y, quiet.z, NEAR_RADIUS), "a quieter place")
	}

	override val isAside: Boolean
		get() = tick - asideTick > ASIDE_TICKS || traveler.status == Traveler.Status.ARRIVED || traveler.status == Traveler.Status.FAILED || traveler.phase == Traveler.Phase.HOLDING

	override fun collect(island: IslandType): SoulRun {
		this.island = island
		return SoulRun(this, readsCounts = false)
	}

	override fun collected(island: IslandType, run: SoulRun) = SoulMarks.show(island, run.leftOut)

	override fun unspent(foundNow: Int): Int = TiaExchange.unspent(FairySoulTracker.foundInAll, foundNow)

	override fun visitTia(): TiaVisit {
		val exchange = TiaExchange { LOGGER.info(it) }
		this.exchange = exchange
		return TiaVisit(TiaInGame(this, traveler, exchange))
	}

	// ── What the run does ─────────────────────────────────────────────

	override val tick: Long get() = HotbarSwapGuard.currentTick()
	override val x: Double get() = Minecraft.getInstance().player?.x ?: 0.0
	override val y: Double get() = Minecraft.getInstance().player?.y ?: 0.0
	override val z: Double get() = Minecraft.getInstance().player?.z ?: 0.0
	override val cell: Long?
		get() {
			spot?.let { return it.cell }
			val client = Minecraft.getInstance()
			val player = client.player ?: return null
			return SoulStands.cellOf(EtherwarpRays.levelCells(client.level ?: return null), player.x, player.y, player.z)
		}

	override fun status(): IslandSouls = FairySoulTracker.souls(island)

	override fun readCounts() {
		askedAt = System.currentTimeMillis()
		asked = if (run?.state == IslandRun.State.COUNT) chosen else setOf(island)
		countWalk.start()
	}

	override fun stopReading() = countWalk.cancel()

	override val counts: SoulCountWalk.Result get() = countWalk.result
	override val countsProblem: String get() = countWalk.problem

	override val trip: SoulBody.Trip
		get() = warp.trip ?: when (moves?.state) {
			BodySteps.State.RUNS -> SoulBody.Trip.RUNNING
			BodySteps.State.THERE -> SoulBody.Trip.ARRIVED
			BodySteps.State.FAILED -> SoulBody.Trip.FAILED
			null -> when {
				partProblem.isNotEmpty() || traveler.status == Traveler.Status.FAILED -> SoulBody.Trip.FAILED
				traveler.status == Traveler.Status.ARRIVED -> SoulBody.Trip.ARRIVED
				else -> SoulBody.Trip.RUNNING
			}
		}
	override val tripProblem: String
		get() = warp.problem.takeIf { warp.trip != null } ?: moves?.problem ?: partProblem.ifEmpty { if (traveler.failure == Traveler.Failure.NO_WAY) "no way there" else traveler.failureText }
	override val hasNoWay: Boolean get() = partProblem.isEmpty() && traveler.failure == Traveler.Failure.NO_WAY
	override val isShutOff: Boolean get() = partProblem.isEmpty() && traveler.isShutOff

	override fun goNear(soul: FairySoul) = setOut(Leg(soul, soul.near, TravelGoal.Near(soul.place.x, soul.place.y, soul.place.z, NEAR_RADIUS)))

	override fun goAlong(soul: FairySoul, at: BlockPos, isExact: Boolean) {
		LOGGER.info("Auto Fairy Souls: on the known way to {}, next {} from {} {} {}", soul.id, at.toShortString(), x.toInt(), y.toInt(), z.toInt())
		val goal = if (isExact) TravelGoal.AnyOf(LongOpenHashSet.of(at.asLong())) else TravelGoal.Near(at.x + 0.5, at.y.toDouble(), at.z + 0.5, NEAR_RADIUS)
		setOut(Leg(soul, at, goal, isKnown = true))
	}

	/** On foot, or first by a trip to the closed part of the island it is in. */
	private fun setOut(leg: Leg) {
		stand = null
		leaveSpot()
		noWay.clear()
		goals = emptySet()
		partProblem = ""
		val target = leg.part
		if (isInPart(target)) return walk(leg)
		val problem = closedParts[target.label] ?: islandTrip.blocker(target, System.currentTimeMillis()).orEmpty()
		if (problem.isEmpty()) {
			travel(target)
			partGoal = leg
		} else if (leg.isKnown) {
			// No warp leads there, but somebody came this way on foot.
			walk(leg)
		} else {
			partProblem = problem
		}
	}

	private fun part(soul: FairySoul) = IslandTrip.Target(soul.island, soul.place)

	private fun isInPart(target: IslandTrip.Target): Boolean = Warps.pocket(target.island, x, y, z) === target.pocket

	private fun walk(leg: Leg) = traveler.goTo(leg.goal, label(leg.soul))

	override fun isLoaded(at: BlockPos): Boolean = Minecraft.getInstance().level?.let { LoadedChunks.get(it, at.x shr 4, at.z shr 4) } != null

	override fun move(points: List<BodyStep>) {
		traveler.stop()
		warp.stop()
		endDig()
		air = AirGauge()
		moves = BodySteps(points)
		LOGGER.info("Auto Fairy Souls: by itself from {} {} {} to {}", x.toInt(), y.toInt(), z.toInt(), points.joinToString { "${it.x} ${it.y} ${it.z}" })
	}

	override fun etherwarp(onto: BlockPos) {
		traveler.stop()
		endDig()
		// The sneak key stays down in between: it may be what holds the body on a ladder.
		moves = null
		WalkKeys.deactivate()
		warp.begin(onto)
		LOGGER.info("Auto Fairy Souls: etherwarps from {} {} {} onto {}", format(x), format(y), format(z), onto.toShortString())
	}

	override fun dig(step: SoulStep.Dig) {
		// In the water the last move keeps the body where it is.
		if (moves == null) hold()
		warp.stop()
		digs = DigSteps(step, DigHands)
		LOGGER.info("Auto Fairy Souls: {} from {} {} {}: {}", if (step.isBoom) "blows up" else "digs", format(x), format(y), format(z), step.blocks.joinToString { "${it.toShortString()} ${DigHands.name(it)}" })
	}

	override val digging: DigSteps.State get() = digs?.state ?: DigSteps.State.FAILED
	override val digProblem: String get() = digs?.problem ?: "it was let go"
	override val hasBoom: Boolean get() = Minecraft.getInstance().player?.let(DigHands::hasBoom) == true

	/** The attack key is up again, and that is over. */
	private fun endDig() {
		val digs = digs ?: return
		LOGGER.info("Auto Fairy Souls: digging: {}", digs.problem.ifEmpty { digs.state.name.lowercase() })
		this.digs = null
		DigHands.letGo()
	}

	private fun tickMoves(client: Minecraft, player: LocalPlayer) {
		val moves = moves ?: return
		val level = client.level ?: return
		readBody(level, player)
		air.sample(player.airSupply, body.eyesUnder)
		body.air = air.ticks
		moves.update(EtherwarpRays.levelCells(level), body, LiquidPhysics.read(player, body.physics.speed), !HumanRotation.isActive || HumanRotation.isSettled(player))
		if (!moves.yaw.isNaN()) HumanRotation.setTarget(player, moves.yaw, if (moves.pitch.isNaN()) player.xRot else moves.pitch, durationMs = EntityClick.AIM_MS)
		press(moves.keys)
		AutomationInput.sneak = moves.keys.sneak || digs == null && moves.state == BodySteps.State.THERE && ducks(level, player)
	}

	/** Where the last move ended, in water no deeper than a body crouches in: only that far down the soul's head is in free sight. */
	private fun ducks(level: ClientLevel, player: LocalPlayer): Boolean {
		if (body.water <= 0.0 || body.water > 1.0) return false
		val box = run?.souls?.current?.let(::find)?.boundingBox ?: return false
		// The sneak key sinks it to the ground.
		return SoulStands.isClearCrouched(EntityClick.sight(level, player), Vec3(player.x, floor(player.y), player.z), box)
	}

	private fun readBody(level: ClientLevel, player: LocalPlayer) =
		body.read(player, WalkPhysics.read(player), level.getBlockState(player.blockPosBelowThatAffectsMyMovement).block.friction.toDouble(), 0.0, 0.0, Float.NaN)

	override fun goInReach(soul: FairySoul) = traveler.goTo(TravelGoal.Near(soul.at.x + 0.5, soul.at.y.toDouble(), soul.at.z + 0.5, REACH_RADIUS), label(soul))

	override fun sees(soul: FairySoul): Boolean = find(soul) != null

	override fun goToStand(soul: FairySoul, stand: SoulBody.Stand, without: Set<Long>): Boolean {
		val client = Minecraft.getInstance()
		val level = client.level ?: return false
		val player = client.player ?: return false
		// It may be loaded behind the wall to another part of the island.
		if (!isInPart(part(soul))) return false
		val box = find(soul)?.boundingBox ?: return false
		if (trip == SoulBody.Trip.FAILED && hasNoWay) noWay += goals
		val cells = EtherwarpRays.levelCells(level)
		val sight = EntityClick.sight(level, player)
		val found = when (stand) {
			SoulBody.Stand.MIDDLE, SoulBody.Stand.PART_MIDDLE -> emptyMap()
			SoulBody.Stand.SPOT, SoulBody.Stand.PART_SPOT -> SoulSpots(cells, sight, box).find(without + noWay, stand.isClear)
			SoulBody.Stand.HOP, SoulBody.Stand.PART_HOP -> SoulSpots(cells, sight, box).findHops(WalkPhysics.read(player), without + noWay, stand.isClear)
		}
		val stands = if (stand.isExact) LongOpenHashSet(found.keys) else SoulStands.find(cells, sight, box, without, stand.isClear)
		if (stands.isEmpty()) return false
		leaveSpot()
		spots = found
		goals = stands
		partProblem = ""
		traveler.goTo(TravelGoal.AnyOf(stands), label(soul))
		return true
	}

	/**
	 * After the way to an exact spot: crouched, with the camera at rest, one tick of a key after the other ([SpotSteps]), and up
	 * again for a spot that needs that.
	 */
	override fun step(soul: FairySoul): Boolean {
		letGo()
		val client = Minecraft.getInstance()
		val player = client.player ?: return false
		val level = client.level ?: return false
		val box = find(soul)?.boundingBox ?: return false
		val cells = EtherwarpRays.levelCells(level)
		val spot = spot ?: spotAt(cells, player)?.also { spot = it } ?: return false
		val sight = EntityClick.sight(level, player)
		press(NO_KEYS)
		AutomationInput.sneak = !isPlaced || spot.sneaks
		if (isPlaced) return player.isCrouching == spot.sneaks
		if (!HumanRotation.isActive) lookFrom(player, sight, spot, box)
		if (!player.isCrouching || !HumanRotation.isSettled(player)) return false
		val places = SoulSpots(cells, sight, box)
		readBody(level, player)
		val keys = spotSteps.keys(cells, body, spot.x, spot.z) { x, y, z -> if (spot.hops) places.hop(x, y, z, body.physics, spot.isClear) != null else places.sees(x, y, z, spot.sneaks, spot.isClear) }
		if (spotSteps.isThere) {
			isPlaced = true
			// The click takes its own aim, from where the feet really are.
			HumanRotation.clear()
		}
		if (spotSteps.isStuck) HumanRotation.setTarget(player, player.yRot + spotSteps.turn, player.xRot, durationMs = EntityClick.AIM_MS)
		press(keys)
		return false
	}

	override val isOffSpot: Boolean
		get() {
			val player = Minecraft.getInstance().player ?: return false
			return player.isInLava || moves?.state == BodySteps.State.FAILED || spot?.let { player.y < it.y - FALLEN_BLOCKS } == true
		}

	/** The spot of the cell the feet arrived in, or the nearest one. */
	private fun spotAt(cells: WarpCells, player: LocalPlayer): SoulSpot? =
		spots[SoulStands.cellOf(cells, player.x, player.y, player.z)] ?: spots.values.minByOrNull { player.distanceToSqr(it.x, it.y, it.z) }

	private fun lookFrom(player: LocalPlayer, sight: SoulSight, spot: SoulSpot, box: AABB) {
		val eyes = Vec3(spot.x, spot.y + if (spot.sneaks) EtherwarpRays.SNEAK_EYE_HEIGHT else WalkCells.EYE_HEIGHT, spot.z)
		EntityClick.lookAt(player, eyes, SoulStands.aim(sight, eyes, box) ?: box.center)
	}

	/** A key of [step] or [hop] is down for one tick, whatever comes in between. */
	private fun letGo() {
		if (spot != null) press(NO_KEYS)
	}

	private fun press(keys: PadKeys.Keys) {
		if (!WalkKeys.active) WalkKeys.activate()
		WalkKeys.release()
		WalkKeys.forward = keys.forward > 0
		WalkKeys.back = keys.forward < 0
		WalkKeys.left = keys.left > 0
		WalkKeys.right = keys.left < 0
		WalkKeys.jump = keys.jump
		WalkKeys.sprint = keys.sprint
	}

	/** Keys and sneak of [step], [hop], [move], [etherwarp] and [dig] are let go, and that is over. */
	private fun leaveSpot() {
		warp.stop()
		endDig()
		spots = emptyMap()
		if (spot == null && moves == null) return
		spot = null
		moves?.let { LOGGER.info("Auto Fairy Souls: by itself: {} at {} {} {}, least air {}, least health {}", it.problem.ifEmpty { it.state.name.lowercase() }, x.toInt(), y.toInt(), z.toInt(), leastAir, leastHealth) }
		moves = null
		spotSteps = SpotSteps()
		isPlaced = false
		isHopping = false
		letBodyGo()
	}

	private fun letBodyGo() {
		WalkKeys.deactivate()
		AutomationInput.sneak = false
	}

	override fun click(soul: FairySoul): SoulBody.Click {
		letGo()
		val client = Minecraft.getInstance()
		val entity = find(soul) ?: return SoulBody.Click.NO_STAND
		val click = if (spot?.hops == true) hop(client, entity) else EntityClick.tick(client, entity)
		if (click == SoulBody.Click.SENT) noteClick(client, soul, entity)
		return click
	}

	/** Which clicks Hypixel answers is only known from the game: all there is to tell them apart. */
	private fun noteClick(client: Minecraft, soul: FairySoul, entity: Entity) {
		val player = client.player ?: return
		val level = client.level ?: return
		val hit = client.hitResult?.location?.subtract(entity.position())
		LOGGER.info(
			"Auto Fairy Souls click on {}: feet {} {} {}, crouched {}, ground {}, yaw {} pitch {}, {} from the eyes, on the stand at {}, head in sight {}, item {}",
			soul.id, format(player.x), format(player.y), format(player.z), player.isCrouching, player.onGround(), format(player.yRot.toDouble()), format(player.xRot.toDouble()),
			format(sqrt(entity.boundingBox.distanceToSqr(player.eyePosition))), hit?.let { "${format(it.x)} ${format(it.y)} ${format(it.z)}" }.orEmpty(),
			SoulStands.isClear(EntityClick.sight(level, player), player.eyePosition, entity.boundingBox), BuiltInRegistries.ITEM.getKey(player.mainHandItem.item),
		)
	}

	private fun format(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

	/** A jump on the spot, with the camera already where the soul comes under the crosshair on the way, and the click as soon as it does. */
	private fun hop(client: Minecraft, entity: Entity): SoulBody.Click {
		val player = client.player ?: return SoulBody.Click.NOT_YET
		val level = client.level ?: return SoulBody.Click.NOT_YET
		if (!EntityClick.selectSlot(player)) return SoulBody.Click.NOT_YET
		// The next tick's pick is from where the body is now.
		if (!player.onGround()) return EntityClick.clickOn(client, player, entity, player.raycastHitResult(1.0f, player))
		if (isHopping) {
			// Pressed in the last tick, or down again: once more from the start.
			isHopping = false
			HumanRotation.clear()
			return SoulBody.Click.NOT_YET
		}
		if (HumanRotation.isActive) {
			if (!HumanRotation.isSettledPrecise(player)) return SoulBody.Click.NOT_YET
			isHopping = true
			press(PadKeys.Keys(0, 0, jump = true))
			return SoulBody.Click.NOT_YET
		}
		val hop = SoulSpots(EtherwarpRays.levelCells(level), EntityClick.sight(level, player), entity.boundingBox).hop(player.x, player.y, player.z, WalkPhysics.read(player), spot?.isClear == true) ?: return SoulBody.Click.NO_SIGHT
		HumanRotation.setTarget(player, hop.yaw, hop.pitch, durationMs = EntityClick.AIM_MS)
		return SoulBody.Click.NOT_YET
	}

	override val clickDropped: Boolean get() = EntityClick.isDropped

	override fun getOut(souls: List<FairySoul>) {
		wayOut.begin(souls.map { WarpPlace(it.near.x + 0.5, it.near.y.toDouble(), it.near.z + 0.5) }, System.currentTimeMillis())
		LOGGER.info("Auto Fairy Souls: stuck at {} {} {}, way out {}", x.toInt(), y.toInt(), z.toInt(), wayOut.statusLine())
	}

	override val exit: SoulBody.Exit get() = wayOut.state
	override val exitProblem: String get() = wayOut.problem

	override fun hold() {
		stand = null
		leaveSpot()
		leastAir = Int.MAX_VALUE
		leastHealth = Float.MAX_VALUE
		noWay.clear()
		if (partGoal != null) {
			islandTrip.stop()
			tripPending = false
		}
		partGoal = null
		partProblem = ""
		wayOut.cancel()
		traveler.hold()
		HumanRotation.clear()
	}

	override fun say(text: String) = announce(text)

	/** For the first tests in the game: what a soul is, and what it took. */
	override fun taken(soul: FairySoul, by: SoulEvidence, clicks: Int, ticks: Long) {
		if (!SoulProbe.isOn) return
		val entity = stand
		val player = Minecraft.getInstance().player
		LOGGER.info(
			"Fairy Soul taken: {} {} after {} clicks and {} ticks; {} texture {} (known {}), offset {}, {} blocks from the eyes, answer {} ticks after the click, least air {}, least health {}",
			soul.id, by, clicks, ticks, entity?.let { BuiltInRegistries.ENTITY_TYPE.getKey(it.type) }, entity?.let(EspSkins::textureOf), entity?.let(EspSkins::textureOf) in SoulStand.TEXTURES,
			entity?.let { String.format(Locale.ROOT, "%.2f %.2f %.2f", it.x - soul.at.x, it.y - soul.at.y, it.z - soul.at.z) },
			if (entity == null || player == null) null else AutomationDebug.d2(sqrt(entity.boundingBox.distanceToSqr(player.eyePosition))), EntityClick.ticksSince, leastAir, leastHealth,
		)
	}

	private fun find(soul: FairySoul): Entity? {
		val level = Minecraft.getInstance().level ?: return null
		stand?.takeIf { it.isAlive && level.getEntity(it.id) === it && SoulStand.isAt(it, soul, FairySouls.on(island)) }?.let { return it }
		return SoulStand.find(level, soul, FairySouls.on(island)).also { stand = it }
	}

	private fun label(soul: FairySoul): String = "the Fairy Soul at ${soul.at.x} ${soul.at.y} ${soul.at.z}"

	// ── Safety ────────────────────────────────────────────────────────

	private fun failsafeOptions() = BotFailsafe.Options(
		// Nothing heals it, and a death is part of the run.
		lowHealthFraction = 0.0,
		expectedMove = { tick -> ownTeleport(tick) },
		forcedRotationDegrees = BotFailsafe.DEFAULT_FORCED_ROTATION_DEGREES,
		heldSlot = true,
		stayOnIsland = true,
		stayOnServer = true,
		stopOnWorldChange = true,
		chatStaff = true,
		chatNameMention = true,
		chatTriggers = listOf(BotFailsafe.ChatTrigger.inventoryFull(stops = false, message = "your inventory is full.")),
	)

	private fun screenStop(client: Minecraft, moved: Boolean): Pair<String, BotStopCause>? {
		val screen = client.gui.screen() ?: return null
		// The chat the command was typed in closes right after it.
		if (screen is ChatScreen && tick - startTick <= CHAT_CLOSE_TICKS) return null
		val own = BotScreenPolicy.isOwnMenu(screen, BotOwnInput.msSincePress())
		val kind = BotScreenPolicy.kindOf(screen)
		val cause = BotScreenPolicy.stopCause(kind, travelling = isGoing && !islandTrip.steers, hopping = moved, expectedMenu = countWalk.expects(screen) || exchange?.expects(screen) == true, ownMenu = own) ?: return null
		return BotScreenPolicy.stopReason(screen, cause) to cause
	}

	private fun onTravelEvent(event: Traveler.Event) {
		if (event.kind == "SCROLL") landed()
		if (event.kind in REPORTED) LOGGER.info("Auto Fairy Souls trip {}: {}", event.kind, event.detail)
	}

	private fun announce(message: String) {
		Minecraft.getInstance().player?.sendSystemMessage(
			Component.literal("[$LABEL] ").withStyle(ChatFormatting.GOLD).append(Component.literal(message).withStyle(ChatFormatting.WHITE)),
		)
	}

	private fun showTitle(title: String, subtitle: String) {
		val hud = Minecraft.getInstance().gui.hud
		hud.setTimes(5, TITLE_STAY_TICKS, 10)
		hud.setSubtitle(Component.literal(subtitle).withStyle(ChatFormatting.WHITE))
		hud.setTitle(Component.literal(title).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD))
	}

	/** The run's part of `/xclipsen dev fairysouls status`. */
	fun statusLine(): String {
		val run = run
		val souls = run?.souls
		return "running=$isRunning, islands=${run?.statusText() ?: "-"}, state=${souls?.state ?: "-"}, soul=${souls?.current?.id ?: "-"}, now=${run?.foundNow ?: 0}, before=${souls?.foundBefore ?: 0}, " +
			"leftOut=[${souls?.leftOut?.joinToString { "${it.soul.id}: ${it.reason}" }.orEmpty()}], menu=${countWalk.statusText()}, tia=${exchange?.statusText() ?: "-"}, comingBack=$isComingBack, " +
			"break=${if (breaks.isOn(tick)) "${breaks.left(tick)}t" else "-"}, blocker=${startBlocker() ?: "-"}, lastStop=$lastStop | island trip: ${islandTrip.statusLine()} | travel: ${traveler.statusLine()} | wayOut: ${wayOut.statusLine()} | " +
			"failsafe: ${failsafe.statusLine(isRunning, hopping = isComingBack || islandTrip.expectsMove, botGuards = listOf("server screen", "island trip"))}"
	}

	private const val NEVER = Long.MIN_VALUE

	/** A count of the game's this old is good enough to start with. */
	private const val COUNT_FRESH_MS = 600_000L
	private const val PROFILE_TICKS = 160
	private const val NEAR_RADIUS = 2.5

	/** Blocks from the feet: the reach, and the eyes above them. */
	private const val REACH_RADIUS = 5.5

	/** The failsafe's own limit for a teleport. */
	private const val JUMP_BLOCKS = 6.0

	/** This far below its spot the body fell off it: more than a step, less than a block. */
	private const val FALLEN_BLOCKS = 0.75
	private const val SETTLE_TICKS = 40L
	private const val RESPAWN_TICKS = 600L
	private const val CHAT_CLOSE_TICKS = 5

	/** Out of a fight: so far away, or so long on the way. */
	private const val ASIDE_BLOCKS = 30.0
	private const val ASIDE_TICKS = 600L
	private const val TITLE_STAY_TICKS = 60
	private val NO_KEYS = PadKeys.Keys(0, 0)
	private val REPORTED = setOf("FALL", "STALL", "LAVA_IN", "LAVA_OUT", "SCROLL")
}
