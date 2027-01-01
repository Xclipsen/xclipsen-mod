package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.BridgeConfig

/**
 * One positioned row of a [SettingsLayout]: a group caption ([caption]) or a [setting]. A [SoundSetting] takes three
 * rows: its own (the picker) and its volume and pitch sliders. [left] and [top] are relative to the content's corner.
 *
 * The `cached*` fields belong to the renderer: it keeps the last formatted value label there, so a frame only formats
 * when the value changed.
 */
class SettingsRow internal constructor(
	val setting: Setting?,
	val caption: String?,
	val left: Int,
	val top: Int,
	val width: Int,
	val height: Int,
) {
	val right: Int get() = left + width
	val bottom: Int get() = top + height
	val focusable: Boolean get() = setting != null && setting !is NoteSetting && setting !is ParagraphSetting

	var cachedValue: Double = Double.NaN
	var cachedKey: Any? = null
	var cachedStamp: Long = Long.MIN_VALUE
	var cachedText: String = ""
	/** A second text beside [cachedText], e.g. the line below the title of a [SummarySetting]. */
	var cachedDetailKey: Any? = null
	var cachedDetail: String = ""
	/** The widest value label of a slider so far, so its rail does not move while the value changes. */
	var valueWidth: Int = 0
}

/**
 * The layout of one form (a module's or a sub-screen's) at one width: its groups with their captions in one to
 * [MAX_COLUMNS] columns, in reading order from the top of the first column to the bottom of the last. Drawing,
 * hit-testing, keyboard focus and scrolling all read it; the panel rebuilds it only when the form, the width or the
 * [visibilityStamp] change (a value change that shows or hides a row).
 *
 * A list layout ([listRows]) is one column of taller rows with no sound sliders: the settings found by the search.
 */
internal class SettingsLayout private constructor(
	val form: SettingsForm,
	val width: Int,
	val listRows: Boolean,
	val visibilityStamp: Long,
	val rows: List<SettingsRow>,
	val contentHeight: Int,
) {
	/** The rows keyboard focus visits, in order. */
	val focusableRows: List<SettingsRow> = rows.filter { it.focusable }

	fun rowOf(setting: Setting): SettingsRow? = rows.firstOrNull { it.setting === setting }

	/** The row at ([x], [y]) relative to the content's corner, or null for gaps and captions. */
	fun rowAt(x: Int, y: Int): SettingsRow? = rows.firstOrNull { it.focusable && y >= it.top && y < it.bottom && x >= it.left && x < it.right }

	fun matches(form: SettingsForm, width: Int, listRows: Boolean, visibilityStamp: Long): Boolean =
		this.form === form && this.width == width && this.listRows == listRows && this.visibilityStamp == visibilityStamp

	/** Rows that stay together when the form is divided into columns: a group, or one setting of a form with one group. */
	private class Block(val rows: List<Piece>, val gapBefore: Int) {
		val height: Int = rows.sumOf { it.height } + rows.drop(1).sumOf { it.gap }
	}

	private class Piece(val setting: Setting?, val caption: String?, val height: Int, val gap: Int)

	companion object {
		const val CAPTION_HEIGHT = 12
		const val ROW_HEIGHT = 16
		const val ROW_GAP = 1
		const val CAPTION_GAP = 8
		const val NOTE_HEIGHT = 11
		/** A note sits closer to the row it belongs to. */
		const val NOTE_GAP = 0
		const val CHIPS_GAP = 3
		/** One line of a [ParagraphSetting], and the room left and right of it. */
		const val PARAGRAPH_LINE = 10
		const val PARAGRAPH_PAD = 4
		const val LIST_ROW_HEIGHT = 19
		const val LIST_ROW_GAP = 2

		const val MAX_COLUMNS = 3
		const val MIN_COLUMN_WIDTH = 200
		const val COLUMN_GAP = 18
		/** A form with one group is divided between its settings only from this many on; a few stay in one column. */
		const val SPLIT_THRESHOLD = 8

		fun columnsFor(width: Int): Int = ((width + COLUMN_GAP) / (MIN_COLUMN_WIDTH + COLUMN_GAP)).coerceIn(1, MAX_COLUMNS)

		fun build(form: SettingsForm, width: Int, config: BridgeConfig, listRows: Boolean = false): SettingsLayout {
			val stamp = visibilityStamp(form, config)
			if (listRows) return buildList(form, width, config, stamp)
			val columns = columnsFor(width)
			val columnWidth = ((width - COLUMN_GAP * (columns - 1)) / columns).coerceAtLeast(1)
			val groups = form.groups.mapNotNull { group ->
				val visible = group.settings.filter { it.isVisible(config) }
				if (visible.isEmpty()) null else group.label to visible.map { piecesOf(it, columnWidth, config) }
			}
			val rows = ArrayList<SettingsRow>()
			var top = 0
			val blocks: List<Block>
			val single = groups.singleOrNull()
			if (single != null && columns > 1 && single.second.size >= SPLIT_THRESHOLD) {
				// One long group: its caption spans the columns, its settings are divided between them.
				if (single.first.isNotBlank()) {
					rows += SettingsRow(null, single.first, 0, 0, width, CAPTION_HEIGHT)
					top = CAPTION_HEIGHT + ROW_GAP
				}
				blocks = joinDependent(single.second).map { Block(it, it.first().gap) }
			} else {
				blocks = groups.map { (label, settings) ->
					val caption = if (label.isBlank()) emptyList() else listOf(Piece(null, label, CAPTION_HEIGHT, CAPTION_GAP))
					Block(caption + settings.flatten(), CAPTION_GAP)
				}
			}
			var contentHeight = top
			for ((column, range) in divide(blocks.map { it.height to it.gapBefore }, columns).withIndex()) {
				val left = column * (columnWidth + COLUMN_GAP)
				var y = top
				for (index in range) {
					val block = blocks[index]
					if (index > range.first) y += block.gapBefore
					for ((position, piece) in block.rows.withIndex()) {
						if (position > 0) y += piece.gap
						rows += SettingsRow(piece.setting, piece.caption, left, y, columnWidth, piece.height)
						y += piece.height
					}
				}
				contentHeight = maxOf(contentHeight, y)
			}
			return SettingsLayout(form, width, false, stamp, rows, contentHeight)
		}

		private fun buildList(form: SettingsForm, width: Int, config: BridgeConfig, stamp: Long): SettingsLayout {
			val rows = ArrayList<SettingsRow>()
			var y = 0
			for (setting in form.settings) {
				if (!setting.isVisible(config) || setting is NoteSetting || setting is ParagraphSetting || setting is CaptionSetting) continue
				val height = when (setting) {
					is CellGridSetting -> setting.height(width)
					is ChipRowSetting -> setting.place(config, width, LIST_ROW_HEIGHT)
					else -> LIST_ROW_HEIGHT
				}
				if (rows.isNotEmpty()) y += LIST_ROW_GAP
				rows += SettingsRow(setting, null, 0, y, width, height)
				y += height
			}
			return SettingsLayout(form, width, true, stamp, rows, y)
		}

		private fun piecesOf(setting: Setting, width: Int, config: BridgeConfig): List<Piece> = when (setting) {
			is CaptionSetting -> listOf(Piece(null, setting.label, CAPTION_HEIGHT, CAPTION_GAP))
			is NoteSetting -> listOf(Piece(setting, null, NOTE_HEIGHT, NOTE_GAP))
			is ParagraphSetting -> listOf(Piece(setting, null, setting.wrap(config, width - PARAGRAPH_PAD * 2) * PARAGRAPH_LINE + 2, ROW_GAP))
			is CellGridSetting -> listOf(Piece(setting, null, setting.height(width), ROW_GAP))
			is ChipRowSetting -> listOf(Piece(setting, null, setting.place(config, width), CHIPS_GAP))
			is SummarySetting -> listOf(Piece(setting, null, SummarySetting.HEIGHT, ROW_GAP))
			is SoundSetting -> listOf(setting, setting.volume, setting.pitch).map { Piece(it, null, ROW_HEIGHT, ROW_GAP) }
			else -> listOf(Piece(setting, null, ROW_HEIGHT, ROW_GAP))
		}

		/** A note stays with the row above it and a caption with the row below it, so no column starts or ends with them alone. */
		private fun joinDependent(settings: List<List<Piece>>): List<List<Piece>> {
			val result = ArrayList<MutableList<Piece>>()
			for (pieces in settings) {
				val previous = result.lastOrNull()
				val joins = previous != null && (pieces.first().setting is NoteSetting || previous.last().caption != null)
				if (joins) previous.addAll(pieces) else result += pieces.toMutableList()
			}
			return result
		}

		/**
		 * Divides blocks (height to the gap above it) in order into at most [columns] runs so that the tallest run is as
		 * short as possible; the earlier columns are the fuller ones.
		 */
		internal fun divide(blocks: List<Pair<Int, Int>>, columns: Int): List<IntRange> {
			if (blocks.isEmpty()) return emptyList()
			fun runs(limit: Int): List<IntRange> {
				val result = ArrayList<IntRange>()
				var start = 0
				var height = 0
				for ((index, block) in blocks.withIndex()) {
					val next = if (index == start) block.first else height + block.second + block.first
					if (index > start && next > limit) {
						result += start until index
						start = index
						height = block.first
					} else {
						height = next
					}
				}
				result += start..blocks.lastIndex
				return result
			}
			var low = blocks.maxOf { it.first }
			var high = blocks.sumOf { it.first + it.second }
			while (low < high) {
				val middle = (low + high) / 2
				if (runs(middle).size <= columns) high = middle else low = middle + 1
			}
			return runs(low)
		}

		/**
		 * A stamp of which settings with a visibility condition are visible now. Comparing stamps after a value change tells
		 * whether the layout must be rebuilt; any single change gives another stamp, also one of the chips or of a paragraph's text.
		 */
		fun visibilityStamp(form: SettingsForm, config: BridgeConfig): Long {
			var stamp = 1L
			val settings = form.settings
			for (index in settings.indices) {
				val setting = settings[index]
				if (setting is ChipRowSetting && setting.isVisible(config)) stamp = stamp * STAMP_FACTOR + setting.chipStamp(config)
				if (setting is ParagraphSetting) stamp = stamp * STAMP_FACTOR + setting.text(config).hashCode()
				if (!setting.hasVisibilityCondition) continue
				stamp = stamp * STAMP_FACTOR + if (setting.isVisible(config)) 1 else 2
			}
			return stamp
		}

		private const val STAMP_FACTOR = -0x61c8864680b583ebL
	}
}
