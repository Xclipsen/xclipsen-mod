package de.xclipsen.ircbridge

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import org.slf4j.Logger
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Number and time formatting shared by the profit trackers' HUDs and status lines. Pure, so it is unit tested. */
object TrackerFormat {
	/** 412, 36.6K, 5.12M, 1.25B. */
	fun compact(value: Double): String {
		if (!value.isFinite()) return "?"
		val sign = if (value < 0.0) "-" else ""
		val abs = kotlin.math.abs(value)
		return sign + when {
			abs < 999.5 -> String.format(Locale.ROOT, "%.0f", abs)
			abs < 999_950.0 -> String.format(Locale.ROOT, "%.1fK", abs / 1_000.0)
			abs < 999_995_000.0 -> String.format(Locale.ROOT, "%.2fM", abs / 1_000_000.0)
			else -> String.format(Locale.ROOT, "%.2fB", abs / 1_000_000_000.0)
		}
	}

	fun count(value: Long): String = String.format(Locale.ROOT, "%,d", value)

	/** 42s, 18m 42s, 3h 05m. */
	fun duration(ms: Long): String {
		val seconds = ms.coerceAtLeast(0L) / 1000L
		val hours = seconds / 3600L
		val minutes = (seconds % 3600L) / 60L
		return when {
			hours > 0L -> String.format(Locale.ROOT, "%dh %02dm", hours, minutes)
			minutes > 0L -> String.format(Locale.ROOT, "%dm %02ds", minutes, seconds % 60L)
			else -> "${seconds}s"
		}
	}
}

/**
 * One tracker's per-account JSON file: reads it (an unreadable file is kept as `.broken` and treated as missing) and
 * writes it atomically on its own daemon thread, so saving never blocks the client thread. Every save takes a ticket on
 * the caller's thread and a write older than the last one written to that file is dropped, so a queued periodic save can
 * never overwrite the synchronous save of a shutdown or account change.
 */
class TrackerFileStore<T : Any>(
	private val type: Class<T>,
	private val logger: Logger,
	threadName: String,
	private val label: String,
) {
	private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
	private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
		Thread(runnable, threadName).apply { isDaemon = true }
	}
	private val tickets = AtomicLong()
	/** File -> ticket of its last write; guarded by the lock of [write]. */
	private val written = HashMap<Path, Long>()

	fun load(path: Path): T? {
		if (!Files.isRegularFile(path)) return null
		return try {
			Files.newBufferedReader(path).use { gson.fromJson(it, type) }
		} catch (exception: Exception) {
			logger.warn("{} in {} is unreadable; starting from zero and keeping a .broken copy", label, path, exception)
			try {
				Files.copy(path, path.resolveSibling("${path.fileName}.broken"), StandardCopyOption.REPLACE_EXISTING)
			} catch (_: IOException) {
			}
			null
		}
	}

	/** Serializes [value] now (on the caller's thread) and writes it off the client thread, or right here with [sync]. */
	fun save(path: Path, value: T, sync: Boolean = false) {
		val json = gson.toJson(value)
		val ticket = tickets.incrementAndGet()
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

	fun shutdown() {
		executor.shutdown()
		try {
			executor.awaitTermination(2, TimeUnit.SECONDS)
		} catch (_: InterruptedException) {
			Thread.currentThread().interrupt()
		}
	}

	@Synchronized
	private fun write(path: Path, json: String, ticket: Long) {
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
			logger.warn("Failed to save the {} to {}", label, path, exception)
		}
	}
}

/**
 * The profit trackers' HUD text: a title and rows in up to three aligned columns (label, value, extra), plain shadowed
 * text. Build the [Layout] at most every few hundred ms, not per frame: a HUD element keeps it in a [Cache].
 */
object TrackerHud {
	private const val COLUMN_GAP = 6
	private const val TEXT_COLOR = 0xFFFFFFFF.toInt()

	class Row(val label: Component, val value: Component, val extra: Component? = null)

	class Layout(val title: Component, val rows: List<Row>, val valueX: Int, val extraX: Int, val width: Int) {
		/** What [draw] returns, kept after the first frame so drawing allocates nothing. */
		internal var size: Tuple<Float, Float>? = null
	}

	/**
	 * A HUD element's [Layout], made by [build] at most every [refreshMs] (and when the HUD editor's example flag
	 * changes), never per frame.
	 */
	class Cache(private val refreshMs: Long = 250L, private val build: (example: Boolean) -> Layout) {
		private var cached: Layout? = null
		private var cachedExample = false
		private var cachedAtMs = 0L

		/** Draws the layout at the HUD origin and returns its size; rebuilds it first when it is too old. */
		fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
			val now = System.currentTimeMillis()
			val layout = cached?.takeIf { cachedExample == example && now - cachedAtMs < refreshMs }
				?: build(example).also {
					cached = it
					cachedExample = example
					cachedAtMs = now
				}
			return TrackerHud.draw(context, layout)
		}

		/** Rebuilds the layout on the next draw (e.g. after a reset). */
		fun invalidate() {
			cached = null
		}
	}

	fun layout(title: Component, rows: List<Row>): Layout {
		val font = Minecraft.getInstance().font
		val labelWidth = rows.maxOfOrNull { font.width(it.label) } ?: 0
		val valueX = labelWidth + COLUMN_GAP
		val valueWidth = rows.maxOfOrNull { font.width(it.value) } ?: 0
		val extraX = valueX + valueWidth + COLUMN_GAP
		val extraWidth = rows.maxOfOrNull { row -> row.extra?.let(font::width) ?: 0 } ?: 0
		val width = maxOf(font.width(title), if (rows.isEmpty()) 0 else extraX + extraWidth)
		return Layout(title, rows, valueX, extraX, width)
	}

	/** Draws [layout] at the HUD origin and returns its size. */
	fun draw(context: GuiGraphicsExtractor, layout: Layout): Tuple<Float, Float> {
		val font = Minecraft.getInstance().font
		val lineHeight = font.lineHeight + 1
		context.text(font, layout.title, 0, 0, TEXT_COLOR, true)
		var y = lineHeight + 2
		val rows = layout.rows
		for (index in rows.indices) {
			val row = rows[index]
			context.text(font, row.label, 0, y, TEXT_COLOR, true)
			context.text(font, row.value, layout.valueX, y, TEXT_COLOR, true)
			row.extra?.let { context.text(font, it, layout.extraX, y, TEXT_COLOR, true) }
			y += lineHeight
		}
		return layout.size ?: (layout.width.toFloat() to (y - 1).toFloat()).also { layout.size = it }
	}

	fun text(value: String, color: ChatFormatting): MutableComponent = Component.literal(value).withStyle(color)

	fun label(name: String): MutableComponent = text(name, ChatFormatting.GRAY)

	/** "36.6K/h" in [color], or a dark gray "-/h" while there is no rate yet (e.g. the first minute of bot time). */
	fun rate(perHour: Double?, color: ChatFormatting): MutableComponent {
		perHour ?: return text("-/h", ChatFormatting.DARK_GRAY)
		return text(TrackerFormat.compact(perHour), color).append(text("/h", ChatFormatting.GRAY))
	}

	/** The title of a bot's tracker HUD: a bold gold [name], then "● Running" or "■ Stopped". */
	fun title(name: String, running: Boolean): Component =
		// Siblings inherit their parent's style, so the bold title is a sibling of an empty root, not the parent.
		Component.empty()
			.append(text(name, ChatFormatting.GOLD).withStyle(ChatFormatting.BOLD))
			.append(text("  ", ChatFormatting.WHITE))
			.append(if (running) text("● Running", ChatFormatting.GREEN) else text("■ Stopped", ChatFormatting.RED))
}
