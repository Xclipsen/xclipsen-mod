package de.xclipsen.ircbridge.foraging

import com.google.gson.GsonBuilder
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.mixin.MultiPlayerGameModeAccessor
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.Holder
import net.minecraft.core.component.DataComponents
import net.minecraft.core.particles.ParticleType
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ClientboundBlockChangedAckPacket
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundBundlePacket
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket
import net.minecraft.network.protocol.game.ClientboundRemoveMobEffectPacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket
import net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundPunchPacket
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundSource
import net.minecraft.world.effect.MobEffect
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.RejectedExecutionHandler
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Observe-only recorder for tree chopping (Foraging) on Galatea, so the mechanic can be rebuilt in the testmod sim.
 *
 * A session starts when the player starts breaking a log/wood/stem/leaves-like block (or a block next to a tree
 * block display) on Galatea, and ends after [IDLE_END_TICKS] without activity, on world change, disconnect,
 * `record off` or shutdown. While a session runs it records:
 *
 * - client inputs: start/continue/stop/abort with position, face and tick, client destroy stage changes, the held
 *   item and the look direction, outgoing action and swing (punch) packets;
 * - server responses within [REGION_RADIUS] of the tree: block and section updates, destroy stages, block-changed
 *   acks, level events, sounds, particles (aggregated per tick), own mob effects and attributes, entities near the
 *   tree (with custom names and block display states), titles, chat, actionbar (deduplicated) and position
 *   corrections;
 * - the tree structure (flood fill at the start, diff at the end and again when the tree regrows).
 *
 * Each break attempt is derived into one `BREAK` record (start → first server stage → client removal → server
 * update → ack, sweep, revert). Output goes to `[TRTEL t=<client tick>]` lines in `latest.log` and one JSON file per
 * session under `config/Xclipsen/recordings/trees/`, written on a single bounded writer thread.
 *
 * Nothing here changes, cancels or delays packets or inputs. The Netty hook returns at once unless a session is
 * capturing and then only copies immutable values into a bounded queue that [onTick] drains on the client thread.
 * Per-tick work runs only during a session or while a regrow watch is pending; nothing runs per frame.
 */
internal object TreeRecorder {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/tree_rec")

	private const val CHAT_PREFIX = "§b[Tree Recorder] §f"
	private const val SCHEMA = "xclipsen-tree-recording/2"

	private const val IDLE_END_TICKS = 200L
	private const val REGION_RADIUS = 24.0
	private const val REGION_MARGIN = 6
	private const val NEW_TREE_MARGIN = 2
	private const val DISPLAY_START_RADIUS = 2.0
	private const val MAX_EVENTS = 20_000
	private const val MAX_QUEUED = 8192
	private const val ATTEMPT_SETTLE_TICKS = 40L
	private const val SWEEP_WINDOW = 2L
	private const val MAX_OPEN_ATTEMPTS = 8
	private const val MAX_ATTEMPTS = 2000
	private const val MAX_STAGES_PER_ATTEMPT = 16
	private const val MAX_SECTION_BLOCKS = 256
	private const val MAX_SWEEP_LIST = 128
	private const val ENTITY_POLL_INTERVAL = 2
	private const val MAX_TRACKED_ENTITIES = 256
	private const val MAX_POLLED_ENTITIES = 512
	private const val MAX_SOUND_EVENTS_PER_TICK = 32
	private const val MAX_LOG_ITEMS = 24
	private const val MAX_TEXT = 300
	private const val MAX_TEXT_LINES = 64
	private const val REGROW_SETTLE_TICKS = 20L * 30
	private const val REGROW_MAX_TICKS = 20L * 60 * 15
	private const val MAX_WATCHES = 4
	private const val MAX_REGROW_SAMPLES = 128
	private const val MAX_BREAK_STATS = 2000
	private const val MAX_SESSION_STATS = 200
	private const val LEVEL_EVENT_BLOCK_BREAK = 2001
	private const val MAX_SESSION_TICKS = 20L * 60 * 30
	private const val MAX_REMOVALS = 20_000
	private const val MAX_PROGRESS_POINTS = 2000
	private const val REGROW_RECHECK_TICKS = 20L
	private const val MAX_GUARD_LOGS = 20

	private val TREE_PROGRESS = Regex("""(\w+) TREE (\d+)%""")
	private val SWEEP_LINE = Regex("""Sweep Details:|Tree Toughness:|Axe throw:|Wrong Style:""")
	private val CONTROL = Regex("""\p{Cntrl}""")
	private val FILE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault())
	private val GSON = GsonBuilder().disableHtmlEscaping().serializeNulls().serializeSpecialFloatingPointValues().create()
	private val outputDir: Path = FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve("recordings").resolve("trees")

	private val writer = ThreadPoolExecutor(
		1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(8),
		{ runnable -> Thread(runnable, "xclipsen-tree-recorder-writer").apply { isDaemon = true } },
		RejectedExecutionHandler { _, _ -> LOGGER.warn("Tree recording writer is busy or stopped; a recording write was dropped") },
	)

	private val tick: Long
		get() = HotbarSwapGuard.currentTick()

	private fun log(message: String) {
		LOGGER.info("[TRTEL t={}] {}", tick, message)
	}

	/** Runtime toggle (not persisted); on by default. */
	@Volatile
	var enabled = true
		private set

	@Volatile
	private var lastSavedPath: Path? = null

	private val guardFailures = AtomicInteger()

	/** Hooks run inside vanilla code (input, packet handling, Netty): a recorder bug must never escape into it. */
	private inline fun guard(where: String, block: () -> Unit) {
		try {
			block()
		} catch (exception: RuntimeException) {
			if (guardFailures.incrementAndGet() <= MAX_GUARD_LOGS) LOGGER.warn("Tree recorder failed in {}", where, exception)
		}
	}

	private fun devMode(): Boolean = XclipsenIrcBridgeClient.instance?.config()?.devModeEnabled == true

	private fun isTreeArea(): Boolean =
		LocationTracker.currentIsland == IslandType.GALATEA || LocationTracker.currentIslandSource == "dev-override"

	// ── Netty capture ──────────────────────────────────────────────────

	private sealed class Raw(val nanos: Long)
	private class RawBlock(nanos: Long, val pos: Long, val state: BlockState) : Raw(nanos)
	private class RawSection(nanos: Long, val positions: LongArray, val states: List<BlockState>) : Raw(nanos)
	private class RawStage(nanos: Long, val breaker: Int, val pos: Long, val stage: Int) : Raw(nanos)
	private class RawAck(nanos: Long, val sequence: Int) : Raw(nanos)
	private class RawLevelEvent(nanos: Long, val type: Int, val pos: Long, val data: Int, val global: Boolean) : Raw(nanos)
	private class RawSound(
		nanos: Long, val sound: Holder<SoundEvent>, val source: SoundSource,
		val x: Double, val y: Double, val z: Double, val volume: Float, val pitch: Float, val entityId: Int,
	) : Raw(nanos)
	private class RawParticles(nanos: Long, val type: ParticleType<*>, val x: Double, val y: Double, val z: Double, val count: Int) : Raw(nanos)
	private class RawEffect(nanos: Long, val entityId: Int, val effect: Holder<MobEffect>, val amplifier: Int, val duration: Int, val removed: Boolean) : Raw(nanos)
	private class RawAttributes(nanos: Long, val entityId: Int, val values: List<ClientboundUpdateAttributesPacket.AttributeSnapshot>) : Raw(nanos)
	private class RawTitle(nanos: Long, val kind: String, val text: Component) : Raw(nanos)
	private class RawPosition(nanos: Long, val x: Double, val y: Double, val z: Double, val relatives: String) : Raw(nanos)
	private class RawAddEntity(nanos: Long, val id: Int, val type: EntityType<*>, val x: Double, val y: Double, val z: Double) : Raw(nanos)
	private class RawRemoveEntities(nanos: Long, val ids: IntArray) : Raw(nanos)
	private class RawOutgoing(nanos: Long, val packet: Packet<*>) : Raw(nanos)
	private class RawTakeItem(nanos: Long, val itemId: Int, val collector: Int, val amount: Int) : Raw(nanos)

	/** True only while a session runs; the Netty hook returns at once otherwise. */
	@Volatile
	private var capturing = false
	private val queue = ConcurrentLinkedQueue<Raw>()
	private val queued = AtomicInteger()
	private val queueDropped = AtomicInteger()

	private fun enqueue(raw: Raw) {
		if (queued.incrementAndGet() > MAX_QUEUED) {
			queued.decrementAndGet()
			queueDropped.incrementAndGet()
			return
		}
		queue.add(raw)
	}

	private fun clearQueue() {
		queue.clear()
		queued.set(0)
	}

	/** Netty thread, read-only: copies the raw values of interesting packets while a session is capturing. */
	fun onServerPacket(packet: Packet<*>) {
		if (!capturing) return
		guard("packet") { capturePacket(packet, System.nanoTime()) }
	}

	private fun capturePacket(packet: Packet<*>, now: Long) {
		when (packet) {
			is ClientboundBundlePacket -> for (sub in packet.subPackets()) capturePacket(sub, now)
			is ClientboundTakeItemEntityPacket -> enqueue(RawTakeItem(now, packet.itemId, packet.playerId, packet.amount))
			is ClientboundBlockUpdatePacket -> enqueue(RawBlock(now, packet.pos.asLong(), packet.blockState))
			is ClientboundSectionBlocksUpdatePacket -> {
				val positions = LongArrayList()
				val states = ArrayList<BlockState>()
				packet.runUpdates { pos, state ->
					positions.add(pos.asLong())
					states.add(state)
				}
				enqueue(RawSection(now, positions.toLongArray(), states))
			}
			is ClientboundBlockDestructionPacket -> enqueue(RawStage(now, packet.id, packet.pos.asLong(), packet.progress))
			is ClientboundBlockChangedAckPacket -> enqueue(RawAck(now, packet.sequence()))
			is ClientboundLevelEventPacket -> enqueue(RawLevelEvent(now, packet.type, packet.pos.asLong(), packet.data, packet.isGlobalEvent))
			is ClientboundSoundPacket -> enqueue(RawSound(now, packet.sound, packet.source, packet.x, packet.y, packet.z, packet.volume, packet.pitch, -1))
			is ClientboundSoundEntityPacket -> enqueue(RawSound(now, packet.sound, packet.source, 0.0, 0.0, 0.0, packet.volume, packet.pitch, packet.id))
			is ClientboundLevelParticlesPacket -> enqueue(RawParticles(now, packet.particle().type, packet.x(), packet.y(), packet.z(), packet.count()))
			is ClientboundUpdateMobEffectPacket ->
				enqueue(RawEffect(now, packet.entityId, packet.effect, packet.effectAmplifier, packet.effectDurationTicks, false))
			is ClientboundRemoveMobEffectPacket -> enqueue(RawEffect(now, packet.entityId(), packet.effect(), -1, 0, true))
			is ClientboundUpdateAttributesPacket -> enqueue(RawAttributes(now, packet.entityId, packet.values))
			is ClientboundSetTitleTextPacket -> enqueue(RawTitle(now, "TITLE", packet.text()))
			is ClientboundSetSubtitleTextPacket -> enqueue(RawTitle(now, "SUBTITLE", packet.text()))
			is ClientboundPlayerPositionPacket -> {
				val position = packet.change().position()
				val relatives = packet.relatives()
				enqueue(RawPosition(now, position.x, position.y, position.z, if (relatives.isEmpty()) "-" else relatives.joinToString("|") { it.name }))
			}
			is ClientboundAddEntityPacket -> enqueue(RawAddEntity(now, packet.id, packet.type, packet.x, packet.y, packet.z))
			is ClientboundRemoveEntitiesPacket -> enqueue(RawRemoveEntities(now, packet.entityIds().toIntArray()))
		}
	}

	// ── Session model ──────────────────────────────────────────────────

	private class Attempt(
		val n: Int,
		val pos: Long,
		val face: String,
		val block: String,
		val inTree: Boolean,
		val startTick: Long,
		val startNanos: Long,
		val progressPerTick: Float,
		val item: String,
		val delayAtStart: Int,
	) {
		var startSeq = -1
		var removalSeq = -1
		var stopTick = -1L
		var abortTick = -1L
		val stages = ArrayList<List<Long>>(4)
		var lastStage = Int.MIN_VALUE
		var continues = 0
		var swings = 0
		var firstServerStageTick = -1L
		var firstServerStage = -1
		var lastServerStage = -1
		var serverStages = 0
		var predictTick = -1L
		var removedTick = -1L
		var removedNanos = -1L
		var removedTo: String? = null
		var serverUpdateTick = -1L
		var serverUpdateState: String? = null
		var startAckTick = -1L
		var removalAckTick = -1L
		var removalAckSeq = -1
		var serverResends = 0
		var revertTick = -1L
		var lastTouchTick = startTick
	}

	private class Removal(val tick: Long, val pos: Long)

	private class ParticleAggregate(val rel: List<Double>) {
		var packets = 0
		var count = 0
	}

	private class EntityView(val id: Int, val type: String, var name: String?, var state: String?)

	private class Session(
		val seq: Int,
		val startedAt: Instant,
		val startTick: Long,
		val startNanos: Long,
		val server: String,
		val serverName: String,
		val tree: TreeSnapshot,
		val start: Map<String, Any?>,
		val centerX: Double,
		val centerY: Double,
		val centerZ: Double,
	) {
		val events = ArrayList<MutableMap<String, Any?>>(1024)
		var droppedEvents = 0
		var lastActivityTick = startTick
		var attemptSeq = 0
		val open = ArrayList<Attempt>(MAX_OPEN_ATTEMPTS + 1)
		val breaks = ArrayList<Map<String, Any?>>()
		val removals = ArrayList<Removal>()
		var removalsDropped = 0
		var breaksDropped = 0
		val attemptRemoval = Long2LongOpenHashMap().apply { defaultReturnValue(-1L) }
		val firstRemoval = Long2LongOpenHashMap().apply { defaultReturnValue(-1L) }
		val entities = Int2ObjectOpenHashMap<EntityView>()
		var entityCountdown = 0
		var lastActionbar: String? = null
		var swingEvent: MutableMap<String, Any?>? = null
		var swingTick = -1L
		val treeProgress = ArrayList<List<Any>>()
		val sweepLines = ArrayList<String>()
		val tickChanges = ArrayList<String>()
		val tickServerBlocks = ArrayList<String>()
		val tickSounds = LinkedHashMap<String, Int>()
		val tickParticles = LinkedHashMap<String, ParticleAggregate>()
		var tickSoundEvents = 0
		var clientChanges = 0
		var treeRemovals = 0
		var restores = 0
		var reverts = 0
		var serverBlockUpdates = 0
		var serverStages = 0
		var acks = 0
		var sounds = 0
		var particlePackets = 0
		var chatLines = 0
	}

	private var session: Session? = null
	private var sessionSeq = 0

	// ── Regrow watch ───────────────────────────────────────────────────

	/** Shared between the writes of one session; only the single writer thread touches [path]. */
	private class FileRef {
		var path: Path? = null
	}

	private class Watch(
		val seq: Int,
		val tree: TreeSnapshot,
		val report: Map<String, Any?>,
		val file: FileRef,
		val startedAt: Instant,
		val server: String,
		val endTick: Long,
		val endNanos: Long,
		val pending: LongOpenHashSet,
		val total: Int,
		val removalTicks: Long2LongOpenHashMap,
	) {
		var firstTick = -1L
		var firstNanos = -1L
		var lastTick = -1L
		var restored = 0
		var lastRecheckTick = endTick
		var afterRemovalSum = 0L
		var afterRemovalCount = 0
		var afterRemovalMin = Long.MAX_VALUE
		val samples = ArrayList<List<Any>>()
	}

	private val watches = ArrayList<Watch>(MAX_WATCHES)

	// ── Aggregates ─────────────────────────────────────────────────────

	private class BreakStat(
		val block: String,
		val predictedTicks: Int,
		val toRemoval: Int,
		val removedBy: String,
		val serverStageDt: Int,
		val sweep: Int,
		val later: Int,
		val reverted: Boolean,
		val ackAfterRemoval: Int,
	)

	private class SessionStat(val breaks: Int, val durationTicks: Long, val removals: Int, val events: Int)

	private class RegrowStat(val status: String, val firstAfterEndTicks: Long, val lastAfterEndTicks: Long, val meanAfterRemoval: Double, val restored: Int, val total: Int)

	private val breakStats = ArrayDeque<BreakStat>()
	private val sessionStats = ArrayDeque<SessionStat>()
	private val regrowStats = ArrayDeque<RegrowStat>()

	// ── Client input hooks ─────────────────────────────────────────────

	/** MultiPlayerGameMode.startDestroyBlock HEAD (before the START packet is sent). */
	fun onStartDestroy(gameMode: MultiPlayerGameMode, pos: BlockPos, face: Direction) {
		if (!enabled || !devMode()) return
		guard("start") { startDestroy(gameMode, pos, face) }
	}

	private fun startDestroy(gameMode: MultiPlayerGameMode, pos: BlockPos, face: Direction) {
		val client = Minecraft.getInstance()
		if (!client.isSameThread) return
		// Vanilla returns early without a START packet while it already breaks this block.
		if (gameMode.isDestroying && ((gameMode as Any) as MultiPlayerGameModeAccessor).xclipsenGetDestroyBlockPos() == pos) return
		val level = client.level ?: return
		val player = client.player ?: return
		val state = level.getBlockState(pos)
		val packed = pos.asLong()
		var current = session
		if (current != null && !current.tree.contains(packed) && !current.tree.inBounds(pos.x, pos.y, pos.z, NEW_TREE_MARGIN) &&
			startConnectable(level, pos, state) != null
		) {
			endSession("new tree", level)
			current = null
		}
		if (current == null) {
			if (!isTreeArea()) return
			val connectable = startConnectable(level, pos, state) ?: return
			current = startSession(client, level, player, gameMode, pos, face, state, connectable.extra) ?: return
		}
		startAttempt(current, level, player, gameMode, pos, face, state)
	}

	/** MultiPlayerGameMode.continueDestroyBlock RETURN: logs only client destroy stage changes. */
	fun onContinueDestroy(gameMode: MultiPlayerGameMode, pos: BlockPos, face: Direction) {
		if (session == null) return
		guard("continue") { continueDestroy(gameMode, pos, face) }
	}

	private fun continueDestroy(gameMode: MultiPlayerGameMode, pos: BlockPos, face: Direction) {
		val s = session ?: return
		val attempt = openAttempt(s, pos.asLong()) ?: return
		val now = tick
		attempt.continues++
		attempt.lastTouchTick = now
		s.lastActivityTick = now
		val stage = gameMode.destroyStage
		if (stage == attempt.lastStage) return
		attempt.lastStage = stage
		if (attempt.stages.size < MAX_STAGES_PER_ATTEMPT) attempt.stages += listOf(now - attempt.startTick, stage.toLong())
		val accessor = (gameMode as Any) as MultiPlayerGameModeAccessor
		val progress = accessor.xclipsenGetDestroyProgress()
		val delay = accessor.xclipsenGetDestroyDelay()
		event(s, "CLIENT_STAGE", System.nanoTime(), "rel" to rel(s, attempt.pos), "stage" to stage, "progress" to r3(progress.toDouble()), "delay" to delay, "face" to face.serializedName)
		log("STAGE#${attempt.n} client stage=$stage progress=${r3(progress.toDouble())} delay=$delay +${now - attempt.startTick}t")
	}

	/** MultiPlayerGameMode.stopDestroyBlock HEAD (vanilla abort path when the attack key is released or the target changes). */
	fun onStopDestroy(gameMode: MultiPlayerGameMode) {
		// Vanilla calls this every tick while the attack key is up; only a real abort is interesting.
		if (session == null || !gameMode.isDestroying) return
		guard("stop") { stopDestroy() }
	}

	private fun stopDestroy() {
		val s = session ?: return
		val now = tick
		val attempt = s.open.lastOrNull()
		event(s, "CLIENT_STOP", System.nanoTime(), "attempt" to attempt?.n)
		if (attempt != null) attempt.lastTouchTick = now
	}

	/** MultiPlayerGameMode.destroyBlock HEAD: the client predicts the break locally. */
	fun onClientDestroyBlock(pos: BlockPos) {
		if (session == null) return
		guard("destroy") { clientDestroy(pos) }
	}

	private fun clientDestroy(pos: BlockPos) {
		val s = session ?: return
		val level = Minecraft.getInstance().level ?: return
		val packed = pos.asLong()
		val attempt = openAttempt(s, packed)
		val now = tick
		if (attempt != null && attempt.predictTick < 0) attempt.predictTick = now
		s.lastActivityTick = now
		event(s, "CLIENT_BREAK", System.nanoTime(), "rel" to rel(s, packed), "block" to TreeBlocks.stateKey(level.getBlockState(pos)), "attempt" to attempt?.n)
		log("CLIENT_BREAK#${attempt?.n ?: "-"} ${relText(s, packed)} ${TreeBlocks.stateKey(level.getBlockState(pos))}" +
			(attempt?.let { " +${now - it.startTick}t" } ?: ""))
	}

	/** Every packet the client really sends (after cancel decisions); observe only. */
	fun onOutgoingPacket(packet: Packet<*>) {
		if (session == null) return
		if (packet !is ServerboundPlayerActionPacket && packet !is ServerboundPunchPacket && packet !is ServerboundSetCarriedItemPacket) return
		guard("outgoing") {
			if (!Minecraft.getInstance().isSameThread) {
				enqueue(RawOutgoing(System.nanoTime(), packet))
			} else {
				handleOutgoing(packet, System.nanoTime())
			}
		}
	}

	private fun handleOutgoing(packet: Packet<*>, nanos: Long) {
		val s = session ?: return
		val now = tick
		if (packet is ServerboundPunchPacket) {
			s.open.lastOrNull()?.let { it.swings++ }
			val previous = s.swingEvent
			if (previous != null && s.swingTick >= now - 1) {
				previous["n"] = (previous["n"] as Int) + 1
				previous["lastT"] = now - s.startTick
			} else {
				s.swingEvent = event(s, "SWING", nanos, "n" to 1, "lastT" to now - s.startTick)
			}
			s.swingTick = now
			return
		}
		if (packet is ServerboundSetCarriedItemPacket) {
			val player = Minecraft.getInstance().player ?: return
			val stack = player.inventory.getItem(packet.slot)
			val item = skyblockId(stack).ifEmpty { if (stack.isEmpty) "empty" else BuiltInRegistries.ITEM.getKey(stack.item).toString() }
			event(s, "HELD_ITEM", nanos, "slot" to packet.slot, "item" to item, "name" to if (stack.isEmpty) "" else clean(stack.hoverName.string))
			log("HELD_ITEM slot=${packet.slot} $item")
			return
		}
		if (packet !is ServerboundPlayerActionPacket) return
		val action = packet.action
		if (action != ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK && action != ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK &&
			action != ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK && action != ServerboundPlayerActionPacket.Action.CHANGE_DESTROY_DIRECTION
		) return
		val packed = packet.pos.asLong()
		val attempt = openAttempt(s, packed)
		when (action) {
			ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK -> attempt?.let {
				if (it.startSeq < 0) it.startSeq = packet.sequence
				it.removalSeq = packet.sequence
			}
			ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK -> attempt?.let {
				it.stopTick = now
				it.removalSeq = packet.sequence
			}
			ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK -> attempt?.let { it.abortTick = now }
			else -> Unit
		}
		attempt?.lastTouchTick = now
		s.lastActivityTick = now
		event(s, "OUT_ACTION", nanos, "action" to action.name, "rel" to rel(s, packed), "face" to packet.direction.serializedName, "seq" to packet.sequence, "attempt" to attempt?.n)
		log("OUT ${action.name}#${attempt?.n ?: "-"} ${relText(s, packed)} face=${packet.direction.serializedName} seq=${packet.sequence}" +
			(attempt?.let { " +${now - it.startTick}t" } ?: ""))
	}

	/** LevelChunk.setBlockState RETURN in the client world (server updates, predictions, reverts and regrowth). */
	fun onBlockChanged(pos: BlockPos, oldState: BlockState, newState: BlockState) {
		if (oldState === newState || (session == null && watches.isEmpty())) return
		guard("block") { blockChanged(pos, oldState, newState) }
	}

	private fun blockChanged(pos: BlockPos, oldState: BlockState, newState: BlockState) {
		if (watches.isNotEmpty() && !newState.isAir) onWatchedBlock(pos.asLong(), newState)
		val s = session ?: return
		if (!inRegion(s, pos.x, pos.y, pos.z)) return
		val packed = pos.asLong()
		val now = tick
		val nanos = System.nanoTime()
		val wasTree = TreeBlocks.isTreeish(oldState, s.tree.extra)
		val nowTree = TreeBlocks.isTreeish(newState, s.tree.extra)
		val from = TreeBlocks.stateKey(oldState)
		val to = TreeBlocks.stateKey(newState)
		val inTree = s.tree.contains(packed)
		s.clientChanges++
		event(s, "BLOCK_CHANGE", nanos, "rel" to rel(s, packed), "from" to from, "to" to to, "inTree" to inTree)
		if (s.tickChanges.size < MAX_LOG_ITEMS) s.tickChanges += "${relText(s, packed)}:${shortKey(from)}>${shortKey(to)}"
		if (wasTree && !nowTree) {
			s.treeRemovals++
			if (s.removals.size < MAX_REMOVALS) s.removals += Removal(now, packed) else s.removalsDropped++
			if (s.firstRemoval.get(packed) < 0 && s.firstRemoval.size < MAX_REMOVALS) s.firstRemoval.put(packed, now)
			if (inTree) s.lastActivityTick = now
			val attempt = s.open.lastOrNull { it.pos == packed && it.removedTick < 0 }
			if (attempt != null) {
				s.lastActivityTick = now
				s.attemptRemoval.put(packed, now)
				attempt.removedTick = now
				attempt.removedNanos = nanos
				attempt.removedTo = to
			}
		} else if (!wasTree && nowTree) {
			s.restores++
			if (inTree) s.lastActivityTick = now
			val attempt = s.open.lastOrNull { it.pos == packed && it.removedTick >= 0 && it.revertTick < 0 }
			if (attempt != null) {
				attempt.revertTick = now
				s.reverts++
				log("REVERT#${attempt.n} ${relText(s, packed)} -> $to +${now - attempt.removedTick}t after removal")
			} else {
				val removedAt = s.firstRemoval.get(packed)
				log("RESTORE ${relText(s, packed)} -> $to" + if (removedAt >= 0) " +${now - removedAt}t after removal" else " (never removed)")
			}
		}
	}

	fun onGameMessage(message: Component, overlay: Boolean) {
		if (session == null) return
		guard("message") { gameMessage(message, overlay) }
	}

	private fun gameMessage(message: Component, overlay: Boolean) {
		val s = session ?: return
		val text = clean(message.string)
		if (text.isEmpty()) return
		val nanos = System.nanoTime()
		if (overlay) {
			if (text == s.lastActionbar) return
			s.lastActionbar = text
			event(s, "ACTIONBAR", nanos, "text" to text)
			log("ACTIONBAR \"$text\"")
			return
		}
		s.chatLines++
		event(s, "CHAT", nanos, "text" to text)
		log("CHAT \"$text\"")
		if (SWEEP_LINE.containsMatchIn(text) && s.sweepLines.size < MAX_TEXT_LINES) s.sweepLines += text
	}

	// ── Session start ──────────────────────────────────────────────────

	private class Connectable(val extra: Block?)

	/** Tree-like block, or another block (e.g. a barrier hitbox) next to a tree-like block display. */
	private fun startConnectable(level: ClientLevel, pos: BlockPos, state: BlockState): Connectable? {
		if (TreeBlocks.isTreeLike(state)) return Connectable(null)
		if (state.isAir) return null
		val box = AABB(pos).inflate(DISPLAY_START_RADIUS)
		val displays = TreeScanner.displaysIn(level, box, 32)
		return if (displays.any { isTreeKey(it.state) }) Connectable(state.block) else null
	}

	private fun isTreeKey(key: String): Boolean {
		val id = key.substringBefore('[')
		return id.endsWith("_log") || id.endsWith("_wood") || id.endsWith("_stem") || id.endsWith("_hyphae") ||
			id.endsWith("_leaves") || id.endsWith("mangrove_roots")
	}

	private fun startSession(
		client: Minecraft,
		level: ClientLevel,
		player: LocalPlayer,
		gameMode: MultiPlayerGameMode,
		pos: BlockPos,
		face: Direction,
		state: BlockState,
		extra: Block?,
	): Session? {
		val tree = try {
			TreeScanner.scan(level, pos, extra)
		} catch (exception: RuntimeException) {
			LOGGER.warn("Tree scan failed at {}", pos, exception)
			null
		} ?: return null
		val server = client.currentServer?.ip?.lowercase(Locale.ROOT)?.replace(Regex("[^a-z0-9.-]"), "_")?.take(48)?.ifEmpty { null }
			?: if (client.isLocalServer) "singleplayer" else "unknown"
		val start = startInfo(level, player, gameMode, pos, face, state, extra)
		val s = Session(
			++sessionSeq, Instant.now(), tick, System.nanoTime(), server, clean(LocationTracker.currentServerName),
			tree, start, pos.x + 0.5, pos.y + 0.5, pos.z + 0.5,
		)
		clearQueue()
		session = s
		capturing = true
		pollEntities(s, level, player, initial = true)
		val item = start["item"] as Map<*, *>
		val look = start["look"] as Map<*, *>
		log(
			"SESSION#${s.seq} START server=$server/${s.serverName} island=${LocationTracker.currentIsland.name}(${LocationTracker.currentIslandSource}) " +
				"pos=${pos.x},${pos.y},${pos.z} block=${TreeBlocks.stateKey(state)} face=${face.serializedName} " +
				"item=${item["skyblockId"]}(\"${item["name"]}\") slot=${item["slot"]} look=${look["yaw"]}/${look["pitch"]} " +
				"tree=${tree.positions.size}${if (tree.capped) "(capped)" else ""} foot=${posText(tree.foot)} " +
				"bounds=${tree.minX},${tree.minY},${tree.minZ}..${tree.maxX},${tree.maxY},${tree.maxZ} displays=${tree.displays.size} " +
				"scan=${r2(tree.scanNanos / 1.0E6)}ms progress/t=${start["progressPerTick"]} predicted=${start["predictedTicks"]}t " +
				"effects=${start["effects"]} attrs=${start["attributes"]} entities=${s.entities.size}",
		)
		return s
	}

	private fun startInfo(
		level: ClientLevel,
		player: LocalPlayer,
		gameMode: MultiPlayerGameMode,
		pos: BlockPos,
		face: Direction,
		state: BlockState,
		extra: Block?,
	): Map<String, Any?> {
		val progress = state.getDestroyProgress(player, level, pos)
		val eyeX = player.x
		val eyeY = player.eyeY
		val eyeZ = player.z
		val dx = pos.x + 0.5 - eyeX
		val dy = pos.y + 0.5 - eyeY
		val dz = pos.z + 0.5 - eyeZ
		val hit = (Minecraft.getInstance().hitResult as? BlockHitResult)?.takeIf { it.blockPos == pos }?.location
		val effects = player.activeEffects.map { linkedMapOf("id" to it.effect.registeredName, "amplifier" to it.amplifier, "duration" to it.duration) }
		val attributes = linkedMapOf<String, Any?>()
		for (attribute in listOf(
			Attributes.BLOCK_BREAK_SPEED, Attributes.MINING_EFFICIENCY, Attributes.SUBMERGED_MINING_SPEED,
			Attributes.BLOCK_INTERACTION_RANGE, Attributes.ENTITY_INTERACTION_RANGE, Attributes.ATTACK_SPEED, Attributes.MOVEMENT_SPEED,
		)) {
			if (player.getAttribute(attribute) != null) attributes[attribute.registeredName] = r3(player.getAttributeValue(attribute))
		}
		val accessor = (gameMode as Any) as MultiPlayerGameModeAccessor
		return linkedMapOf(
			"pos" to listOf(pos.x, pos.y, pos.z),
			"face" to face.serializedName,
			"block" to TreeBlocks.stateKey(state),
			"hitboxBlock" to extra?.let { BuiltInRegistries.BLOCK.getKey(it).toString() },
			"item" to itemInfo(player),
			"look" to linkedMapOf("yaw" to r2(player.yRot.toDouble()), "pitch" to r2(player.xRot.toDouble())),
			"eye" to listOf(r2(eyeX), r2(eyeY), r2(eyeZ)),
			"hit" to hit?.let { listOf(r3(it.x), r3(it.y), r3(it.z)) },
			"distance" to r2(sqrt(dx * dx + dy * dy + dz * dz)),
			"feet" to listOf(r2(player.x), r2(player.y), r2(player.z)),
			"onGround" to player.onGround(),
			"inWater" to player.isInWater,
			"sneaking" to player.isShiftKeyDown,
			"sprinting" to player.isSprinting,
			"gameMode" to gameMode.playerMode.name,
			"destroySpeed" to r3(state.getDestroySpeed(level, pos).toDouble()),
			"progressPerTick" to r4(progress.toDouble()),
			"predictedTicks" to predictedTicks(progress),
			"destroyDelay" to accessor.xclipsenGetDestroyDelay(),
			"effects" to effects,
			"attributes" to attributes,
		)
	}

	private fun itemInfo(player: LocalPlayer): Map<String, Any?> {
		val stack = player.mainHandItem
		return linkedMapOf(
			"slot" to player.inventory.selectedSlot,
			"skyblockId" to skyblockId(stack),
			"itemId" to if (stack.isEmpty) "empty" else BuiltInRegistries.ITEM.getKey(stack.item).toString(),
			"name" to if (stack.isEmpty) "" else clean(stack.hoverName.string),
		)
	}

	private fun skyblockId(stack: ItemStack): String {
		if (stack.isEmpty) return ""
		return stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getString("id")?.orElse("")?.trim().orEmpty()
	}

	private fun predictedTicks(progress: Float): Int = when {
		progress >= 1.0f -> 0
		progress <= 0.0f -> -1
		else -> ceil(1.0 / progress).toInt()
	}

	private fun startAttempt(
		s: Session,
		level: ClientLevel,
		player: LocalPlayer,
		gameMode: MultiPlayerGameMode,
		pos: BlockPos,
		face: Direction,
		state: BlockState,
	) {
		val now = tick
		val packed = pos.asLong()
		val stack = player.mainHandItem
		val item = skyblockId(stack).ifEmpty { if (stack.isEmpty) "empty" else BuiltInRegistries.ITEM.getKey(stack.item).toString() }
		val progress = state.getDestroyProgress(player, level, pos)
		val delay = ((gameMode as Any) as MultiPlayerGameModeAccessor).xclipsenGetDestroyDelay()
		val attempt = Attempt(
			++s.attemptSeq, packed, face.serializedName, TreeBlocks.stateKey(state), s.tree.contains(packed),
			now, System.nanoTime(), progress, item, delay,
		)
		s.open += attempt
		while (s.open.size > MAX_OPEN_ATTEMPTS) finishAttempt(s, s.open.first())
		s.lastActivityTick = now
		event(
			s, "CLIENT_START", attempt.startNanos, "attempt" to attempt.n, "rel" to rel(s, packed), "face" to attempt.face, "block" to attempt.block,
			"inTree" to attempt.inTree, "item" to item, "slot" to player.inventory.selectedSlot, "progressPerTick" to r4(progress.toDouble()),
			"delay" to delay, "look" to listOf(r2(player.yRot.toDouble()), r2(player.xRot.toDouble())),
		)
		log(
			"START#${attempt.n} ${relText(s, packed)} ${attempt.block} face=${attempt.face} inTree=${if (attempt.inTree) 1 else 0} item=$item " +
				"progress/t=${r4(progress.toDouble())} predicted=${predictedTicks(progress)}t delay=$delay look=${r2(player.yRot.toDouble())}/${r2(player.xRot.toDouble())}",
		)
	}

	/** Latest open attempt at [pos]; one whose START packet really went out wins over one without. */
	private fun openAttempt(s: Session, pos: Long): Attempt? =
		s.open.lastOrNull { it.pos == pos && it.startSeq >= 0 } ?: s.open.lastOrNull { it.pos == pos }

	// ── Tick ───────────────────────────────────────────────────────────

	/** End of every client tick. */
	fun onTick(client: Minecraft) {
		if (session == null && watches.isEmpty()) return
		guard("tick") { tickRecorder(client) }
	}

	private fun tickRecorder(client: Minecraft) {
		val s = session
		val player = client.player
		val level = client.level
		if (player == null || level == null) {
			if (s != null) endSession("no world", null)
			finishAllWatches("no world", null)
			return
		}
		if (s != null) {
			drain(s, level, player)
			if (--s.entityCountdown <= 0) {
				s.entityCountdown = ENTITY_POLL_INTERVAL
				pollEntities(s, level, player, initial = false)
			}
			flushTick(s)
			settleAttempts(s)
			val now = tick
			when {
				!isTreeArea() -> endSession("left Galatea", level)
				!devMode() -> endSession("dev mode off", level)
				now - s.lastActivityTick > IDLE_END_TICKS -> endSession("idle", level)
				now - s.startTick > MAX_SESSION_TICKS -> endSession("max duration", level)
			}
		}
		if (watches.isNotEmpty()) tickWatches(level)
	}

	private fun drain(s: Session, level: ClientLevel, player: LocalPlayer) {
		while (true) {
			val raw = queue.poll() ?: break
			queued.decrementAndGet()
			when (raw) {
				is RawBlock -> serverBlock(s, raw.pos, raw.state, raw.nanos, null)
				is RawSection -> serverSection(s, raw)
				is RawStage -> serverStage(s, player, raw)
				is RawAck -> serverAck(s, raw)
				is RawLevelEvent -> levelEvent(s, raw)
				is RawSound -> sound(s, level, raw)
				is RawParticles -> particles(s, raw)
				is RawEffect -> if (raw.entityId == player.id) effect(s, raw)
				is RawAttributes -> if (raw.entityId == player.id) attributes(s, raw)
				is RawTitle -> {
					val text = clean(raw.text.string)
					event(s, raw.kind, raw.nanos, "text" to text)
					log("${raw.kind} \"$text\"")
				}
				is RawPosition -> {
					event(s, "POSITION", raw.nanos, "pos" to listOf(r3(raw.x), r3(raw.y), r3(raw.z)), "relatives" to raw.relatives)
					log("POSITION ${r3(raw.x)},${r3(raw.y)},${r3(raw.z)} rel=${raw.relatives} player=${r3(player.x)},${r3(player.y)},${r3(player.z)}")
				}
				is RawAddEntity -> addEntity(s, raw)
				is RawRemoveEntities -> removeEntities(s, raw)
				is RawOutgoing -> handleOutgoing(raw.packet, raw.nanos)
				is RawTakeItem -> takeItem(s, player, raw)
			}
		}
	}

	private fun serverBlock(s: Session, pos: Long, state: BlockState, nanos: Long, section: MutableList<List<Any>>?): Boolean {
		val x = BlockPos.getX(pos)
		val y = BlockPos.getY(pos)
		val z = BlockPos.getZ(pos)
		if (!inRegion(s, x, y, z)) return false
		val now = tick
		val key = TreeBlocks.stateKey(state)
		s.serverBlockUpdates++
		val inTree = s.tree.contains(pos)
		if (inTree) s.lastActivityTick = now
		val gone = !TreeBlocks.isTreeish(state, s.tree.extra)
		val attempt = s.open.lastOrNull { it.pos == pos && it.serverUpdateTick < 0 }
		if (attempt != null) {
			if (gone) {
				attempt.serverUpdateTick = now
				attempt.serverUpdateState = key
			} else {
				attempt.serverResends++
			}
		}
		if (s.tickServerBlocks.size < MAX_LOG_ITEMS) s.tickServerBlocks += "${relText(s, pos)}=${shortKey(key)}"
		if (section != null) {
			if (section.size < MAX_SECTION_BLOCKS) {
				val r = rel(s, pos)
				section += listOf(r[0], r[1], r[2], key)
			}
		} else {
			event(s, "SERVER_BLOCK", nanos, "rel" to rel(s, pos), "state" to key, "inTree" to inTree, "attempt" to attempt?.n)
		}
		return true
	}

	private fun serverSection(s: Session, raw: RawSection) {
		val blocks = ArrayList<List<Any>>()
		var matched = 0
		for (index in raw.positions.indices) {
			if (serverBlock(s, raw.positions[index], raw.states[index], raw.nanos, blocks)) matched++
		}
		if (matched == 0) return
		event(s, "SERVER_SECTION", raw.nanos, "n" to matched, "total" to raw.positions.size, "blocks" to blocks)
	}

	private fun serverStage(s: Session, player: LocalPlayer, raw: RawStage) {
		if (!inRegion(s, BlockPos.getX(raw.pos), BlockPos.getY(raw.pos), BlockPos.getZ(raw.pos))) return
		val now = tick
		s.serverStages++
		val attempt = openAttempt(s, raw.pos)
		if (attempt != null) {
			s.lastActivityTick = now
			attempt.serverStages++
			attempt.lastServerStage = raw.stage
			if (attempt.firstServerStageTick < 0) {
				attempt.firstServerStageTick = now
				attempt.firstServerStage = raw.stage
			}
		}
		val self = raw.breaker == player.id
		event(s, "SERVER_STAGE", raw.nanos, "rel" to rel(s, raw.pos), "stage" to raw.stage, "breaker" to raw.breaker, "self" to self, "attempt" to attempt?.n)
		log("SRV_STAGE#${attempt?.n ?: "-"} ${relText(s, raw.pos)} stage=${raw.stage} breaker=${if (self) "self" else raw.breaker}" +
			(attempt?.let { " +${now - it.startTick}t" } ?: ""))
	}

	private fun serverAck(s: Session, raw: RawAck) {
		val now = tick
		s.acks++
		val matched = ArrayList<Int>(1)
		for (attempt in s.open) {
			var hit = false
			if (attempt.startSeq >= 0 && attempt.startAckTick < 0 && raw.sequence >= attempt.startSeq) {
				attempt.startAckTick = now
				hit = true
			}
			// The ack that confirms the break: STOP's sequence, or START's for an instant (predicted) break.
			val breakSent = attempt.stopTick >= 0 || (attempt.removalSeq == attempt.startSeq && attempt.predictTick >= 0)
			if (breakSent && attempt.removalSeq >= 0 && attempt.removalAckTick < 0 && raw.sequence >= attempt.removalSeq) {
				attempt.removalAckTick = now
				attempt.removalAckSeq = raw.sequence
				hit = true
			}
			if (hit) matched += attempt.n
		}
		event(s, "ACK", raw.nanos, "seq" to raw.sequence, "attempts" to matched)
		log("ACK seq=${raw.sequence}" + if (matched.isEmpty()) "" else " attempts=${matched.joinToString(",")}")
	}

	private fun levelEvent(s: Session, raw: RawLevelEvent) {
		if (!raw.global && !inRegion(s, BlockPos.getX(raw.pos), BlockPos.getY(raw.pos), BlockPos.getZ(raw.pos))) return
		val block = if (raw.type == LEVEL_EVENT_BLOCK_BREAK) TreeBlocks.stateKey(Block.stateById(raw.data)) else null
		event(s, "LEVEL_EVENT", raw.nanos, "eventType" to raw.type, "rel" to rel(s, raw.pos), "data" to raw.data, "global" to raw.global, "block" to block)
		log("LEVEL_EVENT type=${raw.type} ${relText(s, raw.pos)} data=${raw.data}${block?.let { " block=$it" } ?: ""}${if (raw.global) " global" else ""}")
	}

	private fun sound(s: Session, level: ClientLevel, raw: RawSound) {
		var x = raw.x
		var y = raw.y
		var z = raw.z
		var located = true
		if (raw.entityId >= 0) {
			val entity = level.getEntity(raw.entityId)
			if (entity != null) {
				x = entity.x
				y = entity.y
				z = entity.z
			} else {
				// The entity is already gone (e.g. a death sound): keep it without a position.
				located = false
			}
		}
		if (located && !inRegion(s, x, y, z)) return
		val id = soundId(raw.sound)
		s.sounds++
		s.tickSounds.merge(id, 1, Int::plus)
		if (s.tickSoundEvents++ < MAX_SOUND_EVENTS_PER_TICK) {
			event(
				s, "SOUND", raw.nanos, "id" to id, "source" to raw.source.name, "rel" to if (located) relDouble(s, x, y, z) else null,
				"volume" to r2(raw.volume.toDouble()), "pitch" to r3(raw.pitch.toDouble()), "entity" to raw.entityId.takeIf { it >= 0 },
			)
		} else {
			s.droppedEvents++
		}
	}

	private fun soundId(sound: Holder<SoundEvent>): String =
		sound.unwrapKey().map { it.identifier().toString() }.orElseGet { sound.value().location().toString() }

	private fun particles(s: Session, raw: RawParticles) {
		if (!inRegion(s, raw.x, raw.y, raw.z)) return
		val id = BuiltInRegistries.PARTICLE_TYPE.getKey(raw.type)?.toString() ?: "unknown"
		s.particlePackets++
		val entry = s.tickParticles.getOrPut(id) { ParticleAggregate(relDouble(s, raw.x, raw.y, raw.z)) }
		entry.packets++
		entry.count += raw.count
	}

	private fun effect(s: Session, raw: RawEffect) {
		val id = raw.effect.registeredName
		event(s, "EFFECT", raw.nanos, "id" to id, "amplifier" to raw.amplifier, "duration" to raw.duration, "removed" to raw.removed)
		log(if (raw.removed) "EFFECT -$id" else "EFFECT +$id amp=${raw.amplifier} dur=${raw.duration}t")
	}

	private fun attributes(s: Session, raw: RawAttributes) {
		val values = raw.values.map { snapshot ->
			linkedMapOf(
				"id" to snapshot.attribute().registeredName,
				"base" to r4(snapshot.base()),
				"modifiers" to snapshot.modifiers().map { listOf(it.id().toString(), r4(it.amount()), it.operation().name) },
			)
		}
		event(s, "ATTRIBUTES", raw.nanos, "values" to values)
		log("ATTRIBUTES " + values.joinToString(" ") { "${it["id"]}=${it["base"]}${(it["modifiers"] as List<*>).let { mods -> if (mods.isEmpty()) "" else "$mods" }}" })
	}

	private fun addEntity(s: Session, raw: RawAddEntity) {
		if (!inRegion(s, raw.x, raw.y, raw.z)) return
		val type = BuiltInRegistries.ENTITY_TYPE.getKey(raw.type).toString()
		if (!s.entities.containsKey(raw.id) && s.entities.size < MAX_TRACKED_ENTITIES) s.entities.put(raw.id, EntityView(raw.id, type, null, null))
		event(s, "ENTITY_ADD", raw.nanos, "id" to raw.id, "entityType" to type, "rel" to relDouble(s, raw.x, raw.y, raw.z))
		log("ENTITY_ADD #${raw.id} $type at ${relDoubleText(s, raw.x, raw.y, raw.z)}")
	}

	private fun removeEntities(s: Session, raw: RawRemoveEntities) {
		for (id in raw.ids) {
			val view = s.entities.remove(id) ?: continue
			event(s, "ENTITY_REMOVE", raw.nanos, "id" to id, "entityType" to view.type, "name" to view.name, "state" to view.state)
			log("ENTITY_REMOVE #$id ${view.type}${view.name?.let { " \"$it\"" } ?: ""}${view.state?.let { " $it" } ?: ""}")
		}
	}

	private fun takeItem(s: Session, player: LocalPlayer, raw: RawTakeItem) {
		val view = s.entities.get(raw.itemId)
		if (raw.collector != player.id && view == null) return
		event(s, "ITEM_PICKUP", raw.nanos, "item" to raw.itemId, "collector" to raw.collector, "self" to (raw.collector == player.id), "amount" to raw.amount, "name" to view?.name)
		log("ITEM_PICKUP #${raw.itemId}${view?.name?.let { " \"$it\"" } ?: ""} amount=${raw.amount} by=${if (raw.collector == player.id) "self" else raw.collector}")
	}

	/** Small box query around the tree: custom names (tree progress stands), block display states and dropped items. */
	private fun pollEntities(s: Session, level: ClientLevel, player: LocalPlayer, initial: Boolean) {
		val tree = s.tree
		val box = AABB(
			tree.minX - 4.0, tree.minY - 4.0, tree.minZ - 4.0,
			tree.maxX + 5.0, tree.maxY + 7.0, tree.maxZ + 5.0,
		)
		val nanos = System.nanoTime()
		val seen = IntOpenHashSet()
		var count = 0
		var truncated = false
		for (entity in level.getEntities(player, box)) {
			if (count++ >= MAX_POLLED_ENTITIES) {
				truncated = true
				break
			}
			seen.add(entity.id)
			val name = entityName(entity)
			val state = (entity as? Display.BlockDisplay)?.blockRenderState()?.blockState()?.let(TreeBlocks::stateKey)
			val view = s.entities.get(entity.id)
			if (view == null) {
				if (s.entities.size >= MAX_TRACKED_ENTITIES) continue
				val type = BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString()
				s.entities.put(entity.id, EntityView(entity.id, type, name, state))
				event(
					s, if (initial) "ENTITY_INITIAL" else "ENTITY_SEEN", nanos, "id" to entity.id, "entityType" to type,
					"rel" to relDouble(s, entity.x, entity.y, entity.z), "name" to name, "state" to state,
				)
				if (!initial) log("ENTITY_SEEN #${entity.id} $type at ${relDoubleText(s, entity.x, entity.y, entity.z)}${name?.let { " \"$it\"" } ?: ""}${state?.let { " $it" } ?: ""}")
				name?.let { treeProgress(s, it, nanos) }
				continue
			}
			if (name != view.name) {
				event(s, "ENTITY_NAME", nanos, "id" to entity.id, "entityType" to view.type, "from" to view.name, "to" to name, "rel" to relDouble(s, entity.x, entity.y, entity.z))
				log("ENTITY_NAME #${entity.id} ${view.type} \"${view.name ?: ""}\" -> \"${name ?: ""}\"")
				view.name = name
				name?.let { treeProgress(s, it, nanos) }
			}
			if (state != view.state) {
				event(s, "ENTITY_STATE", nanos, "id" to entity.id, "entityType" to view.type, "from" to view.state, "to" to state)
				log("ENTITY_STATE #${entity.id} ${view.type} ${view.state} -> $state")
				view.state = state
			}
		}
		if (initial || truncated) return
		val iterator = s.entities.int2ObjectEntrySet().iterator()
		while (iterator.hasNext()) {
			val entry = iterator.next()
			if (seen.contains(entry.intKey)) continue
			val view = entry.value
			if (level.getEntity(entry.intKey) == null) {
				event(s, "ENTITY_GONE", nanos, "id" to view.id, "entityType" to view.type, "name" to view.name, "state" to view.state)
				log("ENTITY_GONE #${view.id} ${view.type}${view.name?.let { " \"$it\"" } ?: ""}")
			}
			iterator.remove()
		}
	}

	private fun entityName(entity: Entity): String? {
		if (entity is ItemEntity) return "${entity.item.count}x ${clean(entity.item.hoverName.string)}"
		if (entity is Display.TextDisplay) return entity.textRenderState()?.text()?.string?.let(::clean)?.ifEmpty { null }
		return entity.customName?.string?.let(::clean)?.ifEmpty { null }
	}

	private fun treeProgress(s: Session, name: String, nanos: Long) {
		val match = TREE_PROGRESS.find(name) ?: return
		val percent = match.groupValues[2].toIntOrNull() ?: return
		val last = s.treeProgress.lastOrNull()
		if (last != null && last[2] == match.groupValues[1] && last[3] == percent) return
		if (s.treeProgress.size >= MAX_PROGRESS_POINTS) return
		s.treeProgress += listOf(tick - s.startTick, r1((nanos - s.startNanos) / 1.0E6), match.groupValues[1], percent)
	}

	private fun flushTick(s: Session) {
		if (s.tickChanges.isNotEmpty()) {
			log("CHG n=${s.tickChanges.size}${if (s.tickChanges.size >= MAX_LOG_ITEMS) "+" else ""} ${s.tickChanges.joinToString(" ")}")
			s.tickChanges.clear()
		}
		if (s.tickServerBlocks.isNotEmpty()) {
			log("SRV_BLK n=${s.tickServerBlocks.size}${if (s.tickServerBlocks.size >= MAX_LOG_ITEMS) "+" else ""} ${s.tickServerBlocks.joinToString(" ")}")
			s.tickServerBlocks.clear()
		}
		if (s.tickSounds.isNotEmpty()) {
			log("SND " + s.tickSounds.entries.joinToString(" ") { if (it.value > 1) "${it.key}x${it.value}" else it.key })
			s.tickSounds.clear()
		}
		s.tickSoundEvents = 0
		if (s.tickParticles.isNotEmpty()) {
			val types = LinkedHashMap<String, Any?>()
			for ((id, value) in s.tickParticles) types[id] = linkedMapOf("packets" to value.packets, "count" to value.count, "firstRel" to value.rel)
			event(s, "PARTICLES", System.nanoTime(), "types" to types)
			log("PTC " + s.tickParticles.entries.joinToString(" ") { "${it.key}:${it.value.packets}pkt/${it.value.count}" })
			s.tickParticles.clear()
		}
	}

	private fun settleAttempts(s: Session) {
		if (s.open.isEmpty()) return
		val now = tick
		val iterator = s.open.iterator()
		val done = ArrayList<Attempt>(1)
		while (iterator.hasNext()) {
			val attempt = iterator.next()
			val last = maxOf(attempt.lastTouchTick, attempt.removedTick, maxOf(attempt.revertTick, attempt.removalAckTick))
			if (now - last > ATTEMPT_SETTLE_TICKS) done += attempt
		}
		for (attempt in done) finishAttempt(s, attempt)
	}

	// ── Break derivation ───────────────────────────────────────────────

	private fun finishAttempt(s: Session, a: Attempt) {
		s.open.remove(a)
		val sweep = ArrayList<List<Int>>()
		var sweepCount = 0
		var later = 0
		if (a.removedTick >= 0) {
			// Removals are in time order: walk back from the newest until the sweep window is passed.
			for (index in s.removals.indices.reversed()) {
				val removal = s.removals[index]
				if (removal.tick < a.removedTick - SWEEP_WINDOW) break
				// Skip this block and blocks that another attempt broke itself.
				if (removal.pos == a.pos || s.attemptRemoval.get(removal.pos) == removal.tick) continue
				val dt = removal.tick - a.removedTick
				if (dt in -SWEEP_WINDOW..SWEEP_WINDOW) {
					sweepCount++
					if (sweep.size < MAX_SWEEP_LIST) sweep += rel(s, removal.pos)
				} else if (dt in (SWEEP_WINDOW + 1)..ATTEMPT_SETTLE_TICKS) {
					later++
				}
			}
		}
		val removedBy = when {
			a.removedTick < 0 -> "none"
			a.predictTick >= 0 && a.removedTick - a.predictTick <= 1 -> "client-prediction"
			a.serverUpdateTick >= 0 -> "server"
			else -> "other"
		}
		val predicted = predictedTicks(a.progressPerTick)
		fun dt(value: Long): Long? = if (value >= 0) value - a.startTick else null
		val record = linkedMapOf(
			"n" to a.n,
			"rel" to rel(s, a.pos),
			"pos" to listOf(BlockPos.getX(a.pos), BlockPos.getY(a.pos), BlockPos.getZ(a.pos)),
			"block" to a.block,
			"face" to a.face,
			"inTree" to a.inTree,
			"item" to a.item,
			"startT" to a.startTick - s.startTick,
			"startMs" to r1((a.startNanos - s.startNanos) / 1.0E6),
			"progressPerTick" to r4(a.progressPerTick.toDouble()),
			"predictedTicks" to predicted,
			"delayAtStart" to a.delayAtStart,
			"clientStages" to a.stages,
			"continues" to a.continues,
			"swings" to a.swings,
			"startSeq" to a.startSeq.takeIf { it >= 0 },
			"removalSeq" to a.removalSeq.takeIf { it >= 0 },
			"firstServerStage" to if (a.firstServerStageTick >= 0) listOf(a.firstServerStageTick - a.startTick, a.firstServerStage.toLong()) else null,
			"lastServerStage" to a.lastServerStage.takeIf { a.serverStages > 0 },
			"serverStages" to a.serverStages,
			"predictDt" to dt(a.predictTick),
			"removedDt" to dt(a.removedTick),
			"removedMs" to if (a.removedNanos >= 0) r1((a.removedNanos - a.startNanos) / 1.0E6) else null,
			"removedTo" to a.removedTo,
			"removedBy" to removedBy,
			"serverUpdateDt" to dt(a.serverUpdateTick),
			"serverUpdateState" to a.serverUpdateState,
			"serverResends" to a.serverResends,
			"startAckDt" to dt(a.startAckTick),
			"removalAckDt" to dt(a.removalAckTick),
			"removalAckSeq" to a.removalAckSeq.takeIf { it >= 0 },
			"stopDt" to dt(a.stopTick),
			"abortDt" to dt(a.abortTick),
			"revertDt" to dt(a.revertTick),
			"sweep" to linkedMapOf("count" to sweepCount, "rel" to sweep),
			"laterRemovals" to later,
		)
		if (s.breaks.size < MAX_ATTEMPTS) s.breaks += record else s.breaksDropped++
		log(
			"BREAK#${a.n} ${relText(s, a.pos)} ${a.block} item=${a.item} predicted=${predicted}t stages=${a.stages.joinToString(",") { "${it[1]}@${it[0]}" }} " +
				"srvStage=${record["firstServerStage"]?.let { val v = it as List<*>; "${v[1]}@+${v[0]}t" } ?: "none"}(n=${a.serverStages}) " +
				"predict=${tText(dt(a.predictTick))} removed=${tText(dt(a.removedTick))}(${removedBy}) srvUpdate=${tText(dt(a.serverUpdateTick))}" +
				"${a.serverUpdateState?.let { "=${shortKey(it)}" } ?: ""} startAck=${tText(dt(a.startAckTick))} breakAck=${tText(dt(a.removalAckTick))} resends=${a.serverResends} stop=${tText(dt(a.stopTick))} " +
				"abort=${tText(dt(a.abortTick))} revert=${tText(dt(a.revertTick))} sweep=$sweepCount later=$later swings=${a.swings} continues=${a.continues}",
		)
		breakStats.addLast(
			BreakStat(
				a.block, predicted, if (a.removedTick >= 0) (a.removedTick - a.startTick).toInt() else -1, removedBy,
				if (a.firstServerStageTick >= 0) (a.firstServerStageTick - a.startTick).toInt() else -1,
				sweepCount, later, a.revertTick >= 0,
				if (a.removalAckTick >= 0 && a.removedTick >= 0) (a.removalAckTick - a.removedTick).toInt() else Int.MIN_VALUE,
			),
		)
		while (breakStats.size > MAX_BREAK_STATS) breakStats.removeFirst()
	}

	// ── Session end and output ─────────────────────────────────────────

	private fun endSession(reason: String, level: ClientLevel?) {
		val s = session ?: return
		capturing = false
		if (level != null) Minecraft.getInstance().player?.let { drain(s, level, it) }
		clearQueue()
		flushTick(s)
		while (s.open.isNotEmpty()) finishAttempt(s, s.open.first())
		session = null
		val now = tick
		val endNanos = System.nanoTime()
		val diffStart = System.nanoTime()
		val diff = if (level != null) runCatching { TreeScanner.diff(level, s.tree) }.onFailure { LOGGER.warn("Tree end scan failed", it) }.getOrNull() else null
		val diffMs = r2((System.nanoTime() - diffStart) / 1.0E6)
		val removedNow = LongOpenHashSet()
		diff?.removed?.forEach { removedNow.add(it) }
		val counts = linkedMapOf(
			"breaks" to s.breaks.size,
			"treeRemovals" to s.treeRemovals,
			"restoresInSession" to s.restores,
			"reverts" to s.reverts,
			"clientChanges" to s.clientChanges,
			"serverBlockUpdates" to s.serverBlockUpdates,
			"serverStages" to s.serverStages,
			"acks" to s.acks,
			"sounds" to s.sounds,
			"particlePackets" to s.particlePackets,
			"chatLines" to s.chatLines,
			"events" to s.events.size,
		)
		val report = linkedMapOf(
			"schema" to SCHEMA,
			"session" to s.seq,
			"generator" to generator(),
			"server" to s.server,
			"serverName" to s.serverName,
			"island" to LocationTracker.currentIsland.name,
			"islandSource" to LocationTracker.currentIslandSource,
			"startedAt" to s.startedAt.toString(),
			"endedAt" to Instant.now().toString(),
			"endReason" to reason,
			"startTick" to s.startTick,
			"endTick" to now,
			"durationTicks" to now - s.startTick,
			"durationMs" to r1((endNanos - s.startNanos) / 1.0E6),
			"start" to s.start,
			"tree" to s.tree.toJson(),
			"endScan" to diff?.toJson(s.tree),
			"breaks" to s.breaks,
			"treeProgress" to s.treeProgress,
			"sweepLines" to s.sweepLines,
			"counts" to counts,
			"eventsDropped" to s.droppedEvents,
			"breaksDropped" to s.breaksDropped,
			"removalsDropped" to s.removalsDropped,
			"endScanMs" to diffMs,
			"queueDropped" to queueDropped.getAndSet(0),
			"regrow" to if (removedNow.isEmpty()) linkedMapOf("status" to "none") else linkedMapOf("status" to "watching", "watchedBlocks" to removedNow.size),
			"events" to s.events,
		)
		log(
			"SESSION#${s.seq} END reason=$reason dur=${now - s.startTick}t breaks=${s.breaks.size} removals=${s.treeRemovals} reverts=${s.reverts} " +
				"restores=${s.restores} srvBlocks=${s.serverBlockUpdates} srvStages=${s.serverStages} acks=${s.acks} sounds=${s.sounds} " +
				"particles=${s.particlePackets} events=${s.events.size} dropped=${s.droppedEvents} " +
				"endScan=${diff?.let { "removed=${it.removed.size} changed=${it.changed.size} added=${it.added.size} same=${it.restored} ${diffMs}ms" } ?: "n/a"} " +
				"progress=${s.treeProgress.lastOrNull()?.let { "${it[2]} ${it[3]}%" } ?: "n/a"}",
		)
		sessionStats.addLast(SessionStat(s.breaks.size, now - s.startTick, s.treeRemovals, s.events.size))
		while (sessionStats.size > MAX_SESSION_STATS) sessionStats.removeFirst()
		val file = FileRef()
		write(report, file, s.startedAt, s.server, "Session #${s.seq} saved (${s.breaks.size} breaks, ${s.events.size} events): ", s.events)
		if (removedNow.isNotEmpty() && level != null) {
			val removalTicks = Long2LongOpenHashMap().apply { defaultReturnValue(-1L) }
			for (pos in removedNow) removalTicks.put(pos, s.firstRemoval.get(pos))
			while (watches.size >= MAX_WATCHES) finishWatch(watches.first(), "replaced by a newer watch", level)
			watches += Watch(s.seq, s.tree, report, file, s.startedAt, s.server, now, endNanos, removedNow, removedNow.size, removalTicks)
			log("REGROW#${s.seq} watching ${removedNow.size} removed blocks")
		}
	}

	private fun generator(): Map<String, Any?> {
		val loader = FabricLoader.getInstance()
		return linkedMapOf(
			"modVersion" to loader.getModContainer("xclipsen_mod").map { it.metadata.version.friendlyString }.orElse("unknown"),
			"minecraftVersion" to loader.getModContainer("minecraft").map { it.metadata.version.friendlyString }.orElse("unknown"),
		)
	}

	/** Serialises on the writer thread; [report] and everything it references is no longer mutated by the caller. */
	private fun write(
		report: Map<String, Any?>,
		file: FileRef,
		startedAt: Instant,
		server: String,
		announce: String?,
		sortEvents: MutableList<MutableMap<String, Any?>>? = null,
	) {
		writer.execute {
			var temporary: Path? = null
			try {
				// Network events are drained at the end of a tick: order everything by arrival time (stable sort).
				sortEvents?.sortWith(compareBy { it["ms"] as Double })
				Files.createDirectories(outputDir)
				val target = file.path ?: uniquePath(startedAt, server).also { file.path = it }
				temporary = target.resolveSibling(".${target.fileName}.tmp")
				Files.writeString(temporary, GSON.toJson(report), StandardCharsets.UTF_8)
				try {
					Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
				} catch (_: AtomicMoveNotSupportedException) {
					Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
				}
				temporary = null
				lastSavedPath = target
				LOGGER.info("[TRTEL] recording written: {}", target)
				if (announce != null) {
					val name = target.fileName.toString()
					Minecraft.getInstance().execute { chat("$announce§7$name") }
				}
			} catch (exception: Exception) {
				LOGGER.error("Failed to write tree recording", exception)
			} finally {
				temporary?.let { runCatching { Files.deleteIfExists(it) } }
			}
		}
	}

	private fun uniquePath(startedAt: Instant, server: String): Path {
		val base = "${FILE_TIME.format(startedAt)}-$server"
		var suffix = 0
		while (true) {
			val name = if (suffix == 0) "$base.json" else "$base-$suffix.json"
			val candidate = outputDir.resolve(name)
			if (Files.notExists(candidate)) return candidate
			suffix++
		}
	}

	// ── Regrow ─────────────────────────────────────────────────────────

	private fun onWatchedBlock(pos: Long, state: BlockState) {
		for (watch in watches) {
			if (!TreeBlocks.isTreeish(state, watch.tree.extra) || !watch.pending.remove(pos)) continue
			restored(watch, pos, state)
		}
	}

	private fun restored(watch: Watch, pos: Long, state: BlockState) {
		val now = tick
		if (watch.firstTick < 0) {
			watch.firstTick = now
			watch.firstNanos = System.nanoTime()
			log("REGROW#${watch.seq} first block back +${now - watch.endTick}t after session end")
		}
		watch.lastTick = now
		watch.restored++
		val removedAt = watch.removalTicks.get(pos)
		if (removedAt >= 0) {
			val after = now - removedAt
			watch.afterRemovalSum += after
			watch.afterRemovalCount++
			if (after < watch.afterRemovalMin) watch.afterRemovalMin = after
		}
		if (watch.samples.size < MAX_REGROW_SAMPLES) {
			val r = watch.tree.rel(pos)
			watch.samples += listOf(now - watch.endTick, r[0], r[1], r[2], TreeBlocks.stateKey(state))
		}
	}

	private fun tickWatches(level: ClientLevel) {
		val now = tick
		for (watch in watches.toList()) {
			if (now - watch.lastRecheckTick >= REGROW_RECHECK_TICKS) {
				// Catches regrowth that arrives as a whole chunk (reload) instead of single block updates.
				watch.lastRecheckTick = now
				val back = LongArrayList()
				val iterator = watch.pending.iterator()
				while (iterator.hasNext()) {
					val pos = iterator.nextLong()
					val x = BlockPos.getX(pos)
					val z = BlockPos.getZ(pos)
					if (!level.hasChunkAt(x, z)) continue
					if (TreeBlocks.isTreeish(level.getBlockState(BlockPos.of(pos)), watch.tree.extra)) back.add(pos)
				}
				for (index in 0 until back.size) {
					val pos = back.getLong(index)
					watch.pending.remove(pos)
					restored(watch, pos, level.getBlockState(BlockPos.of(pos)))
				}
			}
			when {
				watch.pending.isEmpty() -> finishWatch(watch, "complete", level)
				watch.firstTick >= 0 && now - watch.lastTick > REGROW_SETTLE_TICKS -> finishWatch(watch, "partial", level)
				now - watch.endTick > REGROW_MAX_TICKS -> finishWatch(watch, "timeout", level)
			}
		}
	}

	private fun finishWatch(watch: Watch, status: String, level: ClientLevel?) {
		watches.remove(watch)
		val now = tick
		val diff = if (level != null) runCatching { TreeScanner.diff(level, watch.tree) }.getOrNull() else null
		val meanAfterRemoval = if (watch.afterRemovalCount > 0) watch.afterRemovalSum.toDouble() / watch.afterRemovalCount else -1.0
		val regrow = linkedMapOf(
			"status" to status,
			"watchedBlocks" to watch.total,
			"restored" to watch.restored,
			"firstAfterEndTicks" to if (watch.firstTick >= 0) watch.firstTick - watch.endTick else null,
			"firstAfterEndMs" to if (watch.firstNanos >= 0) r1((watch.firstNanos - watch.endNanos) / 1.0E6) else null,
			"lastAfterEndTicks" to if (watch.lastTick >= 0) watch.lastTick - watch.endTick else null,
			"watchedTicks" to now - watch.endTick,
			"afterRemovalTicks" to if (watch.afterRemovalCount > 0) linkedMapOf("min" to watch.afterRemovalMin, "mean" to r1(meanAfterRemoval)) else null,
			"samples" to watch.samples,
			"scan" to diff?.toJson(watch.tree),
		)
		log(
			"REGROW#${watch.seq} $status restored=${watch.restored}/${watch.total} " +
				"first=${regrow["firstAfterEndTicks"]?.let { "+${it}t" } ?: "n/a"} last=${regrow["lastAfterEndTicks"]?.let { "+${it}t" } ?: "n/a"} " +
				"afterRemoval=${if (meanAfterRemoval >= 0) "min ${watch.afterRemovalMin}t mean ${r1(meanAfterRemoval)}t" else "n/a"} " +
				"scan=${diff?.let { "removed=${it.removed.size} changed=${it.changed.size} added=${it.added.size} same=${it.restored}" } ?: "n/a"}",
		)
		regrowStats.addLast(
			RegrowStat(
				status, if (watch.firstTick >= 0) watch.firstTick - watch.endTick else -1L,
				if (watch.lastTick >= 0) watch.lastTick - watch.endTick else -1L, meanAfterRemoval, watch.restored, watch.total,
			),
		)
		while (regrowStats.size > MAX_SESSION_STATS) regrowStats.removeFirst()
		val updated = LinkedHashMap(watch.report)
		updated["regrow"] = regrow
		write(updated, watch.file, watch.startedAt, watch.server, if (level != null) "Regrow of session #${watch.seq}: $status (${watch.restored}/${watch.total}) → " else null)
	}

	private fun finishAllWatches(status: String, level: ClientLevel?) {
		while (watches.isNotEmpty()) finishWatch(watches.first(), status, level)
	}

	// ── Lifecycle ──────────────────────────────────────────────────────

	/** World change ends the session without an end scan (the old world is gone); disconnect also logs and clears the aggregates. */
	fun onWorldChange(disconnect: Boolean) {
		endSession(if (disconnect) "disconnect" else "world change", null)
		finishAllWatches(if (disconnect) "disconnect" else "world change", null)
		clearQueue()
		if (disconnect) {
			if (breakStats.isNotEmpty() || sessionStats.isNotEmpty()) summaryLines().forEach { log("STATS $it") }
			resetStats()
		}
	}

	fun shutdown() {
		endSession("shutdown", null)
		finishAllWatches("shutdown", null)
		clearQueue()
		writer.shutdown()
		try {
			// Lets the last recording reach the disk; bounded so stopping the client never hangs.
			writer.awaitTermination(2, TimeUnit.SECONDS)
		} catch (_: InterruptedException) {
			Thread.currentThread().interrupt()
		}
	}

	private fun resetStats() {
		breakStats.clear()
		sessionStats.clear()
		regrowStats.clear()
	}

	// ── Commands ───────────────────────────────────────────────────────

	/** `/xclipsen dev trees status|record on|off|stats [reset]`. */
	fun devCommand(requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("trees")
			.then(ClientCommandManager.literal("status").executes { context -> if (requireDevMode(context)) showStatus(context) else 0 })
			.then(
				ClientCommandManager.literal("record")
					.then(ClientCommandManager.literal("on").executes { context -> if (requireDevMode(context)) setEnabled(context, true) else 0 })
					.then(ClientCommandManager.literal("off").executes { context -> if (requireDevMode(context)) setEnabled(context, false) else 0 }),
			)
			.then(
				ClientCommandManager.literal("stats")
					.executes { context -> if (requireDevMode(context)) showStats(context) else 0 }
					.then(
						ClientCommandManager.literal("reset").executes { context ->
							if (!requireDevMode(context)) 0 else {
								val cleared = "${sessionStats.size} sessions, ${breakStats.size} breaks, ${regrowStats.size} regrows"
								resetStats()
								log("STATS reset by command ($cleared)")
								context.source.sendFeedback(Component.literal("${CHAT_PREFIX}cleared $cleared."))
								1
							}
						},
					),
			)

	private fun setEnabled(context: CommandContext<FabricClientCommandSource>, value: Boolean): Int {
		enabled = value
		if (!value) endSession("record off", Minecraft.getInstance().level)
		log("recording ${if (value) "on" else "off"} by command")
		context.source.sendFeedback(Component.literal("${CHAT_PREFIX}recording ${if (value) "§aon" else "§coff"}§f."))
		return 1
	}

	private fun showStatus(context: CommandContext<FabricClientCommandSource>): Int {
		val lines = ArrayList<String>()
		lines += "recording=${if (enabled) "on" else "off"} area=${if (isTreeArea()) "yes" else "no"} " +
			"island=${LocationTracker.currentIsland.name}(${LocationTracker.currentIslandSource})"
		val s = session
		if (s == null) {
			lines += "session: none"
		} else {
			lines += "session #${s.seq}: ${tick - s.startTick}t, idle ${tick - s.lastActivityTick}t/${IDLE_END_TICKS}t, tree=${s.tree.positions.size} blocks, " +
				"breaks=${s.breaks.size} open=${s.open.size}, removals=${s.treeRemovals}, events=${s.events.size} dropped=${s.droppedEvents}, entities=${s.entities.size}"
		}
		lines += "regrow watches: " + if (watches.isEmpty()) "none" else watches.joinToString("; ") {
			"#${it.seq} ${it.restored}/${it.total} after ${tick - it.endTick}t"
		}
		lines += "last file: ${lastSavedPath?.toAbsolutePath() ?: "none"}"
		lines.forEach { log("STATUS $it") }
		context.source.sendFeedback(Component.literal("${CHAT_PREFIX}status (also in latest.log, [TRTEL])"))
		for (line in lines) context.source.sendFeedback(Component.literal("§7$line"))
		return 1
	}

	private fun showStats(context: CommandContext<FabricClientCommandSource>): Int {
		val lines = summaryLines()
		lines.forEach { log("STATS $it") }
		context.source.sendFeedback(Component.literal("${CHAT_PREFIX}${sessionStats.size} sessions, ${breakStats.size} breaks (also in latest.log, [TRTEL])"))
		for (line in lines) context.source.sendFeedback(Component.literal("§7$line"))
		return 1
	}

	private fun summaryLines(): List<String> {
		val lines = ArrayList<String>()
		if (sessionStats.isEmpty()) {
			lines += "SESSIONS: none recorded"
		} else {
			lines += "SESSIONS n=${sessionStats.size} breaks=${sessionStats.sumOf { it.breaks }} removals=${sessionStats.sumOf { it.removals }} " +
				"mean duration=${meanText(sessionStats.map { it.durationTicks.toDouble() })}t events=${sessionStats.sumOf { it.events }}"
		}
		if (breakStats.isEmpty()) {
			lines += "BREAKS: none recorded"
		} else {
			for ((block, list) in breakStats.groupBy { it.block }.toSortedMap()) lines += "BREAK ${shortKey(block)}: ${breakSummary(list)}"
			if (breakStats.map { it.block }.distinct().size > 1) lines += "BREAK all: ${breakSummary(breakStats.toList())}"
		}
		if (regrowStats.isEmpty()) {
			lines += "REGROW: none observed"
		} else {
			val list = regrowStats.toList()
			lines += "REGROW n=${list.size} ${list.groupingBy { it.status }.eachCount()} " +
				"firstAfterEnd mean=${meanText(list.filter { it.firstAfterEndTicks >= 0 }.map { it.firstAfterEndTicks.toDouble() })}t " +
				"lastAfterEnd mean=${meanText(list.filter { it.lastAfterEndTicks >= 0 }.map { it.lastAfterEndTicks.toDouble() })}t " +
				"afterRemoval mean=${meanText(list.filter { it.meanAfterRemoval >= 0 }.map { it.meanAfterRemoval })}t " +
				"restored=${list.sumOf { it.restored }}/${list.sumOf { it.total }}"
		}
		return lines
	}

	private fun breakSummary(list: List<BreakStat>): String {
		val removed = list.filter { it.toRemoval >= 0 }
		val withStage = list.filter { it.serverStageDt >= 0 }
		return "n=${list.size} removed=${percent(removed.size, list.size)} " +
			"toRemoval mean=${meanText(removed.map { it.toRemoval.toDouble() })}t predicted mean=${meanText(list.filter { it.predictedTicks >= 0 }.map { it.predictedTicks.toDouble() })}t " +
			"by=${list.groupingBy { it.removedBy }.eachCount()} srvStage=${percent(withStage.size, list.size)} " +
			"firstStage mean=+${meanText(withStage.map { it.serverStageDt.toDouble() })}t " +
			"sweep mean=${meanText(removed.map { it.sweep.toDouble() })} max=${removed.maxOfOrNull { it.sweep } ?: 0} " +
			"later mean=${meanText(removed.map { it.later.toDouble() })} reverted=${percent(list.count { it.reverted }, list.size)} " +
			"ackAfterRemoval mean=${meanText(list.filter { it.ackAfterRemoval != Int.MIN_VALUE }.map { it.ackAfterRemoval.toDouble() })}t"
	}

	// ── Helpers ────────────────────────────────────────────────────────

	private fun event(s: Session, type: String, nanos: Long, vararg fields: Pair<String, Any?>): MutableMap<String, Any?>? {
		if (s.events.size >= MAX_EVENTS) {
			s.droppedEvents++
			return null
		}
		val map = LinkedHashMap<String, Any?>(fields.size + 4)
		map["t"] = tick - s.startTick
		map["ms"] = r1((nanos - s.startNanos) / 1.0E6)
		map["type"] = type
		for ((key, value) in fields) map[key] = value
		s.events += map
		return map
	}

	private fun inRegion(s: Session, x: Int, y: Int, z: Int): Boolean =
		s.tree.inBounds(x, y, z, REGION_MARGIN) || inRegion(s, x + 0.5, y + 0.5, z + 0.5)

	private fun inRegion(s: Session, x: Double, y: Double, z: Double): Boolean {
		val dx = x - s.centerX
		val dy = y - s.centerY
		val dz = z - s.centerZ
		if (dx * dx + dy * dy + dz * dz <= REGION_RADIUS * REGION_RADIUS) return true
		return s.tree.inBounds(floor(x).toInt(), floor(y).toInt(), floor(z).toInt(), REGION_MARGIN)
	}

	private fun rel(s: Session, pos: Long): List<Int> {
		val r = s.tree.rel(pos)
		return listOf(r[0], r[1], r[2])
	}

	private fun relText(s: Session, pos: Long): String {
		val r = s.tree.rel(pos)
		return "${r[0]},${r[1]},${r[2]}"
	}

	private fun relDouble(s: Session, x: Double, y: Double, z: Double): List<Double> =
		listOf(r2(x - BlockPos.getX(s.tree.foot)), r2(y - BlockPos.getY(s.tree.foot)), r2(z - BlockPos.getZ(s.tree.foot)))

	private fun relDoubleText(s: Session, x: Double, y: Double, z: Double): String = relDouble(s, x, y, z).joinToString(",")

	private fun posText(pos: Long): String = "${BlockPos.getX(pos)},${BlockPos.getY(pos)},${BlockPos.getZ(pos)}"

	private fun shortKey(key: String): String = key.removePrefix("minecraft:")

	private fun tText(value: Long?): String = if (value == null) "-" else "+${value}t"

	private fun clean(text: String): String = CONTROL.replace(text, " ").trim().take(MAX_TEXT)

	private fun chat(message: String) {
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal("$CHAT_PREFIX$message"))
	}

	private fun r1(value: Double): Double = Math.round(value * 10.0) / 10.0
	private fun r2(value: Double): Double = Math.round(value * 100.0) / 100.0
	private fun r3(value: Double): Double = Math.round(value * 1000.0) / 1000.0
	private fun r4(value: Double): Double = Math.round(value * 10000.0) / 10000.0

	private fun meanText(values: List<Double>): String = if (values.isEmpty()) "n/a" else String.format(Locale.ROOT, "%.1f", values.average())

	private fun percent(count: Int, total: Int): String = if (total == 0) "n/a" else String.format(Locale.ROOT, "%.0f%%", count * 100.0 / total)
}
