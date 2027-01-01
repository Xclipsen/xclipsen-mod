package de.xclipsen.ircbridge

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.brigadier.suggestion.Suggestions
import com.mojang.brigadier.suggestion.SuggestionsBuilder
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font.DisplayMode
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.EnumMap
import java.util.Locale
import java.util.PriorityQueue
import java.util.concurrent.CompletableFuture
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

enum class XclipsenWaypointType(val serializedName: String, val displayName: String) {
	WAYPOINT("waypoint", "Waypoint"),
	OUTLINED_WAYPOINT("outlined_waypoint", "Outlined Waypoint"),
	HIGHLIGHT("highlight", "Highlight"),
	OUTLINED_HIGHLIGHT("outlined_highlight", "Outlined Highlight"),
	OUTLINE("outline", "Outline"),
	;

	val hasFill: Boolean get() = this != OUTLINE
	val hasOutline: Boolean get() = this == OUTLINED_WAYPOINT || this == OUTLINED_HIGHLIGHT || this == OUTLINE
	val hasBeacon: Boolean get() = this == WAYPOINT || this == OUTLINED_WAYPOINT

	fun next(): XclipsenWaypointType = entries[(ordinal + 1) % entries.size]

	companion object {
		fun from(value: String?): XclipsenWaypointType = entries.firstOrNull {
			it.serializedName.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true)
		} ?: WAYPOINT
	}
}

class XclipsenWaypoint {
	@JvmField var x: Int = 0
	@JvmField var y: Int = 0
	@JvmField var z: Int = 0
	@JvmField var name: String = "Waypoint"
	@JvmField var colorHex: String = DEFAULT_COLOR
	@JvmField var alpha: Float = DEFAULT_ALPHA
	@JvmField var enabled: Boolean = true
	/** Target block of the etherwarp assist: the profile action looks at it, sneaks and warps on top. */
	@JvmField var etherwarp: Boolean = false
	/**
	 * Etherwarp chain point (implies [etherwarp]): after the keybind warped here, it warps straight on to the next
	 * waypoint of the route when that is an etherwarp waypoint too.
	 */
	@JvmField var etherwarpChain: Boolean = false

	/** [etherwarp] and [etherwarpChain] as one choice (no backing field, so it is not saved twice). */
	var etherwarpKind: EtherwarpKind
		get() = when {
			etherwarpChain -> EtherwarpKind.CHAIN
			etherwarp -> EtherwarpKind.TARGET
			else -> EtherwarpKind.NONE
		}
		set(value) {
			etherwarp = value != EtherwarpKind.NONE
			etherwarpChain = value == EtherwarpKind.CHAIN
		}

	enum class EtherwarpKind(val label: String) {
		NONE("Off"),
		TARGET("Etherwarp"),
		CHAIN("Etherwarp chain");

		fun next(): EtherwarpKind = entries[(ordinal + 1) % entries.size]
	}

	fun copy(): XclipsenWaypoint = XclipsenWaypoint().also { it.assign(this) }

	/** Takes over every value of [from]. */
	fun assign(from: XclipsenWaypoint) {
		x = from.x
		y = from.y
		z = from.z
		name = from.name
		colorHex = from.colorHex
		alpha = from.alpha
		enabled = from.enabled
		etherwarp = from.etherwarp
		etherwarpChain = from.etherwarpChain
	}

	companion object {
		const val DEFAULT_COLOR = "#00FF00"
		const val DEFAULT_ALPHA = 0.5f
	}
}

class XclipsenWaypointGroup {
	@JvmField var name: String = "Waypoints"
	@JvmField var island: String = IslandType.HUB.name
	@JvmField var ordered: Boolean = false
	@JvmField var renderThroughWalls: Boolean = true
	@JvmField var waypointType: String = XclipsenWaypointType.WAYPOINT.serializedName
	/** Waypoints of this group closer than this many blocks to the camera are not drawn; 0 keeps them always visible. */
	@JvmField var hideWithinBlocks: Int = 0
	/** Draw waypoint names in the world; off keeps them for the editor only (route numbers stay visible). */
	@JvmField var showNames: Boolean = true
	/** Ordered groups: draw every waypoint with its number instead of only the previous, current and next one. */
	@JvmField var showFullRoute: Boolean = false
	/** Ordered groups: draw the route line through every waypoint in order, not only to the next one. */
	@JvmField var routeLineThroughAll: Boolean = false
	/** Only waypoints whose block is not air or liquid are shown; an ordered route skips the others (unloaded chunks count as present). */
	@JvmField var requireBlock: Boolean = false
	@JvmField var waypoints: MutableList<XclipsenWaypoint> = mutableListOf()

	fun copy(): XclipsenWaypointGroup = XclipsenWaypointGroup().also {
		it.assign(this)
		it.waypoints = waypoints.map(XclipsenWaypoint::copy).toMutableList()
	}

	/** Takes over every setting of [from], not its waypoints. */
	fun assign(from: XclipsenWaypointGroup) {
		name = from.name
		island = from.island
		ordered = from.ordered
		renderThroughWalls = from.renderThroughWalls
		waypointType = from.waypointType
		hideWithinBlocks = from.hideWithinBlocks
		showNames = from.showNames
		showFullRoute = from.showFullRoute
		routeLineThroughAll = from.routeLineThroughAll
		requireBlock = from.requireBlock
	}
}

enum class WaypointImportFormat(val displayName: String) {
	SKYBLOCKER("Skyblocker"),
	SKYTILS("Skytils"),
	SNOOPY("Snoopy"),
}

/** The block a coordinate from chat lies in: -10.4 is in block -11, not -10. Null for no number or one off the map. */
internal fun chatCoordinateBlock(text: String?): Int? =
	text?.toDoubleOrNull()?.takeIf { it in -MAX_CHAT_COORDINATE..MAX_CHAT_COORDINATE }?.let { floor(it).toInt() }

private const val MAX_CHAT_COORDINATE = 30_000_000.0

object WaypointFeature {
	private val geometryBuffers = XclipsenGeometryBuffers()
	sealed interface ImportResult {
		data class Success(val groups: List<XclipsenWaypointGroup>, val format: WaypointImportFormat) : ImportResult
		data class Failure(val message: String) : ImportResult
	}

	data class AppendResult(
		val groupsAdded: Int,
		val waypointsAdded: Int,
		val waypointsSkipped: Int,
	)

	data class CommandResult(val success: Boolean, val message: String)

	enum class OrderedAction {
		NEXT,
		PREVIOUS,
		FIRST,
		RESET,
	}

	private data class RuntimeWaypoint(
		val x: Int,
		val y: Int,
		val z: Int,
		val name: String,
		val red: Float,
		val green: Float,
		val blue: Float,
		val alpha: Float,
		val enabled: Boolean,
		val etherwarp: Boolean = false,
		val etherwarpChain: Boolean = false,
	) {
		val center = Vec3(x + 0.5, y + 0.5, z + 0.5)
		val box = AABB(x.toDouble(), y.toDouble(), z.toDouble(), x + 1.0, y + 1.0, z + 1.0)
	}

	private data class RuntimeGroup(
		val name: String,
		val island: IslandType,
		val ordered: Boolean,
		val throughWalls: Boolean,
		val type: XclipsenWaypointType,
		val hideWithinSquared: Double,
		val waypoints: List<RuntimeWaypoint>,
		var currentIndex: Int = 0,
		val showNames: Boolean = true,
		val showFullRoute: Boolean = false,
		val routeLineThroughAll: Boolean = false,
		val requireBlock: Boolean = false,
		val progress: RouteProgress = RouteProgress(waypoints.size),
	) {
		val enabledIndices: IntArray = waypoints.indices.filter { waypoints[it].enabled }.toIntArray()
		/** With [requireBlock]: waypoints whose block is currently air (refreshed every few ticks). */
		val missing = BooleanArray(waypoints.size)
		var missingVersion = 0
		private var routeKey = Long.MIN_VALUE
		private var route = enabledIndices
		private var drawnKey = Int.MIN_VALUE
		private var drawnRoute = enabledIndices

		/** The route without waypoints whose block is gone, for the line through all points (cached per block check). */
		val drawnRouteIndices: IntArray
			get() {
				if (!requireBlock) return enabledIndices
				if (drawnKey != missingVersion) {
					drawnRoute = enabledIndices.filter { !missing[it] }.toIntArray()
					drawnKey = missingVersion
				}
				return drawnRoute
			}

		/** Whether the waypoint is drawn and can be reached: always, unless the group needs a block and it is gone. */
		fun isPresent(index: Int): Boolean = !requireBlock || !missing[index]

		/**
		 * Route order: the enabled waypoints whose block is present, plus the current one as the anchor even when its
		 * block is gone, so the route never jumps back to the start.
		 */
		val routeIndices: IntArray
			get() {
				if (!requireBlock) return enabledIndices
				val key = (missingVersion.toLong() shl 32) or (currentIndex.toLong() and 0xFFFFFFFFL)
				if (key != routeKey) {
					route = enabledIndices.filter { !missing[it] || it == currentIndex }.toIntArray()
					routeKey = key
				}
				return route
			}
	}

	private data class TemporaryWaypoint(val waypoint: RuntimeWaypoint)
	private data class ChatCoordinatePattern(val regex: Regex, val areaGroup: String? = null, val wholeBody: Boolean = false)
	private data class PlayerChatLine(val sender: String, val body: String)

	private data class RenderCandidate(
		val waypoint: RuntimeWaypoint,
		val type: XclipsenWaypointType,
		val throughWalls: Boolean,
		val red: Float,
		val green: Float,
		val blue: Float,
		val orderedNumber: Int? = null,
		val temporary: Boolean = false,
		val hideWithinSquared: Double = 0.0,
		val showName: Boolean = true,
	) {
		val cullBox: AABB = if (type.hasBeacon) {
			AABB(waypoint.x.toDouble(), waypoint.y.toDouble(), waypoint.z.toDouble(), waypoint.x + 1.0, max(BEACON_MAX_Y, waypoint.y + 1.0), waypoint.z + 1.0)
		} else {
			waypoint.box
		}
	}

	private data class DistanceCandidate(val candidate: RenderCandidate, val distance: Double)

	private val runtimeByIsland = EnumMap<IslandType, MutableList<RuntimeGroup>>(IslandType::class.java)
	private var routeLineChannels = ClientColor.rgbFloatChannels(DEFAULT_RGB)
	private var etherwarpRgb = DEFAULT_ETHERWARP_RGB
	private var etherwarpChannels = ClientColor.rgbFloatChannels(DEFAULT_ETHERWARP_RGB)
	private val renderCandidates = ArrayList<RenderCandidate>(MAX_RENDER_MARKERS)
	private val labelCandidates = ArrayList<RenderCandidate>(MAX_RENDER_LABELS)
	private val labelMatrix = Matrix4f()
	private var temporaryWaypoint: TemporaryWaypoint? = null
	private var selectionDirty = true
	private var selectionIsland = IslandType.NONE
	private var selectionChunkX = Int.MIN_VALUE
	private var selectionChunkZ = Int.MIN_VALUE
	private var lastIsland = IslandType.NONE
	private var lastRenderedMarkers = 0
	private var lastRenderedLabels = 0
	private var lastRenderedRouteLines = 0
	private var lastRenderedRouteSegments = 0
	private var lastChatPrompt: String = ""
	private var lastChatPromptAt = 0L
	private var blockCheckTicks = 0
	private var blockCheckDue = true

	fun normalizeGroups(groups: MutableList<XclipsenWaypointGroup>?): MutableList<XclipsenWaypointGroup> {
		val normalized = ArrayList<XclipsenWaypointGroup>()
		var waypointCount = 0
		// Gson can deliver null entries from hand-edited JSON; skip them instead of failing the whole config load.
		val sourceGroups: List<XclipsenWaypointGroup?> = groups.orEmpty()
		for (candidateGroup in sourceGroups) {
			val sourceGroup = candidateGroup ?: continue
			if (normalized.size >= MAX_GROUPS || waypointCount >= MAX_WAYPOINTS) break
			val island = parseIsland(sourceGroup.island) ?: continue
			val waypoints = ArrayList<XclipsenWaypoint>()
			val sourceWaypoints: List<XclipsenWaypoint?> = sourceGroup.waypoints.orEmpty()
			for (candidate in sourceWaypoints) {
				val source = candidate ?: continue
				if (waypointCount + waypoints.size >= MAX_WAYPOINTS || waypoints.size >= MAX_WAYPOINTS_PER_GROUP) break
				normalizeWaypoint(source)?.let(waypoints::add)
			}
			normalized += XclipsenWaypointGroup().also {
				it.name = cleanText(sourceGroup.name, MAX_GROUP_NAME_LENGTH, "Waypoints", allowEmpty = false)
				it.island = island.name
				it.ordered = sourceGroup.ordered
				it.renderThroughWalls = sourceGroup.renderThroughWalls
				it.waypointType = XclipsenWaypointType.from(sourceGroup.waypointType).serializedName
				it.hideWithinBlocks = sourceGroup.hideWithinBlocks.coerceIn(0, MAX_HIDE_WITHIN_BLOCKS)
				it.showNames = sourceGroup.showNames
				it.showFullRoute = sourceGroup.showFullRoute
				it.routeLineThroughAll = sourceGroup.routeLineThroughAll
				it.requireBlock = sourceGroup.requireBlock
				it.waypoints = waypoints
			}
			waypointCount += waypoints.size
		}
		return normalized
	}

	fun onConfigChanged() {
		// Config saves (any module toggle) rebuild the runtime groups; keep each route's progress by island, position, and name.
		// The current waypoint is remembered by index and block, so reordering the route keeps it on the same waypoint.
		// Keyed by island, name and how many same-named groups come before it, so adding, removing or duplicating other
		// groups keeps every route's progress.
		val previousProgress = HashMap<Triple<IslandType, String, Int>, Pair<Int, Long>>()
		val previousGroups = HashMap<Triple<IslandType, String, Int>, RuntimeGroup>()
		for ((island, groups) in runtimeByIsland) {
			val seen = HashMap<String, Int>()
			for (group in groups) {
				val occurrence = seen.merge(group.name, 1, Int::plus)!! - 1
				val current = group.waypoints.getOrNull(group.currentIndex) ?: continue
				if (!group.ordered) continue
				val key = Triple(island, group.name, occurrence)
				previousProgress[key] = group.currentIndex to BlockPos.asLong(current.x, current.y, current.z)
				previousGroups[key] = group
			}
		}
		val seenNames = EnumMap<IslandType, HashMap<String, Int>>(IslandType::class.java)
		runtimeByIsland.clear()
		val config = XclipsenIrcBridgeClient.instance?.config() ?: run {
			invalidateSelection()
			return
		}
		for (group in config.waypointGroups) {
			val island = parseIsland(group.island) ?: continue
			val runtimeWaypoints = group.waypoints.mapNotNull { waypoint ->
				val rgb = ClientColor.parseRgb(waypoint.colorHex) ?: DEFAULT_RGB
				val channels = ClientColor.rgbFloatChannels(rgb)
				RuntimeWaypoint(
					waypoint.x,
					waypoint.y,
					waypoint.z,
					waypoint.name,
					channels.red,
					channels.green,
					channels.blue,
					waypoint.alpha.coerceIn(0f, 1f),
					waypoint.enabled,
					waypoint.etherwarp || waypoint.etherwarpChain,
					waypoint.etherwarpChain,
				)
			}
			val islandGroups = runtimeByIsland.getOrPut(island) { arrayListOf() }
			val key = Triple(island, group.name, seenNames.getOrPut(island) { HashMap() }.merge(group.name, 1, Int::plus)!! - 1)
			islandGroups += RuntimeGroup(
				group.name,
				island,
				group.ordered,
				group.renderThroughWalls,
				XclipsenWaypointType.from(group.waypointType),
				group.hideWithinBlocks.coerceIn(0, MAX_HIDE_WITHIN_BLOCKS).let { (it * it).toDouble() },
				runtimeWaypoints,
				currentIndex = restoredIndex(previousProgress[key], runtimeWaypoints),
				showNames = group.showNames,
				showFullRoute = group.showFullRoute,
				routeLineThroughAll = group.routeLineThroughAll,
				requireBlock = group.requireBlock,
				progress = restoredProgress(previousGroups[key], runtimeWaypoints),
			)
		}
		blockCheckDue = true
		routeLineChannels = ClientColor.rgbFloatChannels(ClientColor.parseRgb(config.waypointLineColorHex) ?: DEFAULT_RGB)
		etherwarpRgb = ClientColor.parseRgb(config.waypointEtherwarpColorHex) ?: DEFAULT_ETHERWARP_RGB
		etherwarpChannels = ClientColor.rgbFloatChannels(etherwarpRgb)
		if (!config.waypointsModuleEnabled) temporaryWaypoint = null
		invalidateSelection()
	}

	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		val island = LocationTracker.currentIsland
		if (!config.waypointsModuleEnabled || !LocationTracker.isOnHypixelSkyBlock || client.player == null || client.level == null) {
			if (temporaryWaypoint != null) {
				temporaryWaypoint = null
				invalidateSelection()
			}
			return
		}
		if (island != lastIsland) {
			// Route progress stays per island for the session, so a lobby swap or a quick visit elsewhere keeps it.
			temporaryWaypoint = null
			lastIsland = island
			invalidateSelection()
		}
		val playerPosition = client.player!!.position()
		val temporary = temporaryWaypoint
		if (temporary != null && playerPosition.distanceToSqr(temporary.waypoint.center) <= TEMPORARY_REMOVE_DISTANCE_SQUARED) {
			temporaryWaypoint = null
			invalidateSelection()
		}
		var routeChanged = false
		if (blockCheckDue || ++blockCheckTicks >= BLOCK_CHECK_INTERVAL_TICKS) {
			blockCheckTicks = 0
			blockCheckDue = false
			if (refreshMissingBlocks(client.level!!, runtimeByIsland[island].orEmpty())) routeChanged = true
		}
		for (group in runtimeByIsland[island].orEmpty()) {
			if (group.ordered && advanceOrderedGroup(group, playerPosition, config)) routeChanged = true
		}
		if (routeChanged) invalidateSelection()
	}

	fun render(context: LevelRenderContext) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		val client = Minecraft.getInstance()
		if (!config.waypointsModuleEnabled || !LocationTracker.isOnHypixelSkyBlock || client.level == null) {
			resetRenderCounts()
			return
		}
		val island = LocationTracker.currentIsland
		if (!isRenderableIsland(island)) {
			resetRenderCounts()
			return
		}

		val cameraPos = context.levelState().cameraRenderState.pos
		ensureRenderSelection(island, cameraPos, config)
		if (renderCandidates.isEmpty()) {
			resetRenderCounts()
			return
		}

		val frustum = context.gameRenderer().mainCamera().cullFrustum
		val matrices = context.poseStack()
		val consumers = geometryBuffers.begin(context)
		var normalLineLayer: RenderType? = null
		var xrayLineLayer: RenderType? = null
		var normalFillLayer: RenderType? = null
		var xrayFillLayer: RenderType? = null
		var normalLineConsumer: VertexConsumer? = null
		var xrayLineConsumer: VertexConsumer? = null
		var normalFillConsumer: VertexConsumer? = null
		var xrayFillConsumer: VertexConsumer? = null
		labelCandidates.clear()

		fun lineConsumer(throughWalls: Boolean): VertexConsumer = if (throughWalls) {
			xrayLineConsumer ?: run {
				val layer = XclipsenRenderLayers.getXrayLine(DEFAULT_OUTLINE_WIDTH.toDouble())
				xrayLineLayer = layer
				consumers.getBuffer(layer).also { xrayLineConsumer = it }
			}
		} else {
			normalLineConsumer ?: run {
				val layer = RenderTypes.lines()
				normalLineLayer = layer
				consumers.getBuffer(layer).also { normalLineConsumer = it }
			}
		}

		fun fillConsumer(throughWalls: Boolean): VertexConsumer = if (throughWalls) {
			xrayFillConsumer ?: run {
				val layer = XclipsenRenderLayers.getXrayFill()
				xrayFillLayer = layer
				consumers.getBuffer(layer).also { xrayFillConsumer = it }
			}
		} else {
			normalFillConsumer ?: run {
				val layer = RenderTypes.debugFilledBox()
				normalFillLayer = layer
				consumers.getBuffer(layer).also { normalFillConsumer = it }
			}
		}

		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		val pose = matrices.last()
		var renderedMarkers = 0
		for (candidate in renderCandidates) {
			val waypoint = candidate.waypoint
			// The selection is cached per chunk, so the group's hide range is checked against the live camera position every frame.
			if (candidate.hideWithinSquared > 0.0 && waypoint.center.distanceToSqr(cameraPos) < candidate.hideWithinSquared) continue
			if (!frustum.isVisible(candidate.cullBox)) continue
			if (candidate.type.hasFill) {
				val consumer = fillConsumer(candidate.throughWalls)
				XclipsenWorldRenderUtils.drawFilledBox(
					pose,
					consumer,
					waypoint.box.minX.toFloat(), waypoint.box.minY.toFloat(), waypoint.box.minZ.toFloat(),
					waypoint.box.maxX.toFloat(), waypoint.box.maxY.toFloat(), waypoint.box.maxZ.toFloat(),
					candidate.red, candidate.green, candidate.blue, waypoint.alpha,
				)
			}
			if (candidate.type.hasOutline) {
				XclipsenWorldRenderUtils.drawBox(
					pose,
					lineConsumer(candidate.throughWalls),
					waypoint.box,
					candidate.red,
					candidate.green,
					candidate.blue,
					1f,
					DEFAULT_OUTLINE_WIDTH,
				)
			}
			if (labelCandidates.size < MAX_RENDER_LABELS) labelCandidates += candidate
			renderedMarkers++
		}

		var routeLines = 0
		if (config.waypointRenderLine) {
			val channels = routeLineChannels
			val start = XclipsenWorldRenderUtils.crosshairStart(context, cameraPos, ROUTE_LINE_START_OFFSET)
			var consumer: VertexConsumer? = null
			for (group in runtimeByIsland[island].orEmpty()) {
				val next = group.nextEnabledWaypoint() ?: continue
				XclipsenWorldRenderUtils.drawLine(
					pose,
					consumer ?: lineConsumer(true).also { consumer = it },
					start,
					next.center,
					channels.red,
					channels.green,
					channels.blue,
					config.waypointLineAlpha,
					config.waypointLineWidth,
				)
				routeLines++
				if (routeLines >= MAX_ROUTE_LINES) break
			}
			var segments = 0
			for (group in runtimeByIsland[island].orEmpty()) {
				if (!group.ordered || !group.routeLineThroughAll) continue
				val path = group.drawnRouteIndices
				if (path.size < 2) continue
				val pathConsumer = lineConsumer(group.throughWalls)
				// Routes loop: after the last waypoint the first is next again, so the line closes the circle.
				val steps = if (path.size > 2) path.size else path.size - 1
				for (step in 1..steps) {
					if (segments >= MAX_ROUTE_SEGMENTS) break
					val from = group.waypoints[path[step - 1]]
					val to = group.waypoints[path[step % path.size]]
					// A hop between two etherwarp waypoints is a warp of a chain: drawn in the etherwarp color.
					val segment = if (from.etherwarpChain && to.etherwarp) etherwarpChannels else channels
					XclipsenWorldRenderUtils.drawLine(
						pose,
						pathConsumer,
						from.center,
						to.center,
						segment.red,
						segment.green,
						segment.blue,
						config.waypointLineAlpha,
						config.waypointLineWidth,
					)
					segments++
				}
			}
			lastRenderedRouteSegments = segments
		}

		matrices.popPose()

		for (candidate in labelCandidates) drawLabel(context, candidate, cameraPos)
		lastRenderedMarkers = renderedMarkers
		lastRenderedLabels = labelCandidates.size
		lastRenderedRouteLines = routeLines
	}

	fun parseClipboard(input: String, defaultIsland: IslandType, format: WaypointImportFormat): ImportResult {
		if (input.isBlank()) return ImportResult.Failure("Clipboard is empty.")
		if (input.length > MAX_CLIPBOARD_CHARS) return ImportResult.Failure("Clipboard waypoint data is too large.")
		if (!isRenderableIsland(defaultIsland)) return ImportResult.Failure("Select a recognized SkyBlock island first.")
		return try {
			val trimmed = input.trim()
			val groups = when (format) {
				WaypointImportFormat.SKYBLOCKER -> parseSkyblocker(trimmed, defaultIsland)
				WaypointImportFormat.SKYTILS -> parseSkytils(trimmed, defaultIsland)
				WaypointImportFormat.SNOOPY -> parseSnoopy(trimmed, defaultIsland)
			}
			if (groups.isEmpty()) ImportResult.Failure("No valid ${format.displayName} waypoints were found.")
			else ImportResult.Success(groups, format)
		} catch (_: IllegalArgumentException) {
			ImportResult.Failure("Clipboard data is not valid ${format.displayName} waypoint data.")
		} catch (_: StackOverflowError) {
			ImportResult.Failure("${format.displayName} waypoint data is nested too deeply.")
		} catch (_: Exception) {
			ImportResult.Failure("${format.displayName} waypoint data could not be decoded safely.")
		}
	}

	fun toSkyblocker(groups: List<XclipsenWaypointGroup>): String {
		val root = JsonArray()
		for (group in normalizeGroups(groups.map(XclipsenWaypointGroup::copy).toMutableList())) {
			if (group.waypoints.isEmpty()) continue
			val groupJson = JsonObject()
			groupJson.addProperty("name", group.name)
			groupJson.addProperty("island", skyblockerIslandId(parseIsland(group.island) ?: IslandType.HUB))
			groupJson.addProperty("ordered", group.ordered)
			groupJson.addProperty("renderThroughWalls", group.renderThroughWalls)
			groupJson.addProperty("waypointType", XclipsenWaypointType.from(group.waypointType).serializedName)
			groupJson.addProperty("hideWithinBlocks", group.hideWithinBlocks)
			val waypointsJson = JsonArray()
			for (waypoint in group.waypoints) {
				val rgb = ClientColor.parseRgb(waypoint.colorHex) ?: DEFAULT_RGB
				val channels = ClientColor.rgbFloatChannels(rgb)
				val waypointJson = JsonObject()
				waypointJson.add("pos", JsonArray().also { pos -> pos.add(waypoint.x); pos.add(waypoint.y); pos.add(waypoint.z) })
				waypointJson.addProperty("name", waypoint.name)
				waypointJson.add("colorComponents", JsonArray().also { color -> color.add(channels.red); color.add(channels.green); color.add(channels.blue) })
				waypointJson.addProperty("alpha", waypoint.alpha.coerceIn(0f, 1f))
				waypointJson.addProperty("shouldRender", waypoint.enabled)
				waypointsJson.add(waypointJson)
			}
			groupJson.add("waypoints", waypointsJson)
			root.add(groupJson)
		}
		val output = ByteArrayOutputStream()
		GZIPOutputStream(output).use { gzip -> gzip.write(GSON.toJson(root).toByteArray(StandardCharsets.UTF_8)) }
		return SKYBLOCKER_PREFIX + Base64.getEncoder().encodeToString(output.toByteArray())
	}

	fun appendImportedGroups(
		target: MutableList<XclipsenWaypointGroup>,
		imported: List<XclipsenWaypointGroup>,
		overrideIsland: IslandType?,
		sortWaypoints: Boolean,
	): AppendResult {
		var currentGroups = target.size
		var currentWaypoints = target.sumOf { it.waypoints.size }
		var groupsAdded = 0
		var waypointsAdded = 0
		var waypointsSkipped = 0
		for (source in normalizeGroups(imported.map(XclipsenWaypointGroup::copy).toMutableList())) {
			if (currentGroups >= MAX_GROUPS || currentWaypoints >= MAX_WAYPOINTS) {
				waypointsSkipped += source.waypoints.size
				continue
			}
			val available = minOf(MAX_WAYPOINTS - currentWaypoints, MAX_WAYPOINTS_PER_GROUP)
			val accepted = source.waypoints.take(available).map(XclipsenWaypoint::copy).toMutableList()
			if (sortWaypoints) accepted.sortWith(WAYPOINT_NAME_COMPARATOR)
			val group = source.copy().also {
				if (overrideIsland != null) it.island = overrideIsland.name
				it.waypoints = accepted
			}
			target += group
			currentGroups++
			currentWaypoints += accepted.size
			groupsAdded++
			waypointsAdded += accepted.size
			waypointsSkipped += source.waypoints.size - accepted.size
		}
		return AppendResult(groupsAdded, waypointsAdded, waypointsSkipped)
	}

	fun orderedAction(action: OrderedAction, groupName: String?): CommandResult {
		val island = LocationTracker.currentIsland
		if (!LocationTracker.isOnHypixelSkyBlock || !isRenderableIsland(island)) {
			return CommandResult(false, "Ordered waypoints require a recognized Hypixel SkyBlock island.")
		}
		if (XclipsenIrcBridgeClient.instance?.config()?.waypointsModuleEnabled != true) {
			return CommandResult(false, "The Waypoints module is disabled.")
		}
		val eligible = runtimeByIsland[island].orEmpty().filter { group -> group.ordered && group.routeIndices.isNotEmpty() }
		if (eligible.isEmpty()) return CommandResult(false, "No ordered waypoint group with enabled waypoints is available on this island.")
		val group = if (groupName.isNullOrBlank()) {
			if (eligible.size != 1) {
				return CommandResult(false, "Multiple ordered groups are active. Add a group name: ${eligible.joinToString { it.name }}")
			}
			eligible.single()
		} else {
			val cleaned = cleanText(groupName, MAX_GROUP_NAME_LENGTH, "", allowEmpty = true)
			val matches = eligible.filter { it.name.equals(cleaned, ignoreCase = true) }
			if (matches.size > 1) return CommandResult(false, "Multiple active ordered groups are named '$cleaned'. Rename one in the waypoint editor.")
			matches.singleOrNull() ?: return CommandResult(false, "No ordered group named '$cleaned' with enabled waypoints is active on this island.")
		}
		val enabledIndices = group.routeIndices
		if (enabledIndices.isEmpty()) return CommandResult(false, "The selected ordered group has no enabled waypoints.")
		val currentPosition = enabledIndices.indexOf(group.currentIndex).takeIf { it >= 0 } ?: 0
		group.currentIndex = when (action) {
			OrderedAction.NEXT -> enabledIndices[(currentPosition + 1) % enabledIndices.size]
			OrderedAction.PREVIOUS -> enabledIndices[(currentPosition - 1 + enabledIndices.size) % enabledIndices.size]
			OrderedAction.FIRST, OrderedAction.RESET -> enabledIndices.first()
		}
		group.progress.hold()
		invalidateSelection()
		return CommandResult(true, "Ordered group '${group.name}' is now at waypoint ${group.currentIndex + 1}/${group.waypoints.size}.")
	}

	/**
	 * Live route position (waypoint index) of the ordered group at [islandGroupIndex] among the saved groups of [island],
	 * for the editor; null when that position holds no ordered group named [groupName].
	 */
	fun orderedProgress(island: IslandType, islandGroupIndex: Int, groupName: String): Int? =
		runtimeGroup(island, islandGroupIndex, groupName)?.currentIndex

	/** For the editor map: the waypoint the etherwarp keybind would warp to next in that saved route, or null. */
	fun nextEtherwarpIndex(island: IslandType, islandGroupIndex: Int, groupName: String): Int? {
		val group = runtimeGroup(island, islandGroupIndex, groupName) ?: return null
		return group.nextEtherwarpIndex(group.routeIndices)
	}

	/** Editor action: moves the live route of that group to [waypointIndex]; false when no saved route matches. */
	fun setOrderedProgress(island: IslandType, islandGroupIndex: Int, groupName: String, waypointIndex: Int): Boolean {
		val group = runtimeGroup(island, islandGroupIndex, groupName) ?: return false
		if (waypointIndex !in group.enabledIndices) return false
		group.currentIndex = waypointIndex
		group.progress.hold()
		invalidateSelection()
		return true
	}

	private fun runtimeGroup(island: IslandType, islandGroupIndex: Int, groupName: String): RuntimeGroup? =
		runtimeByIsland[island]?.getOrNull(islandGroupIndex)?.takeIf { it.ordered && it.name == groupName }

	fun suggestOrderedGroups(builder: SuggestionsBuilder): CompletableFuture<Suggestions> {
		val remaining = builder.remainingLowerCase
		for (group in runtimeByIsland[LocationTracker.currentIsland].orEmpty()) {
			if (group.ordered && group.enabledIndices.isNotEmpty() && group.name.lowercase(Locale.ROOT).startsWith(remaining)) {
				builder.suggest(group.name)
			}
		}
		return builder.buildFuture()
	}

	fun setTemporaryWaypoint(x: Int, y: Int, z: Int, area: String): CommandResult {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return CommandResult(false, "Waypoints are unavailable.")
		if (!config.waypointsModuleEnabled) {
			return CommandResult(false, "Enable Waypoints first.")
		}
		if (!LocationTracker.isOnHypixelSkyBlock || !isRenderableIsland(LocationTracker.currentIsland)) {
			return CommandResult(false, "Temporary waypoints require a recognized Hypixel SkyBlock island.")
		}
		if (!validCoordinates(x, y, z)) return CommandResult(false, "Temporary waypoint coordinates are outside world bounds.")
		val cleanArea = cleanText(area, MAX_WAYPOINT_NAME_LENGTH, "Chat Waypoint", allowEmpty = false)
		temporaryWaypoint = TemporaryWaypoint(
			RuntimeWaypoint(x, y, z, cleanArea, 0f, 1f, 0f, XclipsenWaypoint.DEFAULT_ALPHA, true),
		)
		invalidateSelection()
		return CommandResult(true, "Displayed temporary waypoint at x: $x y: $y z: $z${if (area.isBlank()) "" else " | $cleanArea"}")
	}

	fun onChatMessage(message: Component) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!config.waypointsModuleEnabled || !config.waypointChatEnabled || !LocationTracker.isOnHypixelSkyBlock) return
		val plain = message.string
		if (plain.startsWith("[Xclipsen]")) return
		// Only other players' chat lines can offer a waypoint; system, NPC, and own messages such as shareposition never do.
		val chatLine = parsePlayerChatLine(plain) ?: return
		val ownName = Minecraft.getInstance().player?.gameProfile?.name ?: return
		if (chatLine.sender.equals(ownName, ignoreCase = true)) return
		for (pattern in CHAT_COORDINATE_PATTERNS) {
			val match = (if (pattern.wholeBody) pattern.regex.matchEntire(chatLine.body.trim()) else pattern.regex.find(chatLine.body)) ?: continue
			val x = chatCoordinateBlock(match.groups["x"]?.value) ?: continue
			val y = chatCoordinateBlock(match.groups["y"]?.value) ?: continue
			val z = chatCoordinateBlock(match.groups["z"]?.value) ?: continue
			if (!validCoordinates(x, y, z)) continue
			val area = cleanText(pattern.areaGroup?.let { match.groups[it]?.value }, MAX_WAYPOINT_NAME_LENGTH, "", allowEmpty = true)
			val dedupeKey = "$x:$y:$z:$area"
			val now = System.currentTimeMillis()
			if (dedupeKey == lastChatPrompt && now - lastChatPromptAt < CHAT_PROMPT_DEDUPE_MS) return
			lastChatPrompt = dedupeKey
			lastChatPromptAt = now
			val command = buildString {
				append("/xclipsen waypoints individual ").append(x).append(' ').append(y).append(' ').append(z)
				if (area.isNotBlank()) append(' ').append(area)
			}
			val prompt = Component.literal("[Xclipsen] ").withStyle(ChatFormatting.DARK_AQUA)
				.append(
					Component.literal("Click to display waypoint at x: $x y: $y z: $z").withStyle { style ->
						style.withColor(ChatFormatting.AQUA).withClickEvent(ClickEvent.RunCommand(command))
					},
				)
				.append(if (area.isBlank()) Component.empty() else Component.literal(" at $area").withStyle(ChatFormatting.AQUA))
			Minecraft.getInstance().player?.sendSystemMessage(prompt)
			return
		}
	}

	private fun parsePlayerChatLine(plain: String): PlayerChatLine? {
		val separator = plain.indexOf(": ")
		if (separator <= 0 || separator > MAX_CHAT_PREFIX_LENGTH) return null
		val prefix = plain.substring(0, separator).trim()
		if (prefix.startsWith("[NPC]") || prefix.startsWith("To ")) return null
		val sender = CHAT_SENDER_PATTERN.find(prefix)?.groups?.get("name")?.value ?: return null
		return PlayerChatLine(sender, plain.substring(separator + 2))
	}

	/** Next etherwarp target of an ordered route on the current island, or why there is none. */
	sealed interface EtherwarpLookup {
		data class Target(
			val island: IslandType,
			val groupIndex: Int,
			val groupName: String,
			val waypointIndex: Int,
			/** Route position at lookup time; the landing only advances a route that has not moved since. */
			val fromIndex: Int,
			val x: Int,
			val y: Int,
			val z: Int,
			/** An etherwarp chain point: the warp after it may start from there. */
			val chain: Boolean,
		) : EtherwarpLookup

		data class Unavailable(val message: String) : EtherwarpLookup
	}

	/**
	 * Among the ordered groups of the current island, the one whose next enabled waypoint is an etherwarp waypoint;
	 * with several, the nearest next waypoint wins. Unordered groups are ignored.
	 */
	fun nextEtherwarpTarget(playerPosition: Vec3): EtherwarpLookup {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return EtherwarpLookup.Unavailable("Config is not loaded.")
		if (!config.waypointsModuleEnabled) return EtherwarpLookup.Unavailable("The Waypoints module is disabled.")
		if (!config.waypointEtherwarpEnabled) return EtherwarpLookup.Unavailable("The etherwarp assist is disabled in the waypoint options.")
		val island = LocationTracker.currentIsland
		if (!LocationTracker.isOnHypixelSkyBlock || !isRenderableIsland(island)) {
			return EtherwarpLookup.Unavailable("Etherwarp waypoints require a recognized Hypixel SkyBlock island.")
		}
		var best: EtherwarpLookup.Target? = null
		var bestDistance = Double.MAX_VALUE
		var anyRoute = false
		runtimeByIsland[island].orEmpty().forEachIndexed { groupIndex, group ->
			val enabled = group.routeIndices
			// A route needs a next waypoint: with a single one, "next" would be the current one again.
			if (!group.ordered || enabled.size < 2 || enabled.none { group.waypoints[it].etherwarp }) return@forEachIndexed
			anyRoute = true
			if (group.currentIndex !in enabled) group.currentIndex = enabled.first()
			// The keybind follows only the etherwarp waypoints in route order; walk points in between are skipped.
			val nextIndex = group.nextEtherwarpIndex(enabled) ?: return@forEachIndexed
			val next = group.waypoints[nextIndex]
			val distance = next.center.distanceToSqr(playerPosition)
			if (distance < bestDistance) {
				bestDistance = distance
				best = EtherwarpLookup.Target(island, groupIndex, group.name, nextIndex, group.currentIndex, next.x, next.y, next.z, next.etherwarpChain)
			}
		}
		best?.let { return it }
		if (!anyRoute) return EtherwarpLookup.Unavailable("No ordered waypoint group with etherwarp waypoints on this island.")
		return EtherwarpLookup.Unavailable("No etherwarp target available.")
	}

	/**
	 * Chained etherwarp: after landing on [previous] (the route now stands on it) when that is an etherwarp chain point,
	 * the waypoint right after it in route order when that is an etherwarp waypoint; null otherwise, at [chainStart] (a
	 * full loop) or when the route has moved on.
	 */
	fun chainedEtherwarpTarget(previous: EtherwarpLookup.Target, chainStart: Int): EtherwarpLookup.Target? {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return null
		if (!config.waypointsModuleEnabled || !config.waypointEtherwarpEnabled) return null
		val group = runtimeByIsland[previous.island]?.getOrNull(previous.groupIndex) ?: return null
		if (group.name != previous.groupName || !group.ordered || group.currentIndex != previous.waypointIndex) return null
		val route = group.routeIndices
		val position = route.indexOf(group.currentIndex)
		if (position < 0 || route.size < 2) return null
		val nextIndex = route[(position + 1) % route.size]
		val next = group.waypoints[nextIndex]
		// Only a chain point warps on, and only onto an etherwarp waypoint.
		if (!group.waypoints[group.currentIndex].etherwarpChain) return null
		if (!next.etherwarp || !group.isPresent(nextIndex) || nextIndex == chainStart) return null
		return EtherwarpLookup.Target(previous.island, previous.groupIndex, group.name, nextIndex, group.currentIndex, next.x, next.y, next.z, next.etherwarpChain)
	}

	/** Moves the route of [target] onto its waypoint after a confirmed etherwarp landing there. */
	fun markEtherwarpReached(target: EtherwarpLookup.Target) {
		val group = runtimeByIsland[target.island]?.getOrNull(target.groupIndex) ?: return
		if (group.name != target.groupName || target.waypointIndex !in group.enabledIndices) return
		// The auto-advance may already have moved on: to a walk point before the target, which the warp passed, or past the
		// target; never move the route back.
		val current = group.currentIndex
		val route = group.routeIndices
		if (current != target.fromIndex && !RouteProgress.isBetween(route, target.fromIndex, current, target.waypointIndex)) return
		group.progress.pass(route, target.fromIndex, target.waypointIndex)
		group.currentIndex = target.waypointIndex
		invalidateSelection()
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "unavailable"
		val totalGroups = config.waypointGroups.size
		val orderedGroups = config.waypointGroups.count(XclipsenWaypointGroup::ordered)
		val totalWaypoints = config.waypointGroups.sumOf { it.waypoints.size }
		val activeWaypoints = runtimeByIsland[LocationTracker.currentIsland].orEmpty().sumOf { group -> group.waypoints.count(RuntimeWaypoint::enabled) }
		return "enabled=${config.waypointsModuleEnabled}, chat=${config.waypointChatEnabled}, groups=$totalGroups, ordered=$orderedGroups, " +
			"waypoints=$totalWaypoints, island=${LocationTracker.currentIsland}, active=$activeWaypoints, temporary=${temporaryWaypoint != null}, " +
			"rendered=$lastRenderedMarkers/$MAX_RENDER_MARKERS, labels=$lastRenderedLabels/$MAX_RENDER_LABELS, lines=$lastRenderedRouteLines/$MAX_ROUTE_LINES, segments=$lastRenderedRouteSegments/$MAX_ROUTE_SEGMENTS"
	}

	fun shutdown() {
		runtimeByIsland.clear()
		onWorldChange()
	}

	fun onWorldChange() {
		temporaryWaypoint = null
		blockCheckDue = true
		lastIsland = IslandType.NONE
		lastChatPrompt = ""
		lastChatPromptAt = 0L
		invalidateSelection()
		resetRenderCounts()
	}

	private fun advanceOrderedGroup(group: RuntimeGroup, playerPosition: Vec3, config: BridgeConfig): Boolean {
		val route = group.routeIndices
		if (route.isEmpty()) return false
		if (group.currentIndex !in route) group.currentIndex = route.first()
		if (route.size == 1) return false
		val radiusSquared = config.waypointActivationRadius * config.waypointActivationRadius
		val etherwarpRadiusSquared = config.waypointEtherwarpReachRadius * config.waypointEtherwarpReachRadius
		val progress = group.progress
		for (index in group.waypoints.indices) {
			val waypoint = group.waypoints[index]
			progress.available[index] = group.isPresent(index)
			val distance = waypoint.center.distanceToSqr(playerPosition)
			// An etherwarp waypoint is the block you warp onto: it counts from where you stand on it, with its own radius,
			// so a manual warp close to it also ticks it off.
			val reached = if (waypoint.etherwarp) {
				distanceSquared(playerPosition, waypoint.x + 0.5, waypoint.y + 1.0, waypoint.z + 0.5) < etherwarpRadiusSquared
			} else {
				distance < radiusSquared
			}
			progress.distances[index] = if (reached) distance else RouteProgress.OUT_OF_REACH
		}
		val selected = progress.advance(
			route,
			group.currentIndex,
			nextEtherwarp = group.nextEtherwarpIndex(route) ?: -1,
			allowSkipping = config.waypointAllowSkipping,
			allowBackwards = config.waypointAllowGoingBackwards,
		)
		if (selected < 0) return false
		group.currentIndex = selected
		return true
	}

	/** What the player already visited, kept over a save; after an edit of the points, what is in reach counts as visited. */
	private fun restoredProgress(previous: RuntimeGroup?, waypoints: List<RuntimeWaypoint>): RouteProgress {
		if (previous == null) return RouteProgress(waypoints.size)
		val old = previous.waypoints
		if (old.size == waypoints.size && old.indices.all { old[it].x == waypoints[it].x && old[it].y == waypoints[it].y && old[it].z == waypoints[it].z }) return previous.progress
		return RouteProgress(waypoints.size).also { it.hold() }
	}

	/** Index of the remembered current waypoint in the rebuilt list: same index if it is still there, else by block, else 0. */
	private fun restoredIndex(previous: Pair<Int, Long>?, waypoints: List<RuntimeWaypoint>): Int {
		val (index, cell) = previous ?: return 0
		fun matches(waypoint: RuntimeWaypoint) = BlockPos.asLong(waypoint.x, waypoint.y, waypoint.z) == cell
		waypoints.getOrNull(index)?.let { if (matches(it)) return index }
		return waypoints.indexOfFirst(::matches).coerceAtLeast(0)
	}

	private fun distanceSquared(position: Vec3, x: Double, y: Double, z: Double): Double {
		val dx = position.x - x
		val dy = position.y - y
		val dz = position.z - z
		return dx * dx + dy * dy + dz * dz
	}

	private fun orderedRenderCandidates(group: RuntimeGroup): List<RenderCandidate> {
		if (!group.ordered) return emptyList()
		val enabled = group.routeIndices
		if (enabled.isEmpty()) return emptyList()
		if (group.currentIndex !in enabled) group.currentIndex = enabled.first()
		val currentPosition = enabled.indexOf(group.currentIndex)
		val candidates = ArrayList<RenderCandidate>(if (group.showFullRoute) enabled.size else 3)
		// A waypoint whose block is gone stays the route's anchor but is not drawn.
		fun add(index: Int, rgb: Int?) {
			if (group.isPresent(index)) candidates += group.candidate(index, rgb, orderedNumber = index + 1)
		}
		if (enabled.size == 1) {
			add(group.currentIndex, WHITE_RGB)
			return candidates
		}
		val nextIndex = enabled[(currentPosition + 1) % enabled.size]
		val previousIndex = if (enabled.size > 2) enabled[(currentPosition - 1 + enabled.size) % enabled.size] else -1
		// The next target shows in the etherwarp color when the etherwarp assist would warp to it.
		val nextRgb = if (group.waypoints[nextIndex].etherwarp) etherwarpRgb else GREEN_RGB
		if (group.showFullRoute) {
			for (index in enabled) {
				add(
					index,
					when (index) {
						group.currentIndex -> WHITE_RGB
						nextIndex -> nextRgb
						previousIndex -> RED_RGB
						else -> null
					},
				)
			}
			return candidates
		}
		add(group.currentIndex, WHITE_RGB)
		add(nextIndex, nextRgb)
		if (previousIndex >= 0) add(previousIndex, RED_RGB)
		// With walk points before it, the etherwarp keybind's next target is shown too.
		val nextEtherwarp = group.nextEtherwarpIndex(enabled)
		if (nextEtherwarp != null && nextEtherwarp != nextIndex && nextEtherwarp != previousIndex) add(nextEtherwarp, etherwarpRgb)
		return candidates
	}


	private fun RuntimeGroup.nextEnabledWaypoint(): RuntimeWaypoint? {
		val route = routeIndices
		if (!ordered || route.size < 2) return null
		if (currentIndex !in route) currentIndex = route.first()
		val currentPosition = route.indexOf(currentIndex)
		return waypoints[route[(currentPosition + 1) % route.size]]
	}

	/** The first etherwarp waypoint after the current one in route order (looping), whose block is present; null if none. */
	private fun RuntimeGroup.nextEtherwarpIndex(route: IntArray): Int? {
		val currentPosition = route.indexOf(currentIndex)
		if (currentPosition < 0) return null
		for (step in 1 until route.size) {
			val index = route[(currentPosition + step) % route.size]
			if (waypoints[index].etherwarp && isPresent(index)) return index
		}
		return null
	}

	/**
	 * Re-checks the blocks of the "needs a block" groups on the current island; true when any changed. Unloaded chunks
	 * count as present, so far-away waypoints are not skipped just because they are out of view distance.
	 */
	private fun refreshMissingBlocks(level: Level, groups: List<RuntimeGroup>): Boolean {
		var changed = false
		val pos = BlockPos.MutableBlockPos()
		for (group in groups) {
			if (!group.requireBlock) continue
			var groupChanged = false
			for (index in group.enabledIndices) {
				val waypoint = group.waypoints[index]
				pos.set(waypoint.x, waypoint.y, waypoint.z)
				val missing = level.isLoaded(pos) && level.getBlockState(pos).let { it.isAir || it.liquid() }
				if (group.missing[index] != missing) {
					group.missing[index] = missing
					groupChanged = true
				}
			}
			if (groupChanged) {
				group.missingVersion++
				changed = true
			}
		}
		return changed
	}

	private fun RuntimeGroup.candidate(
		index: Int,
		rgb: Int? = null,
		orderedNumber: Int? = null,
	): RenderCandidate {
		val waypoint = waypoints[index]
		val channels = (rgb ?: etherwarpRgb.takeIf { waypoint.etherwarp })?.let(ClientColor::rgbFloatChannels)
		return RenderCandidate(
			waypoint,
			type,
			throughWalls,
			channels?.red ?: waypoint.red,
			channels?.green ?: waypoint.green,
			channels?.blue ?: waypoint.blue,
			orderedNumber,
			hideWithinSquared = hideWithinSquared,
			showName = showNames,
		)
	}

	private fun ensureRenderSelection(island: IslandType, cameraPos: Vec3, config: BridgeConfig) {
		val chunkX = floor(cameraPos.x / 16.0).toInt()
		val chunkZ = floor(cameraPos.z / 16.0).toInt()
		if (!selectionDirty && selectionIsland == island && selectionChunkX == chunkX && selectionChunkZ == chunkZ) return
		selectionDirty = false
		selectionIsland = island
		selectionChunkX = chunkX
		selectionChunkZ = chunkZ
		renderCandidates.clear()
		val heap = PriorityQueue<DistanceCandidate>(compareByDescending(DistanceCandidate::distance))
		fun offer(candidate: RenderCandidate) {
			val distance = candidate.waypoint.center.distanceToSqr(cameraPos)
			if (heap.size < MAX_RENDER_MARKERS) {
				heap += DistanceCandidate(candidate, distance)
			} else if (distance < heap.peek().distance) {
				heap.poll()
				heap += DistanceCandidate(candidate, distance)
			}
		}
		for (group in runtimeByIsland[island].orEmpty()) {
			if (group.ordered) {
				orderedRenderCandidates(group).forEach(::offer)
			} else {
				for (index in group.waypoints.indices) {
					if (group.waypoints[index].enabled && group.isPresent(index)) offer(group.candidate(index))
				}
			}
		}
		val temporary = temporaryWaypoint
		if (temporary != null) {
			offer(
				RenderCandidate(
					temporary.waypoint,
					XclipsenWaypointType.from(config.waypointDefaultType),
					true,
					0f,
					1f,
					0f,
					temporary = true,
				),
			)
		}
		renderCandidates += heap.toList().sortedBy(DistanceCandidate::distance).map(DistanceCandidate::candidate)
	}

	private fun drawLabel(context: LevelRenderContext, candidate: RenderCandidate, cameraPos: Vec3) {
		val waypoint = candidate.waypoint
		val showName = candidate.showName && waypoint.name.isNotEmpty()
		if (!showName && candidate.orderedNumber == null) return
		val distance = waypoint.center.distanceTo(cameraPos)
		val scale = (BASE_LABEL_SCALE * max(distance / LABEL_SCALE_DISTANCE, 1.0)).toFloat()
		val matrix = labelMatrix.identity()
			.translate(
				(waypoint.center.x - cameraPos.x).toFloat(),
				(waypoint.center.y + 1.0 - cameraPos.y).toFloat(),
				(waypoint.center.z - cameraPos.z).toFloat(),
			)
			.rotate(context.gameRenderer().mainCamera().rotation())
			.scale(scale, -scale, scale)
		val font = Minecraft.getInstance().font
		val displayMode = if (candidate.throughWalls) DisplayMode.SEE_THROUGH else DisplayMode.NORMAL
		if (showName) {
			if (candidate.temporary && waypoint.name.startsWith(TEMPORARY_AREA_ICON)) {
				val remaining = waypoint.name.removePrefix(TEMPORARY_AREA_ICON)
				val startX = -font.width(waypoint.name) / 2f
				XclipsenWorldRenderUtils.submitText(context, matrix, TEMPORARY_AREA_ICON, startX, 0f, TEMPORARY_AREA_ICON_COLOR, false, displayMode, 0, FULL_BRIGHT_LIGHT)
				XclipsenWorldRenderUtils.submitText(context, matrix, remaining, startX + font.width(TEMPORARY_AREA_ICON), 0f, TEMPORARY_TEXT_COLOR, false, displayMode, 0, FULL_BRIGHT_LIGHT)
			} else {
				XclipsenWorldRenderUtils.submitText(
					context,
					matrix,
					waypoint.name,
					-font.width(waypoint.name) / 2f,
					0f,
					if (candidate.temporary) TEMPORARY_TEXT_COLOR else 0xFFFFFFFF.toInt(),
					false,
					displayMode,
					0,
					FULL_BRIGHT_LIGHT,
				)
			}
		}
		candidate.orderedNumber?.toString()?.let { index ->
			XclipsenWorldRenderUtils.submitText(
				context,
				matrix,
				index,
				-font.width(index) / 2f,
				if (showName) (font.lineHeight + 1).toFloat() else 0f,
				0xFFFFFFFF.toInt(),
				false,
				displayMode,
				0,
				FULL_BRIGHT_LIGHT,
			)
		}
	}

	private fun parseSkyblocker(value: String, defaultIsland: IslandType): List<XclipsenWaypointGroup> {
		return when {
			value.startsWith(SKYBLOCKER_PREFIX) -> parseSkyblockerJson(decodeGzipBase64(value.removePrefix(SKYBLOCKER_PREFIX)), defaultIsland, legacy = false)
			value.startsWith(SKYBLOCKER_LEGACY_PREFIX) -> parseSkyblockerJson(decodeGzipBase64(value.removePrefix(SKYBLOCKER_LEGACY_PREFIX)), defaultIsland, legacy = true)
			else -> throw IllegalArgumentException("Unknown Skyblocker prefix")
		}
	}

	private fun parseSkytils(value: String, defaultIsland: IslandType): List<XclipsenWaypointGroup> {
		val json = when {
			value.startsWith(SKYTILS_PREFIX_START) -> {
				val versionEnd = value.indexOf(')')
				val separator = value.indexOf(':')
				if (versionEnd < 0 || separator < 0 || value.substring(SKYTILS_PREFIX_START.length, versionEnd) != "1") {
					throw IllegalArgumentException("Unsupported Skytils version")
				}
				decodeGzipBase64(value.substring(separator + 1))
			}
			value.startsWith("{") || value.startsWith("[") -> value
			else -> decodeBareBase64(value)
		}
		return parseSkytilsJson(json, defaultIsland)
	}

	private fun parseSnoopy(value: String, defaultIsland: IslandType): List<XclipsenWaypointGroup> {
		checkDecodedSize(value)
		val root = JsonParser.parseString(value)
		if (!root.isJsonArray) throw IllegalArgumentException("Expected Snoopy array")
		val waypoints = root.asJsonArray.mapNotNull { element -> parseSnoopyWaypoint(element) }.take(MAX_WAYPOINTS_PER_GROUP)
		if (waypoints.isEmpty()) return emptyList()
		return listOf(XclipsenWaypointGroup().also {
			it.name = "Coleweight"
			it.island = defaultIsland.name
			it.ordered = true
			it.renderThroughWalls = true
			it.waypointType = XclipsenWaypointType.WAYPOINT.serializedName
			it.waypoints = waypoints.toMutableList()
		})
	}

	private fun parseSkyblockerJson(json: String, defaultIsland: IslandType, legacy: Boolean): List<XclipsenWaypointGroup> {
		checkDecodedSize(json)
		val root = JsonParser.parseString(json)
		val elements: List<Pair<JsonElement, String?>> = if (legacy) {
			if (!root.isJsonObject) throw IllegalArgumentException("Expected legacy object")
			root.asJsonObject.entrySet().map { (name, element) -> element to name }
		} else {
			if (!root.isJsonArray) throw IllegalArgumentException("Expected group array")
			root.asJsonArray.map { element -> element to null }
		}
		return parseGroupElements(elements, defaultIsland, legacy, skytils = false)
	}

	private fun parseSkytilsJson(json: String, defaultIsland: IslandType): List<XclipsenWaypointGroup> {
		checkDecodedSize(json)
		val root = JsonParser.parseString(json)
		val elements: List<Pair<JsonElement, String?>> = when {
			root.isJsonObject && root.asJsonObject.get("categories")?.isJsonArray == true ->
				root.asJsonObject.getAsJsonArray("categories").map { element -> element to null }
			root.isJsonArray -> {
				val array = root.asJsonArray
				if (array.firstOrNull()?.asJsonObjectOrNull()?.hasCoordinates() == true) listOf(array to "New Group")
				else array.map { element -> element to null }
			}
			else -> throw IllegalArgumentException("Expected Skytils categories")
		}
		return parseGroupElements(elements, defaultIsland, legacy = false, skytils = true)
	}

	private fun parseGroupElements(
		elements: List<Pair<JsonElement, String?>>,
		defaultIsland: IslandType,
		legacy: Boolean,
		skytils: Boolean,
	): List<XclipsenWaypointGroup> {
		val groups = ArrayList<XclipsenWaypointGroup>()
		var total = 0
		for ((element, fallbackName) in elements) {
			if (groups.size >= MAX_GROUPS || total >= MAX_WAYPOINTS) break
			val objectValue = element.asJsonObjectOrNull()
			val waypointArray = when {
				element.isJsonArray -> element.asJsonArray
				objectValue?.get("waypoints")?.isJsonArray == true -> objectValue.getAsJsonArray("waypoints")
				else -> continue
			}
			val groupEnabled = objectValue?.boolean("enabled") ?: true
			val waypoints = waypointArray.mapNotNull { waypointElement ->
				runCatching { parseWaypoint(waypointElement, skytils, legacy, groupEnabled) }.getOrNull()
			}.take(minOf(MAX_WAYPOINTS_PER_GROUP, MAX_WAYPOINTS - total)).toMutableList()
			if (waypoints.isEmpty()) continue
			val island = parseIsland(objectValue?.string("island")) ?: defaultIsland
			groups += XclipsenWaypointGroup().also { group ->
				group.name = cleanText(objectValue?.string("name") ?: fallbackName, MAX_GROUP_NAME_LENGTH, "Imported Waypoints", allowEmpty = false)
				group.island = island.name
				group.ordered = if (legacy) true else objectValue?.boolean("ordered") ?: false
				group.renderThroughWalls = objectValue?.boolean("renderThroughWalls") ?: true
				group.waypointType = XclipsenWaypointType.from(objectValue?.string("waypointType")).serializedName
				group.hideWithinBlocks = (objectValue?.int("hideWithinBlocks") ?: 0).coerceIn(0, MAX_HIDE_WITHIN_BLOCKS)
				group.waypoints = waypoints
			}
			total += waypoints.size
		}
		return groups
	}

	private fun parseWaypoint(element: JsonElement, skytils: Boolean, legacy: Boolean, groupEnabled: Boolean): XclipsenWaypoint? {
		val value = element.asJsonObjectOrNull() ?: return null
		val position = value.get("pos")?.takeIf(JsonElement::isJsonArray)?.asJsonArray
		val x = value.int("x") ?: position?.intAt(0) ?: return null
		val y = value.int("y") ?: position?.intAt(1) ?: return null
		val z = value.int("z") ?: position?.intAt(2) ?: return null
		if (!validCoordinates(x, y, z)) return null
		val packedColor = value.get("color")?.takeIf(JsonElement::isJsonPrimitive)?.runCatching { asInt }?.getOrNull()
		val colorHex = when {
			packedColor != null -> ClientColor.formatRgb(packedColor and 0xFFFFFF)
			!legacy && value.get("colorComponents")?.isJsonArray == true -> colorFromComponents(value.getAsJsonArray("colorComponents"))
			else -> XclipsenWaypoint.DEFAULT_COLOR
		}
		val packedAlpha = packedColor?.let { (it ushr 24) / 255f }?.takeUnless { it == 0f }
		val alpha = (value.float("alpha") ?: packedAlpha ?: XclipsenWaypoint.DEFAULT_ALPHA).coerceIn(0f, 1f)
		val enabled = when {
			legacy -> groupEnabled
			skytils -> value.boolean("enabled") ?: true
			else -> value.boolean("shouldRender") ?: true
		}
		return XclipsenWaypoint().also { waypoint ->
			waypoint.x = x
			waypoint.y = y
			waypoint.z = z
			waypoint.name = cleanText(componentText(value.get("name")), MAX_WAYPOINT_NAME_LENGTH, if (legacy) "" else "Waypoint", allowEmpty = legacy)
			waypoint.colorHex = colorHex
			waypoint.alpha = alpha
			waypoint.enabled = enabled
		}
	}

	private fun parseSnoopyWaypoint(element: JsonElement): XclipsenWaypoint? {
		val value = element.asJsonObjectOrNull() ?: return null
		val x = value.int("x") ?: return null
		val y = value.int("y") ?: return null
		val z = value.int("z") ?: return null
		if (!validCoordinates(x, y, z)) return null
		val red = value.double("r") ?: 0.0
		val green = value.double("g") ?: 1.0
		val blue = value.double("b") ?: 0.0
		val options = value.get("options")?.asJsonObjectOrNull()
		return XclipsenWaypoint().also { waypoint ->
			waypoint.x = x
			waypoint.y = y
			waypoint.z = z
			waypoint.name = cleanText(options?.get("name")?.let(::componentText), MAX_WAYPOINT_NAME_LENGTH, "New Waypoint", allowEmpty = false)
			waypoint.colorHex = ClientColor.formatRgb(
				ClientColor.rgb(
					(red.coerceIn(0.0, 1.0) * 255.0).roundToInt(),
					(green.coerceIn(0.0, 1.0) * 255.0).roundToInt(),
					(blue.coerceIn(0.0, 1.0) * 255.0).roundToInt(),
				),
			)
			waypoint.alpha = XclipsenWaypoint.DEFAULT_ALPHA
			waypoint.enabled = true
		}
	}

	private fun normalizeWaypoint(source: XclipsenWaypoint): XclipsenWaypoint? {
		if (!validCoordinates(source.x, source.y, source.z)) return null
		return XclipsenWaypoint().also {
			it.x = source.x
			it.y = source.y
			it.z = source.z
			it.name = cleanText(source.name, MAX_WAYPOINT_NAME_LENGTH, "", allowEmpty = true)
			it.colorHex = ClientColor.normalize(source.colorHex, XclipsenWaypoint.DEFAULT_COLOR)
			it.alpha = source.alpha.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: XclipsenWaypoint.DEFAULT_ALPHA
			it.enabled = source.enabled
			it.etherwarp = source.etherwarp || source.etherwarpChain
			it.etherwarpChain = source.etherwarpChain
		}
	}

	fun parseIsland(raw: String?): IslandType? {
		val candidate = raw?.trim()?.lowercase(Locale.ROOT)?.replace(' ', '_') ?: return null
		IslandType.fromMode(candidate).takeIf(::isRenderableIsland)?.let { return it }
		return ISLAND_ALIASES[candidate]
			?: IslandType.entries.firstOrNull { it.name.lowercase(Locale.ROOT) == candidate }?.takeIf(::isRenderableIsland)
	}

	fun selectableIslands(): List<IslandType> = IslandType.entries.filter(::isRenderableIsland)

	fun islandDisplayName(island: IslandType): String = island.displayName

	private fun skyblockerIslandId(island: IslandType): String = when (island) {
		IslandType.PRIVATE_ISLAND, IslandType.PRIVATE_ISLAND_GUEST -> "dynamic"
		IslandType.GARDEN, IslandType.GARDEN_GUEST -> "garden"
		else -> island.modeIdentifier ?: "unknown"
	}

	private fun isRenderableIsland(island: IslandType): Boolean =
		island != IslandType.NONE && island != IslandType.ANY && island != IslandType.UNKNOWN

	private fun validCoordinates(x: Int, y: Int, z: Int): Boolean =
		x in MIN_COORDINATE..MAX_COORDINATE && y in MIN_Y..MAX_Y && z in MIN_COORDINATE..MAX_COORDINATE

	private fun colorFromComponents(array: JsonArray): String {
		if (array.size() != 3) throw IllegalArgumentException("Expected three color components")
		return ClientColor.formatRgb(
			ClientColor.rgb(
				(array[0].asDouble.coerceIn(0.0, 1.0) * 255.0).roundToInt(),
				(array[1].asDouble.coerceIn(0.0, 1.0) * 255.0).roundToInt(),
				(array[2].asDouble.coerceIn(0.0, 1.0) * 255.0).roundToInt(),
			),
		)
	}

	private fun componentText(element: JsonElement?): String? {
		if (element == null || element.isJsonNull) return null
		if (element.isJsonPrimitive) return element.asJsonPrimitive.run { if (isString) asString else toString() }
		if (element.isJsonArray) return element.asJsonArray.joinToString("") { componentText(it).orEmpty() }
		val value = element.asJsonObject
		return buildString {
			append(value.string("text").orEmpty())
			value.get("extra")?.takeIf(JsonElement::isJsonArray)?.asJsonArray?.forEach { append(componentText(it).orEmpty()) }
		}
	}

	private fun decodeBareBase64(value: String): String {
		val bytes = decodeBase64(value)
		return if (bytes.size >= 2 && bytes[0] == GZIP_MAGIC_0 && bytes[1] == GZIP_MAGIC_1) readGzip(bytes)
		else {
			if (bytes.size > MAX_DECODED_BYTES) throw IllegalArgumentException("Decoded input too large")
			String(bytes, StandardCharsets.UTF_8)
		}
	}

	private fun decodeGzipBase64(value: String): String = readGzip(decodeBase64(value))

	private fun decodeBase64(value: String): ByteArray {
		val compact = value.filterNot(Char::isWhitespace)
		if (compact.length > MAX_CLIPBOARD_CHARS) throw IllegalArgumentException("Encoded input too large")
		return Base64.getDecoder().decode(compact)
	}

	private fun readGzip(bytes: ByteArray): String {
		GZIPInputStream(ByteArrayInputStream(bytes)).use { gzip ->
			val output = ByteArrayOutputStream(minOf(bytes.size * 2, 64 * 1024))
			val buffer = ByteArray(8192)
			var total = 0
			while (true) {
				val read = gzip.read(buffer)
				if (read < 0) break
				total += read
				if (total > MAX_DECODED_BYTES) throw IllegalArgumentException("Decoded input too large")
				output.write(buffer, 0, read)
			}
			return output.toString(StandardCharsets.UTF_8)
		}
	}

	private fun checkDecodedSize(value: String) {
		if (value.toByteArray(StandardCharsets.UTF_8).size > MAX_DECODED_BYTES) throw IllegalArgumentException("Decoded input too large")
	}

	private fun cleanText(value: String?, limit: Int, fallback: String, allowEmpty: Boolean): String {
		val clean = value.orEmpty().filterNot(Char::isISOControl).replace(WHITESPACE_PATTERN, " ").trim().take(limit)
		return if (clean.isEmpty() && !allowEmpty) fallback else clean
	}

	private fun naturalNameParts(name: String): Pair<String, Int?> {
		val prefix = name.replace(Regex("\\d+$"), "")
		val suffix = name.substring(prefix.length).toIntOrNull()
		return prefix to suffix
	}

	private fun JsonElement.asJsonObjectOrNull(): JsonObject? = if (isJsonObject) asJsonObject else null
	private fun JsonObject.string(name: String): String? = get(name)?.takeIf(JsonElement::isJsonPrimitive)?.asString
	private fun JsonObject.boolean(name: String): Boolean? = get(name)?.takeIf(JsonElement::isJsonPrimitive)?.runCatching { asBoolean }?.getOrNull()
	private fun JsonObject.int(name: String): Int? = get(name)?.takeIf(JsonElement::isJsonPrimitive)?.runCatching { asInt }?.getOrNull()
	private fun JsonObject.float(name: String): Float? = get(name)?.takeIf(JsonElement::isJsonPrimitive)?.runCatching { asFloat }?.getOrNull()
	private fun JsonObject.double(name: String): Double? = get(name)?.takeIf(JsonElement::isJsonPrimitive)?.runCatching { asDouble }?.getOrNull()
	private fun JsonArray.intAt(index: Int): Int? = if (index !in 0 until size()) null else get(index).takeIf(JsonElement::isJsonPrimitive)?.runCatching { asInt }?.getOrNull()
	private fun JsonObject.hasCoordinates(): Boolean = has("pos") || (has("x") && has("y") && has("z"))

	private fun invalidateSelection() {
		selectionDirty = true
		selectionIsland = IslandType.NONE
	}

	private fun resetRenderCounts() {
		lastRenderedMarkers = 0
		lastRenderedLabels = 0
		lastRenderedRouteLines = 0
		lastRenderedRouteSegments = 0
	}

	private const val SKYBLOCKER_PREFIX = "[Skyblocker-Waypoint-Data-V1]"
	private const val SKYBLOCKER_LEGACY_PREFIX = "[Skyblocker::OrderedWaypoints::v1]"
	private const val SKYTILS_PREFIX_START = "<Skytils-Waypoint-Data>(V"
	private const val MAX_CLIPBOARD_CHARS = 2_000_000
	private const val MAX_DECODED_BYTES = 4_000_000
	const val MAX_GROUPS = 256
	const val MAX_WAYPOINTS = 8_192
	const val MAX_WAYPOINTS_PER_GROUP = 2_048
	const val MAX_GROUP_NAME_LENGTH = 64
	const val MAX_WAYPOINT_NAME_LENGTH = 64
	const val MAX_HIDE_WITHIN_BLOCKS = 64
	const val MIN_COORDINATE = -30_000_000
	const val MAX_COORDINATE = 30_000_000
	const val MIN_Y = -2_048
	const val MAX_Y = 2_048
	private const val MAX_RENDER_MARKERS = 512
	private const val MAX_RENDER_LABELS = 256
	private const val MAX_ROUTE_LINES = 64
	/** Segments of routes drawn through every waypoint, over all groups. */
	private const val MAX_ROUTE_SEGMENTS = 1024
	/** How often the "needs a block" groups re-check their blocks (4 times a second). */
	private const val BLOCK_CHECK_INTERVAL_TICKS = 5
	private const val DEFAULT_OUTLINE_WIDTH = 5.0f
	private const val BEACON_MAX_Y = 320.0
	private const val ROUTE_LINE_START_OFFSET = 0.2
	private const val BASE_LABEL_SCALE = 0.025f
	private const val LABEL_SCALE_DISTANCE = 10.0
	private const val FULL_BRIGHT_LIGHT = 0x00F000F0
	private const val TEMPORARY_AREA_ICON = "⏣"
	private const val TEMPORARY_AREA_ICON_COLOR = 0xFFAA00AA.toInt()
	private const val TEMPORARY_TEXT_COLOR = 0xFF55FFFF.toInt()
	private const val DEFAULT_RGB = 0x00FF00
	private const val RED_RGB = 0xFF0000
	private const val WHITE_RGB = 0xFFFFFF
	private const val GREEN_RGB = 0x00FF00
	/** Default etherwarp waypoint color (purple, like the Ether Transmission ability); configurable in the options. */
	const val DEFAULT_ETHERWARP_RGB = 0xB04DFF
	private const val TEMPORARY_REMOVE_DISTANCE_SQUARED = 36.0
	private const val CHAT_PROMPT_DEDUPE_MS = 1_500L
	private const val GZIP_MAGIC_0: Byte = 0x1f
	private const val GZIP_MAGIC_1: Byte = 0x8b.toByte()
	private val GSON = Gson()
	private val WHITESPACE_PATTERN = Regex("\\s+")
	private val WAYPOINT_NAME_COMPARATOR = Comparator<XclipsenWaypoint> { first, second ->
		val (firstPrefix, firstNumber) = naturalNameParts(first.name)
		val (secondPrefix, secondNumber) = naturalNameParts(second.name)
		val prefixComparison = firstPrefix.compareTo(secondPrefix)
		when {
			prefixComparison != 0 -> prefixComparison
			firstNumber != null && secondNumber != null -> firstNumber.compareTo(secondNumber)
			else -> first.name.compareTo(second.name)
		}
	}
	private val CHAT_COORDINATE_PATTERNS = listOf(
		ChatCoordinatePattern(Regex("x: (?<x>-?\\d+(?:\\.\\d*)?), y: (?<y>\\d+(?:\\.\\d*)?), z: (?<z>-?\\d+(?:\\.\\d*)?)(?: \\| (?<area>[^|]+))"), "area"),
		ChatCoordinatePattern(Regex("A MINOS INQUISITOR has spawned near \\[(?<area>[^]]*)] at Coords (?<x>-?\\d+(?:\\.\\d*)?) (?<y>\\d+(?:\\.\\d*)?) (?<z>-?\\d+(?:\\.\\d*)?)"), "area"),
		ChatCoordinatePattern(Regex("x: (?<x>-?\\d+(?:\\.\\d*)?), y: (?<y>\\d+(?:\\.\\d*)?), z: (?<z>-?\\d+(?:\\.\\d*)?)")),
		// Bare numbers only count when they are the whole message, so ordinary chat containing three numbers stays quiet.
		ChatCoordinatePattern(Regex("(?<x>-?\\d+(?:\\.\\d*)?), (?<y>\\d+(?:\\.\\d*)?), (?<z>-?\\d+(?:\\.\\d*)?)"), wholeBody = true),
		ChatCoordinatePattern(Regex("(?<x>-?\\d+(?:\\.\\d*)?) (?<y>\\d+(?:\\.\\d*)?) (?<z>-?\\d+(?:\\.\\d*)?)"), wholeBody = true),
	)
	private const val MAX_CHAT_PREFIX_LENGTH = 96
	// The sender is the last name before the colon, optionally followed by a guild rank tag such as "[Officer]".
	private val CHAT_SENDER_PATTERN = Regex("(?<![A-Za-z0-9_])(?<name>[A-Za-z0-9_]{1,16})(?: \\[[^\\]]{1,24}])?$")
	private val ISLAND_ALIASES = mapOf(
		"private_island" to IslandType.PRIVATE_ISLAND,
		"private_island_guest" to IslandType.PRIVATE_ISLAND_GUEST,
		"the_farming_island" to IslandType.THE_FARMING_ISLANDS,
		"gold_mine" to IslandType.GOLD_MINES,
		"spiders_den" to IslandType.SPIDER_DEN,
		"spider's_den" to IslandType.SPIDER_DEN,
		"winter_island" to IslandType.WINTER,
		"dungeon" to IslandType.CATACOMBS,
		"dungeons" to IslandType.CATACOMBS,
		"kuudras_hollow" to IslandType.KUUDRA_ARENA,
		"glacite_mineshafts" to IslandType.MINESHAFT,
	)
}
