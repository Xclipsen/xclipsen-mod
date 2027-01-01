package de.xclipsen.ircbridge

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import de.xclipsen.ircbridge.mixin.BossHealthOverlayAccessor
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.TextColor
import net.minecraft.resources.Identifier
import net.minecraft.util.Mth
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.monster.Silverfish
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.ArrayDeque
import java.util.Locale
import java.util.PriorityQueue
import java.util.function.Predicate
import kotlin.math.sqrt
import kotlin.math.tan

object CustomEspFeature {
	private val geometryBuffers = XclipsenGeometryBuffers()
	private var rules: List<EspRule> = emptyList()
	private var ruleIdentifiers: Map<String, Identifier> = emptyMap()
	private var entityTargets: Map<Int, Target> = emptyMap()
	private var blockTargets: List<BlockTarget> = emptyList()
	private val glowColors = Int2IntOpenHashMap()
	private var nameFilters: Map<String, String> = emptyMap()
	private val entityNameCache = EntityNameCache()
	private val blockCandidatesByChunk = linkedMapOf<ChunkPos, MutableMap<Long, BlockCandidate>>()
	private val blockScanQueue = ArrayDeque<ChunkPos>()
	private val seenEntities = EspSeenTargets<Int>(SEEN_EXPIRY_TICKS)
	private val seenBlocks = EspSeenTargets<Long>(SEEN_EXPIRY_TICKS)
	private val lastAlertTickByRule = mutableMapOf<String, Int>()
	private var activeCommissions: Set<String> = emptySet()
	private var goblinRaidSources: Set<String> = emptySet()
	private var raffleSources: Set<String> = emptySet()
	private var tick = 0
	private var scanCountdown = 0
	private var commissionScanCountdown = 0
	private var refreshCountdown = 0
	private var lastWorld: ClientLevel? = null
	private var lastBlockCenter: ChunkPos? = null
	private var lastBlockRadius = -1
	private var lastBlockRuleSignature: List<Pair<String, String>> = emptyList()
	private var collapsedDisplayTargets = 0
	private var blockCandidateCount = 0
	private var blockCacheVersion = 0
	private var lastBlockSelectionVersion = -1
	private var lastBlockSelectionPosition: Vec3? = null
	private var blockSelectionCountdown = 0
	private var cachedLabelAssociations: Map<Int, List<AssociatedLabel>> = emptyMap()
	private var cachedAssociatedLabelIds: Set<Int> = emptySet()
	private var labelAssociationCacheInitialized = false
	private var lastLabelAssociationTick = Int.MIN_VALUE / 2
	private var lastRenderedTargets = 0
	private var lastRenderedTracers = 0
	private var lastRenderedLabels = 0
	private var activeBlockTargets: Set<Block> = emptySet()
	private var blockCandidateLimit = 0
	private var incrementalBlockUpdates = 0
	// Skin texture per entity for the current scan, so several Skin rules decode each profile once.
	private val skinTextures = Int2ObjectOpenHashMap<String>()
	private var ruleLooks: Map<String, RuleLook> = emptyMap()
	// What an entity shows, for the current scan; only filled for entities of a type that a Looks like rule names.
	private val entityLooks = Int2ObjectOpenHashMap<EspLook>()
	private var entityMatches: Map<String, Int> = emptyMap()
	private var blockMatches: Map<String, Int> = emptyMap()
	/** The nearest marked target of every rule that points to it with an arrow. */
	private var entityArrows: List<ArrowTarget> = emptyList()
	private var blockArrows: List<ArrowTarget> = emptyList()
	private val arrow = EspEdgeArrow()
	/** The entity the editor's list points at, boxed in the world; null for none. */
	var highlightedEntity: Int? = null
	private val highlightTarget = Target(
		EspRule().also {
			it.tracerEnabled = true
			it.colorHex = "#FFFFFF"
		},
		"",
	)

	fun onConfigChanged() {
		val config = XclipsenIrcBridgeClient.instance?.config()
		rules = if (config?.espModuleEnabled == true) {
			EspRule.normalizeRules(config.espRules).filter { it.enabled && it.validationError() == null && EspCategory.allowsRule(config.espCategories, it) }
		} else {
			emptyList()
		}
		ruleIdentifiers = rules.mapNotNull { rule ->
			if (rule.kind() == EspTargetKind.NAME || rule.kind() == EspTargetKind.HYPIXEL_MOB || rule.kind() == EspTargetKind.SKIN || rule.kind() == EspTargetKind.LOOKS_LIKE) return@mapNotNull null
			Identifier.tryParse(rule.filterValue)?.let { rule.id to it }
		}.toMap()
		ruleLooks = rules.filter { it.kind() == EspTargetKind.LOOKS_LIKE }.mapNotNull { rule ->
			val look = EspLook.parse(rule.filterValue) ?: return@mapNotNull null
			EspLooks.entityType(look)?.let { rule.id to RuleLook(look, it) }
		}.toMap()
		nameFilters = rules.filter { it.kind() == EspTargetKind.NAME }.associate { it.id to normalizedNameFilter(it) }
		// Everything is looked up again with the new rules, but what is known stays: no flicker, and no sound for old targets.
		scanCountdown = 0
		lastLabelAssociationTick = Int.MIN_VALUE / 2
		lastBlockSelectionVersion = -1
		lastBlockSelectionPosition = null
		blockSelectionCountdown = 0
	}

	/** How many targets the rule has around the player now, at most its limit; null while it is not active here and now. */
	fun matchCount(ruleId: String): Int? {
		if (rules.none { it.id == ruleId && isRuleEligible(it) }) return null
		return (entityMatches[ruleId] ?: 0) + (blockMatches[ruleId] ?: 0)
	}

	fun onTick(client: Minecraft) {
		tick++
		val config = XclipsenIrcBridgeClient.instance?.config()
		val world = client.level
		val player = client.player
		if (config?.espModuleEnabled != true || !LocationTracker.isOnHypixelSkyBlock || world == null || player == null) {
			if (entityTargets.isNotEmpty() || blockTargets.isNotEmpty() || rules.isNotEmpty()) {
				rules = emptyList()
				clearRuntime(keepRules = true)
			}
			return
		}

		if (world !== lastWorld) {
			clearRuntime(keepRules = true)
			lastWorld = world
		}
		if (rules.isEmpty() && config.espRules.any { it.enabled && EspCategory.allowsRule(config.espCategories, it) }) onConfigChanged()
		if (commissionScanCountdown-- <= 0) {
			commissionScanCountdown = COMMISSION_SCAN_INTERVAL_TICKS - 1
			activeCommissions = readActiveCommissions(client)
		}
		val active = rules.filter(::isRuleEligible)
		if (active.isEmpty()) {
			clearEntityTargets()
			clearBlockScan()
			return
		}

		if (scanCountdown-- <= 0) {
			scanCountdown = ENTITY_SCAN_INTERVAL_TICKS - 1
			scanEntities(client, active.filter { it.kind() != EspTargetKind.BLOCK })
		}
		scanBlocks(client, active.filter { it.kind() == EspTargetKind.BLOCK }.take(EspRule.MAX_ACTIVE_BLOCK_RULES))
	}

	fun onWorldChange() {
		clearRuntime(keepRules = true)
		lastWorld = null
	}

	fun shouldGlow(entity: Entity): Boolean = !glowColors.isEmpty() && glowColors.containsKey(entity.id)

	fun colorValue(entity: Entity): Int? {
		if (glowColors.isEmpty()) return null
		val id = entity.id
		return if (glowColors.containsKey(id)) glowColors.get(id) else null
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Unavailable"
		val active = rules.count { it.enabled }
		val blocks = rules.count { it.enabled && it.kind() == EspTargetKind.BLOCK }
		val eligible = rules.count(::isRuleEligible)
		val eligibleBlocks = rules.count { it.kind() == EspTargetKind.BLOCK && isRuleEligible(it) }
		return "enabled=${config.espModuleEnabled}, rules=${config.espRules.size}, active=$active, " +
			"categories=${config.espCategories.size}, categoriesOff=${config.espCategories.count { !it.enabled }}, " +
			"entityRules=${active - blocks}, blockRules=$blocks, eligibleRules=$eligible, eligibleBlockRules=$eligibleBlocks, entities=${entityTargets.size}, " +
			"blocks=${blockTargets.size}, commissions=${activeCommissions.joinToString().ifEmpty { "none" }}, " +
			"island=${LocationTracker.currentIsland}/${LocationTracker.currentIslandSource}, " +
			"zone=${LocationTracker.currentZone.ifBlank { "unknown" }}, " +
			"raidSources=${goblinRaidSources.joinToString().ifEmpty { "none" }}, " +
			"raffleSources=${raffleSources.joinToString().ifEmpty { "none" }}, " +
			"rendered=$lastRenderedTargets/$MAX_RENDER_TARGETS, tracers=$lastRenderedTracers/$MAX_RENDER_TRACERS, " +
			"labels=$lastRenderedLabels/$MAX_RENDER_LABELS, arrows=${entityArrows.size + blockArrows.size}, collapsedDisplays=$collapsedDisplayTargets, " +
			"cachedChunks=${blockCandidatesByChunk.size}, cachedBlocks=$blockCandidateCount, " +
			"blockUpdates=$incrementalBlockUpdates, queuedChunks=${blockScanQueue.size}"
	}

	fun onBlockStateChanged(pos: BlockPos, oldState: BlockState, newState: BlockState) {
		if (oldState.block === newState.block || activeBlockTargets.isEmpty()) return
		val oldMatched = oldState.block in activeBlockTargets
		val newMatched = newState.block in activeBlockTargets
		if (!oldMatched && !newMatched) return
		val immutablePos = pos.immutable()
		val candidates = blockCandidatesByChunk[ChunkPos.containing(immutablePos)] ?: return
		val key = immutablePos.asLong()
		val removed = candidates.remove(key)
		if (removed != null) blockCandidateCount--
		if (
			newMatched &&
			candidates.size < MAX_BLOCK_CANDIDATES_PER_CHUNK &&
			blockCandidateCount < blockCandidateLimit
		) {
			val blockId = BuiltInRegistries.BLOCK.getKey(newState.block).toString()
			candidates[key] = BlockCandidate(immutablePos, blockId)
			blockCandidateCount++
		}
		blockCacheVersion++
		blockSelectionCountdown = 0
		incrementalBlockUpdates++
	}

	private fun isRuleEligible(rule: EspRule): Boolean =
		rule.appliesTo(LocationTracker.currentIsland) &&
			matchesCommissionConditions(rule) &&
			(!rule.goblinRaidRequired || goblinRaidSources.isNotEmpty()) &&
			(!rule.raffleRequired || raffleSources.isNotEmpty())

	private fun matchesCommissionConditions(rule: EspRule): Boolean {
		val selectedCommissionMatches = rule.commissions.isEmpty() || rule.commissions.any { commission ->
			commission in activeCommissions &&
				(!commission.equals(GOBLIN_RAID_SLAYER_COMMISSION, ignoreCase = true) || goblinRaidSources.isNotEmpty())
		}
		return selectedCommissionMatches && (!rule.zoneSpecific || matchesZoneSpecificCommission(rule))
	}

	private fun matchesZoneSpecificCommission(rule: EspRule): Boolean = activeCommissions.any { commission ->
		val zone = if (
			rule.kind() == EspTargetKind.BLOCK &&
			rule.filterValue == TITANIUM_BLOCK_ID &&
			commission.endsWith(TITANIUM_COMMISSION_SUFFIX, ignoreCase = true)
		) {
			commission.dropLast(TITANIUM_COMMISSION_SUFFIX.length).trim()
		} else {
			EspRule.dwarvenZoneFromCommission(commission) ?: return@any false
		}
		if (!EspRule.normalizeConditionText(zone).equals(EspRule.normalizeConditionText(LocationTracker.currentZone), ignoreCase = true)) return@any false
		true
	}

	fun render(context: LevelRenderContext) {
		val highlighted = highlightedEntity
		if (entityTargets.isEmpty() && blockTargets.isEmpty() && highlighted == null) {
			resetRenderCounts()
			return
		}
		val client = Minecraft.getInstance()
		val world = client.level ?: return
		if (client.gui.hud.isHidden()) {
			resetRenderCounts()
			return
		}

		val partialTick = XclipsenWorldRenderUtils.partialTick(client)
		val frustum = context.gameRenderer().mainCamera().cullFrustum
		val renderCapacity = (entityTargets.size + blockTargets.size + 1).coerceAtMost(MAX_RENDER_TARGETS)
		val renderTargets = ArrayList<RenderTarget>(renderCapacity)
		highlighted?.let { EspNearby.boxOf(it, partialTick) }?.inflate(ENTITY_BOX_EXPANSION)?.let { renderTargets += RenderTarget(highlightTarget, it, frustum.isVisible(it)) }
		for ((entityId, target) in entityTargets) {
			if (renderTargets.size >= MAX_RENDER_TARGETS) break
			val rule = target.rule
			// Glow targets are outlined by the glow mixin and only need world-space tracers or labels here.
			if (rule.mode() != EspRenderMode.BOX && !rule.tracerEnabled && !rule.labelEnabled) continue
			val entity = world.getEntity(entityId) ?: continue
			if (!entity.isAlive || entity.isRemoved) continue
			val box = target.relativeBox?.move(XclipsenWorldRenderUtils.interpolatedPosition(entity, partialTick)) ?: renderBox(entity, rule, partialTick)
			val visible = frustum.isVisible(box)
			if (visible || rule.tracerEnabled) renderTargets += RenderTarget(target, box, visible)
		}
		for (target in blockTargets) {
			if (renderTargets.size >= MAX_RENDER_TARGETS) break
			val box = target.box
			val visible = frustum.isVisible(box)
			if (visible || target.target.rule.tracerEnabled) renderTargets += RenderTarget(target.target, box, visible)
		}
		if (renderTargets.isEmpty()) {
			resetRenderCounts()
			return
		}

		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		val consumers = geometryBuffers.begin(context)
		val hasLines = renderTargets.any { it.drawsBox || it.target.rule.tracerEnabled }
		val lineLayer = if (hasLines) XclipsenRenderLayers.getXrayLine(OUTLINE_WIDTH) else null
		val lineConsumer = lineLayer?.let(consumers::getBuffer)
		val hasFill = renderTargets.any { it.drawsBox && it.target.rule.fillEnabled }
		val fillLayer = if (hasFill) XclipsenRenderLayers.getXrayFill() else null
		val fillConsumer = fillLayer?.let(consumers::getBuffer)
		val tracerStart = if (renderTargets.any { it.target.rule.tracerEnabled }) {
			XclipsenWorldRenderUtils.crosshairStart(context, cameraPos, TRACER_START_OFFSET)
		} else {
			null
		}

		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		val entry = matrices.last()
		var renderedTracers = 0
		for (renderTarget in renderTargets) {
			val target = renderTarget.target
			val rule = target.rule
			if (lineConsumer == null) break
			if (renderTarget.drawsBox && rule.fillEnabled && fillConsumer != null) {
				XclipsenWorldRenderUtils.drawFilledBox(
					entry, fillConsumer,
					renderTarget.box.minX.toFloat(), renderTarget.box.minY.toFloat(), renderTarget.box.minZ.toFloat(),
					renderTarget.box.maxX.toFloat(), renderTarget.box.maxY.toFloat(), renderTarget.box.maxZ.toFloat(),
					target.redFloat, target.greenFloat, target.blueFloat, FILL_ALPHA,
				)
			}
			if (renderTarget.drawsBox) {
				XclipsenWorldRenderUtils.drawBox(
					entry, lineConsumer, renderTarget.box,
					target.redFloat, target.greenFloat, target.blueFloat, OUTLINE_ALPHA, OUTLINE_WIDTH.toFloat(),
				)
			}
			if (rule.tracerEnabled && tracerStart != null && renderedTracers < MAX_RENDER_TRACERS) {
				drawTracer(lineConsumer, entry, tracerStart, renderTarget.box.center, target)
				renderedTracers++
			}
		}
		matrices.popPose()

		var renderedLabels = 0
		for (renderTarget in renderTargets) {
			if (renderedLabels >= MAX_RENDER_LABELS) break
			if (!renderTarget.visible || !renderTarget.target.rule.labelEnabled) continue
			drawLabel(context, renderTarget.target.label, renderTarget.box.center.add(0.0, renderTarget.box.ysize / 2.0 + 0.25, 0.0))
			renderedLabels++
		}
		lastRenderedTargets = renderTargets.count(RenderTarget::visible)
		lastRenderedTracers = renderedTracers
		lastRenderedLabels = renderedLabels
	}

	/** The arrows at the edge of the screen; the HUD calls it every frame, so it only reads what the last scan found. */
	fun renderArrows(context: GuiGraphicsExtractor) {
		if (entityArrows.isEmpty() && blockArrows.isEmpty()) return
		val client = Minecraft.getInstance()
		val world = client.level ?: return
		if (client.gui.hud.isHidden()) return
		val partialTick = XclipsenWorldRenderUtils.partialTick(client)
		for (index in entityArrows.indices) {
			val target = entityArrows[index]
			val entity = world.getEntity(target.entityId) ?: continue
			if (!entity.isAlive || entity.isRemoved) continue
			val x = Mth.lerp(partialTick.toDouble(), entity.xo, entity.x)
			val y = Mth.lerp(partialTick.toDouble(), entity.yo, entity.y) + entity.bbHeight / 2.0
			val z = Mth.lerp(partialTick.toDouble(), entity.zo, entity.z)
			drawArrow(context, client, x, y, z, target.color)
		}
		for (index in blockArrows.indices) {
			val target = blockArrows[index]
			drawArrow(context, client, target.x, target.y, target.z, target.color)
		}
	}

	private fun drawArrow(context: GuiGraphicsExtractor, client: Minecraft, x: Double, y: Double, z: Double, color: Int) {
		val camera = client.gameRenderer.mainCamera()
		val origin = camera.position()
		val dx = x - origin.x
		val dy = y - origin.y
		val dz = z - origin.z
		val left = camera.leftVector()
		val up = camera.upVector()
		val forward = camera.forwardVector()
		val width = context.guiWidth()
		val height = context.guiHeight()
		val tanY = tan(Math.toRadians(camera.fov.toDouble()) / 2.0)
		val outside = arrow.place(
			right = -(dx * left.x() + dy * left.y() + dz * left.z()),
			up = dx * up.x() + dy * up.y() + dz * up.z(),
			forward = dx * forward.x() + dy * forward.y() + dz * forward.z(),
			tanX = tanY * width / height.coerceAtLeast(1),
			tanY = tanY,
			width = width,
			height = height,
			margin = ARROW_MARGIN,
		)
		if (!outside) return
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(arrow.x, arrow.y)
		pose.rotate(arrow.angle)
		val corner = -XclipsenIcons.SIZE * ARROW_SCALE / 2
		XclipsenIcons.draw(context, XclipsenIcon.CHEVRON_RIGHT, corner + 1, corner + 1, ARROW_SHADOW, ARROW_SCALE)
		XclipsenIcons.draw(context, XclipsenIcon.CHEVRON_RIGHT, corner, corner, OPAQUE or color, ARROW_SCALE)
		pose.popMatrix()
	}

	private fun clearEntityTargets() {
		entityTargets = emptyMap()
		entityArrows = emptyList()
		entityMatches = emptyMap()
		glowColors.clear()
		collapsedDisplayTargets = 0
	}

	private fun clearBlockTargets() {
		blockTargets = emptyList()
		blockArrows = emptyList()
		blockMatches = emptyMap()
	}

	/** Forgets the scanned blocks too: nothing keeps them up to date while no block rule is active. */
	private fun clearBlockScan() {
		clearBlockTargets()
		blockCandidatesByChunk.clear()
		blockScanQueue.clear()
		lastBlockCenter = null
		blockCandidateCount = 0
		lastBlockSelectionPosition = null
		lastBlockSelectionVersion = -1
		activeBlockTargets = emptySet()
		blockCandidateLimit = 0
	}

	private fun scanEntities(client: Minecraft, activeRules: List<EspRule>) {
		if (activeRules.isEmpty()) {
			clearEntityTargets()
			return
		}
		val world = client.level ?: return
		val player = client.player ?: return
		val maxDistance = activeRules.maxOf(EspRule::maxDistance).toDouble()
		val entities = world.entitiesForRendering().asSequence()
			.filter { it.isAlive && !it.isRemoved && it.distanceToSqr(player) <= maxDistance * maxDistance }
			.sortedBy { it.distanceToSqr(player) }
			.toList()
		val labelsRequired = activeRules.any { (it.kind() == EspTargetKind.NAME && it.associateNearbyLabels) || it.kind() == EspTargetKind.HYPIXEL_MOB }
		// The health of most SkyBlock mobs stands only on their nametag.
		val detailsRequired = activeRules.any { it.labelEnabled && it.labelDetailsEnabled }
		if (!labelsRequired && !detailsRequired) {
			clearLabelAssociationCache()
		} else if (!labelAssociationCacheInitialized || tick - lastLabelAssociationTick >= LABEL_ASSOCIATION_INTERVAL_TICKS) {
			cachedLabelAssociations = EntityLabels.associate(entities).mapValues { (_, labels) ->
				labels.map { AssociatedLabel(it.labelId, it.text) }
			}
			cachedAssociatedLabelIds = buildSet {
				cachedLabelAssociations.values.forEach { labels -> labels.forEach { add(it.labelId) } }
			}
			labelAssociationCacheInitialized = true
			lastLabelAssociationTick = tick
		}
		val labelAssociations = cachedLabelAssociations
		val associatedLabels = if (labelsRequired) cachedAssociatedLabelIds else emptySet()
		val counts = mutableMapOf<String, Int>()
		val selected = linkedMapOf<Int, Target>()
		val displayPositionsByRule = mutableMapOf<String, MutableSet<DisplayPositionKey>>()
		var collapsedDisplays = 0

		skinTextures.clear()
		entityLooks.clear()
		for (entity in entities) {
			if (entity === player) {
				continue
			}
			entityNameCache.reset(entity)
			for (rule in activeRules) {
				if (entity.distanceToSqr(player) > rule.maxDistance.toDouble() * rule.maxDistance) continue
				// A name rule without nearby labels takes no part in them, also when other rules or the details need them.
				val usesLabels = rule.kind() != EspTargetKind.NAME || rule.associateNearbyLabels
				val ruleLabels = if (usesLabels) labelAssociations[entity.id].orEmpty() else emptyList()
				if (!matchesEntity(rule, entity, ruleLabels, usesLabels && entity.id in associatedLabels)) continue
				if (entity is Display) {
					val positions = displayPositionsByRule.getOrPut(rule.id) { hashSetOf() }
					if (!positions.add(DisplayPositionKey(entity.x.toBits(), entity.y.toBits(), entity.z.toBits()))) {
						collapsedDisplays++
						break
					}
				}
				val count = counts.getOrDefault(rule.id, 0)
				if (count < rule.maxResults) {
					val name = resolveLabel(rule, entity, ruleLabels)
					val label = if (rule.labelEnabled && rule.labelDetailsEnabled) detailedLabel(name, entity, labelAssociations[entity.id].orEmpty(), world, player) else name
					selected[entity.id] = Target(rule, name, label, if (rule.kind() == EspTargetKind.LOOKS_LIKE) EspLooks.relativeBox(entity).inflate(ENTITY_BOX_EXPANSION) else null)
					counts[rule.id] = count + 1
				}
				break
			}
		}
		entityNameCache.reset(null)
		collapsedDisplayTargets = collapsedDisplays
		entityMatches = counts
		// The entities are sorted by distance, so the first target of a rule is its nearest one.
		val marked = EspMarks.marked(selected.entries.toList()) { it.value.rule }
		entityTargets = marked.associateTo(LinkedHashMap()) { it.key to it.value }
		entityArrows = marked.filter { it.value.rule.arrowEnabled }
			.distinctBy { it.value.rule.id }
			.map { (id, target) -> ArrowTarget(id, 0.0, 0.0, 0.0, target.color) }
		glowColors.clear()
		for ((id, target) in entityTargets) {
			if (target.rule.mode() == EspRenderMode.GLOW) glowColors.put(id, target.color)
		}
		handleNewTargets(seenEntities, selected.map { (id, target) -> target to id })
	}

	/** [name] with the distance and the health: from the nametag as it reads now, else a mob's own. */
	private fun detailedLabel(name: String, entity: Entity, labels: List<AssociatedLabel>, world: ClientLevel, player: Player): String {
		val tag = labels.firstNotNullOfOrNull { label -> tagWithHealth(world.getEntity(label.labelId)?.let(EntityLabels::names)?.firstOrNull()) }
			?: entityNameCache.names().firstNotNullOfOrNull(::tagWithHealth)
		val mob = (entity as? Mob)?.takeIf { tag == null }
		return EspMarks.label(
			name,
			entity.distanceTo(player).toDouble(),
			tag?.health ?: mob?.health?.toDouble(),
			if (tag != null) tag.maxHealth else mob?.maxHealth?.toDouble(),
		)
	}

	private fun tagWithHealth(text: String?): MobNametag? = MobNametag.parse(text)?.takeIf { it.health != null }

	private fun matchesEntity(rule: EspRule, entity: Entity, labels: List<AssociatedLabel>, isAssociatedLabel: Boolean): Boolean {
		return when (rule.kind()) {
			EspTargetKind.MOB -> {
				val typeId = ruleIdentifiers[rule.id]
				if (typeId == null) entity is Mob else BuiltInRegistries.ENTITY_TYPE.getKey(entity.type) == typeId
			}
			EspTargetKind.HYPIXEL_MOB -> matchesHypixelMob(rule, entity, labels, isAssociatedLabel)
			EspTargetKind.PLAYER -> entity is Player
			EspTargetKind.SKIN -> skinTextures.getOrPut(entity.id) { EspSkins.textureOf(entity).orEmpty() } == rule.filterValue
			EspTargetKind.LOOKS_LIKE -> matchesLook(rule, entity)
			EspTargetKind.DROPPED_ITEM -> entity is ItemEntity && BuiltInRegistries.ITEM.getKey(entity.item.item) == ruleIdentifiers[rule.id]
			EspTargetKind.DISPLAY -> when (entity) {
				is Display.BlockDisplay -> entity.blockRenderState()?.blockState()?.block
					?.let { BuiltInRegistries.BLOCK.getKey(it) == ruleIdentifiers[rule.id] } == true
				is Display.ItemDisplay -> entity.itemRenderState()?.itemStack()?.item
					?.let { BuiltInRegistries.ITEM.getKey(it) == ruleIdentifiers[rule.id] } == true
				else -> false
			}
			EspTargetKind.NAME -> {
				if (isAssociatedLabel && (entity is ArmorStand || entity is Display.TextDisplay)) return false
				entityNameCache.nameTexts().any { matchesName(rule, it) } || labels.any { matchesName(rule, it.nameText) }
			}
			// Legacy kinds are canonicalized by EspRule.kind(); blocks are matched by the chunk scanner.
			EspTargetKind.BLOCK, EspTargetKind.ENTITY_TYPE, EspTargetKind.BLOCK_DISPLAY, EspTargetKind.ITEM_DISPLAY -> false
		}
	}

	private fun matchesLook(rule: EspRule, entity: Entity): Boolean {
		val wanted = ruleLooks[rule.id] ?: return false
		if (entity.type !== wanted.type) return false
		val seen = entityLooks.get(entity.id) ?: EspLooks.of(entity)?.also { entityLooks.put(entity.id, it) } ?: return false
		return wanted.look.matches(seen)
	}

	private fun matchesHypixelMob(
		rule: EspRule,
		entity: Entity,
		labels: List<AssociatedLabel>,
		isAssociatedLabel: Boolean,
	): Boolean {
		if (entity !is LivingEntity || isAssociatedLabel || entity === Minecraft.getInstance().player) return false
		val group = EspHypixelMobGroup.fromId(rule.filterValue) ?: return false
		when (group) {
			EspHypixelMobGroup.GOBLIN -> {
				if (LocationTracker.currentIsland !in setOf(IslandType.DWARVEN_MINES, IslandType.CRYSTAL_HOLLOWS)) return false
				if (entity is Player && entityNameCache.names().any { it.equals("Goblin", ignoreCase = true) }) return true
			}
			EspHypixelMobGroup.PESTS -> {
				if (LocationTracker.currentIsland != IslandType.GARDEN) return false
				if (entity.isInvisible && (entity is Silverfish || entity is Bat)) return true
			}
		}
		return entityNameCache.nameTexts().any { matchedHypixelMobName(group, it) != null } ||
			labels.any { matchedHypixelMobName(group, it.nameText) != null }
	}

	private fun matchedHypixelMobName(group: EspHypixelMobGroup, name: NameText): String? = group.matchedName(name.value)

	private fun scanBlocks(client: Minecraft, blockRules: List<EspRule>) {
		if (blockRules.isEmpty()) {
			clearBlockScan()
			seenBlocks.clear()
			return
		}
		val world = client.level ?: return
		val player = client.player ?: return
		val center = ChunkPos.containing(player.blockPosition())
		val radiusChunks = (blockRules.maxOf(EspRule::maxDistance) + 15) / 16
		val signature = blockRules.map { it.id to it.filterValue }
		if (signature != lastBlockRuleSignature) {
			blockCandidatesByChunk.clear()
			blockScanQueue.clear()
			blockCandidateCount = 0
			blockCacheVersion++
			lastBlockRuleSignature = signature
			lastBlockCenter = null
		}
		if (center != lastBlockCenter || radiusChunks != lastBlockRadius) rebuildBlockQueue(center, radiusChunks)
		if (blockScanQueue.isEmpty() && refreshCountdown-- <= 0) {
			blockScanQueue.addAll(trackedChunks(center, radiusChunks).sortedBy { chunkDistanceSquared(it, center) })
			refreshCountdown = BLOCK_REFRESH_TICKS
		}

		// How many blocks of each kind one chunk contributes at most, the nearest ones.
		val blockLimits = HashMap<Block, Int>()
		for (rule in blockRules) {
			val id = net.minecraft.resources.Identifier.tryParse(rule.filterValue) ?: continue
			blockLimits.merge(BuiltInRegistries.BLOCK.getValue(id), rule.maxResults.coerceIn(MIN_BLOCK_CANDIDATES_PER_CHUNK, MAX_BLOCK_CANDIDATES_PER_CHUNK), ::maxOf)
		}
		activeBlockTargets = blockLimits.keys
		val candidateCacheLimit = (blockLimits.values.sum() * FULL_CACHE_CHUNKS).coerceIn(1000, MAX_BLOCK_CANDIDATES)
		blockCandidateLimit = candidateCacheLimit
		repeat(BLOCK_SCAN_BUDGET_CHUNKS) {
			val chunkPos = blockScanQueue.pollFirst() ?: return@repeat
			val chunk = world.chunkSource.getChunk(chunkPos.x, chunkPos.z, ChunkStatus.FULL, false)
			blockCandidateCount -= blockCandidatesByChunk.remove(chunkPos).orEmpty().size
			var candidates = if (chunk == null) emptyList() else collectBlockCandidates(chunk, blockLimits, player.blockPosition())
			// A full cache makes room for a nearer chunk, never for one farther away than all others.
			while (blockCandidateCount + candidates.size > candidateCacheLimit) {
				val farthest = blockCandidatesByChunk.entries.filter { it.value.isNotEmpty() }.maxByOrNull { chunkDistanceSquared(it.key, center) } ?: break
				if (chunkDistanceSquared(farthest.key, center) <= chunkDistanceSquared(chunkPos, center)) break
				blockCandidateCount -= farthest.value.size
				farthest.value.clear()
			}
			candidates = candidates.take((candidateCacheLimit - blockCandidateCount).coerceAtLeast(0))
			blockCandidatesByChunk[chunkPos] = candidates.associateByTo(linkedMapOf()) { it.pos.asLong() }
			blockCandidateCount += candidates.size
			blockCacheVersion++
		}

		val playerPosition = player.position()
		val movedEnough = lastBlockSelectionPosition?.distanceToSqr(playerPosition)?.let { it >= BLOCK_SELECTION_MOVE_DISTANCE_SQUARED } ?: true
		val cacheChanged = blockCacheVersion != lastBlockSelectionVersion
		if (!movedEnough && !cacheChanged) return
		if (!movedEnough && blockSelectionCountdown-- > 0) return
		blockSelectionCountdown = BLOCK_SELECTION_INTERVAL_TICKS - 1

		val nearestByRule = blockRules.associate { rule ->
			rule.id to PriorityQueue<RankedBlockCandidate>(compareByDescending(RankedBlockCandidate::distanceSquared))
		}
		for (candidates in blockCandidatesByChunk.values) for (candidate in candidates.values) {
			val distanceSquared = Vec3.atCenterOf(candidate.pos).distanceToSqr(player.position())
			val rule = blockRules.firstOrNull {
				it.filterValue == candidate.blockId && distanceSquared <= it.maxDistance.toDouble() * it.maxDistance
			} ?: continue
			val nearest = nearestByRule.getValue(rule.id)
			val ranked = RankedBlockCandidate(candidate, distanceSquared)
			if (nearest.size < rule.maxResults) {
				nearest += ranked
			} else if (distanceSquared < nearest.peek().distanceSquared) {
				nearest.poll()
				nearest += ranked
			}
		}
		val selected = buildList {
			for (rule in blockRules) {
				nearestByRule.getValue(rule.id).sortedBy(RankedBlockCandidate::distanceSquared).forEach { ranked ->
					val candidate = ranked.candidate
					val name = rule.shownName()
					val label = if (rule.labelDetailsEnabled) EspMarks.label(name, sqrt(ranked.distanceSquared), null, null) else name
					add(BlockTarget(candidate.pos, blockBox(candidate.pos), Target(rule, name, label)))
				}
			}
		}
		blockMatches = selected.groupingBy { it.target.rule.id }.eachCount()
		blockTargets = EspMarks.marked(selected) { it.target.rule }
		blockArrows = blockTargets.filter { it.target.rule.arrowEnabled }
			.distinctBy { it.target.rule.id }
			.map { ArrowTarget(NO_ENTITY, it.pos.x + 0.5, it.pos.y + 0.5, it.pos.z + 0.5, it.target.color) }
		lastBlockSelectionPosition = playerPosition
		lastBlockSelectionVersion = blockCacheVersion
		handleNewTargets(seenBlocks, selected.map { it.target to it.pos.asLong() })
	}

	/**
	 * The blocks of [limits] in [chunk], nearest to [player] first, at most the named number of each. It reads the sections
	 * from the player's height outward and leaves out those that cannot hold a nearer one, so a block that fills half the
	 * world costs a section or two and what is found is around the player, not at the bottom of the chunk.
	 */
	private fun collectBlockCandidates(chunk: LevelChunk, limits: Map<Block, Int>, player: BlockPos): List<BlockCandidate> {
		val minX = chunk.pos.minBlockX
		val minZ = chunk.pos.minBlockZ
		val gapX = gapTo(minX, player.x).toDouble()
		val gapZ = gapTo(minZ, player.z).toDouble()
		val found = limits.mapValues { PriorityQueue<RankedBlockCandidate>(compareByDescending(RankedBlockCandidate::distanceSquared)) }
		val open = HashSet<Block>()
		val matcher = Predicate<BlockState> { it.block in open }
		for (sectionIndex in chunk.sections.indices.sortedBy { gapTo(chunk.getSectionYFromSectionIndex(it) * 16, player.y) }) {
			val section = chunk.sections[sectionIndex]
			if (section.hasOnlyAir()) continue
			val baseY = chunk.getSectionYFromSectionIndex(sectionIndex) * 16
			val gapY = gapTo(baseY, player.y).toDouble()
			val nearestPossible = gapX * gapX + gapY * gapY + gapZ * gapZ
			open.clear()
			for ((block, nearest) in found) {
				if (nearest.size < limits.getValue(block) || nearest.peek().distanceSquared > nearestPossible) open += block
			}
			if (open.isEmpty()) break
			if (!section.maybeHas(matcher)) continue
			for (x in 0 until 16) for (y in 0 until 16) for (z in 0 until 16) {
				val block = section.getBlockState(x, y, z).block
				if (block !in open) continue
				val dx = (minX + x - player.x).toDouble()
				val dy = (baseY + y - player.y).toDouble()
				val dz = (minZ + z - player.z).toDouble()
				val distanceSquared = dx * dx + dy * dy + dz * dz
				val nearest = found.getValue(block)
				if (nearest.size >= limits.getValue(block)) {
					if (distanceSquared >= nearest.peek().distanceSquared) continue
					nearest.poll()
				}
				val blockId = BuiltInRegistries.BLOCK.getKey(block).toString()
				nearest += RankedBlockCandidate(BlockCandidate(BlockPos(minX + x, baseY + y, minZ + z), blockId), distanceSquared)
			}
		}
		return found.values.flatten().sortedBy(RankedBlockCandidate::distanceSquared).map(RankedBlockCandidate::candidate)
	}

	/** Blocks between [position] and the 16 blocks from [start] on, 0 inside them. */
	private fun gapTo(start: Int, position: Int): Int = maxOf(start - position, position - (start + 15), 0)

	private fun readActiveCommissions(client: Minecraft): Set<String> {
		val tabLines = client.connection?.onlinePlayers.orEmpty().mapNotNull { entry ->
			entry.tabListDisplayName?.string?.let { EspRule.cleanText(it, 160) }
		}
		val scoreboardLines = LocationTracker.sidebarLines(client).map { EspRule.cleanText(it, 160) }
		val bossbarLines = (client.gui.hud.bossOverlay as BossHealthOverlayAccessor).xclipsenEvents().values.map { event ->
			EspRule.cleanText(event.name.string, 160)
		}
		goblinRaidSources = buildSet {
			if (hasTabMiningEvent(tabLines, "Goblin Raid")) add("tab")
			if (hasSidebarMiningEvent(scoreboardLines, "Goblin Raid")) add("sidebar")
			if (hasBossbarEvent(bossbarLines, "Goblin Raid")) add("bossbar")
		}
		raffleSources = buildSet {
			if (hasTabMiningEvent(tabLines, "Raffle")) add("tab")
			if (hasSidebarMiningEvent(scoreboardLines, "Raffle")) add("sidebar")
			if (hasBossbarEvent(bossbarLines, "Raffle")) add("bossbar")
		}
		// The shared tracker reads only the Commissions widget and understands decimal percentages ("78.8%").
		return CommissionTracker.activeNames().mapTo(linkedSetOf()) { EspRule.cleanText(it, 64) }
	}

	private fun hasTabMiningEvent(lines: List<String>, event: String): Boolean = lines.any { line ->
		line.startsWith("Mining Event:", ignoreCase = true) && line.contains(event, ignoreCase = true)
	}

	private fun hasSidebarMiningEvent(lines: List<String>, event: String): Boolean = lines.any { line ->
		line.startsWith("Event:", ignoreCase = true) && line.contains(event, ignoreCase = true)
	}

	private fun hasBossbarEvent(lines: List<String>, event: String): Boolean = lines.any { line ->
		line.contains(event, ignoreCase = true) && !line.contains("Slayer", ignoreCase = true)
	}

	private fun normalizedNameFilter(rule: EspRule): String =
		if (rule.caseSensitive) rule.filterValue else rule.filterValue.lowercase(Locale.ROOT)

	private fun matchesName(rule: EspRule, name: NameText): Boolean {
		val value = name.value
		val filter = rule.filterValue
		if (value.isBlank() || filter.isBlank()) return false
		val left = if (rule.caseSensitive) value else name.lowerValue()
		val right = nameFilters[rule.id] ?: normalizedNameFilter(rule)
		return rule.matchMode().matches(left, right)
	}

	private fun resolveLabel(rule: EspRule, entity: Entity, labels: List<AssociatedLabel>): String {
		if (rule.kind() == EspTargetKind.HYPIXEL_MOB) {
			val group = EspHypixelMobGroup.fromId(rule.filterValue)
			if (group != null) {
				labels.firstNotNullOfOrNull { matchedHypixelMobName(group, it.nameText) }?.let { return it }
				entityNameCache.nameTexts().firstNotNullOfOrNull { matchedHypixelMobName(group, it) }?.let { return it }
				return group.displayName
			}
		}
		if (rule.kind() == EspTargetKind.NAME) {
			labels.firstOrNull { matchesName(rule, it.nameText) }?.let { return it.text }
			entityNameCache.nameTexts().firstOrNull { matchesName(rule, it) }?.let { return it.text }
		}
		if ((rule.kind() == EspTargetKind.LOOKS_LIKE || rule.kind() == EspTargetKind.SKIN) && entity.customName == null) return rule.shownName()
		val direct = entityNameCache.names().firstOrNull { it.isNotBlank() }
		return direct ?: entity.type.description.string
	}

	/** Plays the sound and shows the title of every rule that has a target it did not have in the scans before. */
	private fun <K : Any> handleNewTargets(seen: EspSeenTargets<K>, matches: List<Pair<Target, K>>) {
		seen.startScan(tick)
		for ((target, key) in matches) {
			val rule = target.rule
			if (!seen.mark(rule.id, key) || !rule.soundEnabled && !rule.titleEnabled) continue
			val lastAlert = lastAlertTickByRule[rule.id] ?: Int.MIN_VALUE / 2
			if (tick - lastAlert < ALERT_COOLDOWN_TICKS) continue
			if (rule.soundEnabled) SoundCatalog.playMaster(rule.soundId, rule.soundPitch, rule.soundVolume)
			if (rule.titleEnabled) showTitle(target)
			lastAlertTickByRule[rule.id] = tick
		}
	}

	private fun showTitle(target: Target) {
		val hud = Minecraft.getInstance().gui.hud
		val title = EspMarks.plainName(target.name).take(MAX_TITLE_LENGTH)
		val ruleName = target.rule.shownName()
		hud.setTimes(TITLE_FADE_IN_TICKS, TITLE_STAY_TICKS, TITLE_FADE_OUT_TICKS)
		hud.setSubtitle(if (ruleName.equals(title, ignoreCase = true)) Component.empty() else Component.literal(ruleName))
		hud.setTitle(Component.literal(title).withStyle { it.withColor(TextColor.fromRgb(target.color)) })
	}

	private fun rebuildBlockQueue(center: ChunkPos, radius: Int) {
		val tracked = trackedChunks(center, radius).toSet()
		blockCandidatesByChunk.keys.retainAll(tracked)
		blockCandidateCount = blockCandidatesByChunk.values.sumOf(Map<Long, BlockCandidate>::size)
		blockCacheVersion++
		blockScanQueue.clear()
		blockScanQueue.addAll(tracked.sortedBy { chunkDistanceSquared(it, center) })
		lastBlockCenter = center
		lastBlockRadius = radius
		refreshCountdown = BLOCK_REFRESH_TICKS
	}

	private fun trackedChunks(center: ChunkPos, radius: Int): List<ChunkPos> = buildList {
		for (x in center.x - radius..center.x + radius) for (z in center.z - radius..center.z + radius) add(ChunkPos(x, z))
	}

	private fun chunkDistanceSquared(a: ChunkPos, b: ChunkPos): Int {
		val dx = a.x - b.x
		val dz = a.z - b.z
		return dx * dx + dz * dz
	}

	private fun drawTracer(consumer: VertexConsumer, entry: PoseStack.Pose, start: Vec3, end: Vec3, target: Target) {
		val delta = end.subtract(start)
		val lengthSquared = delta.lengthSqr()
		if (lengthSquared < 0.0001 || !lengthSquared.isFinite()) return
		val length = sqrt(lengthSquared)
		val nx = (delta.x / length).toFloat()
		val ny = (delta.y / length).toFloat()
		val nz = (delta.z / length).toFloat()
		consumer.addVertex(entry, start.x.toFloat(), start.y.toFloat(), start.z.toFloat())
			.setColor(target.red, target.green, target.blue, TRACER_ALPHA).setNormal(entry, nx, ny, nz).setLineWidth(OUTLINE_WIDTH.toFloat())
		consumer.addVertex(entry, end.x.toFloat(), end.y.toFloat(), end.z.toFloat())
			.setColor(target.red, target.green, target.blue, TRACER_ALPHA).setNormal(entry, nx, ny, nz).setLineWidth(OUTLINE_WIDTH.toFloat())
	}

	private fun drawLabel(context: LevelRenderContext, label: String, location: Vec3) {
		val clean = EspRule.cleanText(label, 64)
		XclipsenWorldRenderUtils.drawWorldLabel(context, clean, location, EspRule.ENTITY_MAX_DISTANCE.toDouble())
	}

	private fun blockBox(pos: BlockPos): AABB = AABB(
		pos.x - BLOCK_BOX_EXPANSION, pos.y - BLOCK_BOX_EXPANSION, pos.z - BLOCK_BOX_EXPANSION,
		pos.x + 1.0 + BLOCK_BOX_EXPANSION, pos.y + 1.0 + BLOCK_BOX_EXPANSION, pos.z + 1.0 + BLOCK_BOX_EXPANSION,
	)

	private fun renderBox(entity: Entity, rule: EspRule, partialTick: Float): AABB {
		val box = XclipsenWorldRenderUtils.interpolatedBoundingBox(entity, partialTick)
		return if (
			rule.kind() == EspTargetKind.HYPIXEL_MOB &&
			EspHypixelMobGroup.fromId(rule.filterValue) == EspHypixelMobGroup.PESTS
		) {
			box.inflate(PEST_BOX_EXPANSION_XZ, PEST_BOX_EXPANSION_Y, PEST_BOX_EXPANSION_XZ)
		} else {
			box.inflate(ENTITY_BOX_EXPANSION)
		}
	}

	private fun resetRenderCounts() {
		lastRenderedTargets = 0
		lastRenderedTracers = 0
		lastRenderedLabels = 0
	}

	private fun clearLabelAssociationCache() {
		cachedLabelAssociations = emptyMap()
		cachedAssociatedLabelIds = emptySet()
		labelAssociationCacheInitialized = false
		lastLabelAssociationTick = Int.MIN_VALUE / 2
	}

	private fun clearRuntime(keepRules: Boolean) {
		clearEntityTargets()
		clearBlockTargets()
		blockCandidatesByChunk.clear()
		blockScanQueue.clear()
		blockCandidateCount = 0
		blockCacheVersion = 0
		lastBlockSelectionVersion = -1
		lastBlockSelectionPosition = null
		blockSelectionCountdown = 0
		activeBlockTargets = emptySet()
		blockCandidateLimit = 0
		incrementalBlockUpdates = 0
		clearLabelAssociationCache()
		resetRenderCounts()
		seenEntities.clear()
		seenBlocks.clear()
		lastAlertTickByRule.clear()
		activeCommissions = emptySet()
		goblinRaidSources = emptySet()
		raffleSources = emptySet()
		lastBlockCenter = null
		lastBlockRadius = -1
		lastBlockRuleSignature = emptyList()
		scanCountdown = 0
		commissionScanCountdown = 0
		refreshCountdown = 0
		if (!keepRules) rules = emptyList()
	}

	private class RuleLook(val look: EspLook, val type: EntityType<*>)

	/** [name] says what it is, [label] is the text above it. [relativeBox] is the box around the entity's position when its hitbox does not show what one sees. */
	private data class Target(val rule: EspRule, val name: String, val label: String = name, val relativeBox: AABB? = null) {
		val color = ClientColor.parseRgb(rule.colorHex) ?: DEFAULT_COLOR
		val red = color ushr 16 and 0xFF
		val green = color ushr 8 and 0xFF
		val blue = color and 0xFF
		val redFloat = red / 255.0f
		val greenFloat = green / 255.0f
		val blueFloat = blue / 255.0f
	}

	/** An entity, or without one ([NO_ENTITY]) a fixed place. */
	private class ArrowTarget(val entityId: Int, val x: Double, val y: Double, val z: Double, val color: Int)

	private data class AssociatedLabel(val labelId: Int, val text: String) {
		val nameText = NameText(text)
	}

	/** A once-cleaned entity name plus its re-cleaned match value, prepared once per entity per scan. */
	private class NameText(val text: String) {
		val value = EspRule.cleanText(text, 128)
		private var lower: String? = null

		fun lowerValue(): String = lower ?: value.lowercase(Locale.ROOT).also { lower = it }
	}

	/** Lazily builds the names of the entity currently evaluated by [scanEntities], shared by all rules. */
	private class EntityNameCache {
		private var entity: Entity? = null
		private var names: List<String>? = null
		private var nameTexts: List<NameText>? = null

		fun reset(entity: Entity?) {
			this.entity = entity
			names = null
			nameTexts = null
		}

		fun names(): List<String> = names ?: EntityLabels.names(checkNotNull(entity)).also { names = it }

		fun nameTexts(): List<NameText> = nameTexts ?: names().map(::NameText).also { nameTexts = it }
	}
	private data class RenderTarget(val target: Target, val box: AABB, val visible: Boolean) {
		val drawsBox = visible && target.rule.mode() == EspRenderMode.BOX
	}
	private data class DisplayPositionKey(val xBits: Long, val yBits: Long, val zBits: Long)
	private data class BlockCandidate(val pos: BlockPos, val blockId: String)
	private data class RankedBlockCandidate(val candidate: BlockCandidate, val distanceSquared: Double)
	private data class BlockTarget(val pos: BlockPos, val box: AABB, val target: Target)

	private const val ENTITY_SCAN_INTERVAL_TICKS = 5
	private const val LABEL_ASSOCIATION_INTERVAL_TICKS = 20
	private const val COMMISSION_SCAN_INTERVAL_TICKS = 20
	private const val BLOCK_SCAN_BUDGET_CHUNKS = 2
	private const val BLOCK_SELECTION_INTERVAL_TICKS = 5
	private const val BLOCK_SELECTION_MOVE_DISTANCE_SQUARED = 0.25
	private const val MAX_BLOCK_CANDIDATES = 16_000
	private const val MAX_BLOCK_CANDIDATES_PER_CHUNK = 4_096
	private const val MIN_BLOCK_CANDIDATES_PER_CHUNK = 128
	/** Chunks full of a block that fit into the cache: the own one and its neighbours. */
	private const val FULL_CACHE_CHUNKS = 5
	private const val BLOCK_REFRESH_TICKS = 100
	private const val ALERT_COOLDOWN_TICKS = 40
	private const val TITLE_FADE_IN_TICKS = 3
	private const val TITLE_STAY_TICKS = 30
	private const val TITLE_FADE_OUT_TICKS = 8
	private const val MAX_TITLE_LENGTH = 40
	private const val NO_ENTITY = -1
	private const val ARROW_MARGIN = 20
	private const val ARROW_SCALE = 2
	/** Keeps the arrow readable over bright ground. */
	private const val ARROW_SHADOW = 0xA0000000.toInt()
	private const val OPAQUE = 0xFF000000.toInt()
	private const val SEEN_EXPIRY_TICKS = 100
	private const val ENTITY_BOX_EXPANSION = 0.04
	private const val PEST_BOX_EXPANSION_XZ = 0.28
	private const val PEST_BOX_EXPANSION_Y = 0.4
	private const val BLOCK_BOX_EXPANSION = 0.002
	private const val OUTLINE_WIDTH = 2.5
	private const val TRACER_START_OFFSET = 2.0
	private const val FILL_ALPHA = 0.14f
	private const val OUTLINE_ALPHA = 0.95f
	private const val TRACER_ALPHA = 235
	private const val MAX_RENDER_TARGETS = 512
	private const val MAX_RENDER_TRACERS = 128
	private const val MAX_RENDER_LABELS = 64
	private const val DEFAULT_COLOR = 0x36C5F0
	private const val GOBLIN_RAID_SLAYER_COMMISSION = "Goblin Raid Slayer"
	private const val TITANIUM_BLOCK_ID = "minecraft:polished_diorite"
	private const val TITANIUM_COMMISSION_SUFFIX = "Titanium"
}
