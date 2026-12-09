package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.BridgeConfig

/**
 * One positioned row of a [SettingsLayout]: a group caption ([caption]) or a [setting]. A [SoundSetting] takes three
 * rows: its own (the picker) and its volume and pitch sliders. [top] is relative to the top of the scrolled content;
 * every row spans the full layout width.
 *
 * The `cached*` fields belong to the renderer: it keeps the last formatted value label there, so a frame only formats
 * when the value changed.
 */
class SettingsRow internal constructor(
	val setting: Setting?,
	val caption: String?,
	val top: Int,
	val height: Int,
) {
	val bottom: Int get() = top + height
	val focusable: Boolean get() = setting != null && setting !is NoteSetting

	var cachedValue: Double = Double.NaN
	var cachedKey: Any? = null
	var cachedStamp: Long = Long.MIN_VALUE
	var cachedText: String = ""
}

/**
 * The layout of one form's settings (a module's or a sub-screen's) for one tab at one width: rows with their vertical
 * positions. Drawing, hit-testing, keyboard focus and scrolling all read it; the panel rebuilds it only when the form,
 * tab, width or the [visibilityMask] change (a value change that shows or hides a row).
 */
internal class SettingsLayout private constructor(
	val module: SettingsForm,
	val tab: Int,
	val width: Int,
	val visibilityMask: Long,
	val rows: List<SettingsRow>,
	val contentHeight: Int,
) {
	/** The rows keyboard focus visits, in order. */
	val focusableRows: List<SettingsRow> = rows.filter { it.focusable }

	val tabs: List<String> = if (module.usesTabs) module.groups.map { it.label } else emptyList()

	fun rowOf(setting: Setting): SettingsRow? = rows.firstOrNull { it.setting === setting }

	/** The row at [y] (relative to the content top), or null for gaps and captions. */
	fun rowAt(y: Int): SettingsRow? = rows.firstOrNull { it.focusable && y >= it.top && y < it.bottom }

	fun matches(module: SettingsForm, tab: Int, width: Int, visibilityMask: Long): Boolean =
		this.module === module && this.tab == tab && this.width == width && this.visibilityMask == visibilityMask

	companion object {
		const val CAPTION_HEIGHT = 14
		const val ROW_HEIGHT = 20
		const val SLIDER_HEIGHT = 24
		const val TEXT_HEIGHT = 36
		const val ROW_GAP = 4
		const val CAPTION_GAP = 8
		const val NOTE_HEIGHT = 11
		/** A note sits closer to the row it belongs to. */
		const val NOTE_GAP = 1

		fun build(module: SettingsForm, tab: Int, width: Int, config: BridgeConfig): SettingsLayout {
			val rows = ArrayList<SettingsRow>()
			var y = 0
			fun add(setting: Setting?, caption: String?, height: Int) {
				if (rows.isNotEmpty()) y += if (caption != null) CAPTION_GAP else if (setting is NoteSetting) NOTE_GAP else ROW_GAP
				rows += SettingsRow(setting, caption, y, height)
				y += height
			}
			val groups = if (module.usesTabs) listOfNotNull(module.groups.getOrNull(tab.coerceIn(0, module.groups.lastIndex))) else module.groups
			for (group in groups) {
				val visible = group.settings.filter { it.isVisible(config) }
				if (visible.isEmpty()) continue
				if (!module.usesTabs && group.label.isNotBlank()) add(null, group.label, CAPTION_HEIGHT)
				for (setting in visible) {
					if (setting is CaptionSetting) {
						add(null, setting.label, CAPTION_HEIGHT)
						continue
					}
					add(setting, null, heightOf(setting, width))
					if (setting is SoundSetting) {
						add(setting.volume, null, SLIDER_HEIGHT)
						add(setting.pitch, null, SLIDER_HEIGHT)
					}
				}
			}
			return SettingsLayout(module, tab, width, visibilityMask(module, config, tab), rows, y)
		}

		fun heightOf(setting: Setting, width: Int): Int = when (setting) {
			is SliderSetting -> SLIDER_HEIGHT
			is TextSetting -> TEXT_HEIGHT
			is CellGridSetting -> setting.height(width)
			is NoteSetting -> NOTE_HEIGHT
			else -> ROW_HEIGHT
		}

		/**
		 * One bit per setting with a visibility condition (the first 64), set while it is visible. Comparing masks after
		 * a value change tells whether the layout must be rebuilt, without allocating. With tabs and a [tab] (>= 0) only
		 * that tab's settings count, so a long form stays within the 64 bits per tab.
		 */
		fun visibilityMask(module: SettingsForm, config: BridgeConfig, tab: Int = -1): Long {
			if (tab >= 0 && module.usesTabs) {
				val group = module.groups.getOrNull(tab.coerceIn(0, module.groups.lastIndex)) ?: return 0L
				return maskOf(group.settings, config)
			}
			return maskOf(module.settings, config)
		}

		private fun maskOf(settings: List<Setting>, config: BridgeConfig): Long {
			var mask = 0L
			var bit = 0
			for (index in settings.indices) {
				val setting = settings[index]
				if (!setting.hasVisibilityCondition) continue
				if (bit < Long.SIZE_BITS && setting.isVisible(config)) mask = mask or (1L shl bit)
				bit++
			}
			return mask
		}
	}
}
