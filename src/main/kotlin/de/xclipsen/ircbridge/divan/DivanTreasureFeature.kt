package de.xclipsen.ircbridge.divan

import de.xclipsen.ircbridge.ChBlockReader
import de.xclipsen.ircbridge.ChScannerFeature
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.MinesOfDivan
import de.xclipsen.ircbridge.PickobulusHelperFeature
import de.xclipsen.ircbridge.SafariEspRenderer
import de.xclipsen.ircbridge.SkyBlockItemIds
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenWorldRenderUtils
import de.xclipsen.ircbridge.automation.LoadedChunks
import de.xclipsen.ircbridge.automation.travel.Traveler
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory

/**
 * The Metal Detector solver of the Divan Treasure Macro module, shared by the macro and the treasure display: finds the
 * base point B of the Mines of Divan (from [ChScannerFeature.divanMarkerPos], [DivanTreasure.findBase] over the loaded
 * chunks), narrows the 39 spots down from the action bar's `TREASURE` distance ([DivanTreasure.Candidates]), and
 * ignores a dug-up spot until the player is [IGNORE_RELEASE_DISTANCE] blocks away. With Treasure Display on it boxes the
 * solved spot while the Metal Detector is held in the Mines (box, label and tracer cached on ticks). Client thread;
 * reset on world change, disconnect and when the module goes off.
 */
internal object DivanTreasureFeature {
	private val logger = LoggerFactory.getLogger("xclipsen/DivanTreasure")

	/** Feature accent of the treasure box and label: Metal Detector gold. */
	private const val TREASURE_COLOR = 0xFFFFAA00.toInt()
	private const val BASE_RETRY_TICKS = 40L
	private const val IGNORE_CHECK_TICKS = 10L
	/** A dug-up spot counts again once the player is this far from it (Skyblocker). */
	private const val IGNORE_RELEASE_DISTANCE = 10.0
	private const val LABEL_MAX_DISTANCE = 96.0
	private const val LABEL_MAX_SCALE = 8.0
	private const val OFF_ISLAND_RESET_TICKS = 100
	/** [DivanTreasure.findBase] reads up to 20 blocks around the marker, and its barrier walk up to 32 further in +x and +z. */
	private const val SEARCH_MARGIN = 20
	private const val WALK_MARGIN = 32
	private val AIR = Blocks.AIR.defaultBlockState()

	private var level: ClientLevel? = null
	private var marker: BlockPos? = null
	private var tick = 0L
	private var nextBaseTry = 0L
	private var offIslandTicks = 0

	/** B once found in this lobby, else null. */
	var base: BlockPos? = null
		private set
	private var spots: LongArray? = null
	private var candidates: DivanTreasure.Candidates? = null
	private val ignored = BooleanArray(DivanTreasure.SPOT_COUNT)
	/** Tick until which a spot is skipped ([skip]), independent of the distance. */
	private val skippedUntil = LongArray(DivanTreasure.SPOT_COUNT)
	private var rejectedBase: BlockPos? = null
	private var goldSpots = -1

	private var heldStack: ItemStack? = null
	/** The Metal Detector is in the main hand (cached per tick). */
	var holdingDetector = false
		private set
	/** The feet are inside the Mines of Divan (cached per tick). */
	var inMines = false
		private set

	/** The last `TREASURE` distance and the tick it came, or NaN. */
	var lastReading = Double.NaN
		private set
	private var lastReadingTick = -1L

	/** Counts the "You found … with your Metal Detector!" lines of this lobby; the macro waits for it to change. */
	var foundSerial = 0
		private set

	private var renderBoxes: List<AABB> = emptyList()
	private var labelPos: Vec3? = null
	private var renderTracer = false

	val isActive: Boolean get() = marker != null

	/** The Mines of Divan marker while the module is on in the Crystal Hollows and CH Scanner found it, else null. */
	val markerPos: BlockPos? get() = marker

	/** The spots of the found B, else those of B's usual place next to the marker (for the way in only), else null. */
	fun travelSpots(): LongArray? = spots ?: marker?.let { DivanTreasure.spots(DivanTreasure.baseGuess(it)) }

	/** The solved spot (the gold block) or [Long.MIN_VALUE]. */
	val solvedSpot: Long
		get() {
			val index = candidates?.solved ?: -1
			return if (index >= 0) spots!![index] else Long.MIN_VALUE
		}

	val solvedIndex: Int get() = candidates?.solved ?: -1

	/** The spot indices still possible after the readings so far (all when none came yet). */
	fun candidateIndices(): IntArray = candidates?.indices() ?: IntArray(0)

	val samples: Int get() = candidates?.samples ?: 0

	fun spot(index: Int): Long = spots?.getOrNull(index) ?: Long.MIN_VALUE

	fun spotsOrNull(): LongArray? = spots

	fun isIgnored(index: Int): Boolean = ignored.getOrElse(index) { false } || skippedUntil.getOrElse(index) { 0L } > tick

	/** Leaves spot [index] out of the solve for [ticks] (unreachable, or its chest never showed up), and solves afresh. */
	fun skip(index: Int, ticks: Long) {
		if (index !in skippedUntil.indices) return
		skippedUntil[index] = tick + ticks
		candidates?.reset()
	}

	/** A new solve from the next readings (the treasure moved). */
	fun resetCandidates() {
		candidates?.reset()
	}

	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val currentLevel = client.level
		val player = client.player
		if (config == null || !config.divanMacroModuleEnabled || currentLevel == null || player == null) {
			if (level != null) reset()
			return
		}
		if (currentLevel !== level) {
			reset()
			level = currentLevel
		}
		val currentMarker = ChScannerFeature.divanMarkerPos
		if (currentMarker == null || PickobulusHelperFeature.resolveMiningIsland() != IslandType.CRYSTAL_HOLLOWS) {
			// The island reads as unknown for a moment while the tab list is rebuilt: keep the solve through that.
			if (marker != null && ++offIslandTicks >= OFF_ISLAND_RESET_TICKS) {
				reset()
				level = currentLevel
			}
			return
		}
		offIslandTicks = 0
		if (currentMarker != marker) {
			reset()
			level = currentLevel
			marker = currentMarker
		}
		tick++
		if (base == null && tick >= nextBaseTry) resolveBase(currentLevel, currentMarker)
		val stack = player.mainHandItem
		if (stack !== heldStack) {
			heldStack = stack
			holdingDetector = !stack.isEmpty && DivanTools.isMetalDetector(SkyBlockItemIds.of(stack), stack.hoverName.string)
		}
		inMines = MinesOfDivan.contains(currentMarker, player.x, player.y, player.z)
		if (tick % IGNORE_CHECK_TICKS == 0L) releaseIgnored(player.x, player.y, player.z)
		refreshRender(config.divanTreasureDisplayEnabled, config.divanTreasureTracerEnabled)
	}

	/** An action-bar line: a `TREASURE` reading narrows the spots down (only from a still player, see [DivanTreasure.Candidates]). */
	fun onActionBar(text: String) {
		val solver = candidates ?: return
		val distance = DivanTreasure.parseReading(text) ?: return
		val player = Minecraft.getInstance().player ?: return
		lastReading = distance
		lastReadingTick = tick
		if (solver.onReading(distance, player.x, player.y, player.z, ::isIgnored) && solver.solved >= 0 && solver.samples == 2) {
			logger.debug("Divan treasure solved at spot {} after {} readings", solver.solved, solver.samples)
		}
	}

	/** A chat line: Hypixel's find message ignores the dug-up spot and starts a new solve. */
	fun onChat(text: String) {
		if (marker == null || !DivanTreasure.isFoundLine(text)) return
		foundSerial++
		val player = Minecraft.getInstance().player
		val index = solvedIndex.takeIf { it >= 0 } ?: player?.let { nearestSpot(it.x, it.y, it.z) } ?: -1
		if (index >= 0) ignored[index] = true
		candidates?.reset()
	}

	/** The reading at most [maxAgeTicks] old, or NaN. */
	fun freshReading(maxAgeTicks: Long): Double = if (lastReadingTick >= 0 && tick - lastReadingTick <= maxAgeTicks) lastReading else Double.NaN

	/** The spot nearest the feet (index) or -1. */
	fun nearestSpot(x: Double, y: Double, z: Double): Int {
		val all = spots ?: return -1
		var best = -1
		var bestDistance = Double.MAX_VALUE
		for (index in all.indices) {
			val distance = DivanTreasure.readingAt(all[index], x, y, z)
			if (distance < bestDistance) {
				bestDistance = distance
				best = index
			}
		}
		return best
	}

	fun render(context: LevelRenderContext) {
		val boxes = renderBoxes
		if (boxes.isEmpty()) return
		SafariEspRenderer.renderBoxes(context, boxes, TREASURE_COLOR, fill = true, outline = true, tracer = renderTracer)
		labelPos?.let { XclipsenWorldRenderUtils.drawWorldLabel(context, "Treasure", it, LABEL_MAX_DISTANCE, TREASURE_COLOR, LABEL_MAX_SCALE) }
	}

	fun onWorldChange() = reset()

	fun reset() {
		level = null
		marker = null
		base = null
		spots = null
		candidates = null
		ignored.fill(false)
		skippedUntil.fill(0L)
		rejectedBase = null
		goldSpots = -1
		heldStack = null
		holdingDetector = false
		inMines = false
		lastReading = Double.NaN
		lastReadingTick = -1L
		renderBoxes = emptyList()
		labelPos = null
		tick = 0
		nextBaseTry = 0
		offIslandTicks = 0
	}

	/**
	 * B once every chunk its search reads (and every spot's chunk) is loaded, so a barrier walk never stops at an unloaded
	 * chunk; a B whose spots are mostly not gold with room above is taken for a wrong one and tried again later.
	 */
	private fun resolveBase(level: ClientLevel, marker: BlockPos) {
		nextBaseTry = tick + BASE_RETRY_TICKS
		if (!loaded(level, marker.x - SEARCH_MARGIN, marker.z - SEARCH_MARGIN, marker.x + SEARCH_MARGIN + WALK_MARGIN, marker.z + SEARCH_MARGIN + WALK_MARGIN)) return
		val reader = reader(level)
		val found = DivanTreasure.findBase(reader, marker) ?: return
		val all = DivanTreasure.spots(found)
		if (!all.all { LoadedChunks.get(level, BlockPos.getX(it) shr 4, BlockPos.getZ(it) shr 4) != null }) return
		val gold = DivanTreasure.countGoldSpots(reader, all)
		goldSpots = gold
		if (gold * 2 < all.size) {
			if (rejectedBase != found) logger.info("Mines of Divan treasure base {} rejected: only {} of {} spots are gold with room above", found.toShortString(), gold, all.size)
			rejectedBase = found
			return
		}
		base = found
		spots = all
		candidates = DivanTreasure.Candidates(all)
		logger.info("Mines of Divan treasure base at {} ({} of {} spots are gold with room above)", found.toShortString(), gold, all.size)
	}

	private fun loaded(level: ClientLevel, minX: Int, minZ: Int, maxX: Int, maxZ: Int): Boolean {
		for (chunkX in (minX shr 4)..(maxX shr 4)) for (chunkZ in (minZ shr 4)..(maxZ shr 4)) {
			if (LoadedChunks.get(level, chunkX, chunkZ) == null) return false
		}
		return true
	}

	private fun releaseIgnored(x: Double, y: Double, z: Double) {
		val all = spots ?: return
		for (index in ignored.indices) {
			if (ignored[index] && DivanTreasure.readingAt(all[index], x, y, z) > IGNORE_RELEASE_DISTANCE) ignored[index] = false
		}
	}

	private fun refreshRender(display: Boolean, tracer: Boolean) {
		val spot = solvedSpot
		if (!display || !holdingDetector || !inMines || spot == Long.MIN_VALUE) {
			renderBoxes = emptyList()
			labelPos = null
			return
		}
		val x = BlockPos.getX(spot).toDouble()
		val y = BlockPos.getY(spot).toDouble()
		val z = BlockPos.getZ(spot).toDouble()
		renderBoxes = listOf(AABB(x, y, z, x + 1.0, y + 1.0, z + 1.0))
		labelPos = Vec3(x + 0.5, y + 1.6, z + 0.5)
		renderTracer = tracer
	}

	/** Blocks of the chunks the server sent; anything else reads as air. */
	private fun reader(level: ClientLevel): ChBlockReader {
		val mutable = BlockPos.MutableBlockPos()
		var lastKey = Long.MIN_VALUE
		var chunk: LevelChunk? = null
		return ChBlockReader { x, y, z ->
			val key = ChunkPos.pack(x shr 4, z shr 4)
			if (key != lastKey) {
				lastKey = key
				chunk = LoadedChunks.get(level, x shr 4, z shr 4)
			}
			chunk?.getBlockState(mutable.set(x, y, z)) ?: AIR
		}
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Unavailable"
		val solver = candidates
		return "enabled=${config.divanMacroModuleEnabled}, island=${PickobulusHelperFeature.resolveMiningIsland()}, marker=${marker?.toShortString() ?: "-"}, " +
			"base=${base?.toShortString() ?: "-"}, goldSpots=$goldSpots, detector=$holdingDetector, inMines=$inMines, " +
			"reading=${if (lastReading.isNaN()) "-" else lastReading}, samples=${solver?.samples ?: 0}, candidates=${solver?.count ?: 0}, " +
			"solved=${solvedIndex.takeIf { it >= 0 }?.let { "#$it ${Traveler.short(spots!![it])}" } ?: "-"}, ignored=${ignored.count { it }}, skipped=${skippedUntil.count { it > tick }}, rejectedBase=${rejectedBase?.toShortString() ?: "-"}, found=$foundSerial"
	}
}
