package de.xclipsen.ircbridge

import com.google.gson.Gson
import com.google.gson.JsonParser
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max

/**
 * Studies Hypixel's Mining Spread on the mining islands. Hypixel does not document which neighbours a spread breaks, so
 * every block the player mines is matched with the other blocks that break around it within a few ticks. Each break is
 * written as one JSON line for offline analysis and feeds a small model of the observed rule: a spread only takes blocks
 * of the mined ore family that touch air or bedrock on a side other than the mined block, picked evenly among the 26
 * surrounding blocks and reaching further out only when too few are left. The preview applies that rule to the block
 * under the crosshair.
 *
 * Purely observes block updates the server already sends; nothing is sent to the server.
 */
object MiningSpreadFeature {
	private val LOGGER = LoggerFactory.getLogger("XclipsenMiningSpread")
	private val GSON = Gson()
	private val outputDir: Path = FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve("mining-spread")
	private val modelPath: Path = outputDir.resolve("model.json")
	private val writer: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
		Thread(runnable, "xclipsen-mining-spread-writer").apply { isDaemon = true }
	}
	private val pendingWrites = AtomicInteger()

	private class Change(val pos: BlockPos, val oldState: BlockState, val newState: BlockState, val tick: Long) {
		var claimed = false
	}

	private class PendingBreak(
		val anchor: BlockPos,
		val oldState: BlockState,
		val newState: BlockState,
		val tick: Long,
		val context: Map<String, Any?>,
	)

	/**
	 * Hit counts per neighbour offset. "same" counts eligible neighbours (mined family, touching air or bedrock), "other"
	 * counts same-family neighbours enclosed on every side, which the rule says are never taken.
	 */
	private class OffsetStats {
		var sameChances = 0
		var sameHits = 0
		var otherChances = 0
		var otherHits = 0
	}

	private class Model {
		val offsets = HashMap<Int, OffsetStats>()
		var breaks = 0
		var extraBlocks = 0
		var ambiguousBreaks = 0
		var outsideHits = 0
		var chainedHits = 0
		val countHistogram = IntArray(HISTOGRAM_SIZE)
		val ringHits = IntArray(4)
		/** Breaks and extra blocks per mined block family, so conditional bonuses such as Mole on Hard Stone show up. */
		val families = HashMap<String, IntArray>()
		/** The Mining Spread last read from the SkyBlock stats menu, or null before the menu was opened. */
		var menuSpread: Double? = null
		/** Spread blocks within two blocks that matched the eligibility rule, and those that broke it. */
		var ruleHits = 0
		var ruleMisses = 0
	}

	private var model = Model()
	private var modelLoaded = false
	private var modelDirty = false
	private var tick = 0L
	private var active = false
	private var island: IslandType? = null
	private var targetPos: BlockPos? = null
	private var targetTick = 0L
	private var targetSinceTick = 0L
	private val recentAnchors = ArrayDeque<Pair<BlockPos, Long>>()
	private var skippedBreaks = 0
	private var pausedUntilTick = 0L
	private val recentChanges = ArrayDeque<Change>()
	private val pendingBreaks = ArrayList<PendingBreak>()
	private var lastSpread: Pair<BlockPos, List<BlockPos>>? = null
	private var lastSpreadTick = 0L
	private val preview = ArrayList<Pair<BlockPos, Double>>()
	private var sessionBreaks = 0
	private var droppedWrites = 0
	private var lastState = "idle"

	fun initialize() {
		writer.execute {
			val loaded = runCatching { if (Files.exists(modelPath)) readModel(Files.readString(modelPath, StandardCharsets.UTF_8)) else null }
				.onFailure { LOGGER.warn("Could not read the Mining Spread model", it) }
				.getOrNull()
			Minecraft.getInstance().execute {
				if (loaded != null && model.breaks == 0) model = loaded
				modelLoaded = true
			}
		}
	}

	fun onTick(client: Minecraft) {
		tick++
		val config = XclipsenIrcBridgeClient.instance?.config()
		island = if (config?.miningSpreadModuleEnabled == true && LocationTracker.isOnHypixelSkyBlock) PickobulusHelperFeature.resolveMiningIsland() else null
		val player = client.player
		if (island == null || player == null || client.level == null) {
			if (active) clearRuntime("inactive")
			return
		}
		active = true
		val hit = client.hitResult
		if (client.options.keyAttack.isDown && hit is BlockHitResult && hit.type == HitResult.Type.BLOCK) {
			if (hit.blockPos != targetPos || tick - targetTick > 1) targetSinceTick = tick
			targetPos = hit.blockPos.immutable()
			targetTick = tick
		}
		if (tick % MENU_SCAN_INTERVAL_TICKS == 0L) readSpreadFromMenu(client)
		finishPendingBreaks(client)
		pruneChanges()
		if (lastSpread != null && tick - lastSpreadTick > LAST_SPREAD_VISIBLE_TICKS) lastSpread = null
		if (tick % PREVIEW_INTERVAL_TICKS == 0L) updatePreview(client, config!!)
		if (modelDirty && tick % MODEL_SAVE_INTERVAL_TICKS == 0L) saveModel()
	}

	/** Called for every client-side block change; stays cheap unless a mined block is being watched. */
	fun onBlockStateChanged(pos: BlockPos, oldState: BlockState, newState: BlockState) {
		if (!active || tick < pausedUntilTick) return
		val target = targetPos ?: return
		if (chebyshev(pos, target) > SPREAD_RADIUS + 1 && pendingBreaks.none { chebyshev(pos, it.anchor) <= SPREAD_RADIUS }) return
		if (!isMined(oldState, newState)) return
		val immutable = pos.immutable()
		if (recentChanges.size >= MAX_RECENT_CHANGES) recentChanges.removeFirst()
		recentChanges.addLast(Change(immutable, oldState, newState, tick))
		if (immutable == target && tick - targetTick <= TARGET_GRACE_TICKS) {
			// A block the crosshair only just moved onto, next to a break still collecting its spread, most likely broke by
			// that spread; counting it as a new break would put its neighbours into both events.
			if (tick - targetSinceTick < MIN_TARGET_TICKS || pendingBreaks.any { chebyshev(it.anchor, immutable) <= SPREAD_RADIUS }) {
				skippedBreaks++
				return
			}
			val player = Minecraft.getInstance().player ?: return
			pendingBreaks += PendingBreak(
				anchor = immutable,
				oldState = oldState,
				newState = newState,
				tick = tick,
				context = linkedMapOf(
					"island" to island?.name,
					"area" to LocationTracker.currentArea,
					"zone" to LocationTracker.currentZone,
					"player" to listOf(round(player.x), round(player.y), round(player.z)),
					"yaw" to round(player.yRot.toDouble()),
					"pitch" to round(player.xRot.toDouble()),
					"feet" to player.blockPosition().below().let { listOf(it.x - immutable.x, it.y - immutable.y, it.z - immutable.z) },
					"tool" to player.mainHandItem.hoverName.string.take(64),
				),
			)
		}
	}

	fun render(context: LevelRenderContext) {
		if (!active) return
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		val spread = lastSpread?.takeIf { config.miningSpreadShowLastEnabled }
		val shownPreview = preview.takeIf { config.miningSpreadPreviewEnabled }.orEmpty()
		if (spread == null && shownPreview.isEmpty()) return
		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		val consumers = context.bufferSource()
		// The marked blocks sit inside the wall around the mined block, so they are drawn through it like Custom ESP boxes.
		val layer = XclipsenRenderLayers.getXrayLine(LINE_WIDTH.toDouble())
		val fillLayer = XclipsenRenderLayers.getXrayFill()
		val fillConsumer = consumers.getBuffer(fillLayer)
		val consumer = consumers.getBuffer(layer)
		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		for ((pos, chance) in shownPreview) {
			val color = ClientColor.mix(PREVIEW_LOW_COLOR, PREVIEW_HIGH_COLOR, chance)
			val channels = ClientColor.rgbFloatChannels(color)
			val box = AABB(pos).inflate(PREVIEW_INFLATE)
			XclipsenWorldRenderUtils.drawFilledBox(
				matrices.last(), fillConsumer, box.minX.toFloat(), box.minY.toFloat(), box.minZ.toFloat(), box.maxX.toFloat(), box.maxY.toFloat(), box.maxZ.toFloat(),
				channels.red, channels.green, channels.blue, (PREVIEW_FILL_MIN_ALPHA + (PREVIEW_FILL_MAX_ALPHA - PREVIEW_FILL_MIN_ALPHA) * chance).toFloat(),
			)
			XclipsenWorldRenderUtils.drawBox(
				matrices.last(), consumer, box, channels.red, channels.green, channels.blue,
				(0.5 + chance * 0.5).toFloat().coerceAtMost(1.0f), LINE_WIDTH,
			)
		}
		spread?.let { (anchor, blocks) ->
			val anchorChannels = ClientColor.rgbFloatChannels(LAST_ANCHOR_COLOR)
			XclipsenWorldRenderUtils.drawBox(matrices.last(), consumer, AABB(anchor).inflate(SPREAD_INFLATE), anchorChannels.red, anchorChannels.green, anchorChannels.blue, 1.0f, LINE_WIDTH)
			val spreadChannels = ClientColor.rgbFloatChannels(LAST_SPREAD_COLOR)
			for (pos in blocks) {
				XclipsenWorldRenderUtils.drawBox(matrices.last(), consumer, AABB(pos).inflate(SPREAD_INFLATE), spreadChannels.red, spreadChannels.green, spreadChannels.blue, 1.0f, LINE_WIDTH)
			}
		}
		consumers.endBatch(fillLayer)
		consumers.endBatch(layer)
		matrices.popPose()
	}

	/** Pickaxe abilities such as Pickobulus break many blocks at once; those breaks are not Mining Spread. */
	fun onAbilityUsed() {
		pausedUntilTick = tick + ABILITY_PAUSE_TICKS
		pendingBreaks.clear()
		recentChanges.clear()
		lastState = "paused: pickaxe ability"
	}

	fun onWorldChange() {
		clearRuntime("world changed")
		if (modelDirty) saveModel()
	}

	fun statsLines(): List<String> {
		val m = model
		if (m.breaks == 0) return listOf("Mining Spread: no breaks recorded yet. Mine on a mining island with the module on.")
		val hits = m.extraBlocks.coerceAtLeast(1)
		val average = m.extraBlocks.toDouble() / m.breaks
		val histogram = m.countHistogram.withIndex().filter { it.value > 0 }
			.joinToString(" ") { (count, times) -> "${if (count == HISTOGRAM_SIZE - 1) "$count+" else "$count"}:$times" }
		return listOf(
			"Mining Spread: ${m.breaks} breaks · ${"%.2f".format(average)} extra blocks each (≈ ${(average * 100).toInt()} Mining Spread) · ${m.ambiguousBreaks} overlapping",
			"Where: face ${percent(m.ringHits[1], hits)} · edge ${percent(m.ringHits[2], hits)} · corner ${percent(m.ringHits[3], hits)} · " +
				"further ${percent(m.outsideHits, hits)} · next to another spread block only ${percent(m.chainedHits, hits)}",
			"Rule (same family, touching air or bedrock): ${m.ruleHits} spread blocks matched, ${m.ruleMisses} did not · blocks per break $histogram",
			"Eligible neighbours taken: ${percent(m.offsets.values.sumOf { it.sameHits }, m.offsets.values.sumOf { it.sameChances }.coerceAtLeast(1))} · " +
				"enclosed same-family neighbours taken: ${m.offsets.values.sumOf { it.otherHits }} of ${m.offsets.values.sumOf { it.otherChances }}",
			"Per family: " + m.families.entries.sortedByDescending { it.value[0] }.take(6)
				.joinToString(" · ") { (name, values) -> "$name ${values[0]}× ${"%.2f".format(values[1].toDouble() / values[0].coerceAtLeast(1))}" } +
				" · stats menu: ${m.menuSpread?.let { "%.0f".format(it) } ?: "not read yet (open /sbmenu → Stats)"}",
			"Most taken eligible offsets: " + m.offsets.entries
				.filter { (_, stats) -> stats.sameChances >= MIN_CHANCES }
				.map { (key, stats) -> key to stats.sameHits.toDouble() / stats.sameChances }
				.sortedByDescending { it.second }
				.take(6)
				.joinToString(" ") { (key, rate) -> "${offsetLabel(key)}=${percent(rate)}" },
			"Log: ${outputDir.toAbsolutePath()}",
		)
	}

	fun resetModel() {
		model = Model()
		modelDirty = true
		preview.clear()
		saveModel()
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config()
		return "enabled=${config?.miningSpreadModuleEnabled == true}, record=${config?.miningSpreadRecordEnabled == true}, " +
			"showLast=${config?.miningSpreadShowLastEnabled == true}, preview=${config?.miningSpreadPreviewEnabled == true}, " +
			"island=${LocationTracker.currentIsland}, resolved=$island, active=$active, target=${targetPos?.toShortString() ?: "none"}, " +
			"pendingBreaks=${pendingBreaks.size}, recentChanges=${recentChanges.size}, sessionBreaks=$sessionBreaks, skippedBreaks=$skippedBreaks, " +
			"modelBreaks=${model.breaks}, modelLoaded=$modelLoaded, previewBlocks=${preview.size}, " +
			"pendingWrites=${pendingWrites.get()}, droppedWrites=$droppedWrites, state=$lastState, packets=none"
	}

	private fun finishPendingBreaks(client: Minecraft) {
		if (pendingBreaks.isEmpty()) return
		val due = pendingBreaks.filter { tick - it.tick >= WINDOW_TICKS }
		if (due.isEmpty()) return
		pendingBreaks.removeAll(due.toSet())
		val level = client.level ?: return
		for (event in due) {
			val window = event.tick - 1..event.tick + WINDOW_TICKS
			val otherAnchors = (due.filter { it !== event }.map { it.anchor to it.tick } + pendingBreaks.map { it.anchor to it.tick } + recentAnchors)
				.filter { (_, otherTick) -> abs(otherTick - event.tick) <= WINDOW_TICKS + 1 }
				.map { it.first }
			// Every broken neighbour goes to the closest break; one exactly between two breaks makes this break ambiguous.
			var ambiguous = false
			val spread = recentChanges.filter { change ->
				if (change.claimed || change.tick !in window || change.pos == event.anchor) return@filter false
				val distance = chebyshev(change.pos, event.anchor)
				if (distance > SPREAD_RADIUS) return@filter false
				val nearestOther = otherAnchors.minOfOrNull { chebyshev(change.pos, it) } ?: Int.MAX_VALUE
				if (nearestOther == distance) ambiguous = true
				distance < nearestOther
			}
			spread.forEach { it.claimed = true }
			recentChanges.firstOrNull { it.pos == event.anchor && it.tick == event.tick }?.claimed = true
			recentAnchors.addLast(event.anchor to event.tick)
			while (recentAnchors.size > MAX_RECENT_ANCHORS) recentAnchors.removeFirst()
			// The world already shows the broken neighbours, so their earliest recorded old state restores the scene before the break.
			val before = HashMap<BlockPos, BlockState>()
			recentChanges.filter { it.tick >= event.tick - 1 }.forEach { before.putIfAbsent(it.pos, it.oldState) }
			before[event.anchor] = event.oldState
			val neighbourhood = ArrayList<BlockState>(NEIGHBOURHOOD_SIZE)
			for (dx in -MODEL_RADIUS..MODEL_RADIUS) for (dy in -MODEL_RADIUS..MODEL_RADIUS) for (dz in -MODEL_RADIUS..MODEL_RADIUS) {
				val pos = event.anchor.offset(dx, dy, dz)
				neighbourhood += before[pos] ?: level.getBlockState(pos)
			}
			sessionBreaks++
			lastSpread = event.anchor to spread.map(Change::pos)
			lastSpreadTick = tick
			lastState = "break:${spread.size}${if (ambiguous) ":ambiguous" else ""}"
			learn(event, spread, neighbourhood, ambiguous)
			if (XclipsenIrcBridgeClient.instance?.config()?.miningSpreadRecordEnabled == true) record(event, spread, neighbourhood, ambiguous)
		}
	}

	private fun learn(event: PendingBreak, spread: List<Change>, neighbourhood: List<BlockState>, ambiguous: Boolean) {
		val m = model
		if (ambiguous) {
			m.ambiguousBreaks++
			modelDirty = true
			return
		}
		m.breaks++
		m.extraBlocks += spread.size
		m.countHistogram[spread.size.coerceAtMost(HISTOGRAM_SIZE - 1)]++
		m.families.getOrPut(family(event.oldState)) { IntArray(2) }.let {
			it[0]++
			it[1] += spread.size
		}
		val hitOffsets = spread.map { offsetKey(it.pos.x - event.anchor.x, it.pos.y - event.anchor.y, it.pos.z - event.anchor.z) }.toSet()
		for (change in spread) {
			val dx = change.pos.x - event.anchor.x
			val dy = change.pos.y - event.anchor.y
			val dz = change.pos.z - event.anchor.z
			val ring = abs(dx).coerceAtMost(1) + abs(dy).coerceAtMost(1) + abs(dz).coerceAtMost(1)
			if (max(max(abs(dx), abs(dy)), abs(dz)) > 1) m.outsideHits++ else m.ringHits[ring]++
			val touchesAnchor = max(max(abs(dx), abs(dy)), abs(dz)) <= 1
			val touchesSpread = spread.any { it !== change && chebyshev(it.pos, change.pos) <= 1 }
			if (!touchesAnchor && touchesSpread) m.chainedHits++
		}
		val minedFamily = family(event.oldState)
		fun stateAt(dx: Int, dy: Int, dz: Int): BlockState? =
			if (max(max(abs(dx), abs(dy)), abs(dz)) > MODEL_RADIUS) null
			else neighbourhood[((dx + MODEL_RADIUS) * MODEL_SIDE + (dy + MODEL_RADIUS)) * MODEL_SIDE + (dz + MODEL_RADIUS)]
		for (dx in -MODEL_RADIUS..MODEL_RADIUS) for (dy in -MODEL_RADIUS..MODEL_RADIUS) for (dz in -MODEL_RADIUS..MODEL_RADIUS) {
			val state = stateAt(dx, dy, dz) ?: continue
			if ((dx == 0 && dy == 0 && dz == 0) || !isMineable(state) || family(state) != minedFamily) continue
			val eligible = FACES.any { (fx, fy, fz) ->
				val nx = dx + fx
				val ny = dy + fy
				val nz = dz + fz
				!(nx == 0 && ny == 0 && nz == 0) && stateAt(nx, ny, nz)?.let(::isOpen) == true
			}
			val key = offsetKey(dx, dy, dz)
			val hit = key in hitOffsets
			val stats = m.offsets.getOrPut(key, ::OffsetStats)
			if (eligible) {
				stats.sameChances++
				if (hit) stats.sameHits++
			} else {
				stats.otherChances++
				if (hit) stats.otherHits++
			}
		}
		for (change in spread) {
			val dx = change.pos.x - event.anchor.x
			val dy = change.pos.y - event.anchor.y
			val dz = change.pos.z - event.anchor.z
			val state = stateAt(dx, dy, dz) ?: continue
			val exposed = FACES.any { (fx, fy, fz) ->
				!(dx + fx == 0 && dy + fy == 0 && dz + fz == 0) && stateAt(dx + fx, dy + fy, dz + fz)?.let(::isOpen) == true
			}
			if (family(state) == minedFamily && exposed) m.ruleHits++ else m.ruleMisses++
		}
		modelDirty = true
	}

	private fun record(event: PendingBreak, spread: List<Change>, neighbourhood: List<BlockState>, ambiguous: Boolean) {
		val palette = ArrayList<String>()
		val paletteIndex = HashMap<String, Int>()
		fun id(state: BlockState): Int {
			val key = blockId(state)
			return paletteIndex.getOrPut(key) { palette += key; palette.lastIndex }
		}
		val line = linkedMapOf<String, Any?>(
			"t" to Instant.now().toString(),
			"anchor" to listOf(event.anchor.x, event.anchor.y, event.anchor.z),
			"mined" to blockId(event.oldState),
			"family" to family(event.oldState),
			"menuSpread" to model.menuSpread,
			"minedTo" to blockId(event.newState),
			"spreadCount" to spread.size,
			"spread" to spread.map {
				listOf(it.pos.x - event.anchor.x, it.pos.y - event.anchor.y, it.pos.z - event.anchor.z, blockId(it.oldState), blockId(it.newState), it.tick - event.tick)
			},
			"ambiguous" to ambiguous,
		)
		line.putAll(event.context)
		line["neighbourhoodRadius"] = MODEL_RADIUS
		line["neighbourhood"] = neighbourhood.map(::id)
		line["palette"] = palette
		val json = GSON.toJson(line) + "\n"
		if (pendingWrites.get() >= MAX_PENDING_WRITES) {
			droppedWrites++
			return
		}
		pendingWrites.incrementAndGet()
		val file = outputDir.resolve("spread-${LocalDate.now()}.jsonl")
		writer.execute {
			try {
				Files.createDirectories(outputDir)
				Files.writeString(file, json, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
			} catch (exception: Exception) {
				LOGGER.warn("Could not append a Mining Spread record", exception)
			} finally {
				pendingWrites.decrementAndGet()
			}
		}
	}

	/**
	 * Highlights the neighbours of the looked-at block that a spread can take: blocks of its ore family touching air or
	 * bedrock on a side other than the looked-at block. On recorded data, splitting the expected extra blocks evenly over
	 * those neighbours predicted the real hit rates closely; weighting by offset, height or block type did not improve it.
	 * Whatever the first ring cannot take spills over to the next one.
	 */
	private fun updatePreview(client: Minecraft, config: BridgeConfig) {
		preview.clear()
		if (!config.miningSpreadPreviewEnabled) return
		val level = client.level ?: return
		val player = client.player ?: return
		val hit = client.hitResult as? BlockHitResult ?: return
		if (hit.type != HitResult.Type.BLOCK) return
		val origin = hit.blockPos
		val mined = level.getBlockState(origin)
		if (!isMineable(mined)) return
		val minedFamily = family(mined)
		val expected = expectedExtraBlocks(minedFamily) ?: return
		val feet = player.blockPosition().below()
		var remaining = expected
		for (ring in 1..MODEL_RADIUS) {
			if (remaining <= 0.0) break
			val candidates = ArrayList<BlockPos>()
			for (dx in -ring..ring) for (dy in -ring..ring) for (dz in -ring..ring) {
				if (max(max(abs(dx), abs(dy)), abs(dz)) != ring) continue
				val pos = origin.offset(dx, dy, dz)
				// Hypixel never spreads into the block under the player's feet unless the player looks down.
				if (pos == feet && player.xRot <= 0.0f) continue
				val state = level.getBlockState(pos)
				if (!isMineable(state) || family(state) != minedFamily) continue
				val exposed = FACES.any { (fx, fy, fz) ->
					val side = pos.offset(fx, fy, fz)
					side != origin && isOpen(level.getBlockState(side))
				}
				if (exposed) candidates += pos.immutable()
			}
			if (candidates.isEmpty()) continue
			val chance = (remaining / candidates.size).coerceAtMost(1.0)
			if (chance >= MIN_PREVIEW_CHANCE) candidates.forEach { preview += it to chance }
			remaining -= candidates.size
		}
	}

	/**
	 * The stats menu shows the base Mining Spread; bonuses that only apply to some blocks, such as Mole on Hard Stone, only
	 * show in what was measured. Measured averages run a little low because some breaks have too few neighbours to take,
	 * so the larger of the two wins.
	 */
	private fun expectedExtraBlocks(family: String): Double? {
		val measured = model.families[family]?.takeIf { it[0] >= MIN_FAMILY_BREAKS }?.let { it[1].toDouble() / it[0] }
		val menu = model.menuSpread?.let { it / 100.0 }
		return listOfNotNull(measured, menu).maxOrNull()
	}

	/** Reads "Mining Spread 259" from the Mining Stats item of the SkyBlock stats menu the player opened. */
	private fun readSpreadFromMenu(client: Minecraft) {
		val screen = client.screen as? AbstractContainerScreen<*> ?: return
		for (slot in screen.menu.slots) {
			val lore = slot.item.get(DataComponents.LORE)?.lines() ?: continue
			for (line in lore) {
				val match = MENU_SPREAD_PATTERN.matchEntire(line.string) ?: continue
				val value = match.groupValues[1].replace(",", "").toDoubleOrNull()?.takeIf { it in 0.0..MAX_MINING_SPREAD } ?: continue
				if (value != model.menuSpread) {
					model.menuSpread = value
					modelDirty = true
				}
				return
			}
		}
	}

	private fun saveModel() {
		modelDirty = false
		val m = model
		val json = GSON.toJson(
			linkedMapOf(
				"schemaVersion" to MODEL_SCHEMA,
				"menuSpread" to m.menuSpread,
				"families" to m.families.mapValues { it.value.toList() },
				"breaks" to m.breaks,
				"extraBlocks" to m.extraBlocks,
				"ambiguousBreaks" to m.ambiguousBreaks,
				"outsideHits" to m.outsideHits,
				"chainedHits" to m.chainedHits,
				"ruleHits" to m.ruleHits,
				"ruleMisses" to m.ruleMisses,
				"countHistogram" to m.countHistogram.toList(),
				"ringHits" to m.ringHits.toList(),
				"offsets" to m.offsets.map { (key, stats) ->
					listOf(key, stats.sameChances, stats.sameHits, stats.otherChances, stats.otherHits)
				},
			),
		)
		writer.execute {
			try {
				Files.createDirectories(outputDir)
				val temporary = modelPath.resolveSibling(".model.json.tmp")
				Files.writeString(temporary, json, StandardCharsets.UTF_8)
				Files.move(temporary, modelPath, StandardCopyOption.REPLACE_EXISTING)
			} catch (exception: Exception) {
				LOGGER.warn("Could not save the Mining Spread model", exception)
			}
		}
	}

	private fun readModel(text: String): Model {
		val json = JsonParser.parseString(text).asJsonObject
		// Version 1 split hits by exact block instead of family; its counts cannot be converted, the JSONL logs still can.
		// Version 2 counted every same-family neighbour per offset; its break counts stay, its offsets are relearned.
		val schema = json.get("schemaVersion")?.asInt
		if (schema != MODEL_SCHEMA && schema != 2) return Model()
		return Model().apply {
			menuSpread = json.get("menuSpread")?.takeUnless { it.isJsonNull }?.asDouble?.takeIf { it in 0.0..MAX_MINING_SPREAD }
			json.getAsJsonObject("families")?.entrySet()?.forEach { (name, value) ->
				val values = value.asJsonArray.map { it.asInt }
				if (values.size == 2 && values.all { it >= 0 }) families[name.take(64)] = intArrayOf(values[0], values[1])
			}
			breaks = json.get("breaks")?.asInt?.coerceAtLeast(0) ?: 0
			extraBlocks = json.get("extraBlocks")?.asInt?.coerceAtLeast(0) ?: 0
			ambiguousBreaks = json.get("ambiguousBreaks")?.asInt?.coerceAtLeast(0) ?: 0
			outsideHits = json.get("outsideHits")?.asInt?.coerceAtLeast(0) ?: 0
			chainedHits = json.get("chainedHits")?.asInt?.coerceAtLeast(0) ?: 0
			json.getAsJsonArray("countHistogram")?.forEachIndexed { index, value -> if (index < HISTOGRAM_SIZE) countHistogram[index] = value.asInt.coerceAtLeast(0) }
			json.getAsJsonArray("ringHits")?.forEachIndexed { index, value -> if (index < ringHits.size) ringHits[index] = value.asInt.coerceAtLeast(0) }
			ruleHits = json.get("ruleHits")?.asInt?.coerceAtLeast(0) ?: 0
			ruleMisses = json.get("ruleMisses")?.asInt?.coerceAtLeast(0) ?: 0
			if (schema == MODEL_SCHEMA) json.getAsJsonArray("offsets")?.forEach { entry ->
				val values = entry.asJsonArray.map { it.asInt }
				if (values.size != 5 || values.drop(1).any { it < 0 }) return@forEach
				offsets[values[0]] = OffsetStats().also {
					it.sameChances = values[1]
					it.sameHits = values[2].coerceAtMost(values[1])
					it.otherChances = values[3]
					it.otherHits = values[4].coerceAtMost(values[3])
				}
			}
		}
	}

	private fun clearRuntime(reason: String) {
		active = false
		targetPos = null
		recentChanges.clear()
		recentAnchors.clear()
		pendingBreaks.clear()
		preview.clear()
		lastSpread = null
		lastState = reason
	}

	private fun pruneChanges() {
		while (recentChanges.isNotEmpty() && tick - recentChanges.first().tick > CHANGE_TTL_TICKS) recentChanges.removeFirst()
	}

	/** Hypixel turns mined blocks into air or bedrock until they regenerate; anything else is a regular block update. */
	private fun isMined(oldState: BlockState, newState: BlockState): Boolean =
		isMineable(oldState) && (newState.isAir || newState.`is`(Blocks.BEDROCK))

	/** Air or a mined block waiting to regenerate; a neighbour touching one is exposed. */
	private fun isOpen(state: BlockState): Boolean = state.isAir || state.`is`(Blocks.BEDROCK)

	private fun isMineable(state: BlockState): Boolean = !state.isAir && !state.`is`(Blocks.BEDROCK) && state.fluidState.isEmpty

	/** Hypixel ores made of several blocks count as one family; any other block is its own family. */
	private fun family(state: BlockState): String = FAMILIES[state.block] ?: blockId(state)

	private fun blockId(state: BlockState): String = BuiltInRegistries.BLOCK.getKey(state.block).toString().removePrefix("minecraft:")

	private fun chebyshev(a: BlockPos, b: BlockPos): Int = max(max(abs(a.x - b.x), abs(a.y - b.y)), abs(a.z - b.z))

	private fun offsetKey(dx: Int, dy: Int, dz: Int): Int = ((dx + OFFSET_BIAS) * OFFSET_SPAN + (dy + OFFSET_BIAS)) * OFFSET_SPAN + (dz + OFFSET_BIAS)

	private fun offsetLabel(key: Int): String {
		val dz = key % OFFSET_SPAN - OFFSET_BIAS
		val dy = key / OFFSET_SPAN % OFFSET_SPAN - OFFSET_BIAS
		val dx = key / (OFFSET_SPAN * OFFSET_SPAN) - OFFSET_BIAS
		return "($dx,$dy,$dz)"
	}

	private fun percent(part: Int, whole: Int): String = percent(part.toDouble() / whole)

	private fun percent(rate: Double): String = "${(rate * 100).toInt()}%"

	private fun round(value: Double): Double = Math.round(value * 100.0) / 100.0

	private const val SPREAD_RADIUS = 4
	private const val MODEL_RADIUS = 2
	private const val NEIGHBOURHOOD_SIZE = (MODEL_RADIUS * 2 + 1) * (MODEL_RADIUS * 2 + 1) * (MODEL_RADIUS * 2 + 1)
	private const val OFFSET_BIAS = 8
	private const val OFFSET_SPAN = 17
	private const val WINDOW_TICKS = 3L
	private const val TARGET_GRACE_TICKS = 10L
	private const val MIN_TARGET_TICKS = 2L
	private const val ABILITY_PAUSE_TICKS = 40L
	private const val MAX_RECENT_ANCHORS = 16
	private const val CHANGE_TTL_TICKS = 40L
	private const val MAX_RECENT_CHANGES = 4096
	private const val MAX_PENDING_WRITES = 256
	private const val HISTOGRAM_SIZE = 21
	private const val MIN_CHANCES = 5
	private const val MIN_FAMILY_BREAKS = 10
	private const val MODEL_SCHEMA = 3
	private const val MODEL_SIDE = MODEL_RADIUS * 2 + 1
	private val FACES = listOf(Triple(1, 0, 0), Triple(-1, 0, 0), Triple(0, 1, 0), Triple(0, -1, 0), Triple(0, 0, 1), Triple(0, 0, -1))
	private const val MENU_SCAN_INTERVAL_TICKS = 10L
	private const val MAX_MINING_SPREAD = 10_000.0
	private val MENU_SPREAD_PATTERN = Regex("""\s*Mining Spread\s+([\d,]+(?:\.\d+)?)\s*""")
	private val FAMILIES = mapOf(
		Blocks.GRAY_WOOL to "mithril",
		Blocks.CYAN_TERRACOTTA to "mithril",
		Blocks.PRISMARINE to "mithril",
		Blocks.PRISMARINE_BRICKS to "mithril",
		Blocks.DARK_PRISMARINE to "mithril",
		Blocks.LIGHT_BLUE_WOOL to "mithril",
		Blocks.POLISHED_DIORITE to "titanium",
	)
	private const val MIN_PREVIEW_CHANCE = 0.05
	private const val PREVIEW_INTERVAL_TICKS = 4L
	private const val MODEL_SAVE_INTERVAL_TICKS = 600L
	private const val LAST_SPREAD_VISIBLE_TICKS = 60L
	private const val LINE_WIDTH = 2.0f
	private const val PREVIEW_INFLATE = 0.002
	private const val PREVIEW_FILL_MIN_ALPHA = 0.06
	private const val PREVIEW_FILL_MAX_ALPHA = 0.7
	private const val SPREAD_INFLATE = 0.01

	// Feature-local colours: a yellow-to-red heat scale for spread chances and two fixed marker colours for the last break.
	private const val PREVIEW_LOW_COLOR = 0xFFE066
	private const val PREVIEW_HIGH_COLOR = 0xFF3B30
	private const val LAST_ANCHOR_COLOR = 0xFFFFFF
	private const val LAST_SPREAD_COLOR = 0x36C5F0
}
