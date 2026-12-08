package de.xclipsen.ircbridge.loot

import de.xclipsen.ircbridge.Tuple
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent

/**
 * The layout of the profit HUDs: a title, then plain shadowed text in three aligned columns (label, value, extra), no
 * background. The layout is rebuilt at most every [refreshMs] (and when the editor's example flag changes), never per
 * frame, and a frame draws it without allocations. Used by the Hideonleaf macro HUD and the loot HUDs ([LootHud]).
 */
class ProfitHudTable(private val refreshMs: Long = 250L) {
	class Row(val label: Component, val value: Component, val extra: Component?)

	class Content(val title: Component, val rows: List<Row>)

	private class Layout(val content: Content, val valueX: Int, val extraX: Int, val size: Tuple<Float, Float>)

	private var cached: Layout? = null
	private var cachedExample = false
	private var cachedAtMs = 0L

	/** Draws the table at the HUD element's origin and returns its size; [build] runs only when the cache is old. */
	fun draw(context: GuiGraphicsExtractor, example: Boolean, build: (example: Boolean) -> Content): Tuple<Float, Float> {
		val font = Minecraft.getInstance().font
		val now = System.currentTimeMillis()
		val layout = cached?.takeIf { cachedExample == example && now - cachedAtMs < refreshMs }
			?: layout(font, build(example)).also {
				cached = it
				cachedExample = example
				cachedAtMs = now
			}
		val lineHeight = font.lineHeight + 1
		context.text(font, layout.content.title, 0, 0, TEXT_COLOR, true)
		var y = lineHeight + 2
		val rows = layout.content.rows
		for (i in rows.indices) {
			val row = rows[i]
			context.text(font, row.label, 0, y, TEXT_COLOR, true)
			context.text(font, row.value, layout.valueX, y, TEXT_COLOR, true)
			val extra = row.extra
			if (extra != null) context.text(font, extra, layout.extraX, y, TEXT_COLOR, true)
			y += lineHeight
		}
		return layout.size
	}

	/** Forces a rebuild on the next draw (e.g. after a reset). */
	fun invalidate() {
		cached = null
	}

	private fun layout(font: Font, content: Content): Layout {
		val rows = content.rows
		val labelWidth = rows.maxOfOrNull { font.width(it.label) } ?: 0
		val valueX = labelWidth + COLUMN_GAP
		val valueWidth = rows.maxOfOrNull { font.width(it.value) } ?: 0
		val extraX = valueX + valueWidth + COLUMN_GAP
		val extraWidth = rows.maxOfOrNull { row -> row.extra?.let(font::width) ?: 0 } ?: 0
		val width = maxOf(font.width(content.title), extraX + extraWidth)
		// The height draw() reaches: the title, a gap of 2, one line per row, minus the last line's spacing.
		val lineHeight = font.lineHeight + 1
		val height = lineHeight + 2 + rows.size * lineHeight - 1
		return Layout(content, valueX, extraX, width.toFloat() to height.toFloat())
	}

	companion object {
		private const val COLUMN_GAP = 6
		private const val TEXT_COLOR = 0xFFFFFFFF.toInt()

		fun text(value: String, color: ChatFormatting): MutableComponent = Component.literal(value).withStyle(color)

		fun label(name: String): MutableComponent = text(name, ChatFormatting.GRAY)

		/** "36.6K/h" in [color], or a gray "-/h" during the first minute. */
		fun rate(perHour: Double?, color: ChatFormatting): MutableComponent {
			perHour ?: return text("-/h", ChatFormatting.DARK_GRAY)
			return text(ProfitMath.compact(perHour), color).append(text("/h", ChatFormatting.GRAY))
		}

		/** A bold gold [name], then "● Running" or "■ Stopped". */
		fun title(name: String, running: Boolean): Component =
			// Siblings inherit their parent's style, so the bold title is a sibling of an empty root, not the parent.
			Component.empty()
				.append(text(name, ChatFormatting.GOLD).withStyle(ChatFormatting.BOLD))
				.append(text("  ", ChatFormatting.WHITE))
				.append(if (running) text("● Running", ChatFormatting.GREEN) else text("■ Stopped", ChatFormatting.RED))
	}
}
