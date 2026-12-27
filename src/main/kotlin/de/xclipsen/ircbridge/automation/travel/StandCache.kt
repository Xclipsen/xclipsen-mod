package de.xclipsen.ircbridge.automation.travel

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.LevelChunk
import org.slf4j.LoggerFactory
import java.lang.ref.WeakReference
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * What the plans of the walk know of the chunks ([ChunkStands]) and of the climbs and leaps in them, kept from one plan to the next: a chunk
 * is looked up once and again when one of its blocks changed. That takes about two milliseconds each, too many for a plan the feet wait
 * for, so it is done ahead, on threads of its own ([lookUp]), and a plan that comes before it is through goes without them so long ([source]).
 */
internal object StandCache {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/travel")

	/** What was read from a [chunk], and the climbs and leaps in it once they are looked for. */
	private class Entry(chunk: LevelChunk, val stands: ChunkStands, @Volatile var moves: Moves?) {
		val chunk = WeakReference(chunk)
	}

	/** The climbs and leaps of [body], [found] with these chunks [around]. */
	private class Moves(val found: StandMap.ChunkMoves, val body: WalkPhysics, val around: Array<ChunkStands?>)

	/** Nothing is left to look up around chunk [column], [row] for [body]. */
	private class Ready(val column: Int, val row: Int, val body: WalkPhysics)

	private val entries = ConcurrentHashMap<Long, Entry>()
	/** Chunks with a block that is another one since they were read. */
	private val changed: MutableSet<Long> = ConcurrentHashMap.newKeySet()
	/** How many changes there were (client thread). */
	@Volatile
	private var changes = 0

	/** Nobody asked for a map since the last [clear]: changes need not be noted. */
	@Volatile
	private var isIdle = true

	@Volatile
	private var ready: Ready? = null
	@Volatile
	private var looks: Looks? = null
	/** By [System.nanoTime]. */
	@Volatile
	private var restsUntil = Long.MIN_VALUE

	/** What was looked up stays known here until the next [clear], wherever the player goes, with what [IslandMemory] knows from before. */
	@Volatile
	var island = IslandMap()
		private set

	/** Chunks read, and looked through for climbs and leaps, so far. */
	val reads = AtomicInteger()
	val finds = AtomicInteger()

	private val threads = AtomicInteger()
	/** Two threads on a processor with eight: they are through in a few tenths of a second, and the game has the others. */
	private val lookers = (Runtime.getRuntime().availableProcessors() / 4).coerceIn(1, MOST_LOOKERS)
	private val executor = ThreadPoolExecutor(
		lookers, lookers, 10L, TimeUnit.SECONDS, ArrayBlockingQueue(4 * MOST_LOOKERS),
		{ runnable -> Thread(runnable, "xclipsen-travel-looks-${threads.incrementAndGet()}").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 2 } },
	).apply { allowCoreThreadTimeOut(true) }

	/** Chunks are being looked up. */
	val isLooking: Boolean get() = looks?.isDone == false

	private fun key(world: ChunkCells, index: Int): Long = ChunkPos.pack(world.chunkX(index), world.chunkZ(index))

	/** All chunks around the one at [index] are loaded too. */
	private fun isWhole(world: ChunkCells, index: Int): Boolean {
		val column = index % world.width
		val row = index / world.width
		if (column !in 1 until world.width - 1 || row !in 1 until world.size / world.width - 1) return false
		return (-1..1).all { dz -> (-1..1).all { dx -> world.chunk(index + dz * world.width + dx) != null } }
	}

	/** Most blocks that change are none a body stands on or under: then all that hangs on what was read before stays. */
	private fun read(world: ChunkCells, index: Int, near: NearCells, island: IslandMap): Entry {
		val key = key(world, index)
		// What changes from here on is read once more.
		changed.remove(key)
		reads.incrementAndGet()
		val stands = world.stands(index, near)
		val old = entries[key]
		return Entry(checkNotNull(world.chunk(index)), if (old?.stands?.sameAs(stands) == true) old.stands else stands, old?.moves).also {
			entries[key] = it
			island.put(it.stands, cameNew = old == null, isWhole(world, index))
		}
	}

	/** The chunks of [world], a part of [island], as they are kept, for a body with [physics]. One thread. */
	private class View(val world: ChunkCells, val island: IslandMap, val physics: WalkPhysics, val warps: ClimbWarps.Gear? = null) {
		private val kept = arrayOfNulls<Entry>(world.size)
		val stands = arrayOfNulls<ChunkStands>(world.size)
		private val near by lazy(LazyThreadSafetyMode.NONE) { world.near() }
		val map by lazy(LazyThreadSafetyMode.NONE) {
			StandMap(world, physics, world.chunkX(0), world.chunkZ(0), world.width, stands, near, warps = warps) { index, make -> moves(index, make) }
		}

		init {
			for (index in stands.indices) if (world.chunk(index) != null) entries[key(world, index)]?.let { keep(index, it) }
		}

		private fun keep(index: Int, entry: Entry) {
			kept[index] = entry
			stands[index] = entry.stands
		}

		/** The chunk at [index] is another one than was read: until it is, its old places stand for it. */
		fun isUnread(index: Int): Boolean = world.chunk(index)?.let { kept[index]?.chunk?.get() !== it || changed.contains(key(world, index)) } == true

		fun read(index: Int) = keep(index, read(world, index, near, island))

		private fun around(index: Int): Array<ChunkStands?> = Array(AROUND * AROUND) { aroundAt(index, it) }

		private fun aroundAt(index: Int, number: Int): ChunkStands? {
			val column = index % world.width + number % AROUND - AROUND / 2
			return if (column in 0 until world.width) stands.getOrNull((index / world.width + number / AROUND - AROUND / 2) * world.width + column) else null
		}

		/** The climbs and leaps in the chunk at [index] are not known, by the chunks that were read. */
		fun isUnfound(index: Int): Boolean {
			val entry = kept[index] ?: return false
			val moves = entry.moves ?: return true
			return !moves.body.sameAs(physics) || moves.around.indices.any { moves.around[it] !== aroundAt(index, it) }
		}

		private fun moves(index: Int, make: () -> StandMap.ChunkMoves): StandMap.ChunkMoves {
			val entry = checkNotNull(kept[index])
			if (!isUnfound(index)) return checkNotNull(entry.moves).found
			finds.incrementAndGet()
			if (isWhole(world, index)) island.put(world.chunkX(index), world.chunkZ(index), map.laddersFrom(index))
			return make().also { entry.moves = Moves(it, physics, around(index)) }
		}

		/** What is still to be looked up, in cells of a search. */
		fun work(): Int = stands.indices.sumOf { if (isUnread(it)) READ_CELLS + FIND_CELLS else if (isUnfound(it)) FIND_CELLS else 0 }
	}

	/** All of [world] that a plan for a body with [physics] would have to look up, by as many threads as there are: first the chunks, then the climbs and leaps between them. */
	private class Looks(private val world: ChunkCells, private val physics: WalkPhysics) {
		private val began = System.nanoTime()
		private val changesBefore = changes
		/** Not the one of the next world, should that come before all of this one is through. */
		private val island = StandCache.island
		@Volatile
		private var stopped = false
		@Volatile
		var isDone = false
			private set

		fun begin() = step {
			val view = View(world, island, physics)
			share(view.stands.indices.filter(view::isUnread), ::find) {
				val near = world.near();
				{ index -> read(world, index, near, island) }
			}
		}

		private fun find() = step {
			val view = View(world, island, physics)
			share(view.stands.indices.filter(view::isUnfound), ::end) {
				val map = View(world, island, physics).map
				map::find
			}
		}

		private fun end() = step {
			tidy(world)
			restsUntil = System.nanoTime() + RESTS * (System.nanoTime() - began)
			if (!stopped && changed.isEmpty()) {
				ready = Ready(world.chunkX(world.size / 2), world.chunkZ(world.size / 2), physics)
				if (changes != changesBefore) ready = null
			}
			isDone = true
		}

		fun stop() {
			stopped = true
			isDone = true
		}

		/** A look that fails is over as well: as long as one is not, nobody begins another, and every plan goes without the chunks. */
		private inline fun step(work: () -> Unit) {
			try {
				work()
			} catch (error: Throwable) {
				LOGGER.warn("The chunks around were not looked up", error)
				if (!stopped) restsUntil = System.nanoTime() + FAILED_NANOS
				stop()
			}
		}

		/** Every thread takes one of [chunks] after the other for what it gets from [make]; the last one through goes on with [then]. */
		private fun share(chunks: List<Int>, then: () -> Unit, make: () -> (Int) -> Any?) {
			if (chunks.isEmpty()) return then()
			val next = AtomicInteger()
			val left = AtomicInteger(chunks.size)
			val work = Runnable {
				var look: ((Int) -> Any?)? = null
				while (!stopped) {
					val index = chunks.getOrNull(next.getAndIncrement()) ?: break
					try {
						(look ?: make().also { look = it })(index)
					} catch (error: Throwable) {
						// A chunk section can change its palette while it is read ([ChunkCells]): it is read again with the next ones.
						LOGGER.debug("A chunk was not looked up", error)
						changed.add(key(world, index))
					}
					if (left.decrementAndGet() == 0) then()
				}
			}
			try {
				repeat(minOf(lookers, chunks.size)) { executor.execute(work) }
			} catch (_: RejectedExecutionException) {
				stop()
			}
		}
	}

	/** Client thread, every tick while a bot is on: looks up what is new around chunk [column], [row] for a body with [physics], unless somebody is at it. */
	fun lookUp(column: Int, row: Int, physics: WalkPhysics, world: () -> ChunkCells) {
		if (isLooking || System.nanoTime() < restsUntil) return
		if (ready?.let { it.column == column && it.row == row && it.body.sameAs(physics) } == true) return
		isIdle = false
		val looks = Looks(world(), physics)
		this.looks = looks
		try {
			executor.execute(looks::begin)
		} catch (_: RejectedExecutionException) {
			looks.stop()
		}
	}

	/** The map of [world] for a plan of a body with [physics] that goes along ladders with [warps]. */
	fun source(world: ChunkCells, physics: WalkPhysics, warps: ClimbWarps.Gear?): StandSource {
		isIdle = false
		val island = island
		var view: View? = null
		return StandSource(island, { isLooking }, { View(world, island, physics, warps).also { view = it }.work() }) {
			(view ?: View(world, island, physics, warps)).run {
				for (index in stands.indices) if (isUnread(index)) read(index)
				map
			}
		}
	}

	/** Forgets the chunks that are not in [world] any more. A change in one of them does not matter: it is another chunk when it comes back. */
	private fun tidy(world: ChunkCells) {
		val known = HashSet<Long>()
		for (index in 0 until world.size) if (world.chunk(index) != null) known.add(key(world, index))
		entries.keys.removeIf { it !in known }
		changed.removeIf { it !in known }
	}

	/** For `/xclipsen dev path status`: how many chunks are looked up, and whether that is all of them. */
	fun statusText(): String = if (isIdle) "none" else "${entries.size}${if (isLooking) " (at it)" else if (ready == null) " (more to look up)" else ""}"

	/** Once, when the client starts. */
	fun registerEvents() {
		// A column that is sent again refills the same chunk without changing single blocks; and the borders of those around it were judged without this one.
		ClientChunkEvents.CHUNK_LOAD.register { _, chunk -> changed(chunk.pos.minBlockX - BESIDE, chunk.pos.minBlockZ - BESIDE, chunk.pos.maxBlockX + BESIDE, chunk.pos.maxBlockZ + BESIDE) }
	}

	/** Client thread: the block at [pos] is another one now. What lies beside it is judged by it too. */
	fun blockChanged(pos: BlockPos) = changed(pos.x - BESIDE, pos.z - BESIDE, pos.x + BESIDE, pos.z + BESIDE)

	private fun changed(fromX: Int, fromZ: Int, toX: Int, toZ: Int) {
		if (isIdle) return
		// Nobody has looked anything up for long: all of it begins anew when somebody does.
		if (changed.size > MOST_CHANGED) return forget()
		for (x in (fromX shr 4)..(toX shr 4)) for (z in (fromZ shr 4)..(toZ shr 4)) changed.add(ChunkPos.pack(x, z))
		changes++
		ready = null
	}

	/** Another world, or none: nothing here is of use there. */
	fun clear() {
		forget()
		island = IslandMap()
	}

	private fun forget() {
		isIdle = true
		looks?.stop()
		looks = null
		ready = null
		restsUntil = Long.MIN_VALUE
		entries.clear()
		changed.clear()
	}

	/** The client stops. */
	fun shutdown() {
		clear()
		executor.shutdownNow()
	}

	/** Leaps end up to two chunks away: so many in a row matter for them. */
	private const val AROUND = 5
	/** What a place costs ([WalkCells.penalty]) depends on the blocks so far beside it. */
	private const val BESIDE = 1

	/** How long a chunk takes to read, and to look through for climbs and leaps, in cells a search settles meanwhile. */
	const val READ_CELLS = 120
	const val FIND_CELLS = 150
	private const val MOST_LOOKERS = 3
	/** So many times as long as the last look took nobody looks again: they are not to be at it all the time where blocks keep changing. */
	private const val RESTS = 3
	/** And so long after one that failed. */
	private const val FAILED_NANOS = 5_000_000_000L
	private const val MOST_CHANGED = 4_096
}
