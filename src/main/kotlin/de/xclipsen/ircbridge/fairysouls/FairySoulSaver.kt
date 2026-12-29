package de.xclipsen.ircbridge.fairysouls

import org.slf4j.LoggerFactory
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicReference

/**
 * Puts the found souls on the disk with [write], usually on [executor]. Always the newest state: an older one that still waits
 * is never written after it. One that could not be written waits for the next try.
 */
internal class FairySoulSaver(private val executor: Executor, private val write: (UUID, Map<String, FairySoulProfile>) -> Unit) {
	private class State(val account: UUID, val progress: Map<String, FairySoulProfile>)

	private val waiting = AtomicReference<State?>()

	/** Writes [progress] as it is now, in the background. */
	fun save(account: UUID, progress: Map<String, FairySoulProfile>) {
		if (waiting.get()?.let { it.account != account } == true) flush()
		waiting.set(State(account, FairySoulProfile.copyAll(progress)))
		retry()
	}

	/** Tries again, in the background, to write what still waits. */
	fun retry() {
		if (waiting.get() == null) return
		try {
			executor.execute { flush() }
		} catch (_: RejectedExecutionException) {
			// Busy or closed: it goes on waiting.
		}
	}

	/** Writes what still waits before it returns; false when that failed. */
	@Synchronized
	fun flush(): Boolean {
		val state = waiting.getAndSet(null) ?: return true
		return try {
			write(state.account, state.progress)
			true
		} catch (exception: Exception) {
			// A newer state that came meanwhile has it all.
			waiting.compareAndSet(null, state)
			LOGGER.error("Failed to save the found Fairy Souls", exception)
			false
		}
	}

	private companion object {
		val LOGGER = LoggerFactory.getLogger("xclipsen_mod/fairysouls")
	}
}
