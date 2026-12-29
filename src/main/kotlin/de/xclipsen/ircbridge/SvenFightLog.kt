package de.xclipsen.ircbridge

import net.fabricmc.loader.api.FabricLoader
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The Sven Solver's optional fight log: one text file per fight under `config/Xclipsen/sven-log/`, only on this computer,
 * so a wrong mark can be looked into afterwards. Called on the client thread; files are written in the background.
 */
internal object SvenFightLog {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod_core")
	private const val MAX_FILES = 20
	private const val MAX_CHARS = 8_000_000
	private const val FLUSH_CHARS = 32_000
	private val FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)

	private val directory: Path by lazy { FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve("sven-log") }
	private val writer = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(16), { runnable ->
		Thread(runnable, "xclipsen-sven-log").apply { isDaemon = true }
	}, ThreadPoolExecutor.AbortPolicy())

	private val buffer = StringBuilder()
	private var file: Path? = null
	private var written = 0
	private var tick = 0L

	val active: Boolean
		get() = file != null

	fun start(tier: Int) {
		if (active) return
		file = directory.resolve("sven-${LocalDateTime.now().format(FILE_TIME)}-t$tier.log")
		buffer.setLength(0)
		written = 0
		tick = 0
		line("FIGHT tier=$tier")
	}

	fun nextTick() {
		tick++
	}

	fun line(text: String) {
		if (!active || written + buffer.length >= MAX_CHARS) return
		buffer.append(tick).append(' ').append(text).append('\n')
		if (buffer.length >= FLUSH_CHARS) flush()
	}

	fun stop(reason: String) {
		if (!active) return
		line("END $reason")
		flush()
		file = null
	}

	/** The game closes: gives the last lines a moment to reach the disk. */
	fun shutdown() {
		writer.shutdown()
		writer.awaitTermination(1, TimeUnit.SECONDS)
	}

	private fun flush() {
		val target = file ?: return
		if (buffer.isEmpty()) return
		val text = buffer.toString()
		written += text.length
		buffer.setLength(0)
		try {
			writer.execute { write(target, text) }
		} catch (_: RejectedExecutionException) {
			LOGGER.debug("Sven fight log: writer is busy, dropped {} characters", text.length)
		}
	}

	private fun write(target: Path, text: String) {
		runCatching {
			Files.createDirectories(target.parent)
			val isNew = !Files.exists(target)
			Files.writeString(target, text, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
			if (isNew) removeOldFiles(target.parent)
		}.onFailure { LOGGER.warn("Could not write the Sven fight log", it) }
	}

	private fun removeOldFiles(directory: Path) {
		val logs = Files.list(directory).use { files ->
			files.filter { it.fileName.toString().let { name -> name.startsWith("sven-") && name.endsWith(".log") } }.sorted().toList()
		}
		logs.dropLast(MAX_FILES).forEach(Files::deleteIfExists)
	}
}
