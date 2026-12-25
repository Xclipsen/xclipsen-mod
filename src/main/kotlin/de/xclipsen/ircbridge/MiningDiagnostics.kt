package de.xclipsen.ircbridge

import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import de.xclipsen.ircbridge.autominer.AutoMinerBot
import de.xclipsen.ircbridge.debug.DebugUploadChannel
import de.xclipsen.ircbridge.mixin.MultiPlayerGameModeAccessor
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundBlockChangedAckPacket
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import org.slf4j.LoggerFactory
import java.util.Locale

/**
 * Records how Hypixel's mining timing works (`/xclipsen dev miner diag on`), for a future Auto Miner: every dig the
 * client starts, its own progress and break, the server's destruction stages, block updates around the block and the
 * block-changed acks, one summary per dig ([MiningDigTracker]), mining chat lines and a context line (island, ping,
 * Mining Speed, tool, effects). Lines go to the mod backend (`POST /api/mining/debug`, tag `MNDBG`) through the shared
 * [DebugUploadChannel] and to the debug log; `summary` aggregates per ore family.
 *
 * Off by default and never persisted; records only on Hypixel SkyBlock. The mixin hooks (`MultiPlayerGameMode`,
 * `ClientPacketListener`, `ClientLevel`, the packet send path) only observe and check [recording] first; everything runs
 * on the client thread, nothing per frame, all state bounded and reset on world change and disconnect.
 */
internal object MiningDiagnostics {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/mining_diag")
	private const val TAG = "MNDBG"
	private const val CONTEXT_INTERVAL_TICKS = 1200L

	/** Runtime toggle (`/xclipsen dev miner diag on|off`); off after every client start. */
	var enabled = false
		private set

	val upload = DebugUploadChannel(
		name = "Mining",
		loggerName = "xclipsen_mod/mining_upload",
		route = "/api/mining/debug",
		gate = { enabled || recordsRun },
		gateDetail = { " (diagnostic=$enabled, records every run=${LoaderBridge.hasPrivateBuild})" },
	)

	/**
	 * A miner runs on a build from the privat channel: its trace is uploaded without the command, so a run that went
	 * wrong can be watched as a replay. Only that trace; this diagnostic's own lines still need [enabled].
	 */
	private val recordsRun: Boolean
		get() = AutoMinerBot.isRunning && LoaderBridge.hasPrivateBuild

	private val tracker = MiningDigTracker(::write)

	/** What the mixin hooks check first: on, and on Hypixel SkyBlock. */
	val recording: Boolean
		get() = enabled && LocationTracker.isOnHypixelSkyBlock

	private var linesWritten = 0L
	private var contextReason: String? = null
	private var lastContextTick = Long.MIN_VALUE / 2
	private var lastIsland: IslandType? = null
	private var lastServer: String? = null

	/** The block `destroyBlock` is about to break (HEAD), read back at its RETURN. */
	private var breakingPos = Long.MIN_VALUE
	private var breakingState: BlockState? = null

	/** A client break with no dig yet: an instabreak, whose START_DESTROY_BLOCK packet follows in the same call. */
	private class PendingBreak(val pos: Long, val state: BlockState, val ok: Boolean, val tick: Long)

	private var pendingBreak: PendingBreak? = null

	private val tick: Long
		get() = HotbarSwapGuard.currentTick()

	/**
	 * Runs a hook body. The hooks sit in packet handlers, where an exception would disconnect the player: an error
	 * turns the diagnostic off instead, once, with a note in chat and the stack trace in the log.
	 */
	private inline fun safely(hook: String, block: () -> Unit) {
		try {
			block()
		} catch (error: RuntimeException) {
			fail(hook, error)
		}
	}

	private fun fail(hook: String, error: RuntimeException) {
		if (!enabled) return
		enabled = false
		pendingBreak = null
		breakingState = null
		LOGGER.warn("Mining diagnostic turned off after an error in {}", hook, error)
		val client = Minecraft.getInstance()
		client.execute {
			client.player?.sendSystemMessage(Component.literal("[Xclipsen] Mining diagnostic turned off after an internal error (see latest.log).").withStyle(ChatFormatting.RED))
		}
	}

	private fun write(message: String) {
		val now = tick
		linesWritten++
		LOGGER.debug("[{} t={}] {}", TAG, now, message)
		upload.capture(TAG, now, message)
	}

	// ── Lifecycle ─────────────────────────────────────────────────────

	/** End of every client tick: the upload, open digs and the context line. */
	fun onTick(client: Minecraft) {
		upload.onTick()
		val now = tick
		pendingBreak?.takeIf { it.tick < now }?.let { stale ->
			pendingBreak = null
			if (recording) write("CLIENT break pos=${MiningDigTracker.pos(stale.pos)} block=${blockId(stale.state)} ok=${stale.ok} dig=-")
		}
		if (!recording) return
		safely("onTick") {
			MiningSpeedTracker.onTick(client)
			tracker.tick(now)
			writeContextIfDue(client, now)
		}
	}

	/** Level change or disconnect: summarises the open digs and forgets positions; a disconnect also flushes the upload. */
	fun onWorldChange(disconnect: Boolean) {
		tracker.finishAll(tick)
		pendingBreak = null
		breakingState = null
		lastIsland = null
		lastServer = null
		if (disconnect) upload.onDisconnect()
	}

	fun onAccountChanged() {
		upload.onAccountChanged()
		tracker.summary.clear()
	}

	fun shutdown() = upload.shutdown()

	// ── Client dig (MultiPlayerGameMode and the packet send path) ─────

	fun beforeClientDestroy(pos: BlockPos) {
		safely("beforeClientDestroy") {
			val level = Minecraft.getInstance().level ?: return
			breakingPos = pos.asLong()
			breakingState = level.getBlockState(pos)
		}
	}

	fun afterClientDestroy(pos: BlockPos, ok: Boolean) {
		safely("afterClientDestroy") {
			val key = pos.asLong()
			val state = breakingState?.takeIf { breakingPos == key } ?: return
			breakingState = null
			val now = tick
			if (!tracker.clientBreak(key, ok, now)) pendingBreak = PendingBreak(key, state, ok, now)
		}
	}

	/** An outgoing block action (any thread; only the client thread's own digging is recorded). */
	fun onActionSent(packet: ServerboundPlayerActionPacket) {
		safely("onActionSent") {
			val client = Minecraft.getInstance()
			if (!client.isSameThread) return
			val key = packet.pos.asLong()
			when (packet.action) {
				ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK -> startDig(client, packet.pos, packet.direction, packet.sequence)
				ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK -> tracker.abortSent(key, destroyProgress(client), tick)
				ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK -> tracker.stopSent(key, packet.sequence, tick)
				ServerboundPlayerActionPacket.Action.CHANGE_DESTROY_DIRECTION -> tracker.directionSent(key, packet.direction.serializedName, tick)
				else -> Unit
			}
		}
	}

	private fun startDig(client: Minecraft, pos: BlockPos, direction: Direction, seq: Int) {
		val level = client.level ?: return
		val player = client.player ?: return
		val key = pos.asLong()
		val now = tick
		val pending = pendingBreak?.takeIf { it.pos == key && it.tick == now }
		if (pending != null) pendingBreak = null
		val state = pending?.state ?: level.getBlockState(pos)
		if (pending == null && (state.isAir || state.`is`(Blocks.BEDROCK))) return
		val oreFamily = HypixelOres.family(state)
		val strength = HypixelOres.strength(state) ?: HypixelOres.hardStoneStrength(state)
		val speed = MiningSpreadFeature.miningSpeed(oreFamily)
		tracker.start(
			DigStart(
				pos = key,
				face = direction.serializedName,
				block = blockId(state),
				stateId = Block.getId(state),
				family = family(state),
				strength = strength,
				speed = speed,
				predictedTicks = if (strength != null && speed != null) HypixelOres.miningTicks(strength, speed) else null,
				clientPerTick = state.getDestroyProgress(player, level, pos),
				ping = ping(client),
				seq = seq,
				instabreak = pending != null,
				instabreakOk = pending?.ok == true,
			),
			now,
			System.currentTimeMillis(),
		)
	}

	// ── Server side (ClientPacketListener, ClientLevel), client thread ─

	fun onBlockDestruction(packet: ClientboundBlockDestructionPacket) {
		safely("onBlockDestruction") {
			val key = packet.pos.asLong()
			if (!tracker.isTracked(key)) return
			val self = Minecraft.getInstance().player?.id == packet.id
			tracker.serverStage(key, packet.progress, packet.id, self, tick, System.currentTimeMillis())
		}
	}

	fun onBlockUpdate(packet: ClientboundBlockUpdatePacket) {
		safely("onBlockUpdate") {
			if (tracker.hasTracked) serverBlock(packet.pos, packet.blockState, "single")
		}
	}

	fun onSectionBlocksUpdate(packet: ClientboundSectionBlocksUpdatePacket) {
		safely("onSectionBlocksUpdate") {
			if (!tracker.hasTracked) return
			// The position is a mutable cursor; serverBlock only packs it.
			packet.runUpdates { pos, state -> serverBlock(pos, state, "section") }
		}
	}

	fun onBlockChangedAck(packet: ClientboundBlockChangedAckPacket) {
		safely("onBlockChangedAck") {
			if (tracker.hasTracked) tracker.ack(packet.sequence(), tick, System.currentTimeMillis())
		}
	}

	/** The prediction handler syncs [pos] to the server's [state] after an ack; written when that changes the block. */
	fun onPredictionSettled(level: ClientLevel, pos: BlockPos, state: BlockState) {
		safely("onPredictionSettled") {
			val key = pos.asLong()
			if (!tracker.isTracked(key)) return
			val current = level.getBlockState(pos)
			if (current != state) tracker.restore(key, blockId(current), blockId(state), tick)
		}
	}

	/** Before the client applies the update, so the level still shows the old (possibly predicted) state. */
	private fun serverBlock(pos: BlockPos, state: BlockState, source: String) {
		val key = pos.asLong()
		if (!tracker.isNear(key, MiningDigTracker.SPREAD_RADIUS)) return
		val client = Minecraft.getInstance()
		val level = client.level ?: return
		val old = level.getBlockState(pos)
		val progress = if (tracker.isDigging(key)) destroyProgress(client) else Float.NaN
		tracker.serverBlock(key, blockId(old), family(old), blockId(state), source, tick, System.currentTimeMillis(), progress)
	}

	// ── Chat ──────────────────────────────────────────────────────────

	fun onGameMessage(message: Component, overlay: Boolean) {
		safely("onGameMessage") {
			if (overlay || !recording) return
			val text = message.string
			val kind = MiningDiagText.chatKind(text) ?: return
			val line = MiningDiagText.chatLine(kind, text)
			val client = Minecraft.getInstance()
			if (client.isSameThread) write(line) else client.execute { if (recording) write(line) }
		}
	}

	// ── Context ───────────────────────────────────────────────────────

	private fun writeContextIfDue(client: Minecraft, now: Long) {
		val island = LocationTracker.currentIsland
		val server = LocationTracker.currentServerName
		val reason = contextReason ?: when {
			island != IslandType.NONE && island != lastIsland -> "island"
			server.isNotBlank() && server != lastServer -> "server"
			now - lastContextTick >= CONTEXT_INTERVAL_TICKS -> "periodic"
			else -> null
		} ?: return
		contextReason = null
		lastContextTick = now
		if (island != IslandType.NONE) lastIsland = island
		if (server.isNotBlank()) lastServer = server
		write(contextLine(reason, client))
	}

	private fun contextLine(reason: String, client: Minecraft): String {
		val player = client.player
		val tool = player?.mainHandItem?.takeUnless { it.isEmpty }
		val speed = MiningSpreadFeature.miningSpeed(null)
		return "CTX reason=$reason island=${LocationTracker.currentIsland} area=${MiningDiagText.quote(LocationTracker.currentArea)} " +
			"zone=${MiningDiagText.quote(LocationTracker.currentZone)} server=${LocationTracker.currentServerName.ifBlank { "-" }} " +
			"ping=${ping(client)} speed=${speed?.let { Math.round(it) } ?: "-"} speedSource=${MiningSpreadFeature.miningSpeedSource(null)} " +
			"spreadModule=${if (MiningSpreadFeature.isActive) "on" else "off"} tool=${tool?.let { MiningDiagText.quote(it.hoverName.string) } ?: "-"} " +
			"bp=${tool?.let(HypixelOres::toolBreakingPower) ?: "-"} " +
			"fatigueAmp=${player?.getEffect(MobEffects.MINING_FATIGUE)?.amplifier ?: "-"} hasteAmp=${player?.getEffect(MobEffects.HASTE)?.amplifier ?: "-"} " +
			"blockBreakSpeed=${attribute(player?.getAttributeValue(Attributes.BLOCK_BREAK_SPEED))} " +
			"miningEfficiency=${attribute(player?.getAttributeValue(Attributes.MINING_EFFICIENCY))} mod=${DebugUploadChannel.modVersion}"
	}

	// ── Commands ──────────────────────────────────────────────────────

	/** `/xclipsen dev miner diag on|off|status|summary`. */
	fun devCommand(requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("miner").then(
			ClientCommandManager.literal("diag")
				.executes { showStatus(it, requireDevMode) }
				.then(ClientCommandManager.literal("on").executes { setEnabled(it, true, requireDevMode) })
				.then(ClientCommandManager.literal("off").executes { setEnabled(it, false, requireDevMode) })
				.then(ClientCommandManager.literal("status").executes { showStatus(it, requireDevMode) })
				.then(ClientCommandManager.literal("summary").executes { showSummary(it, requireDevMode) }),
		)

	private fun setEnabled(
		context: CommandContext<FabricClientCommandSource>,
		on: Boolean,
		requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean,
	): Int {
		if (!requireDevMode(context)) return 0
		if (on == enabled) {
			context.source.sendFeedback(Component.literal("Mining diagnostic is already ${if (on) "on" else "off"}."))
			return 1
		}
		if (on) {
			enabled = true
			contextReason = "enable"
			val waiting = if (LocationTracker.isOnHypixelSkyBlock) "" else " It starts recording once you are on Hypixel SkyBlock."
			context.source.sendFeedback(Component.literal("Mining diagnostic on: digs are recorded and uploaded to the mod backend.$waiting"))
			localBackendWarning()?.let { context.source.sendFeedback(Component.literal(it).withStyle(ChatFormatting.GOLD)) }
		} else {
			// The open digs are summarised while the upload still captures.
			tracker.finishAll(tick)
			pendingBreak = null
			enabled = false
			context.source.sendFeedback(Component.literal("Mining diagnostic off. Queued lines are still uploaded; /xclipsen dev miner diag summary shows the results."))
		}
		return 1
	}

	private fun showStatus(context: CommandContext<FabricClientCommandSource>, requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): Int {
		if (!requireDevMode(context)) return 0
		context.source.sendFeedback(Component.literal("§b[Mining Diagnostic]"))
		for (line in statusLines()) context.source.sendFeedback(Component.literal("§7$line"))
		return 1
	}

	private fun showSummary(context: CommandContext<FabricClientCommandSource>, requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): Int {
		if (!requireDevMode(context)) return 0
		val lines = tracker.summary.lines()
		if (lines.isEmpty()) {
			context.source.sendFeedback(Component.literal("Mining diagnostic: no finished digs yet. Turn it on with /xclipsen dev miner diag on and mine on Hypixel SkyBlock."))
			return 1
		}
		context.source.sendFeedback(Component.literal("§b[Mining Diagnostic] ${tracker.summary.total} finished digs by ore family"))
		for (line in lines) context.source.sendFeedback(Component.literal("§7$line"))
		return 1
	}

	fun statusLines(): List<String> = listOfNotNull(
		"recording=$recording (enabled=$enabled, skyblock=${LocationTracker.isOnHypixelSkyBlock}), island=${LocationTracker.currentIsland}, " +
			"digs=${tracker.digCount} (open ${tracker.pendingDigs}), summarised=${tracker.summary.total}, lines=$linesWritten",
		"backend=${uploadBackend()}",
		localBackendWarning(),
	) + upload.statusLines()

	/** Where the uploads go: the active mod backend by name and URL (developer mode: the test server). */
	private fun uploadBackend(): String =
		XclipsenIrcBridgeClient.instance?.config()?.let(::modBackendDescription) ?: "none"

	/**
	 * Developer mode (needed for this command) points the mod backend at the test server, which collects these uploads.
	 * A custom dev backend (e.g. a local one) may not run, so the uploads could be lost: returns the hint to turn
	 * developer mode off again, or null on production or the test server.
	 */
	private fun localBackendWarning(): String? {
		val backend = XclipsenIrcBridgeClient.instance?.config()?.let(::activeModBackendBaseUrl) ?: return null
		if (backend == BridgeConfigManager.MOD_BACKEND_BASE_URL || backend == BridgeConfigManager.DEFAULT_DEV_BACKEND_BASE_URL) return null
		return "Uploads go to the custom dev backend $backend. Use /xclipsen dev off to upload to production; the diagnostic stays on."
	}

	// ── Helpers ───────────────────────────────────────────────────────

	/** The ore family, `hard_stone`, or the block id for anything else. */
	private fun family(state: BlockState): String =
		HypixelOres.family(state) ?: if (HypixelOres.isHardStone(state)) "hard_stone" else blockId(state)

	private fun blockId(state: BlockState): String {
		val key = BuiltInRegistries.BLOCK.getKey(state.block)
		return if (key.namespace == "minecraft") key.path else key.toString()
	}

	private fun destroyProgress(client: Minecraft): Float =
		(client.gameMode as? MultiPlayerGameModeAccessor)?.xclipsenDestroyProgress() ?: Float.NaN

	private fun ping(client: Minecraft): Int {
		val player = client.player ?: return -1
		return client.connection?.getPlayerInfo(player.uuid)?.latency ?: -1
	}

	private fun attribute(value: Double?): String = value?.let { String.format(Locale.ROOT, "%.3f", it) } ?: "-"
}
