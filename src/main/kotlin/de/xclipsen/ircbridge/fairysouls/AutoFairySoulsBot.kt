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
import de.xclipsen.ircbridge.WaypointFeature
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenKeys
import de.xclipsen.ircbridge.automation.AotvItems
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
import de.xclipsen.ircbridge.automation.travel.LiquidPhysics
import de.xclipsen.ircbridge.automation.travel.PadKeys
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
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.tags.FluidTags
import net.minecraft.world.entity.Entity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Locale
import kotlin.math.sqrt

/**
 * The module Auto Fairy Souls (docs/auto-fairy-souls.md): goes to the Fairy Souls the player's profile still misses on the
 * island they are on and right-clicks them. What to do next is [SoulRun]'s; this is its [SoulBody] in the game: the shared
 * [Traveler] with its `/warp`s leads there, [SoulStands] says from where a soul can be clicked, the camera is
 * [HumanRotation]'s and the click vanilla's own ([AutomationInput]), only with the soul's armor stand under the crosshair.
 * [FairySoulTracker] reads the answers and the counts.
 *
 * No fighting and no healing: a death is part of it ([DeathWatch]), and it goes on where it was if that is still the same
 * island. [BotFailsafe] guards the rest. Client thread.
 */
internal object AutoFairySoulsBot : SoulBody {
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

	private var run: SoulRun? = null
	val isRunning: Boolean get() = run != null
	private var island = IslandType.NONE
	private var profile: String? = null
	private var startTick = 0L
	private var startSlot = 0
	private var lastStop = "-"

	/** When the counts were last asked for, and the way through the menus; it stays after the end, to close a menu that comes late. */
	private var askedAt = 0L
	private val countWalk = SoulCountWalk { (FairySoulTracker.countedAt(island) ?: 0L) >= askedAt }

	/** The last tick's place, to see a jump before [BotFailsafe] judges it. */
	private var last: Vec3? = null
	private var deathTick = NEVER

	/** The armor stand of the soul it is after, and the tick of the last click on it. */
	private var stand: Entity? = null
	private var clickTick = -1L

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

	/** Waiting for the profile's id before a start ([askProfile]). */
	private var asking: Asking? = null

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

	val doing: String get() = if (breaks.isOn(tick)) "On a break" else run?.state?.label ?: "Off"
	val soulLabel: String? get() = run?.current?.at?.let { "${it.x} ${it.y} ${it.z}" }

	val countLabel: String get() = FairySoulTracker.souls(island).label

	// ── Start and stop ─────────────────────────────────────────────────

	/** Why it cannot start now (a sentence without the final full stop), or null. */
	fun startBlocker(): String? {
		val config = config() ?: return "config unavailable"
		if (Minecraft.getInstance().player == null) return "join a world first"
		val here = LocationTracker.currentIsland
		return when {
			!config.autoFairySoulsModuleEnabled -> "enable the Auto Fairy Souls module first"
			EtherwarpWaypointAssist.isActive -> "wait until the etherwarp waypoint assist has finished"
			here !in FairySouls.islands -> "no Fairy Souls with a fixed place here, go to an island that has some"
			FairySoulTracker.souls(here).left == 0 -> "all Fairy Souls with a fixed place here are found"
			else -> null
		}
	}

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
		profile = SkyBlockProfile.id
		startTick = tick
		startSlot = player.inventory.selectedSlot
		last = null
		deathTick = NEVER
		deathWatch.clear()
		stand = null
		clickTick = -1L
		SoulMarks.clear()
		failsafe.start(player, failsafeOptions())
		AutomationInput.activate()
		if (AutomationDebug.sink == null) AutomationDebug.sink = trace
		traveler.options = TravelOptions(scrolls = true)
		wayOut.reset()
		breaks.start(tick, config.autoFairySoulsBreaksEnabled)
		val counted = FairySoulTracker.countedAt(island)
		val status = FairySoulTracker.souls(island)
		val isOld = status.left == null || counted == null || System.currentTimeMillis() - counted > COUNT_FRESH_MS
		run = SoulRun(this, readsCounts = isOld)
		LOGGER.info("Auto Fairy Souls started on {}: {} found, {} missing, {} unsure, left {}, reads the menu {}", island, status.found.size, status.missing.size, status.unsure.size, status.left, isOld)
		announce("started on ${islandName()}. Dying costs coins from your purse: coins in the bank are safe.")
		return null
	}

	fun stop(reason: String, cause: BotStopCause, disconnect: Boolean = false) {
		val run = run ?: return
		val summary = run.summary(islandName())
		if (!disconnect) SoulMarks.show(island, run.leftOut)
		this.run = null
		lastStop = reason
		countWalk.cancel()
		traveler.stop()
		leaveSpot()
		noWay.clear()
		goals = emptySet()
		wayOut.cancel()
		AutomationInput.deactivate()
		HumanRotation.clear()
		if (cause != BotStopCause.USER) StayAfloat.begin()
		if (AutomationDebug.sink === trace) AutomationDebug.sink = null
		LOGGER.info("Auto Fairy Souls stopped ({}) after {} s: {}. {}", cause.name.lowercase(Locale.ROOT), (tick - startTick) / 20, reason, summary)
		SoulProbe.report()
		if (!run.isDone || run.problem.isNotEmpty()) announce(cause.announcement(reason))
		announce(summary)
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
		when {
			// It may have brought the player back on another server.
			isComingBack || deathWatch.check(tick) == DeathWatch.Verdict.DEATH -> if (!isComingBack) died()
			// Its own `/warp`: on another server of the island it goes on.
			isWarping -> {
				// The answer to the command may come before the next tick allows it.
				failsafe.allowTeleports()
				failsafe.onWorldChange()
			}
			// Everyone is taken off the server, no reason for an alarm.
			WarpWatch.restart.movedPlayer -> stop("the server restarted; start it again when you are back", BotStopCause.END)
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
		if (overlay) return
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
		SoulMarks.onTick(client)
		SoulProbe.onTick(client)
		val run = run ?: return
		val config = config()
		if (config == null || !config.autoFairySoulsModuleEnabled) return stop("module disabled", BotStopCause.USER)
		// A `/warp` and the way back from a death may change the server.
		val moved = isWarping || isComingBack
		if (moved) failsafe.allowTeleports()
		val player = client.player
		if (player == null || client.level == null) {
			if (!moved) return stop("no player", BotStopCause.FAILSAFE)
			if (isComingBack) comeBack() else {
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
				failsafe.check(player, moveGuards = false, nearbyPlayers = false)?.let { return stop(it, BotStopCause.FAILSAFE) }
				return
			}
			DeathWatch.Verdict.NOTHING -> if (player.isDeadOrDying && !isComingBack) died()
		}
		failsafe.check(player, moveGuards = !(moved || isComingBack), nearbyPlayers = false)?.let { return stop(it, BotStopCause.FAILSAFE) }
		if (isComingBack) {
			if (!comeBack()) return
			return run.tick()
		}
		if (!isWarping && SkyBlockProfile.id != profile) return stop("the SkyBlock profile changed", BotStopCause.END)
		HumanRotation.onTick(player)
		traveler.tick(client)
		tickWayOut()
		tickMoves(client, player)
		if (traveler.status == Traveler.Status.FAILED && traveler.failure?.isFailsafe == true) {
			// Falling to one's death is a bad fall first: the chat may still say so.
			deathWatch.onJump(traveler.failureText, tick)
			traveler.hold()
			return
		}
		// Its keys, hotbar slot and camera until the body is out and safe.
		if (traveler.phase == Traveler.Phase.LAVA) return
		if (takesBreak(run)) return
		run.tick()
		if (run.isDone) stop(run.problem.ifEmpty { "nothing left to go to" }, BotStopCause.END)
	}

	/** A `/warp` of the trip or of the way out has the player: a jump and another server of the island are its own. */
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

	private fun takesBreak(run: SoulRun): Boolean {
		if (breaks.isOn(tick)) return true
		if (!run.isBetween) return false
		val length = breaks.begin(tick) ?: return false
		announce("break for ${length / 20} s.")
		traveler.hold()
		return true
	}

	// ── Deaths ────────────────────────────────────────────────────────

	/** After a death, until the player stands on the island again. */
	private val isComingBack: Boolean get() = deathTick != NEVER

	/** A jump the traveler did not make: a death, or a reason to stop once the chat has not said so ([DeathWatch]). */
	private fun watchJumps(player: LocalPlayer, moved: Boolean) {
		val before = last
		val here = player.position()
		last = here
		if (moved || before == null || before.distanceTo(here) <= JUMP_BLOCKS || traveler.ownTeleport(tick)) return
		deathWatch.onJump(String.format(Locale.ROOT, "unexpected teleport (%.1f blocks) not caused by the bot", before.distanceTo(here)), tick)
		moves?.stop("something took it off the way")
		letBodyGo()
		traveler.hold()
	}

	/** On the way to a death: falling, or in lava or on fire after it. */
	private fun isDying(player: LocalPlayer): Boolean =
		player.isInLava || player.isOnFire || !player.onGround() && !player.isInWater && player.deltaMovement.y < 0.0

	private fun died() {
		if (isComingBack) return
		LOGGER.info("Auto Fairy Souls: died at {} on the way to {}", last, run?.current?.id)
		deathTick = tick
		deathWatch.clear()
		failsafe.allowTeleports()
		run?.onDeath()
	}

	/** Waits until the player stands on the island again; true once they do. Stops the run where that is not going to happen. */
	private fun comeBack(): Boolean {
		val waited = tick - deathTick
		val here = LocationTracker.currentIsland
		val isKnown = here != IslandType.NONE && here != IslandType.UNKNOWN
		if (waited >= SETTLE_TICKS && isKnown && here != island) {
			stop("you died and came back on ${WaypointFeature.islandDisplayName(here)}; go back to ${islandName()} and start it again", BotStopCause.END)
			return false
		}
		if (waited > RESPAWN_TICKS) {
			failsafe.record("death", "not back after ${RESPAWN_TICKS / 20} s", "stop")
			stop("you died and are not back on the island", BotStopCause.FAILSAFE)
			return false
		}
		if (!isBack) return false
		deathTick = NEVER
		deathWatch.clear()
		last = null
		failsafe.resetPosition()
		failsafe.adoptLocation()
		return true
	}

	override val isBack: Boolean
		get() {
			val player = Minecraft.getInstance().player ?: return false
			if (deathTick != NEVER && tick - deathTick < SETTLE_TICKS) return false
			return !player.isDeadOrDying && (player.onGround() || player.isInWater) && LocationTracker.currentIsland == island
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
		countWalk.start()
	}

	override fun stopReading() = countWalk.cancel()

	override val counts: SoulCountWalk.Result get() = countWalk.result
	override val countsProblem: String get() = countWalk.problem

	override val trip: SoulBody.Trip
		get() = when (moves?.state) {
			BodySteps.State.RUNS -> SoulBody.Trip.RUNNING
			BodySteps.State.THERE -> SoulBody.Trip.ARRIVED
			BodySteps.State.FAILED -> SoulBody.Trip.FAILED
			null -> when (traveler.status) {
				Traveler.Status.ARRIVED -> SoulBody.Trip.ARRIVED
				Traveler.Status.FAILED -> SoulBody.Trip.FAILED
				else -> SoulBody.Trip.RUNNING
			}
		}
	override val tripProblem: String get() = moves?.problem ?: traveler.failureText
	override val hasNoWay: Boolean get() = traveler.failure == Traveler.Failure.NO_WAY

	override fun move(points: List<BodyStep>) {
		traveler.stop()
		air = AirGauge()
		moves = BodySteps(points)
		LOGGER.info("Auto Fairy Souls: by itself from {} {} {} to {}", x.toInt(), y.toInt(), z.toInt(), points.joinToString { "${it.x} ${it.y} ${it.z}" })
	}

	private fun tickMoves(client: Minecraft, player: LocalPlayer) {
		val moves = moves ?: return
		val level = client.level ?: return
		readBody(level, player)
		air.sample(player.airSupply, body.eyesUnder)
		body.air = air.ticks
		moves.update(EtherwarpRays.levelCells(level), body, LiquidPhysics.read(player, body.physics.speed), !HumanRotation.isActive || HumanRotation.isSettled(player))
		if (!moves.yaw.isNaN()) HumanRotation.setTarget(player, moves.yaw, if (moves.pitch.isNaN()) player.xRot else moves.pitch, durationMs = AIM_MS)
		press(moves.keys)
		AutomationInput.sneak = moves.keys.sneak
	}

	private fun readBody(level: ClientLevel, player: LocalPlayer) =
		body.read(player, WalkPhysics.read(player), level.getBlockState(player.blockPosBelowThatAffectsMyMovement).block.friction.toDouble(), 0.0, 0.0, Float.NaN)

	override fun goNear(soul: FairySoul, at: BlockPos, isExact: Boolean) {
		stand = null
		leaveSpot()
		noWay.clear()
		goals = emptySet()
		if (at != soul.near) LOGGER.info("Auto Fairy Souls: on the known way to {}, next {} from {} {} {}", soul.id, at.toShortString(), x.toInt(), y.toInt(), z.toInt())
		traveler.goTo(if (isExact) TravelGoal.AnyOf(LongOpenHashSet.of(at.asLong())) else TravelGoal.Near(at.x + 0.5, at.y.toDouble(), at.z + 0.5, NEAR_RADIUS), label(soul))
	}

	override fun isLoaded(at: BlockPos): Boolean = Minecraft.getInstance().level?.let { LoadedChunks.get(it, at.x shr 4, at.z shr 4) } != null

	override fun sees(soul: FairySoul): Boolean = find(soul) != null

	override fun goToStand(soul: FairySoul, stand: SoulBody.Stand, without: Set<Long>): Boolean {
		val client = Minecraft.getInstance()
		val level = client.level ?: return false
		val player = client.player ?: return false
		val box = find(soul)?.boundingBox ?: return false
		if (trip == SoulBody.Trip.FAILED && hasNoWay) noWay += goals
		val cells = EtherwarpRays.levelCells(level)
		val sight = sight(level, player)
		val found = when (stand) {
			SoulBody.Stand.MIDDLE -> emptyMap()
			SoulBody.Stand.SPOT -> SoulSpots(cells, sight, box).find(without + noWay)
			SoulBody.Stand.HOP -> SoulSpots(cells, sight, box).findHops(WalkPhysics.read(player), without + noWay)
		}
		val stands = if (stand == SoulBody.Stand.MIDDLE) SoulStands.find(cells, sight, box, without) else LongOpenHashSet(found.keys)
		if (stands.isEmpty()) return false
		leaveSpot()
		spots = found
		goals = stands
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
		press(NO_KEYS)
		AutomationInput.sneak = !isPlaced || spot.sneaks
		if (isPlaced) return player.isCrouching == spot.sneaks
		if (!HumanRotation.isActive) lookFrom(player, sight(level, player), spot, box)
		if (!player.isCrouching || !HumanRotation.isSettled(player)) return false
		val places = SoulSpots(cells, sight(level, player), box)
		readBody(level, player)
		val keys = spotSteps.keys(cells, body, spot.x, spot.z) { x, y, z -> if (spot.hops) places.hop(x, y, z, body.physics) != null else places.sees(x, y, z, spot.sneaks) }
		if (spotSteps.isThere) {
			isPlaced = true
			// The click takes its own aim, from where the feet really are.
			HumanRotation.clear()
		}
		if (spotSteps.isStuck) HumanRotation.setTarget(player, player.yRot + spotSteps.turn, player.xRot, durationMs = AIM_MS)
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
		lookAt(player, eyes, SoulStands.aim(sight, eyes, box) ?: box.center)
	}

	private fun lookAt(player: LocalPlayer, eyes: Vec3, at: Vec3) {
		val rotation = EtherwarpRays.rotationTo(eyes.x, eyes.y, eyes.z, at.x, at.y, at.z)
		HumanRotation.setTarget(player, rotation[0], rotation[1], durationMs = AIM_MS)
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

	/** Keys and sneak of [step], [hop] and [move] are let go, and that is over. */
	private fun leaveSpot() {
		spots = emptyMap()
		if (spot == null && moves == null) return
		spot = null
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
		val player = client.player ?: return SoulBody.Click.NOT_YET
		val level = client.level ?: return SoulBody.Click.NOT_YET
		val entity = find(soul) ?: return SoulBody.Click.NO_STAND
		if (!AutomationInput.selectHotbar(player, clickSlot(player))) return SoulBody.Click.NOT_YET
		if (spot?.hops == true) return hop(client, player, level, entity)
		val hit = client.hitResult
		if (HumanRotation.isSettledPrecise(player) && hit is EntityHitResult && hit.entity === entity) {
			if (isTooFar(hit, player)) return SoulBody.Click.NOT_YET
			return clickOn(client, player, entity)
		}
		if (HumanRotation.isPrecise && !HumanRotation.isSettledPrecise(player)) return SoulBody.Click.NOT_YET
		val at = SoulStands.aim(sight(level, player), player.eyePosition, entity.boundingBox) ?: return SoulBody.Click.NO_SIGHT
		lookAt(player, player.eyePosition, at)
		return SoulBody.Click.NOT_YET
	}

	/** The click, which goes out in the next tick if the soul is under the crosshair then. */
	private fun clickOn(client: Minecraft, player: LocalPlayer, entity: Entity): SoulBody.Click {
		if (client.gui.screen() != null || !AutomationInput.canClickThisTick()) return SoulBody.Click.NOT_YET
		val sent = AutomationInput.clickUse(client) { fresh -> if (fresh is EntityHitResult && fresh.entity === entity && !isTooFar(fresh, player)) null else "not on the soul" }
		if (!sent) return SoulBody.Click.NOT_YET
		clickTick = tick
		return SoulBody.Click.SENT
	}

	/** A jump on the spot, with the camera already where the soul comes under the crosshair on the way, and the click as soon as it does. */
	private fun hop(client: Minecraft, player: LocalPlayer, level: ClientLevel, entity: Entity): SoulBody.Click {
		if (!player.onGround()) {
			// The next tick's pick is from where the body is now.
			val hit = player.raycastHitResult(1.0f, player)
			return if (hit is EntityHitResult && hit.entity === entity && !isTooFar(hit, player)) clickOn(client, player, entity) else SoulBody.Click.NOT_YET
		}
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
		val hop = SoulSpots(EtherwarpRays.levelCells(level), sight(level, player), entity.boundingBox).hop(player.x, player.y, player.z, WalkPhysics.read(player)) ?: return SoulBody.Click.NO_SIGHT
		HumanRotation.setTarget(player, hop.yaw, hop.pitch, durationMs = AIM_MS)
		return SoulBody.Click.NOT_YET
	}

	/** As the game picks the block under the crosshair. */
	private fun sight(level: ClientLevel, player: LocalPlayer) = SoulSight { from, to ->
		level.clip(ClipContext(from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player)).type == HitResult.Type.MISS
	}

	private fun isTooFar(hit: EntityHitResult, player: LocalPlayer): Boolean = hit.location.distanceToSqr(player.eyePosition) > SoulStands.REACH * SoulStands.REACH

	override val clickDropped: Boolean get() = clickTick >= 0 && AutomationInput.lastDroppedUseClickTick == clickTick

	override fun getOut(souls: List<FairySoul>) {
		wayOut.begin(souls.map { WarpPlace(it.near.x + 0.5, it.near.y.toDouble(), it.near.z + 0.5) }, System.currentTimeMillis())
		LOGGER.info("Auto Fairy Souls: stuck at {} {} {}, way out {}", x.toInt(), y.toInt(), z.toInt(), wayOut.statusLine())
	}

	override val exit: SoulBody.Exit get() = wayOut.state
	override val exitProblem: String get() = wayOut.problem

	override fun hold() {
		stand = null
		leaveSpot()
		noWay.clear()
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
			"Fairy Soul taken: {} {} after {} clicks and {} ticks; {} texture {} (known {}), offset {}, {} blocks from the eyes, answer {} ticks after the click",
			soul.id, by, clicks, ticks, entity?.let { BuiltInRegistries.ENTITY_TYPE.getKey(it.type) }, entity?.let(EspSkins::textureOf), entity?.let(EspSkins::textureOf) in SoulStand.TEXTURES,
			entity?.let { String.format(Locale.ROOT, "%.2f %.2f %.2f", it.x - soul.at.x, it.y - soul.at.y, it.z - soul.at.z) },
			if (entity == null || player == null) null else AutomationDebug.d2(sqrt(entity.boundingBox.distanceToSqr(player.eyePosition))), tick - clickTick,
		)
	}

	private fun find(soul: FairySoul): Entity? {
		val level = Minecraft.getInstance().level ?: return null
		stand?.takeIf { it.isAlive && level.getEntity(it.id) === it && SoulStand.isAt(it, soul, FairySouls.on(island)) }?.let { return it }
		return SoulStand.find(level, soul, FairySouls.on(island)).also { stand = it }
	}

	/**
	 * An empty hand if there is one, else what the player held at the start or anything else whose right click does nothing. An
	 * armor stand answers a click itself, so the item is not used; but the AOTV's would teleport, should that ever fail.
	 */
	private fun clickSlot(player: LocalPlayer): Int {
		val inventory = player.inventory
		val slots = listOf(inventory.selectedSlot, startSlot) + (0 until HOTBAR)
		return slots.firstOrNull { inventory.getItem(it).isEmpty }
			?: slots.firstOrNull { !hasAbility(inventory.getItem(it)) }
			?: slots.firstOrNull { !AotvItems.transmits(inventory.getItem(it)) }
			?: inventory.selectedSlot
	}

	private fun hasAbility(stack: ItemStack): Boolean =
		AotvItems.transmits(stack) || stack.get(DataComponents.LORE)?.lines()?.any { "RIGHT CLICK" in it.string } == true

	private fun label(soul: FairySoul): String = "the Fairy Soul at ${soul.at.x} ${soul.at.y} ${soul.at.z}"

	private fun islandName(): String = WaypointFeature.islandDisplayName(island)

	// ── Safety ────────────────────────────────────────────────────────

	private fun failsafeOptions() = BotFailsafe.Options(
		// Nothing heals it, and a death is part of the run.
		lowHealthFraction = 0.0,
		expectedMove = { tick -> traveler.ownTeleport(tick) },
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
		val cause = BotScreenPolicy.stopCause(kind, travelling = false, hopping = moved, expectedMenu = countWalk.expects(screen), ownMenu = own) ?: return null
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
		return "running=$isRunning, state=${run?.state ?: "-"}, soul=${run?.current?.id ?: "-"}, now=${run?.foundNow ?: 0}, before=${run?.foundBefore ?: 0}, " +
			"leftOut=[${run?.leftOut?.joinToString { "${it.soul.id}: ${it.reason}" }.orEmpty()}], menu=${countWalk.statusText()}, comingBack=$isComingBack, " +
			"break=${if (breaks.isOn(tick)) "${breaks.left(tick)}t" else "-"}, blocker=${startBlocker() ?: "-"}, lastStop=$lastStop | travel: ${traveler.statusLine()} | wayOut: ${wayOut.statusLine()} | " +
			"failsafe: ${failsafe.statusLine(isRunning, hopping = isComingBack, botGuards = listOf("server screen"))}"
	}

	private const val NEVER = Long.MIN_VALUE

	/** A count of the game's this old is good enough to start with. */
	private const val COUNT_FRESH_MS = 600_000L
	private const val PROFILE_TICKS = 160
	private const val NEAR_RADIUS = 2.5

	/** The failsafe's own limit for a teleport. */
	private const val JUMP_BLOCKS = 6.0

	/** This far below its spot the body fell off it: more than a step, less than a block. */
	private const val FALLEN_BLOCKS = 0.75
	private const val SETTLE_TICKS = 40L
	private const val RESPAWN_TICKS = 600L
	private const val CHAT_CLOSE_TICKS = 5
	private const val HOTBAR = 9
	private const val TITLE_STAY_TICKS = 60
	private val AIM_MS = 140..260
	private val NO_KEYS = PadKeys.Keys(0, 0)
	private val REPORTED = setOf("FALL", "STALL", "LAVA_IN", "LAVA_OUT", "SCROLL")
}
