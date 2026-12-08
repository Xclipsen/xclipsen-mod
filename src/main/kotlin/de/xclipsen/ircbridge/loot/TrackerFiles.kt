package de.xclipsen.ircbridge.loot

import com.google.gson.Gson
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * The small per-account JSON files of the profit trackers (Hideonleaf macro lifetime, loot tallies). Writes are atomic
 * (temporary file, then a move) on one background thread; every save takes a sequence number on the caller's thread
 * and a write older than the last one written to that file is dropped, so a queued periodic save can never overwrite
 * the synchronous save of a shutdown or account change. Unreadable files are kept as `<name>.broken`.
 */
internal object TrackerFiles {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_tracker_files")
	private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
		Thread(runnable, "xclipsen-tracker-save").apply { isDaemon = true }
	}
	private val sequence = AtomicLong()
	/** File → sequence of its last write (guarded by itself). */
	private val written = HashMap<Path, Long>()

	/** Writes [json] to [path] on the save thread, or right here with [sync] (shutdown, account change). */
	fun save(path: Path, json: String, sync: Boolean = false) {
		val ticket = sequence.incrementAndGet()
		val write = Runnable { write(path, json, ticket) }
		if (sync) {
			write.run()
			return
		}
		try {
			executor.execute(write)
		} catch (_: RejectedExecutionException) {
			write.run()
		}
	}

	/** The file read as [type]; null when missing, empty or unreadable (then a `.broken` copy is kept). */
	fun <T> load(path: Path, gson: Gson, type: Class<T>, what: String): T? {
		if (!Files.isRegularFile(path)) return null
		return try {
			Files.newBufferedReader(path).use { gson.fromJson(it, type) }
		} catch (exception: Exception) {
			LOGGER.warn("{} in {} is unreadable; starting from zero and keeping a .broken copy", what, path, exception)
			try {
				Files.copy(path, path.resolveSibling("${path.fileName}.broken"), StandardCopyOption.REPLACE_EXISTING)
			} catch (_: IOException) {
			}
			null
		}
	}

	/** Finishes queued writes (client shutdown); later saves are written synchronously. */
	fun shutdown() {
		executor.shutdown()
		try {
			executor.awaitTermination(2, TimeUnit.SECONDS)
		} catch (_: InterruptedException) {
			Thread.currentThread().interrupt()
		}
	}

	private fun write(path: Path, json: String, ticket: Long) {
		synchronized(written) {
			if (ticket <= (written[path] ?: 0L)) return
			try {
				Files.createDirectories(path.parent)
				val temporary = path.resolveSibling("${path.fileName}.tmp")
				Files.writeString(temporary, json)
				try {
					Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
				} catch (_: AtomicMoveNotSupportedException) {
					Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
				}
				written[path] = ticket
			} catch (exception: IOException) {
				LOGGER.warn("Failed to save {}", path, exception)
			}
		}
	}
}
