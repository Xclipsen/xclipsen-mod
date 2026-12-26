package de.xclipsen.ircbridge.automation.travel

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ChunkPos
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * What the plans of the walk know of the chunks ([ChunkStands]) and of the climbs and leaps in them, kept from one plan to the next: a chunk
 * is read once and again when one of its blocks changed. Used on the planner's thread; [blockChanged] comes from the client's.
 */
internal object StandCache {
	private class Entry(chunk: Any, val stands: ChunkStands) {
		/** What [stands] was read from; empty once a block of it changed. */
		var chunk = WeakReference(chunk)
		/** The climbs and leaps of [body], found with these chunks [around]. */
		var moves: StandMap.ChunkMoves? = null
		var body: WalkPhysics? = null
		var around: Array<ChunkStands?> = emptyArray()
	}

	@Volatile
	private var entries = Long2ObjectOpenHashMap<Entry>()
	private val changed: MutableSet<Long> = ConcurrentHashMap.newKeySet()

	/** Nobody asked for a map since the last [clear]: changes need not be noted. */
	@Volatile
	private var isIdle = true

	/** Chunks read, for the walks' clock and the tests. */
	var reads = 0
		private set

	/** The chunks of [world] for a body with [physics]. */
	fun map(world: ChunkCells, physics: WalkPhysics): StandMap {
		isIdle = false
		val before = entries
		changed.toList().forEach {
			changed.remove(it)
			before.get(it)?.chunk?.clear()
		}
		val known = Long2ObjectOpenHashMap<Entry>()
		val used = arrayOfNulls<Entry>(world.size)
		val stands = Array(world.size) { index ->
			val chunk = world.chunk(index) ?: return@Array null
			val key = ChunkPos.pack(world.chunkX(index), world.chunkZ(index))
			val old = before.get(key)
			val entry = if (old?.chunk?.get() === chunk) old else read(old, chunk, world.stands(index))
			known.put(key, entry)
			used[index] = entry
			entry.stands
		}
		entries = known
		return StandMap(world, physics, world.chunkX(0), world.chunkZ(0), world.width, stands) { index, make ->
			val entry = checkNotNull(used[index])
			val around = Array(AROUND * AROUND) {
				val column = index % world.width + it % AROUND - AROUND / 2
				if (column in 0 until world.width) stands.getOrNull((index / world.width + it / AROUND - AROUND / 2) * world.width + column) else null
			}
			entry.moves?.takeIf { entry.body?.sameAs(physics) == true && around.indices.all { at -> around[at] === entry.around[at] } } ?: make().also {
				entry.moves = it
				entry.body = physics
				entry.around = around
			}
		}
	}

	/** [stands] of [chunk] as they are now: most blocks that change are none a body stands on or under, and then all that hangs on the [old] ones stays. */
	private fun read(old: Entry?, chunk: Any, stands: ChunkStands): Entry {
		reads++
		if (old?.stands?.sameAs(stands) != true) return Entry(chunk, stands)
		old.chunk = WeakReference(chunk)
		return old
	}

	/** Once, when the client starts. */
	fun registerEvents() {
		// A column that is sent again refills the same chunk without changing single blocks; and the borders of those around it were judged without this one.
		ClientChunkEvents.CHUNK_LOAD.register { _, chunk -> changed(chunk.pos.minBlockX - BESIDE, chunk.pos.minBlockZ - BESIDE, chunk.pos.maxBlockX + BESIDE, chunk.pos.maxBlockZ + BESIDE) }
	}

	/** Client thread: the block at [pos] is another one now. What lies beside it is judged by it too. */
	fun blockChanged(pos: BlockPos) = changed(pos.x - BESIDE, pos.z - BESIDE, pos.x + BESIDE, pos.z + BESIDE)

	private fun changed(fromX: Int, fromZ: Int, toX: Int, toZ: Int) {
		if (isIdle) return
		for (x in (fromX shr 4)..(toX shr 4)) for (z in (fromZ shr 4)..(toZ shr 4)) changed.add(ChunkPos.pack(x, z))
	}

	/** Another world, or none: nothing here is of use there. */
	fun clear() {
		isIdle = true
		entries = Long2ObjectOpenHashMap()
		changed.clear()
	}

	/** Leaps end up to two chunks away: so many in a row matter for them. */
	private const val AROUND = 5
	/** Lava so many blocks beside a place still counts for it. */
	private const val BESIDE = 2
}
