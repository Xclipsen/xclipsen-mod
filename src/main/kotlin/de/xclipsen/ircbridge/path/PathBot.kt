package de.xclipsen.ircbridge.path

import de.xclipsen.ircbridge.EtherwarpWaypointAssist
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert
import de.xclipsen.ircbridge.automation.safety.BotOwnInput
import de.xclipsen.ircbridge.automation.safety.BotScreenPolicy
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.automation.travel.StayAfloat
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.autominer.AutoMinerDriver
import de.xclipsen.ircbridge.autominer.PlayerInWay
import de.xclipsen.ircbridge.debug.PathMeasure
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.chat.Component
import org.slf4j.LoggerFactory
import java.util.Locale

/** What [PathBot] is on the way for. */
internal interface PathJob {
	/** For the log. */
	val label: String

	/** What to stop before another job can start: "stop … first". */
	val command: String

	/** First of all in a tick, also while no player is there. */
	fun beforeGuards() = Unit

	/** A teleport or another world now is the job's own; the [Traveler]'s own warps are known. */
	val expectsMove: Boolean get() = false

	/** Neither the hotbar nor the island can be judged now. */
	val skipsGuards: Boolean get() = false

	/** It presses and turns nothing now: screens of the player's own do no harm. */
	val waits: Boolean get() = false

	fun ownTeleport(tick: Long): Boolean = false

	/** Before the [Traveler]'s tick; false: that one has none now. */
	fun tick(client: Minecraft, player: LocalPlayer): Boolean

	/** After the [Traveler]'s tick; a failure that is a failsafe has stopped the bot already. */
	fun travelled(client: Minecraft, status: Traveler.Status) = Unit
	fun onFrame(player: LocalPlayer) = Unit

	/** Chat and action bar. */
	fun onMessage(text: String, overlay: Boolean) = Unit
	fun onEvent(event: Traveler.Event) = Unit

	/** Not a disconnect. */
	fun onWorldChange() = Unit

	/** The bot stops: before it lets go of the keys. */
	fun release() = Unit

	/** After its last line. */
	fun end() = Unit
	fun statusText(): String = ""
}

/**
 * The shared pathfinding ([Traveler]) on its own, with the miners' failsafes around it (docs/bot-safety.md), for the commands
 * that go somewhere and do nothing else: `/xclipsen path` ([NpcPath]) and `/xclipsen dev path goto` and `course`
 * ([de.xclipsen.ircbridge.debug.PathGoto]). The player's own movement keys and an open screen end it. Its lines go to
 * [PathMeasure]'s trace. Client thread only.
 */
internal object PathBot {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/path")

	private val trace = object : AutomationDebug.Sink {
		override val enabled = true

		override fun write(message: String) = PathMeasure.write(message)

		override fun writeThrottled(key: String, interval: Int, text: String) = Unit
	}
	val traveler = Traveler { line -> PathMeasure.write("TRAVEL $line") }.also {
		it.listener = ::onEvent
	}
	private val failsafe = BotFailsafe("Path", LOGGER, trace)
	private val alert = BotFailsafeAlert { AutoMinerDriver.settings.failsafeAlertSound() }
	private val inWay = PlayerInWay()

	var job: PathJob? = null
		private set
	val isRunning: Boolean get() = job != null

	/** Ticks since the start. */
	var ticks = 0
		private set

	fun startBlocker(): String? = when {
		!LocationTracker.isOnHypixelSkyBlock -> "it works only on SkyBlock"
		LocationTracker.isInMineshaft -> "not inside a Glacite Mineshaft (no warps there)"
		EtherwarpWaypointAssist.isActive -> "wait until the etherwarp waypoint assist has finished"
		else -> MacroLauncher.busyMacro()?.let { "stop ${it.label} first" }
	}

	/** Begins [job], which nothing is in the way of ([startBlocker]); one under way is dropped without a word. */
	fun start(player: LocalPlayer, job: PathJob, damage: BotFailsafe.ExpectedDamage? = null) {
		this.job?.let {
			it.release()
			it.end()
			traveler.stop()
		}
		this.job = job
		restart()
		failsafe.start(player, failsafeOptions(damage))
		inWay.cleared()
		AutomationInput.activate()
		if (AutomationDebug.sink == null) AutomationDebug.sink = trace
	}

	/** The time counts from here: a job took another goal. */
	fun restart() {
		ticks = 0
	}

	/** The job's own move is over: this island, server and hotbar from now on. */
	fun landed(player: LocalPlayer) = failsafe.start(player)

	private fun failsafeOptions(damage: BotFailsafe.ExpectedDamage?) = BotFailsafe.Options(
		damage = damage,
		expectedMove = { tick -> traveler.ownTeleport(tick) || job?.ownTeleport(tick) == true },
		forcedRotationDegrees = BotFailsafe.DEFAULT_FORCED_ROTATION_DEGREES,
		heldSlot = true,
		playerSlotChanges = true,
		stopOnDeath = true,
		stayOnIsland = true,
		stayOnServer = true,
		stopOnWorldChange = true,
		chatStaff = true,
		chatNameMention = true,
	)

	fun stop(reason: String, cause: BotStopCause, disconnect: Boolean = false, message: String = cause.announcement(reason)) {
		val job = job ?: return
		this.job = null
		PathMeasure.write("GOTO ${job.label} stopped (${cause.name.lowercase(Locale.ROOT)}): $reason | ${traveler.statusLine()}")
		job.release()
		traveler.stop()
		AutomationInput.deactivate()
		HumanRotation.clear()
		if (cause != BotStopCause.USER) StayAfloat.begin()
		if (AutomationDebug.sink === trace) AutomationDebug.sink = null
		PathMeasure.say(message)
		job.end()
		if (cause.alerts) alert.request(disconnect)
	}

	fun failsafeStop(guard: String, reason: String) {
		failsafe.record(guard, reason, "stop")
		stop(reason, BotStopCause.FAILSAFE)
	}

	// ── Hooks ─────────────────────────────────────────────────────────

	fun onFrame() {
		val job = job ?: return
		val player = Minecraft.getInstance().player ?: return
		traveler.onFrame(player)
		job.onFrame(player)
	}

	/** Mouse turning is ignored while the way is walked. */
	fun locksMouse(): Boolean = isRunning

	fun onTick(client: Minecraft) {
		alert.tick(client)
		val job = job ?: return
		// In the tick it lands the job expects nothing any more, but the teleport was its own.
		val expected = job.expectsMove
		job.beforeGuards()
		if (this.job !== job) return
		// A `/warp` of the trip may change the server.
		val moved = traveler.isScrolling || expected || job.expectsMove
		if (moved) failsafe.allowTeleports()
		if (expected && !job.expectsMove) failsafe.adoptLocation()
		ticks++
		val player = client.player
		if (player == null) {
			if (traveler.isScrolling) return travel(client, job)
			return if (moved || job.skipsGuards) Unit else stop("no player", BotStopCause.FAILSAFE)
		}
		screenStop(client, job, moved)?.let { (reason, cause) -> return stop(reason, cause) }
		if (WalkKeys.playerPressing()) return stop("you moved yourself", BotStopCause.USER)
		if (!job.skipsGuards) failsafe.check(player, moveGuards = !moved)?.let { return stop(it, BotStopCause.FAILSAFE) }
		if (LocationTracker.isInMineshaft) return failsafeStop("island", "entered a Glacite Mineshaft")
		if (inWay.stuck) return failsafeStop("player in the way", "a player is in the way for ${PlayerInWay.LIMIT_TICKS / 20} s")
		if (job.tick(client, player) && this.job === job) travel(client, job)
	}

	private fun screenStop(client: Minecraft, job: PathJob, moved: Boolean): Pair<String, BotStopCause>? {
		val screen = client.gui.screen() ?: return null
		// The chat the command was typed in closes right after it.
		if (screen is ChatScreen && ticks <= CHAT_CLOSE_TICKS) return null
		val own = BotScreenPolicy.isOwnMenu(screen, BotOwnInput.msSincePress())
		val cause = BotScreenPolicy.stopCause(BotScreenPolicy.kindOf(screen), travelling = traveler.isScrolling || job.waits, hopping = moved, ownMenu = own) ?: return null
		return (if (own) "you opened a server menu" else BotScreenPolicy.stopReason(screen, cause)) to cause
	}

	private fun travel(client: Minecraft, job: PathJob) {
		val status = traveler.tick(client)
		val failure = traveler.failure
		if (status == Traveler.Status.FAILED && failure?.isFailsafe == true) {
			return failsafeStop(if (failure == Traveler.Failure.FOREIGN_TELEPORT) "teleport" else "walk", traveler.failureText)
		}
		job.travelled(client, status)
	}

	private fun onEvent(event: Traveler.Event) {
		when (event.kind) {
			"PLAYER" -> inWay.blocked(HotbarSwapGuard.currentTick())
			// Here, and maybe on another server of the island, the trip goes on.
			"SCROLL" -> {
				failsafe.resetPosition()
				failsafe.adoptLocation()
			}
		}
		job?.onEvent(event)
	}

	/** Chat and action bar: Hypixel's refusals of a warp, and in chat the failsafe's checks. */
	fun onGameMessage(message: Component, overlay: Boolean) {
		val job = job ?: return
		traveler.onMessage(message.string)
		job.onMessage(message.string, overlay)
		if (!overlay) onChat(message.string)
	}

	fun onChat(text: String) {
		if (!isRunning) return
		val result = failsafe.onChat(text) ?: return
		if (result.stops) stop(result.message, BotStopCause.FAILSAFE)
	}

	/** After [LocationTracker.reset]: the island to stay on is the next one it finds. */
	fun onWorldChange(disconnect: Boolean) {
		val job = job ?: return
		if (disconnect) return stop("disconnected", BotScreenPolicy.disconnectCause(Minecraft.getInstance().gui.screen() is PauseScreen), disconnect = true)
		job.onWorldChange()
		if (this.job !== job) return
		if (job.expectsMove) {
			failsafe.allowTeleports()
			failsafe.adoptLocation()
		}
		failsafe.onWorldChange()?.let { stop(it, BotStopCause.FAILSAFE) }
	}

	/** For `/xclipsen dev path status`. */
	fun statusLine(): String = "run=${job?.label ?: "none"}, ${job?.statusText()?.ifEmpty { null } ?: "state=-"}"

	fun failsafeLine(): String = failsafe.statusLine(isRunning, job?.expectsMove == true, botGuards = listOf("walk", "island trip", "player in the way"))

	private const val CHAT_CLOSE_TICKS = 5
}
