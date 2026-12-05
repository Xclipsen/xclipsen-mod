package de.xclipsen.ircbridge

/** Monochrome UI palette: near-black surfaces, grey layers, and a light grey accent for focus and active state. */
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
}
