package de.xclipsen.ircbridge

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.Blocks
import net.minecraft.client.Minecraft
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.world.entity.Entity
import net.minecraft.network.chat.Component
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3

object MortDoorBarrierFeature {
	private val geometryBuffers = XclipsenGeometryBuffers()
	private const val CHECK_INTERVAL_TICKS = 4
	private const val MAX_MORT_DISTANCE = 9.0
	private const val FULL_CUBE_TARGET_BLOCKS = 27
	private const val SCAN_RADIUS_XZ = 6
	private const val SCAN_MIN_Y = -2
	private const val SCAN_MAX_Y = 7
	private const val DEBUG_INTERVAL_TICKS = 10
	private const val DEBUG_LINE_WIDTH = 2.0
	private const val DEBUG_ALPHA = 220
	private const val SET_BLOCK_FLAGS = 19
	const val modeCount: Int = 2
	private val DOOR_BLOCK_STATE = Blocks.BARRIER.defaultBlockState()

	private val appliedStates = linkedMapOf<BlockPos, BlockState>()
	private var appliedWorld: net.minecraft.client.multiplayer.ClientLevel? = null
	private var cachedDoorCube: DoorCube? = null
	private var tickCounter = 0
	private var debugTickCounter = 0

	fun onTick(client: Minecraft) {
		if (++tickCounter < CHECK_INTERVAL_TICKS) return
		tickCounter = 0

		val world = client.level
		val player = client.player
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (world == null || player == null || config == null || !config.dungeonDoorModuleEnabled || !config.dungeonDoorEnabled || !isRelevantArea(LocationTracker.currentArea)) {
			clear(client)
			debug(client, config?.dungeonDoorDebugEnabled == true, "inactive area='${LocationTracker.currentArea.ifBlank { "?" }}'")
			return
		}

		val mort = findNearestMort(client) ?: run {
			clear(client)
			cachedDoorCube = null
			debug(client, config.dungeonDoorDebugEnabled, "no mort found area='${LocationTracker.currentArea}'")
			return
		}

		val cube = findDoorWindow(world, mort.blockPosition())
		if (cube != null && cube.closedCount == FULL_CUBE_TARGET_BLOCKS && cube.airCount == 0) {
			cachedDoorCube = cube
		} else if (cachedDoorCube != null) {
			clear(client)
			cachedDoorCube = null
			debug(
				client,
				config.dungeonDoorDebugEnabled,
				"mort=${entityName(mort)} door open/partial -> clear ${cube?.let { "closed=${it.closedCount} air=${it.airCount}" } ?: "no cube"}",
			)
			return
		}

		val cachedCube = cachedDoorCube
		if (cachedCube == null) {
			clear(client)
			val nearbyTargets = countNearbyTargetBlocks(world, mort.blockPosition())
			debug(client, config.dungeonDoorDebugEnabled, "mort ok, no 3x3x3 cube matched nearbyTargets=$nearbyTargets")
			return
		}

		val cachedClosedPositions = cachedCube.positions.filterTo(linkedSetOf()) { isClosedDoorState(world.getBlockState(it)) }
		val cachedClosed = cachedClosedPositions.size
		val cachedAirPositions = cachedCube.positions.filterTo(linkedSetOf()) { world.getBlockState(it).isAir }
		if (cachedClosed != FULL_CUBE_TARGET_BLOCKS || cachedAirPositions.isNotEmpty()) {
			clear(client)
			cachedDoorCube = null
			debug(
				client,
				config.dungeonDoorDebugEnabled,
				"mort=${entityName(mort)} cached cube no longer full -> clear closed=$cachedClosed air=${cachedAirPositions.size}",
			)
			return
		}

		val desiredTargets = desiredBarrierTargets(cachedCube, config.dungeonDoorMode)
		syncDesiredStates(client, desiredTargets)
		debug(
			client,
			config.dungeonDoorDebugEnabled,
			"mort=${entityName(mort)} ${cube?.let { "axis=${it.axis} start=${it.startPos.toShortString()} closed=${it.closedCount}" } ?: "using cached cube"} mode=${displayName(config.dungeonDoorMode)} air=${cachedAirPositions.size} barrierTargets=${desiredTargets.size} applied=${appliedStates.size}",
		)
	}

	fun onWorldChange() {
		val client = Minecraft.getInstance()
		clear(client)
		cachedDoorCube = null
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Unavailable"
		return "enabled=${config.dungeonDoorModuleEnabled && config.dungeonDoorEnabled}, area=${LocationTracker.currentArea.ifBlank { "unknown" }}, " +
			"doorDetected=${cachedDoorCube != null}, barriers=${appliedStates.size}"
	}

	fun onRender(context: LevelRenderContext) {
		val client = Minecraft.getInstance()
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!config.devModeEnabled || !config.dungeonDoorModuleEnabled || !config.dungeonDoorDebugEnabled) return
		if (client.player == null || appliedStates.isEmpty()) return

		val cameraPos = context.gameRenderer().mainCamera().position()
		for (pos in appliedStates.keys) {
			drawDebugBox(context, pos, cameraPos)
		}
	}

	private fun isRelevantArea(area: String): Boolean {
		if (area.isBlank()) return false
		return area.contains("catacombs", ignoreCase = true) ||
			area.contains("entrance", ignoreCase = true) ||
			area.contains("dungeon", ignoreCase = true)
	}

	private fun findNearestMort(client: Minecraft): Entity? {
		val world = client.level ?: return null
		val player = client.player ?: return null
		return world.entitiesForRendering()
			.asSequence()
			.filter { !it.isRemoved }
			.filter { it.distanceToSqr(player) <= MAX_MORT_DISTANCE * MAX_MORT_DISTANCE }
			.filter { entityName(it).contains("Mort", ignoreCase = true) }
			.minByOrNull { it.distanceToSqr(player) }
	}

	private fun entityName(entity: Entity): String {
		return entity.customName?.string ?: entity.displayName?.string ?: entity.name.string
	}

	private fun findDoorWindow(clientWorld: net.minecraft.client.multiplayer.ClientLevel, origin: BlockPos): DoorCube? {
		val candidates = mutableListOf<DoorCube>()

		for (axis in Axis.entries) {
			for (planeCoord in -SCAN_RADIUS_XZ..(SCAN_RADIUS_XZ - 2)) {
				for (sideStart in -SCAN_RADIUS_XZ..(SCAN_RADIUS_XZ - 2)) {
					for (yStart in SCAN_MIN_Y..(SCAN_MAX_Y - 2)) {
						val positions = buildWindowPositions(origin, axis, planeCoord, sideStart, yStart)
						val closedCount = positions.count { isClosedDoorState(clientWorld.getBlockState(it)) }
						val airPositions = positions.filterTo(linkedSetOf()) { clientWorld.getBlockState(it).isAir }
						val airCount = airPositions.size
						val otherCount = positions.size - closedCount - airCount
						if (closedCount + airCount != FULL_CUBE_TARGET_BLOCKS || otherCount > 0) continue

						candidates.add(
							DoorCube(
								axis = axis,
								startPos = windowStartPosition(origin, axis, planeCoord, sideStart, yStart),
								positions = positions,
								airPositions = airPositions,
								closedCount = closedCount,
								airCount = airCount,
							),
						)
					}
				}
			}
		}

		return candidates.maxWithOrNull(
			compareBy<DoorCube> { it.closedCount }
				.thenByDescending { it.airCount },
		)
	}

	private fun countNearbyTargetBlocks(clientWorld: net.minecraft.client.multiplayer.ClientLevel, origin: BlockPos): Int {
		return collectNearbyTargetBlocks(clientWorld, origin).size
	}

	private fun collectNearbyTargetBlocks(clientWorld: net.minecraft.client.multiplayer.ClientLevel, origin: BlockPos): List<BlockPos> {
		return buildList {
			for (xOffset in -SCAN_RADIUS_XZ..SCAN_RADIUS_XZ) {
				for (zOffset in -SCAN_RADIUS_XZ..SCAN_RADIUS_XZ) {
					for (yOffset in SCAN_MIN_Y..SCAN_MAX_Y) {
						val pos = origin.offset(xOffset, yOffset, zOffset)
						if (clientWorld.getBlockState(pos).block == Blocks.INFESTED_CHISELED_STONE_BRICKS) {
							add(pos.immutable())
						}
					}
				}
			}
		}
	}

	private fun buildWindowPositions(origin: BlockPos, axis: Axis, planeCoord: Int, sideStart: Int, yStart: Int): Set<BlockPos> {
		return buildSet {
			for (depthOffset in 0..2) {
				for (sideOffset in 0..2) {
					for (yOffset in 0..2) {
						add(
							when (axis) {
								Axis.X -> origin.offset(planeCoord + depthOffset, yStart + yOffset, sideStart + sideOffset)
								Axis.Z -> origin.offset(sideStart + sideOffset, yStart + yOffset, planeCoord + depthOffset)
							}.immutable(),
						)
					}
				}
			}
		}
	}

	private fun windowStartPosition(origin: BlockPos, axis: Axis, planeCoord: Int, sideStart: Int, yStart: Int): BlockPos {
		return when (axis) {
			Axis.X -> origin.offset(planeCoord, yStart, sideStart).immutable()
			Axis.Z -> origin.offset(sideStart, yStart, planeCoord).immutable()
		}
	}

	private fun desiredBarrierTargets(cube: DoorCube, mode: Int): Set<BlockPos> {
		return when (mode.coerceIn(0, modeCount - 1)) {
			DoorMode.MIDDLE_SLICE.id -> middleSlicePositions(cube)
			else -> cube.positions
		}
	}

	private fun middleSlicePositions(cube: DoorCube): Set<BlockPos> {
		val middleY = cube.startPos.y + 1
		return cube.positions.filterTo(linkedSetOf()) { pos -> pos.y == middleY }
	}

	private fun syncDesiredStates(client: Minecraft, desired: Set<BlockPos>) {
		val world = client.level ?: return
		if (appliedWorld !== world) {
			appliedStates.clear()
			appliedWorld = world
		}
		val stale = appliedStates.keys.filter { it !in desired }
		stale.forEach { restoreBlock(world, it) }

		for (pos in desired) {
			val currentState = world.getBlockState(pos)
			if (currentState.block != Blocks.INFESTED_CHISELED_STONE_BRICKS && currentState.block != DOOR_BLOCK_STATE.block) continue
			if (currentState.block == DOOR_BLOCK_STATE.block) {
				appliedStates.putIfAbsent(pos, Blocks.INFESTED_CHISELED_STONE_BRICKS.defaultBlockState())
				continue
			}

			appliedStates.putIfAbsent(pos.immutable(), currentState)
			world.setBlock(pos, DOOR_BLOCK_STATE, SET_BLOCK_FLAGS)
		}
	}

	private fun isClosedDoorState(state: BlockState): Boolean {
		return state.block == Blocks.INFESTED_CHISELED_STONE_BRICKS || state.block == DOOR_BLOCK_STATE.block
	}

	private fun clear(client: Minecraft) {
		val world = client.level
		if (world == null || appliedWorld !== world) {
			appliedStates.clear()
			appliedWorld = null
			return
		}

		appliedStates.keys.toList().forEach { restoreBlock(world, it) }
		appliedStates.clear()
		appliedWorld = null
	}

	private fun restoreBlock(world: net.minecraft.client.multiplayer.ClientLevel, pos: BlockPos) {
		val original = appliedStates.remove(pos) ?: return
		if (world.getBlockState(pos).block == DOOR_BLOCK_STATE.block) {
			world.setBlock(pos, original, SET_BLOCK_FLAGS)
		}
	}

	private fun debug(client: Minecraft, enabled: Boolean, message: String) {
		if (!enabled || XclipsenIrcBridgeClient.instance?.config()?.devModeEnabled != true) return
		if (++debugTickCounter < DEBUG_INTERVAL_TICKS) return
		debugTickCounter = 0
		client.player?.sendSystemMessage(Component.literal("[DoorDebug] $message"))
	}

	private fun drawDebugBox(context: LevelRenderContext, pos: BlockPos, cameraPos: Vec3) {
		val minX = pos.x.toDouble()
		val minY = pos.y.toDouble()
		val minZ = pos.z.toDouble()
		val maxX = minX + 1.0
		val maxY = minY + 1.0
		val maxZ = minZ + 1.0
		val r = 255
		val g = 64
		val b = 64

		val matrices = context.poseStack()
		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		val entry = matrices.last()
		val layer = XclipsenRenderLayers.getXrayLine(DEBUG_LINE_WIDTH)
		val consumers = geometryBuffers.begin(context)

		fun line(x1: Double, y1: Double, z1: Double, x2: Double, y2: Double, z2: Double) {
			val consumer = consumers.getBuffer(layer)
			val dx = x2 - x1
			val dy = y2 - y1
			val dz = z2 - z1
			val length = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(0.0001)
			val normalX = (dx / length).toFloat()
			val normalY = (dy / length).toFloat()
			val normalZ = (dz / length).toFloat()
			consumer.addVertex(entry, x1.toFloat(), y1.toFloat(), z1.toFloat())
				.setColor(r, g, b, DEBUG_ALPHA)
				.setNormal(entry, normalX, normalY, normalZ)
				.setLineWidth(DEBUG_LINE_WIDTH.toFloat())
			consumer.addVertex(entry, x2.toFloat(), y2.toFloat(), z2.toFloat())
				.setColor(r, g, b, DEBUG_ALPHA)
				.setNormal(entry, normalX, normalY, normalZ)
				.setLineWidth(DEBUG_LINE_WIDTH.toFloat())
		}

		line(minX, minY, minZ, maxX, minY, minZ)
		line(maxX, minY, minZ, maxX, minY, maxZ)
		line(maxX, minY, maxZ, minX, minY, maxZ)
		line(minX, minY, maxZ, minX, minY, minZ)
		line(minX, maxY, minZ, maxX, maxY, minZ)
		line(maxX, maxY, minZ, maxX, maxY, maxZ)
		line(maxX, maxY, maxZ, minX, maxY, maxZ)
		line(minX, maxY, maxZ, minX, maxY, minZ)
		line(minX, minY, minZ, minX, maxY, minZ)
		line(maxX, minY, minZ, maxX, maxY, minZ)
		line(maxX, minY, maxZ, maxX, maxY, maxZ)
		line(minX, minY, maxZ, minX, maxY, maxZ)

		matrices.popPose()
	}

	private data class DoorCube(
		val axis: Axis,
		val startPos: BlockPos,
		val positions: Set<BlockPos>,
		val airPositions: Set<BlockPos>,
		val closedCount: Int,
		val airCount: Int,
	)

	private enum class Axis {
		X,
		Z,
	}

	private enum class DoorMode(val id: Int, val label: String) {
		FULL_CUBE(0, "Full Cube"),
		MIDDLE_SLICE(1, "Middle 3x3"),
	}

	fun displayName(mode: Int): String {
		return DoorMode.entries.firstOrNull { it.id == mode }?.label ?: DoorMode.FULL_CUBE.label
	}
}
