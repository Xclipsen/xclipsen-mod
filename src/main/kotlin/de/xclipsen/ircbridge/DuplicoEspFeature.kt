package de.xclipsen.ircbridge

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.Interaction
import net.minecraft.world.entity.monster.Silverfish
import net.minecraft.world.phys.AABB

object DuplicoEspFeature {
	private var targetEntityIds: Set<Int> = emptySet()
	/** Detected displays with their interaction hitbox, resolved on tick; frames reuse [frameBoxes]. */
	private var renderTargets: List<Pair<Display, Interaction?>> = emptyList()
	private val frameBoxes = ArrayList<AABB>()
	private var candidateBlockDisplays = 0
	private var candidateItemDisplays = 0

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "Unavailable"
		return "enabled=${config.duplicoEspModuleEnabled}, safari=${LocationTracker.isInSafariArea}, " +
			"mode=${SafariEspMode.displayName(config.safariEspMode)}, blockDisplays=$candidateBlockDisplays, " +
			"itemDisplays=$candidateItemDisplays, detected=${targetEntityIds.size}"
	}

	fun onTick(client: Minecraft, entities: List<Entity>) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config?.duplicoEspModuleEnabled != true || !LocationTracker.isInSafariArea) {
			clear()
			return
		}
		if (client.level == null) {
			clear()
			return
		}
		val blockDisplays = entities.filterIsInstance<Display.BlockDisplay>().filter(::isUsable)
		val itemDisplays = entities.filterIsInstance<Display.ItemDisplay>().filter(::isUsable)
		candidateBlockDisplays = blockDisplays.size
		candidateItemDisplays = itemDisplays.size
		renderTargets = (blockDisplays + itemDisplays).asSequence()
			.filter { isDuplico(it, entities) }
			.map { display -> display to nearestInteraction(display, entities) }
			.toList()
		targetEntityIds = renderTargets.mapTo(HashSet()) { it.first.id }
	}

	fun onWorldChange() = clear()

	fun shouldGlow(entity: Entity): Boolean {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return false
		if (
			!config.duplicoEspModuleEnabled ||
			config.safariEspMode != SafariEspMode.GLOW ||
			!LocationTracker.isInSafariArea ||
			(entity !is Display.BlockDisplay && entity !is Display.ItemDisplay)
		) {
			return false
		}
		return entity.id in targetEntityIds
	}

	fun colorValue(entity: Entity): Int? = DUPLICO_COLOR.takeIf { shouldGlow(entity) }

	fun render(context: LevelRenderContext) {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return
		if (
			!config.duplicoEspModuleEnabled ||
			config.safariEspMode != SafariEspMode.BOX_TRACER ||
			!LocationTracker.isInSafariArea
		) {
			return
		}

		val world = Minecraft.getInstance().level ?: return
		val partialTick = XclipsenWorldRenderUtils.partialTick()
		val boxes = frameBoxes
		boxes.clear()
		for ((display, interaction) in renderTargets) {
			if (display.isRemoved || display.level() !== world) continue
			boxes += displayBox(display, interaction?.takeIf { it.level() === world }, partialTick)
		}
		SafariEspRenderer.renderBoxes(context, boxes, DUPLICO_COLOR)
	}

	private fun isDuplico(display: Display, entities: List<Entity>): Boolean {
		if (entityNames(display).any(::containsDuplicoName)) {
			return true
		}
		if (display is Display.ItemDisplay && hasDuplicoEntityStack(display, entities)) {
			return true
		}

		return entities.asSequence()
			.filter { it !== display && isUsable(it) && it.distanceToSqr(display) <= NAME_SEARCH_DISTANCE_SQUARED }
			.filter {
				kotlin.math.abs(it.x - display.x) <= NAME_SEARCH_RANGE_XZ &&
					kotlin.math.abs(it.z - display.z) <= NAME_SEARCH_RANGE_XZ &&
					it.y >= display.y - NAME_SEARCH_BELOW &&
					it.y <= display.y + NAME_SEARCH_ABOVE
			}
			.flatMap(::entityNames)
			.any(::containsDuplicoName)
	}

	private fun hasDuplicoEntityStack(display: Display.ItemDisplay, entities: List<Entity>): Boolean {
		val hasInteraction = entities.any {
			it is Interaction && isUsable(it) && it.distanceToSqr(display) <= STACK_POSITION_TOLERANCE_SQUARED
		}
		val hasSilverfish = entities.any {
			it is Silverfish && isUsable(it) && it.distanceToSqr(display) <= STACK_POSITION_TOLERANCE_SQUARED
		}
		return hasInteraction && hasSilverfish
	}

	private fun entityNames(entity: Entity): Sequence<String> = sequence {
		entity.customName?.string?.let { yield(it) }
		if (entity is Display.TextDisplay) {
			yield(entity.text.string)
		}
	}

	private fun containsDuplicoName(raw: String): Boolean = DUPLICO_NAME_PATTERN.containsMatchIn(raw)

	private fun isUsable(entity: Entity): Boolean = entity.isAlive && !entity.isRemoved

	private fun nearestInteraction(display: Display, entities: List<Entity>): Interaction? =
		entities.asSequence()
			.filterIsInstance<Interaction>()
			.filter(::isUsable)
			.filter { it.distanceToSqr(display) <= STACK_POSITION_TOLERANCE_SQUARED }
			.minByOrNull { it.distanceToSqr(display) }

	private fun displayBox(display: Display, interaction: Interaction?, partialTick: Float): AABB {
		val box = if (interaction != null && isUsable(interaction)) {
			XclipsenWorldRenderUtils.interpolatedBoundingBox(interaction, partialTick)
		} else {
			XclipsenWorldRenderUtils.interpolatedBoundingBox(display, partialTick)
		}
		if (box.maxX - box.minX >= MIN_BOX_SIZE && box.maxY - box.minY >= MIN_BOX_SIZE && box.maxZ - box.minZ >= MIN_BOX_SIZE) {
			return box.inflate(BOX_EXPANSION)
		}
		val position = XclipsenWorldRenderUtils.interpolatedPosition(display, partialTick)
		return AABB(
			position.x - FALLBACK_BOX_RADIUS,
			position.y - FALLBACK_BOX_RADIUS,
			position.z - FALLBACK_BOX_RADIUS,
			position.x + FALLBACK_BOX_RADIUS,
			position.y + FALLBACK_BOX_RADIUS,
			position.z + FALLBACK_BOX_RADIUS,
		).inflate(BOX_EXPANSION)
	}

	private fun clear() {
		targetEntityIds = emptySet()
		renderTargets = emptyList()
		frameBoxes.clear()
		candidateBlockDisplays = 0
		candidateItemDisplays = 0
	}

	private val DUPLICO_NAME_PATTERN = Regex("(?i)(?:^|[^a-z])duplico(?:$|[^a-z])")
	private const val NAME_SEARCH_DISTANCE_SQUARED = 9.0
	private const val NAME_SEARCH_RANGE_XZ = 1.5
	private const val NAME_SEARCH_BELOW = 1.0
	private const val NAME_SEARCH_ABOVE = 3.0
	private const val STACK_POSITION_TOLERANCE_SQUARED = 0.01
	private const val MIN_BOX_SIZE = 0.1
	private const val BOX_EXPANSION = 0.04
	private const val FALLBACK_BOX_RADIUS = 0.5
	// Feature-specific lime keeps Safari mimics distinct from the existing Galatea ESP colors.
	private const val DUPLICO_COLOR = 0x59FF61
}
