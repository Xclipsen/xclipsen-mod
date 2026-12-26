package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.LoadedChunks
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import org.slf4j.LoggerFactory
import java.util.IdentityHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Runs the searches of every [Traveler] on a thread of its own, so that they cost the client no time and a new way is there
 * within a tick or two while the feet go on. The traveler asks its [Job] every tick; there are no callbacks into the game.
 */
internal object TravelPlanner {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/travel")

	/** A piece of [work] with a search in it, done on the planner's thread. */
	class Job<T : Any>(private val work: Job<T>.() -> T) : Runnable {
		@Volatile
		private var cancelled = false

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
			cancelled = true
		}

		/** Runs [search] to its end, for [work]. */
		fun search(search: WalkSearch): WalkSearch {
			while (search.run(SLICE) == WalkSearch.Status.RUNNING) if (cancelled) throw CancellationException()
			return search
		}

		override fun run() {
			val began = System.nanoTime()
			repeat(TRIES) {
				if (cancelled) return
				try {
					val done = work()
					millis = (System.nanoTime() - began) / 1.0E6
					result = done
					return
				} catch (_: CancellationException) {
					return
				} catch (error: RuntimeException) {
					// A chunk section can change its palette while it is read ([ChunkCells]); the next try reads it whole.
					LOGGER.debug("A travel search failed", error)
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

	fun <T : Any> submit(work: Job<T>.() -> T): Job<T> {
		val job = Job(work)
		try {
			executor.execute(job)
		} catch (_: RejectedExecutionException) {
			job.reject()
		}
		return job
	}

	fun shutdown() {
		executor.shutdownNow()
	}

	private const val SLICE = 2_000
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
) : WarpCells {
	override fun info(x: Int, y: Int, z: Int): WarpBlockInfo = when {
		y < minY -> WarpBlocks.UNKNOWN_INFO
		y > maxY -> WarpBlocks.info(0)
		else -> state(x, y, z)?.let(::classOf) ?: WarpBlocks.UNKNOWN_INFO
	}

	/** Friction of the block at ([x], [y], [z]); that of normal ground where nothing is known. */
	fun friction(x: Int, y: Int, z: Int): Float =
		(if (y in minY..maxY) state(x, y, z)?.block?.friction else null) ?: WalkFollower.NORMAL_FRICTION.toFloat()

	private fun state(x: Int, y: Int, z: Int): BlockState? {
		val column = (x shr 4) - fromX
		val row = (z shr 4) - fromZ
		if (column !in 0 until SIZE || row !in 0 until SIZE) return null
		return chunks[row * SIZE + column]?.getSection((y - minY) shr 4)?.getBlockState(x and 15, y and 15, z and 15)
	}

	companion object {
		/** Chunks in every direction: more than Hypixel sends. */
		private const val RADIUS = 16
		private const val SIZE = 2 * RADIUS + 1

		/** [WarpBlocks.classify] by state, for the planner's thread only ([WarpBlocks.info] keeps its table for the client's). */
		private val classes = IdentityHashMap<BlockState, WarpBlockInfo>()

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
