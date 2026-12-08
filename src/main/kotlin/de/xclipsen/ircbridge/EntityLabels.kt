package de.xclipsen.ircbridge

import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import kotlin.math.abs
import kotlin.math.floor

/**
 * Hypixel shows a mob's name, level and health on separate armor stands or text displays above it. [associate] pairs
 * those label entities with the living entity they belong to; [names] lists the visible names of one entity. Shared by
 * Custom ESP and Spot Farming. Reads client entities only; callers run it on bounded tick intervals, never per frame.
 */
internal object EntityLabels {
	/** One label text of a label entity ([labelId]) that belongs to a living entity. */
	data class Label(val labelId: Int, val text: String)

	/**
	 * Maps entity ids of living entities in [entities] to the labels above them: a label riding the entity (or carrying
	 * it), a label spawned right after it (Hypixel spawns the stands with the following ids) directly above it, else the
	 * nearest label directly above it with the closest age.
	 */
	fun associate(entities: List<Entity>): Map<Int, List<Label>> {
		val candidates = entities.filter(::isPlausibleLabelTarget)
		val candidatesById = candidates.associateBy(Entity::getId)
		val passengerOwners = buildMap {
			candidates.forEach { candidate -> candidate.passengers.forEach { passenger -> put(passenger.id, candidate) } }
		}
		val buckets = candidates.groupBy { spatialKey(it.x, it.z) }
		val result = mutableMapOf<Int, MutableList<Label>>()
		for (label in entities) {
			if (label !is ArmorStand && label !is Display.TextDisplay) continue
			val texts = names(label).filter(String::isNotBlank).toList()
			if (texts.isEmpty()) continue
			val related = label.vehicle?.takeIf(::isPlausibleLabelTarget)
				?: passengerOwners[label.id]
			val stacked = (1..MAX_LABEL_STACK_ID_GAP).asSequence()
				.mapNotNull { offset -> candidatesById[label.id - offset] }
				.firstOrNull { candidate -> isDirectlyBelowLabel(candidate, label) }
			val spatial = nearbyBuckets(buckets, label.x, label.z).asSequence()
				.filter { candidate -> isDirectlyBelowLabel(candidate, label) }
				.minWithOrNull(
					compareBy<Entity> { abs(it.tickCount - label.tickCount) }
						.thenBy { horizontalDistanceToBoxSquared(label, it.boundingBox) }
						.thenBy { abs(label.y - it.boundingBox.maxY - EXPECTED_LABEL_GAP) },
				)
			val target = related ?: stacked ?: spatial
			if (target != null) {
				val list = result.getOrPut(target.id) { mutableListOf() }
				texts.forEach { list += Label(label.id, it) }
			}
		}
		return result
	}

	/** A living entity a label can belong to: no armor stand, and no real player (version-4 UUID); NPCs count. */
	fun isPlausibleLabelTarget(entity: Entity): Boolean =
		entity is LivingEntity && entity !is ArmorStand && (entity !is Player || entity.uuid.version() != 4)

	/** The cleaned custom name, text-display text and name of [entity], in that order (missing ones left out). */
	fun names(entity: Entity): List<String> {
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

	private const val LABEL_CELL_SIZE = 4.0
	private const val MAX_LABEL_STACK_ID_GAP = 16
	private const val MAX_LABEL_HORIZONTAL_GAP = 0.2
	private const val MIN_LABEL_GAP = -0.5
	private const val MAX_LABEL_GAP = 1.5
	private const val EXPECTED_LABEL_GAP = 0.35
}
