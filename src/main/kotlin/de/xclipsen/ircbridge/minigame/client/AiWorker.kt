package de.xclipsen.ircbridge.minigame.client

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Runs computer moves off the client thread. [submit] returns false when the task was not accepted. */
fun interface AiTaskRunner {
	fun submit(task: Runnable): Boolean
}

/**
 * The single daemon thread `xclipsen-minigame-ai` with a small bounded queue. Only one local match exists at a
 * time, so a full queue means stale work piled up; callers then fall back to an instant random move.
 */
class AiWorker(queueCapacity: Int = 4) : AiTaskRunner {
	private val executor = ThreadPoolExecutor(
		1,
		1,
		0L,
		TimeUnit.MILLISECONDS,
		ArrayBlockingQueue(queueCapacity),
		{ runnable -> Thread(runnable, THREAD_NAME).apply { isDaemon = true } },
		ThreadPoolExecutor.AbortPolicy(),
	)

	override fun submit(task: Runnable): Boolean = try {
		executor.execute(task)
		true
	} catch (_: RejectedExecutionException) {
		false
	}

	/** Drops queued work and interrupts a running search or thinking delay. */
	fun shutdown() {
		executor.shutdownNow()
	}

	val queuedTasks: Int get() = executor.queue.size

	companion object {
		const val THREAD_NAME = "xclipsen-minigame-ai"
	}
}
