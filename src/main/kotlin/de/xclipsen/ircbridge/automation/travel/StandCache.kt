package de.xclipsen.ircbridge.automation.travel

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ChunkPos
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * What the plans of the walk know of the chunks ([ChunkStands]) and of the climbs and leaps in them, kept from one plan to the next: a chunk
 * is looked up once and again when one of its blocks changed. That takes a few milliseconds each, too many for a plan the feet wait for, so
 * it is done ahead, a few chunks at a time ([warm]), and a plan that comes before it is through goes without them as long as that is
 * quicker ([source]). All of it on the planner's thread; [isBehind] and the changes come from the client's.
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

	/** Nothing is left to look up around chunk [column], [row] for [body]. */
	private class Ready(val column: Int, val row: Int, val body: WalkPhysics)

	@Volatile
	private var entries = Long2ObjectOpenHashMap<Entry>()
	private val changed: MutableSet<Long> = ConcurrentHashMap.newKeySet()

	/** Nobody asked for a map since the last [clear]: changes need not be noted. */
	@Volatile
	private var isIdle = true

	@Volatile
	private var ready: Ready? = null

	/** Chunks read, and looked through for climbs and leaps, so far. */
	var reads = 0
		private set
	var finds = 0
		private set

	/** The chunks of [world] as they are kept, for a body with [physics]. */
	private class View(val world: ChunkCells, val physics: WalkPhysics) {
		val kept = arrayOfNulls<Entry>(world.size)
		val stands = arrayOfNulls<ChunkStands>(world.size)
		val map = StandMap(world, physics, world.chunkX(0), world.chunkZ(0), world.width, stands) { index, make -> moves(index, make) }

		init {
			val known = entries
			changed.toList().forEach {
				changed.remove(it)
				known.get(it)?.chunk?.clear()
			}
			for (index in stands.indices) {
				if (world.chunk(index) != null) known.get(key(index))?.let { keep(index, it) }
			}
		}

		private fun key(index: Int): Long = ChunkPos.pack(world.chunkX(index), world.chunkZ(index))

		private fun keep(index: Int, entry: Entry) {
			kept[index] = entry
			stands[index] = entry.stands
		}

		/** The chunk at [index] is another one than was read: until it is, its old places stand for it. */
		fun isUnread(index: Int): Boolean = world.chunk(index)?.let { kept[index]?.chunk?.get() !== it } == true

		/** Most blocks that change are none a body stands on or under: then all that hangs on what was read before stays. */
		fun read(index: Int) {
			reads++
			val chunk = checkNotNull(world.chunk(index))
			val stands = world.stands(index)
			val old = entries.get(key(index))?.takeIf { it.stands.sameAs(stands) }
			val entry = old?.also { it.chunk = WeakReference(chunk) } ?: Entry(chunk, stands).also { entries.put(key(index), it) }
			keep(index, entry)
		}

		private fun around(index: Int): Array<ChunkStands?> = Array(AROUND * AROUND) {
			val column = index % world.width + it % AROUND - AROUND / 2
			if (column in 0 until world.width) stands.getOrNull((index / world.width + it / AROUND - AROUND / 2) * world.width + column) else null
		}

		/** The climbs and leaps in the chunk at [index] are not known, by the chunks that were read. */
		fun isUnfound(index: Int): Boolean {
			val entry = kept[index] ?: return false
			return entry.moves == null || entry.body?.sameAs(physics) != true || around(index).let { now -> now.indices.any { now[it] !== entry.around[it] } }
		}

		private fun moves(index: Int, make: () -> StandMap.ChunkMoves): StandMap.ChunkMoves {
			val entry = checkNotNull(kept[index])
			if (!isUnfound(index)) return checkNotNull(entry.moves)
			finds++
			return make().also {
				entry.moves = it
				entry.body = physics
				entry.around = around(index)
			}
		}

		/** Forgets the chunks that are far away by now. */
		fun tidy() {
			if (entries.size <= kept.count { it != null }) return
			entries = Long2ObjectOpenHashMap<Entry>().also { for (index in kept.indices) kept[index]?.let { entry -> it.put(key(index), entry) } }
		}
	}

	/** The map of [world] for a plan of a body with [physics]. */
	fun source(world: ChunkCells, physics: WalkPhysics): StandSource {
		isIdle = false
		val view by lazy(LazyThreadSafetyMode.NONE) { View(world, physics) }
		return StandSource({ view.stands.indices.sumOf { if (view.isUnread(it)) READ_CELLS + FIND_CELLS else if (view.isUnfound(it)) FIND_CELLS else 0 } }) {
			for (index in view.stands.indices) if (view.isUnread(index)) view.read(index)
			view.tidy()
			view.map
		}
	}

	/** Looks up the next [WARM_CHUNKS] chunks of [world] around the player that a plan would have to look up. */
	fun warm(world: ChunkCells, physics: WalkPhysics) {
		isIdle = false
		val view = View(world, physics)
		var left = WARM_CHUNKS
		for (index in view.stands.indices) if (view.isUnread(index)) {
			if (left-- == 0) return
			view.read(index)
		}
		for (index in view.stands.indices) if (view.isUnfound(index)) {
			if (left-- == 0) return
			view.map.find(index)
		}
		view.tidy()
		if (changed.isEmpty()) ready = Ready(world.chunkX(world.size / 2), world.chunkZ(world.size / 2), physics)
	}

	/** Client thread: there may be something for [warm] to do around chunk [column], [row]. */
	fun isBehind(column: Int, row: Int, physics: WalkPhysics): Boolean = ready?.let { it.column != column || it.row != row || !it.body.sameAs(physics) } ?: true

	/** For `/xclipsen dev path status`: how many chunks are looked up, and whether that is all of them. */
	fun statusText(): String = if (isIdle) "none" else "${entries.size}${if (ready == null) " (more to look up)" else ""}"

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
		ready = null
	}

	/** Another world, or none: nothing here is of use there. */
	fun clear() {
		isIdle = true
		ready = null
		entries = Long2ObjectOpenHashMap()
		changed.clear()
	}

	/** Leaps end up to two chunks away: so many in a row matter for them. */
	private const val AROUND = 5
	/** Lava so many blocks beside a place still counts for it. */
	private const val BESIDE = 2

	/** How long a chunk takes to read, and to look through for climbs and leaps, in cells a search settles meanwhile. */
	const val READ_CELLS = 200
	const val FIND_CELLS = 150
	/** So many chunks take about as long as a plan may be late without anybody seeing it. */
	private const val WARM_CHUNKS = 12
}
