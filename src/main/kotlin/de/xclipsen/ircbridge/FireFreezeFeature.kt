package de.xclipsen.ircbridge

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState
import net.minecraft.client.renderer.entity.state.EntityRenderState
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.core.particles.DustParticleOptions
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.Holder
import net.minecraft.sounds.SoundSource
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.phys.Vec3
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

object FireFreezeFeature {
	private val fireFreezes = ConcurrentHashMap<PositionKey, FireFreezeArea>()
	private val frozenMobs = ConcurrentHashMap<UUID, FrozenMob>()
	private val suppressedEffectAreas = ConcurrentHashMap<PositionKey, SuppressedEffectArea>()
	private var currentAlertText = ""
	private var alertVisibleUntil = 0L
	private var tickCounter = 0
	// Timer lines are rebuilt once per client tick so the HUD does not sort and format them every frame.
	private var freezeTimerLines: List<String> = emptyList()
	private var mobTimerLines: List<String> = emptyList()
	private var hudTimerLines: List<String> = emptyList()
	private var cachedCircleColorHex: String? = null
	private var cachedCircleColor = DEFAULT_CIRCLE_COLOR

	fun statusLine(): String {
		val enabled = XclipsenIrcBridgeClient.instance?.config()?.fireFreezeModuleEnabled == true
		return "enabled=$enabled, skyblock=${LocationTracker.isOnHypixelSkyBlock}, areas=${fireFreezes.size}, frozenMobs=${frozenMobs.size}, " +
			"suppressedAreas=${suppressedEffectAreas.size}"
	}

	fun onTick(client: Minecraft) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config?.fireFreezeModuleEnabled != true || client.level == null || client.player == null || !LocationTracker.isOnHypixelSkyBlock) {
			clear()
			return
		}

		refreshTimerLines(config)
		if (++tickCounter < CLEANUP_INTERVAL_TICKS) {
			return
		}
		tickCounter = 0
		val now = System.currentTimeMillis()
		for (frozenMob in frozenMobs.values) {
			val remainingMs = frozenMob.freezeEndsAtMs - now
			if (!frozenMob.alertTriggered && remainingMs in 1..REFREEZE_THRESHOLD_MS) {
				frozenMob.alertTriggered = true
				if (config.fireFreezeRefreezeAlertEnabled) {
					playAlertSound(config)
					showAlert("Refreeze now!")
				}
			}
		}
		fireFreezes.values.removeIf { it.frozen || it.hasFinished(now) }
		frozenMobs.values.removeIf { it.freezeEndsAtMs <= now || client.level?.getEntity(it.entityId) == null }
		suppressedEffectAreas.values.removeIf { it.expiresAtMs <= now }
	}

	fun onWorldChange() = clear()

	fun onSound(
		x: Double,
		y: Double,
		z: Double,
		sound: Holder<SoundEvent>,
		category: SoundSource,
		volume: Float,
		pitch: Float,
	) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!config.fireFreezeModuleEnabled || !LocationTracker.isOnHypixelSkyBlock) {
			return
		}

		val soundId = BuiltInRegistries.SOUND_EVENT.getId(sound.value()).toString()
		val pos = Vec3(x, y, z)
		when (soundId) {
			"minecraft:entity.elder_guardian.ambient" -> handleActiveSound(pos, volume, pitch)
			"minecraft:block.anvil.land" -> handleAnvilSound(pos, volume, pitch)
		}
	}

	fun shouldSuppressParticle(effect: ParticleOptions, x: Double, y: Double, z: Double, velocityX: Double, velocityY: Double, velocityZ: Double): Boolean {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return false
		if (!config.fireFreezeModuleEnabled || !config.fireFreezeCustomCircleEnabled || !LocationTracker.isOnHypixelSkyBlock) {
			return false
		}
		if (effect !is DustParticleOptions || velocityX != PARTICLE_OFFSET || velocityY != PARTICLE_OFFSET || velocityZ != PARTICLE_OFFSET) {
			return false
		}

		return isInsideSuppressedEffectArea(Vec3(x, y, z), System.currentTimeMillis())
	}

	fun render(context: LevelRenderContext) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!config.fireFreezeModuleEnabled || Minecraft.getInstance().options.hideGui || !LocationTracker.isOnHypixelSkyBlock) {
			return
		}

		val now = System.currentTimeMillis()
		val cameraPos = context.gameRenderer().mainCamera.position()
		val matrices = context.poseStack()
		val consumers = context.bufferSource()
		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		val entry = matrices.last()
		val circleLineWidth = config.fireFreezeCircleLineWidth.coerceIn(1.0f, 8.0f)
		val circleLineLayer = XclipsenRenderLayers.getXrayLine(circleLineWidth.toDouble())
		val boxLineLayer = XclipsenRenderLayers.getXrayLine(2.0)
		val circleLineConsumer = consumers.getBuffer(circleLineLayer)
		val boxLineConsumer = consumers.getBuffer(boxLineLayer)
		val fillLayer = XclipsenRenderLayers.getXrayFill()
		val fillConsumer = consumers.getBuffer(fillLayer)

		if (config.fireFreezeCustomCircleEnabled) {
			val color = circleColor(config.fireFreezeCircleColorHex)
			for (fireFreeze in fireFreezes.values) {
				if (!fireFreeze.hasFinished(now)) {
					drawCircle(circleLineConsumer, entry, fireFreeze.center.add(0.0, 1.0, 0.0), RADIUS, circleLineWidth, color)
				}
			}
		}

		if (config.fireFreezeBoxFrozenMobsEnabled) {
			val world = Minecraft.getInstance().level
			for (frozenMob in frozenMobs.values) {
				val entity = world?.getEntity(frozenMob.entityId) as? LivingEntity ?: continue
				val remainingMs = frozenMob.freezeEndsAtMs - now
				if (remainingMs <= 0L) continue
				val color = refreezeColor(remainingMs)
				drawBoundingBox(entity, fillConsumer, boxLineConsumer, entry, matrices, color)
			}
		}

		consumers.endBatch(fillLayer)
		consumers.endBatch(circleLineLayer)
		consumers.endBatch(boxLineLayer)
		matrices.popPose()
	}

	fun shouldDrawAlert(config: BridgeConfig): Boolean {
		return config.fireFreezeModuleEnabled &&
			config.fireFreezeRefreezeAlertEnabled &&
			currentAlertText.isNotBlank() &&
			System.currentTimeMillis() <= alertVisibleUntil
	}

	fun currentAlertText(): String = currentAlertText

	fun activeFreezeTimers(): List<String> = freezeTimerLines

	fun activeMobTimers(): List<String> = mobTimerLines

	private fun circleColor(hex: String): Int {
		if (hex != cachedCircleColorHex) {
			cachedCircleColorHex = hex
			cachedCircleColor = ClientColor.parseRgb(hex) ?: DEFAULT_CIRCLE_COLOR
		}
		return cachedCircleColor
	}

	/** Lines for [FireFreezeTimersHudElement], already filtered by the freeze/mob timer toggles. */
	fun hudTimerLines(): List<String> = hudTimerLines

	private fun refreshTimerLines(config: BridgeConfig) {
		freezeTimerLines = computeFreezeTimers()
		mobTimerLines = computeMobTimers()
		val freeze = if (config.fireFreezeFreezeTimerEnabled) freezeTimerLines else emptyList()
		val mob = if (config.fireFreezeMobTimerEnabled) mobTimerLines else emptyList()
		hudTimerLines = when {
			freeze.isEmpty() -> mob
			mob.isEmpty() -> freeze
			else -> freeze + mob
		}
	}

	private fun computeFreezeTimers(): List<String> {
		val now = System.currentTimeMillis()
		if (fireFreezes.isEmpty()) return emptyList()
		return fireFreezes.values
			.asSequence()
			.filter { !it.hasFinished(now) }
			.sortedBy { it.freezeAtMs }
			.take(3)
			.map { "Freeze ${formatRemainingMs(it.freezeAtMs - now)}" }
			.toList()
	}

	private fun computeMobTimers(): List<String> {
		val now = System.currentTimeMillis()
		if (frozenMobs.isEmpty()) return emptyList()
		return frozenMobs.values
			.asSequence()
			.filter { it.freezeEndsAtMs > now }
			.sortedBy { it.freezeEndsAtMs }
			.take(4)
			.map { "Mob ${formatRemainingMs(it.freezeEndsAtMs - now)}" }
			.toList()
	}

	fun playAlertPreview(config: BridgeConfig) {
		playAlertSound(config)
		showAlert("Refreeze now!")
	}

	fun shouldSuppressEntityRender(state: LivingEntityRenderState): Boolean {
		return shouldSuppressEntityRender(state as EntityRenderState)
	}

	fun shouldSuppressEntityRender(state: EntityRenderState): Boolean {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return false
		if (!config.fireFreezeModuleEnabled || !config.fireFreezeCustomCircleEnabled || !LocationTracker.isOnHypixelSkyBlock) {
			return false
		}
		if (!isFireFreezeVisualEntity(state)) {
			return false
		}

		val pos = Vec3(state.x, state.y, state.z)
		return isInsideSuppressedEffectArea(pos, System.currentTimeMillis())
	}

	private fun isFireFreezeVisualEntity(state: EntityRenderState): Boolean {
		return (state.entityType == EntityType.ARMOR_STAND && state.isInvisible) || state.entityType == EntityType.WITHER_SKULL
	}

	private fun handleActiveSound(pos: Vec3, volume: Float, pitch: Float) {
		if (volume != 0.2f || pitch !in 0.0f..2.0f) {
			return
		}
		val key = PositionKey.of(pos)
		val current = fireFreezes[key]
		if (current == null) {
			fireFreezes[key] = FireFreezeArea(pos, pitch)
		} else {
			current.updatePitch(pitch)
		}
	}

	private fun handleAnvilSound(pos: Vec3, volume: Float, pitch: Float) {
		if (volume != 0.6f || pitch != 0.4920635f) {
			return
		}
		val key = PositionKey.of(pos)
		val fireFreeze = fireFreezes[key] ?: return
		suppressedEffectAreas[key] = SuppressedEffectArea(fireFreeze.center, System.currentTimeMillis() + EFFECT_SUPPRESSION_GRACE_MS)
		freezeMobs(fireFreeze)
		fireFreeze.frozen = true
		fireFreezes.remove(key)
	}

	private fun freezeMobs(fireFreeze: FireFreezeArea) {
		val world = Minecraft.getInstance().level ?: return
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		val now = System.currentTimeMillis()
		for (entity in world.entitiesForRendering()) {
			if (!isFreezableMob(entity, config) || !fireFreeze.isInside(Vec3(entity.x, entity.y, entity.z), extra = 0.0)) {
				continue
			}
			val living = entity as LivingEntity
			val existing = frozenMobs[living.uuid]
			if (existing != null && existing.freezeEndsAtMs > now) {
				continue
			}
			frozenMobs[living.uuid] = FrozenMob(living.uuid, living.id, now + FREEZE_DURATION_MS, false)
		}
	}

	private fun isFreezableMob(entity: Entity, config: BridgeConfig): Boolean {
		if (entity !is LivingEntity || entity is ArmorStand || !entity.isAlive || entity.isRemoved) {
			return false
		}
		if (entity is Player) {
			return if (config.fireFreezeStrongMobsOnly) isStrongMythologicalMob(entity) else isMythologicalMob(entity)
		}
		return !config.fireFreezeStrongMobsOnly
	}

	private fun isMythologicalMob(entity: Player): Boolean {
		val name = normalizeEntityName(entity.displayName?.string ?: entity.name.string)
		return MYTHOLOGICAL_MOB_NAMES.any { name.contains(it) }
	}

	private fun isStrongMythologicalMob(entity: Player): Boolean {
		val name = normalizeEntityName(entity.displayName?.string ?: entity.name.string)
		return STRONG_MYTHOLOGICAL_MOB_NAMES.any { name.contains(it) }
	}

	private fun normalizeEntityName(name: String): String {
		return SECTION_FORMATTING_PATTERN.replace(name, "")
			.lowercase(Locale.ROOT)
			.replace("[^a-z0-9 ]".toRegex(), " ")
			.replace("\\s+".toRegex(), " ")
			.trim()
	}

	private fun drawBoundingBox(
		entity: LivingEntity,
		fillConsumer: VertexConsumer,
		lineConsumer: VertexConsumer,
		entry: com.mojang.blaze3d.vertex.PoseStack.Pose,
		matrices: com.mojang.blaze3d.vertex.PoseStack,
		color: Int,
	) {
		val (red, green, blue) = ClientColor.rgbFloatChannels(color)
		val box = entity.boundingBox.inflate(0.1)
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
			BOX_FILL_ALPHA,
		)
		XclipsenWorldRenderUtils.drawBox(entry, lineConsumer, box, red, green, blue, BOX_OUTLINE_ALPHA, 2.0f)
	}

	private fun drawCircle(
		consumer: VertexConsumer,
		entry: com.mojang.blaze3d.vertex.PoseStack.Pose,
		center: Vec3,
		radius: Double,
		lineWidth: Float,
		color: Int,
	) {
		val (red, green, blue) = ClientColor.rgbChannels(color)
		val ringCount = ceil(lineWidth.toDouble()).toInt().coerceIn(1, 8)
		val startOffset = -((ringCount - 1) * CIRCLE_THICKNESS_STEP) / 2.0
		for (ring in 0 until ringCount) {
			drawCircleRing(consumer, entry, center, radius + startOffset + (ring * CIRCLE_THICKNESS_STEP), red, green, blue, lineWidth)
		}
	}

	private fun drawCircleRing(
		consumer: VertexConsumer,
		entry: com.mojang.blaze3d.vertex.PoseStack.Pose,
		center: Vec3,
		radius: Double,
		red: Int,
		green: Int,
		blue: Int,
		lineWidth: Float,
	) {
		var previous = center.add(radius, 0.0, 0.0)
		for (index in 1..CIRCLE_SEGMENTS) {
			val angle = (index.toDouble() / CIRCLE_SEGMENTS) * PI * 2.0
			val next = center.add(cos(angle) * radius, 0.0, sin(angle) * radius)
			drawLineSegment(consumer, entry, previous, next, red, green, blue, lineWidth)
			previous = next
		}
	}

	private fun drawLineSegment(
		consumer: VertexConsumer,
		entry: com.mojang.blaze3d.vertex.PoseStack.Pose,
		start: Vec3,
		end: Vec3,
		red: Int,
		green: Int,
		blue: Int,
		lineWidth: Float,
	) {
		consumer.addVertex(entry, start.x.toFloat(), start.y.toFloat(), start.z.toFloat()).setColor(red, green, blue, 230).setNormal(entry, 0.0f, 1.0f, 0.0f).setLineWidth(lineWidth)
		consumer.addVertex(entry, end.x.toFloat(), end.y.toFloat(), end.z.toFloat()).setColor(red, green, blue, 230).setNormal(entry, 0.0f, 1.0f, 0.0f).setLineWidth(lineWidth)
	}

	private fun refreezeColor(remainingMs: Long): Int {
		val percent = (1.0 - ((remainingMs - REFREEZE_THRESHOLD_MS).toDouble() / REFREEZE_THRESHOLD_MS)).coerceIn(0.0, 1.0)
		return ClientColor.mix(YELLOW, RED, percent)
	}

	private fun playAlertSound(config: BridgeConfig) {
		SoundCatalog.playMaster(
			config.fireFreezeRefreezeAlertSoundId,
			config.fireFreezeRefreezeAlertSoundPitch.coerceIn(0.1f, 2.0f),
			config.fireFreezeRefreezeAlertSoundVolume.coerceIn(0.0f, 2.0f),
		)
	}

	private fun showAlert(text: String) {
		currentAlertText = text
		alertVisibleUntil = System.currentTimeMillis() + ALERT_VISIBLE_MS
	}

	private fun clear() {
		fireFreezes.clear()
		frozenMobs.clear()
		currentAlertText = ""
		alertVisibleUntil = 0L
		tickCounter = 0
		suppressedEffectAreas.clear()
		freezeTimerLines = emptyList()
		mobTimerLines = emptyList()
		hudTimerLines = emptyList()
	}

	private fun isInsideSuppressedEffectArea(pos: Vec3, now: Long): Boolean {
		return fireFreezes.values.any { !it.hasFinished(now) && it.isInside(pos, extra = EFFECT_SUPPRESSION_EXTRA_RADIUS) } ||
			suppressedEffectAreas.values.any { it.expiresAtMs > now && it.isInside(pos) }
	}

	private fun formatRemainingMs(remainingMs: Long): String {
		val seconds = remainingMs.coerceAtLeast(0L) / 1000.0
		if (seconds >= 10.0) return "${ceil(seconds).toInt()}s"
		val tenths = ceil(seconds * 10.0).toLong()
		return "${tenths / 10}.${tenths % 10}s"
	}

	private data class PositionKey(val x: Int, val y: Int, val z: Int) {
		companion object {
			fun of(pos: Vec3): PositionKey = PositionKey((pos.x * 100.0).toInt(), (pos.y * 100.0).toInt(), (pos.z * 100.0).toInt())
		}
	}

	private data class FireFreezeArea(
		val center: Vec3,
		var lastPitch: Float,
		var startAtMs: Long = System.currentTimeMillis(),
		var freezeAtMs: Long = timeFromPitch(lastPitch),
		var knownTime: Boolean = false,
		var frozen: Boolean = false,
	) {
		fun updatePitch(pitch: Float) {
			if (knownTime || lastPitch == pitch) return
			lastPitch = pitch
			freezeAtMs = timeFromPitch(pitch)
			knownTime = true
		}

		fun hasFinished(now: Long): Boolean = frozen || now > freezeAtMs + 500L

		fun isInside(pos: Vec3, extra: Double = 0.5): Boolean {
			val dx = center.x - pos.x
			val dz = center.z - pos.z
			return ((dx * dx) + (dz * dz)) < ((RADIUS + extra) * (RADIUS + extra))
		}
	}

	private data class FrozenMob(
		val uuid: UUID,
		val entityId: Int,
		val freezeEndsAtMs: Long,
		var alertTriggered: Boolean,
	)

	private data class SuppressedEffectArea(
		val center: Vec3,
		val expiresAtMs: Long,
	) {
		fun isInside(pos: Vec3): Boolean {
			val dx = center.x - pos.x
			val dz = center.z - pos.z
			return ((dx * dx) + (dz * dz)) < ((RADIUS + EFFECT_SUPPRESSION_EXTRA_RADIUS) * (RADIUS + EFFECT_SUPPRESSION_EXTRA_RADIUS))
		}
	}

	private fun timeFromPitch(pitch: Float): Long = System.currentTimeMillis() + ((2.0 * pitch) + 1.0).times(1000.0).toLong()

	private const val PARTICLE_OFFSET = 3.921568568330258E-4
	private const val RADIUS = 5.0
	private const val FREEZE_DURATION_MS = 10_000L
	private const val REFREEZE_THRESHOLD_MS = 5_000L
	private const val EFFECT_SUPPRESSION_GRACE_MS = 1_500L
	private const val EFFECT_SUPPRESSION_EXTRA_RADIUS = 1.5
	private const val CLEANUP_INTERVAL_TICKS = 5
	private const val ALERT_VISIBLE_MS = 2_800L
	private const val CIRCLE_SEGMENTS = 96
	private const val CIRCLE_THICKNESS_STEP = 0.08
	private const val BOX_FILL_ALPHA = 0.18f
	private const val BOX_OUTLINE_ALPHA = 0.9f
	private const val DEFAULT_CIRCLE_COLOR = 0x00F5FF
	private const val YELLOW = 0xFFE066
	private const val RED = 0xFF3030
	private val SECTION_FORMATTING_PATTERN = Regex("§.")
	private val MYTHOLOGICAL_MOB_NAMES = listOf(
		"minos hunter",
		"siamese lynx",
		"stranded nymph",
		"cretan bull",
		"harpy",
		"sphinx",
		"minotaur",
		"gaia construct",
		"minos champion",
		"minos inquisitor",
		"manticore",
		"king minos",
	)
	private val STRONG_MYTHOLOGICAL_MOB_NAMES = listOf(
		"minos inquisitor",
		"king minos",
	)
}

object FireFreezeTimersHudElement : XclipsenHudElement(
	id = "fire_freeze_timers",
	displayName = "Fire Freeze Timers",
) {
	override fun isEnabled(config: BridgeConfig): Boolean =
		config.fireFreezeModuleEnabled && (config.fireFreezeMobTimerEnabled || config.fireFreezeFreezeTimerEnabled)

	override fun shouldDraw(config: BridgeConfig): Boolean {
		return isEnabled(config) && (FireFreezeFeature.activeFreezeTimers().isNotEmpty() || FireFreezeFeature.activeMobTimers().isNotEmpty())
	}

	override fun defaultX(context: GuiGraphicsExtractor): Float = 20f

	override fun defaultY(context: GuiGraphicsExtractor): Float = 112f

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val lines = if (example) EXAMPLE_LINES else FireFreezeFeature.hudTimerLines()
		if (lines.isEmpty()) return 110f to 22f
		val renderer = Minecraft.getInstance().font
		val width = lines.maxOf { renderer.width(it) }.coerceAtLeast(98) + 12
		val height = 8 + (lines.size * (renderer.lineHeight + 2))
		var y = 5
		for (line in lines) {
			context.text(renderer, line, 6, y, 0xFFE8FFFF.toInt(), true)
			y += renderer.lineHeight + 2
		}
		return width.toFloat() to height.toFloat()
	}

	private val EXAMPLE_LINES = listOf("Freeze 2.3s", "Mob 4.8s")
}

object FireFreezeRefreezeAlertHudElement : XclipsenHudElement(
	id = "fire_freeze_refreeze_alert",
	displayName = "Fire Freeze Refreeze Alert",
) {
	override fun isEnabled(config: BridgeConfig): Boolean = config.fireFreezeModuleEnabled && config.fireFreezeRefreezeAlertEnabled

	override fun shouldDraw(config: BridgeConfig): Boolean = isEnabled(config) && FireFreezeFeature.shouldDrawAlert(config)

	override fun defaultX(context: GuiGraphicsExtractor): Float = ((context.guiWidth() - 170) / 2f).coerceAtLeast(4f)

	override fun defaultY(context: GuiGraphicsExtractor): Float = (context.guiHeight() * 0.28f).coerceAtLeast(24f)

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val renderer = Minecraft.getInstance().font
		val text = if (example) "Refreeze now!" else FireFreezeFeature.currentAlertText()
		val width = (renderer.width(text) + 18).coerceAtLeast(170)
		val height = renderer.lineHeight + 12
		context.text(renderer, text, (width - renderer.width(text)) / 2, 6, 0xFFFFFFFF.toInt(), true)
		return width.toFloat() to height.toFloat()
	}
}
