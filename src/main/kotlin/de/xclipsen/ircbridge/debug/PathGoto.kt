package de.xclipsen.ircbridge.debug

import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.safety.BotFailsafe
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.automation.travel.FeetBlock
import de.xclipsen.ircbridge.automation.travel.LiquidCells
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.TravelOptions
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.path.PathBot
import de.xclipsen.ircbridge.path.PathJob
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import java.util.Locale

/**
 * `/xclipsen dev path goto <x> <y> <z>`: the shared pathfinding on its own ([PathBot]), to see in the game how it walks and
 * warps. `/xclipsen dev path stop` ends it. On the ground under water it stays a while ([UnderwaterStay]).
 * `/xclipsen dev path course` runs its stages ([PathCourse]) with the same walker and failsafes. Client thread only.
 */
internal object PathGoto {
	/** `goto` or the course runs, not a walk to an NPC. */
	val isRunning: Boolean get() = PathBot.job.let { it is Goto || it is Course }

	private val traveler get() = PathBot.traveler

	private const val COMMAND = "/xclipsen dev path goto or course"

	/** The trip to a block. */
	private class Goto : PathJob {
		private var goal: TravelGoal? = null

		/** The block asked for, as long as its chunk was not loaded: the [goal] may yet be another cell ([aim]). */
		private var typed: BlockPos? = null

		/** What the trip to the [goal] before [aim] settled on another cell took: blocks on foot, warps, `/warp`s. */
		private var walked = 0.0
		private var warps = 0
		private var scrolls = 0

		/** From the arrival at a [goal] on the ground under water on. */
		private var stay: UnderwaterStay? = null
		override var label = ""
			private set
		override val command = COMMAND

		/** Takes the feet block ([x], [y], [z]) as its goal. Why it cannot, or null: then a trip under way keeps the one it had. */
		fun take(level: ClientLevel, x: Int, y: Int, z: Int): String? {
			val before = typed
			typed = BlockPos(x, y, z)
			aim(level)?.let { problem ->
				typed = before
				return problem
			}
			walked = 0.0
			warps = 0
			scrolls = 0
			stay = null
			return null
		}

		/**
		 * Turns the [typed] block into the [goal]. Its chunk may be far beyond the loaded ones: until it is loaded the island as it is
		 * remembered says where the feet go, or else the block does. Why nobody can go there, or null.
		 */
		private fun aim(level: ClientLevel): String? {
			val block = typed ?: return null
			val feet = FeetBlock.of(level, block)
			val feetY = feet.y ?: if (feet.isLoaded) return "nobody can stand at ${block.x} ${block.y} ${block.z}" else block.y
			val cell = BlockPos.asLong(block.x, feetY, block.z)
			goal = if (LiquidCells.surface(EtherwarpRays.levelCells(level), cell) != null) TravelGoal.AnyOf(cell) else TravelGoal.Near(block.x + 0.5, feetY.toDouble(), block.z + 0.5, ARRIVED_RADIUS)
			label = "${block.x} $feetY ${block.z}"
			if (feet.isLoaded) typed = null
			return null
		}

		override fun tick(client: Minecraft, player: LocalPlayer): Boolean {
			val before = goal
			client.level?.let(::aim)?.let {
				PathBot.stop(it, BotStopCause.END)
				return false
			}
			// In the first tick the last trip is still the one of another goto.
			if (goal != before && PathBot.ticks > 1) traveler.trip?.let {
				walked += it.walked
				warps += it.warps
				scrolls += it.scrolls
			}
			goal?.let { traveler.goTo(it, label) }
			return true
		}

		override fun travelled(client: Minecraft, status: Traveler.Status) {
			when (status) {
				Traveler.Status.ARRIVED -> if (stay == null) arrived(client)
				Traveler.Status.FAILED -> if (traveler.failure == Traveler.Failure.STUCK) PathBot.failsafeStop("walk", traveler.failureText) else PathBot.stop(traveler.failureText, BotStopCause.END)
				else -> Unit
			}
			val stay = stay ?: return
			if (isRunning && stay.tick(status == Traveler.Status.ARRIVED)) {
				PathBot.stop("arrived", BotStopCause.END, message = "${stay.summary()} It comes up now and floats until you move.")
			}
		}

		private fun arrived(client: Minecraft) {
			val cell = goal?.cells?.first() ?: return
			val wet = LiquidCells.surface(EtherwarpRays.levelCells(client.level ?: return), cell) != null
			val trip = traveler.trip
			val message = String.format(
				Locale.ROOT, "Arrived at %s after %.1f s: %.0f blocks on foot, %d warps%s.", label, PathBot.ticks / 20.0, walked + (trip?.walked ?: 0.0), warps + (trip?.warps ?: 0),
				(scrolls + (trip?.scrolls ?: 0)).takeIf { it > 0 }?.let { ", $it by /warp" }.orEmpty(),
			)
			if (!wet || client.player?.isUnderWater != true) return PathBot.stop("arrived", BotStopCause.END, message = message)
			stay = UnderwaterStay()
			PathMeasure.say("$message It stays down here, goes up for air and down again twice, then it ends. Your own movement keys, a screen or /xclipsen dev path stop end it sooner.")
		}

		override fun onEvent(event: Traveler.Event) {
			if (event.kind == "DIVE" && event.detail.startsWith("rises")) stay?.goesUp()
		}
	}

	/** The course under way. */
	private class Course(full: Boolean) : PathJob {
		private val course = PathCourse(traveler, full) { Minecraft.getInstance().player }
		override val label = if (full) "course full" else "course"
		override val command = COMMAND

		override fun ownTeleport(tick: Long): Boolean = course.ownTeleport(tick)

		override fun tick(client: Minecraft, player: LocalPlayer): Boolean {
			if (course.tick(client, player)) return true
			PathBot.stop("the course is over", BotStopCause.END, message = "The course is over:")
			return false
		}

		/** The course leaves a stage out that no way leads to. */
		override fun travelled(client: Minecraft, status: Traveler.Status) {
			if (status == Traveler.Status.FAILED && traveler.failure == Traveler.Failure.STUCK) PathBot.failsafeStop("walk", traveler.failureText)
		}

		override fun onFrame(player: LocalPlayer) = course.onFrame(player)
		override fun onMessage(text: String, overlay: Boolean) = course.onMessage(text)
		override fun onEvent(event: Traveler.Event) = course.onEvent(event)

		override fun end() {
			course.end()
			PathMeasure.stop("course over")
		}
	}

	/** Sets out for the feet block ([x], [y], [z]); a trip under way takes it as its new goal. Why it cannot, or null. */
	private fun start(client: Minecraft, x: Int, y: Int, z: Int): String? {
		val player = client.player ?: return "no player"
		val level = client.level ?: return "no world"
		PathBot.startBlocker()?.let { return it }
		val running = PathBot.job
		if (running is Course) return "stop the course first"
		if (running != null && running !is Goto) return "stop ${running.command} first"
		val goto = running as? Goto ?: Goto()
		goto.take(level, x, y, z)?.let { return it }
		if (running != null) {
			PathBot.restart()
			return null
		}
		traveler.options = TravelOptions(scrolls = true)
		PathBot.start(player, goto)
		return null
	}

	/** Begins the course; why it cannot, or null. */
	private fun startCourse(client: Minecraft, full: Boolean): String? {
		val player = client.player ?: return "no player"
		PathBot.startBlocker()?.let { return it }
		PathBot.job?.let { return if (it is Course) "it is running" else if (it is Goto) "stop /xclipsen dev path goto first" else "stop ${it.command} first" }
		PathCourse.blocker(player)?.let { return it }
		PathMeasure.start(COURSE_NAME, player)
		PathBot.start(player, Course(full), damage = BotFailsafe.ExpectedDamage.NONE)
		return null
	}

	/** Not a walk to an NPC, which needs no developer mode. */
	fun stop(reason: String, cause: BotStopCause) {
		if (isRunning) PathBot.stop(reason, cause)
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
		val label = PathBot.job?.label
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
	private const val MAX_COORDINATE = 10_000
	private const val MIN_Y = -64
	private const val MAX_Y = 319
}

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
