package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.LoadedChunks
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongSet
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import org.slf4j.LoggerFactory
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Runs the searches of every [Traveler] on a thread of its own, so that they cost the client no time and a new way is there
 * within a tick or two while the feet go on. The traveler asks its [Job] every tick; there are no callbacks into the game.
 */
internal object TravelPlanner {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/travel")

	/** A piece of [work] with a search in it, done on the planner's thread. */
	class Job<T : Any>(private val work: Job<T>.() -> T) : Runnable {
		@Volatile
		var isCancelled = false
			private set

		/** What came of it once it is done; the client thread may read it from then on. */
		@Volatile
		var result: T? = null
			private set

		/** It failed [TRIES] times, or the planner has shut down: there will be no [result]. */
		@Volatile
		var failed = false
			private set

		/** How long it took. */
		@Volatile
		var millis = 0.0
			private set

		val isDone: Boolean get() = result != null || failed

		fun cancel() {
			isCancelled = true
		}

		/** To be called over and over by longer work beside a [search]: ends it once nobody wants it any more. */
		fun pause() {
			if (isCancelled) throw CancellationException()
		}

		/** Runs [search] to its end, for [work], or until it has come so far that [isEnough]. */
		fun search(search: WalkSearch, isEnough: ((WalkSearch) -> Boolean)? = null): WalkSearch {
			search.pause = { if (isCancelled) throw CancellationException() }
			while (search.run(if (isEnough == null) SLICE else SHORT_SLICE) == WalkSearch.Status.RUNNING) {
				if (isCancelled) throw CancellationException()
				if (isEnough?.invoke(search) == true) break
			}
			return search
		}

		override fun run() {
			val began = System.nanoTime()
			repeat(TRIES) {
				if (isCancelled) return
				try {
					val done = work()
					millis = (System.nanoTime() - began) / 1.0E6
					result = done
					return
				} catch (_: CancellationException) {
					return
				} catch (error: Throwable) {
					// A chunk section can change its palette while it is read ([ChunkCells]); the next try reads it whole.
					LOGGER.warn("A travel search failed", error)
				}
			}
			failed = true
		}

		internal fun reject() {
			failed = true
		}
	}

	private val executor = ThreadPoolExecutor(
		1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(QUEUE),
		{ runnable -> Thread(runnable, "xclipsen-travel-planner").apply { isDaemon = true } },
	)

	/** The last job when nobody waits for it. */
	private var extra: Job<*>? = null

	/** On the client thread. An [isExtra] job only makes better what is there already: the next one cancels it. */
	fun <T : Any> submit(isExtra: Boolean = false, work: Job<T>.() -> T): Job<T> {
		val job = Job(work)
		extra?.cancel()
		extra = job.takeIf { isExtra }
		try {
			executor.execute(job)
		} catch (_: RejectedExecutionException) {
			job.reject()
		}
		return job
	}

	fun shutdown() {
		executor.shutdownNow()
		IslandMemory.shutdown()
		StandCache.shutdown()
	}

	private const val SLICE = 2_000
	private const val SHORT_SLICE = 250
	private const val TRIES = 3
	private const val QUEUE = 8
}

/**
 * The chunks around the player as the client has them, to be read on the planner's thread ([TravelPlanner]). Taken on the
 * client thread ([around]), which only collects the chunks: nothing is copied, and a block that changes meanwhile is read
 * as it is then. That is enough for a plan, because the walk checks every step against the live world.
 */
internal class ChunkCells private constructor(
	private val fromX: Int,
	private val fromZ: Int,
	private val chunks: Array<LevelChunk?>,
	private val minY: Int,
	private val maxY: Int,
) : WarpCells, PadBlocks {
	/** Per chunk: null until somebody asks ([mayHaveLava]). */
	private val lava = arrayOfNulls<Boolean>(SIZE * SIZE)

	override fun info(x: Int, y: Int, z: Int): WarpBlockInfo = when {
		y < minY -> WarpBlocks.UNKNOWN_INFO
		y > maxY -> WarpBlocks.info(0)
		else -> {
			val chunk = chunk(x shr 4, z shr 4)
			when {
				chunk != null -> classOf(chunk.getSection((y - minY) shr 4).getBlockState(x and 15, y and 15, z and 15))
				missing((x shr 4) - fromX, (z shr 4) - fromZ) -> WarpBlocks.info(0)
				else -> WarpBlocks.UNKNOWN_INFO
			}
		}
	}

	/** None in a chunk that is not loaded: there will not be one here. */
	override fun inSection(x: Int, y: Int, z: Int): LongArray = PadBlocks.read(chunk(x, z), x, y, z)

	/** By the lists of blocks the chunk's sections were sent with. */
	override fun mayHaveLava(chunkX: Int, chunkZ: Int): Boolean {
		val chunk = chunk(chunkX, chunkZ) ?: return false
		val index = (chunkZ - fromZ) * SIZE + chunkX - fromX
		return lava[index] ?: chunk.sections.any { section -> section.maybeHas { it.fluidState.`is`(FluidTags.LAVA) } }.also { lava[index] = it }
	}

	private fun chunk(x: Int, z: Int): LevelChunk? {
		val column = x - fromX
		val row = z - fromZ
		return if (column in 0 until SIZE && row in 0 until SIZE) chunks[row * SIZE + column] else null
	}

	/** Adds the chunks that are known, loaded or not there at all, to [seen] (`ChunkPos.pack`). */
	fun addKnown(seen: LongSet) {
		for (index in chunks.indices) {
			if (chunks[index] != null || missing(index % SIZE, index / SIZE)) seen.add(ChunkPos.pack(fromX + index % SIZE, fromZ + index / SIZE))
		}
	}

	/** The chunks by row, for [StandCache]. */
	val size: Int get() = chunks.size
	val width: Int get() = SIZE

	fun chunkX(index: Int): Int = fromX + index % SIZE

	fun chunkZ(index: Int): Int = fromZ + index / SIZE

	/** The loaded chunk at [index], or null. */
	fun chunk(index: Int): LevelChunk? = chunks[index]

	/** For [stands], one for each thread. */
	fun near(): NearCells = NearCells(this, minY, maxY)

	/** The places of the loaded chunk at [index], read between its lowest and its highest block, which are laid out in [near] first: section by section that is quicker. */
	fun stands(index: Int, near: NearCells): ChunkStands {
		val sections = checkNotNull(chunks[index]).sections
		val lowest = sections.indexOfFirst { !it.hasOnlyAir() }.coerceAtLeast(0)
		val highest = sections.indexOfLast { !it.hasOnlyAir() }
		val x = chunkX(index) shl 4
		val z = chunkZ(index) shl 4
		near.moveTo(chunkX(index), chunkZ(index))
		for (level in lowest..highest) {
			val section = sections[level]
			val isAir = section.hasOnlyAir()
			var last: BlockState? = null
			var info = WarpBlocks.info(0)
			for (y in 0..15) for (dz in 0..15) for (dx in 0..15) {
				if (!isAir) section.getBlockState(dx, y, dz).let { if (it !== last) info = classOf(it).also { _ -> last = it } }
				near.put(x + dx, minY + level * 16 + y, z + dz, info)
			}
		}
		return ChunkStands.read(near, chunkX(index), chunkZ(index), minY + lowest * 16, minY + highest * 16 + 17)
	}

	/** The chunk is not loaded, but so close that it would be if there were one. */
	private fun missing(column: Int, row: Int): Boolean = maxOf(abs(column - RADIUS), abs(row - RADIUS)) <= NO_WORLD_CHUNKS

	companion object {
		/** Chunks in every direction: more than Hypixel sends. */
		private const val RADIUS = 16
		private const val SIZE = 2 * RADIUS + 1
		/** A chunk this close that is not loaded will not be: there is nothing there, and no way goes on in it. */
		private const val NO_WORLD_CHUNKS = 3

		/** [WarpBlocks.classify] by state, for the threads of the plans ([WarpBlocks.info] keeps its table for the client's). */
		private val classes = ConcurrentHashMap<BlockState, WarpBlockInfo>()

		private fun classOf(state: BlockState): WarpBlockInfo =
			if (state.isAir) WarpBlocks.info(0) else classes.getOrPut(state) { WarpBlocks.classify(state) }

		/** Client thread: the loaded chunks around the block column ([x], [z]). */
		fun around(level: ClientLevel, x: Int, z: Int): ChunkCells {
			val fromX = (x shr 4) - RADIUS
			val fromZ = (z shr 4) - RADIUS
			val chunks = Array(SIZE * SIZE) { LoadedChunks.get(level, fromX + it % SIZE, fromZ + it / SIZE) }
			return ChunkCells(fromX, fromZ, chunks, level.minY, level.maxY)
		}
	}
}
