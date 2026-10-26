package de.xclipsen.ircbridge

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import de.xclipsen.ircbridge.mixin.BossHealthOverlayAccessor
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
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
import kotlin.math.floor
import kotlin.math.sqrt

object CustomEspFeature {
	private var rules: List<EspRule> = emptyList()
	private var ruleIdentifiers: Map<String, Identifier> = emptyMap()
	private var entityTargets: Map<Int, Target> = emptyMap()
	private var blockTargets: List<BlockTarget> = emptyList()
	private val glowColors = Int2IntOpenHashMap()
	private var nameFilters: Map<String, String> = emptyMap()
	private val entityNameCache = EntityNameCache()
	private val blockCandidatesByChunk = linkedMapOf<ChunkPos, MutableMap<Long, BlockCandidate>>()
	private val blockScanQueue = ArrayDeque<ChunkPos>()
	private val seenTargetsByRule = mutableMapOf<String, MutableMap<String, Int>>()
	private val lastSoundTickByRule = mutableMapOf<String, Int>()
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

	fun onConfigChanged() {
		val config = XclipsenIrcBridgeClient.instance?.config()
		rules = if (config?.espModuleEnabled == true) {
			EspRule.normalizeRules(config.espRules).filter { it.enabled && it.validationError() == null && EspCategory.allowsRule(config.espCategories, it) }
		} else {
			emptyList()
		}
		ruleIdentifiers = rules.mapNotNull { rule ->
			if (rule.kind() == EspTargetKind.NAME || rule.kind() == EspTargetKind.HYPIXEL_MOB || rule.kind() == EspTargetKind.SKIN) return@mapNotNull null
			Identifier.tryParse(rule.filterValue)?.let { rule.id to it }
		}.toMap()
		nameFilters = rules.filter { it.kind() == EspTargetKind.NAME }.associate { it.id to normalizedNameFilter(it) }
		clearRuntime(keepRules = true)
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
			entityTargets = emptyMap()
			blockTargets = emptyList()
			glowColors.clear()
			collapsedDisplayTargets = 0
			activeBlockTargets = emptySet()
			return
		}

		if (scanCountdown-- <= 0) {
			scanCountdown = ENTITY_SCAN_INTERVAL_TICKS - 1
			scanEntities(client, active.filter { it.kind() != EspTargetKind.BLOCK })
		}
		scanBlocks(client, active.filter { it.kind() == EspTargetKind.BLOCK }.take(EspRule.MAX_ACTIVE_BLOCK_RULES))
		purgeSeenTargets()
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
			"labels=$lastRenderedLabels/$MAX_RENDER_LABELS, collapsedDisplays=$collapsedDisplayTargets, " +
			"cachedChunks=${blockCandidatesByChunk.size}, cachedBlocks=$blockCandidateCount, " +
			"blockUpdates=$incrementalBlockUpdates, queuedChunks=${blockScanQueue.size}"
	}

	fun activeCommissionNames(): Set<String> = activeCommissions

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
		if (entityTargets.isEmpty() && blockTargets.isEmpty()) {
			resetRenderCounts()
			return
		}
		val client = Minecraft.getInstance()
		val world = client.level ?: return
		if (client.options.hideGui) {
			resetRenderCounts()
			return
		}

		val partialTick = XclipsenWorldRenderUtils.partialTick(client)
		val frustum = context.gameRenderer().mainCamera.cullFrustum
		val renderCapacity = (entityTargets.size + blockTargets.size).coerceAtMost(MAX_RENDER_TARGETS)
		val renderTargets = ArrayList<RenderTarget>(renderCapacity)
		for ((entityId, target) in entityTargets) {
			if (renderTargets.size >= MAX_RENDER_TARGETS) break
			val rule = target.rule
			// Glow targets are outlined by the glow mixin and only need world-space tracers or labels here.
			if (rule.mode() != EspRenderMode.BOX && !rule.tracerEnabled && !rule.labelEnabled) continue
			val entity = world.getEntity(entityId) ?: continue
			if (!entity.isAlive || entity.isRemoved) continue
			val box = renderBox(entity, rule, partialTick)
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
		val consumers = context.bufferSource()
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
		if (fillLayer != null) consumers.endBatch(fillLayer)
		if (lineLayer != null) consumers.endBatch(lineLayer)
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

	private fun scanEntities(client: Minecraft, activeRules: List<EspRule>) {
		if (activeRules.isEmpty()) {
			entityTargets = emptyMap()
			glowColors.clear()
			collapsedDisplayTargets = 0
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
		if (!labelsRequired) {
			clearLabelAssociationCache()
		} else if (!labelAssociationCacheInitialized || tick - lastLabelAssociationTick >= LABEL_ASSOCIATION_INTERVAL_TICKS) {
			cachedLabelAssociations = buildLabelAssociations(entities, enabled = true)
			cachedAssociatedLabelIds = buildSet {
				cachedLabelAssociations.values.forEach { labels -> labels.forEach { add(it.labelId) } }
			}
			labelAssociationCacheInitialized = true
			lastLabelAssociationTick = tick
		}
		val labelAssociations = cachedLabelAssociations
		val associatedLabels = cachedAssociatedLabelIds
		val counts = mutableMapOf<String, Int>()
		val selected = linkedMapOf<Int, Target>()
		val displayPositionsByRule = mutableMapOf<String, MutableSet<DisplayPositionKey>>()
		var collapsedDisplays = 0

		skinTextures.clear()
		for (entity in entities) {
			if (entity === player) {
				continue
			}
			entityNameCache.reset(entity)
			for (rule in activeRules) {
				if (entity.distanceToSqr(player) > rule.maxDistance.toDouble() * rule.maxDistance) continue
				if (!matchesEntity(rule, entity, labelAssociations[entity.id].orEmpty(), entity.id in associatedLabels)) continue
				if (entity is Display) {
					val positions = displayPositionsByRule.getOrPut(rule.id) { hashSetOf() }
					if (!positions.add(DisplayPositionKey(entity.x.toBits(), entity.y.toBits(), entity.z.toBits()))) {
						collapsedDisplays++
						break
					}
				}
				val count = counts.getOrDefault(rule.id, 0)
				if (count < rule.maxResults) {
					val label = resolveLabel(rule, entity, labelAssociations[entity.id].orEmpty())
					selected[entity.id] = Target(rule, label)
					counts[rule.id] = count + 1
				}
				break
			}
		}
		entityNameCache.reset(null)
		collapsedDisplayTargets = collapsedDisplays
		entityTargets = selected
		glowColors.clear()
		for ((id, target) in selected) {
			if (target.rule.mode() == EspRenderMode.GLOW) glowColors.put(id, target.color)
		}
		handleNewTargets(client, selected.map { (id, target) -> target.rule to "e:$id" })
	}

	private fun matchesEntity(rule: EspRule, entity: Entity, labels: List<AssociatedLabel>, isAssociatedLabel: Boolean): Boolean {
		return when (rule.kind()) {
			EspTargetKind.MOB -> {
				val typeId = ruleIdentifiers[rule.id]
				if (typeId == null) entity is Mob else BuiltInRegistries.ENTITY_TYPE.getKey(entity.type) == typeId
			}
			EspTargetKind.HYPIXEL_MOB -> matchesHypixelMob(rule, entity, labels, isAssociatedLabel)
			EspTargetKind.PLAYER -> entity is Player
			EspTargetKind.SKIN -> skinTextures.getOrPut(entity.id) { EspSkins.textureOf(entity).orEmpty() } == rule.filterValue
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

	private fun matchedHypixelMobName(group: EspHypixelMobGroup, name: NameText): String? {
		val clean = name.value
		return group.mobNames.firstOrNull { containsBoundedName(clean, it) }
	}

	private fun containsBoundedName(value: String, candidate: String): Boolean {
		var start = value.indexOf(candidate, ignoreCase = true)
		while (start >= 0) {
			val end = start + candidate.length
			val startsAtBoundary = start == 0 || !value[start - 1].isLetterOrDigit()
			val endsAtBoundary = end == value.length || !value[end].isLetterOrDigit()
			if (startsAtBoundary && endsAtBoundary) return true
			start = value.indexOf(candidate, startIndex = start + 1, ignoreCase = true)
		}
		return false
	}

	private fun scanBlocks(client: Minecraft, blockRules: List<EspRule>) {
		if (blockRules.isEmpty()) {
			blockTargets = emptyList()
			blockCandidatesByChunk.clear()
			blockScanQueue.clear()
			lastBlockCenter = null
			blockCandidateCount = 0
			lastBlockSelectionPosition = null
			lastBlockSelectionVersion = -1
			activeBlockTargets = emptySet()
			blockCandidateLimit = 0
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
			blockScanQueue.addAll(trackedChunks(center, radiusChunks))
			refreshCountdown = BLOCK_REFRESH_TICKS
		}

		val targetBlocks = blockRules.mapNotNull { rule ->
			val id = net.minecraft.resources.Identifier.tryParse(rule.filterValue) ?: return@mapNotNull null
			BuiltInRegistries.BLOCK.getValue(id)
		}.toSet()
		activeBlockTargets = targetBlocks
		val matcher = Predicate<net.minecraft.world.level.block.state.BlockState> { it.block in targetBlocks }
		val candidateCacheLimit = blockRules.sumOf(EspRule::maxResults).coerceIn(1000, MAX_BLOCK_CANDIDATES)
		blockCandidateLimit = candidateCacheLimit
		repeat(BLOCK_SCAN_BUDGET_CHUNKS) {
			val chunkPos = blockScanQueue.pollFirst() ?: return@repeat
			val chunk = world.chunkSource.getChunk(chunkPos.x, chunkPos.z, ChunkStatus.FULL, false)
			val cachedWithoutChunk = blockCandidateCount - blockCandidatesByChunk[chunkPos].orEmpty().size
			val candidates = if (chunk == null || cachedWithoutChunk >= candidateCacheLimit) {
				linkedMapOf()
			} else {
				collectBlockCandidates(chunk, matcher, (candidateCacheLimit - cachedWithoutChunk).coerceAtMost(MAX_BLOCK_CANDIDATES_PER_CHUNK))
			}
			blockCandidatesByChunk[chunkPos] = candidates
			blockCandidateCount = cachedWithoutChunk + candidates.size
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
					add(BlockTarget(candidate.pos, blockBox(candidate.pos), Target(rule, candidate.blockId)))
				}
			}
		}
		blockTargets = selected
		lastBlockSelectionPosition = playerPosition
		lastBlockSelectionVersion = blockCacheVersion
		handleNewTargets(client, selected.map { it.target.rule to "b:${it.pos.asLong()}" })
	}

	private fun collectBlockCandidates(
		chunk: LevelChunk,
		matcher: Predicate<net.minecraft.world.level.block.state.BlockState>,
		limit: Int,
	): MutableMap<Long, BlockCandidate> {
		val result = linkedMapOf<Long, BlockCandidate>()
		for (sectionIndex in chunk.sections.indices) {
			val section = chunk.sections[sectionIndex]
			if (section.hasOnlyAir() || !section.maybeHas(matcher)) continue
			val baseY = chunk.getSectionYFromSectionIndex(sectionIndex) * 16
			for (x in 0 until 16) for (y in 0 until 16) for (z in 0 until 16) {
				if (result.size >= limit) return result
				val state = section.getBlockState(x, y, z)
				if (!matcher.test(state)) continue
				val pos = BlockPos(chunk.pos.minBlockX + x, baseY + y, chunk.pos.minBlockZ + z)
				val blockId = BuiltInRegistries.BLOCK.getKey(state.block).toString()
				result[pos.asLong()] = BlockCandidate(pos, blockId)
			}
		}
		return result
	}

	private fun readActiveCommissions(client: Minecraft): Set<String> {
		val tabLines = client.connection?.onlinePlayers.orEmpty().mapNotNull { entry ->
			entry.tabListDisplayName?.string?.let { EspRule.cleanText(it, 160) }
		}
		val scoreboardLines = readSidebarLines(client)
		val bossbarLines = (client.gui.bossOverlay as BossHealthOverlayAccessor).xclipsenEvents().values.map { event ->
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
		return tabLines.mapNotNullTo(linkedSetOf()) { line ->
			val match = COMMISSION_PROGRESS_PATTERN.matchEntire(line) ?: return@mapNotNullTo null
			val progress = match.groupValues[2]
			if (progress.equals("DONE", ignoreCase = true)) null else EspRule.cleanText(match.groupValues[1], 64)
		}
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

	private fun readSidebarLines(client: Minecraft): List<String> {
		val scoreboard = client.level?.scoreboard ?: return emptyList()
		val objective = scoreboard.getDisplayObjective(net.minecraft.world.scores.DisplaySlot.SIDEBAR) ?: return emptyList()
		return scoreboard.listPlayerScores(objective).mapNotNull { entry ->
			val team = scoreboard.getPlayersTeam(entry.owner) ?: return@mapNotNull null
			EspRule.cleanText(team.playerPrefix.string + team.playerSuffix.string, 160).takeIf(String::isNotBlank)
		}
	}

	private fun buildLabelAssociations(entities: List<Entity>, enabled: Boolean): Map<Int, List<AssociatedLabel>> {
		if (!enabled) return emptyMap()
		val candidates = entities.filter(::isPlausibleLabelTarget)
		val candidatesById = candidates.associateBy(Entity::getId)
		val passengerOwners = buildMap {
			candidates.forEach { candidate -> candidate.passengers.forEach { passenger -> put(passenger.id, candidate) } }
		}
		val buckets = candidates.groupBy { spatialKey(it.x, it.z) }
		val result = mutableMapOf<Int, MutableList<AssociatedLabel>>()
		for (label in entities) {
			if (label !is ArmorStand && label !is Display.TextDisplay) continue
			val texts = entityNames(label).filter(String::isNotBlank).toList()
			if (texts.isEmpty()) continue
			val related = label.vehicle?.takeIf(::isPlausibleLabelTarget)
				?: passengerOwners[label.id]
			val stacked = (1..MAX_LABEL_STACK_ID_GAP).asSequence()
				.mapNotNull { offset -> candidatesById[label.id - offset] }
				.firstOrNull { candidate -> isDirectlyBelowLabel(candidate, label) }
			val spatial = nearbyBuckets(buckets, label.x, label.z).asSequence()
				.filter { candidate -> isDirectlyBelowLabel(candidate, label) }
				.minWithOrNull(
					compareBy<Entity> { kotlin.math.abs(it.tickCount - label.tickCount) }
						.thenBy { horizontalDistanceToBoxSquared(label, it.boundingBox) }
						.thenBy { kotlin.math.abs(label.y - it.boundingBox.maxY - EXPECTED_LABEL_GAP) },
				)
			val target = related ?: stacked ?: spatial
			if (target != null) {
				val list = result.getOrPut(target.id) { mutableListOf() }
				texts.forEach { list += AssociatedLabel(label.id, it) }
			}
		}
		return result
	}

	private fun isPlausibleLabelTarget(entity: Entity): Boolean =
		entity is LivingEntity && entity !is ArmorStand && (entity !is Player || entity.uuid.version() != 4)

	private fun isDirectlyBelowLabel(candidate: Entity, label: Entity): Boolean {
		val verticalGap = label.y - candidate.boundingBox.maxY
		return verticalGap in MIN_LABEL_GAP..MAX_LABEL_GAP &&
			horizontalDistanceToBoxSquared(label, candidate.boundingBox) <= MAX_LABEL_HORIZONTAL_GAP * MAX_LABEL_HORIZONTAL_GAP
	}

	private fun horizontalDistanceToBoxSquared(label: Entity, box: AABB): Double {
		val dx = when {
			label.x < box.minX -> box.minX - label.x
			label.x > box.maxX -> label.x - box.maxX
			else -> 0.0
		}
		val dz = when {
			label.z < box.minZ -> box.minZ - label.z
			label.z > box.maxZ -> label.z - box.maxZ
			else -> 0.0
		}
		return dx * dx + dz * dz
	}

	private fun nearbyBuckets(buckets: Map<Long, List<Entity>>, x: Double, z: Double): List<Entity> {
		val cellX = floor(x / LABEL_CELL_SIZE).toInt()
		val cellZ = floor(z / LABEL_CELL_SIZE).toInt()
		return buildList {
			for (dx in -1..1) for (dz in -1..1) addAll(buckets[spatialKey(cellX + dx, cellZ + dz)].orEmpty())
		}
	}

	private fun spatialKey(x: Double, z: Double): Long = spatialKey(floor(x / LABEL_CELL_SIZE).toInt(), floor(z / LABEL_CELL_SIZE).toInt())

	private fun spatialKey(x: Int, z: Int): Long = (x.toLong() shl 32) xor (z.toLong() and 0xFFFFFFFFL)

	private fun entityNames(entity: Entity): List<String> {
		val customName = entity.customName?.string?.let { EspRule.cleanText(it, 128) }
		val displayText = if (entity is Display.TextDisplay) EspRule.cleanText(entity.text.string, 128) else null
		val name = EspRule.cleanText(entity.name.string, 128)
		return when {
			customName != null && displayText != null -> listOf(customName, displayText, name)
			customName != null -> listOf(customName, name)
			displayText != null -> listOf(displayText, name)
			else -> listOf(name)
		}
	}

	private fun normalizedNameFilter(rule: EspRule): String =
		if (rule.caseSensitive) rule.filterValue else rule.filterValue.lowercase(Locale.ROOT)

	private fun matchesName(rule: EspRule, name: NameText): Boolean {
		val value = name.value
		val filter = rule.filterValue
		if (value.isBlank() || filter.isBlank()) return false
		val left = if (rule.caseSensitive) value else name.lowerValue()
		val right = nameFilters[rule.id] ?: normalizedNameFilter(rule)
		return when (rule.matchMode()) {
			EspNameMatchMode.CONTAINS -> left.contains(right)
			EspNameMatchMode.EXACT -> left == right
			EspNameMatchMode.STARTS_WITH -> left.startsWith(right)
		}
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
		val direct = entityNameCache.names().firstOrNull { it.isNotBlank() }
		return direct ?: BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString()
	}

	private fun handleNewTargets(client: Minecraft, matches: List<Pair<EspRule, String>>) {
		for ((rule, key) in matches) {
			val seen = seenTargetsByRule.getOrPut(rule.id) { mutableMapOf() }
			val isNew = key !in seen
			seen[key] = tick
			if (!isNew || !rule.soundEnabled) continue
			val lastSound = lastSoundTickByRule[rule.id] ?: Int.MIN_VALUE / 2
			if (tick - lastSound < SOUND_COOLDOWN_TICKS) continue
			SoundCatalog.playMaster(rule.soundId, rule.soundPitch, rule.soundVolume)
			lastSoundTickByRule[rule.id] = tick
		}
	}

	private fun purgeSeenTargets() {
		val cutoff = tick - SEEN_EXPIRY_TICKS
		seenTargetsByRule.values.forEach { seen -> seen.entries.removeIf { it.value < cutoff } }
		seenTargetsByRule.entries.removeIf { it.value.isEmpty() }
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
		entityTargets = emptyMap()
		blockTargets = emptyList()
		glowColors.clear()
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
		seenTargetsByRule.clear()
		lastSoundTickByRule.clear()
		activeCommissions = emptySet()
		goblinRaidSources = emptySet()
		raffleSources = emptySet()
		lastBlockCenter = null
		lastBlockRadius = -1
		lastBlockRuleSignature = emptyList()
		collapsedDisplayTargets = 0
		scanCountdown = 0
		commissionScanCountdown = 0
		refreshCountdown = 0
		if (!keepRules) rules = emptyList()
	}

	private data class Target(val rule: EspRule, val label: String) {
		val color = ClientColor.parseRgb(rule.colorHex) ?: DEFAULT_COLOR
		val red = color ushr 16 and 0xFF
		val green = color ushr 8 and 0xFF
		val blue = color and 0xFF
		val redFloat = red / 255.0f
		val greenFloat = green / 255.0f
		val blueFloat = blue / 255.0f
	}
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

		fun names(): List<String> = names ?: entityNames(checkNotNull(entity)).also { names = it }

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
	private const val BLOCK_REFRESH_TICKS = 100
	private const val SOUND_COOLDOWN_TICKS = 40
	private const val SEEN_EXPIRY_TICKS = 100
	private const val LABEL_CELL_SIZE = 4.0
	private const val MAX_LABEL_STACK_ID_GAP = 16
	private const val MAX_LABEL_HORIZONTAL_GAP = 0.2
	private const val MIN_LABEL_GAP = -0.5
	private const val MAX_LABEL_GAP = 1.5
	private const val EXPECTED_LABEL_GAP = 0.35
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
	private val COMMISSION_PROGRESS_PATTERN = Regex("^(.{1,64}):\\s*(\\d{1,3}%|DONE)$", RegexOption.IGNORE_CASE)
}
