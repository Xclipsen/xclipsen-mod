package de.xclipsen.testmod

import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import java.util.UUID

/**
 * The entities one simulation spawned this session, recognised by their [tags]. They are saved with their chunks like
 * any entity, so a tagged entity that loads without being known here is a leftover of an earlier session (or of a
 * template world) and is discarded on the next tick. Server thread only.
 */
class SimEntities(private val logTag: String, private vararg val tags: String) {
	private val known = HashSet<UUID>()
	private val stale = mutableListOf<UUID>()

	/** Call before `addFreshEntity`: the load event of the new entity must find it known. */
	fun track(id: UUID) {
		known.add(id)
	}

	fun untrack(id: UUID) {
		known.remove(id)
	}

	/** `ServerEntityEvents.ENTITY_LOAD`: queues unknown entities that carry one of the tags. */
	fun onLoad(entity: Entity) {
		if (entity.uuid in known) return
		val entityTags = entity.entityTags()
		if (tags.any { it in entityTags }) stale.add(entity.uuid)
	}

	/** Discards the queued leftovers that are still loaded. */
	fun discardStale(level: ServerLevel) {
		if (stale.isEmpty()) return
		for (id in stale) {
			level.getEntity(id)?.let {
				it.discard()
				TestWorld.LOGGER.info("[{}] Discarded leftover {} at {}", logTag, it.type.toShortString(), it.blockPosition().toShortString())
			}
		}
		stale.clear()
	}

	/** Discards a loaded entity; an unloaded one becomes unknown and is discarded when it loads again. */
	fun discard(level: ServerLevel, id: UUID) {
		level.getEntity(id)?.discard()
		known.remove(id)
	}

	fun clear() {
		known.clear()
		stale.clear()
	}
}
