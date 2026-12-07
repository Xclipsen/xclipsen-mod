package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.LoadedChunks
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.HashCommon
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.LevelChunk
import java.util.concurrent.ConcurrentHashMap

/**
 * Immutable per-section copies of block classification ids around the player, captured on the client thread with a
 * per-tick budget. The planner thread only reads the published byte arrays; it never touches the client level.
 * Unknown (not yet captured or unloaded) sections read as [WarpBlocks.UNKNOWN].
 */
internal object HideonleafWorldSnapshot {
	private val EMPTY_SECTION = ShortArray(0)
	private val sections = ConcurrentHashMap<Long, ShortArray>()
	/** Chunk column -> identity of the LevelChunk it was captured from; a replaced chunk is captured again. */
	private val columns = Long2IntOpenHashMap().apply { defaultReturnValue(NO_COLUMN) }
	private val dirty = LinkedHashSet<Long>()
	private var level: ClientLevel? = null
	private var pendingChunk: LevelChunk? = null
	private var pendingIndex = 0
	private var scanCountdown = 0
	private var evictCountdown = EVICT_INTERVAL_TICKS

	@Volatile
	private var minY = -64

	@Volatile
	private var maxY = 320

	val sectionCount: Int
		get() = sections.size

	val columnCount: Int
		get() = columns.size

	fun newView(): HideonleafSnapshotView = HideonleafSnapshotView(sections, EMPTY_SECTION, minY, maxY)

	/** Client thread: every chunk column within [radius] blocks of ([x], [z]) has been captured. */
	fun covers(x: Int, z: Int, radius: Int): Boolean {
		for (chunkX in ((x - radius) shr 4)..((x + radius) shr 4)) {
			for (chunkZ in ((z - radius) shr 4)..((z + radius) shr 4)) {
				if (!columns.containsKey(ChunkPos.pack(chunkX, chunkZ))) return false
			}
		}
		return true
	}

	fun clear() {
		sections.clear()
		columns.clear()
		dirty.clear()
		pendingChunk = null
		pendingIndex = 0
		scanCountdown = 0
		level = null
	}

	/** Captures dirty sections first, then missing or replaced columns nearest to the player, within the budget. */
	fun tick(level: ClientLevel, playerX: Double, playerZ: Double) {
		if (level !== this.level) {
			clear()
			this.level = level
			minY = level.minY
			maxY = level.maxY + 1
		}
		var budget = SECTION_BUDGET
		val dirtyIterator = dirty.iterator()
		while (budget > 0 && dirtyIterator.hasNext()) {
			val key = dirtyIterator.next()
			dirtyIterator.remove()
			val chunk = loadedChunk(level, SectionPos.x(key), SectionPos.z(key)) ?: continue
			val index = level.getSectionIndexFromSectionY(SectionPos.y(key))
			if (index in 0 until level.sectionsCount && captureSection(level, chunk, index)) budget--
		}

		val centerX = BlockPos.containing(playerX, 0.0, playerZ).x shr 4
		val centerZ = BlockPos.containing(playerX, 0.0, playerZ).z shr 4
		while (budget > 0) {
			val chunk = pendingChunk ?: nextColumn(level, centerX, centerZ) ?: break
			pendingChunk = chunk
			var iterations = 0
			while (pendingIndex < level.sectionsCount && budget > 0 && iterations < MAX_SECTIONS_PER_PASS) {
				if (captureSection(level, chunk, pendingIndex)) budget--
				pendingIndex++
				iterations++
			}
			if (pendingIndex >= level.sectionsCount) {
				columns.put(ChunkPos.pack(chunk.pos.x(), chunk.pos.z()), System.identityHashCode(chunk))
				pendingChunk = null
				pendingIndex = 0
			}
		}

		if (--evictCountdown <= 0) {
			evictCountdown = EVICT_INTERVAL_TICKS
			evictFarSections(centerX, centerZ)
		}
	}

	/** Registers the chunk load and unload hooks once (client init). */
	fun registerEvents() {
		ClientChunkEvents.CHUNK_LOAD.register(::onChunkLoad)
		ClientChunkEvents.CHUNK_UNLOAD.register(::onChunkUnload)
	}

	/**
	 * Client thread: the server sent a chunk column. A re-sent column refills the same LevelChunk in place, so its
	 * identity alone does not show the change: forget the capture and take it again on the next ticks. The old
	 * sections stay readable until then.
	 */
	private fun onChunkLoad(loaded: ClientLevel, chunk: LevelChunk) {
		val current = level ?: return
		if (loaded !== current) return
		if (columns.remove(ChunkPos.pack(chunk.pos.x(), chunk.pos.z())) != NO_COLUMN) scanCountdown = 0
		if (pendingChunk === chunk) pendingIndex = 0
	}

	/**
	 * Client thread: a chunk column left the client world. Its sections become unknown again (the planner must not plan
	 * across terrain it no longer sees) and the column is captured afresh if it comes back.
	 */
	private fun onChunkUnload(unloaded: ClientLevel, chunk: LevelChunk) {
		val current = level ?: return
		if (unloaded !== current) return
		val chunkX = chunk.pos.x()
		val chunkZ = chunk.pos.z()
		columns.remove(ChunkPos.pack(chunkX, chunkZ))
		for (index in 0 until current.sectionsCount) {
			val key = SectionPos.asLong(chunkX, current.getSectionYFromSectionIndex(index), chunkZ)
			sections.remove(key)
			dirty.remove(key)
		}
		if (pendingChunk === chunk) {
			pendingChunk = null
			pendingIndex = 0
		}
	}

	/** Called for client-world block changes; captured sections are refreshed on the next ticks. */
	fun onBlockChanged(pos: BlockPos) {
		if (level == null) return
		val key = SectionPos.asLong(pos.x shr 4, pos.y shr 4, pos.z shr 4)
		if (sections.containsKey(key)) dirty += key
	}

	private fun nextColumn(level: ClientLevel, centerX: Int, centerZ: Int): LevelChunk? {
		if (scanCountdown-- > 0) return null
		for (offset in SPIRAL) {
			val chunkX = centerX + offset.x
			val chunkZ = centerZ + offset.z
			val chunk = loadedChunk(level, chunkX, chunkZ) ?: continue
			if (columns.get(ChunkPos.pack(chunkX, chunkZ)) != System.identityHashCode(chunk)) return chunk
		}
		scanCountdown = IDLE_SCAN_INTERVAL_TICKS
		return null
	}

	/** A chunk the server really sent ([LoadedChunks]): Bobby's cached chunks stay unknown to the planner. */
	private fun loadedChunk(level: ClientLevel, chunkX: Int, chunkZ: Int): LevelChunk? = LoadedChunks.get(level, chunkX, chunkZ)

	private fun captureSection(level: ClientLevel, chunk: LevelChunk, index: Int): Boolean {
		val section = chunk.getSection(index)
		val key = SectionPos.asLong(chunk.pos.x(), level.getSectionYFromSectionIndex(index), chunk.pos.z())
		if (section.hasOnlyAir()) {
			sections[key] = EMPTY_SECTION
			return false
		}
		val ids = ShortArray(4096)
		var cell = 0
		for (y in 0 until 16) {
			for (z in 0 until 16) {
				for (x in 0 until 16) {
					ids[cell++] = WarpBlocks.id(section.getBlockState(x, y, z)).toShort()
				}
			}
		}
		sections[key] = ids
		return true
	}

	private fun evictFarSections(centerX: Int, centerZ: Int) {
		val limit = RADIUS_CHUNKS + EVICT_MARGIN_CHUNKS
		sections.keys.removeIf { key ->
			kotlin.math.abs(SectionPos.x(key) - centerX) > limit || kotlin.math.abs(SectionPos.z(key) - centerZ) > limit
		}
		columns.keys.removeIf { key ->
			kotlin.math.abs(ChunkPos.getX(key) - centerX) > limit || kotlin.math.abs(ChunkPos.getZ(key) - centerZ) > limit
		}
	}

	private class ColumnOffset(val x: Int, val z: Int)

	/** [columns] value for "not captured"; identity hash codes are never negative. */
	private const val NO_COLUMN = -1
	const val RADIUS_CHUNKS = 10
	private const val EVICT_MARGIN_CHUNKS = 6
	private const val SECTION_BUDGET = 12
	private const val MAX_SECTIONS_PER_PASS = 48
	private const val IDLE_SCAN_INTERVAL_TICKS = 4
	private const val EVICT_INTERVAL_TICKS = 200

	private val SPIRAL: List<ColumnOffset> = buildList {
		for (x in -RADIUS_CHUNKS..RADIUS_CHUNKS) {
			for (z in -RADIUS_CHUNKS..RADIUS_CHUNKS) add(ColumnOffset(x, z))
		}
	}.sortedBy { it.x * it.x + it.z * it.z }
}

/**
 * Single-thread view over the published sections; create one per search. Sections it has looked up stay cached in a
 * small direct-mapped table (primitive keys: a boxed Long only per cache miss, not per section change as before). A
 * section evicted from the table and read again may come from a newer capture; section arrays are never changed after
 * they are published, so every read sees a consistent section.
 */
internal class HideonleafSnapshotView(
	private val sections: Map<Long, ShortArray>,
	private val emptySection: ShortArray,
	private val minY: Int,
	private val maxY: Int,
) : WarpCells {
	private var lastKey = Long.MIN_VALUE
	private var lastSection: ShortArray? = null
	private val cacheKeys = LongArray(CACHE_SIZE)
	private val cacheSections = arrayOfNulls<ShortArray>(CACHE_SIZE)

	override fun info(x: Int, y: Int, z: Int): WarpBlockInfo {
		if (y < minY) return WarpBlocks.UNKNOWN_INFO
		if (y >= maxY) return WarpBlocks.info(0)
		val key = SectionPos.asLong(x shr 4, y shr 4, z shr 4)
		val section = if (key == lastKey) lastSection!! else lookup(key)
		if (section === MISSING) return WarpBlocks.UNKNOWN_INFO
		if (section === emptySection) return WarpBlocks.info(0)
		return WarpBlocks.info(section[((y and 15) shl 8) or ((z and 15) shl 4) or (x and 15)].toInt())
	}

	private fun lookup(key: Long): ShortArray {
		val slot = (HashCommon.mix(key) and CACHE_MASK).toInt()
		val cached = cacheSections[slot]
		val section = if (cached != null && cacheKeys[slot] == key) {
			cached
		} else {
			val found = sections[key] ?: MISSING
			cacheKeys[slot] = key
			cacheSections[slot] = found
			found
		}
		lastKey = key
		lastSection = section
		return section
	}

	private companion object {
		const val CACHE_SIZE = 512
		const val CACHE_MASK = (CACHE_SIZE - 1).toLong()

		/** Marks a section that is not captured (unknown), distinct from the shared empty (all-air) section. */
		val MISSING = ShortArray(0)
	}
}
