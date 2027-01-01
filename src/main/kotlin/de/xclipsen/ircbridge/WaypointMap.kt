package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.material.MapColor
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Top-down terrain of the client world for the waypoint map, one pixel per block in a 1024×1024 texture around the
 * viewed area. Columns come from chunks the client holds, including Bobby's cached chunks, which it serves through the
 * same chunk cache. Chunks are colored incrementally within a per-frame budget, cached until the view leaves the texture
 * area or the world changes, and the texture is uploaded at most every [UPLOAD_INTERVAL_MS] while it fills.
 */
internal object WaypointMapTerrain {
	const val SIZE = 1024
	private const val CHUNKS = SIZE / 16
	private const val CHUNKS_PER_FRAME = 24
	private const val CHUNK_CHECKS_PER_FRAME = 4096
	private const val UPLOAD_INTERVAL_MS = 120L
	/** Columns without blocks stay transparent so the map background and grid show through. */
	private const val VOID_PIXEL = 0
	private val TEXTURE_ID: Identifier = Identifier.fromNamespaceAndPath("xclipsen", "waypoint_map/terrain")

	private var texture: DynamicTexture? = null
	private var levelRef: WeakReference<ClientLevel>? = null
	private var originChunkX = 0
	private var originChunkZ = 0
	private val done = BooleanArray(CHUNKS * CHUNKS)
	private val doneScratch = BooleanArray(CHUNKS * CHUNKS)
	/** Second image for shifting painted terrain when the texture area moves. */
	private var scratch: NativeImage? = null
	private var dirty = false
	private var lastUploadMs = 0L
	private val mutable = BlockPos.MutableBlockPos()
	private val heights = IntArray(16)

	val originX: Int get() = originChunkX * 16
	val originZ: Int get() = originChunkZ * 16

	/** Fills chunks inside the visible block rectangle (nearest to its centre first) and uploads the texture when due. */
	fun prepare(level: ClientLevel, minX: Double, minZ: Double, maxX: Double, maxZ: Double) {
		val tex = ensureTexture()
		if (levelRef?.get() !== level) {
			levelRef = WeakReference(level)
			recenter(tex, ((minX + maxX) / 2).toInt(), ((minZ + maxZ) / 2).toInt(), keepPainted = false)
		}
		val centerX = (minX + maxX) / 2
		val centerZ = (minZ + maxZ) / 2
		// Recenter once the view centre leaves the middle half of the texture area.
		if (abs(centerX - (originX + SIZE / 2)) > SIZE / 4 || abs(centerZ - (originZ + SIZE / 2)) > SIZE / 4) {
			recenter(tex, centerX.toInt(), centerZ.toInt(), keepPainted = true)
		}
		val fromX = max(floor(minX / 16).toInt(), originChunkX)
		val fromZ = max(floor(minZ / 16).toInt(), originChunkZ)
		val toX = min(floor(maxX / 16).toInt(), originChunkX + CHUNKS - 1)
		val toZ = min(floor(maxZ / 16).toInt(), originChunkZ + CHUNKS - 1)
		if (fromX <= toX && fromZ <= toZ) fillRings(level, tex, fromX, fromZ, toX, toZ, floor(centerX / 16).toInt(), floor(centerZ / 16).toInt())
		val now = System.currentTimeMillis()
		if (dirty && now - lastUploadMs >= UPLOAD_INTERVAL_MS) {
			tex.upload()
			dirty = false
			lastUploadMs = now
		}
	}

	/** Draws the terrain for the block rectangle starting at [minX]/[minZ] scaled by [scale] pixels per block. */
	fun draw(context: GuiGraphicsExtractor, left: Int, top: Int, right: Int, bottom: Int, minX: Double, minZ: Double, scale: Double) {
		texture ?: return
		val maxX = minX + (right - left) / scale
		val maxZ = minZ + (bottom - top) / scale
		val fromX = max(minX, originX.toDouble())
		val fromZ = max(minZ, originZ.toDouble())
		val toX = min(maxX, (originX + SIZE).toDouble())
		val toZ = min(maxZ, (originZ + SIZE).toDouble())
		if (fromX >= toX || fromZ >= toZ) return
		val x0 = left + ((fromX - minX) * scale).roundToInt()
		val y0 = top + ((fromZ - minZ) * scale).roundToInt()
		val x1 = left + ((toX - minX) * scale).roundToInt()
		val y1 = top + ((toZ - minZ) * scale).roundToInt()
		if (x1 <= x0 || y1 <= y0) return
		// UVs of the exact pixel edges so the terrain lines up with the waypoints at any zoom.
		val u0 = ((minX + (x0 - left) / scale - originX) / SIZE).toFloat()
		val u1 = ((minX + (x1 - left) / scale - originX) / SIZE).toFloat()
		val v0 = ((minZ + (y0 - top) / scale - originZ) / SIZE).toFloat()
		val v1 = ((minZ + (y1 - top) / scale - originZ) / SIZE).toFloat()
		context.blit(TEXTURE_ID, x0, y0, x1, y1, u0, u1, v0, v1)
	}

	/** Surface block y of a loaded column, or null when its chunk is not loaded or the column is void. */
	fun surfaceY(level: ClientLevel, x: Int, z: Int): Int? {
		val chunk = level.chunkSource.getChunk(x shr 4, z shr 4, ChunkStatus.FULL, false) ?: return null
		return topBlock(level, chunk, x, z).takeIf { it >= level.minY }
	}

	/** Releases the texture and cache (world change, shutdown). */
	fun reset() {
		levelRef = null
		done.fill(false)
		dirty = false
		scratch?.close()
		scratch = null
		val owned = texture ?: return
		texture = null
		Minecraft.getInstance().textureManager.release(TEXTURE_ID)
		owned.close()
	}

	private fun ensureTexture(): DynamicTexture {
		texture?.let { return it }
		val created = DynamicTexture({ "Xclipsen waypoint map" }, SIZE, SIZE, true)
		created.pixels.fillRect(0, 0, SIZE, SIZE, 0)
		Minecraft.getInstance().textureManager.register(TEXTURE_ID, created)
		texture = created
		done.fill(false)
		return created
	}

	/**
	 * Moves the texture area so it centres on [centerX]/[centerZ]. With [keepPainted], chunks that stay inside the area are
	 * shifted along instead of repainted, so panning never blanks the map.
	 */
	private fun recenter(tex: DynamicTexture, centerX: Int, centerZ: Int, keepPainted: Boolean) {
		val newX = Math.floorDiv(centerX - SIZE / 2, 16)
		val newZ = Math.floorDiv(centerZ - SIZE / 2, 16)
		val dx = newX - originChunkX
		val dz = newZ - originChunkZ
		val image = tex.pixels
		if (keepPainted && abs(dx) < CHUNKS && abs(dz) < CHUNKS) {
			val buffer = scratch ?: NativeImage(SIZE, SIZE, true).also { scratch = it }
			buffer.fillRect(0, 0, SIZE, SIZE, 0)
			val width = CHUNKS - abs(dx)
			val height = CHUNKS - abs(dz)
			val srcX = max(dx, 0)
			val srcZ = max(dz, 0)
			val dstX = max(-dx, 0)
			val dstZ = max(-dz, 0)
			image.copyRect(buffer, srcX * 16, srcZ * 16, dstX * 16, dstZ * 16, width * 16, height * 16, false, false)
			image.copyFrom(buffer)
			doneScratch.fill(false)
			for (i in 0 until width) {
				for (j in 0 until height) doneScratch[(dstX + i) * CHUNKS + dstZ + j] = done[(srcX + i) * CHUNKS + srcZ + j]
			}
			doneScratch.copyInto(done)
		} else {
			done.fill(false)
			image.fillRect(0, 0, SIZE, SIZE, 0)
		}
		originChunkX = newX
		originChunkZ = newZ
		dirty = true
		// Upload this frame: the old pixels must not be drawn with the new origin.
		lastUploadMs = 0L
	}

	/** Walks square ring perimeters around the centre chunk so the area under the cursor fills first. */
	private fun fillRings(level: ClientLevel, tex: DynamicTexture, fromX: Int, fromZ: Int, toX: Int, toZ: Int, centerX: Int, centerZ: Int) {
		val cx = centerX.coerceIn(fromX, toX)
		val cz = centerZ.coerceIn(fromZ, toZ)
		val maxRing = max(max(cx - fromX, toX - cx), max(cz - fromZ, toZ - cz))
		budgetBuilt = 0
		budgetChecks = 0
		for (ring in 0..maxRing) {
			if (ring == 0) {
				if (!visit(level, tex, cx, cz, fromX, fromZ, toX, toZ)) return
				continue
			}
			for (d in -ring..ring) {
				if (!visit(level, tex, cx + d, cz - ring, fromX, fromZ, toX, toZ)) return
				if (!visit(level, tex, cx + d, cz + ring, fromX, fromZ, toX, toZ)) return
			}
			for (d in -ring + 1 until ring) {
				if (!visit(level, tex, cx - ring, cz + d, fromX, fromZ, toX, toZ)) return
				if (!visit(level, tex, cx + ring, cz + d, fromX, fromZ, toX, toZ)) return
			}
		}
	}

	private var budgetBuilt = 0
	private var budgetChecks = 0

	/** Paints one chunk if it is in range, not yet painted and loaded; false once this frame's budget is spent. */
	private fun visit(level: ClientLevel, tex: DynamicTexture, chunkX: Int, chunkZ: Int, fromX: Int, fromZ: Int, toX: Int, toZ: Int): Boolean {
		if (chunkX !in fromX..toX || chunkZ !in fromZ..toZ) return true
		val index = (chunkX - originChunkX) * CHUNKS + (chunkZ - originChunkZ)
		if (done[index]) return true
		if (++budgetChecks > CHUNK_CHECKS_PER_FRAME) return false
		val chunk = level.chunkSource.getChunk(chunkX, chunkZ, ChunkStatus.FULL, false) ?: return true
		paintChunk(level, tex, chunk, chunkX, chunkZ)
		done[index] = true
		dirty = true
		return ++budgetBuilt < CHUNKS_PER_FRAME
	}

	private fun paintChunk(level: ClientLevel, tex: DynamicTexture, chunk: LevelChunk, chunkX: Int, chunkZ: Int) {
		val image = tex.pixels
		val baseX = chunkX * 16
		val baseZ = chunkZ * 16
		val pixelX = baseX - originX
		val pixelZ = baseZ - originZ
		// Row heights of the previous (northern) row; the first row compares with itself.
		for (lx in 0 until 16) heights[lx] = topBlock(level, chunk, baseX + lx, baseZ)
		for (lz in 0 until 16) {
			for (lx in 0 until 16) {
				val x = baseX + lx
				val z = baseZ + lz
				val y = if (lz == 0) heights[lx] else topBlock(level, chunk, x, z)
				val north = heights[lx]
				heights[lx] = y
				val color = columnColor(level, chunk, x, y, z, y - north)
				image.setPixel(pixelX + lx, pixelZ + lz, color)
			}
		}
	}

	private fun topBlock(level: ClientLevel, chunk: LevelChunk, x: Int, z: Int): Int {
		val fromMap = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x and 15, z and 15)
		if (fromMap >= level.minY) return fromMap
		// Empty heightmap: void, or a chunk whose heightmap was not sent. Only non-empty sections are scanned, so void is free.
		val sections = chunk.sections
		for (index in sections.indices.reversed()) {
			val section = sections[index]
			if (section.hasOnlyAir()) continue
			val baseY = chunk.getSectionYFromSectionIndex(index) shl 4
			for (localY in 15 downTo 0) {
				if (!section.getBlockState(x and 15, localY, z and 15).isAir) return baseY + localY
			}
		}
		return level.minY - 1
	}

	private fun columnColor(level: ClientLevel, chunk: LevelChunk, x: Int, y: Int, z: Int, slope: Int): Int {
		if (y < level.minY) return VOID_PIXEL
		var yy = y
		var color = MapColor.NONE
		var steps = 0
		while (yy > level.minY && steps++ < 8) {
			val state = chunk.getBlockState(mutable.set(x, yy, z))
			color = state.getMapColor(level, mutable)
			if (color != MapColor.NONE) break
			yy--
		}
		if (color == MapColor.NONE) return VOID_PIXEL
		val brightness = when {
			slope > 0 -> MapColor.Brightness.HIGH
			slope < 0 -> MapColor.Brightness.LOW
			else -> MapColor.Brightness.NORMAL
		}
		return color.calculateARGBColor(brightness) or 0xFF000000.toInt()
	}
}

/**
 * Interactive top-down map of the waypoint groups of one island: terrain (when the island is the one you are on),
 * route lines, numbered points, your position and heading. Click selects, double-click edits or adds a point, dragging a
 * point of the selected group (or the marked ones together) moves it on X/Z, or into another group when it is dropped on
 * the list; Alt drags a copy. Dragging the selected route's line pulls a new point out of it, Shift+drag marks the points
 * in a frame, any other drag pans, the wheel zooms around the cursor and right-click opens the host's menus.
 * In order-pick mode, clicking the points of one group in turn numbers them; right-click takes the last one back, and
 * Finish and Cancel buttons sit in the map's top-right corner. It is drawn as the Waypoints screen's detail canvas in
 * the Nebula tokens: the accent colours the active route, the rest stays neutral.
 */
internal class WaypointMapView(private val host: Host) {
	interface Host {
		/** Groups of the shown island with their indices in the working list. */
		fun mapGroups(): List<Pair<Int, XclipsenWaypointGroup>>
		fun selectedGroupIndex(): Int
		fun selectedWaypointIndex(): Int
		fun select(groupIndex: Int, waypointIndex: Int)
		fun edit(groupIndex: Int, waypointIndex: Int)
		/** True while that point is one of several marked ones. */
		fun isMarked(groupIndex: Int, waypointIndex: Int): Boolean
		/** Ctrl+click: the point joins or leaves the marked ones. */
		fun toggleMark(groupIndex: Int, waypointIndex: Int)
		/** Marks exactly these points (group and waypoint indices). */
		fun markPoints(points: List<Pair<Int, Int>>)
		/** Moves the point, or with it all marked ones, by [dx], [dz] blocks; with [copy] copies go there instead. */
		fun movePoints(groupIndex: Int, waypointIndex: Int, dx: Int, dz: Int, copy: Boolean)
		/** A new point pulled out of the route before [index] (its size: after the last one). */
		fun insertPoint(groupIndex: Int, index: Int, blockX: Int, blockZ: Int)
		/** A new point in the selected group. */
		fun addPoint(blockX: Int, blockZ: Int)
		fun openWaypointMenu(groupIndex: Int, waypointIndex: Int, mouseX: Int, mouseY: Int)
		fun openMapMenu(blockX: Int, blockZ: Int, surfaceY: Int?, mouseX: Int, mouseY: Int)
		/** True when the shown island is the one the player is on, so client terrain and position apply. */
		fun showsCurrentWorld(): Boolean
		/** Live route position of the ordered group at [groupIndex] in the working list, or null. */
		fun routeProgress(groupIndex: Int): Int?
		fun etherwarpRgb(): Int

		/** The waypoint the etherwarp keybind would warp to next in that group's live route (it skips missing blocks), or null. */
		fun nextEtherwarpIndex(groupIndex: Int): Int?
		/** Order-pick mode: every point of the group has been clicked, or Finish was pressed. */
		fun onOrderPickComplete()
		/** Order-pick mode: Cancel was pressed. */
		fun onOrderPickCancel()
		/** Order-pick mode: a point was picked or taken back. */
		fun onOrderPickChanged()
		/** Starts picking the order of the selected group on the map. */
		fun startOrderPick()
		/** Whether the selected group has points to put in order. */
		fun canPickOrder(): Boolean
		/** Opens a list to choose one of several stacked points. */
		fun openChooser(items: List<XclipsenContextMenu.Entry>, mouseX: Int, mouseY: Int)
	}

	private class ViewButton(val label: String, val enabled: () -> Boolean, val action: () -> Unit) {
		var left = 0
		var right = 0
	}

	private data class Hit(val groupIndex: Int, val waypointIndex: Int)

	/** A piece of the selected route between two of its points; a point pulled out of it goes before [insertAt]. */
	private class RouteSegment(val groupIndex: Int, val from: XclipsenWaypoint, val to: XclipsenWaypoint, val insertAt: Int)

	private var centerX = 0.0
	private var centerZ = 0.0
	private var scale = 1.0
	private var initialized = false
	private var bounds = XclipsenPickerBounds(0, 0, 0, 0)
	private var panning = false
	private var pressX = 0.0
	private var pressY = 0.0
	private var pressHit: Hit? = null
	private var draggingPoint = false
	private var dragX = 0.0
	private var dragZ = 0.0
	/** The route piece under the pressed button; it becomes a new point once the pointer moved. */
	private var pressSegment: RouteSegment? = null
	private var pullingPoint = false
	/** A frame is being drawn from the press to ([frameX], [frameY]). */
	private var framing = false
	private var frameX = 0.0
	private var frameY = 0.0
	private var lastEmptyClickX = 0.0
	private var lastEmptyClickY = 0.0
	private var lastWheelZoomMs = 0L
	private var lastClickHit: Hit? = null
	private val rgbCache = HashMap<String, Int>()
	// The hover tooltip and the cursor coordinates, formatted only when what they show changes.
	private var tooltipKey = Long.MIN_VALUE
	private var tooltipState = 0L
	private val tooltipLines = ArrayList<String>()
	private var cursorBlockX = Int.MIN_VALUE
	private var cursorBlockZ = Int.MIN_VALUE
	private var cursorText = ""
	/** The view buttons in the top-left corner: your position, the whole group, its order. */
	private val viewButtons = listOf(
		ViewButton("Me", { host.showsCurrentWorld() }) { centerOnPlayer() },
		ViewButton("Fit group", { true }) { centerOnSelection() },
		ViewButton("Set order", { host.canPickOrder() }) { host.startOrderPick() },
	)
	// Order-pick overlay buttons (top-right of the map), laid out per draw.
	private var finishLeft = 0
	private var cancelLeft = 0
	private var overlayTop = 0
	private var finishWidth = 0
	private var cancelWidth = 0
	/** Group whose order is being picked by clicking its points, or -1. */
	var orderGroupIndex = -1
		private set
	private val orderPicked = ArrayList<XclipsenWaypoint>()
	/** New position of each picked waypoint (by identity), so drawing does not search the picked list. */
	private val orderPosition = java.util.IdentityHashMap<XclipsenWaypoint, Int>()
	/** Points sharing one block column (same X/Z, any height), keyed by [column]; only columns with two or more points. */
	private val stacks = HashMap<Long, ArrayList<Hit>>()
	/** Fan slot of each stacked point, keyed by [pointKey]; the highest point gets slot 0. */
	private val stackSlot = HashMap<Long, Int>()
	private var stackSignature = Long.MIN_VALUE
	private var drawOrderSource: List<Pair<Int, XclipsenWaypointGroup>>? = null
	private var drawOrderSelected = Int.MIN_VALUE
	private var drawOrderCache: List<Pair<Int, XclipsenWaypointGroup>> = emptyList()
	/** Column whose stack is fanned out around its position, or [NO_COLUMN]. */
	private var expandedColumn = NO_COLUMN

	/** True while a point, a route line or a frame is being dragged. */
	val isDragging: Boolean get() = draggingPoint || pullingPoint || framing

	val isPickingOrder: Boolean get() = orderGroupIndex >= 0
	val pickedOrder: List<XclipsenWaypoint> get() = orderPicked

	fun startOrderPick(groupIndex: Int) {
		cancelInteraction()
		orderGroupIndex = groupIndex
		orderPicked.clear()
		orderPosition.clear()
	}

	fun stopOrderPick() {
		orderGroupIndex = -1
		orderPicked.clear()
		orderPosition.clear()
	}

	/** Takes the last picked point back; false when nothing is picked. */
	fun undoOrderPick(): Boolean {
		if (orderPicked.isEmpty()) return false
		orderPosition.remove(orderPicked.removeAt(orderPicked.lastIndex))
		host.onOrderPickChanged()
		return true
	}

	/** Goes on with a drag that came from the list: the point (with it all marked ones) now follows the pointer here. */
	fun startPointDrag(groupIndex: Int, waypointIndex: Int, mouseX: Double, mouseY: Double): Boolean {
		if (isPickingOrder) return false
		cancelInteraction()
		pressHit = Hit(groupIndex, waypointIndex)
		draggingPoint = true
		dragX = screenToBlockX(mouseX)
		dragZ = screenToBlockZ(mouseY)
		return true
	}

	fun centerOnPlayer(): Boolean {
		val player = Minecraft.getInstance().player ?: return false
		if (!host.showsCurrentWorld()) return false
		centerX = player.x
		centerZ = player.z
		return true
	}

	/** Fits the view to the selected group (or all shown groups), falling back to the player. */
	fun centerOnSelection() {
		val selected = host.selectedGroupIndex()
		val groups = host.mapGroups()
		val points = (groups.firstOrNull { it.first == selected }?.second?.waypoints?.takeIf { it.isNotEmpty() }
			?: groups.flatMap { it.second.waypoints })
		if (points.isEmpty()) {
			centerOnPlayer()
			return
		}
		val minX = points.minOf { it.x }
		val maxX = points.maxOf { it.x }
		val minZ = points.minOf { it.z }
		val maxZ = points.maxOf { it.z }
		centerX = (minX + maxX) / 2.0 + 0.5
		centerZ = (minZ + maxZ) / 2.0 + 0.5
		val width = (bounds.right - bounds.left).coerceAtLeast(MIN_FIT_SIZE)
		val height = (bounds.bottom - bounds.top).coerceAtLeast(MIN_FIT_SIZE)
		// The points fit below the strip of view buttons.
		val strip = if (height > MIN_FIT_SIZE + BUTTON_STRIP) BUTTON_STRIP else 0
		scale = min(width / (maxX - minX + FIT_PADDING_BLOCKS).toDouble(), (height - strip) / (maxZ - minZ + FIT_PADDING_BLOCKS).toDouble())
			.coerceIn(MIN_SCALE, MAX_SCALE)
		centerZ -= strip / 2.0 / scale
	}

	fun draw(context: GuiGraphicsExtractor, font: Font, area: XclipsenPickerBounds, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int) {
		bounds = area
		if (!initialized && area.right > area.left) {
			initialized = true
			centerOnSelection()
		}
		val left = area.left
		val top = area.top
		val right = area.right
		val bottom = area.bottom
		// The active route takes the accent; inactive routes and loop steps stay neutral.
		val routeActive = (ROUTE_ACTIVE_ALPHA shl 24) or (accent.hover and RGB_MASK)
		val routeLoopActive = (ROUTE_LOOP_ACTIVE_ALPHA shl 24) or (accent.hover and RGB_MASK)
		XclipsenShapes.roundedRect(context, left, top, right, bottom, XclipsenUiTokens.RADIUS_CARD, XclipsenUiTokens.NEBULA_INPUT)
		context.enableScissor(left + 1, top + 1, right - 1, bottom - 1)
		val minX = centerX - (right - left) / 2.0 / scale
		val minZ = centerZ - (bottom - top) / 2.0 / scale
		val maxX = minX + (right - left) / scale
		val maxZ = minZ + (bottom - top) / scale
		val level = Minecraft.getInstance().level
		val terrain = host.showsCurrentWorld() && level != null
		if (terrain) {
			WaypointMapTerrain.prepare(level, minX, minZ, maxX, maxZ)
			WaypointMapTerrain.draw(context, left, top, right, bottom, minX, minZ, scale)
		}
		drawGrid(context, font, left, top, right, bottom, minX, minZ, maxX, maxZ, faint = terrain)

		val selectedGroup = host.selectedGroupIndex()
		val selectedWaypoint = host.selectedWaypointIndex()
		val etherwarpRgb = host.etherwarpRgb()
		val groups = host.mapGroups()
		updateStacks(groups)
		if (!draggingPoint) updateExpansion(area, mouseX, mouseY, minX, minZ)
		// Route lines first, then the points on top; the selected group last so it stays readable. The selected route has
		// its own dot budget so other routes can never crowd it out.
		val ordered = drawOrder(groups, selectedGroup)
		var otherDots = 0
		if (isPickingOrder) {
			// The picked order so far, as the new route will run.
			for (index in 1 until orderPicked.size) {
				val from = orderPicked[index - 1]
				val to = orderPicked[index]
				dottedLine(
					context,
					screenX(from.x + 0.5, minX), screenY(from.z + 0.5, minZ),
					screenX(to.x + 0.5, minX), screenY(to.z + 0.5, minZ),
					routeActive, MAX_LINE_DOTS,
				)
			}
		}
		for ((groupIndex, group) in ordered) {
			if (!group.ordered || group.waypoints.size < 2) continue
			if (isPickingOrder && groupIndex == orderGroupIndex) continue
			val active = groupIndex == selectedGroup && !isPickingOrder
			val color = if (active) routeActive else ROUTE_INACTIVE
			// A hop between two etherwarp points is one warp of a chain: drawn denser and in the etherwarp color.
			fun segmentColor(base: Int, from: XclipsenWaypoint, to: XclipsenWaypoint): Int =
				if (from.etherwarpChain && to.etherwarp) (base and ALPHA_MASK) or (etherwarpRgb and 0xFFFFFF) else base
			fun spacing(from: XclipsenWaypoint, to: XclipsenWaypoint): Double = if (from.etherwarpChain && to.etherwarp) CHAIN_DOT_SPACING else DOT_SPACING
			var activeDots = 0
			// Same path as the in-world route: consecutive enabled waypoints, skipping disabled ones.
			var previous = -1
			for ((index, waypoint) in group.waypoints.withIndex()) {
				if (!waypoint.enabled) continue
				if (previous >= 0) {
					val from = group.waypoints[previous]
					val budget = if (active) MAX_LINE_DOTS - activeDots else MAX_LINE_DOTS - otherDots
					val drawn = dottedLine(
						context,
						screenX(pointX(groupIndex, previous, from), minX), screenY(pointZ(groupIndex, previous, from), minZ),
						screenX(pointX(groupIndex, index, waypoint), minX), screenY(pointZ(groupIndex, index, waypoint), minZ),
						segmentColor(color, from, waypoint), budget, spacing(from, waypoint),
					)
					if (active) activeDots += drawn else otherDots += drawn
				}
				previous = index
			}
			// Routes loop back to their first enabled point after the last one; show that closing step fainter.
			val first = group.waypoints.indexOfFirst(XclipsenWaypoint::enabled)
			if (first >= 0 && previous > first && group.waypoints.count(XclipsenWaypoint::enabled) > 2) {
				val from = group.waypoints[previous]
				val to = group.waypoints[first]
				val budget = if (active) MAX_LINE_DOTS - activeDots else MAX_LINE_DOTS - otherDots
				val drawn = dottedLine(
					context,
					screenX(pointX(groupIndex, previous, from), minX), screenY(pointZ(groupIndex, previous, from), minZ),
					screenX(pointX(groupIndex, first, to), minX), screenY(pointZ(groupIndex, first, to), minZ),
					segmentColor(if (active) routeLoopActive else ROUTE_LOOP_INACTIVE, from, to), budget, spacing(from, to),
				)
				if (active) activeDots += drawn else otherDots += drawn
			}
		}
		var hovered: Hit? = null
		var hoveredDistance = Double.MAX_VALUE
		for ((groupIndex, group) in ordered) {
			val picking = isPickingOrder && groupIndex == orderGroupIndex
			val active = if (isPickingOrder) picking else groupIndex == selectedGroup
			val progress = if (group.ordered && !isPickingOrder) host.routeProgress(groupIndex) else null
			val nextEtherwarp = if (progress != null) host.nextEtherwarpIndex(groupIndex) ?: -1 else -1
			for ((index, waypoint) in group.waypoints.withIndex()) {
				val baseX = screenX(pointX(groupIndex, index, waypoint), minX)
				val baseY = screenY(pointZ(groupIndex, index, waypoint), minZ)
				val stacked = stackSlot.containsKey(pointKey(groupIndex, index))
				val fanned = stacked && isFanned(groupIndex, index, waypoint)
				val sx = if (fanned) baseX + fanDx(groupIndex, index, waypoint) else baseX
				val sy = if (fanned) baseY + fanDy(groupIndex, index, waypoint) else baseY
				if (sx < left - 8 || sx > right + 8 || sy < top - 8 || sy > bottom + 8) continue
				if (fanned) dottedLine(context, baseX, baseY, sx, sy, FAN_LINE, FAN_LINE_DOTS)
				val rgb = if (waypoint.etherwarp) etherwarpRgb else rgbOf(waypoint.colorHex)
				val pickedAt = if (picking) orderPosition[waypoint] else null
				val alpha = when {
					isPickingOrder && !picking -> 0x40
					picking -> if (pickedAt != null) 0xFF else 0x88
					!waypoint.enabled -> 0x55
					active -> 0xFF
					else -> 0x99
				}
				val selected = !isPickingOrder && (active && index == selectedWaypoint || host.isMarked(groupIndex, index))
				val size = if (group.ordered && active && !isPickingOrder) BADGE_HALF else if (selected) 4 else if (active) 3 else 2
				val x = sx.roundToInt()
				val y = sy.roundToInt()
				// The selected route shows its numbers in the points, as its list does; an etherwarp point is ringed.
				val numbered = group.ordered && active && !isPickingOrder
				if (numbered) {
					val number = (index + 1).toString()
					val half = maxOf(BADGE_HALF, font.width(number) / 2 + 2)
					val fill = rgbOf(waypoint.colorHex) and RGB_MASK
					val ring = if (waypoint.etherwarp) etherwarpRgb and RGB_MASK else MARKER_OUTLINE_RGB
					XclipsenShapes.roundedRect(context, x - half - 1, y - BADGE_HALF - 1, x + half + 1, y + BADGE_HALF + 1, BADGE_HALF + 1, (alpha shl 24) or ring)
					XclipsenShapes.roundedRect(context, x - half, y - BADGE_HALF, x + half, y + BADGE_HALF, BADGE_HALF, (alpha shl 24) or fill)
					context.text(font, number, x - font.width(number) / 2, y - font.lineHeight / 2 + 1, (alpha shl 24) or MARKER_OUTLINE_RGB, false)
				} else if (waypoint.etherwarp) {
					// Etherwarp targets are diamonds, so a chain reads at a glance even where colors are close.
					drawDiamond(context, x, y, size + 2, (alpha shl 24) or MARKER_OUTLINE_RGB)
					drawDiamond(context, x, y, size + 1, (alpha shl 24) or (rgb and 0xFFFFFF))
					// A chain point (warps on from here) has a light core.
					if (waypoint.etherwarpChain) drawDiamond(context, x, y, 1, (alpha shl 24) or 0xFFFFFF)
				} else {
					context.fill(x - size - 1, y - size - 1, x + size + 1, y + size + 1, (alpha shl 24) or MARKER_OUTLINE_RGB)
					context.fill(x - size, y - size, x + size, y + size, (alpha shl 24) or (rgb and 0xFFFFFF))
				}
				// The waypoint the etherwarp keybind would warp to next.
				if (index == nextEtherwarp && progress != index) {
					context.outline(x - size - 3, y - size - 3, size * 2 + 6, size * 2 + 6, (0xFF shl 24) or (etherwarpRgb and 0xFFFFFF))
				}
				if (selected) context.outline(x - size - 2, y - size - 2, size * 2 + 4, size * 2 + 4, XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
				if (group.ordered && progress == index) context.outline(x - size - 3, y - size - 3, size * 2 + 6, size * 2 + 6, CURRENT_MARKER)
				if (picking) {
					if (pickedAt != null) context.text(font, (pickedAt + 1).toString(), x + size + 2, y - font.lineHeight / 2, CURRENT_MARKER, true)
				} else if (active && (selected || group.waypoints.size <= MAX_NAMED_POINTS || scale >= LABEL_SCALE)) {
					context.text(font, waypoint.name, x + size + 4, y - font.lineHeight / 2 + 1, (alpha shl 24) or (XclipsenUiTokens.NEBULA_TEXT_PRIMARY and RGB_MASK), true)
				} else if (group.ordered && !isPickingOrder && scale >= LABEL_SCALE) {
					context.text(font, (index + 1).toString(), x + size + 2, y - font.lineHeight / 2, (alpha shl 24) or (XclipsenUiTokens.NEBULA_TEXT_PRIMARY and RGB_MASK), true)
				}
				if (isPickingOrder && (!picking || pickedAt != null)) continue
				// A collapsed stack is reached through its centre (fan out or list), not its topmost point.
				if (stacked && !fanned) continue
				val distance = hypot(sx - mouseX, sy - mouseY)
				val better = distance < hoveredDistance - 0.01 || (abs(distance - hoveredDistance) < 0.01 && active)
				if (distance <= HIT_RADIUS && better) {
					hovered = Hit(groupIndex, index)
					hoveredDistance = distance
				}
			}
		}
		drawStackBadges(context, font, minX, minZ)
		if (hovered == null && !isPickingOrder) drawPull(context, mouseX, mouseY, minX, minZ, routeActive)
		if (framing) {
			val frameLeft = min(pressX, frameX).roundToInt()
			val frameTop = min(pressY, frameY).roundToInt()
			val frameRight = max(pressX, frameX).roundToInt()
			val frameBottom = max(pressY, frameY).roundToInt()
			context.fill(frameLeft, frameTop, frameRight, frameBottom, (FRAME_FILL_ALPHA shl 24) or (accent.accent and RGB_MASK))
			context.outline(frameLeft, frameTop, frameRight - frameLeft, frameBottom - frameTop, accent.hover)
		}
		if (terrain) drawPlayer(context, minX, minZ)
		context.disableScissor()
		XclipsenShapes.roundedFrame(context, left, top, right, bottom, XclipsenUiTokens.RADIUS_CARD, XclipsenUiTokens.NEBULA_BORDER)

		val inside = area.contains(mouseX, mouseY)
		if (inside) {
			val blockX = floor(minX + (mouseX - left) / scale).toInt()
			val blockZ = floor(minZ + (mouseY - top) / scale).toInt()
			if (blockX != cursorBlockX || blockZ != cursorBlockZ) {
				cursorBlockX = blockX
				cursorBlockZ = blockZ
				cursorText = "$blockX, $blockZ"
			}
			context.text(font, cursorText, left + 5, bottom - font.lineHeight - 4, XclipsenUiTokens.NEBULA_TEXT_MUTED, true)
		}
		if (!terrain) {
			// Bottom right, clear of the grid labels along the top and left edges and of the cursor coordinates.
			val note = if (level == null) NO_WORLD_NOTE else OTHER_ISLAND_NOTE
			context.text(font, note, right - 5 - font.width(note), bottom - font.lineHeight - 4, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
		}
		val overlayHovered = drawViewButtons(context, font, accent, area, mouseX, mouseY) || drawOrderButtons(context, font, accent, area, mouseX, mouseY)
		val hit = hovered
		val hoveredStack = if (hit == null && !draggingPoint && inside && !overlayHovered) stackAt(mouseX.toDouble(), mouseY.toDouble()) else null
		if (hoveredStack != null) {
			if (refreshTooltip(hoveredStack, 1)) {
				val members = stacks[hoveredStack].orEmpty()
				tooltipLines += "${members.size} waypoints at ${columnX(hoveredStack)}, ${columnZ(hoveredStack)}"
				for (member in members.take(MAX_TOOLTIP_MEMBERS)) {
					val group = groups.firstOrNull { it.first == member.groupIndex }?.second ?: continue
					val waypoint = group.waypoints.getOrNull(member.waypointIndex) ?: continue
					tooltipLines += memberLabel(group, member.waypointIndex, waypoint, groups.size > 1)
				}
				if (members.size > MAX_TOOLTIP_MEMBERS) tooltipLines += "... ${members.size - MAX_TOOLTIP_MEMBERS} more"
				tooltipLines += "Click for a list · hover the fan to pick one"
			}
			drawTooltip(context, font, tooltipLines, mouseX, mouseY, area, fanBounds(minX, minZ))
		}
		if (hit != null && !draggingPoint && inside && !overlayHovered) {
			val group = groups.firstOrNull { it.first == hit.groupIndex }?.second
			val waypoint = group?.waypoints?.getOrNull(hit.waypointIndex)
			if (group != null && waypoint != null) {
				if (refreshTooltip(pointKey(hit.groupIndex, hit.waypointIndex), 2)) {
					val number = if (group.ordered && !isPickingOrder) "#${hit.waypointIndex + 1} " else ""
					val kind = when {
						waypoint.etherwarpChain -> " · Etherwarp chain"
						waypoint.etherwarp -> " · Etherwarp"
						else -> ""
					}
					tooltipLines += "$number${waypoint.name.ifEmpty { "(unnamed)" }}$kind"
					tooltipLines += "${waypoint.x}, ${waypoint.y}, ${waypoint.z} · ${group.name}"
					if (!isPickingOrder) {
						chainLabel(group, hit.waypointIndex)?.let(tooltipLines::add)
						val progress = if (group.ordered) host.routeProgress(hit.groupIndex) else null
						if (progress != null && progress != hit.waypointIndex && host.nextEtherwarpIndex(hit.groupIndex) == hit.waypointIndex) {
							tooltipLines += "Next etherwarp (keybind)"
						}
					}
					tooltipLines += when {
						isPickingOrder -> "Click to make it #${orderPicked.size + 1}"
						hit.groupIndex == selectedGroup && hit.waypointIndex == selectedWaypoint -> "Drag to move · double-click to edit"
						else -> "Click to select · double-click to edit"
					}
				}
				drawTooltip(context, font, tooltipLines, mouseX, mouseY, area, fanBounds(minX, minZ))
			}
		}
	}

	/**
	 * True when the tooltip lines must be built again for [key] of [kind]: the hovered thing, the selection, the pick
	 * count or a point changed. Clears the lines then.
	 */
	private fun refreshTooltip(key: Long, kind: Int): Boolean {
		val state = ((stackSignature * 31 + host.selectedGroupIndex()) * 31 + host.selectedWaypointIndex()) * 31 + orderPicked.size * 4 + kind
		if (key == tooltipKey && state == tooltipState && tooltipLines.isNotEmpty()) return false
		tooltipKey = key
		tooltipState = state
		tooltipLines.clear()
		return true
	}

	/** The view buttons while no order is picked; true when the pointer is on one of them. */
	private fun drawViewButtons(context: GuiGraphicsExtractor, font: Font, accent: XclipsenAccentPalette, area: XclipsenPickerBounds, mouseX: Int, mouseY: Int): Boolean {
		if (isPickingOrder) return false
		var x = area.left + OVERLAY_INSET
		val top = area.top + OVERLAY_INSET
		var onButton = false
		for (button in viewButtons) {
			button.left = x
			button.right = x + font.width(button.label) + VIEW_BUTTON_PAD * 2
			x = button.right + VIEW_BUTTON_GAP
			val hovered = mouseY in top until top + VIEW_BUTTON_HEIGHT && mouseX in button.left until button.right
			onButton = onButton || hovered
			// Opaque below, so the terrain never shows through the label.
			XclipsenShapes.roundedRect(context, button.left, top, button.right, top + VIEW_BUTTON_HEIGHT, XclipsenUiTokens.RADIUS_CONTROL, XclipsenUiTokens.NEBULA_POPUP)
			XclipsenNebulaChrome.drawButton(
				context, font, button.left, top, button.right, top + VIEW_BUTTON_HEIGHT, button.label, null, XclipsenNebulaChrome.ButtonStyle.SECONDARY,
				if (hovered) 1f else 0f, button.enabled(), false, accent,
			)
		}
		return onButton
	}

	private fun clickViewButtons(mouseX: Int, mouseY: Int): Boolean {
		if (isPickingOrder || mouseY !in bounds.top + OVERLAY_INSET until bounds.top + OVERLAY_INSET + VIEW_BUTTON_HEIGHT) return false
		val button = viewButtons.firstOrNull { mouseX in it.left until it.right } ?: return false
		if (button.enabled()) button.action()
		return true
	}

	/** Finish and Cancel in the top-right corner while an order is picked; true when the pointer is on one of them. */
	private fun drawOrderButtons(context: GuiGraphicsExtractor, font: Font, accent: XclipsenAccentPalette, area: XclipsenPickerBounds, mouseX: Int, mouseY: Int): Boolean {
		if (!isPickingOrder) return false
		if (finishWidth == 0) {
			finishWidth = XclipsenNebulaChrome.buttonWidth(font, FINISH_LABEL, null)
			cancelWidth = XclipsenNebulaChrome.buttonWidth(font, CANCEL_LABEL, null)
		}
		overlayTop = area.top + OVERLAY_INSET
		cancelLeft = area.right - OVERLAY_INSET - cancelWidth
		finishLeft = cancelLeft - XclipsenNebulaChrome.BUTTON_GAP - finishWidth
		val bottom = overlayTop + XclipsenNebulaChrome.BUTTON_HEIGHT
		val onCancel = mouseY in overlayTop until bottom && mouseX in cancelLeft until cancelLeft + cancelWidth
		val onFinish = mouseY in overlayTop until bottom && mouseX in finishLeft until finishLeft + finishWidth
		XclipsenNebulaChrome.drawButton(
			context, font, finishLeft, overlayTop, finishLeft + finishWidth, bottom, FINISH_LABEL, null, XclipsenNebulaChrome.ButtonStyle.PRIMARY,
			if (onFinish) 1f else 0f, true, false, accent,
		)
		XclipsenNebulaChrome.drawButton(
			context, font, cancelLeft, overlayTop, cancelLeft + cancelWidth, bottom, CANCEL_LABEL, null, XclipsenNebulaChrome.ButtonStyle.SECONDARY,
			if (onCancel) 1f else 0f, true, false, accent,
		)
		return onCancel || onFinish
	}

	/** A click on the order-pick buttons; false when the click was elsewhere. */
	private fun clickOrderButtons(mouseX: Int, mouseY: Int): Boolean {
		if (!isPickingOrder || finishWidth == 0 || mouseY !in overlayTop until overlayTop + XclipsenNebulaChrome.BUTTON_HEIGHT) return false
		when (mouseX) {
			in finishLeft until finishLeft + finishWidth -> host.onOrderPickComplete()
			in cancelLeft until cancelLeft + cancelWidth -> host.onOrderPickCancel()
			else -> return false
		}
		return true
	}

	/** Drops a press, pan or point drag in progress, for example when a menu opens over the map. */
	fun cancelInteraction() {
		panning = false
		pressHit = null
		draggingPoint = false
		pressSegment = null
		pullingPoint = false
		framing = false
	}

	fun mouseClicked(mouseX: Double, mouseY: Double, button: Int, doubled: Boolean, control: Boolean = false, shift: Boolean = false): Boolean {
		if (!bounds.contains(mouseX.toInt(), mouseY.toInt())) return false
		if (button == LEFT_BUTTON && (clickViewButtons(mouseX.toInt(), mouseY.toInt()) || clickOrderButtons(mouseX.toInt(), mouseY.toInt()))) return true
		if (isPickingOrder) return pickClick(mouseX, mouseY, button)
		val hit = hitAt(mouseX, mouseY)
		// Minecraft's double-click flag ignores where the first click landed; require the same point.
		val previous = lastClickHit
		val repeated = doubled && hit != null && previous != null &&
			previous.groupIndex == hit.groupIndex && previous.waypointIndex == hit.waypointIndex
		if (button == LEFT_BUTTON) lastClickHit = hit
		if (hit == null && (button == LEFT_BUTTON || button == RIGHT_BUTTON)) {
			val column = stackAt(mouseX, mouseY)
			if (column != null) {
				openStackChooser(column, mouseX.toInt(), mouseY.toInt())
				return true
			}
		}
		if (button == RIGHT_BUTTON) {
			if (hit != null) {
				if (!host.isMarked(hit.groupIndex, hit.waypointIndex)) host.select(hit.groupIndex, hit.waypointIndex)
				host.openWaypointMenu(hit.groupIndex, hit.waypointIndex, mouseX.toInt(), mouseY.toInt())
			} else {
				val blockX = floor(screenToBlockX(mouseX)).toInt()
				val blockZ = floor(screenToBlockZ(mouseY)).toInt()
				val level = Minecraft.getInstance().level
				val surface = if (host.showsCurrentWorld() && level != null) WaypointMapTerrain.surfaceY(level, blockX, blockZ) else null
				host.openMapMenu(blockX, blockZ, surface, mouseX.toInt(), mouseY.toInt())
			}
			return true
		}
		if (button != LEFT_BUTTON) return true
		cancelInteraction()
		pressX = mouseX
		pressY = mouseY
		if (shift) {
			framing = true
			frameX = mouseX
			frameY = mouseY
			return true
		}
		if (control && hit != null) {
			host.toggleMark(hit.groupIndex, hit.waypointIndex)
			return true
		}
		if (hit == null) {
			// A second click on the same free spot adds a point there.
			if (doubled && hypot(mouseX - lastEmptyClickX, mouseY - lastEmptyClickY) < DRAG_THRESHOLD) {
				host.addPoint(floor(screenToBlockX(mouseX)).toInt(), floor(screenToBlockZ(mouseY)).toInt())
				return true
			}
			lastEmptyClickX = mouseX
			lastEmptyClickY = mouseY
			pressSegment = segmentAt(mouseX, mouseY)
			panning = pressSegment == null
			return true
		}
		// Points of the selected group and marked ones can be dragged; pressing one of another group only selects it and
		// pans, so a crowded map does not move a point by accident.
		val marked = host.isMarked(hit.groupIndex, hit.waypointIndex)
		pressHit = if (marked || hit.groupIndex == host.selectedGroupIndex()) hit else null
		panning = pressHit == null
		if (!marked) host.select(hit.groupIndex, hit.waypointIndex)
		if (repeated) {
			cancelInteraction()
			host.edit(hit.groupIndex, hit.waypointIndex)
		}
		return true
	}

	private fun pickClick(mouseX: Double, mouseY: Double, button: Int): Boolean {
		if (button == RIGHT_BUTTON) {
			undoOrderPick()
			return true
		}
		if (button != LEFT_BUTTON) return true
		val hit = hitAt(mouseX, mouseY)
		val group = host.mapGroups().firstOrNull { it.first == orderGroupIndex }?.second
		val waypoint = hit?.let { group?.waypoints?.getOrNull(it.waypointIndex) }
		if (group != null && waypoint != null) {
			pickWaypoint(group, waypoint)
			return true
		}
		val column = stackAt(mouseX, mouseY)
		if (group != null && column != null) {
			val eligible = stacks[column].orEmpty().filter { it.groupIndex == orderGroupIndex && group.waypoints.getOrNull(it.waypointIndex)?.let(orderPosition::containsKey) == false }
			when (eligible.size) {
				0 -> Unit
				1 -> pickWaypoint(group, group.waypoints[eligible[0].waypointIndex])
				else -> openStackChooser(column, mouseX.toInt(), mouseY.toInt())
			}
			return true
		}
		pressX = mouseX
		pressY = mouseY
		pressHit = null
		panning = true
		return true
	}

	private fun pickWaypoint(group: XclipsenWaypointGroup, waypoint: XclipsenWaypoint) {
		if (orderPosition.containsKey(waypoint)) return
		orderPosition[waypoint] = orderPicked.size
		orderPicked += waypoint
		host.onOrderPickChanged()
		if (orderPicked.size >= group.waypoints.size) host.onOrderPickComplete()
	}

	/** Lists the points of a stack: choosing one selects it, or picks it while the order is being clicked. */
	private fun openStackChooser(column: Long, mouseX: Int, mouseY: Int) {
		val groups = host.mapGroups()
		val items = ArrayList<XclipsenContextMenu.Entry>()
		for (member in stacks[column].orEmpty()) {
			val group = groups.firstOrNull { it.first == member.groupIndex }?.second ?: continue
			val waypoint = group.waypoints.getOrNull(member.waypointIndex) ?: continue
			val label = memberLabel(group, member.waypointIndex, waypoint, groups.size > 1)
			items += if (isPickingOrder) {
				val eligible = member.groupIndex == orderGroupIndex && !orderPosition.containsKey(waypoint)
				XclipsenContextMenu.Action(label, enabled = eligible) { pickWaypoint(group, waypoint) }
			} else {
				XclipsenContextMenu.Action(label) { host.select(member.groupIndex, member.waypointIndex) }
			}
		}
		if (items.isNotEmpty()) host.openChooser(items, mouseX, mouseY)
	}

	private fun memberLabel(group: XclipsenWaypointGroup, index: Int, waypoint: XclipsenWaypoint, withGroup: Boolean): String {
		val number = if (group.ordered && !isPickingOrder) "#${index + 1} " else ""
		val picked = if (isPickingOrder) orderPosition[waypoint]?.let { "as #${it + 1} " }.orEmpty() else ""
		val name = waypoint.name.ifEmpty { "(unnamed)" }
		return "$picked$number$name · Y ${waypoint.y}${if (withGroup) " · ${group.name}" else ""}"
	}

	/** Rebuilds the stacks only when a point was added, removed or moved. */
	private fun updateStacks(groups: List<Pair<Int, XclipsenWaypointGroup>>) {
		var signature = groups.size.toLong()
		for ((groupIndex, group) in groups) {
			signature = signature * 31 + groupIndex
			signature = signature * 31 + group.waypoints.size
			for (waypoint in group.waypoints) {
				signature = signature * 31 + waypoint.x
				signature = signature * 31 + waypoint.y
				signature = signature * 31 + waypoint.z
			}
		}
		if (signature == stackSignature) return
		stackSignature = signature
		stacks.clear()
		stackSlot.clear()
		val byColumn = HashMap<Long, ArrayList<Hit>>()
		for ((groupIndex, group) in groups) {
			for ((index, waypoint) in group.waypoints.withIndex()) byColumn.getOrPut(column(waypoint.x, waypoint.z)) { ArrayList(2) } += Hit(groupIndex, index)
		}
		for ((column, members) in byColumn) {
			if (members.size < 2) continue
			members.sortByDescending { member -> groups.firstOrNull { it.first == member.groupIndex }?.second?.waypoints?.getOrNull(member.waypointIndex)?.y ?: 0 }
			stacks[column] = members
			members.forEachIndexed { slot, member -> stackSlot[pointKey(member.groupIndex, member.waypointIndex)] = slot }
		}
		if (expandedColumn != NO_COLUMN && expandedColumn !in stacks) expandedColumn = NO_COLUMN
	}

	/** Fans out the stack under the cursor and keeps it open while the cursor stays within the fan. */
	private fun updateExpansion(area: XclipsenPickerBounds, mouseX: Int, mouseY: Int, minX: Double, minZ: Double) {
		if (!area.contains(mouseX, mouseY)) {
			expandedColumn = NO_COLUMN
			return
		}
		val current = expandedColumn
		if (current != NO_COLUMN) {
			val members = stacks[current]
			val distance = hypot(screenX(columnX(current) + 0.5, minX) - mouseX, screenY(columnZ(current) + 0.5, minZ) - mouseY)
			if (members != null && distance <= fanRadius(members.size) + FAN_KEEP_MARGIN) return
			expandedColumn = NO_COLUMN
		}
		expandedColumn = stackNear(mouseX.toDouble(), mouseY.toDouble(), minX, minZ) ?: NO_COLUMN
	}

	/** Collapsed stack whose position is under the cursor, or the fanned stack when the cursor is on its centre. */
	private fun stackAt(mouseX: Double, mouseY: Double): Long? {
		val minX = viewMinX()
		val minZ = viewMinZ()
		if (expandedColumn != NO_COLUMN) {
			val distance = hypot(screenX(columnX(expandedColumn) + 0.5, minX) - mouseX, screenY(columnZ(expandedColumn) + 0.5, minZ) - mouseY)
			if (distance <= HIT_RADIUS) return expandedColumn
		}
		return stackNear(mouseX, mouseY, minX, minZ)
	}

	private fun stackNear(mouseX: Double, mouseY: Double, minX: Double, minZ: Double): Long? {
		var best: Long? = null
		var bestDistance = HIT_RADIUS
		for (column in stacks.keys) {
			val distance = hypot(screenX(columnX(column) + 0.5, minX) - mouseX, screenY(columnZ(column) + 0.5, minZ) - mouseY)
			if (distance <= bestDistance) {
				best = column
				bestDistance = distance
			}
		}
		return best
	}

	private fun drawStackBadges(context: GuiGraphicsExtractor, font: Font, minX: Double, minZ: Double) {
		for ((column, members) in stacks) {
			val x = screenX(columnX(column) + 0.5, minX).roundToInt()
			val y = screenY(columnZ(column) + 0.5, minZ).roundToInt()
			if (x < bounds.left - 16 || x > bounds.right + 16 || y < bounds.top - 16 || y > bounds.bottom + 16) continue
			if (column == expandedColumn) context.outline(x - 3, y - 3, 6, 6, XclipsenUiTokens.NEBULA_TEXT_PRIMARY)
			val badge = stackBadge(members.size)
			context.text(font, badge, x - 5 - font.width(badge), y - font.lineHeight - 1, STACK_BADGE, true)
		}
	}

	/** True while [waypoint] sits in the fanned-out stack and is not being dragged. */
	private fun isFanned(groupIndex: Int, index: Int, waypoint: XclipsenWaypoint): Boolean {
		if (expandedColumn == NO_COLUMN || column(waypoint.x, waypoint.z) != expandedColumn) return false
		return !followsDrag(groupIndex, index)
	}

	private fun fanAngle(groupIndex: Int, index: Int, count: Int): Double =
		2 * Math.PI * (stackSlot[pointKey(groupIndex, index)] ?: 0) / count - Math.PI / 2

	private fun fanDx(groupIndex: Int, index: Int, waypoint: XclipsenWaypoint): Double {
		val count = stacks[column(waypoint.x, waypoint.z)]?.size ?: return 0.0
		return cos(fanAngle(groupIndex, index, count)) * fanRadius(count)
	}

	private fun fanDy(groupIndex: Int, index: Int, waypoint: XclipsenWaypoint): Double {
		val count = stacks[column(waypoint.x, waypoint.z)]?.size ?: return 0.0
		return sin(fanAngle(groupIndex, index, count)) * fanRadius(count)
	}

	/** Screen area of the open fan (with the badge and point sizes), or null when no stack is fanned out. */
	private fun fanBounds(minX: Double, minZ: Double): XclipsenPickerBounds? {
		if (expandedColumn == NO_COLUMN) return null
		val count = stacks[expandedColumn]?.size ?: return null
		val x = screenX(columnX(expandedColumn) + 0.5, minX).roundToInt()
		val y = screenY(columnZ(expandedColumn) + 0.5, minZ).roundToInt()
		val reach = fanRadius(count).roundToInt() + FAN_POINT_MARGIN
		return XclipsenPickerBounds(x - reach, y - reach, x + reach, y + reach)
	}

	private fun fanRadius(count: Int): Double = (FAN_BASE_RADIUS + count * FAN_RADIUS_PER_POINT).coerceAtMost(FAN_MAX_RADIUS)

	private fun column(x: Int, z: Int): Long = (x.toLong() shl 32) or (z.toLong() and 0xFFFFFFFFL)

	private fun columnX(column: Long): Int = (column shr 32).toInt()

	private fun columnZ(column: Long): Int = column.toInt()

	private fun pointKey(groupIndex: Int, index: Int): Long = (groupIndex.toLong() shl 32) or (index.toLong() and 0xFFFFFFFFL)

	private fun viewMinX(): Double = centerX - (bounds.right - bounds.left) / 2.0 / scale

	private fun viewMinZ(): Double = centerZ - (bounds.bottom - bounds.top) / 2.0 / scale

	fun mouseDragged(mouseX: Double, mouseY: Double, button: Int, deltaX: Double, deltaY: Double): Boolean {
		if (button != LEFT_BUTTON) return false
		if (panning) {
			centerX -= deltaX / scale
			centerZ -= deltaY / scale
			return true
		}
		if (framing) {
			frameX = mouseX.coerceIn(bounds.left.toDouble(), bounds.right.toDouble())
			frameY = mouseY.coerceIn(bounds.top.toDouble(), bounds.bottom.toDouble())
			return true
		}
		if (pressSegment != null) {
			if (pullingPoint || hypot(mouseX - pressX, mouseY - pressY) >= DRAG_THRESHOLD) pullingPoint = true
			dragX = screenToBlockX(mouseX)
			dragZ = screenToBlockZ(mouseY)
			return true
		}
		if (pressHit == null) return false
		if (!draggingPoint && hypot(mouseX - pressX, mouseY - pressY) < DRAG_THRESHOLD) return true
		draggingPoint = true
		dragX = screenToBlockX(mouseX)
		dragZ = screenToBlockZ(mouseY)
		return true
	}

	/** [alt]: what was dragged stays, and a copy goes to the new place. */
	fun mouseReleased(mouseX: Double, mouseY: Double, button: Int, alt: Boolean): Boolean {
		if (button != LEFT_BUTTON) return false
		val hit = pressHit
		val segment = pressSegment
		val moved = draggingPoint
		val pulled = pullingPoint
		val framed = framing
		val wasActive = panning || hit != null || segment != null || framed
		val deltaX = dragDeltaX()
		val deltaZ = dragDeltaZ()
		cancelInteraction()
		val inside = bounds.contains(mouseX.toInt(), mouseY.toInt())
		when {
			framed -> markFrame(mouseX, mouseY)
			segment != null -> if (pulled && inside) host.insertPoint(segment.groupIndex, segment.insertAt, floor(dragX).toInt(), floor(dragZ).toInt())
			hit == null -> Unit
			!moved -> if (host.isMarked(hit.groupIndex, hit.waypointIndex)) host.select(hit.groupIndex, hit.waypointIndex)
			// Beside the map the points jump back.
			inside -> host.movePoints(hit.groupIndex, hit.waypointIndex, deltaX, deltaZ, alt)
		}
		return wasActive
	}

	/** Marks the points inside the frame; a Shift+click without a frame adds or removes the point under it. */
	private fun markFrame(mouseX: Double, mouseY: Double) {
		if (hypot(frameX - pressX, frameY - pressY) < DRAG_THRESHOLD) {
			hitAt(mouseX, mouseY)?.let { host.toggleMark(it.groupIndex, it.waypointIndex) }
			return
		}
		val minX = viewMinX()
		val minZ = viewMinZ()
		val xs = min(pressX, frameX)..max(pressX, frameX)
		val ys = min(pressY, frameY)..max(pressY, frameY)
		val inside = ArrayList<Pair<Int, Int>>()
		for ((groupIndex, group) in host.mapGroups()) {
			group.waypoints.forEachIndexed { index, waypoint ->
				if (screenX(waypoint.x + 0.5, minX) in xs && screenY(waypoint.z + 0.5, minZ) in ys) inside += groupIndex to index
			}
		}
		if (inside.isNotEmpty()) host.markPoints(inside)
	}

	/** The piece of the selected route under the pointer, away from every point; null for groups that are no route. */
	private fun segmentAt(mouseX: Double, mouseY: Double): RouteSegment? {
		val groupIndex = host.selectedGroupIndex()
		val group = host.mapGroups().firstOrNull { it.first == groupIndex }?.second ?: return null
		if (!group.ordered) return null
		val minX = viewMinX()
		val minZ = viewMinZ()
		var best: RouteSegment? = null
		var bestDistance = LINE_HIT_RADIUS
		fun consider(from: XclipsenWaypoint, to: XclipsenWaypoint, insertAt: Int) {
			val distance = MapSegments.distance(
				mouseX, mouseY,
				screenX(from.x + 0.5, minX), screenY(from.z + 0.5, minZ),
				screenX(to.x + 0.5, minX), screenY(to.z + 0.5, minZ),
			)
			if (distance < bestDistance) {
				bestDistance = distance
				best = RouteSegment(groupIndex, from, to, insertAt)
			}
		}
		var first: XclipsenWaypoint? = null
		var previous: XclipsenWaypoint? = null
		for ((index, waypoint) in group.waypoints.withIndex()) {
			if (!waypoint.enabled) continue
			if (first == null) first = waypoint
			previous?.let { consider(it, waypoint, index) }
			previous = waypoint
		}
		// The closing step back to the first point takes new points at the end of the route.
		if (first != null && previous != null && previous !== first) consider(previous, first, group.waypoints.size)
		return best
	}

	/** A plus on the route line under the pointer, and the new point with its two lines while it is being pulled out. */
	private fun drawPull(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, minX: Double, minZ: Double, color: Int) {
		val segment = pressSegment ?: (if (panning || draggingPoint || framing || !bounds.contains(mouseX, mouseY)) null else segmentAt(mouseX.toDouble(), mouseY.toDouble())) ?: return
		val fromX = screenX(segment.from.x + 0.5, minX)
		val fromY = screenY(segment.from.z + 0.5, minZ)
		val toX = screenX(segment.to.x + 0.5, minX)
		val toY = screenY(segment.to.z + 0.5, minZ)
		val x: Double
		val y: Double
		if (pullingPoint) {
			x = screenX(floor(dragX) + 0.5, minX)
			y = screenY(floor(dragZ) + 0.5, minZ)
			dottedLine(context, fromX, fromY, x, y, color, MAX_LINE_DOTS)
			dottedLine(context, x, y, toX, toY, color, MAX_LINE_DOTS)
		} else {
			val along = MapSegments.along(mouseX.toDouble(), mouseY.toDouble(), fromX, fromY, toX, toY)
			x = fromX + (toX - fromX) * along
			y = fromY + (toY - fromY) * along
		}
		val px = x.roundToInt()
		val py = y.roundToInt()
		XclipsenShapes.roundedRect(context, px - 6, py - 6, px + 6, py + 6, 6, (0xFF shl 24) or MARKER_OUTLINE_RGB)
		XclipsenShapes.roundedRect(context, px - 5, py - 5, px + 5, py + 5, 5, color)
		context.fill(px - 3, py - 1, px + 3, py + 1, (0xFF shl 24) or MARKER_OUTLINE_RGB)
		context.fill(px - 1, py - 3, px + 1, py + 3, (0xFF shl 24) or MARKER_OUTLINE_RGB)
	}

	/** How many blocks the running point drag moves what it takes along. */
	private fun dragDeltaX(): Int = draggedPoint()?.let { floor(dragX).toInt() - it.x } ?: 0

	private fun dragDeltaZ(): Int = draggedPoint()?.let { floor(dragZ).toInt() - it.z } ?: 0

	/** The point under the pointer of a running point drag. */
	fun draggedPoint(): XclipsenWaypoint? {
		val hit = pressHit?.takeIf { draggingPoint } ?: return null
		return host.mapGroups().firstOrNull { it.first == hit.groupIndex }?.second?.waypoints?.getOrNull(hit.waypointIndex)
	}

	/** Whether that point follows the pointer: the pressed one, or with a marked one all marked ones. */
	private fun followsDrag(groupIndex: Int, index: Int): Boolean {
		val hit = pressHit
		if (!draggingPoint || hit == null) return false
		return hit.groupIndex == groupIndex && hit.waypointIndex == index || host.isMarked(hit.groupIndex, hit.waypointIndex) && host.isMarked(groupIndex, index)
	}

	fun mouseScrolled(mouseX: Double, mouseY: Double, amount: Double): Boolean {
		if (!bounds.contains(mouseX.toInt(), mouseY.toInt()) || amount == 0.0) return false
		val now = System.currentTimeMillis()
		// Smooth trackpads send many tiny steps; zoom at most once per few milliseconds.
		if (now - lastWheelZoomMs < WHEEL_COOLDOWN_MS) return true
		lastWheelZoomMs = now
		val anchorX = screenToBlockX(mouseX)
		val anchorZ = screenToBlockZ(mouseY)
		scale = (if (amount > 0) scale * ZOOM_STEP else scale / ZOOM_STEP).coerceIn(MIN_SCALE, MAX_SCALE)
		// Keep the block under the cursor in place.
		centerX = anchorX - (mouseX - (bounds.left + bounds.right) / 2.0) / scale
		centerZ = anchorZ - (mouseY - (bounds.top + bounds.bottom) / 2.0) / scale
		return true
	}

	private fun hitAt(mouseX: Double, mouseY: Double): Hit? {
		val minX = centerX - (bounds.right - bounds.left) / 2.0 / scale
		val minZ = centerZ - (bounds.bottom - bounds.top) / 2.0 / scale
		val selected = host.selectedGroupIndex()
		var best: Hit? = null
		var bestDistance = Double.MAX_VALUE
		for ((groupIndex, group) in host.mapGroups()) {
			if (isPickingOrder && groupIndex != orderGroupIndex) continue
			for ((index, waypoint) in group.waypoints.withIndex()) {
				if (isPickingOrder && orderPosition.containsKey(waypoint)) continue
				val stacked = stackSlot.containsKey(pointKey(groupIndex, index))
				val fanned = stacked && isFanned(groupIndex, index, waypoint)
				if (stacked && !fanned) continue
				val sx = screenX(waypoint.x + 0.5, minX) + if (fanned) fanDx(groupIndex, index, waypoint) else 0.0
				val sy = screenY(waypoint.z + 0.5, minZ) + if (fanned) fanDy(groupIndex, index, waypoint) else 0.0
				val distance = hypot(sx - mouseX, sy - mouseY)
				if (distance > HIT_RADIUS) continue
				if (distance < bestDistance - 0.01 || (abs(distance - bestDistance) < 0.01 && groupIndex == selected)) {
					best = Hit(groupIndex, index)
					bestDistance = distance
				}
			}
		}
		return best
	}

	/** Block x of a point, following the cursor while it is dragged. */
	private fun pointX(groupIndex: Int, index: Int, waypoint: XclipsenWaypoint): Double =
		waypoint.x + 0.5 + if (followsDrag(groupIndex, index)) dragDeltaX() else 0

	private fun pointZ(groupIndex: Int, index: Int, waypoint: XclipsenWaypoint): Double =
		waypoint.z + 0.5 + if (followsDrag(groupIndex, index)) dragDeltaZ() else 0

	private fun screenX(blockX: Double, minX: Double): Double = bounds.left + (blockX - minX) * scale

	private fun screenY(blockZ: Double, minZ: Double): Double = bounds.top + (blockZ - minZ) * scale

	private fun screenToBlockX(mouseX: Double): Double = centerX + (mouseX - (bounds.left + bounds.right) / 2.0) / scale

	private fun screenToBlockZ(mouseY: Double): Double = centerZ + (mouseY - (bounds.top + bounds.bottom) / 2.0) / scale

	private fun drawPlayer(context: GuiGraphicsExtractor, minX: Double, minZ: Double) {
		val player = Minecraft.getInstance().player ?: return
		val x = screenX(player.x, minX)
		val y = screenY(player.z, minZ)
		val yaw = Math.toRadians(player.yRot.toDouble())
		dottedLine(context, x, y, x - Math.sin(yaw) * 14, y + Math.cos(yaw) * 14, PLAYER_COLOR, 32)
		val px = x.roundToInt()
		val py = y.roundToInt()
		context.fill(px - 3, py - 3, px + 3, py + 3, (0xFF shl 24) or MARKER_OUTLINE_RGB)
		context.fill(px - 2, py - 2, px + 2, py + 2, PLAYER_COLOR)
	}

	/** The groups with the selected one last (drawn on top); cached while the host list and the selection stay the same. */
	private fun drawOrder(groups: List<Pair<Int, XclipsenWaypointGroup>>, selectedGroup: Int): List<Pair<Int, XclipsenWaypointGroup>> {
		if (groups !== drawOrderSource || selectedGroup != drawOrderSelected) {
			drawOrderSource = groups
			drawOrderSelected = selectedGroup
			drawOrderCache = groups.sortedBy { it.first == selectedGroup }
		}
		return drawOrderCache
	}

	/**
	 * "Chain of N warps: #a to #b" for an etherwarp point inside a chain: runs of enabled points where each chain point is
	 * followed by an etherwarp point, the way the keybind warps on.
	 */
	private fun chainLabel(group: XclipsenWaypointGroup, index: Int): String? {
		if (!group.ordered || !group.waypoints[index].etherwarp) return null
		val enabled = group.waypoints.indices.filter { group.waypoints[it].enabled }
		val position = enabled.indexOf(index)
		if (position < 0) return null
		val count = enabled.size
		fun at(offset: Int) = group.waypoints[enabled[((position + offset) % count + count) % count]]
		var back = 0
		while (back < count - 1 && at(-(back + 1)).etherwarpChain) back++
		var forward = 0
		while (back + forward < count - 1 && at(forward).etherwarpChain && at(forward + 1).etherwarp) forward++
		val length = back + forward + 1
		if (length < 2) return if (group.waypoints[index].etherwarpChain) "Chain point (the next point is no etherwarp)" else null
		val first = enabled[((position - back) % count + count) % count]
		val last = enabled[(position + forward) % count]
		return "Chain of $length points: #${first + 1} to #${last + 1}"
	}

	private fun drawDiamond(context: GuiGraphicsExtractor, x: Int, y: Int, radius: Int, color: Int) {
		for (row in -radius..radius) {
			val half = radius - abs(row)
			context.fill(x - half, y + row, x + half + 1, y + row + 1, color)
		}
	}

	/** A line as small squares at a fixed spacing, clipped to the map first; returns how many were drawn (bounded by [budget]). */
	private fun dottedLine(
		context: GuiGraphicsExtractor,
		ax: Double,
		ay: Double,
		bx: Double,
		by: Double,
		color: Int,
		budget: Int,
		spacing: Double = DOT_SPACING,
	): Int {
		if (budget <= 0) return 0
		// Liang-Barsky clip against the map area (plus the dot size) so off-screen parts cost nothing.
		val dx = bx - ax
		val dy = by - ay
		var t0 = 0.0
		var t1 = 1.0
		val edges = doubleArrayOf(-dx, ax - (bounds.left - 2), dx, (bounds.right + 2) - ax, -dy, ay - (bounds.top - 2), dy, (bounds.bottom + 2) - ay)
		for (edge in 0 until 4) {
			val p = edges[edge * 2]
			val q = edges[edge * 2 + 1]
			if (p == 0.0) {
				if (q < 0) return 0
				continue
			}
			val t = q / p
			if (p < 0) {
				if (t > t1) return 0
				if (t > t0) t0 = t
			} else {
				if (t < t0) return 0
				if (t < t1) t1 = t
			}
		}
		val length = hypot(dx, dy)
		if (length < spacing) {
			context.fill(ax.roundToInt() - 1, ay.roundToInt() - 1, ax.roundToInt() + 1, ay.roundToInt() + 1, color)
			return 1
		}
		// Dots sit at fixed distances from the segment start, so panning never makes them crawl.
		val first = ceil(t0 * length / spacing).toInt()
		val last = min(floor(t1 * length / spacing).toInt(), first + budget - 1)
		for (step in first..last) {
			val t = step * spacing / length
			val x = (ax + dx * t).roundToInt()
			val y = (ay + dy * t).roundToInt()
			context.fill(x - 1, y - 1, x + 1, y + 1, color)
		}
		return (last - first + 1).coerceAtLeast(0)
	}

	private fun underButtons(font: Font, x: Int, label: String): Boolean =
		if (isPickingOrder) x + font.width(label) >= finishLeft - 2 else x <= viewButtons.last().right + 2

	private fun drawGrid(
		context: GuiGraphicsExtractor,
		font: Font,
		left: Int,
		top: Int,
		right: Int,
		bottom: Int,
		minX: Double,
		minZ: Double,
		maxX: Double,
		maxZ: Double,
		faint: Boolean,
	) {
		var spacing = 16
		while (spacing * scale < GRID_MIN_PIXELS) spacing *= 2
		val color = if (faint) XclipsenUiTokens.NEBULA_DIVIDER else XclipsenUiTokens.NEBULA_BORDER
		var gx = ceil(minX / spacing).toInt() * spacing
		while (gx <= maxX) {
			val x = screenX(gx.toDouble(), minX).roundToInt()
			context.fill(x, top, x + 1, bottom, color)
			// Labels give way to the buttons in the corners.
			if (!faint && !underButtons(font, x + 2, gridLabel(gx))) context.text(font, gridLabel(gx), x + 2, top + 2, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			gx += spacing
		}
		var gz = ceil(minZ / spacing).toInt() * spacing
		while (gz <= maxZ) {
			val y = screenY(gz.toDouble(), minZ).roundToInt()
			context.fill(left, y, right, y + 1, color)
			// A label that would be cut by the bottom edge is left out.
			if (!faint && y + 2 + font.lineHeight < bottom && y > top + BUTTON_STRIP) context.text(font, gridLabel(gz), left + 2, y + 2, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
			gz += spacing
		}
	}

	/** Draws a tooltip near the cursor; with [avoid] (an open fan) it goes below or above that area so it never covers the points. */
	private fun drawTooltip(
		context: GuiGraphicsExtractor,
		font: Font,
		lines: List<String>,
		mouseX: Int,
		mouseY: Int,
		area: XclipsenPickerBounds,
		avoid: XclipsenPickerBounds? = null,
	) {
		val width = lines.maxOf(font::width) + 8
		val height = lines.size * (font.lineHeight + 1) + 6
		val x: Int
		val y: Int
		if (avoid != null) {
			x = ((avoid.left + avoid.right) / 2 - width / 2).coerceAtMost(area.right - width).coerceAtLeast(area.left)
			y = when {
				avoid.bottom + TOOLTIP_GAP + height <= area.bottom -> avoid.bottom + TOOLTIP_GAP
				avoid.top - TOOLTIP_GAP - height >= area.top -> avoid.top - TOOLTIP_GAP - height
				else -> (avoid.bottom + TOOLTIP_GAP).coerceAtMost(area.bottom - height)
			}
		} else {
			x = (mouseX + 10).coerceAtMost(area.right - width).coerceAtLeast(area.left)
			y = (mouseY - height - 4).let { if (it < area.top) mouseY + 12 else it }.coerceAtMost(area.bottom - height)
		}
		XclipsenPopupFrame.draw(context, XclipsenPickerBounds(x, y, x + width, y + height))
		for (index in lines.indices) {
			context.text(font, lines[index], x + 4, y + 4 + index * (font.lineHeight + 1), if (index == 0) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
		}
	}

	/** Parsed waypoint colour, cached so drawing does not parse hex strings every frame. */
	private fun rgbOf(colorHex: String): Int {
		rgbCache[colorHex]?.let { return it }
		if (rgbCache.size >= MAX_CACHED_COLORS) rgbCache.clear()
		val rgb = ClientColor.parseRgb(colorHex) ?: DEFAULT_POINT_RGB
		rgbCache[colorHex] = rgb
		return rgb
	}

	/** Grid labels and stack badges, cached per value so drawing does not format numbers every frame. */
	private val gridLabels = HashMap<Int, String>()
	private val stackBadges = HashMap<Int, String>()

	private fun gridLabel(value: Int): String {
		if (gridLabels.size >= MAX_CACHED_LABELS) gridLabels.clear()
		return gridLabels.getOrPut(value) { value.toString() }
	}

	private fun stackBadge(count: Int): String = stackBadges.getOrPut(count) { "x$count" }

	companion object {
		/**
		 * The live route position (list and map ring) and the map's stack badges: one warm "you are here" colour that
		 * stays readable on terrain and never collides with the accent.
		 */
		const val ROUTE_CURRENT = 0xFFFFD24A.toInt()
		// Mouse buttons are SDL numbers since 26.x (left 1, right 3), not GLFW's 0 and 1.
		private const val LEFT_BUTTON = InputConstants.MOUSE_BUTTON_LEFT
		private const val RIGHT_BUTTON = InputConstants.MOUSE_BUTTON_RIGHT
		private const val MIN_SCALE = 0.125
		private const val MAX_SCALE = 8.0
		private const val ZOOM_STEP = 1.25
		private const val WHEEL_COOLDOWN_MS = 25L
		private const val HIT_RADIUS = 6.0
		private const val DRAG_THRESHOLD = 4.0
		private const val DOT_SPACING = 4.0
		/** Etherwarp chain hops: dots twice as dense, almost a solid line. */
		private const val CHAIN_DOT_SPACING = 2.0
		private const val ALPHA_MASK = 0xFF000000.toInt()
		private const val MAX_LINE_DOTS = 6000
		private const val MAX_CACHED_COLORS = 256
		private const val NO_COLUMN = Long.MIN_VALUE
		private const val FAN_BASE_RADIUS = 12.0
		private const val FAN_RADIUS_PER_POINT = 3.0
		private const val FAN_MAX_RADIUS = 48.0
		private const val FAN_KEEP_MARGIN = 10.0
		private const val FAN_LINE_DOTS = 24
		private const val MAX_TOOLTIP_MEMBERS = 8
		/** Room around fanned points for their size, outline and number labels. */
		private const val FAN_POINT_MARGIN = 12
		private const val TOOLTIP_GAP = 4
		private const val RGB_MASK = 0xFFFFFF
		private const val MAX_CACHED_LABELS = 512
		/** Stack count badge (the "you are here" colour) and the thin lines from a fanned point to its real position. */
		private const val STACK_BADGE = ROUTE_CURRENT
		private const val FAN_LINE = (0x99 shl 24) or (XclipsenUiTokens.NEBULA_TEXT_MUTED and RGB_MASK)
		/** The default waypoint colour of the waypoint model, for a colour that does not parse. */
		private const val DEFAULT_POINT_RGB = 0x00FF00
		/** Dark ring around points and the player marker so they stay readable on bright terrain. */
		private const val MARKER_OUTLINE_RGB = XclipsenUiTokens.NEBULA_POPUP and RGB_MASK
		private const val LABEL_SCALE = 1.5
		/** How near the pointer has to be to a route line to pull a point out of it. */
		private const val LINE_HIT_RADIUS = 4.0
		private const val FRAME_FILL_ALPHA = 0x33
		private const val GRID_MIN_PIXELS = 48.0
		private const val MIN_FIT_SIZE = 64
		private const val FIT_PADDING_BLOCKS = 24
		/** The selected route takes the accent at these alphas; other routes are the muted text colour. */
		private const val ROUTE_ACTIVE_ALPHA = 0xE6
		private const val ROUTE_LOOP_ACTIVE_ALPHA = 0x80
		private const val ROUTE_INACTIVE = (0x66 shl 24) or (XclipsenUiTokens.NEBULA_TEXT_MUTED and RGB_MASK)
		/** The closing step from the last point back to the first. */
		private const val ROUTE_LOOP_INACTIVE = (0x33 shl 24) or (XclipsenUiTokens.NEBULA_TEXT_MUTED and RGB_MASK)
		private const val CURRENT_MARKER = ROUTE_CURRENT
		/** The player marker: a light blue that reads on terrain and differs from every route colour. */
		private const val PLAYER_COLOR = 0xFF4AD0FF.toInt()
		private const val OVERLAY_INSET = 6
		private const val VIEW_BUTTON_HEIGHT = 15
		/** Height of the map's top edge that the buttons cover. */
		private const val BUTTON_STRIP = OVERLAY_INSET * 2 + VIEW_BUTTON_HEIGHT
		private const val VIEW_BUTTON_PAD = 6
		private const val VIEW_BUTTON_GAP = 4
		private const val BADGE_HALF = 6
		/** Larger groups name only the selected point until the map is zoomed in. */
		private const val MAX_NAMED_POINTS = 24
		private const val FINISH_LABEL = "Finish"
		private const val CANCEL_LABEL = "Cancel"
		private const val NO_WORLD_NOTE = "No world loaded"
		private const val OTHER_ISLAND_NOTE = "Terrain shows on the island you are on"
	}
}
