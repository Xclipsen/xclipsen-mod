package de.xclipsen.ircbridge.debug

import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import de.xclipsen.ircbridge.DevStatusFormatter
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.LoaderBridge
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.MiningDiagnostics
import de.xclipsen.ircbridge.ServerTickTracker
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.EtherwarpStep
import de.xclipsen.ircbridge.automation.travel.Transmission
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import de.xclipsen.ircbridge.hideonleaf.HideonleafItems
import de.xclipsen.ircbridge.path.PathBot
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import org.slf4j.LoggerFactory

/**
 * Measures how the player moves on Hypixel, for the shared pathfinding: `/xclipsen dev path status` prints everything
 * the client knows about the body right now, `/xclipsen dev path record [name]` records the player's own movement
 * ([PathRecording]). Read-only: no key, no camera turn, no packet.
 *
 * Lines are `[PTDBG t=<client tick>]` in `latest.log`; builds from the privat channel ([LoaderBridge.hasPrivateBuild])
 * also upload them on [MiningDiagnostics]' channel (`POST /api/mining/debug`). Client thread only; the hooks check
 * [isRecording] first. An error in a hook ends the recording instead of reaching the packet handler.
 */
internal object PathMeasure {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/path")
	private const val TAG = "PTDBG"
	private const val DEFAULT_NAME = "walk"

	private val recording = PathRecording(::write)
	private val sneakLook = SneakLook()

	val isRecording: Boolean
		get() = recording.active

	val tally: PathRecording.Tally
		get() = recording.tally

	/** What happens from now on counts for the next stage of [PathCourse]. */
	fun newTally() {
		recording.tally = PathRecording.Tally()
	}

	/** The world the recording started in. */
	private var level: Level? = null
	private var startNanos = 0L
	private var startServerTicks = 0L
	private var lastUseTick = -1L

	/** The stack last looked at, so a tick with the same one reads no item data. */
	private var heldStack: ItemStack? = null
	private var heldId = ""

	private val tick: Long
		get() = HotbarSwapGuard.currentTick()

	/** Packets are handled between two ticks: their delays count up to the first tick that sees them. */
	private val nextTick: Long
		get() = tick + 1

	/** One line of the path trace, for [PathBot] and [PathCourse] too. */
	fun write(message: String) {
		val now = tick
		LOGGER.info("[{} t={}] {}", TAG, now, message)
		if (LoaderBridge.hasPrivateBuild) MiningDiagnostics.upload.enqueue(TAG, now, message)
	}

	private inline fun safely(hook: String, block: () -> Unit) {
		try {
			block()
		} catch (error: RuntimeException) {
			LOGGER.warn("Path recording ended by an error in {}", hook, error)
			stop("internal error")
		}
	}

	// ── Hooks ─────────────────────────────────────────────────────────

	/** Per frame, after the mouse turned the camera. */
	fun onFrame() {
		if (!recording.active) return
		val player = Minecraft.getInstance().player ?: return
		recording.frame(System.nanoTime(), player.yRot, player.xRot)
	}

	/** End of every client tick. */
	fun onTick(client: Minecraft) {
		if (!recording.active && !sneakLook.waiting) return
		val player = client.player ?: return
		sneakLook.tick(tick, player.isShiftKeyDown, player.getAttributeValue(Attributes.STEP_HEIGHT))?.let { result ->
			write("SNEAK $result")
			say("While sneaking: $result")
		}
		if (recording.active) safely("onTick") { recordTick(client, player) }
	}

	private fun recordTick(client: Minecraft, player: LocalPlayer) {
		val now = tick
		val body = WalkPhysics.read(player)
		recording.attributes(
			Math.round(PathStatus.speedStat(player)).toInt(), body.stepHeight, body.gravity, player.getAttributeValue(Attributes.JUMP_STRENGTH),
			PathStatus.jumpBoost(player), player.getAttributeValue(Attributes.SAFE_FALL_DISTANCE), body.fallDamageMultiplier,
		)
		val stack = player.mainHandItem
		if (stack !== heldStack) {
			heldStack = stack
			heldId = PathStatus.itemId(stack)
		}
		recording.held(heldId, player.inventory.selectedSlot)
		if (player.onGround()) {
			val block = player.level().getBlockState(player.blockPosBelowThatAffectsMyMovement).block
			recording.ground(BuiltInRegistries.BLOCK.getKey(block).path, block.friction)
		}
		val barFresh = HideonleafItems.healthFraction() >= 0.0
		recording.health(now, player.health, player.absorptionAmount, player.hurtTime > 0, if (barFresh) "${HideonleafItems.health}/${HideonleafItems.maxHealth}" else null)
		val motion = player.deltaMovement
		recording.tick(
			now, System.nanoTime(), player.x, player.y, player.z, motion.x, motion.y, motion.z, player.onGround(), player.isShiftKeyDown,
			player.isSprinting, client.gui.screen() != null, player.input.keyPresses, player.yRot, player.xRot,
		)
		if (recording.full) stop("5 minutes are over")
	}

	/** A use packet leaves the client (one per hand and block; the first of a tick counts). */
	fun onUseSent() {
		val client = Minecraft.getInstance()
		if (!client.isSameThread || lastUseTick == tick) return
		safely("onUseSent") {
			lastUseTick = tick
			val player = client.player ?: return
			val stack = player.mainHandItem
			if (!AotvItems.transmits(stack)) return
			// The server knows the sneak key as of the last input packet.
			val ether = player.lastSentInput.shift() && AotvItems.hasEtherwarp(stack)
			recording.warpClick(
				tick, ether, player.yRot, player.xRot, predictLanding(player, stack, ether), AotvMana.currentMana(),
			)
		}
	}

	/** Where the warp of this look lands (feet), or null when the ray finds nothing. */
	private fun predictLanding(player: LocalPlayer, stack: ItemStack, ether: Boolean): DoubleArray? {
		val cells = EtherwarpRays.levelCells(Minecraft.getInstance().level ?: return null)
		val look = EtherwarpRays.look(player.yRot, player.xRot)
		if (!ether) {
			return Transmission.predict(cells, player.x, player.y, player.z, EtherwarpRays.STAND_EYE_HEIGHT, look[0], look[1], look[2], AotvItems.transmissionRange(stack))
		}
		val eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
		val target = EtherwarpRays.etherwarpTarget(cells, player.x, eyeY, player.z, look[0], look[1], look[2], AotvItems.etherwarpRange(stack))
		if (target == EtherwarpRays.NONE) return null
		val landing = EtherwarpRays.etherwarpLanding(cells, target)
		return doubleArrayOf(BlockPos.getX(landing) + 0.5, BlockPos.getY(landing) + ETHERWARP_LIFT, BlockPos.getZ(landing) + 0.5)
	}

	private var fromX = 0.0
	private var fromY = 0.0
	private var fromZ = 0.0
	private var positionPending = false

	/** A server position packet on the client thread, before it moves the player. The first one of a new world is no move. */
	fun beforeServerPosition() {
		val client = Minecraft.getInstance()
		if (client.level !== level) return stop("world change")
		val player = client.player ?: return
		fromX = player.x
		fromY = player.y
		fromZ = player.z
		positionPending = true
	}

	/** The same packet, after it moved the player. */
	fun afterServerPosition() {
		if (!positionPending) return
		positionPending = false
		val player = Minecraft.getInstance().player ?: return
		safely("afterServerPosition") { recording.serverPosition(nextTick, fromX, fromY, fromZ, player.x, player.y, player.z) }
	}

	/** Chat or action bar: only Hypixel's own refusals of a warp click are read, no other text. */
	fun onGameMessage(message: Component) {
		if (!recording.active) return
		safely("onGameMessage") {
			val refusal = EtherwarpStep.refusalOf(message.string) ?: return
			if (Minecraft.getInstance().isSameThread) recording.warpChat(nextTick, refusal, EtherwarpStep.isManaRefusal(refusal))
		}
	}

	/** Level change, disconnect, developer mode off or client stop. */
	fun stop(why: String) {
		positionPending = false
		level = null
		heldStack = null
		sneakLook.cancel()
		if (!recording.active) return
		val tps = ServerTickTracker.tps(ServerTickTracker.currentTickCount() - startServerTicks, (System.nanoTime() - startNanos) / 1.0E9)
		val summary = recording.stop(why, tps) ?: return
		say("Recording \"${summary.name}\" ended ($why): ${summary.text()}. ${if (LoaderBridge.hasPrivateBuild) "Uploaded, and in latest.log." else "In latest.log (this build uploads nothing)."}")
	}

	fun say(text: String) {
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal("§b[Path] §f$text"))
	}

	// ── Commands ──────────────────────────────────────────────────────

	/** `/xclipsen dev path status`, `record [name]`, [PathGoto]'s `goto <x> <y> <z>`, `course [full|stop]` and `stop`, and [PathIsland]'s `island`. */
	fun devCommand(requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("path")
			.then(ClientCommandManager.literal("status").executes { if (requireDevMode(it)) showStatus(it) else 0 })
			.then(PathGoto.gotoCommand(requireDevMode))
			.then(PathGoto.courseCommand(requireDevMode))
			.then(PathGoto.stopCommand(requireDevMode))
			.then(PathIsland.command(requireDevMode))
			.then(
				ClientCommandManager.literal("record")
					.executes { if (requireDevMode(it)) toggleRecording(it, DEFAULT_NAME) else 0 }
					.then(
						ClientCommandManager.argument("name", StringArgumentType.word())
							.executes { if (requireDevMode(it)) toggleRecording(it, StringArgumentType.getString(it, "name")) else 0 },
					),
			)
			.then(ClientCommandManager.literal("warps").executes { if (requireDevMode(it)) PathWarps.show(it.source) else 0 })

	private fun toggleRecording(context: CommandContext<FabricClientCommandSource>, name: String): Int {
		if (recording.active) {
			stop("by command")
			return 1
		}
		if (!PathRecording.isValidName(name)) {
			context.source.sendError(Component.literal("A recording name has 1 to 32 letters, digits, _ or -."))
			return 0
		}
		start(name, context.source.player)
		say("Recording \"$name\": walk as you always do. The same command ends it, a world change or 5 minutes do too.")
		return 1
	}

	fun start(name: String, player: LocalPlayer) {
		startNanos = System.nanoTime()
		startServerTicks = ServerTickTracker.currentTickCount()
		lastUseTick = -1L
		heldStack = null
		level = player.level()
		recording.start(
			name, "mod=${DebugUploadChannel.modVersion} island=${LocationTracker.currentIsland} area='${LocationTracker.currentArea}'",
			startNanos, player.x, player.y, player.z,
		)
	}

	private fun showStatus(context: CommandContext<FabricClientCommandSource>): Int {
		val client = Minecraft.getInstance()
		val player = context.source.player
		val status = PathStatus.line(client, player)
		write("STATUS $status")
		DevStatusFormatter.format("path", status).forEach(context.source::sendFeedback)
		DevStatusFormatter.format("path run", PathBot.statusLine()).forEach(context.source::sendFeedback)
		context.source.sendFeedback(Component.literal(PathBot.failsafeLine()))
		val sneaking = player.isShiftKeyDown
		sneakLook.arm(tick, if (sneaking) null else player.getAttributeValue(Attributes.STEP_HEIGHT))
		say(if (sneaking) "You are sneaking: keep it for a second, the step height is read again." else "Now sneak for a second (within 30 s): the step height while sneaking is read too.")
		return 1
	}

	/** Hypixel's etherwarp puts the feet this far above the block. */
	private const val ETHERWARP_LIFT = 0.05
}
