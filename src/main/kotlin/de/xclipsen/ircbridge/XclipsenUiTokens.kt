package de.xclipsen.ircbridge

/**
 * Shared UI tokens. The first block holds the spacing and standard sizes of every screen and the neutral colours
 * outside the Nebula windows (HUD elements, container and in-world overlays, the colour picker's bevels and
 * cursor); the `NEBULA_*` block is the menu's glass palette (a see-through blue-black window over the blurred game), whose accent variants derive from the
 * configurable `uiAccentColor` through [accentPalette].
 */
object XclipsenUiTokens {
	const val ACCENT = 0xFFE4E4E4.toInt()
	const val SURFACE_PANEL_HEADER = 0xF2161616.toInt()
	const val SURFACE_PANEL_BODY = 0xEB0E0E0E.toInt()
	const val SURFACE_EDITOR_OVERLAY = 0xA6000000.toInt()

	const val TEXT_WHITE = 0xFFFFFFFF.toInt()
	const val TEXT_PRIMARY = 0xFFE2E2E2.toInt()
	const val TEXT_MUTED = 0xFF9C9C9C.toInt()
	const val TEXT_ERROR = 0xFFE07A7A.toInt()
	const val TEXT_SUCCESS = 0xFFB9CDB9.toInt()

	const val BORDER_SUBTLE = 0x2EFFFFFF
	const val BORDER_WIDTH = 1

	const val SPACING_XS = 4
	const val SPACING_SM = 5
	const val SPACING_MD = 10
	const val SPACING_LG = 12
	const val SPACING_XL = 20
	const val SCREEN_MARGIN = SPACING_MD

	const val BUTTON_WIDTH = 100

	// The menu. Surfaces are neutral; the accent marks only what is on or selected.

	/** The dim wash over the vanilla menu blur. */
	const val NEBULA_BACKDROP = 0x4D000000
	/** The faint wash of a full-canvas screen (e.g. the HUD editor), which keeps the game readable below it. */
	const val NEBULA_CANVAS_DIM = 0x38000000
	/** The surface of a HUD element in the HUD editor, so an element without content stays visible and grabbable. */
	const val NEBULA_HUD_ELEMENT = 0x267FE3EF
	/** The window: glass, dark enough that texts stay readable over a bright game. */
	const val NEBULA_WINDOW = 0xC4121E2A.toInt()
	/** A list pane beside the details. */
	const val NEBULA_SIDEBAR = 0x12FFFFFF
	/** A row or card. */
	const val NEBULA_CARD = 0x12FFFFFF
	const val NEBULA_CARD_HOVER = 0x24FFFFFF
	/** Text fields, dropdown lists and other inset surfaces. */
	const val NEBULA_INPUT = 0x6B060E16
	/** Popups and the detail layer over the cards in small windows; opaque, so rows below never show through a list. */
	const val NEBULA_POPUP = 0xFF17232F.toInt()
	/** Switch track and slider rail when off or empty. */
	const val NEBULA_TRACK = 0x2EFFFFFF
	const val NEBULA_KNOB = 0xFFFFFFFF.toInt()
	const val NEBULA_KNOB_DISABLED = 0xFF7C909F.toInt()

	const val NEBULA_BORDER = 0x1FFFFFFF
	const val NEBULA_BORDER_STRONG = 0x3DFFFFFF
	const val NEBULA_DIVIDER = 0x1FFFFFFF

	const val NEBULA_TEXT_PRIMARY = 0xFFFFFFFF.toInt()
	const val NEBULA_TEXT_MUTED = 0xFFC3D2DE.toInt()
	const val NEBULA_TEXT_DISABLED = 0xFF8FA3B3.toInt()
	/** Destructive actions and errors: the shared error red. */
	const val NEBULA_DANGER = TEXT_ERROR
	/** Wins and confirmations (e.g. "You won!", "Online"): a soft mint that reads on the dark surfaces. */
	const val NEBULA_SUCCESS = 0xFF86E3B0.toInt()
	/** A destructive button armed for its confirming click. */
	const val NEBULA_DANGER_SURFACE = 0x59E07A7A

	const val RADIUS_WINDOW = 12
	const val RADIUS_CARD = 8
	const val RADIUS_CONTROL = 6
	/** A full pill: shapes cap a corner at half the height, so any radius this large rounds the ends completely. */
	const val RADIUS_PILL = 1_000

	const val NEBULA_SWITCH_WIDTH = 18
	const val NEBULA_SWITCH_HEIGHT = 10
	const val NEBULA_ICON_SIZE = 9

	/** Default of `uiAccentColor`, canonical uppercase `#RRGGBB`. */
	const val DEFAULT_ACCENT_HEX = "#35C2D6"
	const val DEFAULT_ACCENT_RGB = 0x35C2D6
	/** The default before the glass menu; see `BridgeConfig.uiStyleVersion`. */
	const val FORMER_ACCENT_HEX = "#8B5CF6"
	/** Accent gradients run from the accent a little towards white, so every accent keeps its hue. */
	private const val GRADIENT_END_AMOUNT = 0.22
	/** Accents at least this bright (0..255, perceived) carry dark texts and knobs. */
	private const val BRIGHT_ACCENT = 140
	private const val ON_BRIGHT_ACCENT_AMOUNT = 0.82
	private const val HOVER_LIGHTEN_AMOUNT = 0.18
	const val ACCENT_TRANSLUCENT_ALPHA = 0x8C

	/** The end colour of an accent gradient: [accentArgb] lightened, alpha kept. Computes; cache the result. */
	fun accentGradientEnd(accentArgb: Int): Int =
		ClientColor.argb(ClientColor.mix(accentArgb, 0xFFFFFF, GRADIENT_END_AMOUNT), accentArgb ushr 24 and 0xFF)

	/** [accentArgb] with [alpha] (0..255), e.g. for focus rings, tracks and selected surfaces. */
	fun accentTranslucent(accentArgb: Int, alpha: Int = ACCENT_TRANSLUCENT_ALPHA): Int = ClientColor.argb(accentArgb, alpha)

	/** The lighter accent of a hovered accent control, alpha kept. Computes; cache the result. */
	fun accentHover(accentArgb: Int): Int =
		ClientColor.argb(ClientColor.mix(accentArgb, 0xFFFFFF, HOVER_LIGHTEN_AMOUNT), accentArgb ushr 24 and 0xFF)

	/** What is drawn on the accent (texts, switch knobs): white, or on a bright accent a very dark shade of it. */
	fun onAccent(accentArgb: Int): Int {
		val red = accentArgb ushr 16 and 0xFF
		val green = accentArgb ushr 8 and 0xFF
		val blue = accentArgb and 0xFF
		if ((red * 299 + green * 587 + blue * 114) / 1000 < BRIGHT_ACCENT) return TEXT_WHITE
		return ClientColor.argb(ClientColor.mix(accentArgb, 0x000000, ON_BRIGHT_ACCENT_AMOUNT), 255)
	}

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
	/** Texts and knobs on the accent. */
	val onAccent: Int = XclipsenUiTokens.onAccent(accent)
	/** The lighter end of switch, slider and selection gradients. */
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
