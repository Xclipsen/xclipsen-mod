package de.xclipsen.ircbridge

import com.google.gson.Gson
import net.fabricmc.loader.api.FabricLoader
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.LocalDate
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * One background writer for the mining recorders (Mining Spread, Pickobulus): appends JSON lines to daily logs and
 * replaces model files atomically, so recording never touches the disk on the client thread.
 */
object MiningDataWriter {
	private val LOGGER = LoggerFactory.getLogger("XclipsenMiningData")
	private val GSON = Gson()
	private val writer: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
		Thread(runnable, "xclipsen-mining-data-writer").apply { isDaemon = true }
	}
	private val pendingWrites = AtomicInteger()

	@Volatile
	var droppedWrites = 0
		private set

	fun directory(name: String): Path = FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve(name)

	fun pendingWrites(): Int = pendingWrites.get()

	/** Appends one record to `<directory>/<prefix>-<date>.jsonl`; drops it when the queue is full instead of blocking. */
	fun appendLine(directory: Path, prefix: String, record: Map<String, Any?>) {
		if (pendingWrites.get() >= MAX_PENDING_WRITES) {
			droppedWrites++
			return
		}
		val json = GSON.toJson(record) + "\n"
		val file = directory.resolve("$prefix-${LocalDate.now()}.jsonl")
		pendingWrites.incrementAndGet()
		writer.execute {
			try {
				Files.createDirectories(directory)
				Files.writeString(file, json, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
			} catch (exception: Exception) {
				LOGGER.warn("Could not append a mining record to {}", file.fileName, exception)
			} finally {
				pendingWrites.decrementAndGet()
			}
		}
	}

	fun writeJson(target: Path, value: Any) {
		val json = GSON.toJson(value)
		writer.execute {
			try {
				Files.createDirectories(target.parent)
				val temporary = target.resolveSibling(".${target.fileName}.tmp")
				Files.writeString(temporary, json, StandardCharsets.UTF_8)
				Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
			} catch (exception: Exception) {
				LOGGER.warn("Could not save {}", target.fileName, exception)
			}
		}
	}

	/** Reads [source] on the writer thread and hands the text (or null when missing or unreadable) back on the client thread. */
	fun readText(source: Path, onLoaded: (String?) -> Unit) {
		writer.execute {
			val text = runCatching { if (Files.exists(source)) Files.readString(source, StandardCharsets.UTF_8) else null }
				.onFailure { LOGGER.warn("Could not read {}", source.fileName, it) }
				.getOrNull()
			net.minecraft.client.Minecraft.getInstance().execute { onLoaded(text) }
		}
	}

	/** Runs [task] on the writer thread, after any queued writes, and hands the result (null on failure) to the client thread. */
	fun <T : Any> compute(task: () -> T, onDone: (T?) -> Unit) {
		writer.execute {
			val result = runCatching(task).onFailure { LOGGER.warn("Background mining data task failed", it) }.getOrNull()
			net.minecraft.client.Minecraft.getInstance().execute { onDone(result) }
		}
	}

	/** Every line of the `<prefix>-*.jsonl` logs in [directory], oldest file first; only call on the writer thread. */
	fun readLinesBlocking(directory: Path, prefix: String, limit: Int): List<String> {
		if (!Files.isDirectory(directory)) return emptyList()
		val files = Files.list(directory).use { stream ->
			stream.filter { it.fileName.toString().startsWith("$prefix-") && it.fileName.toString().endsWith(".jsonl") }.sorted().toList()
		}
		val lines = ArrayList<String>()
		for (file in files) {
			Files.newBufferedReader(file, StandardCharsets.UTF_8).useLines { sequence ->
				sequence.filter(String::isNotBlank).take(limit - lines.size).forEach(lines::add)
			}
			if (lines.size >= limit) break
		}
		return lines
	}

	private const val MAX_PENDING_WRITES = 256
}
