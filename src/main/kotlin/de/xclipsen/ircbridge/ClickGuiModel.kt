package de.xclipsen.ircbridge

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import java.util.Locale

/** ClickGUI sidebar categories; every module belongs to exactly one. */
enum class ClickGuiCategory(val label: String) {
	MINING("Mining"),
	GARDEN("Garden"),
	GALATEA("Galatea & Safari"),
	DUNGEONS("Dungeons"),
	SLAYER("Slayer"),
	CHAT("Chat & IRC"),
	GENERAL("General"),
	SYSTEM("System"),
}

/** Severity of the persistent status bar message; the color follows the severity, never the message text. */
enum class ClickGuiSeverity { INFO, SUCCESS, ERROR }

/** What module and option descriptors may ask of the ClickGUI screen. */
interface ClickGuiActions {
	val mod: XclipsenIrcBridgeClient

	fun status(message: String, severity: ClickGuiSeverity)

	/** Saves the working copy and opens [open] with the ClickGUI as parent; reports a save failure instead of opening. */
	fun saveAndOpen(open: (Screen) -> Unit)

	fun testIrcConnection()

	fun checkForUpdatesNow()
}

/**
 * One ClickGUI module, described once: identity, searchable text, category, the enabled toggle (or none for settings
 * entries such as Setup), and its typed options. [available] hides developer-only modules; [summary] replaces the
 * description line with live text (refreshed on a bounded interval, never per frame).
 */
class ClickGuiModule(
	val id: String,
	val label: String,
	val description: String,
	val category: ClickGuiCategory,
	val enabledGetter: ((BridgeConfig) -> Boolean)?,
	val enabledSetter: ((BridgeConfig, Boolean) -> Unit)?,
	val options: List<ClickGuiOption> = emptyList(),
	val available: (BridgeConfig) -> Boolean = { true },
	val summary: (() -> String)? = null,
) {
	val toggleable: Boolean get() = enabledGetter != null
	val expandable: Boolean get() = options.isNotEmpty()

	fun isEnabled(config: BridgeConfig): Boolean = enabledGetter?.invoke(config) ?: true

	fun toggle(config: BridgeConfig) {
		enabledSetter?.invoke(config, !isEnabled(config))
	}

	/** Lower-case label and description, matched against the search query. */
	val searchText: String = "$label\n$description".lowercase(Locale.ROOT)
}

data class ClickGuiListEntry(val id: String, val label: String)

/**
 * Typed option descriptors. The screen derives layout, drawing, hit testing, keyboard focus, and dragging from these,
 * so a module needs no screen code of its own. Options whose [enabledWhen] is false stay visible but dimmed and inert.
 */
sealed class ClickGuiOption(val label: String, private val enabledWhen: ((BridgeConfig) -> Boolean)?) {
	fun isEnabled(config: BridgeConfig): Boolean = enabledWhen?.invoke(config) ?: true

	/** Lower-case label for search; groups also match their children. */
	val searchLabel: String = label.lowercase(Locale.ROOT)

	class Toggle(
		label: String,
		val get: (BridgeConfig) -> Boolean,
		val set: (BridgeConfig, Boolean) -> Unit,
		enabledWhen: ((BridgeConfig) -> Boolean)? = null,
	) : ClickGuiOption(label, enabledWhen)

	/** A bounded slider; values are stepped and clamped to `min..max`, and arrow keys move by [step]. */
	class Slider(
		label: String,
		val min: Float,
		val max: Float,
		val step: Float,
		val get: (BridgeConfig) -> Float,
		val set: (BridgeConfig, Float) -> Unit,
		val format: (Float) -> String,
		enabledWhen: ((BridgeConfig) -> Boolean)? = null,
	) : ClickGuiOption(label, enabledWhen)

	/** A fixed set of values `0 until count`; small sets cycle on click, [dropdown] sets open the shared dropdown. */
	class Choice(
		label: String,
		val count: Int,
		val display: (Int) -> String,
		val get: (BridgeConfig) -> Int,
		val set: (BridgeConfig, Int) -> Unit,
		val dropdown: Boolean = false,
		val currentLabel: ((BridgeConfig) -> String)? = null,
		enabledWhen: ((BridgeConfig) -> Boolean)? = null,
	) : ClickGuiOption(label, enabledWhen)

	/** A canonical `#RRGGBB` color edited with the shared inline color picker. */
	class Color(
		label: String,
		val get: (BridgeConfig) -> String,
		val set: (BridgeConfig, String) -> Unit,
		enabledWhen: ((BridgeConfig) -> Boolean)? = null,
	) : ClickGuiOption(label, enabledWhen)

	/** A configurable sound (ID, volume `0.0..2.0`, pitch `0.1..2.0`) edited with the shared sound picker. */
	class Sound(
		label: String,
		val getId: (BridgeConfig) -> String,
		val setId: (BridgeConfig, String) -> Unit,
		val getVolume: (BridgeConfig) -> Float,
		val setVolume: (BridgeConfig, Float) -> Unit,
		val getPitch: (BridgeConfig) -> Float,
		val setPitch: (BridgeConfig, Float) -> Unit,
		/** Feature-specific preview (e.g. with its title); defaults to playing the sound alone. */
		val preview: ((BridgeConfig, ClickGuiActions) -> Unit)? = null,
		enabledWhen: ((BridgeConfig) -> Boolean)? = null,
	) : ClickGuiOption(label, enabledWhen)

	/**
	 * Free-form text. [apply] validates and normalizes the raw input and writes it to the config, returning `null`, or
	 * returns an error message and leaves the config unchanged.
	 */
	class Text(
		label: String,
		val placeholder: String,
		val get: (BridgeConfig) -> String,
		val apply: (BridgeConfig, String) -> String?,
		val maxLength: Int = 512,
		enabledWhen: ((BridgeConfig) -> Boolean)? = null,
	) : ClickGuiOption(label, enabledWhen)

	/** An action. With [confirm] the first activation arms it and only the second one runs [action]. */
	class Button(
		label: String,
		val action: (BridgeConfig, ClickGuiActions) -> Unit,
		val confirm: Boolean = false,
		val confirmMessage: String = "",
		val danger: Boolean = false,
		enabledWhen: ((BridgeConfig) -> Boolean)? = null,
	) : ClickGuiOption(label, enabledWhen)

	/** A collapsible sub-section. */
	class Group(
		label: String,
		val children: List<ClickGuiOption>,
		val expandedByDefault: Boolean = true,
	) : ClickGuiOption(label, null)

	/** A searchable single selection from a list (e.g. a mob); [unavailable] explains why the list cannot open. */
	class Select(
		label: String,
		val valueLabel: (BridgeConfig) -> String,
		val entries: (BridgeConfig) -> List<ClickGuiListEntry>,
		val isSelected: (BridgeConfig, String) -> Boolean,
		val select: (BridgeConfig, String) -> Unit,
		val unavailable: ((BridgeConfig) -> String?)? = null,
		enabledWhen: ((BridgeConfig) -> Boolean)? = null,
	) : ClickGuiOption(label, enabledWhen)

	/** Escape hatch for a self-contained widget that reports its height and handles its own input. */
	class Custom(
		label: String,
		val component: ClickGuiCustomComponent,
		enabledWhen: ((BridgeConfig) -> Boolean)? = null,
	) : ClickGuiOption(label, enabledWhen)
}

/** A self-contained ClickGUI control drawn inside its option row (below the row label). */
interface ClickGuiCustomComponent {
	fun height(width: Int): Int

	fun draw(context: GuiGraphicsExtractor, font: Font, left: Int, top: Int, right: Int, mouseX: Int, mouseY: Int, config: BridgeConfig, enabled: Boolean, focused: Boolean)

	/** Returns true when the click changed the config. */
	fun mouseClicked(mouseX: Int, mouseY: Int, left: Int, top: Int, right: Int, config: BridgeConfig): Boolean

	/** GLFW key handling while focused; returns true when consumed. */
	fun keyPressed(key: Int, config: BridgeConfig): Boolean
}
