package de.xclipsen.ircbridge.settings

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.SoundCatalog
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import net.minecraft.client.gui.screens.Screen
import net.minecraft.world.item.ItemStack
import java.util.Locale
import kotlin.math.round

/** A condition on the working copy, e.g. "the alert is on". */
typealias ConfigCondition = (BridgeConfig) -> Boolean

/**
 * One declarative ClickGUI setting. Getters and setters work on the screen's working copy of [BridgeConfig]; the
 * screen saves that copy on close. [description] is searchable and shown as a tooltip. A setting hidden by
 * [isVisible] takes no space; one disabled by [isEnabled] is dimmed and ignores input.
 *
 * A sub-screen form ([settingsForm]) is built for the object it edits (e.g. one profile): its getters and setters
 * capture that object and ignore the [BridgeConfig] argument, which is then only the screen's working copy for
 * conditions.
 */
sealed class Setting(
	val label: String,
	val description: String?,
	private val visibleWhen: ConfigCondition?,
	private val enabledWhen: ConfigCondition?,
) {
	fun isVisible(config: BridgeConfig): Boolean = visibleWhen?.invoke(config) ?: true

	fun isEnabled(config: BridgeConfig): Boolean = enabledWhen?.invoke(config) ?: true

	internal val hasVisibilityCondition: Boolean get() = visibleWhen != null
}

class ToggleSetting(
	label: String,
	val get: (BridgeConfig) -> Boolean,
	val set: (BridgeConfig, Boolean) -> Unit,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : Setting(label, description, visibleWhen, enabledWhen)

/** A stepped numeric value in [min]..[max]; [format] renders the value label (the screen caches it per value). */
class SliderSetting(
	label: String,
	val min: Double,
	val max: Double,
	val step: Double,
	val get: (BridgeConfig) -> Double,
	val set: (BridgeConfig, Double) -> Unit,
	val format: (Double) -> String = ::formatTwoDecimals,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : Setting(label, description, visibleWhen, enabledWhen) {
	/** The current value as 0..1 along the rail. */
	fun progress(config: BridgeConfig): Float = progressOf(get(config))

	fun progressOf(value: Double): Float = if (max <= min) 0f else ((value.coerceIn(min, max) - min) / (max - min)).toFloat()

	/** Rounds [raw] to a multiple of [step] (like the classic ClickGUI) and clamps it into the range. */
	fun snap(raw: Double): Double = (if (step > 0.0) round(raw / step) * step else raw).coerceIn(min, max)

	fun valueAt(progress: Double): Double = snap(min + (max - min) * progress.coerceIn(0.0, 1.0))

	/** Sets the value at [progress] (0..1) along the rail. */
	fun setProgress(config: BridgeConfig, progress: Double) = set(config, valueAt(progress))

	/** Moves the value by [steps] times [step] (negative: down), as the arrow keys and the wheel do. */
	fun stepBy(config: BridgeConfig, steps: Int) = set(config, snap(get(config) + steps * step))
}

/** A colour stored canonically as uppercase `#RRGGBB`, edited only through the shared colour picker. */
class ColorSetting(
	label: String,
	val get: (BridgeConfig) -> String,
	val set: (BridgeConfig, String) -> Unit,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : Setting(label, description, visibleWhen, enabledWhen)

/**
 * A configurable sound: id, volume (0.0..2.0) and pitch (0.1..2.0). The id is picked through the shared sound picker
 * (search and preview through [SoundCatalog]); volume and pitch are its two [SliderSetting]s, laid out below it.
 */
class SoundSetting(
	label: String,
	val getId: (BridgeConfig) -> String,
	val setId: (BridgeConfig, String) -> Unit,
	getVolume: (BridgeConfig) -> Float,
	setVolume: (BridgeConfig, Float) -> Unit,
	getPitch: (BridgeConfig) -> Float,
	setPitch: (BridgeConfig, Float) -> Unit,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : Setting(label, description, visibleWhen, enabledWhen) {
	val volume = SliderSetting(
		"Volume", MIN_VOLUME, MAX_VOLUME, SOUND_STEP,
		{ getVolume(it).toDouble() }, { config, value -> setVolume(config, value.toFloat()) },
		visibleWhen = visibleWhen, enabledWhen = enabledWhen,
	)
	val pitch = SliderSetting(
		"Pitch", MIN_PITCH, MAX_PITCH, SOUND_STEP,
		{ getPitch(it).toDouble() }, { config, value -> setPitch(config, value.toFloat()) },
		visibleWhen = visibleWhen, enabledWhen = enabledWhen,
	)

	fun normalize(config: BridgeConfig) = setId(config, SoundCatalog.normalizeSoundId(getId(config)))

	companion object {
		const val MIN_VOLUME = 0.0
		const val MAX_VOLUME = 2.0
		const val MIN_PITCH = 0.1
		const val MAX_PITCH = 2.0
		const val SOUND_STEP = 0.05
	}
}

/**
 * One of a few [options]. They may depend on the working copy (e.g. the user's Profiles) and are read when the popup
 * opens or an arrow key cycles. [onChange] runs after the user picked a value, e.g. to report a change that is not part
 * of the working copy; it is not called by [cycle] itself, the screen calls it with its [SettingsActionContext].
 */
class DropdownSetting<T>(
	label: String,
	val options: (BridgeConfig) -> List<T>,
	val optionLabel: (T) -> String,
	val get: (BridgeConfig) -> T,
	val set: (BridgeConfig, T) -> Unit,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
	val onChange: ((SettingsActionContext, T) -> Unit)? = null,
) : Setting(label, description, visibleWhen, enabledWhen) {
	/** Selects the option [direction] steps away, wrapping around, as the arrow keys do; returns it (null without options). */
	fun cycle(config: BridgeConfig, direction: Int): T? {
		val options = options(config)
		if (options.isEmpty()) return null
		val index = options.indexOf(get(config)).coerceAtLeast(0)
		val value = options[Math.floorMod(index + direction, options.size)]
		set(config, value)
		return value
	}

	/** Stores [value] and runs [onChange], as a pick in the dropdown or an arrow key does. */
	fun select(context: SettingsActionContext, value: T) {
		set(context.config, value)
		onChange?.invoke(context, value)
	}
}

/**
 * A value picked from a searchable list, for lists too long for a [DropdownSetting] (e.g. every mob). [options] may
 * depend on the working copy (e.g. the variants of the picked mob) and is read only when the list opens or its query
 * changes; [matches] gets the trimmed, lower-case query. [optionLabel] is formatted only when the value changes. With no
 * options the row shows [emptyMessage] as a status instead of opening.
 */
class SearchListSetting<T>(
	label: String,
	val options: (BridgeConfig) -> List<T>,
	val optionLabel: (T) -> String,
	val matches: (option: T, query: String) -> Boolean,
	val get: (BridgeConfig) -> T,
	val set: (BridgeConfig, T) -> Unit,
	val searchHint: String = "Search...",
	val emptyMessage: String = "Nothing to choose from.",
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : Setting(label, description, visibleWhen, enabledWhen) {
	/** The options matching [query] (all for a blank one), in their declared order. */
	fun filter(config: BridgeConfig, query: String): List<T> {
		val needle = query.trim().lowercase(Locale.ROOT)
		val all = options(config)
		return if (needle.isEmpty()) all else all.filter { matches(it, needle) }
	}
}

/**
 * A text field. Every edit that passes [validate] (null = valid, otherwise the error shown) is written through [set];
 * trimming and defaults for blank values belong into the module's normalize step, as in the classic ClickGUI. A
 * [masked] field (a secret such as a token) shows every character as `*`. [onSubmit] runs when Enter is pressed in the
 * focused field, e.g. to apply a typed duration (sub-screen forms; the field keeps its focus).
 */
open class TextSetting(
	label: String,
	val get: (BridgeConfig) -> String,
	val set: (BridgeConfig, String) -> Unit,
	val placeholder: String = "",
	val maxLength: Int = DEFAULT_MAX_LENGTH,
	val validate: ((String) -> String?)? = null,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
	val masked: Boolean = false,
	val onSubmit: ((SettingsActionContext) -> Unit)? = null,
) : Setting(label, description, visibleWhen, enabledWhen) {
	companion object {
		const val DEFAULT_MAX_LENGTH = 512
	}
}

/**
 * One line that binds a [key] to a text, e.g. a command: the key field stands where others have their label, the text
 * beside it, and a cross at the end calls [onRemove]. With a [dragOption] the key field can be dragged out of the form,
 * see [ChipRowSetting.draggable]. Sub-screen forms only.
 */
class KeyTextSetting(
	val key: KeybindSetting,
	get: (BridgeConfig) -> String,
	set: (BridgeConfig, String) -> Unit,
	placeholder: String,
	maxLength: Int,
	val onRemove: () -> Unit,
	val dragOption: Any? = null,
) : TextSetting(key.label, get, set, placeholder, maxLength)

/**
 * A whole number typed into a text field, e.g. a delay in milliseconds. The field shows [format] of the stored value;
 * an edit that [parse]s to a value in [min]..[max] is stored, anything else is shown as [invalidMessage] (not a
 * number) or [rangeMessage] (out of range) and keeps the last valid value.
 */
class NumberSetting(
	label: String,
	val min: Long,
	val max: Long,
	val getValue: (BridgeConfig) -> Long,
	val setValue: (BridgeConfig, Long) -> Unit,
	val parse: (String) -> Long? = ::parseWholeNumber,
	val format: (Long) -> String = Long::toString,
	invalidMessage: String = "$label must be a number.",
	rangeMessage: String = "$label must be between $min and $max.",
	placeholder: String = "",
	maxLength: Int = DEFAULT_MAX_LENGTH,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : TextSetting(
	label,
	{ format(getValue(it)) },
	{ config, text -> parse(text)?.takeIf { it in min..max }?.let { setValue(config, it) } },
	placeholder,
	maxLength,
	{ text ->
		val value = parse(text)
		when {
			value == null -> invalidMessage
			value !in min..max -> rangeMessage
			else -> null
		}
	},
	description,
	visibleWhen,
	enabledWhen,
) {
	/** The field's text for the value [steps] away, kept within [min]..[max]. */
	fun stepped(config: BridgeConfig, steps: Long): String = format((getValue(config) + steps).coerceIn(min, max))
}

/**
 * A key binding captured from the next key or mouse button. [fromKey] turns the pressed key into the stored name (null
 * rejects it with [rejectMessage]), [displayName] renders a stored name, and Backspace, Delete or a right-click on the
 * row store [unboundValue]. Without [acceptsMouse] a mouse click cancels the capture instead of binding the button.
 * [onAssigned] runs after a capture stored a new name, e.g. to show a follow-up hint.
 */
class KeybindSetting(
	label: String,
	val get: (BridgeConfig) -> String,
	val set: (BridgeConfig, String) -> Unit,
	val displayName: (String) -> String,
	val fromKey: (InputConstants.Key) -> String?,
	val unboundValue: String,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
	val acceptsMouse: Boolean = true,
	val rejectMessage: String = DEFAULT_REJECT_MESSAGE,
	val onAssigned: ((SettingsActionContext, String) -> Unit)? = null,
) : Setting(label, description, visibleWhen, enabledWhen) {
	companion object {
		const val DEFAULT_REJECT_MESSAGE = "Failed: use a keyboard key or mouse button. Esc cancels."
	}
}

/**
 * A one-line, non-interactive note below the row before it, e.g. a validation message or a hint about a shared key.
 * Only for sub-screen forms: module settings panels show nothing but changeable options. [text] is read every frame
 * and must return a cached string (the screen derives it once per value change); null hides the row. [error] draws it
 * in the error colour.
 */
class NoteSetting internal constructor(
	val text: (BridgeConfig) -> String?,
	val error: (BridgeConfig) -> Boolean = { false },
) : Setting("", null, { text(it) != null }, null)

/**
 * A text of any length, wrapped to the width of its column, e.g. what a daily is about; `\n` starts a new line. Only for
 * sub-screen forms, like [NoteSetting], whose one line it replaces where a text may be longer. [text] is read every tick
 * and must return a cached string; null or an empty one hides the row.
 */
class ParagraphSetting internal constructor(val text: (BridgeConfig) -> String?) : Setting("", null, { !text(it).isNullOrEmpty() }, null) {
	/** The width of a text in pixels; the panel sets the font's. */
	internal var textWidth: (String) -> Int = { it.length * 6 }

	var lines: List<String> = emptyList()
		private set

	/** Wraps the text to [width]; the number of lines. */
	internal fun wrap(config: BridgeConfig, width: Int): Int {
		lines = text(config).orEmpty().split('\n').flatMap { wrapLine(it, width) }
		return lines.size
	}

	private fun wrapLine(text: String, width: Int): List<String> {
		val result = ArrayList<String>()
		var line = ""
		for (word in text.split(' ')) {
			val longer = if (line.isEmpty()) word else "$line $word"
			if (line.isNotEmpty() && textWidth(longer) > width) {
				result += line
				line = word
			} else {
				line = longer
			}
		}
		if (line.isNotEmpty()) result += line
		return result
	}
}

/**
 * A caption inside a group, e.g. "Keybind 2" above the rows of one entry of a list in a form; laid out like a group
 * caption. Only for sub-screen forms (a module's groups already have captions).
 */
class CaptionSetting internal constructor(label: String) : Setting(label, null, null, null)

/**
 * A push button, e.g. a preview or an "Open editor" that opens a sub-screen through [SettingsActionContext]. With a
 * [confirmLabel] the button is two-step, for irreversible actions: the first click arms it (it then reads
 * [confirmLabel] in the danger colour and [confirmPrompt] is shown), a second click runs [action], and any other click
 * disarms it. A second click within [confirmGuardMillis] of arming is ignored (a double click is no decision), and
 * with [confirmTimeoutMillis] the button disarms by itself after that long (0 for neither).
 */
class ButtonSetting(
	label: String,
	val danger: Boolean = false,
	val action: (SettingsActionContext) -> Unit,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
	val confirmLabel: String? = null,
	val confirmPrompt: String? = null,
	val confirmGuardMillis: Long = 0L,
	val confirmTimeoutMillis: Long = 0L,
) : Setting(label, description, visibleWhen, enabledWhen)

/**
 * A row that shows a live value and runs [action] when clicked, e.g. "Height 1: Off (click: Y 72)". [valueText] is
 * formatted only when [stateKey] changes, so the key must cover everything the text depends on; [selected] marks the
 * value as set.
 */
class ActionValueSetting(
	label: String,
	val stateKey: (BridgeConfig) -> Long,
	val valueText: (BridgeConfig) -> String,
	val selected: ConfigCondition,
	val action: (SettingsActionContext) -> Unit,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : Setting(label, description, visibleWhen, enabledWhen)

/**
 * A square grid of toggle cells, e.g. the Garden plot picker. Cells are addressed by index (`row * gridSize + column`);
 * their labels are computed once. [markedCell] returns the outlined cell (or -1) and runs once per frame, [hint] (shown
 * beside the label) is formatted only when [hintKey] changes. Cells shrink below [maxCellSize] to fit narrow rows.
 */
class CellGridSetting(
	label: String,
	val gridSize: Int,
	val maxCellSize: Int,
	cellLabel: (index: Int) -> String?,
	val isActive: (BridgeConfig, Int) -> Boolean,
	val toggle: (BridgeConfig, Int) -> Unit,
	val markedCell: () -> Int = { -1 },
	val hintKey: (BridgeConfig) -> Long = { 0L },
	val hint: (BridgeConfig) -> String = { "" },
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : Setting(label, description, visibleWhen, enabledWhen) {
	val cellCount: Int = gridSize * gridSize
	val cellLabels: Array<String?> = Array(cellCount, cellLabel)

	/** The cell size in a row of [width]: [maxCellSize], or less so the grid fits with its padding. */
	fun cellSize(width: Int): Int = ((width - GRID_PAD * 2) / gridSize).coerceIn(MIN_CELL_SIZE, maxCellSize)

	/** The row height: the label line, the grid and a bottom padding. */
	fun height(width: Int): Int = LABEL_HEIGHT + gridSize * cellSize(width) + GRID_PAD

	/** The grid's left edge relative to the row (the grid is centred). */
	fun gridLeft(width: Int): Int = (width - gridSize * cellSize(width)) / 2

	/** The cell at ([x], [y]) relative to the row's top-left corner, or -1 outside the cells. */
	fun cellAt(x: Int, y: Int, width: Int): Int {
		val size = cellSize(width)
		val column = Math.floorDiv(x - gridLeft(width), size)
		val row = Math.floorDiv(y - LABEL_HEIGHT, size)
		return if (row in 0 until gridSize && column in 0 until gridSize) row * gridSize + column else -1
	}

	companion object {
		const val LABEL_HEIGHT = 16
		const val GRID_PAD = 6
		const val MIN_CELL_SIZE = 8
	}
}

/**
 * A row of chips that wrap into as many lines as they need. The layout asks [place] for the height at the current width;
 * a click or Enter on a chip calls its [Chip.press]. The label stands left of the chips, on a line of its own when it is
 * long, and above them with its path in search results. Shared base of [ChipsSetting], [ChipListSetting],
 * [KeyChipsSetting] and [ActionChipsSetting].
 *
 * With [draggable] the chips that stand for something ([Chip.option]) can be dragged out of the form; the screen decides
 * where they may go (see `XclipsenNebulaSubScreen.onChipDrop`).
 */
sealed class ChipRowSetting(
	label: String,
	description: String?,
	visibleWhen: ConfigCondition?,
	enabledWhen: ConfigCondition?,
	val draggable: Boolean = false,
) : Setting(label, description, visibleWhen, enabledWhen) {
	enum class ChipKind {
		/** On or off. */
		SWITCH,
		/** A chosen entry; pressing it takes it away, shown by a small cross. */
		CHOSEN,
		/** Adds something, e.g. from a list; shown by a plus. */
		ADD,
		/** Does something, e.g. plays a sound. */
		ACTION,
	}

	/**
	 * One chip, placed relative to its row. [value] stands behind the label, e.g. the key bound to it, and [key] is what a
	 * click binds. [option] is what a drag of the chip carries; null for one that stays.
	 */
	class Chip internal constructor(
		val label: String,
		val kind: ChipKind,
		val isOn: (BridgeConfig) -> Boolean,
		val value: String = "",
		val key: KeybindSetting? = null,
		val option: Any? = null,
		val danger: Boolean = false,
		val isEnabled: (BridgeConfig) -> Boolean = { true },
		internal val press: (BridgeConfig) -> Unit = {},
	) {
		var left = 0
			internal set
		var top = 0
			internal set
		var width = 0
			internal set
	}

	/** The width of a text in pixels; the panel sets the font's. */
	internal var textWidth: (String) -> Int = { it.length * 6 }

	var chips: List<Chip> = emptyList()
		private set

	protected abstract fun chipsFor(config: BridgeConfig): List<Chip>

	/** Changes whenever other chips are shown, so the row is laid out again. */
	internal abstract fun chipStamp(config: BridgeConfig): Long

	/** Whether the label has a line of its own above the chips. */
	var labelAbove = false
		private set

	/** Places the chips in a row of [width], below a line of [header] pixels for the label of a search result; the height they need. */
	internal fun place(config: BridgeConfig, width: Int, header: Int = 0): Int {
		val labelWidth = if (label.isEmpty()) 0 else textWidth(label) + LABEL_GAP
		labelAbove = header == 0 && labelWidth > width * MAX_LABEL_SHARE
		val start = when {
			header > 0 -> HEADER_INDENT
			labelAbove -> PAD
			else -> PAD + labelWidth
		}
		val right = width - PAD
		var x = start
		var y = if (labelAbove) LABEL_LINE else header
		chips = chipsFor(config)
		for (chip in chips) {
			val icon = if (chip.kind == ChipKind.CHOSEN || chip.kind == ChipKind.ADD) ICON_WIDTH else 0
			val value = if (chip.value.isEmpty()) 0 else VALUE_GAP + textWidth(chip.value)
			chip.width = (textWidth(chip.label) + value + TEXT_PAD * 2 + icon).coerceAtMost((right - start).coerceAtLeast(TEXT_PAD * 2 + icon))
			if (x > start && x + chip.width > right) {
				x = start
				y += HEIGHT + GAP
			}
			chip.left = x
			chip.top = y
			x += chip.width + GAP
		}
		return y + HEIGHT + GAP
	}

	/** The index of the chip at ([x], [y]) relative to the row, or -1. */
	fun chipAt(x: Int, y: Int): Int = chips.indexOfFirst { x >= it.left && x < it.left + it.width && y >= it.top && y < it.top + HEIGHT }

	companion object {
		const val HEIGHT = 14
		const val GAP = 3
		const val TEXT_PAD = 6
		const val PAD = 4
		const val LABEL_GAP = 8
		const val VALUE_GAP = 5
		const val LABEL_LINE = 13
		const val HEADER_INDENT = 14
		/** The room of a chip's cross or plus. */
		const val ICON_WIDTH = 10
		const val MAX_LABEL_SHARE = 0.36f
	}
}

/**
 * A few choices as chips, each on or off by itself, e.g. the kinds of an alert. [options] may depend on the edited object;
 * [toggle] decides what a click means, also "only this one". Without a [label] the chips begin at the left edge.
 */
class ChipsSetting<T>(
	label: String,
	val options: (BridgeConfig) -> List<T>,
	val optionLabel: (T) -> String,
	val isOn: (BridgeConfig, T) -> Boolean,
	val toggle: (BridgeConfig, T) -> Unit,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : ChipRowSetting(label, description, visibleWhen, enabledWhen) {
	override fun chipsFor(config: BridgeConfig): List<Chip> =
		options(config).map { option -> Chip(optionLabel(option), ChipKind.SWITCH, { isOn(it, option) }) { toggle(it, option) } }

	override fun chipStamp(config: BridgeConfig): Long = options(config).hashCode().toLong()
}

/**
 * Any number out of many [options], e.g. the islands something works on, in the room of the chosen ones: these are chips
 * (pressing one takes it away) and "Add" opens a searchable list that stays open for several picks. [noneLabel] is a first
 * chip that is on while nothing is chosen and clears the choice, e.g. "Everywhere". [quickOption] is the first entry of the
 * list under [quickLabel], e.g. the island the player is on. [choose] adds or removes one option.
 */
class ChipListSetting<T>(
	label: String,
	val options: (BridgeConfig) -> List<T>,
	val optionLabel: (T) -> String,
	val isChosen: (BridgeConfig, T) -> Boolean,
	val choose: (BridgeConfig, T, Boolean) -> Unit,
	val noneLabel: String? = null,
	val quickLabel: String = "",
	val quickOption: (BridgeConfig) -> T? = { null },
	val searchHint: String = "Search...",
	/** What the list says behind an entry, e.g. who else has it. */
	val entryNote: (T) -> String? = { null },
	draggable: Boolean = false,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : ChipRowSetting(label, description, visibleWhen, enabledWhen, draggable) {
	fun chosen(config: BridgeConfig): List<T> = options(config).filter { isChosen(config, it) }

	fun toggle(config: BridgeConfig, option: T) = choose(config, option, !isChosen(config, option))

	fun clear(config: BridgeConfig) = chosen(config).forEach { choose(config, it, false) }

	override fun chipsFor(config: BridgeConfig): List<Chip> = buildList {
		if (noneLabel != null) add(Chip(noneLabel, ChipKind.SWITCH, { working -> options(working).none { isChosen(working, it) } }, press = ::clear))
		for (option in chosen(config)) add(Chip(optionLabel(option), ChipKind.CHOSEN, { true }, option = option.takeIf { draggable }) { choose(it, option, false) })
		add(Chip(ADD_LABEL, ChipKind.ADD, { false }))
	}

	override fun chipStamp(config: BridgeConfig): Long = chosen(config).hashCode().toLong()

	/** The entries of the list for [query], words or initials ("dm"): the quick option first, then the others in their order. */
	fun filter(config: BridgeConfig, query: String): List<T> {
		val words = query.trim().split(' ').filter { it.isNotBlank() }
		val all = options(config)
		val quick = quickOption(config)?.takeIf { it in all }
		val ordered = if (quick == null) all else listOf(quick) + (all - quick)
		if (words.isEmpty()) return ordered
		val initials = words.joinToString("")
		return ordered.filter { option ->
			val text = entryLabel(option, quick)
			words.all { text.contains(it, ignoreCase = true) } || initialsOf(optionLabel(option)).startsWith(initials, ignoreCase = true)
		}
	}

	private fun initialsOf(text: String): String = text.split(' ').joinToString("") { it.take(1) }

	/** The text of [option] in the list. */
	fun entryLabel(option: T, quick: T?): String {
		val name = if (quick != null && option == quick) "$quickLabel: ${optionLabel(option)}" else optionLabel(option)
		return entryNote(option)?.let { "$name ($it)" } ?: name
	}

	companion object {
		const val ADD_LABEL = "Add"
	}
}

/**
 * Many keys in the room of a few chips, e.g. one per loadout: each chip shows its option and, once bound, the key. A click
 * captures a key for it, a right-click or Backspace while capturing unbinds it.
 */
class KeyChipsSetting<T>(
	label: String,
	val options: List<T>,
	optionLabel: (T) -> String,
	keyOf: (T) -> KeybindSetting,
	draggable: Boolean = false,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : ChipRowSetting(label, description, visibleWhen, enabledWhen, draggable) {
	private class Entry(val option: Any?, val label: String, val key: KeybindSetting)

	private val entries = options.map { Entry(it, optionLabel(it), keyOf(it)) }

	override fun chipsFor(config: BridgeConfig): List<Chip> = entries.map { entry ->
		val key = entry.key.get(config)
		val bound = key != entry.key.unboundValue
		Chip(
			entry.label, ChipKind.SWITCH, { entry.key.get(it) != entry.key.unboundValue },
			value = if (bound) entry.key.displayName(key) else "", key = entry.key, option = entry.option.takeIf { draggable && bound },
		)
	}

	override fun chipStamp(config: BridgeConfig): Long = entries.fold(1L) { stamp, entry -> stamp * 31 + entry.key.get(config).hashCode() }
}

/**
 * What one chip of an [ActionChipsSetting] does. [label] may change, e.g. from Play to Stop; [adds] draws a plus before
 * it, and while [isOn] it is lit, e.g. when it opened the rows below. Without [isVisible] the others move up.
 */
class ChipAction(
	val label: () -> String,
	val adds: Boolean = false,
	val danger: Boolean = false,
	val isOn: () -> Boolean = { false },
	val isEnabled: () -> Boolean = { true },
	val isVisible: () -> Boolean = { true },
	val run: () -> Unit,
)

/** Small buttons side by side in one line, e.g. Play and Remove. Sub-screen forms only. */
class ActionChipsSetting(
	label: String,
	val actions: List<ChipAction>,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : ChipRowSetting(label, description, visibleWhen, enabledWhen) {
	override fun chipsFor(config: BridgeConfig): List<Chip> = actions.filter { it.isVisible() }.map { action ->
		Chip(
			action.label(), if (action.adds) ChipKind.ADD else ChipKind.ACTION, { action.isOn() },
			danger = action.danger, isEnabled = { action.isEnabled() },
		) { action.run() }
	}

	override fun chipStamp(config: BridgeConfig): Long = actions.fold(1L) { stamp, action -> stamp * 31 + if (action.isVisible()) action.label().hashCode() else 0 }
}

/**
 * The head of a form: what it is about, with an item, a [title], a line below it and one button ([actionLabel]), e.g.
 * "Change target" or "Mark done". The texts are read every frame, so return cached strings.
 */
class SummarySetting(
	val title: () -> String,
	val detail: () -> String,
	val icon: () -> ItemStack?,
	val actionLabel: () -> String,
	description: String? = null,
	val action: (SettingsActionContext) -> Unit,
) : Setting("", description, null, null) {
	companion object {
		const val HEIGHT = 26
	}
}

/** A row that opens and closes the less used rows below it; [hint] says what is in there while it is closed. */
class ExpanderSetting(
	label: String,
	val hint: String,
	val isOpen: () -> Boolean,
	val toggle: () -> Unit,
) : Setting(label, null, null, null)

/** What a [ButtonSetting] may do; implemented by the ClickGUI screen and the Nebula sub-screens. */
interface SettingsActionContext {
	/** The working copy, already normalized for the module (like the classic screen's field read before an action). */
	val config: BridgeConfig
	val mod: XclipsenIrcBridgeClient

	/** Saves the working copy, then lets [open] show a child screen with this screen as its parent. */
	fun saveAndOpen(open: (parent: Screen) -> Unit)

	/** Saves the working copy now (normalized, like on close); false and a status message when that failed. */
	fun save(): Boolean

	fun showStatus(message: String, error: Boolean = false)
}

/** A named group of settings, shown under its [label] as a caption; [SettingsLayout] keeps a group in one column. */
class SettingGroup(val label: String, val settings: List<Setting>)

/**
 * A declared list of settings in groups: a module's settings panel ([ModuleSettings]) or the form of a Nebula sub-screen
 * ([settingsForm]). Both are laid out by [SettingsLayout] and drawn by the shared settings panel.
 */
open class SettingsForm(
	val groups: List<SettingGroup>,
	private val normalizer: ((BridgeConfig) -> Unit)? = null,
) {
	/** Every declared setting in order, independent of visibility. */
	val settings: List<Setting> = groups.flatMap { it.settings }

	val settingCount: Int get() = settings.size

	/** Normalizes the module's values before a save or an action: sound ids, then the module's own rules. */
	fun normalize(config: BridgeConfig) {
		for (setting in settings) if (setting is SoundSetting) setting.normalize(config)
		normalizer?.invoke(config)
	}
}

/** The settings of one ClickGUI module, declared outside the screen per category. */
internal class ModuleSettings(
	val section: ConfigSection,
	groups: List<SettingGroup>,
	normalizer: ((BridgeConfig) -> Unit)? = null,
) : SettingsForm(groups, normalizer)

fun formatTwoDecimals(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

/** A whole number with optional `,` or `_` separators, e.g. `3,500`; null when the text is not one. */
fun parseWholeNumber(raw: String): Long? = raw.trim().replace(",", "").replace("_", "").toLongOrNull()

/** Seconds typed as `90` or `1:30` (with optional `,`/`_` separators); null when the text is neither. */
fun parseDurationSeconds(raw: String): Int? {
	val normalized = raw.trim().replace(",", "").replace("_", "")
	if (normalized.isBlank()) return null
	if (!normalized.contains(':')) return normalized.toIntOrNull()?.takeIf { it >= 0 }
	val parts = normalized.split(":")
	if (parts.size != 2) return null
	val minutes = parts[0].toIntOrNull() ?: return null
	val seconds = parts[1].toIntOrNull() ?: return null
	if (minutes < 0 || seconds !in 0..59) return null
	return minutes * 60 + seconds
}

/** Declares a module's settings: `moduleSettings(section) { group("Alert") { toggle(...) } }`. */
internal fun moduleSettings(section: ConfigSection, build: SettingsFormBuilder.() -> Unit): ModuleSettings {
	val builder = SettingsFormBuilder().apply(build)
	return ModuleSettings(section, builder.groups.toList(), builder.normalizer)
}

/**
 * Declares the form of a Nebula sub-screen for the object it edits, with the same kinds as a module:
 * `settingsForm { group("General") { text("Name", { profile.name }, { _, value -> profile.name = value }) } }`.
 * Build it again when the edited object or its structure changes (another selection, a row added or removed).
 */
fun settingsForm(build: SettingsFormBuilder.() -> Unit): SettingsForm {
	val builder = SettingsFormBuilder().apply(build)
	return SettingsForm(builder.groups.toList(), builder.normalizer)
}

class SettingsFormBuilder internal constructor() {
	internal val groups = mutableListOf<SettingGroup>()
	internal var normalizer: ((BridgeConfig) -> Unit)? = null

	/** A group without [label] gets no caption (and must be the only group of a module). */
	fun group(label: String = "", build: SettingGroupBuilder.() -> Unit) {
		groups += SettingGroup(label, SettingGroupBuilder().apply(build).settings)
	}

	/** Runs before every save and button action, e.g. to trim text or replace blank values with their default. */
	fun normalize(block: (BridgeConfig) -> Unit) {
		normalizer = block
	}
}

class SettingGroupBuilder internal constructor() {
	internal val settings = mutableListOf<Setting>()

	fun toggle(
		label: String,
		get: (BridgeConfig) -> Boolean,
		set: (BridgeConfig, Boolean) -> Unit,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
	) {
		settings += ToggleSetting(label, get, set, description, visibleWhen, enabledWhen)
	}

	fun slider(
		label: String,
		min: Double,
		max: Double,
		step: Double,
		get: (BridgeConfig) -> Double,
		set: (BridgeConfig, Double) -> Unit,
		format: (Double) -> String = ::formatTwoDecimals,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
	) {
		settings += SliderSetting(label, min, max, step, get, set, format, description, visibleWhen, enabledWhen)
	}

	/** An integer slider; the stepped value is rounded to the nearest whole number before [set]. */
	fun intSlider(
		label: String,
		min: Int,
		max: Int,
		step: Int,
		get: (BridgeConfig) -> Int,
		set: (BridgeConfig, Int) -> Unit,
		format: (Int) -> String = Int::toString,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
	) {
		settings += SliderSetting(
			label, min.toDouble(), max.toDouble(), step.toDouble(),
			{ get(it).toDouble() }, { config, value -> set(config, round(value).toInt()) },
			{ format(round(it).toInt().coerceIn(min, max)) },
			description, visibleWhen, enabledWhen,
		)
	}

	fun color(
		label: String,
		get: (BridgeConfig) -> String,
		set: (BridgeConfig, String) -> Unit,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
	) {
		settings += ColorSetting(label, get, set, description, visibleWhen, enabledWhen)
	}

	fun sound(
		label: String,
		getId: (BridgeConfig) -> String,
		setId: (BridgeConfig, String) -> Unit,
		getVolume: (BridgeConfig) -> Float,
		setVolume: (BridgeConfig, Float) -> Unit,
		getPitch: (BridgeConfig) -> Float,
		setPitch: (BridgeConfig, Float) -> Unit,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
	) {
		settings += SoundSetting(label, getId, setId, getVolume, setVolume, getPitch, setPitch, description, visibleWhen, enabledWhen)
	}

	fun <T> dropdown(
		label: String,
		options: List<T>,
		optionLabel: (T) -> String,
		get: (BridgeConfig) -> T,
		set: (BridgeConfig, T) -> Unit,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
		onChange: ((SettingsActionContext, T) -> Unit)? = null,
	) = dropdown(label, { options }, optionLabel, get, set, description, visibleWhen, enabledWhen, onChange)

	/** A dropdown whose options come from the working copy, e.g. the user's Profiles. */
	fun <T> dropdown(
		label: String,
		options: (BridgeConfig) -> List<T>,
		optionLabel: (T) -> String,
		get: (BridgeConfig) -> T,
		set: (BridgeConfig, T) -> Unit,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
		onChange: ((SettingsActionContext, T) -> Unit)? = null,
	) {
		settings += DropdownSetting(label, options, optionLabel, get, set, description, visibleWhen, enabledWhen, onChange)
	}

	fun <T> searchList(
		label: String,
		options: (BridgeConfig) -> List<T>,
		optionLabel: (T) -> String,
		matches: (option: T, query: String) -> Boolean,
		get: (BridgeConfig) -> T,
		set: (BridgeConfig, T) -> Unit,
		searchHint: String = "Search...",
		emptyMessage: String = "Nothing to choose from.",
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
	) {
		settings += SearchListSetting(label, options, optionLabel, matches, get, set, searchHint, emptyMessage, description, visibleWhen, enabledWhen)
	}

	fun text(
		label: String,
		get: (BridgeConfig) -> String,
		set: (BridgeConfig, String) -> Unit,
		placeholder: String = "",
		maxLength: Int = TextSetting.DEFAULT_MAX_LENGTH,
		validate: ((String) -> String?)? = null,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
		masked: Boolean = false,
		onSubmit: ((SettingsActionContext) -> Unit)? = null,
	): TextSetting = TextSetting(label, get, set, placeholder, maxLength, validate, description, visibleWhen, enabledWhen, masked, onSubmit).also { settings += it }

	fun keybind(
		label: String,
		get: (BridgeConfig) -> String,
		set: (BridgeConfig, String) -> Unit,
		displayName: (String) -> String,
		fromKey: (InputConstants.Key) -> String?,
		unboundValue: String,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
		acceptsMouse: Boolean = true,
		rejectMessage: String = KeybindSetting.DEFAULT_REJECT_MESSAGE,
		onAssigned: ((SettingsActionContext, String) -> Unit)? = null,
	): KeybindSetting = KeybindSetting(
		label, get, set, displayName, fromKey, unboundValue, description, visibleWhen, enabledWhen, acceptsMouse, rejectMessage, onAssigned,
	).also { settings += it }

	/** A note below the previous row (sub-screen forms only, see [NoteSetting]). */
	fun note(text: (BridgeConfig) -> String?, error: (BridgeConfig) -> Boolean = { false }) {
		settings += NoteSetting(text, error)
	}

	/** A text of several lines (sub-screen forms only, see [ParagraphSetting]). */
	fun paragraph(text: (BridgeConfig) -> String?) {
		settings += ParagraphSetting(text)
	}

	/** A caption between rows of one group (sub-screen forms only, see [CaptionSetting]). */
	fun caption(label: String) {
		settings += CaptionSetting(label)
	}

	fun number(
		label: String,
		min: Long,
		max: Long,
		get: (BridgeConfig) -> Long,
		set: (BridgeConfig, Long) -> Unit,
		placeholder: String = "",
		invalidMessage: String = "$label must be a number.",
		rangeMessage: String = "$label must be between $min and $max.",
		parse: (String) -> Long? = ::parseWholeNumber,
		format: (Long) -> String = Long::toString,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
	) {
		settings += NumberSetting(
			label, min, max, get, set, parse, format, invalidMessage, rangeMessage, placeholder,
			description = description, visibleWhen = visibleWhen, enabledWhen = enabledWhen,
		)
	}

	fun button(
		label: String,
		danger: Boolean = false,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
		confirmLabel: String? = null,
		confirmPrompt: String? = null,
		confirmGuardMillis: Long = 0L,
		confirmTimeoutMillis: Long = 0L,
		action: (SettingsActionContext) -> Unit,
	) {
		settings += ButtonSetting(label, danger, action, description, visibleWhen, enabledWhen, confirmLabel, confirmPrompt, confirmGuardMillis, confirmTimeoutMillis)
	}

	fun actionValue(
		label: String,
		stateKey: (BridgeConfig) -> Long,
		valueText: (BridgeConfig) -> String,
		selected: ConfigCondition,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
		action: (SettingsActionContext) -> Unit,
	) {
		settings += ActionValueSetting(label, stateKey, valueText, selected, action, description, visibleWhen, enabledWhen)
	}

	/** Chips (see [ChipsSetting]). */
	fun <T> chips(
		options: (BridgeConfig) -> List<T>,
		optionLabel: (T) -> String,
		isOn: (BridgeConfig, T) -> Boolean,
		toggle: (BridgeConfig, T) -> Unit,
		label: String = "",
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
	) {
		settings += ChipsSetting(label, options, optionLabel, isOn, toggle, description, visibleWhen, enabledWhen)
	}

	/** Many options in the room of the chosen ones (see [ChipListSetting]), instead of a switch for each. */
	fun <T> chipList(
		label: String,
		options: (BridgeConfig) -> List<T>,
		optionLabel: (T) -> String,
		isChosen: (BridgeConfig, T) -> Boolean,
		choose: (BridgeConfig, T, Boolean) -> Unit,
		noneLabel: String? = null,
		quickLabel: String = "",
		quickOption: (BridgeConfig) -> T? = { null },
		searchHint: String = "Search...",
		entryNote: (T) -> String? = { null },
		draggable: Boolean = false,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
	) {
		settings += ChipListSetting(
			label, options, optionLabel, isChosen, choose, noneLabel, quickLabel, quickOption, searchHint, entryNote, draggable, description, visibleWhen, enabledWhen,
		)
	}

	/** Many keys as chips (see [KeyChipsSetting]); [keyOf] makes the key of an option. */
	fun <T> keyChips(
		options: List<T>,
		optionLabel: (T) -> String,
		label: String = "",
		draggable: Boolean = false,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
		keyOf: (T) -> KeybindSetting,
	) {
		settings += KeyChipsSetting(label, options, optionLabel, keyOf, draggable, description, visibleWhen, enabledWhen)
	}

	/** A key and what it stands for in one line (see [KeyTextSetting]). */
	fun keyText(
		key: KeybindSetting,
		get: (BridgeConfig) -> String,
		set: (BridgeConfig, String) -> Unit,
		placeholder: String = "",
		maxLength: Int = TextSetting.DEFAULT_MAX_LENGTH,
		dragOption: Any? = null,
		onRemove: () -> Unit,
	): KeyTextSetting = KeyTextSetting(key, get, set, placeholder, maxLength, onRemove, dragOption).also { settings += it }

	/** Small buttons in one line (see [ActionChipsSetting]), instead of a wide [button] for each. */
	fun actions(
		vararg actions: ChipAction,
		label: String = "",
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
	) {
		settings += ActionChipsSetting(label, actions.toList(), description, visibleWhen, enabledWhen)
	}

	/** A chip with a plus that adds something, e.g. another row above it. */
	fun addChip(text: String, description: String? = null, enabledWhen: ConfigCondition? = null, add: () -> Unit) =
		actions(ChipAction({ text }, adds = true, run = add), description = description, enabledWhen = enabledWhen)

	/** The head of a sub-screen form (see [SummarySetting]). */
	fun summary(title: () -> String, detail: () -> String, icon: () -> ItemStack?, actionLabel: () -> String, description: String? = null, action: (SettingsActionContext) -> Unit) {
		settings += SummarySetting(title, detail, icon, actionLabel, description, action)
	}

	/** Opens and closes the rows after it, which ask [isOpen] in their `visibleWhen` (see [ExpanderSetting]). */
	fun expander(label: String, hint: String, isOpen: () -> Boolean, toggle: () -> Unit) {
		settings += ExpanderSetting(label, hint, isOpen, toggle)
	}

	fun cellGrid(
		label: String,
		gridSize: Int,
		maxCellSize: Int,
		cellLabel: (index: Int) -> String?,
		isActive: (BridgeConfig, Int) -> Boolean,
		toggle: (BridgeConfig, Int) -> Unit,
		markedCell: () -> Int = { -1 },
		hintKey: (BridgeConfig) -> Long = { 0L },
		hint: (BridgeConfig) -> String = { "" },
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
	) {
		settings += CellGridSetting(label, gridSize, maxCellSize, cellLabel, isActive, toggle, markedCell, hintKey, hint, description, visibleWhen, enabledWhen)
	}
}
