package de.xclipsen.ircbridge

import com.google.gson.JsonParser
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.fabricmc.fabric.api.event.player.AttackEntityCallback
import net.fabricmc.fabric.api.event.player.UseEntityCallback
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

object VisitorHelperFeature {
	private data class LogbookSlot(val unlocked: Boolean?)
	private data class Target(val visitor: VisitorCatalog.Visitor, val entityId: Int?, val position: Vec3, val label: String)

	private val logger = LoggerFactory.getLogger("XclipsenVisitors")
	private val saveExecutor = ThreadPoolExecutor(
		1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1),
		{ runnable -> Thread(runnable, "xclipsen-visitor-save").apply { isDaemon = true } },
		ThreadPoolExecutor.AbortPolicy(),
	)
	private var activeScreen: AbstractContainerScreen<*>? = null
	private var logbookSlots: Map<Int, LogbookSlot> = emptyMap()
	private var targets: List<Target> = emptyList()
	private var nearestVisitor: String? = null
	private var tickCounter = 0
	private var progressDirty = false
	private var lastIsland = IslandType.NONE
	private var initialized = false

	fun init() {
		if (initialized) return
		initialized = true
		UseEntityCallback.EVENT.register { player, world, hand, entity, _ ->
			if (world.isClientSide && hand == InteractionHand.MAIN_HAND) onNpcInteraction(player, entity)
			InteractionResult.PASS
		}
		AttackEntityCallback.EVENT.register { player, world, hand, entity, _ ->
			if (world.isClientSide && hand == InteractionHand.MAIN_HAND) onNpcInteraction(player, entity)
			InteractionResult.PASS
		}
	}

	private fun onNpcInteraction(player: Player, entity: Entity) {
		val client = Minecraft.getInstance()
		val bridge = XclipsenIrcBridgeClient.instance ?: return
		val config = bridge.config()
		if (!config.visitorHelperModuleEnabled || !LocationTracker.isOnHypixelSkyBlock || player !== client.player ||
			player.isSpectator || bridge.activePlayerProfileId() != client.user.profileId || entity.level() !== client.level ||
			!entity.isAlive || entity.isRemoved || currentIsland() != lastIsland) return
		val target = clickedTarget(client, entity) ?: return
		val name = target.visitor.name
		if (name !in config.visitorSpokenTo) {
			config.visitorSpokenTo.add(name)
			progressDirty = true
		}
		// Remember speaking separately: an NPC can have other unlock requirements after the conversation.
		targets = targets.filterNot { it.visitor.name == name }
		updateNearestVisitor(client)
	}

	private fun clickedTarget(client: Minecraft, entity: Entity): Target? {
		targets.firstOrNull { it.entityId == entity.id }?.let { return it }
		if (entity is ArmorStand) {
			val name = VisitorCatalog.find(entity.customName?.string ?: entity.name.string)?.name ?: return null
			return targets.firstOrNull { target ->
				val body = target.entityId?.let { client.level?.getEntity(it) }
				target.visitor.name == name && isNpcLabelNear(entity, body?.position() ?: target.position, body?.bbHeight ?: 2.0f)
			}
		}
		if (entity !is LivingEntity) return null
		val name = VisitorCatalog.find(entity.customName?.string ?: entity.name.string)?.name
		val type = BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString()
		var textureRead = false
		var texture: String? = null
		return targets.firstOrNull { target ->
			if (target.entityId != null || target.position.distanceToSqr(entity.position()) > NPC_POSITION_TOLERANCE_SQUARED) return@firstOrNull false
			if (entity is Player) {
				if (entity.uuid.version() == 2 && target.visitor.name == name) return@firstOrNull true
				if (!textureRead) {
					texture = skinTexture(entity)
					textureRead = true
				}
				target.visitor.skinTexture != null && target.visitor.skinTexture == texture
			} else target.visitor.name == name || target.visitor.entityType == type
		}
	}

	fun onTick(client: Minecraft) {
		val bridge = XclipsenIrcBridgeClient.instance ?: return
		val config = bridge.config()
		if (!config.visitorHelperModuleEnabled || !LocationTracker.isOnHypixelSkyBlock || client.level == null) {
			if (progressDirty) saveProgress()
			clearDetection()
			return
		}
		tickCounter++
		val screen = client.screen as? AbstractContainerScreen<*>
		if (screen !== activeScreen) {
			activeScreen = screen?.takeIf { VisitorLogbookParser.isLogbookTitle(it.title.string) }
			logbookSlots = emptyMap()
			if (activeScreen != null) scanLogbook(client, activeScreen!!, config)
			else if (progressDirty) saveProgress()
		} else if (activeScreen != null && tickCounter % LOGBOOK_INTERVAL == 0) {
			scanLogbook(client, activeScreen!!, config)
		}
		if (progressDirty && tickCounter % SAVE_INTERVAL == 0) saveProgress()
		val island = currentIsland()
		if (island != lastIsland || tickCounter % DETECTION_INTERVAL == 0) {
			lastIsland = island
			updateTargets(client, config, island)
		}
	}

	private fun scanLogbook(client: Minecraft, screen: AbstractContainerScreen<*>, config: BridgeConfig) {
		// A guest's book must never replace this account's own unlock state.
		if (LocationTracker.currentIsland == IslandType.GARDEN_GUEST || LocationTracker.scoreboardTitle.trim().endsWith("GUEST", true)) {
			logbookSlots = emptyMap()
			return
		}
		val slots = linkedMapOf<Int, LogbookSlot>()
		var changed = false
		for (slot in screen.menu.slots.take(MAX_MENU_SLOTS)) {
			if (slot.container == client.player?.inventory || !slot.hasItem()) continue
			val item = slot.item
			val visitor = VisitorCatalog.find(item.hoverName.string) ?: continue
			val lore = item.get(DataComponents.LORE)?.lines()?.take(64)?.map { it.string }.orEmpty()
			val unlocked = VisitorLogbookParser.unlockedFromLore(lore)
			if (unlocked != null && config.visitorLogbookProgress[visitor.name] != unlocked) {
				config.visitorLogbookProgress[visitor.name] = unlocked
				changed = true
				progressDirty = true
			}
			if (unlocked == false && visitor.name in config.visitorSpokenTo && VisitorLogbookParser.hasUnmetTalkRequirement(lore)) {
				config.visitorSpokenTo.remove(visitor.name)
				changed = true
				progressDirty = true
			}
			slots[slot.index] = LogbookSlot(unlocked ?: config.visitorLogbookProgress[visitor.name])
		}
		logbookSlots = slots
		if (changed) updateTargets(client, config, currentIsland())
	}

	fun afterDrawSlots(context: GuiGraphicsExtractor, screen: AbstractContainerScreen<*>) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (!config.visitorHelperModuleEnabled || !config.visitorHelperLogbookChecksEnabled ||
			!LocationTracker.isOnHypixelSkyBlock || LocationTracker.currentIsland == IslandType.GARDEN_GUEST || screen !== activeScreen) return
		val font = Minecraft.getInstance().font
		for (slot in screen.menu.slots) {
			val entry = logbookSlots[slot.index] ?: continue
			val (symbol, color) = when (entry.unlocked) {
				true -> "✔" to XclipsenUiTokens.TEXT_SUCCESS
				false -> "✘" to XclipsenUiTokens.TEXT_ERROR
				null -> "?" to XclipsenUiTokens.TEXT_MUTED
			}
			context.text(font, symbol, slot.x + 16 - font.width(symbol), slot.y + 8, color, true)
		}
	}

	private fun updateTargets(client: Minecraft, config: BridgeConfig, island: IslandType) {
		val world = client.level ?: return
		if (island in setOf(IslandType.NONE, IslandType.UNKNOWN, IslandType.GARDEN_GUEST)) {
			targets = emptyList()
			nearestVisitor = null
			return
		}
		val candidates = VisitorCatalog.visitors.filter { visitor ->
			(visitor.island == island || visitor.island == null) &&
				visitor.name !in config.visitorSpokenTo &&
				(config.visitorLogbookProgress[visitor.name] == false ||
					(config.visitorHelperIncludeUnknown && visitor.name !in config.visitorLogbookProgress))
		}
		if (candidates.isEmpty()) {
			targets = emptyList()
			nearestVisitor = null
			return
		}
		val entities = world.entitiesForRendering().filterIsInstance<LivingEntity>()
			.filter { it !== client.player && it.isAlive && !it.isRemoved }
		val bodies = entities.filter { it !is ArmorStand }
		val bodyNames = bodies.associate { entity ->
			entity.id to VisitorCatalog.find(entity.customName?.string ?: entity.name.string)?.name
		}
		val labels = entities.filterIsInstance<ArmorStand>().mapNotNull { stand ->
			VisitorCatalog.find(stand.customName?.string ?: stand.name.string)?.let { it.name to stand }
		}.groupBy({ it.first }, { it.second })
		val textureCache = mutableMapOf<Int, String?>()
		val detected = ArrayList<Target>(candidates.size)
		for (visitor in candidates) {
			val entity = bodies.firstOrNull { entity ->
				val nearPosition = visitor.island == island && visitor.position?.distanceToSqr(entity.position())?.let { it <= NPC_POSITION_TOLERANCE_SQUARED } == true
				val nearLabel = labels[visitor.name].orEmpty().any { stand ->
					isNpcLabelNear(stand, entity.position(), entity.bbHeight)
				}
				val named = bodyNames[entity.id] == visitor.name
				if (entity is Player) {
					val mayMatchSkin = nearPosition || nearLabel || ((visitor.position == null || island == IslandType.CRYSTAL_HOLLOWS) && entity.uuid.version() == 2)
					if (mayMatchSkin && visitor.skinTexture != null && !textureCache.containsKey(entity.id)) textureCache[entity.id] = skinTexture(entity)
					val sameSkin = mayMatchSkin && visitor.skinTexture != null && visitor.skinTexture == textureCache[entity.id]
					sameSkin ||
						((nearLabel || named) && entity.uuid.version() == 2)
				} else {
					nearLabel || named || (nearPosition && visitor.entityType == BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString())
				}
			}
			// Crystal Hollows structures move between lobbies; their old repo coordinates are not reliable waypoints.
			val position = entity?.position() ?: visitor.position?.takeIf { visitor.island == island && island != IslandType.CRYSTAL_HOLLOWS } ?: continue
			val suffix = if (visitor.name in config.visitorLogbookProgress) "" else " (?)"
			detected += Target(visitor, entity?.id, position, visitor.name + suffix)
		}
		targets = detected
		updateNearestVisitor(client)
	}

	private fun updateNearestVisitor(client: Minecraft) {
		nearestVisitor = client.player?.let { player -> targets.minByOrNull { it.position.distanceToSqr(player.position()) }?.visitor?.name }
	}

	private fun isNpcLabelNear(stand: ArmorStand, position: Vec3, height: Float): Boolean =
		kotlin.math.abs(stand.x - position.x) <= 1.0 && kotlin.math.abs(stand.z - position.z) <= 1.0 &&
			stand.y >= position.y && stand.y <= position.y + height + 1.5

	private fun skinTexture(player: Player): String? = runCatching {
		val value = player.gameProfile.properties().get("textures").firstOrNull()?.value() ?: return null
		if (value.length > 8192) return null
		val decoded = String(Base64.getDecoder().decode(value), Charsets.UTF_8)
		val skin = JsonParser.parseString(decoded).asJsonObject.getAsJsonObject("textures")?.getAsJsonObject("SKIN") ?: return null
		val url = skin.get("url")?.asString ?: return null
		TEXTURE_URL.matchEntire(url)?.groupValues?.get(1)
	}.getOrNull()

	fun render(context: LevelRenderContext) {
		val client = Minecraft.getInstance()
		val bridge = XclipsenIrcBridgeClient.instance ?: return
		if (bridge.activePlayerProfileId() != client.user.profileId) return
		val config = bridge.config()
		if (!config.visitorHelperModuleEnabled || !LocationTracker.isOnHypixelSkyBlock ||
			client.options.hideGui || currentIsland() != lastIsland || (!config.visitorHelperEspEnabled && !config.visitorHelperTracerEnabled)) return
		val world = client.level ?: return
		val partialTick = XclipsenWorldRenderUtils.partialTick(client)
		val boxes = ArrayList<AABB>(targets.size)
		val tracerBoxes = ArrayList<AABB>(targets.size)
		for (target in targets) {
			val box = if (target.entityId != null) {
				val entity = world.getEntity(target.entityId)?.takeIf { it.isAlive && !it.isRemoved } ?: continue
				XclipsenWorldRenderUtils.interpolatedBoundingBox(entity, partialTick).inflate(0.08)
			} else AABB(target.position.x - 0.35, target.position.y, target.position.z - 0.35, target.position.x + 0.35, target.position.y + 2.0, target.position.z + 0.35)
			boxes += box
			val traceTarget = !config.visitorHelperNearestTracerOnly || target.visitor.name == nearestVisitor
			if (traceTarget) tracerBoxes += box
			if (config.visitorHelperEspEnabled || (config.visitorHelperTracerEnabled && traceTarget)) {
				XclipsenWorldRenderUtils.drawWorldLabel(context, target.label, box.center.add(0.0, box.ysize / 2.0 + 0.25, 0.0), maxDistance = 4096.0)
			}
		}
		if (config.visitorHelperEspEnabled) SafariEspRenderer.renderBoxes(context, boxes, VISITOR_COLOR, tracerEnabled = false)
		if (config.visitorHelperTracerEnabled) SafariEspRenderer.renderBoxes(context, tracerBoxes, VISITOR_COLOR, showBoxes = false)
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Unavailable"
		val progress = config.visitorLogbookProgress
		return "enabled=${config.visitorHelperModuleEnabled}, island=${currentIsland()}, " +
			"catalog=${VisitorCatalog.visitors.size}, unlocked=${progress.values.count { it }}, " +
			"missing=${progress.values.count { !it }}, unknown=${VisitorCatalog.visitors.size - progress.size}, " +
			"spoken=${config.visitorSpokenTo.size}, " +
			"targets=${targets.size}, nearest=${nearestVisitor ?: "none"}, logbookSlots=${logbookSlots.size}, " +
			"esp=${config.visitorHelperEspEnabled}, tracer=${config.visitorHelperTracerEnabled}, savePending=$progressDirty"
	}

	/** Short player-facing progress summary for `/xclipsen visitors`; the raw fields stay in [statusLine]. */
	fun summaryLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Visitor Helper is unavailable."
		val progress = config.visitorLogbookProgress
		val unlocked = progress.values.count { it }
		val unread = (VisitorCatalog.visitors.size - progress.size).coerceAtLeast(0)
		return buildString {
			append("$unlocked/${VisitorCatalog.visitors.size} visitors unlocked")
			if (unread > 0) append(", $unread not read yet")
			if (config.visitorHelperModuleEnabled) append(", ${targets.size} missing on this island") else append(" (module disabled)")
			append('.')
		}
	}

	fun onConfigChanged() {
		saveProgress()
		clearDetection()
	}

	fun onWorldChange() {
		saveProgress()
		clearDetection()
	}

	fun shutdown() {
		onWorldChange()
		saveExecutor.shutdown()
	}

	private fun saveProgress() {
		if (!progressDirty) return
		val bridge = XclipsenIrcBridgeClient.instance ?: return
		val profileId = bridge.activePlayerProfileId() ?: return
		val config = bridge.config()
		val snapshot = config.visitorLogbookProgress.toMap()
		val spokenTo = config.visitorSpokenTo.toList()
		try {
			saveExecutor.execute {
				try {
					bridge.persistVisitorLogbook(profileId, snapshot, spokenTo)
				} catch (exception: Exception) {
					logger.error("Failed to save visitor logbook progress", exception)
					Minecraft.getInstance().execute {
						if (bridge.activePlayerProfileId() == profileId && bridge.config() === config) progressDirty = true
					}
				}
			}
			progressDirty = false
		} catch (_: RejectedExecutionException) {
			// Retain dirty state and retry on a later tick rather than growing a work queue.
		}
	}

	private fun clearDetection() {
		activeScreen = null
		logbookSlots = emptyMap()
		targets = emptyList()
		nearestVisitor = null
		lastIsland = IslandType.NONE
		tickCounter = 0
	}

	private fun currentIsland(): IslandType = LocationTracker.currentIsland.takeUnless { it == IslandType.NONE || it == IslandType.UNKNOWN }
		?: IslandType.fromMode(LocationTracker.currentModeIdentifier)

	private const val LOGBOOK_INTERVAL = 5
	private const val DETECTION_INTERVAL = 20
	private const val SAVE_INTERVAL = 40
	private const val MAX_MENU_SLOTS = 90
	private const val NPC_POSITION_TOLERANCE_SQUARED = 9.0
	// Gold marks Garden visitor unlock objectives, separately from the Safari ESP colors.
	private const val VISITOR_COLOR = 0xFFCC55
	private val TEXTURE_URL = Regex("https?://textures\\.minecraft\\.net/texture/([a-f0-9]{32,64})")
}
