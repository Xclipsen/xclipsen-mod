package de.xclipsen.ircbridge.debug

import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import de.xclipsen.ircbridge.EtherwarpWaypointAssist
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.LoadedChunks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert
import de.xclipsen.ircbridge.automation.safety.BotOwnInput
import de.xclipsen.ircbridge.automation.safety.BotScreenPolicy
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.automation.travel.ChunkStands
import de.xclipsen.ircbridge.automation.travel.LiquidCells
import de.xclipsen.ircbridge.automation.travel.StandCache
import de.xclipsen.ircbridge.automation.travel.StayAfloat
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.TravelOptions
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.autominer.AutoMinerDriver
import de.xclipsen.ircbridge.autominer.PlayerInWay
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.world.level.ChunkPos
import org.slf4j.LoggerFactory
import java.util.Locale

/**
 * `/xclipsen dev path goto <x> <y> <z>`: the shared pathfinding ([Traveler]) on its own, to see in the game how it
 * walks and warps, with the miners' failsafes around it (docs/bot-safety.md). The player's own movement keys, an open
 * screen or `/xclipsen dev path stop` end it. On the ground under water it stays a while ([UnderwaterStay]). Its lines go to
 * [PathMeasure]'s trace. `/xclipsen dev path course` runs its stages ([PathCourse]) with the same walker and failsafes. Client
 * thread only.
 */
internal object PathGoto {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/path")

	private val trace = object : AutomationDebug.Sink {
		override val enabled = true

		override fun write(message: String) = PathMeasure.write(message)

		override fun writeThrottled(key: String, interval: Int, text: String) = Unit
	}
	private val traveler = Traveler { line -> PathMeasure.write("TRAVEL $line") }.also {
		it.listener = ::onEvent
	}
	private val failsafe = BotFailsafe("Path", LOGGER, trace)
	private val alert = BotFailsafeAlert { AutoMinerDriver.settings.failsafeAlertSound() }
	private val inWay = PlayerInWay()

	var isRunning = false
		private set
	private var goal: TravelGoal? = null
	/** The block asked for, as long as its chunk was not loaded: the [goal] may yet be another cell ([aim]). */
	private var typed: BlockPos? = null
	/** What the trip to the [goal] before [aim] settled on another cell took: blocks on foot, warps, `/warp`s. */
	private var walked = 0.0
	private var warps = 0
	private var scrolls = 0
	/** From the arrival at a [goal] on the ground under water on. */
	private var stay: UnderwaterStay? = null
	/** The course under way, instead of a trip to [goal]. */
	private var course: PathCourse? = null
	private var label = ""
	private var ticks = 0

	private fun startBlocker(): String? = when {
		!LocationTracker.isOnHypixelSkyBlock -> "it works only on SkyBlock"
		LocationTracker.isInMineshaft -> "not inside a Glacite Mineshaft (no warps there)"
		EtherwarpWaypointAssist.isActive -> "wait until the etherwarp waypoint assist has finished"
		else -> MacroLauncher.busyMacro()?.let { "stop ${it.label} first" }
	}

	/** Sets out for the feet block ([x], [y], [z]); a trip under way takes it as its new goal. Why it cannot, or null. */
	private fun start(client: Minecraft, x: Int, y: Int, z: Int): String? {
		val player = client.player ?: return "no player"
		val level = client.level ?: return "no world"
		startBlocker()?.let { return it }
		if (course != null) return "stop the course first"
		val before = typed
		typed = BlockPos(x, y, z)
		aim(level)?.let { problem ->
			// A trip under way keeps the goal it had.
			typed = before
			return problem
		}
		walked = 0.0
		warps = 0
		scrolls = 0
		ticks = 0
		stay = null
		if (isRunning) return null
		traveler.options = TravelOptions(scrolls = true)
		run(player, failsafeOptions())
		return null
	}

	/**
	 * Turns the [typed] block into the [goal]. Its chunk may be far beyond the loaded ones: until it is loaded the island as it is
	 * remembered says where the feet go, or else the block does. Why nobody can go there, or null.
	 */
	private fun aim(level: ClientLevel): String? {
		val block = typed ?: return null
		val cells = EtherwarpRays.levelCells(level)
		val isLoaded = LoadedChunks.get(level, block.x shr 4, block.z shr 4) != null
		val feetY = if (isLoaded) feetY(cells, block.x, block.y, block.z) ?: return "nobody can stand at ${block.x} ${block.y} ${block.z}"
		else StandCache.island.known(ChunkPos.pack(block.x shr 4, block.z shr 4))?.let { feetY(it.stands, block.x, block.y, block.z) } ?: block.y
		val cell = BlockPos.asLong(block.x, feetY, block.z)
		goal = if (LiquidCells.surface(cells, cell) != null) TravelGoal.AnyOf(cell) else TravelGoal.Near(block.x + 0.5, feetY.toDouble(), block.z + 0.5, ARRIVED_RADIUS)
		label = "${block.x} $feetY ${block.z}"
		if (isLoaded) typed = null
		return null
	}

	/** Begins the course; why it cannot, or null. */
	private fun startCourse(client: Minecraft, full: Boolean): String? {
		val player = client.player ?: return "no player"
		startBlocker()?.let { return it }
		if (isRunning) return if (course != null) "it is running" else "stop /xclipsen dev path goto first"
		PathCourse.blocker(player)?.let { return it }
		goal = null
		typed = null
		stay = null
		label = if (full) "course full" else "course"
		ticks = 0
		PathMeasure.start(COURSE_NAME, player)
		course = PathCourse(traveler, full) { client.player }
		run(player, failsafeOptions(damage = BotFailsafe.ExpectedDamage.NONE))
		return null
	}

	private fun run(player: LocalPlayer, options: BotFailsafe.Options) {
		failsafe.start(player, options)
		inWay.cleared()
		AutomationInput.activate()
		if (AutomationDebug.sink == null) AutomationDebug.sink = trace
		isRunning = true
	}

	private fun failsafeOptions(damage: BotFailsafe.ExpectedDamage? = null) = BotFailsafe.Options(
		damage = damage,
		expectedMove = { tick -> traveler.ownTeleport(tick) || course?.ownTeleport(tick) == true },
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
		if (!isRunning) return
		isRunning = false
		PathMeasure.write("GOTO $label stopped (${cause.name.lowercase(Locale.ROOT)}): $reason | ${traveler.statusLine()}")
		traveler.stop()
		AutomationInput.deactivate()
		HumanRotation.clear()
		if (cause != BotStopCause.USER) StayAfloat.begin()
		if (AutomationDebug.sink === trace) AutomationDebug.sink = null
		PathMeasure.say(message)
		course?.let {
			course = null
			it.end()
			PathMeasure.stop("course over")
		}
		if (cause.alerts) alert.request(disconnect)
	}

	// ── Hooks ─────────────────────────────────────────────────────────

	fun onFrame() {
		if (!isRunning) return
		val player = Minecraft.getInstance().player ?: return
		traveler.onFrame(player)
		course?.onFrame(player)
	}

	/** Mouse turning is ignored while the way is walked. */
	fun locksMouse(): Boolean = isRunning

	fun onTick(client: Minecraft) {
		alert.tick(client)
		if (!isRunning) return
		// A `/warp` of the trip may change the server.
		val scrolling = traveler.isScrolling
		if (scrolling) failsafe.allowTeleports()
		ticks++
		val player = client.player ?: return if (scrolling) travel(client) else stop("no player", BotStopCause.FAILSAFE)
		val screen = client.gui.screen()
		// The chat the command was typed in closes right after it.
		if (screen != null && !(screen is ChatScreen && ticks <= CHAT_CLOSE_TICKS)) {
			val own = BotScreenPolicy.isOwnMenu(screen, BotOwnInput.msSincePress())
			val cause = BotScreenPolicy.stopCause(BotScreenPolicy.kindOf(screen), travelling = scrolling, hopping = false, ownMenu = own)
			if (cause != null) return stop(if (own) "you opened a server menu" else BotScreenPolicy.stopReason(screen, cause), cause)
		}
		if (WalkKeys.playerPressing()) return stop("you moved yourself", BotStopCause.USER)
		failsafe.check(player, moveGuards = !scrolling)?.let { return stop(it, BotStopCause.FAILSAFE) }
		if (LocationTracker.isInMineshaft) return failsafeStop("island", "entered a Glacite Mineshaft")
		if (inWay.stuck) return failsafeStop("player in the way", "a player is in the way for ${PlayerInWay.LIMIT_TICKS / 20} s")
		val course = course
		if (course == null) {
			val before = goal
			client.level?.let(::aim)?.let { return stop(it, BotStopCause.END) }
			// In the first tick the last trip is still the one of another goto.
			if (goal != before && ticks > 1) traveler.trip?.let {
				walked += it.walked
				warps += it.warps
				scrolls += it.scrolls
			}
			goal?.let { traveler.goTo(it, label) }
		} else if (!course.tick(client, player)) {
			return stop("the course is over", BotStopCause.END, message = "The course is over:")
		}
		travel(client)
	}

	private fun travel(client: Minecraft) {
		val status = traveler.tick(client)
		when (status) {
			Traveler.Status.ARRIVED -> if (course == null && stay == null) arrived(client)
			Traveler.Status.FAILED -> when (traveler.failure) {
				Traveler.Failure.FALL, Traveler.Failure.LAVA -> failsafeStop("walk", traveler.failureText)
				Traveler.Failure.FOREIGN_TELEPORT -> failsafeStop("teleport", traveler.failureText)
				Traveler.Failure.STUCK -> failsafeStop("walk", traveler.failureText)
				// The course leaves that stage out.
				else -> if (course == null) stop(traveler.failureText, BotStopCause.END)
			}
			else -> Unit
		}
		val stay = stay ?: return
		if (isRunning && stay.tick(status == Traveler.Status.ARRIVED)) {
			stop("arrived", BotStopCause.END, message = "${stay.summary()} It comes up now and floats until you move.")
		}
	}

	private fun failsafeStop(guard: String, reason: String) {
		failsafe.record(guard, reason, "stop")
		stop(reason, BotStopCause.FAILSAFE)
	}

	private fun arrived(client: Minecraft) {
		val cell = goal?.cells?.first() ?: return
		val wet = LiquidCells.surface(EtherwarpRays.levelCells(client.level ?: return), cell) != null
		val trip = traveler.trip
		val message = String.format(
			Locale.ROOT, "Arrived at %s after %.1f s: %.0f blocks on foot, %d warps%s.", label, ticks / 20.0, walked + (trip?.walked ?: 0.0), warps + (trip?.warps ?: 0),
			(scrolls + (trip?.scrolls ?: 0)).takeIf { it > 0 }?.let { ", $it by /warp" }.orEmpty(),
		)
		if (!wet || client.player?.isUnderWater != true) return stop("arrived", BotStopCause.END, message = message)
		stay = UnderwaterStay()
		PathMeasure.say("$message It stays down here, goes up for air and down again twice, then it ends. Your own movement keys, a screen or /xclipsen dev path stop end it sooner.")
	}

	private fun onEvent(event: Traveler.Event) {
		when (event.kind) {
			"DIVE" -> if (event.detail.startsWith("rises")) stay?.goesUp()
			"PLAYER" -> inWay.blocked(HotbarSwapGuard.currentTick())
			// Here, and maybe on another server of the island, the trip goes on.
			"SCROLL" -> {
				failsafe.resetPosition()
				failsafe.adoptLocation()
			}
		}
		course?.onEvent(event)
	}

	/** Chat and action bar: Hypixel's refusals of a warp, and in chat the failsafe's checks. */
	fun onGameMessage(message: Component, overlay: Boolean) {
		if (!isRunning) return
		traveler.onMessage(message.string)
		course?.onMessage(message.string)
		if (!overlay) onChat(message.string)
	}

	fun onChat(text: String) {
		if (!isRunning) return
		val result = failsafe.onChat(text) ?: return
		if (result.stops) stop(result.message, BotStopCause.FAILSAFE)
	}

	fun onWorldChange(disconnect: Boolean) {
		if (!isRunning) return
		if (disconnect) {
			stop("disconnected", BotScreenPolicy.disconnectCause(Minecraft.getInstance().gui.screen() is PauseScreen), disconnect = true)
		} else {
			failsafe.onWorldChange()?.let { stop(it, BotStopCause.FAILSAFE) }
		}
	}

	// ── Commands ──────────────────────────────────────────────────────

	fun gotoCommand(requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("goto").then(
			ClientCommandManager.argument("x", IntegerArgumentType.integer(-MAX_COORDINATE, MAX_COORDINATE)).then(
				ClientCommandManager.argument("y", IntegerArgumentType.integer(MIN_Y, MAX_Y)).then(
					ClientCommandManager.argument("z", IntegerArgumentType.integer(-MAX_COORDINATE, MAX_COORDINATE))
						.executes { if (requireDevMode(it)) goTo(it) else 0 },
				),
			),
		)

	fun courseCommand(requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("course")
			.executes { if (requireDevMode(it)) course(it, full = false) else 0 }
			.then(ClientCommandManager.literal("full").executes { if (requireDevMode(it)) course(it, full = true) else 0 })
			.then(stopCommand(requireDevMode))

	fun stopCommand(requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("stop").executes {
			when {
				!requireDevMode(it) -> 0
				!isRunning -> {
					it.source.sendError(Component.literal("Nothing to stop: neither /xclipsen dev path goto nor course is running."))
					0
				}
				else -> {
					stop("by command", BotStopCause.USER)
					1
				}
			}
		}

	private fun goTo(context: CommandContext<FabricClientCommandSource>): Int {
		val problem = start(
			context.source.client, IntegerArgumentType.getInteger(context, "x"), IntegerArgumentType.getInteger(context, "y"), IntegerArgumentType.getInteger(context, "z"),
		)
		if (problem != null) {
			context.source.sendError(Component.literal("Can't go there: $problem."))
			return 0
		}
		PathMeasure.write("GOTO $label")
		PathMeasure.say("On the way to $label. Your own movement keys, a screen or /xclipsen dev path stop end it.")
		return 1
	}

	private fun course(context: CommandContext<FabricClientCommandSource>, full: Boolean): Int {
		val problem = startCourse(context.source.client, full)
		if (problem != null) {
			context.source.sendError(Component.literal("No course now: $problem."))
			return 0
		}
		PathMeasure.say("The course begins and takes one to two minutes. Your own movement keys, a screen or /xclipsen dev path course stop end it.")
		return 1
	}

	private const val COURSE_NAME = "course"
	/** This near to the block counts as there when no way leads onto it. */
	private const val ARRIVED_RADIUS = 1.5
	private const val CHAT_CLOSE_TICKS = 5
	private const val MAX_COORDINATE = 10_000
	private const val MIN_Y = -64
	private const val MAX_Y = 319
}

/** A coordinate read off the F3 screen may be the floor block, or the air over a slab. */
private val FEET_OFFSETS = intArrayOf(0, 1, -1, 2, -2)

/**
 * The feet cell meant by the block (x, y, z): itself, the one on top of it or the next one below, on dry ground or on the ground
 * under water ([LiquidCells.ground]); null when nobody can stand there.
 */
internal fun feetY(cells: WarpCells, x: Int, y: Int, z: Int): Int? =
	FEET_OFFSETS.map { y + it }.firstOrNull { WalkCells.standable(cells, x, it, z) || LiquidCells.surface(cells, BlockPos.asLong(x, it, z)) != null }

/** The same by the floors of a chunk that is only remembered. */
internal fun feetY(stands: ChunkStands, x: Int, y: Int, z: Int): Int? =
	FEET_OFFSETS.map { y + it }.firstOrNull { stands.find((z and 15 shl 4) or (x and 15), it) >= 0 }

/** `goto` on the ground under water: it stays there to be watched, until it went up for air and down again [BREATHS] times. Pure. */
internal class UnderwaterStay {
	private var ticks = 0
	private var standing = 0
	/** Ticks on the ground before each time it went up. */
	private val stood = ArrayList<Int>()

	fun goesUp() {
		stood += standing
		standing = 0
	}

	/** One tick, [stands] on the ground or on the way up or down; true once it is over. */
	fun tick(stands: Boolean): Boolean {
		ticks++
		if (stands) standing++
		return stands && stood.size >= BREATHS || ticks >= LONGEST_TICKS
	}

	fun summary(): String =
		if (stood.isEmpty()) "Over after ${LONGEST_TICKS / 1_200} minutes under water: no need to go up for air."
		else "Over: it went up for air after ${stood.joinToString(" and ") { String.format(Locale.ROOT, "%.1f s", it / 20.0) }} on the ground."

	companion object {
		private const val BREATHS = 2
		/** The air may last for ever. */
		private const val LONGEST_TICKS = 3_600
	}
}
