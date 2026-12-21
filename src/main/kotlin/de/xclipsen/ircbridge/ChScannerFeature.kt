package de.xclipsen.ircbridge

import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.TextColor
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Collections
import java.util.IdentityHashMap
import java.util.function.Predicate
import kotlin.math.sqrt

/**
 * CH Scanner: finds the Crystal Hollows structures (crystal places, mob and NPC spots, Fairy Grottos, the Golden Dragon
 * nest with its eggs, Worm Fishing lava, and the Mines of Divan with its gold height and how much of the hardstone
 * under its gold field is dug out) in the loaded chunks and marks them with a box, a label, a chat line and a title.
 * Ported from Shizo's WorldScanner, but it scans on the client thread within a time budget per tick, skips Bobby's
 * cached chunks, and draws only through the shared ESP renderer.
 */
object ChScannerFeature {
	private val logger = LoggerFactory.getLogger("xclipsen_mod/chscanner")

	/** One marked place. Only the label texts change after it was found, and only on the tick. */
	private class Target(
		val key: String,
		var name: String,
		val group: ChScanGroup,
		val pos: BlockPos,
		val color: Int,
		val box: AABB,
		val labelPos: Vec3,
		val labeled: Boolean,
	) {
		var detail = ""
		var distanceLine = ""
	}

	private class GrottoCluster(val x: Int, val z: Int, val target: Target) {
		var blocks = 1
	}

	private class ScanJob(val key: Long, val chunk: LevelChunk) {
		var section = 0
	}

	private class RenderBatch(val color: Int, val tracer: Boolean, val boxes: List<AABB>)

	/** Reads one chunk directly, air outside it or without one. */
	private class ChunkBlockReader : ChBlockReader {
		var chunk: LevelChunk? = null
		private val pos = BlockPos.MutableBlockPos()

		override fun state(x: Int, y: Int, z: Int): BlockState = chunk?.getBlockState(pos.set(x, y, z)) ?: AIR
	}

	private var level: ClientLevel? = null
	private var active = false
	private var offIslandTicks = 0
	private var tick = 0L
	private val scanned = LongOpenHashSet()
	private val queued = LongOpenHashSet()
	private val queue = ArrayDeque<Long>()
	private var job: ScanJob? = null
	private val targets = LinkedHashMap<String, Target>()
	private val grottos = ArrayList<GrottoCluster>()
	private val grottoGlass = LongOpenHashSet()
	private val eggCandidates = LongArrayList()
	private var dragon: Target? = null
	/** The Mines of Divan survey: one pass over its gold field's chunks, a few per tick, every few seconds. */
	private var divanMarker: BlockPos? = null
	private var divanGoldY = 0
	private var divanChunks: List<Long> = emptyList()
	private var divanNextChunk = 0
	private var divanLoadedChunks = 0
	private var divanNextPassTick = 0L
	private var divanAnnounced = false
	/** Other real players seen in the Mines of Divan, counted on the label refresh; -1 while the player is away from it. */
	private var divanPlayers = -1
	private val divanTally = HardstoneTally()
	private val divanReader = ChunkBlockReader()
	private var wormFound = false
	private val pendingTitles = ArrayDeque<Target>()
	private var nextTitleTick = 0L
	private var sectionsScanned = 0L
	private var errors = 0
	private var lastErrorLogAt = 0L
	@Volatile private var renderTargets: List<Target> = emptyList()
	@Volatile private var renderBatches: List<RenderBatch> = emptyList()
	@Volatile private var renderStyle = EspBoxStyle.BOTH

	private val interestingBlocks: Set<Block> by lazy {
		val set = Collections.newSetFromMap(IdentityHashMap<Block, Boolean>())
		set += ChStructure.byAnchor.keys
		set += Blocks.PLAYER_HEAD
		set += ChScanRules.MAGENTA_GLASS
		set += ChScanRules.MAGENTA_GLASS_PANE
		set
	}
	private val sectionFilter: Predicate<BlockState> by lazy { Predicate { it.block in interestingBlocks } }
	private val sectionFilterWithLava: Predicate<BlockState> by lazy { Predicate { it.block in interestingBlocks || it.block === Blocks.LAVA } }

	/** Reads within the chunk being scanned; the columns are vertical, so they never leave it. */
	private val chunkPos = BlockPos.MutableBlockPos()
	private val chunkReader = ChBlockReader { x, y, z -> job?.chunk?.getBlockState(chunkPos.set(x, y, z)) ?: AIR }

	/** Reads anywhere in the level, but only from real loaded chunks (no Bobby cache), air elsewhere. */
	private var readerChunkKey = Long.MIN_VALUE
	private var readerChunk: LevelChunk? = null
	private val levelPos = BlockPos.MutableBlockPos()
	private val levelReader = ChBlockReader { x, y, z ->
		val key = ChunkPos.pack(x shr 4, z shr 4)
		if (key != readerChunkKey) {
			readerChunkKey = key
			readerChunk = level?.let { realChunk(it, x shr 4, z shr 4) }
		}
		readerChunk?.getBlockState(levelPos.set(x, y, z)) ?: AIR
	}

	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val currentLevel = client.level
		val player = client.player
		if (config == null || !config.chScannerModuleEnabled || currentLevel == null || player == null) {
			if (active) reset()
			return
		}
		if (currentLevel !== level) {
			reset()
			level = currentLevel
		}
		if (PickobulusHelperFeature.resolveMiningIsland() != IslandType.CRYSTAL_HOLLOWS) {
			// The island reads as unknown for a moment while the tab list is rebuilt: keep the finds through that,
			// a real lobby change is a new level and resets above.
			if (active && ++offIslandTicks >= OFF_ISLAND_RESET_TICKS) reset()
			return
		}
		offIslandTicks = 0
		active = true
		tick++
		readerChunkKey = Long.MIN_VALUE
		if (tick % SWEEP_INTERVAL_TICKS == 1L) {
			sweep(client, currentLevel, player.blockPosition())
		}
		scanWithinBudget(currentLevel)
		surveyDivan(currentLevel)
		if (tick % LABEL_INTERVAL_TICKS == 0L) {
			countDivanPlayers(currentLevel, player)
			refreshRender(config, player.position())
		}
		showNextTitle(client, config)
	}

	fun render(context: LevelRenderContext) {
		val shown = renderTargets
		if (shown.isEmpty()) return
		val style = renderStyle
		for (batch in renderBatches) {
			SafariEspRenderer.renderBoxes(context, batch.boxes, batch.color, style.fill, style.outline, batch.tracer)
		}
		for (target in shown) {
			if (!target.labeled) continue
			XclipsenWorldRenderUtils.drawWorldLabel(context, target.name, target.labelPos, LABEL_MAX_DISTANCE, target.color or OPAQUE, LABEL_MAX_SCALE)
			XclipsenWorldRenderUtils.drawWorldLabel(
				context, target.distanceLine, target.labelPos, LABEL_MAX_DISTANCE, XclipsenUiTokens.TEXT_MUTED, LABEL_MAX_SCALE, line = 1,
			)
		}
	}

	fun onWorldChange() = reset()

	/**
	 * The Mines of Divan marker (Shizo's quartz column bottom + (0,5,0)) once the scan found it in this lobby, else null;
	 * read by the Divan Treasure Macro. Null again while the module is off or off the Crystal Hollows.
	 */
	val divanMarkerPos: BlockPos?
		get() = divanMarker

	/** The found places for `/xclipsen chscanner list`, eggs folded into the Golden Dragon line. */
	fun listLines(): List<String> {
		if (!active) return listOf("CH Scanner: not scanning (enable it and go to the Crystal Hollows).")
		val shown = targets.values.filter { it.labeled }
		if (shown.isEmpty()) return listOf("CH Scanner: nothing found yet; $scannedSummary.")
		return listOf("CH Scanner: ${shown.size} found; $scannedSummary.") + shown.map { target ->
			"${target.name}: ${coordinates(target.pos)}" + if (target.detail.isEmpty()) "" else " (${target.detail})"
		}
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Unavailable"
		return "enabled=${config.chScannerModuleEnabled}, island=${PickobulusHelperFeature.resolveMiningIsland()}, active=$active, " +
			"scannedChunks=${scanned.size}, queuedChunks=${queue.size}, scanning=${job?.let { "${ChunkPos.getX(it.key)},${ChunkPos.getZ(it.key)}" } ?: "-"}, " +
			"sections=$sectionsScanned, found=${targets.size}, grottos=${grottos.size}, eggCandidates=${eggCandidates.size}, " +
			"divan=${divanMarker?.let { "gold y$divanGoldY, chunk $divanNextChunk/${divanChunks.size}, cells=${divanTally.cells}, broken=${divanTally.broken}, players=$divanPlayers" } ?: "-"}, worm=$wormFound, errors=$errors"
	}

	private val scannedSummary: String get() = "${scanned.size} chunks scanned, ${queue.size} queued"

	private fun reset() {
		level = null
		active = false
		offIslandTicks = 0
		tick = 0L
		scanned.clear()
		queued.clear()
		queue.clear()
		job = null
		targets.clear()
		grottos.clear()
		grottoGlass.clear()
		eggCandidates.clear()
		dragon = null
		divanMarker = null
		divanChunks = emptyList()
		divanNextChunk = 0
		divanLoadedChunks = 0
		divanNextPassTick = 0L
		divanAnnounced = false
		divanPlayers = -1
		divanReader.chunk = null
		wormFound = false
		pendingTitles.clear()
		nextTitleTick = 0L
		sectionsScanned = 0L
		errors = 0
		readerChunkKey = Long.MIN_VALUE
		readerChunk = null
		renderTargets = emptyList()
		renderBatches = emptyList()
	}

	/** Queues the loaded, not yet scanned chunks around the player, nearest first. */
	private fun sweep(client: Minecraft, level: ClientLevel, center: BlockPos) {
		val radius = client.options.effectiveRenderDistance + 1
		val centerX = center.x shr 4
		val centerZ = center.z shr 4
		val found = ArrayList<Long>()
		for (cx in maxOf(MIN_CHUNK, centerX - radius)..minOf(MAX_CHUNK, centerX + radius)) {
			for (cz in maxOf(MIN_CHUNK, centerZ - radius)..minOf(MAX_CHUNK, centerZ + radius)) {
				val key = ChunkPos.pack(cx, cz)
				if (scanned.contains(key) || queued.contains(key)) continue
				if (realChunk(level, cx, cz) != null) found += key
			}
		}
		if (found.isEmpty()) return
		found.sortBy { key ->
			val dx = ChunkPos.getX(key) - centerX
			val dz = ChunkPos.getZ(key) - centerZ
			dx * dx + dz * dz
		}
		for (key in found) {
			queued.add(key)
			queue.addLast(key)
		}
	}

	private fun scanWithinBudget(level: ClientLevel) {
		job?.let { current ->
			// The chunk was unloaded or replaced since the last tick: drop it, the next sweep queues it again.
			if (realChunk(level, ChunkPos.getX(current.key), ChunkPos.getZ(current.key)) !== current.chunk) job = null
		}
		val deadline = System.nanoTime() + SCAN_BUDGET_NANOS
		var sections = 0
		while (sections < MAX_SECTIONS_PER_TICK && System.nanoTime() < deadline) {
			val current = job ?: nextJob(level) ?: return
			val sectionArray = current.chunk.sections
			if (current.section >= sectionArray.size) {
				scanned.add(current.key)
				job = null
				continue
			}
			val index = current.section++
			val section = sectionArray[index]
			if (section.hasOnlyAir()) continue
			val baseY = current.chunk.getSectionYFromSectionIndex(index) shl 4
			val chunkX = ChunkPos.getX(current.key)
			val chunkZ = ChunkPos.getZ(current.key)
			val wantLava = !wormFound && ChScanRules.sectionMayHoldWorm(chunkX, chunkZ, baseY)
			if (!section.maybeHas(if (wantLava) sectionFilterWithLava else sectionFilter)) continue
			sections++
			sectionsScanned++
			try {
				scanSection(section, chunkX shl 4, baseY, chunkZ shl 4, wantLava)
			} catch (e: RuntimeException) {
				errors++
				val now = System.currentTimeMillis()
				if (now - lastErrorLogAt > ERROR_LOG_INTERVAL_MS) {
					lastErrorLogAt = now
					logger.warn("CH Scanner skipped a section at chunk {},{} y{}", chunkX, chunkZ, baseY, e)
				}
			}
		}
	}

	private fun nextJob(level: ClientLevel): ScanJob? {
		while (queue.isNotEmpty()) {
			val key = queue.removeFirst()
			queued.remove(key)
			if (scanned.contains(key)) continue
			val chunk = realChunk(level, ChunkPos.getX(key), ChunkPos.getZ(key)) ?: continue
			return ScanJob(key, chunk).also { job = it }
		}
		return null
	}

	private fun scanSection(section: net.minecraft.world.level.chunk.LevelChunkSection, minX: Int, minY: Int, minZ: Int, wantLava: Boolean) {
		for (y in 0 until 16) for (z in 0 until 16) for (x in 0 until 16) {
			val block = section.getBlockState(x, y, z).block
			if (block in interestingBlocks) {
				onInterestingBlock(block, minX + x, minY + y, minZ + z)
			} else if (wantLava && block === Blocks.LAVA && !wormFound) {
				val wx = minX + x
				val wy = minY + y
				val wz = minZ + z
				if (ChScanRules.isWormRegion(wx, wy, wz) && chunkReader.state(wx, wy + 1, wz).isAir) {
					wormFound = true
					add(placeTarget("worm", "Worm Fishing", ChScanGroup.WORM_FISHING, BlockPos(wx, wy, wz), WORM_COLOR), announce = true)
				}
			}
		}
	}

	private fun onInterestingBlock(block: Block, x: Int, y: Int, z: Int) {
		ChStructure.byAnchor[block]?.forEach { structure ->
			if (structure.name in targets) return@forEach
			val marker = structure.matchAt(chunkReader, x, y, z) ?: return@forEach
			if (structure == ChStructure.DIVAN) {
				onDivanFound(marker)
				return@forEach
			}
			val target = placeTarget(structure.name, structure.displayName, structure.group, marker, structure.color)
			add(target, announce = true)
			if (structure == ChStructure.GOLDEN_DRAGON) onDragonFound(target)
		}
		when {
			block === Blocks.PLAYER_HEAD -> onPlayerHead(x, y, z)
			ChScanRules.isGrottoGlass(block) -> if (ChScanRules.isGrottoPosition(x, y, z)) onGrottoGlass(x, y, z)
		}
	}

	private fun onDragonFound(target: Target) {
		dragon = target
		for (index in 0 until eggCandidates.size) {
			val packed = eggCandidates.getLong(index)
			addEggIfNested(BlockPos.getX(packed), BlockPos.getY(packed), BlockPos.getZ(packed))
		}
		eggCandidates.clear()
	}

	private fun onPlayerHead(x: Int, y: Int, z: Int) {
		if (dragon != null) {
			addEggIfNested(x, y, z)
		} else if (eggCandidates.size < MAX_EGG_CANDIDATES) {
			eggCandidates.add(BlockPos.asLong(x, y, z))
		}
	}

	private fun addEggIfNested(x: Int, y: Int, z: Int) {
		val nest = dragon ?: return
		if (!ChScanRules.isDragonEgg(nest.pos, x, y, z)) return
		val eggs = targets.values.count { it.key.startsWith(EGG_KEY) }
		if (eggs >= MAX_EGGS) return
		val pos = BlockPos(x, y, z)
		val key = "$EGG_KEY${pos.asLong()}"
		if (key in targets) return
		add(Target(key, "Egg", ChScanGroup.GROTTOS_AND_DRAGON, pos, nest.color, AABB(pos), Vec3.atCenterOf(pos), labeled = false), announce = false)
		nest.detail = if (eggs + 1 == 1) "1 egg" else "${eggs + 1} eggs"
	}

	private fun onGrottoGlass(x: Int, y: Int, z: Int) {
		// A chunk dropped half-scanned is scanned again from the start: count its glass only once.
		if (grottoGlass.size >= MAX_GROTTO_GLASS || !grottoGlass.add(BlockPos.asLong(x, y, z))) return
		val radiusSquared = ChScanRules.GROTTO_RADIUS * ChScanRules.GROTTO_RADIUS
		for (cluster in grottos) {
			val dx = cluster.x - x
			val dz = cluster.z - z
			if (dx * dx + dz * dz <= radiusSquared) {
				cluster.blocks++
				cluster.target.detail = "${cluster.blocks} blocks"
				return
			}
		}
		if (grottos.size >= MAX_GROTTOS) return
		val target = placeTarget("grotto:${grottos.size + 1}", "Fairy Grotto", ChScanGroup.GROTTOS_AND_DRAGON, BlockPos(x, y, z), GROTTO_COLOR)
		target.detail = "1 block"
		grottos += GrottoCluster(x, z, target)
		add(target, announce = true)
	}

	/** Marks the Mines of Divan at its gold height; it is announced once the first survey of its gold field is done. */
	private fun onDivanFound(marker: BlockPos) {
		divanMarker = marker
		divanGoldY = MinesOfDivan.expectedGoldY(marker)
		divanChunks = MinesOfDivan.fieldChunks(marker)
		divanNextChunk = 0
		divanLoadedChunks = 0
		divanNextPassTick = tick
		divanAnnounced = false
		divanTally.begin(divanGoldY)
		val pos = BlockPos(marker.x, divanGoldY, marker.z)
		add(placeTarget(ChStructure.DIVAN.name, ChStructure.DIVAN.displayName, ChStructure.DIVAN.group, pos, ChStructure.DIVAN.color), announce = false)
	}

	/** Measures a few chunks of the gold field per tick; a finished pass updates the label and starts the next later. */
	private fun surveyDivan(level: ClientLevel) {
		val marker = divanMarker ?: return
		if (tick < divanNextPassTick) return
		val target = targets[ChStructure.DIVAN.name] ?: return
		var chunks = 0
		while (divanNextChunk < divanChunks.size && chunks < DIVAN_CHUNKS_PER_TICK) {
			val key = divanChunks[divanNextChunk++]
			chunks++
			val chunk = realChunk(level, ChunkPos.getX(key), ChunkPos.getZ(key)) ?: continue
			divanReader.chunk = chunk
			MinesOfDivan.measureChunk(divanReader, marker, divanGoldY, ChunkPos.getX(key), ChunkPos.getZ(key), divanTally)
			divanLoadedChunks++
		}
		divanReader.chunk = null
		if (divanNextChunk < divanChunks.size) return

		val goldY = divanTally.goldY()
		target.name = if (goldY == null) ChStructure.DIVAN.displayName else "${ChStructure.DIVAN.displayName} gold y$goldY"
		target.detail = when {
			divanTally.cells == 0 -> ""
			divanLoadedChunks < divanChunks.size ->
				"${ChScanRules.percentText(divanTally.broken, divanTally.cells)} hardstone broken, ${divanLoadedChunks * 100 / divanChunks.size}% loaded"
			else -> "${ChScanRules.percentText(divanTally.broken, divanTally.cells)} hardstone broken"
		}
		if (!divanAnnounced) {
			divanAnnounced = true
			announce(target)
		}
		// Every pass measures from the expected floor: once most bottom gold is mined the label reads the next layer up,
		// but the hardstone stays the layer under the floor.
		divanNextChunk = 0
		divanLoadedChunks = 0
		divanTally.begin(divanGoldY)
		divanNextPassTick = tick + DIVAN_MEASURE_INTERVAL_TICKS
	}

	private fun placeTarget(key: String, name: String, group: ChScanGroup, pos: BlockPos, color: Int): Target =
		Target(key, name, group, pos, color, AABB(pos), Vec3(pos.x + 0.5, pos.y + LABEL_LIFT, pos.z + 0.5), labeled = true)

	private fun add(target: Target, announce: Boolean) {
		targets[target.key] = target
		if (announce) announce(target)
	}

	/** The chat line and title of a newly found place, if its group is shown. */
	private fun announce(target: Target) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!isGroupShown(config, target.group)) return
		if (config.chScannerChatEnabled) {
			val detail = if (target.detail.isEmpty() || target.key.startsWith(GROTTO_KEY)) "" else " (${target.detail})"
			Minecraft.getInstance().player?.sendSystemMessage(
				Component.literal("[Xclipsen] ").withStyle(ChatFormatting.DARK_AQUA)
					.append(Component.literal("CH Scanner: ${target.name} at ${coordinates(target.pos)}$detail").withStyle(ChatFormatting.YELLOW)),
			)
		}
		if (config.chScannerTitleEnabled) {
			if (pendingTitles.size >= MAX_PENDING_TITLES) pendingTitles.removeFirst()
			pendingTitles.addLast(target)
		}
	}

	/** One title at a time, so a burst of finds on joining a lobby does not flicker through them. */
	private fun showNextTitle(client: Minecraft, config: BridgeConfig) {
		if (pendingTitles.isEmpty() || tick < nextTitleTick) return
		val target = pendingTitles.removeFirst()
		if (!config.chScannerTitleEnabled || !isGroupShown(config, target.group)) return
		nextTitleTick = tick + TITLE_SPACING_TICKS
		val gui = client.gui.hud
		gui.setTimes(TITLE_FADE_IN_TICKS, TITLE_STAY_TICKS, TITLE_FADE_OUT_TICKS)
		val subtitle = coordinates(target.pos) + if (target.key == ChStructure.DIVAN.name && target.detail.isNotEmpty()) ", ${target.detail}" else ""
		gui.setSubtitle(Component.literal(subtitle).withStyle(ChatFormatting.WHITE))
		gui.setTitle(Component.literal(target.name).withStyle { it.withColor(TextColor.fromRgb(target.color)).withBold(true) })
	}

	/** Rebuilds what [render] draws: the shown groups, their boxes by colour and the label lines with the distance. */
	private fun refreshRender(config: BridgeConfig, playerPos: Vec3) {
		val shown = targets.values.filter { isGroupShown(config, it.group) }
		for (target in shown) {
			if (!target.labeled) continue
			val dx = target.labelPos.x - playerPos.x
			val dy = target.labelPos.y - playerPos.y
			val dz = target.labelPos.z - playerPos.z
			val distance = "${sqrt(dx * dx + dy * dy + dz * dz).toInt()}m"
			val players = if (target.key == ChStructure.DIVAN.name && divanPlayers >= 0) "${MinesOfDivan.playersText(divanPlayers)}, " else ""
			target.distanceLine = if (target.detail.isEmpty()) "$players$distance" else "${target.detail}, $players$distance"
		}
		val tracer = config.chScannerTracerEnabled
		renderBatches = shown.groupBy { it.color to (tracer && it.labeled) }.map { (key, group) ->
			RenderBatch(key.first, key.second, group.map { it.box })
		}
		renderStyle = EspBoxStyle.from(config.chScannerBoxStyle)
		renderTargets = shown
	}

	/**
	 * Counts the other real players (Hypixel's NPCs are version 2 UUIDs) loaded in the Mines of Divan while the player is
	 * near it; players beyond the server's tracking range of about 48 blocks are not loaded, so it is a count of those seen.
	 */
	private fun countDivanPlayers(level: ClientLevel, self: Player) {
		val marker = divanMarker
		if (marker == null || !MinesOfDivan.seesPlayersIn(marker, self.x, self.z)) {
			divanPlayers = -1
			return
		}
		divanPlayers = level.players().count { other ->
			other !== self && other.uuid.version() == REAL_PLAYER_UUID_VERSION && other.isAlive && !other.isSpectator &&
				MinesOfDivan.contains(marker, other.x, other.y, other.z)
		}
	}

	private fun isGroupShown(config: BridgeConfig, group: ChScanGroup): Boolean = when (group) {
		ChScanGroup.CRYSTALS -> config.chScannerCrystalsEnabled
		ChScanGroup.MOB_SPOTS -> config.chScannerMobSpotsEnabled
		ChScanGroup.GROTTOS_AND_DRAGON -> config.chScannerGrottosEnabled
		ChScanGroup.WORM_FISHING -> config.chScannerWormFishingEnabled
	}

	/** A real, fully loaded chunk; null for unloaded ones and for Bobby's cached chunks (a LevelChunk subclass). */
	private fun realChunk(level: ClientLevel, chunkX: Int, chunkZ: Int): LevelChunk? {
		val chunk = level.chunkSource.getChunk(chunkX, chunkZ, ChunkStatus.FULL, false) as? LevelChunk ?: return null
		return chunk.takeIf { it.javaClass === LevelChunk::class.java }
	}

	private fun coordinates(pos: BlockPos): String = "${pos.x}, ${pos.y}, ${pos.z}"

	private val AIR: BlockState get() = Blocks.AIR.defaultBlockState()

	/** The Crystal Hollows lie within blocks 0..1023 of both axes. */
	private const val MIN_CHUNK = 0
	private const val MAX_CHUNK = 63
	private const val SWEEP_INTERVAL_TICKS = 20L
	private const val OFF_ISLAND_RESET_TICKS = 100
	private const val DIVAN_MEASURE_INTERVAL_TICKS = 100L
	/** The field spans about 49 chunks: a pass takes a dozen ticks of about 5000 block reads each. */
	private const val DIVAN_CHUNKS_PER_TICK = 4
	private const val LABEL_INTERVAL_TICKS = 5L
	/** About a millisecond per tick, and at most this many 16x16x16 sections that hold a block worth checking. */
	private const val SCAN_BUDGET_NANOS = 1_000_000L
	private const val MAX_SECTIONS_PER_TICK = 24
	private const val ERROR_LOG_INTERVAL_MS = 30_000L
	private const val MAX_GROTTOS = 32
	private const val MAX_GROTTO_GLASS = 16_384
	private const val MAX_EGGS = 32
	private const val MAX_EGG_CANDIDATES = 2048
	private const val MAX_PENDING_TITLES = 4
	private const val TITLE_SPACING_TICKS = 50L
	private const val TITLE_FADE_IN_TICKS = 5
	private const val TITLE_STAY_TICKS = 40
	private const val TITLE_FADE_OUT_TICKS = 10
	private const val LABEL_LIFT = 1.6
	private const val LABEL_MAX_DISTANCE = 1024.0
	/** Keeps labels readable across the whole island instead of shrinking beyond 48 blocks. */
	private const val LABEL_MAX_SCALE = 64.0
	private const val OPAQUE = 0xFF000000.toInt()
	private const val REAL_PLAYER_UUID_VERSION = 4
	private const val EGG_KEY = "egg:"
	private const val GROTTO_KEY = "grotto:"
	// Feature-local marker colours (Shizo's): light purple grottos, aqua Worm Fishing.
	private const val GROTTO_COLOR = 0xFF55FF
	private const val WORM_COLOR = 0x55FFFF
}
