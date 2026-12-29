package de.xclipsen.ircbridge.debug

import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import de.xclipsen.ircbridge.DevStatusFormatter
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MacroLauncher
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import de.xclipsen.ircbridge.automation.safety.BotFailsafeAlert
import de.xclipsen.ircbridge.automation.safety.BotOwnInput
import de.xclipsen.ircbridge.automation.safety.BotScreenPolicy
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.automation.travel.IslandTrip
import de.xclipsen.ircbridge.automation.travel.Warps
import de.xclipsen.ircbridge.autominer.AutoMinerDriver
import de.xclipsen.ircbridge.path.PathBot
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.network.chat.Component
import org.slf4j.LoggerFactory
import java.util.Locale

/**
 * `/xclipsen dev path island <island or /warp destination>`: the shared way to another island ([IslandTrip]) on its own, with a
 * bot's failsafes around it exactly as docs/travel-warps.md tells a bot, to see in the game whether they keep quiet. It holds no
 * key and leaves the camera alone; `/xclipsen dev path island stop` ends it. Its lines go to [PathMeasure]'s trace. Client
 * thread only.
 */
internal object PathIsland {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/path")

	private val trace = object : AutomationDebug.Sink {
		override val enabled = true

		override fun write(message: String) = PathMeasure.write(message)

		override fun writeThrottled(key: String, interval: Int, text: String) = Unit
	}
	private val trip = IslandTrip(log = PathMeasure::write)
	private val failsafe = BotFailsafe("Island Trip", LOGGER, trace)
	private val alert = BotFailsafeAlert { AutoMinerDriver.settings.failsafeAlertSound() }

	/** Where to while it runs. */
	private var target: IslandTrip.Target? = null
	val isRunning: Boolean get() = target != null
	private var ticks = 0

	private fun start(client: Minecraft, target: IslandTrip.Target): String? {
		val player = client.player ?: return "no player"
		val now = System.currentTimeMillis()
		if (!LocationTracker.isOnHypixelSkyBlock) return "it works only on SkyBlock"
		PathBot.job?.let { return "stop ${it.command} first" }
		MacroLauncher.busyMacro()?.let { return "stop ${it.label} first" }
		trip.blocker(target, now)?.let { return it }
		failsafe.start(player, failsafeOptions())
		trip.start(target, now)
		this.target = target
		ticks = 0
		return null
	}

	private fun failsafeOptions() = BotFailsafe.Options(
		// All but the SkyBlock Menu's slot, whose item the server swaps.
		watchedSlots = IntArray(8) { it },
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
		if (target == null) return
		PathMeasure.write("ISLAND stopped (${cause.name.lowercase(Locale.ROOT)}): $reason | ${trip.statusLine()}")
		target = null
		trip.stop()
		PathMeasure.say(message)
		if (cause.alerts) alert.request(disconnect)
	}

	// ── Hooks ─────────────────────────────────────────────────────────

	fun onTick(client: Minecraft) {
		alert.tick(client)
		val target = target ?: return
		ticks++
		MacroLauncher.busyMacro()?.let { return stop("${it.label} starts", BotStopCause.USER) }
		PathBot.job?.let { return stop("${it.command} starts", BotStopCause.USER) }
		val state = trip.tick(System.currentTimeMillis())
		if (trip.expectsMove) failsafe.allowTeleports()
		client.gui.screen()?.let { screen ->
			val own = BotScreenPolicy.isOwnMenu(screen, BotOwnInput.msSincePress())
			BotScreenPolicy.stopCause(BotScreenPolicy.kindOf(screen), travelling = true, hopping = false, ownMenu = own)
				?.let { return stop(if (own) "you opened a server menu" else BotScreenPolicy.stopReason(screen, it), it) }
		}
		val player = client.player
		if (player != null && !trip.skipsGuards) failsafe.check(player, moveGuards = !trip.expectsMove)?.let { return stop(it, BotStopCause.FAILSAFE) }
		when (state) {
			IslandTrip.State.ARRIVED ->
				stop("arrived", BotStopCause.END, message = String.format(Locale.ROOT, "Arrived at %s after %.1f s.", target.label, ticks / 20.0))
			IslandTrip.State.FAILED -> {
				val alarm = trip.failure?.isFailsafe == true
				if (alarm) failsafe.record("island trip", trip.failureText, "stop")
				stop(trip.failureText, if (alarm) BotStopCause.FAILSAFE else BotStopCause.END)
			}
			else -> Unit
		}
	}

	fun onGameMessage(text: String, overlay: Boolean) {
		if (target == null || overlay) return
		trip.onMessage(text, System.currentTimeMillis())
		onChat(text)
	}

	fun onChat(text: String) {
		if (target == null) return
		failsafe.onChat(text)?.let { if (it.stops) stop(it.message, BotStopCause.FAILSAFE) }
	}

	/** After [LocationTracker.reset]: the island to stay on is the next one it finds. */
	fun onWorldChange(disconnect: Boolean) {
		if (target == null) return
		if (disconnect) {
			return stop("disconnected", BotScreenPolicy.disconnectCause(Minecraft.getInstance().gui.screen() is PauseScreen), disconnect = true)
		}
		trip.onWorldChange(System.currentTimeMillis())
		if (trip.expectsMove) {
			failsafe.allowTeleports()
			failsafe.adoptLocation()
		}
		failsafe.onWorldChange()?.let { stop(it, BotStopCause.FAILSAFE) }
	}

	// ── Commands ──────────────────────────────────────────────────────

	fun command(requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("island")
			.then(ClientCommandManager.literal("status").executes { if (requireDevMode(it)) showStatus(it) else 0 })
			.then(ClientCommandManager.literal("stop").executes { if (requireDevMode(it)) stopCommand(it) else 0 })
			.then(
				ClientCommandManager.argument("where", StringArgumentType.word())
					.suggests { _, builder ->
						ISLANDS.map { it.name.lowercase(Locale.ROOT) }.filter { it.startsWith(builder.remainingLowerCase) }.forEach(builder::suggest)
						builder.buildFuture()
					}
					.executes { if (requireDevMode(it)) go(it) else 0 },
			)

	private fun go(context: CommandContext<FabricClientCommandSource>): Int {
		val name = StringArgumentType.getString(context, "where")
		val target = islandTarget(name)
		val problem = if (target == null) "there is no island or /warp destination of that name" else start(context.source.client, target)
		if (target == null || problem != null) {
			context.source.sendError(Component.literal("Can't go there: $problem."))
			return 0
		}
		PathMeasure.say("On the way to ${target.label}. /xclipsen dev path island stop ends it.")
		return 1
	}

	private fun stopCommand(context: CommandContext<FabricClientCommandSource>): Int {
		if (target == null) {
			context.source.sendError(Component.literal("Nothing to stop: no trip to an island is under way."))
			return 0
		}
		stop("by command", BotStopCause.USER)
		return 1
	}

	/** The trip, the failsafes, and the islands no trip can lead to right now. */
	private fun showStatus(context: CommandContext<FabricClientCommandSource>): Int {
		val now = System.currentTimeMillis()
		DevStatusFormatter.format("path island", trip.statusLine()).forEach(context.source::sendFeedback)
		context.source.sendFeedback(Component.literal(failsafe.statusLine(target != null, trip.expectsMove, botGuards = listOf("island trip"))))
		for (island in ISLANDS) trip.blocker(IslandTrip.Target(island), now)?.let { context.source.sendFeedback(Component.literal("${island.displayName}: $it")) }
		return 1
	}

	/** The islands of the warp list. */
	private val ISLANDS: List<IslandType> by lazy { Warps.all.map { it.island }.distinct() }
}

/** What `island <name>` means: an island warps land on, as in the suggestions, or where the `/warp` destination of that [name] lands. */
internal fun islandTarget(name: String): IslandTrip.Target? =
	Warps.all.firstOrNull { it.island.name.equals(name, ignoreCase = true) }?.let { IslandTrip.Target(it.island) }
		?: Warps.byName(name)?.let { IslandTrip.Target(it.island, it.landing) }
