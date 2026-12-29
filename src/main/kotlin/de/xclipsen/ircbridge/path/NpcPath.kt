package de.xclipsen.ircbridge.path

import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MobNametag
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.NamedNpc
import de.xclipsen.ircbridge.automation.safety.BotChat
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.automation.travel.FeetBlock
import de.xclipsen.ircbridge.automation.travel.IslandTrip
import de.xclipsen.ircbridge.automation.travel.PortalTrip
import de.xclipsen.ircbridge.automation.travel.PortalWalk
import de.xclipsen.ircbridge.automation.travel.ReachStands
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.TravelOptions
import de.xclipsen.ircbridge.automation.travel.Traveler
import de.xclipsen.ircbridge.automation.travel.WarpPlace
import de.xclipsen.ircbridge.debug.PathIsland
import de.xclipsen.ircbridge.debug.PathMeasure
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.phys.Vec3
import java.util.Locale

/**
 * `/xclipsen path <npc>` and `/path <npc>` (docs/travel.md, "To an NPC"): walks and warps to an NPC of the [NpcList], also on
 * another island, and stops in front of it with a look at it. It clicks nothing. [PathBot] runs it, [NpcVisit] has the
 * rules. Client thread only.
 */
internal object NpcPath {
	private val traveler get() = PathBot.traveler

	/** The same for every walk: its loop guard counts them all. */
	private val trip = PortalTrip(IslandTrip(log = PathMeasure::write), PortalWalk(traveler), log = PathMeasure::write)

	private class Walk(val npc: Npc) : PathJob, NpcBody {
		private val visit = NpcVisit(this, npc.places)
		private var place = npc.places.first()

		/** The chunk of [place] is not loaded yet: where the feet go there may still change. */
		private var isGuessed = false
		private var entity: Entity? = null
		private var hasWarped = false
		private var isFacing = false
		override val label = npc.fullName
		override val command = "/path"

		/** The name tags of the others on its island. */
		private val others: Set<String> by lazy { NpcList.all.filter { it !== npc && it.island == npc.island }.flatMapTo(HashSet()) { it.tags } - npc.tags }

		// ── For the bot ───────────────────────────────────────────────

		private val isGoing: Boolean get() = trip.state == IslandTrip.State.GOING
		override val expectsMove: Boolean get() = trip.expectsMove
		override val skipsGuards: Boolean get() = trip.skipsGuards
		override val waits: Boolean get() = isGoing && !trip.steers

		override fun beforeGuards() {
			val client = Minecraft.getInstance()
			// A click in the chat's list leaves the chat open.
			if (PathBot.ticks == 1 && client.gui.screen() is ChatScreen) client.gui.setScreen(null)
			trip.tick(System.currentTimeMillis())
			if (trip.state == IslandTrip.State.FAILED && trip.failure?.isFailsafe == true) return PathBot.failsafeStop("island trip", trip.failureText)
			trip.restMinutes?.let { PathBot.stop("warped there too often", BotStopCause.END, message = "Warped to ${npc.island.displayName} too often already, the next warp there is in $it min.") }
		}

		override fun tick(client: Minecraft, player: LocalPlayer): Boolean {
			if (isGoing) {
				if (!trip.expectsMove) {
					if (traveler.phase == Traveler.Phase.IDLE) traveler.hold()
					return true
				}
				hasWarped = true
				// The keys are up before the teleport, and the next world is none of the traveler's.
				if (traveler.phase != Traveler.Phase.IDLE) traveler.stop()
				// The camera of the last steps onto a portal.
				HumanRotation.onTick(player)
				return false
			}
			if (hasWarped && trip.state == IslandTrip.State.ARRIVED) {
				hasWarped = false
				PathBot.landed(player)
			}
			visit.tick()
			visit.outcome?.let {
				finish(it)
				return false
			}
			if (visit.state == NpcVisit.State.FACE) {
				HumanRotation.onTick(player)
				return false
			}
			if (isGuessed && visit.state == NpcVisit.State.GO) goNear()
			return true
		}

		private fun finish(outcome: NpcVisit.Outcome) {
			val message = when (outcome) {
				NpcVisit.Outcome.ARRIVED -> String.format(Locale.ROOT, "Arrived %s %s after %.1f s.", if (isClose) "at" else "near", npc.name, PathBot.ticks / 20.0)
				NpcVisit.Outcome.NOT_HERE -> "${npc.name} is not here right now${if (visit.problem.isEmpty()) "" else ", and no way leads to another place of theirs (${visit.problem})"}."
				NpcVisit.Outcome.NO_WAY -> noWay(npc, visit.problem)
			}
			PathBot.stop(outcome.name.lowercase(Locale.ROOT), BotStopCause.END, message = message)
		}

		/** The traveler has the camera on its way only. */
		override fun onFrame(player: LocalPlayer) {
			if (traveler.phase == Traveler.Phase.IDLE) HumanRotation.onFrame(player)
		}

		override fun onMessage(text: String, overlay: Boolean) {
			if (!overlay) trip.onMessage(text, System.currentTimeMillis())
		}

		override fun onWorldChange() {
			val wasGoing = isGoing
			trip.onWorldChange(System.currentTimeMillis())
			// Everybody is taken off a server that restarts.
			if (!wasGoing && trip.expectsMove) PathBot.stop("the server restarted", BotStopCause.END)
		}

		override fun release() = trip.stop()

		override fun statusText(): String =
			"state=${visit.state.name.lowercase(Locale.ROOT)}, place=${place.x} ${place.y} ${place.z}, places=${npc.places.size}, seen=${entity?.let { "${it.blockX} ${it.blockY} ${it.blockZ}" } ?: "no"}, " +
				"problem=${visit.problem.replace(',', ';').ifEmpty { "-" }}, trip=${trip.state.name.lowercase(Locale.ROOT)}, traveler=${traveler.status.name.lowercase(Locale.ROOT)}"

		// ── For the visit ─────────────────────────────────────────────

		override val tick: Long get() = HotbarSwapGuard.currentTick()
		override val way: Traveler.Status get() = traveler.status

		override fun travelTo(place: BlockPos) {
			this.place = place
			entity = null
			trip.start(target(npc, place), System.currentTimeMillis())
		}

		override val travel: IslandTrip.State get() = trip.state

		override fun nearest(left: List<BlockPos>): BlockPos {
			val player = Minecraft.getInstance().player
			return if (player == null || LocationTracker.currentIsland != npc.island) left.first() else NpcVisit.nearest(npc.island, WarpPlace(player.x, player.y, player.z), left)
		}

		override fun goNear() {
			val feet = FeetBlock.of(Minecraft.getInstance().level ?: return, place)
			isGuessed = !feet.isLoaded
			traveler.goTo(TravelGoal.Near(place.x + 0.5, (feet.y ?: (place.y - 1)).toDouble(), place.z + 0.5, NEAR_RADIUS), npc.name)
		}

		override val seesNpc: Boolean get() = find() != null

		override fun goToStand(without: Set<Long>): Boolean {
			val cells = EtherwarpRays.levelCells(Minecraft.getInstance().level ?: return false)
			val head = head(find() ?: return false)
			val stands = STAND_REACHES.firstNotNullOfOrNull { reach ->
				ReachStands.find(cells, head.x, head.y, head.z, reach, STAND_APART).also { it.removeAll(without) }.takeIf { !it.isEmpty() }
			} ?: return false
			isGuessed = false
			traveler.goTo(TravelGoal.AnyOf(stands), npc.name)
			return true
		}

		override val isClose: Boolean get() = Minecraft.getInstance().player?.let { player -> find()?.let { head(it).distanceTo(player.eyePosition) <= CLOSE_BLOCKS } } == true

		override fun face(): Boolean {
			val player = Minecraft.getInstance().player ?: return false
			if (isFacing) return HumanRotation.isSettled(player)
			isFacing = true
			traveler.stop()
			val eyes = player.eyePosition
			val at = find()?.let(::head) ?: return false
			val look = EtherwarpRays.rotationTo(eyes.x, eyes.y, eyes.z, at.x, at.y, at.z)
			HumanRotation.setTarget(player, look[0], look[1], durationMs = TURN_MS)
			return false
		}

		override val problem: String get() = if (trip.state == IslandTrip.State.FAILED) trip.failureText else traveler.failureText

		/** By the name above it near one of its places, or whoever stands at the place under a name nobody else there has. */
		private fun find(): Entity? {
			val client = Minecraft.getInstance()
			val level = client.level ?: return null
			val feet = client.player?.position() ?: return null
			entity?.takeIf { it.isAlive && level.getEntity(it.id) === it }?.let { return it }
			// Nobody further away is loaded: no search through all names on a long way.
			if (npc.places.none { it.distToCenterSqr(feet) <= LOADED_BLOCKS * LOADED_BLOCKS }) return null
			val seen = NamedNpc.findAll(level) { npc.isNamed(BotChat.plain(it)) }
			entity = NpcVisit.pick(seen.map { it.blockPosition() }, place, npc.places, if (npc.hasTwins) TWIN_BLOCKS else SEEN_BLOCKS)?.let(seen::get) ?: nameless(level, feet)
			return entity
		}

		private fun nameless(level: ClientLevel, feet: Vec3): Entity? {
			val at = Vec3(place.x + 0.5, place.y - 0.5, place.z + 0.5)
			// Only from near, when the names are loaded, too.
			if (feet.distanceTo(at) > NAMES_BLOCKS) return null
			return NamedNpc.at(level, at, SAME_PLACE_BLOCKS) { tag -> BotChat.plain(tag).let { NpcList.plain(it) in others || MobNametag.parse(it)?.health != null } }
		}

		/** Where it is looked at; only its name may be loaded, or be all there is of it. */
		private fun head(entity: Entity) = Vec3(entity.x, if (entity is ArmorStand) entity.y + 0.5 else entity.eyeY, entity.z)
	}

	private fun target(npc: Npc, place: BlockPos) = IslandTrip.Target(npc.island, WarpPlace(place.x + 0.5, place.y.toDouble(), place.z + 0.5))

	private fun noWay(npc: Npc, why: String) = "No way to ${npc.fullName} from here: $why."

	/** Sets out for [npc], also from a walk to another one. Why it cannot (a sentence), or null. */
	private fun start(client: Minecraft, npc: Npc): String? {
		val player = client.player ?: return "Join a world first."
		val running = PathBot.job
		val problem = PathBot.startBlocker()
			?: if (running != null && running !is Walk) "stop ${running.command} first" else if (PathIsland.isRunning) "stop /xclipsen dev path island first" else null
		if (problem != null) return "Can't go to ${npc.fullName}: $problem."
		val now = System.currentTimeMillis()
		val blockers = npc.places.map { trip.blocker(target(npc, it), now) }
		if (null !in blockers) return noWay(npc, blockers.first().orEmpty())
		traveler.options = TravelOptions(scrolls = true)
		PathBot.start(player, Walk(npc))
		return null
	}

	// ── Commands ──────────────────────────────────────────────────────

	/** `[name] <npc>` and `[name] stop`: under `/xclipsen` and on its own. */
	fun command(name: String): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal(name)
			.executes { fail(it, "Which NPC? /path <name>, and /path stop ends the walk.") }
			.then(ClientCommandManager.literal("stop").executes(::stop))
			.then(
				ClientCommandManager.argument("npc", StringArgumentType.greedyString())
					.suggests { _, builder ->
						NpcList.suggestions(builder.remaining, LocationTracker.currentIsland).forEach(builder::suggest)
						builder.buildFuture()
					}
					.executes(::go),
			)

	private fun go(context: CommandContext<FabricClientCommandSource>): Int {
		val typed = StringArgumentType.getString(context, "npc").trim()
		val meant = NpcList.meant(typed, LocationTracker.currentIsland)
		if (meant.size > 1) return choose(typed, meant)
		val npc = meant.firstOrNull() ?: return fail(context, NpcList.inRift(typed)?.let { "${it.name} is in the Rift: /path leads there only while you are in it." } ?: "No NPC on the list is called \"${typed.take(MOST_ECHOED)}\".")
		start(context.source.client, npc)?.let { return fail(context, it) }
		PathMeasure.write("NPC ${npc.fullName}")
		PathMeasure.say("On the way to ${npc.fullName}. Your own movement keys, a screen or /path stop end it.")
		return 1
	}

	/** A line to click for each of the [npcs], which fit [typed] equally well. */
	private fun choose(typed: String, npcs: List<Npc>): Int {
		PathMeasure.say("\"${typed.take(MOST_ECHOED)}\" fits ${npcs.size} NPCs, click one:")
		val player = Minecraft.getInstance().player ?: return 0
		for (npc in npcs.take(MOST_CHOICES)) {
			player.sendSystemMessage(
				Component.literal("  ${npc.name} ").withStyle(ChatFormatting.AQUA).append(Component.literal("(${npc.island.displayName})").withStyle(ChatFormatting.GRAY)).withStyle { style ->
					style.withClickEvent(ClickEvent.RunCommand("/xclipsen path ${npc.fullName}")).withHoverEvent(HoverEvent.ShowText(Component.literal("Go to ${npc.fullName}")))
				},
			)
		}
		if (npcs.size > MOST_CHOICES) player.sendSystemMessage(Component.literal("  ${npcs.size - MOST_CHOICES} more: type more of the name.").withStyle(ChatFormatting.GRAY))
		return 1
	}

	private fun stop(context: CommandContext<FabricClientCommandSource>): Int {
		if (PathBot.job !is Walk) return fail(context, "Nothing to stop: no walk to an NPC is under way.")
		PathBot.stop("by command", BotStopCause.USER)
		return 1
	}

	private fun fail(context: CommandContext<FabricClientCommandSource>, text: String): Int {
		context.source.sendError(Component.literal(text))
		return 0
	}

	private const val MOST_CHOICES = 8
	private const val MOST_ECHOED = 40

	/** This near to its known place the feet stop when it is not in sight by then. */
	private const val NEAR_RADIUS = 3.0

	/** From its head to the player's; further away only when nothing nearer will do, as behind a counter. */
	private val STAND_REACHES = listOf(3.0, 5.0)

	/** Beside the body, not in it. */
	private const val STAND_APART = 1.2
	private const val CLOSE_BLOCKS = 5.0

	/** So far from its known places a body with its name is it, and with others of that name around. */
	private const val SEEN_BLOCKS = 24.0
	private const val TWIN_BLOCKS = 5.0
	private const val SAME_PLACE_BLOCKS = 2.0
	private const val NAMES_BLOCKS = 16.0
	private const val LOADED_BLOCKS = 128.0
	private val TURN_MS = 200..360
}
