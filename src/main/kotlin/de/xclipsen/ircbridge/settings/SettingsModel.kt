package de.xclipsen.ircbridge.settings

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.SoundCatalog
import de.xclipsen.ircbridge.XclipsenConfigScreen.ConfigSection
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import net.minecraft.client.gui.screens.Screen
import java.util.Locale
import kotlin.math.round

/** A condition on the working copy, e.g. "the alert is on". */
typealias ConfigCondition = (BridgeConfig) -> Boolean

/**
 * One declarative ClickGUI setting. Getters and setters work on the screen's working copy of [BridgeConfig]; the
 * screen saves that copy on close. [description] is searchable and shown as a tooltip. A setting hidden by
 * [isVisible] takes no space; one disabled by [isEnabled] is dimmed and ignores input.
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
	fun progress(config: BridgeConfig): Float =
		if (max <= min) 0f else ((get(config).coerceIn(min, max) - min) / (max - min)).toFloat()

	/** Rounds [raw] to a multiple of [step] (like the classic ClickGUI) and clamps it into the range. */
	fun snap(raw: Double): Double = (if (step > 0.0) round(raw / step) * step else raw).coerceIn(min, max)

	fun valueAt(progress: Double): Double = snap(min + (max - min) * progress.coerceIn(0.0, 1.0))

	/** Sets the value at [progress] (0..1) along the rail. */
	fun setProgress(config: BridgeConfig, progress: Double) = set(config, valueAt(progress))

	/** Moves the value one [step] in [direction] (-1 or 1), as the arrow keys do. */
	fun stepBy(config: BridgeConfig, direction: Int) = set(config, snap(get(config) + direction * step))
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

class DropdownSetting<T>(
	label: String,
	val options: List<T>,
	val optionLabel: (T) -> String,
	val get: (BridgeConfig) -> T,
	val set: (BridgeConfig, T) -> Unit,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : Setting(label, description, visibleWhen, enabledWhen) {
	/** Selects the option [direction] steps away, wrapping around, as the arrow keys do. */
	fun cycle(config: BridgeConfig, direction: Int) {
		if (options.isEmpty()) return
		val index = options.indexOf(get(config)).coerceAtLeast(0)
		set(config, options[Math.floorMod(index + direction, options.size)])
	}
}

/**
 * A text field. Every edit that passes [validate] (null = valid, otherwise the error shown) is written through [set];
 * trimming and defaults for blank values belong into the module's normalize step, as in the classic ClickGUI.
 */
class TextSetting(
	label: String,
	val get: (BridgeConfig) -> String,
	val set: (BridgeConfig, String) -> Unit,
	val placeholder: String = "",
	val maxLength: Int = DEFAULT_MAX_LENGTH,
	val validate: ((String) -> String?)? = null,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : Setting(label, description, visibleWhen, enabledWhen) {
	companion object {
		const val DEFAULT_MAX_LENGTH = 512
	}
}

/**
 * A key binding captured from the next key or mouse button. [fromKey] turns the pressed key into the stored name (null
 * rejects it), [displayName] renders a stored name, and Backspace or Delete stores [unboundValue].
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
) : Setting(label, description, visibleWhen, enabledWhen)

/** A push button, e.g. a preview or an "Open editor" that opens a sub-screen through [SettingsActionContext]. */
class ButtonSetting(
	label: String,
	val danger: Boolean = false,
	val action: (SettingsActionContext) -> Unit,
	description: String? = null,
	visibleWhen: ConfigCondition? = null,
	enabledWhen: ConfigCondition? = null,
) : Setting(label, description, visibleWhen, enabledWhen)

/** What a [ButtonSetting] may do; implemented by the ClickGUI screen. */
interface SettingsActionContext {
	/** The working copy, already normalized for the module (like the classic screen's field read before an action). */
	val config: BridgeConfig
	val mod: XclipsenIrcBridgeClient

	/** Saves the working copy, then lets [open] show a child screen with this screen as its parent. */
	fun saveAndOpen(open: (parent: Screen) -> Unit)

	fun showStatus(message: String, error: Boolean = false)
}

/** A named group of settings: a caption in small modules, a tab in large ones ([ModuleSettings.usesTabs]). */
class SettingGroup(val label: String, val settings: List<Setting>)

/**
 * The settings of one ClickGUI module, declared outside the screen per category. [legacy] marks the temporary
 * placeholder of a module whose settings still live in the classic ClickGUI.
 */
internal class ModuleSettings(
	val section: ConfigSection,
	val groups: List<SettingGroup>,
	private val normalizer: ((BridgeConfig) -> Unit)? = null,
	val legacy: Boolean = false,
) {
	/** Every declared setting in order, independent of visibility. */
	val settings: List<Setting> = groups.flatMap { it.settings }

	val settingCount: Int get() = settings.size

	/** Groups become tabs once a module has [TAB_THRESHOLD] or more settings; otherwise they are captions. */
	val usesTabs: Boolean = usesTabs(groups.size, settings.size)

	/** Normalizes the module's values before a save or an action: sound ids, then the module's own rules. */
	fun normalize(config: BridgeConfig) {
		for (setting in settings) if (setting is SoundSetting) setting.normalize(config)
		normalizer?.invoke(config)
	}

	/** The group (and so the tab) that holds [setting], or -1. */
	fun groupIndexOf(setting: Setting): Int = groups.indexOfFirst { group -> group.settings.any { it === setting || (it is SoundSetting && (it.volume === setting || it.pitch === setting)) } }

	companion object {
		const val TAB_THRESHOLD = 8

		fun usesTabs(groupCount: Int, settingCount: Int): Boolean = groupCount > 1 && settingCount >= TAB_THRESHOLD
	}
}

fun formatTwoDecimals(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

/** Declares a module's settings: `moduleSettings(section) { group("Alert") { toggle(...) } }`. */
internal fun moduleSettings(section: ConfigSection, build: ModuleSettingsBuilder.() -> Unit): ModuleSettings =
	ModuleSettingsBuilder(section).apply(build).build()

internal class ModuleSettingsBuilder(private val section: ConfigSection) {
	private val groups = mutableListOf<SettingGroup>()
	private var normalizer: ((BridgeConfig) -> Unit)? = null

	/** A group without [label] gets no caption (and must be the only group of a module). */
	fun group(label: String = "", build: SettingGroupBuilder.() -> Unit) {
		groups += SettingGroup(label, SettingGroupBuilder().apply(build).settings)
	}

	/** Runs before every save and button action, e.g. to trim text or replace blank values with their default. */
	fun normalize(block: (BridgeConfig) -> Unit) {
		normalizer = block
	}

	internal fun build(): ModuleSettings = ModuleSettings(section, groups.toList(), normalizer)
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
	) {
		settings += DropdownSetting(label, options, optionLabel, get, set, description, visibleWhen, enabledWhen)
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
	) {
		settings += TextSetting(label, get, set, placeholder, maxLength, validate, description, visibleWhen, enabledWhen)
	}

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
	) {
		settings += KeybindSetting(label, get, set, displayName, fromKey, unboundValue, description, visibleWhen, enabledWhen)
	}

	fun button(
		label: String,
		danger: Boolean = false,
		description: String? = null,
		visibleWhen: ConfigCondition? = null,
		enabledWhen: ConfigCondition? = null,
		action: (SettingsActionContext) -> Unit,
	) {
		settings += ButtonSetting(label, danger, action, description, visibleWhen, enabledWhen)
	}
}
