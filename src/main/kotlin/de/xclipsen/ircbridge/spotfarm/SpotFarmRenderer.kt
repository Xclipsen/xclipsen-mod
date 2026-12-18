package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.LocationTracker
import de.xclipsen.ircbridge.XclipsenGeometryBuffers
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenWorldRenderUtils
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.util.Mth
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.AABB

/**
 * Draws the farm spot's boxes (the running spot, else the active spot of the current island while the module is on),
 * a box around the bot's target and the route of a running trip ([SpotFarmTravel.render]). The boxes are rebuilt on a
 * tick interval ([onTick]), never per frame; the target box is the interpolated entity box, computed without
 * allocations, and the route replays the travel layer's cached geometry.
 */
internal object SpotFarmRenderer {
	private val geometryBuffers = XclipsenGeometryBuffers()
	private var boxes: List<AABB> = emptyList()
	private var selectedBox: AABB? = null
	private var showRoute = false
	private var countdown = 0

	/** Every client tick: refreshes the cached spot boxes every [REFRESH_TICKS]. */
	fun onTick() {
		if (--countdown > 0) return
		countdown = REFRESH_TICKS
		val config = XclipsenIrcBridgeClient.instance?.config()
		// A trip runs only while the bot or the simulation drives one, so the route follows the display option alone.
		showRoute = config?.spotFarmRenderEnabled == true
		if (config == null || !config.spotFarmEnabled || !config.spotFarmRenderEnabled) {
			boxes = emptyList()
			selectedBox = null
			return
		}
		val island = LocationTracker.currentIsland
		val spot = SpotFarmBot.runningSpot()
			?: island.takeIf { it != IslandType.NONE }?.let { SpotFarmSpot.activeOn(config.spotFarmSpots, it) }
		boxes = spot?.boxes.orEmpty().map { toAabb(it.box()) }
		selectedBox = if (SpotFarmBot.isRunning) null else spot?.selected()?.let { toAabb(it.box()).inflate(SELECTED_INFLATE) }
	}

	/** Forces a refresh on the next tick (a spot or box was edited). */
	fun invalidate() {
		countdown = 0
	}

	fun render(context: LevelRenderContext) {
		if (showRoute) SpotFarmTravel.render(context)
		val client = Minecraft.getInstance()
		val targetId = SpotFarmBot.targetEntityId()
		if (boxes.isEmpty() && targetId < 0) return
		if (client.player == null || client.gui.hud.isHidden()) return
		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		val entry = matrices.last()
		val consumer = geometryBuffers.begin(context).getBuffer(XclipsenRenderLayers.getXrayLine(LINE_WIDTH.toDouble()))
		val areaBoxes = boxes
		for (i in areaBoxes.indices) {
			XclipsenWorldRenderUtils.drawBox(entry, consumer, areaBoxes[i], AREA_COLOR[0], AREA_COLOR[1], AREA_COLOR[2], AREA_ALPHA, LINE_WIDTH)
		}
		selectedBox?.let { XclipsenWorldRenderUtils.drawBox(entry, consumer, it, SELECTED_COLOR[0], SELECTED_COLOR[1], SELECTED_COLOR[2], AREA_ALPHA, LINE_WIDTH) }
		val target = if (targetId >= 0) client.level?.getEntity(targetId) as? LivingEntity else null
		if (target != null) {
			// The entity box moved to the interpolated position (as XclipsenWorldRenderUtils.interpolatedBoundingBox), grown a little.
			val partialTick = XclipsenWorldRenderUtils.partialTick(client).toDouble()
			val dx = Mth.lerp(partialTick, target.xo, target.x) - target.x
			val dy = Mth.lerp(partialTick, target.yo, target.y) - target.y
			val dz = Mth.lerp(partialTick, target.zo, target.z) - target.z
			val box = target.boundingBox
			XclipsenWorldRenderUtils.drawBox(
				entry, consumer,
				(box.minX + dx - TARGET_INFLATE).toFloat(), (box.minY + dy - TARGET_INFLATE).toFloat(), (box.minZ + dz - TARGET_INFLATE).toFloat(),
				(box.maxX + dx + TARGET_INFLATE).toFloat(), (box.maxY + dy + TARGET_INFLATE).toFloat(), (box.maxZ + dz + TARGET_INFLATE).toFloat(),
				TARGET_COLOR[0], TARGET_COLOR[1], TARGET_COLOR[2], TARGET_ALPHA, LINE_WIDTH,
			)
		}
		matrices.popPose()
	}

	fun reset() {
		boxes = emptyList()
		selectedBox = null
		countdown = 0
	}

	private fun toAabb(box: SpotFarmBox): AABB =
		AABB(box.minX.toDouble(), box.minY.toDouble(), box.minZ.toDouble(), box.maxX + 1.0, box.maxY + 1.0, box.maxZ + 1.0)

	private const val REFRESH_TICKS = 10
	private const val LINE_WIDTH = 2.0f
	private const val AREA_ALPHA = 0.85f
	private const val TARGET_ALPHA = 0.95f
	private const val TARGET_INFLATE = 0.05
	private const val SELECTED_INFLATE = 0.03
	/** Farm area: the module's teal (a world overlay, so a fixed colour like the other world overlays). */
	private val AREA_COLOR = floatArrayOf(0.25f, 0.85f, 0.8f)
	/** The box the corner commands edit: amber, so it stands out from the rest of the area. */
	private val SELECTED_COLOR = floatArrayOf(1.0f, 0.75f, 0.25f)
	/** The bot's target: red. */
	private val TARGET_COLOR = floatArrayOf(1.0f, 0.3f, 0.3f)
}
