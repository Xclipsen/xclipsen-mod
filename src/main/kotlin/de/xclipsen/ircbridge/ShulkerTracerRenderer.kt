package de.xclipsen.ircbridge

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.render.XclipsenRenderLayers
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import net.minecraft.world.entity.monster.Shulker
import net.minecraft.world.entity.projectile.ShulkerBullet
import net.minecraft.world.phys.Vec3
import java.util.UUID

object ShulkerTracerRenderer {
	private val geometryBuffers = XclipsenGeometryBuffers()
	private val completedShulkerIds = LinkedHashSet<UUID>()
	private var lastWorld: ClientLevel? = null
	private var cachedShulkers: List<Shulker> = emptyList()
	private var cachedBullets: List<ShulkerBullet> = emptyList()
	private var scanCountdown = 0

	/**
	 * Finds shulkers (and, for the Hideonleaf bot, shulker bullets) on a bounded tick interval so the frame callback
	 * only interpolates the cached entities. Shared by the tracer and the bot; the bot's fight scans every tick.
	 */
	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val world = client.level
		val tracerEnabled = config != null && config.hideonleafHelperEnabled && config.shulkerTracerLineMode.coerceIn(0, 3) != 0
		val botRunning = HideonleafBot.isRunning
		if (config == null || world == null || (!tracerEnabled && !botRunning)) {
			cachedShulkers = emptyList()
			cachedBullets = emptyList()
			scanCountdown = 0
			return
		}
		if (scanCountdown-- > 0) return
		scanCountdown = (if (HideonleafBot.needsFastScan) 1 else SCAN_INTERVAL_TICKS) - 1
		val shulkers = ArrayList<Shulker>()
		val bullets = ArrayList<ShulkerBullet>()
		for (entity in world.entitiesForRendering()) {
			when (entity) {
				is Shulker -> shulkers += entity
				is ShulkerBullet -> if (botRunning) bullets += entity
			}
		}
		cachedShulkers = shulkers
		cachedBullets = bullets
	}

	/** Shulkers from the last scan (may contain entities removed since). */
	fun shulkers(): List<Shulker> = cachedShulkers

	/** Shulker bullets from the last scan; only collected while the Hideonleaf bot runs. */
	fun bullets(): List<ShulkerBullet> = cachedBullets

	fun onWorldChange() {
		cachedShulkers = emptyList()
		cachedBullets = emptyList()
		scanCountdown = 0
	}

	fun render(context: LevelRenderContext) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		val lineMode = config.shulkerTracerLineMode.coerceIn(0, 3)
		if (!config.hideonleafHelperEnabled || lineMode == 0) {
			return
		}

		val client = Minecraft.getInstance()
		val world = client.level ?: return
		if (client.player == null || client.gui.hud.isHidden()) {
			return
		}

		val cameraPos = context.levelState().cameraRenderState.pos
		val partialTick = XclipsenWorldRenderUtils.partialTick(client)
		val availableShulkers = currentAvailableShulkers(world, partialTick)
			.filterNot { completedShulkerIds.contains(it.id) }
		val shulkerPath = buildNearestShulkerPath(cameraPos, availableShulkers, lineMode)
		if (shulkerPath.isEmpty()) {
			return
		}
		val shulkerCenters = shulkerPath.map { it.center }

		val color = ClientColor.parseRgb(config.shulkerTracerLineColorHex) ?: DEFAULT_LINE_COLOR
		val start = XclipsenWorldRenderUtils.crosshairStart(context, cameraPos, CROSSHAIR_OFFSET)
		val lineWidth = config.shulkerTracerLineWidth.coerceIn(1.0f, 8.0f)
		var previous = start
		for (center in shulkerCenters) {
			drawLine(context, cameraPos, previous, center, color, lineWidth)
			previous = center
		}
	}

	fun markCurrentTargetCompleted() {
		val client = Minecraft.getInstance()
		val world = client.level ?: return
		val cameraPos = client.gameRenderer.mainCamera().position()
		val nextTarget = buildNearestShulkerPath(
			cameraPos,
			currentAvailableShulkers(world, XclipsenWorldRenderUtils.partialTick(client)).filterNot { completedShulkerIds.contains(it.id) },
			1,
		).firstOrNull() ?: return

		completedShulkerIds += nextTarget.id
	}

	private fun currentAvailableShulkers(world: ClientLevel, partialTick: Float): List<ShulkerTarget> {
		if (world !== lastWorld) {
			completedShulkerIds.clear()
			lastWorld = world
		}

		val available = cachedShulkers
			.asSequence()
			.filter { it.isAlive && !it.isRemoved && it.level() === world }
			.map { ShulkerTarget(it.uuid, XclipsenWorldRenderUtils.interpolatedBoundingBox(it, partialTick).center) }
			.toList()
		return available
	}

	private fun buildNearestShulkerPath(start: Vec3, availableShulkers: List<ShulkerTarget>, maxCount: Int): List<ShulkerTarget> {
		val remaining = availableShulkers.toMutableList()
		val path = ArrayList<ShulkerTarget>(maxCount.coerceAtMost(remaining.size))
		var currentOrigin = start

		while (path.size < maxCount && remaining.isNotEmpty()) {
			val next = remaining.minByOrNull { it.center.distanceToSqr(currentOrigin) } ?: break
			path += next
			remaining -= next
			currentOrigin = next.center
		}

		return path
	}

	private fun drawLine(context: LevelRenderContext, cameraPos: Vec3, start: Vec3, end: Vec3, color: Int, width: Float) {
		val matrices = context.poseStack()
		val delta = end.subtract(start)
		val lengthSquared = delta.lengthSqr()
		if (!delta.x.isFinite() || !delta.y.isFinite() || !delta.z.isFinite() || lengthSquared < 0.0001) {
			return
		}
		val length = kotlin.math.sqrt(lengthSquared)
		val normalX = (delta.x / length).toFloat()
		val normalY = (delta.y / length).toFloat()
		val normalZ = (delta.z / length).toFloat()

		val (red, green, blue) = ClientColor.rgbChannels(color)
		val alpha = 230

		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		val entry = matrices.last()
		val renderLayer = XclipsenRenderLayers.getXrayLine(width.toDouble())
		val consumer = geometryBuffers.begin(context).getBuffer(renderLayer)
		consumer.addVertex(entry, start.x.toFloat(), start.y.toFloat(), start.z.toFloat())
			.setColor(red, green, blue, alpha)
			.setNormal(entry, normalX, normalY, normalZ)
			.setLineWidth(width)
		consumer.addVertex(entry, end.x.toFloat(), end.y.toFloat(), end.z.toFloat())
			.setColor(red, green, blue, alpha)
			.setNormal(entry, normalX, normalY, normalZ)
			.setLineWidth(width)
		matrices.popPose()
	}

	private fun Double.isFinite(): Boolean = !isNaN() && kotlin.math.abs(this) != Double.POSITIVE_INFINITY

	private const val CROSSHAIR_OFFSET = 2.0
	private const val SCAN_INTERVAL_TICKS = 5
	private const val DEFAULT_LINE_COLOR = 0x36C5F0

	private data class ShulkerTarget(
		val id: UUID,
		val center: Vec3,
	)
}
