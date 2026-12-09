package de.xclipsen.ircbridge

/**
 * Shared UI tokens. The first block is the monochrome palette of the classic screens (near-black surfaces, grey
 * layers, a light grey accent); the `NEBULA_*` block is the Purple Sky palette of the Nebula UI, whose accent
 * variants derive from the configurable `uiAccentColor` through [accentPalette].
 */
object XclipsenUiTokens {
	const val ACCENT = 0xFFE4E4E4.toInt()
	const val ACCENT_TRANSLUCENT = 0x8CB4B4B4.toInt()
	const val SURFACE_PANEL_HEADER = 0xF2161616.toInt()
	const val SURFACE_PANEL_BODY = 0xEB0E0E0E.toInt()
	const val SURFACE_PANE = 0x66000000
	const val SURFACE_POPUP = 0xF7131313.toInt()
	const val SURFACE_SETTING = 0xD01C1C1C.toInt()
	const val SURFACE_PRIMARY = 0xFF3A3A3A.toInt()
	const val SURFACE_INPUT = 0xF00A0A0A.toInt()
	const val SURFACE_EDITOR_OVERLAY = 0xA6000000.toInt()
	const val SURFACE_HUD_ELEMENT = 0x760A0A0A
	const val SURFACE_HOVER = 0x1CFFFFFF
	const val SURFACE_SELECTED = 0x30FFFFFF
	const val SWITCH_TRACK_OFF = 0xFF333333.toInt()
	const val SWITCH_KNOB_OFF = 0xFF707070.toInt()

	const val TEXT_WHITE = 0xFFFFFFFF.toInt()
	const val TEXT_PRIMARY = 0xFFE2E2E2.toInt()
	const val TEXT_DISABLED = 0xFF6A6A6A.toInt()
	const val TEXT_MUTED = 0xFF9C9C9C.toInt()
	const val TEXT_ERROR = 0xFFE07A7A.toInt()
	const val TEXT_SUCCESS = 0xFFB9CDB9.toInt()
	/** Text on a surface filled with the opaque [ACCENT]. */
	const val TEXT_ON_ACCENT = 0xFF101010.toInt()

	const val BORDER_SUBTLE = 0x2EFFFFFF
	const val BORDER_WIDTH = 1

	const val SPACING_XS = 4
	const val SPACING_SM = 5
	const val SPACING_MD = 10
	const val SPACING_LG = 12
	const val SPACING_XL = 20
	const val SCREEN_MARGIN = SPACING_MD

	const val CONTROL_HEIGHT = 20
	const val BUTTON_WIDTH = 100
	const val PANEL_HEADER_HEIGHT = 22
	const val PANEL_ROW_HEIGHT = 16
	const val WINDOW_HEADER_HEIGHT = 26
	const val WINDOW_FOOTER_HEIGHT = 30

	// Nebula ("Purple Sky"). Surfaces keep the violet hue whatever the accent is; only accent-derived values follow it.

	/** Translucent dark-violet wash over the vanilla menu blur, below the glows and stars. */
	const val NEBULA_BACKDROP = 0x8C0E081E.toInt()
	/** The faint wash of a full-canvas screen (e.g. the HUD editor), which keeps the game readable below it. */
	const val NEBULA_CANVAS_DIM = 0x380E081E
	/** The surface of a HUD element in the HUD editor, so an element without content stays visible and grabbable. */
	const val NEBULA_HUD_ELEMENT = 0x26A78BFA
	/** The glass window, rgba(20, 12, 40, 0.78). */
	const val NEBULA_WINDOW = 0xC7140C28.toInt()
	/** The category sidebar, darker than the window. */
	const val NEBULA_SIDEBAR = 0xD90C071A.toInt()
	/** A module card, rgba(255, 255, 255, 0.045). */
	const val NEBULA_CARD = 0x0BFFFFFF
	const val NEBULA_CARD_HOVER = 0x14FFFFFF
	/** Text fields, dropdown lists and other inset surfaces. */
	const val NEBULA_INPUT = 0xB30A0616.toInt()
	/** Popups and the detail layer over the cards in small windows; opaque, so rows below never show through a list. */
	const val NEBULA_POPUP = 0xFF120A24.toInt()
	/** Switch track and slider rail when off or empty. */
	const val NEBULA_TRACK = 0x33A78BFA
	const val NEBULA_KNOB = 0xFFECE9F5.toInt()
	const val NEBULA_KNOB_DISABLED = 0xFF6E6690.toInt()

	const val NEBULA_BORDER = 0x29A78BFA
	const val NEBULA_BORDER_STRONG = 0x52A78BFA
	const val NEBULA_DIVIDER = 0x1AA78BFA

	const val NEBULA_TEXT_PRIMARY = 0xFFECE9F5.toInt()
	const val NEBULA_TEXT_MUTED = 0xFF9D94BD.toInt()
	const val NEBULA_TEXT_DISABLED = 0xFF5E5878.toInt()
	const val NEBULA_TEXT_ON_ACCENT = 0xFFFFFFFF.toInt()
	/** Destructive actions and errors: the shared error red. */
	const val NEBULA_DANGER = TEXT_ERROR
	/** Wins and confirmations (e.g. "You won!", "Online"): a soft mint that reads on the violet surfaces. */
	const val NEBULA_SUCCESS = 0xFF86E3B0.toInt()
	/** A destructive button armed for its confirming click. */
	const val NEBULA_DANGER_SURFACE = 0x59E07A7A

	/** The third backdrop glow keeps the Purple Sky hue; the other two follow the accent ([XclipsenAccentPalette]). */
	const val NEBULA_GLOW_DEEP = 0x2E4C1D95
	const val NEBULA_STAR = 0xB4FFFFFF.toInt()
	const val NEBULA_STAR_DIM = 0x5AE9E0FF

	const val RADIUS_WINDOW = 8
	const val RADIUS_CARD = 6
	const val RADIUS_CONTROL = 5
	/** A full pill: shapes cap a corner at half the height, so any radius this large rounds the ends completely. */
	const val RADIUS_PILL = 1_000

	const val NEBULA_SWITCH_WIDTH = 18
	const val NEBULA_SWITCH_HEIGHT = 10
	const val NEBULA_ICON_SIZE = 9

	/** Default of `uiAccentColor`, canonical uppercase `#RRGGBB`. */
	const val DEFAULT_ACCENT_HEX = "#8B5CF6"
	const val DEFAULT_ACCENT_RGB = 0x8B5CF6
	/** Accent gradients run from the accent towards this pink. */
	const val ACCENT_GRADIENT_TARGET_RGB = 0xE879F9
	private const val GRADIENT_END_AMOUNT = 0.6
	private const val HOVER_LIGHTEN_AMOUNT = 0.18
	const val ACCENT_TRANSLUCENT_ALPHA = 0x8C

	/** The end colour of an accent gradient: [accentArgb] mixed towards pink, alpha kept. Computes; cache the result. */
	fun accentGradientEnd(accentArgb: Int): Int =
		ClientColor.argb(ClientColor.mix(accentArgb, ACCENT_GRADIENT_TARGET_RGB, GRADIENT_END_AMOUNT), accentArgb ushr 24 and 0xFF)

	/** [accentArgb] with [alpha] (0..255), e.g. for focus rings, tracks and selected surfaces. */
	fun accentTranslucent(accentArgb: Int, alpha: Int = ACCENT_TRANSLUCENT_ALPHA): Int = ClientColor.argb(accentArgb, alpha)

	/** The lighter accent of a hovered accent control, alpha kept. Computes; cache the result. */
	fun accentHover(accentArgb: Int): Int =
		ClientColor.argb(ClientColor.mix(accentArgb, 0xFFFFFF, HOVER_LIGHTEN_AMOUNT), accentArgb ushr 24 and 0xFF)

	/**
	 * The derived accent colours for a `uiAccentColor` value; invalid values fall back to [DEFAULT_ACCENT_HEX]. The
	 * last palette is cached, so render code may call this every frame without allocating.
	 */
	fun accentPalette(accentHex: String?): XclipsenAccentPalette {
		val cached = cachedPalette
		if (cached != null && accentHex == cachedPaletteHex) return cached
		val palette = XclipsenAccentPalette.of(ClientColor.parseRgb(accentHex) ?: DEFAULT_ACCENT_RGB)
		cachedPalette = palette
		cachedPaletteHex = accentHex
		return palette
	}

	private var cachedPalette: XclipsenAccentPalette? = null
	private var cachedPaletteHex: String? = null
}

/** Every accent-derived Nebula colour (ARGB) for one accent; build through [XclipsenUiTokens.accentPalette]. */
class XclipsenAccentPalette private constructor(val rgb: Int) {
	val accent: Int = ClientColor.argb(rgb, 255)
	/** The pink end of switch, slider and selection gradients. */
	val gradientEnd: Int = XclipsenUiTokens.accentGradientEnd(accent)
	val hover: Int = XclipsenUiTokens.accentHover(accent)
	val hoverGradientEnd: Int = XclipsenUiTokens.accentGradientEnd(hover)
	val translucent: Int = XclipsenUiTokens.accentTranslucent(accent)
	/** Keyboard focus outline. */
	val focus: Int = XclipsenUiTokens.accentTranslucent(hover, 0xD0)
	/** The selected card and the active sidebar entry. */
	val selectedSurface: Int = XclipsenUiTokens.accentTranslucent(accent, 0x2E)
	val selectedBorder: Int = XclipsenUiTokens.accentTranslucent(accent, 0x80)
	/** Backdrop glows: the accent and its gradient end, faint. */
	val glowPrimary: Int = XclipsenUiTokens.accentTranslucent(accent, 0x3A)
	val glowSecondary: Int = XclipsenUiTokens.accentTranslucent(gradientEnd, 0x2A)

	companion object {
		fun of(rgb: Int): XclipsenAccentPalette = XclipsenAccentPalette(rgb and 0xFFFFFF)
	}
}
