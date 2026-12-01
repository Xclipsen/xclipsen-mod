package de.xclipsen.ircbridge

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.Block
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.phys.AABB
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.chunk.LevelChunk
import java.util.ArrayDeque
import java.util.function.Predicate
import net.minecraft.world.item.DyeColor

object PurpleTerracottaHighlightFeature {
	private val geometryBuffers = XclipsenGeometryBuffers()
	private const val BOX_EXPANSION = 0.002
	private const val DEFAULT_COLOR = 0xB06CFF
	private val PURPLE_TERRACOTTA: Block = Blocks.DYED_TERRACOTTA.pick(DyeColor.PURPLE)
	private val TARGET_MATCHER = Predicate<BlockState> { it.block === PURPLE_TERRACOTTA }

	private val highlightedBlocksByChunk = linkedMapOf<ChunkPos, Set<BlockPos>>()
	private val scanQueue = ArrayDeque<ChunkPos>()
	private var trackedChunks: Set<ChunkPos> = emptySet()
	private var lastWorld: ClientLevel? = null
	private var lastCenter: ChunkPos? = null
	private var lastRadius = -1
	private var ticksUntilRefresh = 0
	// Island check and parsed color are cached so render does no string work per frame.
	private var onEndIsland = false
	private var colorCached = false
	private var cachedColorHex: String? = null
	private var cachedRed = 0f
	private var cachedGreen = 0f
	private var cachedBlue = 0f

	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val world = client.level
		val player = client.player
		if (
			config == null ||
			world == null ||
			player == null ||
			!config.purpleTerracottaHighlightModuleEnabled ||
			!LocationTracker.isOnEndIsland
		) {
			onEndIsland = false
			clear()
			return
		}
		onEndIsland = true

		if (world !== lastWorld) {
			clear()
			lastWorld = world
		}

		val center = ChunkPos.containing(player.blockPosition())
		val radius = resolveScanRadiusChunks(client)
		if (center != lastCenter || radius != lastRadius) {
			rebuildTrackedChunks(center, radius)
		}

		if (scanQueue.isEmpty() && ticksUntilRefresh-- <= 0) {
			scanQueue.addAll(trackedChunks)
			ticksUntilRefresh = FULL_REFRESH_INTERVAL_TICKS
		}
		repeat(SCAN_BUDGET_CHUNKS_PER_TICK) {
			val chunkPos = scanQueue.pollFirst() ?: return@repeat
			if (!world.hasChunk(chunkPos.x, chunkPos.z)) {
				highlightedBlocksByChunk.remove(chunkPos)
				return@repeat
			}
			val chunk = world.chunkSource.getChunk(chunkPos.x, chunkPos.z, ChunkStatus.FULL, false)
			if (chunk == null) {
				highlightedBlocksByChunk.remove(chunkPos)
			} else {
				highlightedBlocksByChunk[chunkPos] = collectChunkHighlights(chunk)
			}
		}
	}

	fun onWorldChange() {
		clear()
		lastWorld = null
	}

	/** Rescans a tracked chunk next tick when purple terracotta appears or disappears in it. */
	fun onBlockStateChanged(pos: BlockPos, oldState: BlockState, newState: BlockState) {
		if (oldState.block !== PURPLE_TERRACOTTA && newState.block !== PURPLE_TERRACOTTA) return
		val chunkPos = ChunkPos.containing(pos)
		if (chunkPos !in trackedChunks || scanQueue.peekFirst() == chunkPos) return
		scanQueue.remove(chunkPos)
		scanQueue.addFirst(chunkPos)
	}

	fun statusLine(): String {
		val enabled = XclipsenIrcBridgeClient.instance?.config()?.purpleTerracottaHighlightModuleEnabled == true
		return "enabled=$enabled, onEnd=${LocationTracker.isOnEndIsland}, highlighted=${highlightedCount()}, " +
			"cachedChunks=${highlightedBlocksByChunk.size}, queuedChunks=${scanQueue.size}"
	}

	fun render(context: LevelRenderContext) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!config.purpleTerracottaHighlightModuleEnabled || !onEndIsland || highlightedBlocksByChunk.isEmpty()) {
			return
		}

		val colorHex = config.purpleTerracottaHighlightColorHex
		if (!colorCached || colorHex != cachedColorHex) {
			val color = ClientColor.parseRgb(colorHex) ?: DEFAULT_COLOR
			val (red, green, blue) = ClientColor.rgbFloatChannels(color)
			cachedRed = red
			cachedGreen = green
			cachedBlue = blue
			cachedColorHex = colorHex
			colorCached = true
		}
		val redFloat = cachedRed
		val greenFloat = cachedGreen
		val blueFloat = cachedBlue
		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		val consumers = geometryBuffers.begin(context)

		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		val fillLayer = net.minecraft.client.render.XclipsenRenderLayers.getXrayFill()
		val fillConsumer = consumers.getBuffer(fillLayer)
		val frustum = context.gameRenderer().mainCamera().cullFrustum
		for (positions in highlightedBlocksByChunk.values) {
			for (pos in positions) {
				val box = highlightBox(pos)
				if (frustum.isVisible(box)) {
					drawHighlight(matrices, fillConsumer, box, redFloat, greenFloat, blueFloat)
				}
			}
		}
		matrices.popPose()
	}

	private fun clear() {
		highlightedBlocksByChunk.clear()
		scanQueue.clear()
		trackedChunks = emptySet()
		lastCenter = null
		lastRadius = -1
		ticksUntilRefresh = 0
	}

	private fun resolveScanRadiusChunks(client: Minecraft): Int {
		return client.options.renderDistance().get().coerceIn(2, 32)
	}

	private fun rebuildTrackedChunks(center: ChunkPos, radiusChunks: Int) {
		val updated = buildSet {
			for (chunkX in (center.x - radiusChunks)..(center.x + radiusChunks)) {
				for (chunkZ in (center.z - radiusChunks)..(center.z + radiusChunks)) {
					add(ChunkPos(chunkX, chunkZ))
				}
			}
		}
		highlightedBlocksByChunk.keys.retainAll(updated)
		val previous = trackedChunks
		trackedChunks = updated
		lastCenter = center
		lastRadius = radiusChunks
		// Scan chunks that just entered range first, then continue the pending queue instead of restarting it.
		val pending = scanQueue.filter { it in updated }
		scanQueue.clear()
		scanQueue.addAll(updated.filterNot(previous::contains).sortedBy { chunk ->
			val dx = chunk.x - center.x
			val dz = chunk.z - center.z
			dx * dx + dz * dz
		})
		scanQueue.addAll(pending)
		ticksUntilRefresh = FULL_REFRESH_INTERVAL_TICKS
	}

	private fun collectChunkHighlights(chunk: LevelChunk): Set<BlockPos> {
		val result = linkedSetOf<BlockPos>()
		val sections = chunk.sections
		val chunkPos = chunk.pos

		for (sectionIndex in sections.indices) {
			val section = sections[sectionIndex]
			if (!shouldScanSection(section)) {
				continue
			}

			val baseY = chunk.getSectionYFromSectionIndex(sectionIndex) * 16
			for (x in 0 until 16) {
				for (y in 0 until 16) {
					for (z in 0 until 16) {
						if (section.getBlockState(x, y, z).block !== PURPLE_TERRACOTTA) {
							continue
						}

						result += BlockPos(chunkPos.minBlockX + x, baseY + y, chunkPos.minBlockZ + z)
					}
				}
			}
		}
		return result
	}

	private fun highlightedCount(): Int = highlightedBlocksByChunk.values.sumOf(Set<BlockPos>::size)

	private fun shouldScanSection(section: LevelChunkSection): Boolean {
		return !section.hasOnlyAir() && section.maybeHas(TARGET_MATCHER)
	}

	private fun drawHighlight(
		matrices: com.mojang.blaze3d.vertex.PoseStack,
		fillConsumer: com.mojang.blaze3d.vertex.VertexConsumer,
		box: AABB,
		red: Float,
		green: Float,
		blue: Float,
	) {
		XclipsenWorldRenderUtils.drawFilledBox(
			matrices.last(),
			fillConsumer,
			box.minX.toFloat(),
			box.minY.toFloat(),
			box.minZ.toFloat(),
			box.maxX.toFloat(),
			box.maxY.toFloat(),
			box.maxZ.toFloat(),
			red,
			green,
			blue,
			0.12f,
		)
	}

	private fun highlightBox(pos: BlockPos): AABB =
		AABB(
			pos.x.toDouble() - BOX_EXPANSION,
			pos.y.toDouble() - BOX_EXPANSION,
			pos.z.toDouble() - BOX_EXPANSION,
			pos.x.toDouble() + 1.0 + BOX_EXPANSION,
			pos.y.toDouble() + 1.0 + BOX_EXPANSION,
			pos.z.toDouble() + 1.0 + BOX_EXPANSION,
		)

	private const val SCAN_BUDGET_CHUNKS_PER_TICK = 8
	private const val FULL_REFRESH_INTERVAL_TICKS = 100

}
