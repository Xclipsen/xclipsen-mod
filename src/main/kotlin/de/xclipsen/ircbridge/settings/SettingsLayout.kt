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
	val focusable: Boolean get() = setting != null

	var cachedValue: Double = Double.NaN
	var cachedKey: Any? = null
	var cachedStamp: Long = Long.MIN_VALUE
	var cachedText: String = ""
}

/**
 * The layout of one module's settings for one tab at one width: rows with their vertical positions. Drawing,
 * hit-testing, keyboard focus and scrolling all read it; the screen rebuilds it only when the module, tab, width or
 * the [visibilityMask] change (a value change that shows or hides a row).
 */
internal class SettingsLayout private constructor(
	val module: ModuleSettings,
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

	fun matches(module: ModuleSettings, tab: Int, width: Int, visibilityMask: Long): Boolean =
		this.module === module && this.tab == tab && this.width == width && this.visibilityMask == visibilityMask

	companion object {
		const val CAPTION_HEIGHT = 14
		const val ROW_HEIGHT = 20
		const val SLIDER_HEIGHT = 24
		const val TEXT_HEIGHT = 36
		const val ROW_GAP = 4
		const val CAPTION_GAP = 8

		fun build(module: ModuleSettings, tab: Int, width: Int, config: BridgeConfig): SettingsLayout {
			val rows = ArrayList<SettingsRow>()
			var y = 0
			fun add(setting: Setting?, caption: String?, height: Int) {
				if (rows.isNotEmpty()) y += if (caption != null) CAPTION_GAP else ROW_GAP
				rows += SettingsRow(setting, caption, y, height)
				y += height
			}
			val groups = if (module.usesTabs) listOfNotNull(module.groups.getOrNull(tab.coerceIn(0, module.groups.lastIndex))) else module.groups
			for (group in groups) {
				val visible = group.settings.filter { it.isVisible(config) }
				if (visible.isEmpty()) continue
				if (!module.usesTabs && group.label.isNotBlank()) add(null, group.label, CAPTION_HEIGHT)
				for (setting in visible) {
					add(setting, null, heightOf(setting, width))
					if (setting is SoundSetting) {
						add(setting.volume, null, SLIDER_HEIGHT)
						add(setting.pitch, null, SLIDER_HEIGHT)
					}
				}
			}
			return SettingsLayout(module, tab, width, visibilityMask(module, config), rows, y)
		}

		fun heightOf(setting: Setting, width: Int): Int = when (setting) {
			is SliderSetting -> SLIDER_HEIGHT
			is TextSetting -> TEXT_HEIGHT
			is CellGridSetting -> setting.height(width)
			else -> ROW_HEIGHT
		}

		/**
		 * One bit per setting with a visibility condition (the first 64), set while it is visible. Comparing masks after
		 * a value change tells whether the layout must be rebuilt, without allocating.
		 */
		fun visibilityMask(module: ModuleSettings, config: BridgeConfig): Long {
			var mask = 0L
			var bit = 0
			for (setting in module.settings) {
				if (!setting.hasVisibilityCondition) continue
				if (bit < Long.SIZE_BITS && setting.isVisible(config)) mask = mask or (1L shl bit)
				bit++
			}
			return mask
		}
	}
}
