package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.ServerTickTracker
import de.xclipsen.ircbridge.automation.travel.Transmission
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.world.entity.Relative
import net.minecraft.world.entity.monster.Shulker
import net.minecraft.world.phys.AABB
import org.slf4j.LoggerFactory
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Real-server telemetry for the Hideonleaf bot, logged as `[HLTEL t=<client tick>]` lines in `latest.log`:
 *
 * - `TP`: one line per bot AOTV/etherwarp click (hop, escape, scout, direct entry) with the predicted landing, the
 *   server position packet(s), the settled feet, ticks to arrival, chat response, deviation, ground and fall check.
 * - `OPEN`: one line per shell opening next to the player (bot or manual play): how the opening shulker pushed the
 *   player (the "up/down bugging"), with the per-tick samples as a `PUSH` block while the debug trace is on.
 *
 * Aggregates stay in memory (bounded) and are printed by `/xclipsen dev hideonleaf stats`. Per-tick work only runs
 * while a teleport is being observed (at most [TP_FALL_WINDOW] + [TP_NO_ARRIVAL_TICKS] ticks) or while a shulker is
 * within reach on Galatea; the shulker lookup is a small local bounding-box query, never a world scan, and nothing
 * runs per frame.
 */
internal object HideonleafTelemetry {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/hideonleaf_tel")

	private const val TP_NO_ARRIVAL_TICKS = 30
	private const val TP_FALL_WINDOW = 20
	private const val TP_MOVE_ARRIVAL = 0.75
	private const val FALL_DROP = 2.0
	private const val STABLE_EPSILON = 0.003
	private const val CHAT_WINDOW_TICKS = 20
	private const val MAX_PACKETS_PER_TP = 4
	private const val MAX_QUEUED_PACKETS = 32
	private const val NANOS_PER_TICK = 50_000_000L
	private const val MAX_TP_RECORDS = 1000
	private const val MAX_OPEN_RECORDS = 300

	private const val NEAR_RADIUS = 2.5
	private const val FAR_QUERY_RADIUS = 6.0
	private const val FAR_QUERY_INTERVAL = 5
	private const val OPEN_PEEK = 0.01f
	private const val PRE_TICKS = 20
	private const val POST_TICKS = 40
	private const val OPEN_ABORT_DISTANCE = 8.0
	private const val TELEPORT_JUMP = 3.0
	private const val PLAYER_HALF_WIDTH = 0.3
	private const val ON_TOP_EPSILON = 0.05
	private const val LAND_LINK_TICKS = 100
	private const val LAND_LINK_DISTANCE = 3.0

	private val SHORTENED = Regex("blocks in the way", RegexOption.IGNORE_CASE)

	private val tick: Long
		get() = HotbarSwapGuard.currentTick()

	private fun log(message: String) {
		val now = tick
		LOGGER.info("[HLTEL t={}] {}", now, message)
		HideonleafDebugUpload.capture("HLTEL", now, message)
	}

	// ── Server position packets (netty thread) ─────────────────────────

	private class PositionPacket(val x: Double, val y: Double, val z: Double, val relatives: String, val relativePosition: Boolean)

	private val packetQueue = ConcurrentLinkedQueue<PositionPacket>()
	private val queuedPackets = AtomicInteger()

	/** Netty thread, read-only: copies the raw values of a server position packet for the next client tick. */
	fun onPositionPacket(packet: ClientboundPlayerPositionPacket) {
		val position = packet.change().position()
		val relatives = packet.relatives()
		val relativePosition = Relative.X in relatives || Relative.Y in relatives || Relative.Z in relatives
		val flags = if (relatives.isEmpty()) "-" else relatives.joinToString("|") { it.name }
		if (!relativePosition) lastAbsolutePosition = ServerPosition(position.x, position.y, position.z, System.nanoTime())
		if (queuedPackets.get() >= MAX_QUEUED_PACKETS) return
		packetQueue.add(PositionPacket(position.x, position.y, position.z, flags, relativePosition))
		queuedPackets.incrementAndGet()
	}

	private class ServerPosition(val x: Double, val y: Double, val z: Double, val nanos: Long)

	@Volatile
	private var lastAbsolutePosition: ServerPosition? = null

	/**
	 * Position (x, y, z) of the last absolute server position packet (a teleport or a correction) when it arrived
	 * within the last [maxAgeTicks] ticks, else null. Any thread; the bot reads it on the client thread.
	 */
	fun recentServerPosition(maxAgeTicks: Int): DoubleArray? {
		val last = lastAbsolutePosition ?: return null
		if (System.nanoTime() - last.nanos > maxAgeTicks * NANOS_PER_TICK) return null
		return doubleArrayOf(last.x, last.y, last.z)
	}

	private fun drainPackets(): List<PositionPacket> {
		if (packetQueue.isEmpty()) return emptyList()
		val list = ArrayList<PositionPacket>(2)
		while (true) {
			val next = packetQueue.poll() ?: break
			queuedPackets.decrementAndGet()
			list += next
		}
		return list
	}

	// ── Teleport records ───────────────────────────────────────────────

	private class Teleport(
		val seq: Int,
		val kind: String,
		val purpose: String,
		val clickTick: Long,
		val feetX: Double,
		val feetY: Double,
		val feetZ: Double,
		val eyeY: Double,
		val yaw: Float,
		val pitch: Float,
		val sneak: Boolean,
		val target: Long,
		val predicted: DoubleArray?,
		val planned: DoubleArray?,
		val ping: Int,
		val serverTicks: Long,
		val nanos: Long,
	) {
		var sentTick = -1L
		var sentYaw = yaw
		var sentPitch = pitch
		var sentSneak = sneak
		val packets = ArrayList<String>(MAX_PACKETS_PER_TP)
		var packetCount = 0
		var arrivalTick = -1L
		var landing: DoubleArray? = null
		var landingFromPlayer = false
		var stable: DoubleArray? = null
		var stableTick = -1L
		var minY = Double.MAX_VALUE
		var lastX = Double.NaN
		var lastY = Double.NaN
		var lastZ = Double.NaN
		var chat: String? = null
		var shortened = false
	}

	private class TpStat(
		val key: String,
		val deviation: Double,
		val arrived: Boolean,
		val arrivalTicks: Int,
		val shortened: Boolean,
		val noGround: Boolean,
		val fell: Boolean,
	)

	private var tpSeq = 0
	private var pending: Teleport? = null
	private var lastArrivalTick = Long.MIN_VALUE
	private var lastArrivalX = 0.0
	private var lastArrivalY = 0.0
	private var lastArrivalZ = 0.0
	private val tpStats = ArrayDeque<TpStat>()
	private var botWasRunning = false

	/**
	 * Called right after the bot queued an AOTV use click ([purpose]: hop/escape/scout/direct). Predicts the landing
	 * afresh from the live position and camera rotation against the live client world.
	 */
	fun onBotClick(player: LocalPlayer, aotv: AotvItems.Aotv, ether: Boolean, purpose: String, plannedTarget: Long, planned: DoubleArray?) {
		pending?.let { finish(it, "superseded by the next click") }
		val level = Minecraft.getInstance().level ?: return
		val cells = EtherwarpRays.levelCells(level)
		val direction = EtherwarpRays.look(player.yRot, player.xRot)
		var predicted: DoubleArray? = null
		var target = plannedTarget
		val eyeY: Double
		if (ether) {
			eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
			val hit = EtherwarpRays.etherwarpTarget(cells, player.x, eyeY, player.z, direction[0], direction[1], direction[2], aotv.etherwarpRange)
			if (hit != EtherwarpRays.NONE) {
				target = hit
				val landing = EtherwarpRays.etherwarpLanding(cells, hit)
				predicted = doubleArrayOf(BlockPos.getX(landing) + 0.5, BlockPos.getY(landing).toDouble(), BlockPos.getZ(landing) + 0.5)
			}
		} else {
			eyeY = player.y + EtherwarpRays.STAND_EYE_HEIGHT
			predicted = Transmission.predict(
				cells, player.x, player.y, player.z, EtherwarpRays.STAND_EYE_HEIGHT,
				direction[0], direction[1], direction[2], aotv.transmissionRange,
			)
		}
		val record = Teleport(
			++tpSeq, if (ether) "ETHER" else "AOTV", purpose, tick,
			player.x, player.y, player.z, eyeY, player.yRot, player.xRot, player.lastSentInput.shift(),
			target, predicted, planned, ping(player), ServerTickTracker.currentTickCount(), System.nanoTime(),
		)
		record.lastX = player.x
		record.lastY = player.y
		record.lastZ = player.z
		pending = record
		openRecord?.let { it.notes += "click#${record.seq}(${record.kind}/${record.purpose})+${tick - it.openTick}t" }
	}

	fun onGameMessage(message: Component, overlay: Boolean) {
		if (overlay) return
		val record = pending ?: return
		if (tick - record.clickTick > CHAT_WINDOW_TICKS) return
		val text = message.string.replace('\n', ' ').trim()
		if (text.isEmpty()) return
		if (SHORTENED.containsMatchIn(text)) record.shortened = true
		if (record.chat == null) record.chat = "+${tick - record.clickTick}t ${text.take(80)}"
	}

	private fun tickTeleport(level: ClientLevel, player: LocalPlayer, packets: List<PositionPacket>): List<PositionPacket> {
		val record = pending ?: return packets
		val now = tick
		if (record.sentTick < 0 && !AutomationInput.hasPendingClick()) {
			// The queued click was consumed by vanilla's key handling this tick: the use packet carried this rotation.
			record.sentTick = now
			record.sentYaw = player.yRot
			record.sentPitch = player.xRot
			record.sentSneak = player.lastSentInput.shift()
		}
		var unclaimed = packets
		if (packets.isNotEmpty() && (record.arrivalTick < 0 || now - record.arrivalTick <= 2)) {
			unclaimed = emptyList()
			for (packet in packets) {
				record.packetCount++
				if (record.packets.size < MAX_PACKETS_PER_TP) {
					record.packets += "+${now - record.clickTick}t ${HideonleafDebug.xyz(packet.x, packet.y, packet.z)} rel=${packet.relatives}"
				}
				if (record.arrivalTick < 0) {
					record.arrivalTick = now
					if (packet.relativePosition) {
						record.landingFromPlayer = true
					} else {
						record.landing = doubleArrayOf(packet.x, packet.y, packet.z)
					}
				}
			}
		}
		if (record.arrivalTick < 0) {
			val dx = player.x - record.feetX
			val dy = player.y - record.feetY
			val dz = player.z - record.feetZ
			if (sqrt(dx * dx + dy * dy + dz * dz) > TP_MOVE_ARRIVAL) {
				record.arrivalTick = now
				record.landing = doubleArrayOf(player.x, player.y, player.z)
				record.packets += "none (moved)"
			} else if (now - record.clickTick > TP_NO_ARRIVAL_TICKS) {
				finish(record, "no teleport within ${TP_NO_ARRIVAL_TICKS}t")
			}
			return unclaimed
		}
		if (record.landing == null && record.landingFromPlayer && now > record.arrivalTick) {
			record.landing = doubleArrayOf(player.x, player.y, player.z)
		}
		if (now > record.arrivalTick) {
			record.minY = minOf(record.minY, player.y)
			if (record.stable == null && player.onGround() &&
				abs(player.x - record.lastX) < STABLE_EPSILON && abs(player.y - record.lastY) < STABLE_EPSILON && abs(player.z - record.lastZ) < STABLE_EPSILON
			) {
				record.stable = doubleArrayOf(player.x, player.y, player.z)
				record.stableTick = now
			}
		}
		record.lastX = player.x
		record.lastY = player.y
		record.lastZ = player.z
		if (now - record.arrivalTick >= TP_FALL_WINDOW) finish(record, null, level)
		return unclaimed
	}

	private fun finish(record: Teleport, note: String?, level: ClientLevel? = Minecraft.getInstance().level) {
		if (pending === record) pending = null
		val arrived = record.arrivalTick >= 0
		val landing = record.landing ?: if (arrived) doubleArrayOf(record.lastX, record.lastY, record.lastZ) else null
		val reference = record.predicted ?: record.planned
		var deviation = Double.NaN
		var horizontal = Double.NaN
		var vertical = Double.NaN
		if (landing != null && reference != null) {
			val dx = landing[0] - reference[0]
			val dz = landing[2] - reference[2]
			vertical = landing[1] - reference[1]
			horizontal = sqrt(dx * dx + dz * dz)
			deviation = sqrt(horizontal * horizontal + vertical * vertical)
		}
		var groundText = "n/a"
		var noGround = false
		if (landing != null && level != null) {
			val ground = groundBelow(level, landing[0], landing[1], landing[2])
			groundText = ground.first
			noGround = !ground.second
		}
		val fell = landing != null && record.minY != Double.MAX_VALUE && landing[1] - record.minY > FALL_DROP
		val elapsedSeconds = (System.nanoTime() - record.nanos) / 1.0E9
		val serverTicks = ServerTickTracker.currentTickCount() - record.serverTicks
		val tps = if (serverTicks > 0 && elapsedSeconds >= 0.5) HideonleafDebug.d2(serverTicks / elapsedSeconds) else "n/a"
		val arrivalTicks = if (arrived) (record.arrivalTick - record.clickTick).toInt() else -1
		val builder = StringBuilder()
		builder.append("TP#").append(record.seq).append(' ').append(record.kind).append('/').append(record.purpose)
			.append(if (arrived) " +${arrivalTicks}t" else " NO-TP")
			.append(" ping=").append(if (record.ping >= 0) "${record.ping}ms" else "n/a").append(" tps=").append(tps)
			.append(" from=").append(HideonleafDebug.xyz(record.feetX, record.feetY, record.feetZ))
			.append(" eyeY=").append(HideonleafDebug.d2(record.eyeY))
			.append(" rot=").append(HideonleafDebug.rot(record.yaw, record.pitch))
		if (record.sentTick >= 0 && (abs(record.sentYaw - record.yaw) > 0.05f || abs(record.sentPitch - record.pitch) > 0.05f)) {
			builder.append(" sentRot=").append(HideonleafDebug.rot(record.sentYaw, record.sentPitch))
		}
		builder.append(" sneak=").append(if (record.sentSneak) 1 else 0)
			.append(" sent=").append(if (record.sentTick >= 0) "+${record.sentTick - record.clickTick}t" else "?")
		if (record.kind == "ETHER") builder.append(" target=").append(HideonleafDebug.cell(record.target))
		builder.append(" pred=").append(HideonleafDebug.vec(record.predicted))
			.append(" planned=").append(HideonleafDebug.vec(record.planned))
			.append(" land=").append(HideonleafDebug.vec(landing))
			.append(" pkts=").append(record.packetCount)
		if (record.packets.isNotEmpty()) builder.append(record.packets.joinToString(";", "[", "]"))
		val stable = record.stable
		builder.append(" stable=").append(if (stable != null) "${HideonleafDebug.vec(stable)}+${record.stableTick - record.clickTick}t" else "no")
		if (!deviation.isNaN()) {
			builder.append(" dev=").append(HideonleafDebug.d2(deviation))
				.append(" dH=").append(HideonleafDebug.d2(horizontal))
				.append(" dV=").append(HideonleafDebug.d2(vertical))
		} else {
			builder.append(" dev=n/a")
		}
		builder.append(" ground=").append(groundText)
			.append(" fell=").append(if (fell) "yes(${HideonleafDebug.d2(landing[1] - record.minY)})" else "no")
			.append(" shortened=").append(if (record.shortened) "yes" else "no")
			.append(" chat=").append(record.chat?.let { "\"$it\"" } ?: "-")
		if (note != null) builder.append(" note=").append(note)
		log(builder.toString())

		if (arrived && landing != null) {
			lastArrivalTick = record.arrivalTick
			lastArrivalX = landing[0]
			lastArrivalY = landing[1]
			lastArrivalZ = landing[2]
		}
		tpStats.addLast(TpStat("${record.kind}/${record.purpose}", deviation, arrived, arrivalTicks, record.shortened, noGround, fell))
		while (tpStats.size > MAX_TP_RECORDS) tpStats.removeFirst()
	}

	/** Block id under the feet centre and whether any block under the player's footprint has a collision shape. */
	private fun groundBelow(level: ClientLevel, x: Double, y: Double, z: Double): Pair<String, Boolean> {
		// Hypixel's etherwarp lands 0.05 above the block top, so probe a little deeper than that.
		val below = y - 0.1
		val center = BlockPos.containing(x, below, z)
		val state = level.getBlockState(center)
		val id = BuiltInRegistries.BLOCK.getKey(state.block).path
		var support = false
		for (ox in doubleArrayOf(-PLAYER_HALF_WIDTH + 0.01, PLAYER_HALF_WIDTH - 0.01)) {
			for (oz in doubleArrayOf(-PLAYER_HALF_WIDTH + 0.01, PLAYER_HALF_WIDTH - 0.01)) {
				val pos = BlockPos.containing(x + ox, below, z + oz)
				val shape = level.getBlockState(pos).getCollisionShape(level, pos)
				if (!shape.isEmpty && pos.y + shape.max(net.minecraft.core.Direction.Axis.Y) >= y - 0.2) support = true
			}
		}
		return "$id/${if (support) "support" else "AIR"}" to support
	}

	/** Hypixel reports a fixed 1 ms in the player list, which is no real ping: shown as n/a. */
	private fun ping(player: LocalPlayer): Int = (player.connection.getPlayerInfo(player.uuid)?.latency ?: -1).takeIf { it > 1 } ?: -1

	// ── Shell push recorder ────────────────────────────────────────────

	private class Sample(
		val tick: Long,
		val x: Double,
		val y: Double,
		val z: Double,
		val vx: Double,
		val vy: Double,
		val vz: Double,
		val onGround: Boolean,
		val horizontalCollision: Boolean,
		val verticalCollision: Boolean,
		val peek: Float,
		val box: AABB,
		val inside: Boolean,
		val onTop: Boolean,
		val jump: Boolean,
		val sneak: Boolean,
		var correction: String? = null,
	)

	private class Opening(val seq: Int, val shulker: Shulker, val openTick: Long, val ticksFromTop: Int, val ticksFromLand: Int) {
		val samples = ArrayList<Sample>(PRE_TICKS + POST_TICKS + 2)
		val notes = ArrayList<String>(2)
		var corrections = 0
		var endIndex = -1
	}

	private class OpenStat(
		val ticksToOpen: Int,
		val maxUp: Double,
		val finalRelTop: Double,
		val endedInside: Boolean,
		val sideways: Double,
		val corrected: Boolean,
	)

	private var openSeq = 0
	private var openRecord: Opening? = null
	private val preBuffer = ArrayDeque<Sample>(PRE_TICKS + 1)
	private var preBufferShulker = -1
	private val lastPeek = HashMap<Int, Float>()
	private var nearShulkers: List<Shulker> = emptyList()
	private var farCountdown = 0
	private var onTopSince = -1L
	private var onTopShulker = -1
	private val openStats = ArrayDeque<OpenStat>()

	private fun shellActive(): Boolean =
		HideonleafBot.isRunning || LocationTracker.isOnGalatea || LocationTracker.currentIslandSource == "dev-override"

	private fun tickShell(level: ClientLevel, player: LocalPlayer, corrections: List<PositionPacket>) {
		val active = openRecord
		if (!shellActive() && active == null) {
			clearShellState()
			return
		}
		// Near a shulker: query every tick; otherwise every few ticks with a wider radius.
		if (nearShulkers.isNotEmpty() || active != null || farCountdown-- <= 0) {
			farCountdown = FAR_QUERY_INTERVAL - 1
			val radius = if (nearShulkers.isNotEmpty() || active != null) NEAR_RADIUS + 1.5 else FAR_QUERY_RADIUS
			nearShulkers = level.getEntitiesOfClass(Shulker::class.java, player.boundingBox.inflate(radius)) { it.isAlive && !it.isRemoved }
		}
		val now = tick
		var nearest: Shulker? = null
		var nearestDistance = Double.MAX_VALUE
		for (shulker in nearShulkers) {
			val distance = distanceToBox(player, shulker.boundingBox)
			if (distance < nearestDistance) {
				nearest = shulker
				nearestDistance = distance
			}
		}
		if (lastPeek.size > nearShulkers.size + 8) lastPeek.keys.retainAll(nearShulkers.mapTo(HashSet()) { it.id })

		if (active != null) {
			tickOpening(active, player, corrections)
		} else {
			var opened: Shulker? = null
			for (shulker in nearShulkers) {
				val peek = shulker.getClientPeekAmount(1.0f)
				val previous = lastPeek[shulker.id] ?: peek
				if (previous <= OPEN_PEEK && peek > OPEN_PEEK && distanceToBox(player, shulker.boundingBox) <= NEAR_RADIUS) opened = shulker
			}
			if (opened != null) startOpening(opened, player, corrections)
		}
		for (shulker in nearShulkers) lastPeek[shulker.id] = shulker.getClientPeekAmount(1.0f)

		// Pre-buffer and on-top tracking for the nearest shulker within reach (also feeds the next opening).
		if (nearest == null || nearestDistance > NEAR_RADIUS) {
			preBuffer.clear()
			preBufferShulker = -1
			onTopSince = -1
			onTopShulker = -1
			return
		}
		if (preBufferShulker != nearest.id) {
			preBuffer.clear()
			preBufferShulker = nearest.id
		}
		val sample = sample(player, nearest)
		if (openRecord == null && corrections.isNotEmpty()) sample.correction = correctionText(corrections)
		preBuffer.addLast(sample)
		while (preBuffer.size > PRE_TICKS) preBuffer.removeFirst()
		if (sample.onTop && player.onGround()) {
			if (onTopShulker != nearest.id || onTopSince < 0) {
				onTopSince = now
				onTopShulker = nearest.id
			}
		} else if (!sample.onTop) {
			onTopSince = -1
			onTopShulker = -1
		}
	}

	private fun startOpening(shulker: Shulker, player: LocalPlayer, corrections: List<PositionPacket>) {
		val now = tick
		val fromTop = if (onTopShulker == shulker.id && onTopSince >= 0) (now - onTopSince).toInt() else -1
		val box = shulker.boundingBox
		val landDx = lastArrivalX - box.center.x
		val landDz = lastArrivalZ - box.center.z
		val fromLand = if (lastArrivalTick != Long.MIN_VALUE && now - lastArrivalTick <= LAND_LINK_TICKS &&
			sqrt(landDx * landDx + landDz * landDz) <= LAND_LINK_DISTANCE && abs(lastArrivalY - box.maxY) <= LAND_LINK_DISTANCE
		) (now - lastArrivalTick).toInt() else -1
		val record = Opening(++openSeq, shulker, now, fromTop, fromLand)
		if (preBufferShulker == shulker.id) record.samples.addAll(preBuffer)
		val sample = sample(player, shulker)
		if (corrections.isNotEmpty()) {
			sample.correction = correctionText(corrections)
			record.corrections += corrections.size
		}
		record.samples += sample
		pending?.let { record.notes += "click#${it.seq}(${it.kind}/${it.purpose})${it.clickTick - now}t" }
		openRecord = record
	}

	private fun tickOpening(record: Opening, player: LocalPlayer, corrections: List<PositionPacket>) {
		val shulker = record.shulker
		if (!shulker.isAlive || shulker.isRemoved) {
			finishOpening(record, "shulker gone")
			return
		}
		val sample = sample(player, shulker)
		if (corrections.isNotEmpty()) {
			sample.correction = correctionText(corrections)
			record.corrections += corrections.size
		}
		val previous = record.samples.lastOrNull()
		record.samples += sample
		if (previous != null && record.endIndex < 0) {
			val dx = sample.x - previous.x
			val dy = sample.y - previous.y
			val dz = sample.z - previous.z
			if (sqrt(dx * dx + dy * dy + dz * dz) > TELEPORT_JUMP) {
				// Teleported away (escape): the push measurement ends on the tick before.
				record.endIndex = record.samples.size - 2
				finishOpening(record, "teleported +${tick - record.openTick}t")
				return
			}
		}
		if (distanceToBox(player, shulker.boundingBox) > OPEN_ABORT_DISTANCE) {
			finishOpening(record, "left the shulker +${tick - record.openTick}t")
			return
		}
		if (tick - record.openTick >= POST_TICKS) finishOpening(record, "window")
	}

	private fun finishOpening(record: Opening, reason: String) {
		if (openRecord === record) openRecord = null
		val samples = record.samples
		val openIndex = samples.indexOfFirst { it.tick >= record.openTick }.coerceAtLeast(0)
		val endIndex = (if (record.endIndex >= 0) record.endIndex else samples.size - 1).coerceAtLeast(openIndex)
		val start = samples[openIndex]
		val final = samples[endIndex]
		var maxUp = 0.0
		var sideways = 0.0
		var maxPeek = 0f
		for (index in openIndex..endIndex) {
			val sample = samples[index]
			maxUp = max(maxUp, sample.y - start.y)
			val dx = sample.x - start.x
			val dz = sample.z - start.z
			sideways = max(sideways, sqrt(dx * dx + dz * dz))
			maxPeek = max(maxPeek, sample.peek)
		}
		val finalRelTop = final.y - final.box.maxY
		val centerDx = final.x - final.box.center.x
		val centerDz = final.z - final.box.center.z
		val correctedInWindow = (openIndex..endIndex).any { samples[it].correction != null }
		val corrected = correctedInWindow || record.corrections > 0
		val line = StringBuilder()
		line.append("OPEN#").append(record.seq).append(" shulker=").append(record.shulker.id)
			.append(" bot=").append(if (HideonleafBot.isRunning) 1 else 0)
			.append(" fromTop=").append(if (record.ticksFromTop >= 0) "${record.ticksFromTop}t" else "n/a")
			.append(" fromLand=").append(if (record.ticksFromLand >= 0) "${record.ticksFromLand}t" else "n/a")
			.append(" startFeet=").append(HideonleafDebug.xyz(start.x, start.y, start.z))
			.append(" startRelTop=").append(HideonleafDebug.d2(start.y - start.box.maxY))
			.append(" startIn=").append(if (start.inside) 1 else 0).append(" startOn=").append(if (start.onTop) 1 else 0)
			.append(" box=").append(boxText(start.box))
			.append(" maxUp=").append(HideonleafDebug.d2(maxUp))
			.append(" finalRelTop=").append(HideonleafDebug.d2(finalRelTop))
			.append(" endedInside=").append(if (final.inside) "yes" else "no")
			.append(" sideways=").append(HideonleafDebug.d2(sideways))
			.append(" finalOffCenter=").append(HideonleafDebug.d2(sqrt(centerDx * centerDx + centerDz * centerDz)))
			.append(" maxPeek=").append(HideonleafDebug.d2(maxPeek.toDouble()))
			.append(" ticks=").append(endIndex - openIndex)
			.append(" corrected=").append(if (corrected) "yes(${record.corrections})" else "no")
			.append(" end=").append(reason)
		if (record.notes.isNotEmpty()) line.append(" notes=").append(record.notes.joinToString(","))
		log(line.toString())
		if (HideonleafDebug.enabled) {
			val dump = StringBuilder("PUSH#").append(record.seq).append(" samples (t relative to open start):")
			for (sample in samples) {
				dump.append("\n    ").append(if (sample.tick >= record.openTick) "+" else "").append(sample.tick - record.openTick).append("t")
					.append(" feet=").append(HideonleafDebug.xyz(sample.x, sample.y, sample.z))
					.append(" v=").append(HideonleafDebug.xyz(sample.vx, sample.vy, sample.vz))
					.append(" g=").append(if (sample.onGround) 1 else 0)
					.append(" hc=").append(if (sample.horizontalCollision) 1 else 0)
					.append(" vc=").append(if (sample.verticalCollision) 1 else 0)
					.append(" peek=").append(HideonleafDebug.d2(sample.peek.toDouble()))
					.append(" top=").append(HideonleafDebug.d2(sample.box.maxY))
					.append(" relTop=").append(HideonleafDebug.d2(sample.y - sample.box.maxY))
					.append(" in=").append(if (sample.inside) 1 else 0)
					.append(" on=").append(if (sample.onTop) 1 else 0)
					.append(" keys=").append(if (sample.jump) "J" else "-").append(if (sample.sneak) "S" else "-")
				sample.correction?.let { dump.append(" CORR ").append(it) }
			}
			log(dump.toString())
		}
		val ticksToOpen = if (record.ticksFromTop >= 0) record.ticksFromTop else record.ticksFromLand
		openStats.addLast(OpenStat(ticksToOpen, maxUp, finalRelTop, final.inside, sideways, corrected))
		while (openStats.size > MAX_OPEN_RECORDS) openStats.removeFirst()
	}

	private fun sample(player: LocalPlayer, shulker: Shulker): Sample {
		val box = shulker.boundingBox
		val motion = player.deltaMovement
		val overlap = abs(player.x - box.center.x) < box.xsize / 2.0 + PLAYER_HALF_WIDTH &&
			abs(player.z - box.center.z) < box.zsize / 2.0 + PLAYER_HALF_WIDTH
		val onTop = overlap && abs(player.y - box.maxY) <= ON_TOP_EPSILON
		val inside = overlap && player.y < box.maxY - ON_TOP_EPSILON && player.y + player.bbHeight > box.minY
		val keys = player.input.keyPresses
		return Sample(
			tick, player.x, player.y, player.z, motion.x, motion.y, motion.z,
			player.onGround(), player.horizontalCollision, player.verticalCollision,
			shulker.getClientPeekAmount(1.0f), box, inside, onTop, keys.jump(), keys.shift(),
		)
	}

	private fun correctionText(packets: List<PositionPacket>): String =
		packets.joinToString(";") { "${HideonleafDebug.xyz(it.x, it.y, it.z)} rel=${it.relatives}" }

	private fun distanceToBox(player: LocalPlayer, box: AABB): Double {
		val dx = max(max(box.minX - player.x, 0.0), player.x - box.maxX)
		val dy = max(max(box.minY - player.y, 0.0), player.y - box.maxY)
		val dz = max(max(box.minZ - player.z, 0.0), player.z - box.maxZ)
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	private fun boxText(box: AABB): String =
		"${HideonleafDebug.xyz(box.minX, box.minY, box.minZ)}..${HideonleafDebug.xyz(box.maxX, box.maxY, box.maxZ)}"

	private fun clearShellState() {
		preBuffer.clear()
		preBufferShulker = -1
		lastPeek.clear()
		nearShulkers = emptyList()
		farCountdown = 0
		onTopSince = -1
		onTopShulker = -1
	}

	// ── Lifecycle ──────────────────────────────────────────────────────

	/** End of every client tick, after [HideonleafBot.onTick]. */
	fun onTick(client: Minecraft) {
		val player = client.player
		val level = client.level
		if (player == null || level == null) {
			if (pending != null || openRecord != null || queuedPackets.get() > 0) abortInFlight()
			return
		}
		val running = HideonleafBot.isRunning
		if (botWasRunning && !running) pending?.let { finish(it, "bot stopped") }
		botWasRunning = running
		var packets = drainPackets()
		packets = tickTeleport(level, player, packets)
		// Packets not claimed by a teleport click are server corrections.
		tickShell(level, player, packets)
	}

	/** World change (lobby hop) drops in-flight records; disconnect also logs and clears the aggregates. */
	fun onWorldChange(disconnect: Boolean) {
		abortInFlight()
		if (disconnect) {
			if (tpStats.isNotEmpty() || openStats.isNotEmpty()) summaryLines().forEach { log("STATS $it") }
			resetStats()
		}
	}

	fun shutdown() {
		abortInFlight()
		resetStats()
	}

	private fun abortInFlight() {
		pending = null
		openRecord = null
		packetQueue.clear()
		queuedPackets.set(0)
		lastArrivalTick = Long.MIN_VALUE
		botWasRunning = HideonleafBot.isRunning
		clearShellState()
	}

	private fun resetStats() {
		tpStats.clear()
		openStats.clear()
	}

	// ── Stats command ──────────────────────────────────────────────────

	/**
	 * `/xclipsen dev hideonleaf stats [reset]`; merged into the existing `hideonleaf` dev literal by Brigadier. Shows
	 * (and resets) the bot's run statistics ([HideonleafRunStats]) together with the teleport/opening telemetry.
	 */
	fun devCommand(requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("hideonleaf").then(
			ClientCommandManager.literal("stats")
				.executes { context -> if (requireDevMode(context)) showStats(context) else 0 }
				.then(
					ClientCommandManager.literal("reset").executes { context ->
						if (!requireDevMode(context)) 0 else {
							val cleared = "${tpStats.size} teleports, ${openStats.size} openings, run stats"
							resetStats()
							HideonleafRunStats.reset()
							log("STATS reset by command ($cleared)")
							context.source.sendFeedback(Component.literal("§b[Hideonleaf Telemetry] §fcleared $cleared."))
							1
						}
					},
				),
		)

	private fun showStats(context: CommandContext<FabricClientCommandSource>): Int {
		val runLines = HideonleafRunStats.summaryLines(total = false)
		runLines.forEach { HideonleafDebug.write("RUN stats $it") }
		context.source.sendFeedback(Component.literal("§b[Hideonleaf Bot] §fcurrent/last run (also in latest.log, [HLDBG] RUN):"))
		for (line in runLines) context.source.sendFeedback(Component.literal("§7$line"))
		val lines = summaryLines()
		lines.forEach { log("STATS $it") }
		context.source.sendFeedback(Component.literal("§b[Hideonleaf Telemetry] §f${tpStats.size} teleports, ${openStats.size} openings (also in latest.log, [HLTEL])"))
		for (line in lines) context.source.sendFeedback(Component.literal("§7$line"))
		return 1
	}

	private fun summaryLines(): List<String> {
		val lines = ArrayList<String>()
		if (tpStats.isEmpty()) {
			lines += "TP: no bot teleports recorded"
		} else {
			val groups = tpStats.groupBy { it.key }.toSortedMap()
			for ((key, list) in groups) lines += "TP $key: ${tpSummary(list)}"
			if (groups.size > 1) lines += "TP all: ${tpSummary(tpStats.toList())}"
		}
		if (openStats.isEmpty()) {
			lines += "OPEN: no shell openings recorded"
		} else {
			val list = openStats.toList()
			val ticks = list.filter { it.ticksToOpen >= 0 }.map { it.ticksToOpen.toDouble() }
			lines += "OPEN n=${list.size} ticksToOpen mean=${meanText(ticks)} (known ${ticks.size}) " +
				"push mean=${HideonleafDebug.d2(list.map { it.maxUp }.average())} max=${HideonleafDebug.d2(list.maxOf { it.maxUp })} " +
				"finalRelTop mean=${HideonleafDebug.d2(list.map { it.finalRelTop }.average())} " +
				"sideways mean=${HideonleafDebug.d2(list.map { it.sideways }.average())} max=${HideonleafDebug.d2(list.maxOf { it.sideways })} " +
				"endedInside=${percent(list.count { it.endedInside }, list.size)} corrected=${percent(list.count { it.corrected }, list.size)}"
		}
		return lines
	}

	private fun tpSummary(list: List<TpStat>): String {
		val deviations = list.map { it.deviation }.filter { !it.isNaN() }.sorted()
		val arrived = list.filter { it.arrived }
		val base = "n=${list.size} noTP=${percent(list.size - arrived.size, list.size)} " +
			"arrive mean=${meanText(arrived.map { it.arrivalTicks.toDouble() })}t " +
			"shortened=${percent(list.count { it.shortened }, list.size)} " +
			"noGround=${percent(arrived.count { it.noGround }, arrived.size)} fell=${percent(arrived.count { it.fell }, arrived.size)}"
		if (deviations.isEmpty()) return "$base dev n/a"
		val median = if (deviations.size % 2 == 1) deviations[deviations.size / 2] else (deviations[deviations.size / 2 - 1] + deviations[deviations.size / 2]) / 2.0
		return "$base dev mean=${HideonleafDebug.d2(deviations.average())} median=${HideonleafDebug.d2(median)} max=${HideonleafDebug.d2(deviations.last())} " +
			">0.5=${percent(deviations.count { it > 0.5 }, deviations.size)} >2=${percent(deviations.count { it > 2.0 }, deviations.size)}"
	}

	private fun meanText(values: List<Double>): String = if (values.isEmpty()) "n/a" else String.format(Locale.ROOT, "%.1f", values.average())

	private fun percent(count: Int, total: Int): String = if (total == 0) "n/a" else String.format(Locale.ROOT, "%.0f%%", count * 100.0 / total)
}
