package de.xclipsen.ircbridge

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import java.time.Instant
import kotlin.math.abs
import kotlin.math.max

/**
 * Learns how Pickobulus really breaks blocks. When "You used your Pickobulus Pickaxe Ability!" appears, the prediction
 * for the block targeted when the use key went down is compared with the explosion: the burst of blocks that turn into
 * air or bedrock in one tick a few ticks later (its size matches Hypixel's "Your Pickobulus destroyed N blocks!").
 * Later changes are the player's own mining and are kept out of the model. Every use is appended to
 * `config/Xclipsen/pickobulus/` with the surroundings before the explosion, and a small model of hit rates (by
 * prediction/exposure, by offset along each axis and by block) re-weights later predictions. A model from an older
 * schema is rebuilt from those logs.
 *
 * Purely observes block updates the server already sends; nothing is sent to the server.
 */
object PickobulusLearning {
	private val outputDir = MiningDataWriter.directory("pickobulus")
	private val modelPath = outputDir.resolve("model.json")

	private class Change(val pos: BlockPos, val oldState: BlockState, val newState: BlockState, val tick: Long)

	private class Use(
		val tick: Long,
		val center: BlockPos,
		val predicted: Set<BlockPos>,
		val context: Map<String, Any?>,
	) {
		var playerMined = false
		var reported: Int? = null
	}

	/** Chances and hits for one cell. */
	private class Rate {
		var chances = 0
		var hits = 0

		fun rate(): Double = if (chances == 0) 0.0 else hits.toDouble() / chances
	}

	private class Model {
		var uses = 0
		var predictedTotal = 0
		var brokenTotal = 0
		var truePositives = 0
		var outsideCube = 0
		val all = Rate()
		/** Keyed by "predicted|exposed" as 0..3. */
		val base = Array(4) { Rate() }
		/** Per axis (x, y, z) and offset -4..4. */
		val axes = Array(3) { Array(AXIS_SIZE) { Rate() } }
		val blocks = HashMap<String, Rate>()
	}

	private var model = Model()
	private var modelDirty = false
	private var modelLoaded = false
	private var tick = 0L
	private var active = false
	private val recentChanges = ArrayDeque<Change>()
	private var pendingUse: Use? = null
	private var lastState = "idle"

	fun initialize() {
		MiningDataWriter.readText(modelPath) { text ->
			val loaded = text?.let { runCatching { readModel(it) }.getOrNull() }
			if (loaded != null) {
				if (model.uses == 0) model = loaded
				modelLoaded = true
			} else {
				rebuildFromLogs()
			}
		}
	}

	/** Hypixel's own count of the explosion, kept with the use as a check on the recorded burst. */
	fun onIncomingGameMessage(message: Component, overlay: Boolean) {
		if (overlay) return
		val match = DESTROYED_PATTERN.find(message.string.take(MAX_MESSAGE_LENGTH)) ?: return
		val count = match.groupValues[1].toIntOrNull() ?: return
		Minecraft.getInstance().execute { pendingUse?.reported = count }
	}

	/** Runs every client tick while the Pickobulus helper may be active. */
	fun onTick(client: Minecraft, enabled: Boolean) {
		tick++
		if (!enabled || client.level == null || client.player == null) {
			if (active) reset("inactive")
			return
		}
		active = true
		val use = pendingUse
		if (use != null) {
			if (client.options.keyAttack.isDown) use.playerMined = true
			if (tick - use.tick >= COLLECT_TICKS) finish(client, use)
		}
		while (recentChanges.isNotEmpty() && tick - recentChanges.first().tick > CHANGE_TTL_TICKS) recentChanges.removeFirst()
		if (modelDirty && tick % MODEL_SAVE_INTERVAL_TICKS == 0L) saveModel()
	}

	fun onBlockStateChanged(pos: BlockPos, oldState: BlockState, newState: BlockState) {
		if (!active) return
		val player = Minecraft.getInstance().player ?: return
		if (abs(pos.x - player.blockX) > WATCH_RADIUS || abs(pos.y - player.blockY) > WATCH_RADIUS || abs(pos.z - player.blockZ) > WATCH_RADIUS) return
		if (!isMineable(oldState) || !isOpen(newState)) return
		if (recentChanges.size >= MAX_RECENT_CHANGES) recentChanges.removeFirst()
		recentChanges.addLast(Change(pos.immutable(), oldState, newState, tick))
	}

	/** Starts collecting what one Pickobulus use breaks around the block the helper predicted for. */
	fun onPickobulusUsed(center: BlockPos?, predicted: Set<BlockPos>, eye: Vec3?, look: Vec3?) {
		if (!active || center == null) {
			lastState = "use without a target block"
			return
		}
		val player = Minecraft.getInstance().player ?: return
		pendingUse?.let { finish(Minecraft.getInstance(), it) }
		pendingUse = Use(
			tick = tick,
			center = center.immutable(),
			predicted = predicted.toSet(),
			context = linkedMapOf(
				"island" to PickobulusHelperFeature.resolveMiningIsland()?.name,
				"area" to LocationTracker.currentArea,
				"zone" to LocationTracker.currentZone,
				"player" to listOf(round(player.x), round(player.y), round(player.z)),
				"eye" to eye?.let { listOf(round(it.x), round(it.y), round(it.z)) },
				"look" to look?.let { listOf(round(it.x), round(it.y), round(it.z)) },
				"yaw" to round(player.yRot.toDouble()),
				"pitch" to round(player.xRot.toDouble()),
				"tool" to player.mainHandItem.hoverName.string.take(64),
			),
		)
		lastState = "collecting"
	}

	fun isReady(): Boolean = model.uses >= MIN_USES

	/** Learned chance that [pos] breaks when Pickobulus hits [center]; null until enough uses are recorded. */
	fun chance(center: BlockPos, pos: BlockPos, state: BlockState, predicted: Boolean, exposed: Boolean): Double? {
		if (!isReady()) return null
		val m = model
		val overall = m.all.rate().takeIf { it > 0.0 } ?: return null
		val baseCell = m.base[(if (predicted) 2 else 0) + if (exposed) 1 else 0]
		var chance = if (baseCell.chances >= MIN_CELL_CHANCES) baseCell.rate() else return null
		val offsets = intArrayOf(pos.x - center.x, pos.y - center.y, pos.z - center.z)
		for (axis in 0..2) {
			val offset = offsets[axis]
			if (abs(offset) > CUBE_RADIUS) return 0.0
			val cell = m.axes[axis][offset + CUBE_RADIUS]
			if (cell.chances >= MIN_CELL_CHANCES) chance *= cell.rate() / overall
		}
		m.blocks[blockId(state)]?.takeIf { it.chances >= MIN_CELL_CHANCES }?.let { chance *= it.rate() / overall }
		return chance.coerceIn(0.0, 1.0)
	}

	fun statsLines(): List<String> {
		val m = model
		if (m.uses == 0) return listOf("Pickobulus: no uses recorded yet. Use Pickobulus on a mining island with the Pickobulus Helper on.")
		val precision = m.truePositives.toDouble() / m.predictedTotal.coerceAtLeast(1)
		val recall = m.truePositives.toDouble() / m.brokenTotal.coerceAtLeast(1)
		val axisNames = listOf("x", "y", "z")
		return listOf(
			"Pickobulus: ${m.uses} uses · ${"%.1f".format(m.brokenTotal.toDouble() / m.uses)} blocks broken, " +
				"${"%.1f".format(m.predictedTotal.toDouble() / m.uses)} predicted per use · learned preview ${if (isReady()) "on" else "after $MIN_USES uses"}",
			"Fixed rule: ${percent(precision)} of predicted blocks broke, it caught ${percent(recall)} of the explosion · ${m.outsideCube} broke outside 4 blocks",
			"Hit rate predicted+exposed ${percent(m.base[3].rate())} · predicted+enclosed ${percent(m.base[2].rate())} · " +
				"not predicted+exposed ${percent(m.base[1].rate())} · not predicted+enclosed ${percent(m.base[0].rate())}",
			"Reach: " + (0..2).joinToString(" · ") { axis ->
				val reached = (0 until AXIS_SIZE).filter { m.axes[axis][it].hits > 0 }.map { it - CUBE_RADIUS }
				"${axisNames[axis]} ${reached.minOrNull() ?: 0}..${reached.maxOrNull() ?: 0}"
			},
			"Log: ${outputDir.toAbsolutePath()}",
		)
	}

	fun resetModel() {
		model = Model()
		modelDirty = true
		saveModel()
	}

	fun statusLine(): String =
		"learning=${lastState}, uses=${model.uses}, ready=${isReady()}, modelLoaded=$modelLoaded, pending=${pendingUse != null}, " +
			"recentChanges=${recentChanges.size}, pendingWrites=${MiningDataWriter.pendingWrites()}, droppedWrites=${MiningDataWriter.droppedWrites}"

	fun onWorldChange() {
		reset("world changed")
		if (modelDirty) saveModel()
	}

	private fun finish(client: Minecraft, use: Use) {
		pendingUse = null
		val level = client.level ?: return
		val window = use.tick - EARLY_TICKS..use.tick + COLLECT_TICKS
		val broken = recentChanges.filter { it.tick in window && chebyshev(it.pos, use.center) <= COLLECT_RADIUS }
			.distinctBy { it.pos }
		// The world already shows the explosion, so the earliest recorded old state restores each block from before it.
		val before = HashMap<BlockPos, BlockState>()
		recentChanges.filter { it.tick >= use.tick - EARLY_TICKS }.forEach { before.putIfAbsent(it.pos, it.oldState) }
		val side = SNAPSHOT_RADIUS * 2 + 1
		val snapshot = ArrayList<BlockState>(side * side * side)
		for (dx in -SNAPSHOT_RADIUS..SNAPSHOT_RADIUS) for (dy in -SNAPSHOT_RADIUS..SNAPSHOT_RADIUS) for (dz in -SNAPSHOT_RADIUS..SNAPSHOT_RADIUS) {
			val pos = use.center.offset(dx, dy, dz)
			snapshot += before[pos] ?: level.getBlockState(pos)
		}
		fun stateAt(dx: Int, dy: Int, dz: Int): BlockState? =
			if (max(max(abs(dx), abs(dy)), abs(dz)) > SNAPSHOT_RADIUS) null
			else snapshot[((dx + SNAPSHOT_RADIUS) * side + (dy + SNAPSHOT_RADIUS)) * side + (dz + SNAPSHOT_RADIUS)]

		val burstTick = burstTick(broken.map { it.tick - use.tick })
		val brokenOffsets = broken.filter { burstTick != null && it.tick - use.tick in burstTick - 1..burstTick + BURST_TICKS }
			.map { Triple(it.pos.x - use.center.x, it.pos.y - use.center.y, it.pos.z - use.center.z) }.toSet()
		val predictedOffsets = use.predicted.map { Triple(it.x - use.center.x, it.y - use.center.y, it.z - use.center.z) }.toSet()
		if (burstTick != null) learn(model, brokenOffsets, predictedOffsets, ::stateAt)
		modelDirty = true
		record(use, broken, predictedOffsets, snapshot, burstTick)
		lastState = "recorded: ${brokenOffsets.size} in the explosion (Hypixel: ${use.reported ?: "?"}), ${predictedOffsets.size} predicted"
	}

	/** The first tick (relative to the use) in which at least [MIN_BURST_BLOCKS] blocks broke: the explosion. */
	private fun burstTick(ticks: List<Long>): Long? =
		ticks.groupingBy { it }.eachCount().filter { it.value >= MIN_BURST_BLOCKS }.keys.minOrNull()

	private fun learn(m: Model, broken: Set<Triple<Int, Int, Int>>, predicted: Set<Triple<Int, Int, Int>>, stateAt: (Int, Int, Int) -> BlockState?) {
		m.uses++
		m.predictedTotal += predicted.size
		m.brokenTotal += broken.size
		m.truePositives += predicted.count { it in broken }
		m.outsideCube += broken.count { (x, y, z) -> max(max(abs(x), abs(y)), abs(z)) > CUBE_RADIUS }
		for (dx in -CUBE_RADIUS..CUBE_RADIUS) for (dy in -CUBE_RADIUS..CUBE_RADIUS) for (dz in -CUBE_RADIUS..CUBE_RADIUS) {
			val state = stateAt(dx, dy, dz) ?: continue
			if (!isMineable(state)) continue
			val offset = Triple(dx, dy, dz)
			val hit = offset in broken
			val exposed = FACES.any { (fx, fy, fz) -> stateAt(dx + fx, dy + fy, dz + fz)?.let(::isOpen) == true }
			fun count(rate: Rate) {
				rate.chances++
				if (hit) rate.hits++
			}
			count(m.all)
			count(m.base[(if (offset in predicted) 2 else 0) + if (exposed) 1 else 0])
			count(m.axes[0][dx + CUBE_RADIUS])
			count(m.axes[1][dy + CUBE_RADIUS])
			count(m.axes[2][dz + CUBE_RADIUS])
			count(m.blocks.getOrPut(blockId(state), ::Rate))
		}
	}

	/** Replays every logged use into a fresh model on the writer thread, then saves it. */
	private fun rebuildFromLogs() {
		lastState = "rebuilding model from logs"
		MiningDataWriter.compute(
			task = {
				val rebuilt = Model()
				MiningDataWriter.readLinesBlocking(outputDir, "pickobulus", MAX_REPLAY_LINES).forEach { line ->
					runCatching { replay(rebuilt, JsonParser.parseString(line).asJsonObject) }
				}
				rebuilt
			},
			onDone = { rebuilt ->
				if (rebuilt != null && model.uses == 0) {
					model = rebuilt
					modelDirty = true
					saveModel()
				}
				modelLoaded = true
				lastState = "rebuilt from ${rebuilt?.uses ?: 0} logged uses"
			},
		)
	}

	private fun replay(into: Model, json: JsonObject) {
		val radius = json.get("neighbourhoodRadius").asInt
		val side = radius * 2 + 1
		val palette = json.getAsJsonArray("palette").map { id ->
			BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(id.asString)).defaultBlockState()
		}
		val cells = json.getAsJsonArray("neighbourhood").map { palette[it.asInt] }
		if (cells.size != side * side * side) return
		fun stateAt(dx: Int, dy: Int, dz: Int): BlockState? =
			if (max(max(abs(dx), abs(dy)), abs(dz)) > radius) null else cells[((dx + radius) * side + (dy + radius)) * side + (dz + radius)]
		val broken = json.getAsJsonArray("broken").map { it.asJsonArray }
		val burst = burstTick(broken.map { it[5].asLong }) ?: return
		val brokenOffsets = broken.filter { it[5].asLong in burst - 1..burst + BURST_TICKS }
			.map { Triple(it[0].asInt, it[1].asInt, it[2].asInt) }.toSet()
		val predicted = json.getAsJsonArray("predicted").map { it.asJsonArray }.map { Triple(it[0].asInt, it[1].asInt, it[2].asInt) }.toSet()
		learn(into, brokenOffsets, predicted, ::stateAt)
	}

	private fun record(use: Use, broken: List<Change>, predicted: Set<Triple<Int, Int, Int>>, snapshot: List<BlockState>, burstTick: Long?) {
		val palette = ArrayList<String>()
		val paletteIndex = HashMap<String, Int>()
		val line = linkedMapOf<String, Any?>(
			"t" to Instant.now().toString(),
			"center" to listOf(use.center.x, use.center.y, use.center.z),
			"centerBlock" to blockId(snapshot[snapshot.size / 2]),
			"playerMinedDuringWindow" to use.playerMined,
			"reportedDestroyed" to use.reported,
			"burstTick" to burstTick,
			"predicted" to predicted.map { listOf(it.first, it.second, it.third) },
			"broken" to broken.map {
				listOf(it.pos.x - use.center.x, it.pos.y - use.center.y, it.pos.z - use.center.z, blockId(it.oldState), blockId(it.newState), it.tick - use.tick)
			},
		)
		line.putAll(use.context)
		line["neighbourhoodRadius"] = SNAPSHOT_RADIUS
		line["neighbourhood"] = snapshot.map { state -> paletteIndex.getOrPut(blockId(state)) { palette += blockId(state); palette.lastIndex } }
		line["palette"] = palette
		MiningDataWriter.appendLine(outputDir, "pickobulus", line)
	}

	private fun saveModel() {
		modelDirty = false
		val m = model
		fun pair(rate: Rate) = listOf(rate.chances, rate.hits)
		MiningDataWriter.writeJson(
			modelPath,
			linkedMapOf(
				"schemaVersion" to MODEL_SCHEMA,
				"uses" to m.uses,
				"predictedTotal" to m.predictedTotal,
				"brokenTotal" to m.brokenTotal,
				"truePositives" to m.truePositives,
				"outsideCube" to m.outsideCube,
				"all" to pair(m.all),
				"base" to m.base.map(::pair),
				"axes" to m.axes.map { axis -> axis.map(::pair) },
				"blocks" to m.blocks.mapValues { pair(it.value) },
			),
		)
	}

	private fun readModel(text: String): Model? {
		val json = JsonParser.parseString(text).asJsonObject
		if (json.get("schemaVersion")?.asInt != MODEL_SCHEMA) return null
		fun read(element: com.google.gson.JsonElement?, into: Rate) {
			val values = element?.asJsonArray?.map { it.asInt } ?: return
			if (values.size != 2 || values.any { it < 0 }) return
			into.chances = values[0]
			into.hits = values[1].coerceAtMost(values[0])
		}
		return Model().apply {
			uses = json.get("uses")?.asInt?.coerceAtLeast(0) ?: 0
			predictedTotal = json.get("predictedTotal")?.asInt?.coerceAtLeast(0) ?: 0
			brokenTotal = json.get("brokenTotal")?.asInt?.coerceAtLeast(0) ?: 0
			truePositives = json.get("truePositives")?.asInt?.coerceAtLeast(0) ?: 0
			outsideCube = json.get("outsideCube")?.asInt?.coerceAtLeast(0) ?: 0
			read(json.get("all"), all)
			json.getAsJsonArray("base")?.forEachIndexed { index, element -> if (index < base.size) read(element, base[index]) }
			json.getAsJsonArray("axes")?.forEachIndexed { axis, cells ->
				if (axis < axes.size) cells.asJsonArray.forEachIndexed { index, element -> if (index < AXIS_SIZE) read(element, axes[axis][index]) }
			}
			json.getAsJsonObject("blocks")?.entrySet()?.forEach { (name, element) -> read(element, blocks.getOrPut(name.take(64), ::Rate)) }
		}
	}

	private fun reset(reason: String) {
		active = false
		recentChanges.clear()
		pendingUse = null
		lastState = reason
	}

	private fun isOpen(state: BlockState): Boolean = state.isAir || state.`is`(Blocks.BEDROCK)

	private fun isMineable(state: BlockState): Boolean = !state.isAir && !state.`is`(Blocks.BEDROCK) && state.fluidState.isEmpty

	private fun blockId(state: BlockState): String = BuiltInRegistries.BLOCK.getKey(state.block).toString().removePrefix("minecraft:")

	private fun chebyshev(a: BlockPos, b: BlockPos): Int = max(max(abs(a.x - b.x), abs(a.y - b.y)), abs(a.z - b.z))

	private fun percent(rate: Double): String = "${(rate * 100).toInt()}%"

	private fun round(value: Double): Double = Math.round(value * 100.0) / 100.0

	// Schema 1 also learned from the player's own mining after the explosion.
	private const val MODEL_SCHEMA = 2
	private const val MIN_BURST_BLOCKS = 3
	private const val BURST_TICKS = 2L
	private const val MAX_REPLAY_LINES = 20_000
	private const val MAX_MESSAGE_LENGTH = 256
	private val DESTROYED_PATTERN = Regex("""Your Pickobulus destroyed (\d+) blocks?!""")
	private const val CUBE_RADIUS = 4
	private const val AXIS_SIZE = CUBE_RADIUS * 2 + 1
	private const val SNAPSHOT_RADIUS = 5
	private const val COLLECT_RADIUS = 6
	private const val WATCH_RADIUS = 24
	private const val EARLY_TICKS = 2L
	private const val COLLECT_TICKS = 60L
	private const val CHANGE_TTL_TICKS = 100L
	private const val MAX_RECENT_CHANGES = 4096
	private const val MIN_USES = 5
	private const val MIN_CELL_CHANCES = 20
	private const val MODEL_SAVE_INTERVAL_TICKS = 600L
	private val FACES = listOf(Triple(1, 0, 0), Triple(-1, 0, 0), Triple(0, 1, 0), Triple(0, -1, 0), Triple(0, 0, 1), Triple(0, 0, -1))
}
