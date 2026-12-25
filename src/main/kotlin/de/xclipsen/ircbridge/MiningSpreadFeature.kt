package de.xclipsen.ircbridge

import com.google.gson.JsonParser
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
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
import java.nio.file.Path
import java.time.Instant
import kotlin.math.abs
import kotlin.math.max

/**
 * Studies Hypixel's Mining Spread on the mining islands. Hypixel does not document which neighbours a spread breaks, so
 * every block the player mines is matched with the other blocks that break around it within a few ticks. Each break is
 * written as one JSON line for offline analysis and feeds a small model of the rule found in the recordings: a spread
 * only takes blocks of the mined ore family that touch air on a face (bedrock does not count), never more than one block
 * above or below the mined block, and never below the player's feet when the mined block is at or above them. It picks
 * evenly within the nearest ring and only moves one ring further out when the ring runs out. The preview applies that
 * rule to the block under the crosshair.
 *
 * Purely observes block updates the server already sends; nothing is sent to the server.
 */
object MiningSpreadFeature {
	private val geometryBuffers = XclipsenGeometryBuffers()
	private val outputDir: Path = MiningDataWriter.directory("mining-spread")
	private val modelPath: Path = outputDir.resolve("model.json")

	private class Change(val pos: BlockPos, val oldState: BlockState, val newState: BlockState, val tick: Long) {
		var claimed = false
	}

	private class PendingBreak(
		val anchor: BlockPos,
		val oldState: BlockState,
		val newState: BlockState,
		val tick: Long,
		val playerY: Double,
		val context: Map<String, Any?>,
	)

	/**
	 * Hit counts per neighbour offset. "same" counts eligible neighbours (see [MiningSearchCore.isEligible], same family,
	 * a face touching air), "other" counts the same-family neighbours the rule excludes, which should never be taken.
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
		/** The Mining Speed from the same menu, for the advisor's mining time per block. */
		var menuSpeed: Double? = null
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
	/**
	 * The ore family the player is mining: the most common one of the last few breaks, so a single Titanium block mined
	 * in a Mithril vein does not switch the advisor over to Titanium.
	 */
	internal var lastMinedFamily: String? = null
		private set
	/** The block last mined of each ore family, for the typical mining time of families other than Mithril. */
	internal val lastMinedStates = HashMap<String, BlockState>()
	private val recentFamilies = ArrayDeque<String>()
	private val recentChanges = ArrayDeque<Change>()
	private val pendingBreaks = ArrayList<PendingBreak>()
	private var lastSpread: Pair<BlockPos, List<BlockPos>>? = null
	private var lastSpreadTick = 0L
	private val preview = ArrayList<Pair<BlockPos, Double>>()
	private var sessionBreaks = 0
	private var lastState = "idle"

	fun initialize() {
		MiningDataWriter.readText(modelPath) { text ->
			val loaded = text?.let { runCatching { readModel(it) }.getOrNull() }
			if (loaded != null && model.breaks == 0) model = loaded
			modelLoaded = true
		}
	}

	fun onTick(client: Minecraft) {
		tick++
		val config = XclipsenIrcBridgeClient.instance?.config()
		island = if (config?.miningSpreadModuleEnabled == true && LocationTracker.isOnHypixelSkyBlock) PickobulusHelperFeature.resolveMiningIsland() else null
		val player = client.player
		// The miners plan with the menu's Mining Speed and Mining Spread as well, so it is read with the module off too.
		if (tick % MENU_SCAN_INTERVAL_TICKS == 0L && LocationTracker.isOnHypixelSkyBlock) readSpreadFromMenu(client)
		if (modelDirty && tick % MODEL_SAVE_INTERVAL_TICKS == 0L) saveModel()
		if (island == null || player == null || client.level == null) {
			if (active) clearRuntime("inactive")
			return
		}
		active = true
		MiningSpeedTracker.onTick(client)
		val hit = client.hitResult
		if (client.options.keyAttack.isDown && hit is BlockHitResult && hit.type == HitResult.Type.BLOCK) {
			if (hit.blockPos != targetPos || tick - targetTick > 1) targetSinceTick = tick
			targetPos = hit.blockPos.immutable()
			targetTick = tick
		}
		finishPendingBreaks(client)
		pruneChanges()
		if (lastSpread != null && tick - lastSpreadTick > LAST_SPREAD_VISIBLE_TICKS) lastSpread = null
		if (tick % PREVIEW_INTERVAL_TICKS == 0L) updatePreview(client, config!!)
		// Every few ticks, and right away when the marked block was just mined, so the follow-up moves up without delay.
		if (tick % ADVISOR_INTERVAL_TICKS == 0L || (config!!.miningSpreadAdvisorEnabled && MiningSpreadAdvisor.pickChanged(client))) {
			if (config!!.miningSpreadAdvisorEnabled) MiningSpreadAdvisor.update(client) else MiningSpreadAdvisor.clear("disabled")
		}
	}

	/** Called for every client-side block change; stays cheap unless a mined block is being watched. */
	fun onBlockStateChanged(pos: BlockPos, oldState: BlockState, newState: BlockState) {
		if (!active || tick < pausedUntilTick) return
		val target = targetPos ?: return
		if (chebyshev(pos, target) > SPREAD_RADIUS + 1 && pendingBreaks.none { chebyshev(pos, it.anchor) <= SPREAD_RADIUS }) return
		if (HypixelOres.spreadFamily(newState) == CommissionTracker.Ore.TITANIUM.family && HypixelOres.spreadFamily(oldState) == CommissionTracker.Ore.MITHRIL.family) {
			recordTitaniumSpawn(pos.immutable(), oldState, target)
			return
		}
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
			val ping = Minecraft.getInstance().connection?.getPlayerInfo(player.uuid)?.latency ?: 0
			HypixelOres.strength(oldState)?.let { strength ->
				MiningSpeedTracker.onPlayerBreak(strength, HypixelOres.spreadFamily(oldState), tick - targetSinceTick, ping)
			}
			// Titanium in a Mithril vein is a side target; it must not switch the advisor's ore.
			HypixelOres.spreadFamily(oldState)?.takeIf { it != "titanium" }?.let { family ->
				lastMinedStates[family] = oldState
				recentFamilies.addLast(family)
				while (recentFamilies.size > FAMILY_MEMORY) recentFamilies.removeFirst()
				lastMinedFamily = recentFamilies.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
			}
			pendingBreaks += PendingBreak(
				anchor = immutable,
				oldState = oldState,
				newState = newState,
				tick = tick,
				playerY = player.y,
				context = linkedMapOf(
					"island" to island?.name,
					"area" to LocationTracker.currentArea,
					"zone" to LocationTracker.currentZone,
					"player" to listOf(round(player.x), round(player.y), round(player.z)),
					"yaw" to round(player.yRot.toDouble()),
					"pitch" to round(player.xRot.toDouble()),
					"feet" to player.blockPosition().below().let { listOf(it.x - immutable.x, it.y - immutable.y, it.z - immutable.z) },
					"tool" to player.mainHandItem.hoverName.string.take(64),
					// Timing for the advisor's time model: client tick, ticks the attack key was held on it, ping, the
					// Mining Speed the advisor used for this ore, and whether Mining Speed Boost was running.
					"tick" to tick,
					"attackTicks" to tick - targetSinceTick,
					"ping" to ping,
					"speed" to miningSpeed(HypixelOres.spreadFamily(oldState))?.let { Math.round(it) },
					"boost" to MiningSpeedTracker.isBoosted(),
					// Tab list powder totals, so powder per block and per break can be measured from consecutive records.
					"powder" to CommissionTracker.recordPowder(),
					// What the advisor had marked when this block broke, and the commissions it scored with.
					"advisor" to MiningSpreadAdvisor.recordInfo(),
					"commissions" to CommissionTracker.recordInfo(),
				),
			)
		}
	}

	fun render(context: LevelRenderContext) {
		if (!active) return
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (config.miningSpreadAdvisorEnabled) MiningSpreadAdvisor.render(context)
		val spread = lastSpread?.takeIf { config.miningSpreadShowLastEnabled }
		val shownPreview = preview.takeIf { config.miningSpreadPreviewEnabled }.orEmpty()
		if (spread == null && shownPreview.isEmpty()) return
		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		val consumers = geometryBuffers.begin(context)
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
		matrices.popPose()
	}

	/** Pickobulus breaks many blocks at once; those breaks are not Mining Spread. Mining Speed Boost changes the speed. */
	fun onAbilityUsed(ability: String) {
		MiningSpeedTracker.onAbilityUsed(ability)
		if (!ability.equals("Pickobulus", ignoreCase = true)) return
		pausedUntilTick = tick + ABILITY_PAUSE_TICKS
		pendingBreaks.clear()
		recentChanges.clear()
		lastState = "paused: pickaxe ability"
	}

	fun onWorldChange() {
		lastMinedFamily = null
		lastMinedStates.clear()
		recentFamilies.clear()
		MiningSpeedTracker.reset()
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
			"Rule (same family, touching air, height rules): ${m.ruleHits} spread blocks matched, ${m.ruleMisses} did not · blocks per break $histogram",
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
			"modelBreaks=${model.breaks}, modelLoaded=$modelLoaded, previewBlocks=${preview.size}, ${MiningSpeedTracker.statusLine(model.menuSpeed)}, " +
			"advisor=${MiningSpreadAdvisor.statusLine()}, " +
			"pendingWrites=${MiningDataWriter.pendingWrites()}, droppedWrites=${MiningDataWriter.droppedWrites}, state=$lastState, packets=none"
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
			val eligible = MiningSearchCore.isEligible(dy, event.anchor.y, event.playerY) &&
				FACES.any { (fx, fy, fz) -> stateAt(dx + fx, dy + fy, dz + fz)?.isAir == true }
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
			val exposed = FACES.any { (fx, fy, fz) -> stateAt(dx + fx, dy + fy, dz + fz)?.isAir == true }
			if (family(state) == minedFamily && exposed && MiningSearchCore.isEligible(dy, event.anchor.y, event.playerY)) m.ruleHits++ else m.ruleMisses++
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
		MiningDataWriter.appendLine(outputDir, "spread", line)
	}

	/**
	 * A Mithril block near the player's mining turned into Titanium: one line in `titanium-<date>.jsonl` with its offset
	 * from the block being mined and from the closest break still collecting its spread (and the ticks since it), so the
	 * spawn chance per mined Mithril block can be measured. The mined block itself turning into Titanium shows as offset 0.
	 */
	private fun recordTitaniumSpawn(pos: BlockPos, oldState: BlockState, target: BlockPos) {
		if (XclipsenIrcBridgeClient.instance?.config()?.miningSpreadRecordEnabled != true) return
		val nearest = (pendingBreaks.map { it.anchor to it.tick } + recentAnchors).minByOrNull { chebyshev(pos, it.first) }
		fun offset(from: BlockPos): List<Int> = listOf(pos.x - from.x, pos.y - from.y, pos.z - from.z)
		MiningDataWriter.appendLine(outputDir, "titanium", linkedMapOf(
			"t" to Instant.now().toString(),
			"tick" to tick,
			"pos" to listOf(pos.x, pos.y, pos.z),
			"from" to blockId(oldState),
			"fromTarget" to offset(target),
			"targetAttackTicks" to tick - targetSinceTick,
			"fromBreak" to nearest?.let { offset(it.first) },
			"ticksSinceBreak" to nearest?.let { tick - it.second },
			"zone" to LocationTracker.currentZone,
			"commissions" to CommissionTracker.recordInfo(),
		))
	}

	/**
	 * Highlights the neighbours of the looked-at block that a spread can take (see [MiningSearchCore.isEligible]: same ore
	 * family, a face touching air, at most one block up or down, not below the feet when mining at foot level or higher).
	 * Recorded breaks matched an even split of the expected extra blocks over the nearest ring, moving one ring out only
	 * when it runs out; weighting by offset, height, block type or direction did not improve on it.
	 */
	private fun updatePreview(client: Minecraft, config: BridgeConfig) {
		preview.clear()
		if (!config.miningSpreadPreviewEnabled) return
		val level = client.level ?: return
		val player = client.player ?: return
		val hit = client.hitResult as? BlockHitResult ?: return
		if (hit.type != HitResult.Type.BLOCK) return
		if (!HypixelOres.isMiningTool(player.mainHandItem)) return
		val origin = hit.blockPos
		val mined = level.getBlockState(origin)
		val minedFamily = HypixelOres.spreadFamily(mined) ?: return
		val expected = expectedExtraBlocks(minedFamily) ?: return
		var remaining = expected
		for (ring in 1..PREVIEW_RADIUS) {
			if (remaining <= 0.0) break
			val candidates = ArrayList<BlockPos>()
			for (dx in -ring..ring) for (dy in -MiningSearchCore.MAX_SPREAD_DY..MiningSearchCore.MAX_SPREAD_DY) for (dz in -ring..ring) {
				if (max(max(abs(dx), abs(dy)), abs(dz)) != ring || !MiningSearchCore.isEligible(dy, origin.y, player.y)) continue
				val pos = origin.offset(dx, dy, dz)
				val state = level.getBlockState(pos)
				if (!isMineable(state) || family(state) != minedFamily) continue
				if (FACES.any { (fx, fy, fz) -> level.getBlockState(pos.offset(fx, fy, fz)).isAir }) candidates += pos.immutable()
			}
			if (candidates.isEmpty()) continue
			val chance = (remaining / candidates.size).coerceAtMost(1.0)
			if (chance >= MIN_PREVIEW_CHANCE) candidates.forEach { preview += it to chance }
			remaining -= candidates.size
		}
	}

	/** The current Mining Speed for [family] (see [MiningSpeedTracker]), or null while nothing is known yet. */
	internal fun miningSpeed(family: String?): Double? = MiningSpeedTracker.effectiveSpeed(model.menuSpeed, family)

	/** Where [miningSpeed] comes from ([MiningSpeedTracker.speedSource]). */
	internal fun miningSpeedSource(family: String?): String = MiningSpeedTracker.speedSource(model.menuSpeed, family)

	/** Whether the module runs on this island right now (it feeds the measured Mining Speed). */
	internal val isActive: Boolean
		get() = active

	/**
	 * The stats menu shows the base Mining Spread; bonuses that only apply to some blocks, such as Mole on Hard Stone, only
	 * show in what was measured. Measured averages run a little low because some breaks have too few neighbours to take,
	 * so the larger of the two wins.
	 */
	internal fun expectedExtraBlocks(family: String): Double? {
		val measured = model.families[family]?.takeIf { it[0] >= MIN_FAMILY_BREAKS }?.let { it[1].toDouble() / it[0] }
		val menu = model.menuSpread?.let { it / 100.0 }
		measured?.let { return max(it, menu ?: 0.0) }
		menu?.let { return it }
		// Rare ores such as Titanium share the player's stat with the common ones, so their pooled average stands in.
		val pooled = model.families.filterKeys(HypixelOres::isSpreadFamily).values
		val breaks = pooled.sumOf { it[0] }
		return if (breaks >= MIN_FAMILY_BREAKS) pooled.sumOf { it[1] }.toDouble() / breaks else null
	}

	/**
	 * Reads "Mining Spread 259" from the Mining Stats item of the SkyBlock stats menu the player opened. The menu shows the
	 * stats with the held item, so without a mining tool in hand (opened from the menu star) its values are far too low.
	 */
	private fun readSpreadFromMenu(client: Minecraft) {
		val screen = client.gui.screen() as? AbstractContainerScreen<*> ?: return
		if (client.player?.mainHandItem?.let(HypixelOres::isMiningTool) != true) return
		for (slot in screen.menu.slots) {
			val lore = slot.item.get(DataComponents.LORE)?.lines() ?: continue
			var found = false
			for (line in lore) {
				MENU_SPEED_PATTERN.find(line.string)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()
					?.takeIf { it in 1.0..MAX_MINING_SPEED }
					?.let { speed ->
						if (speed != model.menuSpeed) {
							model.menuSpeed = speed
							MiningSpeedTracker.onMenuSpeedChanged()
							modelDirty = true
						}
					}
				val match = MENU_SPREAD_PATTERN.find(line.string) ?: continue
				val value = match.groupValues[1].replace(",", "").toDoubleOrNull()?.takeIf { it in 0.0..MAX_MINING_SPREAD } ?: continue
				if (value != model.menuSpread) {
					model.menuSpread = value
					modelDirty = true
				}
				found = true
			}
			if (found) return
		}
	}

	private fun saveModel() {
		modelDirty = false
		val m = model
		MiningDataWriter.writeJson(
			modelPath,
			linkedMapOf(
				"schemaVersion" to MODEL_SCHEMA,
				"menuSpread" to m.menuSpread,
				"menuSpeed" to m.menuSpeed,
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
	}

	private fun readModel(text: String): Model {
		val json = JsonParser.parseString(text).asJsonObject
		// Version 1 split hits by exact block instead of family; its counts cannot be converted, the JSONL logs still can.
		// Versions 2 and 3 used older eligibility rules; their break counts stay, offsets and rule counters are relearned.
		val schema = json.get("schemaVersion")?.asInt
		if (schema != MODEL_SCHEMA && schema != 2 && schema != 3) return Model()
		return Model().apply {
			menuSpread = json.get("menuSpread")?.takeUnless { it.isJsonNull }?.asDouble?.takeIf { it in 0.0..MAX_MINING_SPREAD }
			menuSpeed = json.get("menuSpeed")?.takeUnless { it.isJsonNull }?.asDouble?.takeIf { it in 1.0..MAX_MINING_SPEED }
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
			if (schema == MODEL_SCHEMA) {
				ruleHits = json.get("ruleHits")?.asInt?.coerceAtLeast(0) ?: 0
				ruleMisses = json.get("ruleMisses")?.asInt?.coerceAtLeast(0) ?: 0
			}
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
		MiningSpreadAdvisor.clear(reason)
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
	internal fun isMined(oldState: BlockState, newState: BlockState): Boolean =
		isMineable(oldState) && (newState.isAir || newState.`is`(Blocks.BEDROCK))

	internal fun isMineable(state: BlockState): Boolean = !state.isAir && !state.`is`(Blocks.BEDROCK) && state.fluidState.isEmpty

	/** The SkyBlock ore family on this island (see [HypixelOres]); any other block is recorded as its own family. */
	internal fun family(state: BlockState): String = HypixelOres.family(state) ?: blockId(state)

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
	private const val MODEL_RADIUS = 3
	/** Spread never reached further than three rings in the recordings. */
	internal const val MAX_SPREAD_RING = 3
	private const val PREVIEW_RADIUS = MAX_SPREAD_RING
	private const val ADVISOR_INTERVAL_TICKS = 5L
	private const val FAMILY_MEMORY = 5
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
	private const val HISTOGRAM_SIZE = 21
	private const val MIN_CHANCES = 5
	private const val MIN_FAMILY_BREAKS = 10
	private const val MODEL_SCHEMA = 4
	private const val MODEL_SIDE = MODEL_RADIUS * 2 + 1
	private val FACES = listOf(Triple(1, 0, 0), Triple(-1, 0, 0), Triple(0, 1, 0), Triple(0, -1, 0), Triple(0, 0, 1), Triple(0, 0, -1))
	private const val MENU_SCAN_INTERVAL_TICKS = 10L
	private const val MAX_MINING_SPREAD = 10_000.0
	// The stat line starts with an icon glyph, e.g. "\uE016 Mining Spread 259", so the name is matched anywhere.
	private val MENU_SPREAD_PATTERN = Regex("""(?:^|[^A-Za-z])Mining Spread:?\s+([\d,]+(?:\.\d+)?)""")
	// Mining Speed from the same menu; the tool's own "Mining Speed: +785" line has a colon and a sign, so it never matches.
	private val MENU_SPEED_PATTERN = Regex("""(?:^|[^A-Za-z])Mining Speed\s+([\d,]+(?:\.\d+)?)""")
	private const val MAX_MINING_SPEED = 100_000.0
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
