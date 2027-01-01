package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.minigame.client.MinigameController
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen

/** The tabs of the Xclipsen menu: every editor is one click away, and the bar shows where you are. */
enum class XclipsenMenuTab(val label: String) {
	MODULES("Modules"),
	WAYPOINTS("Waypoints"),
	ESP("ESP"),
	DAILIES("Dailies"),
	PROFILES("Profiles"),
	EFFECTS("Effects"),
	MACROS("Macros"),
	GAMES("Games"),
	HUD("HUD"),
	;

	/** Why the tab cannot open now, or null. */
	internal fun blockedReason(mod: XclipsenIrcBridgeClient): String? =
		if (this == DAILIES) DailiesFeature.openBlockedReason(mod.config()) else null

	/** Opens the tab's screen with [parent] to go back to; [MODULES] is the menu itself. */
	internal fun open(mod: XclipsenIrcBridgeClient, parent: Screen?) {
		when (this) {
			MODULES -> mod.openMenu(parent)
			WAYPOINTS -> mod.openWaypointEditorScreen(parent)
			ESP -> mod.openEspEditorScreen(parent)
			DAILIES -> mod.openDailiesScreen(parent)
			PROFILES -> mod.openProfilesEditorScreen(parent)
			EFFECTS -> mod.openSoundManagerScreen(parent)
			MACROS -> mod.openMacroLauncherScreen(parent)
			GAMES -> MinigameController.openHub(parent)
			HUD -> mod.openHudEditorScreen(parent)
		}
	}

	companion object {
		/** The tab that edits what [section] is about; null for a module without an editor of its own. */
		internal fun of(section: ConfigSection?): XclipsenMenuTab? = when (section) {
			ConfigSection.WAYPOINTS -> WAYPOINTS
			ConfigSection.CUSTOM_ESP -> ESP
			ConfigSection.DAILIES -> DAILIES
			ConfigSection.PROFILES -> PROFILES
			ConfigSection.SOUND_MANAGER, ConfigSection.PARTICLE_MANAGER -> EFFECTS
			ConfigSection.MINIGAMES -> GAMES
			else -> null
		}
	}
}

/**
 * The bar at the top of the menu window: the accent dot with the mod's name (where there is room) and the tabs. Laid out
 * once per window size, drawn and hit-tested from cached positions. The tabs themselves are the hover and click targets.
 */
internal class XclipsenMenuBar(private val font: Font) {
	private val tabs = XclipsenMenuTab.entries
	private val lefts = IntArray(tabs.size)
	private val rights = IntArray(tabs.size)
	private val labels = Array(tabs.size) { "" }
	private var left = 0
	private var top = 0
	private var right = 0
	private var showBrand = false
	private var textPad = 0

	/** The end of the last tab; the space up to the window's edge is free, e.g. for a short note. */
	val tabsRight: Int get() = rights.last()

	fun layout(window: XclipsenPickerBounds) {
		left = window.left
		top = window.top
		right = window.right
		val texts = tabs.sumOf { font.width(it.label) }
		val brand = BRAND_TEXT + font.width(BRAND) + BRAND_GAP
		val width = right - left - EDGE * 2
		showBrand = width >= brand + texts + tabs.size * TEXT_PAD * 2
		val room = width - if (showBrand) brand else 0
		textPad = ((room - texts) / (tabs.size * 2)).coerceIn(MIN_TEXT_PAD, TEXT_PAD)
		val fits = texts + tabs.size * textPad * 2 <= room
		var x = left + EDGE + if (showBrand) brand else 0
		for ((index, tab) in tabs.withIndex()) {
			// Only in a tiny window: equal widths with trimmed labels, so every tab stays reachable.
			val tabWidth = if (fits) font.width(tab.label) + textPad * 2 else room / tabs.size
			labels[index] = XclipsenNebulaChrome.trim(font, tab.label, tabWidth - MIN_TEXT_PAD)
			lefts[index] = x
			rights[index] = x + tabWidth
			x += tabWidth
		}
	}

	fun draw(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, active: XclipsenMenuTab, hover: XclipsenMotionSlot, focused: XclipsenMenuTab?) {
		val textY = top + (HEIGHT - font.lineHeight) / 2 + 1
		if (showBrand) {
			XclipsenShapes.disc(context, left + EDGE + 6f, top + HEIGHT / 2f, 3f, accent.accent)
			context.text(font, BRAND, left + EDGE + BRAND_TEXT, textY, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, false)
		}
		for (index in tabs.indices) {
			val tab = tabs[index]
			val isActive = tab == active
			val hoverAmount = hover.amount(tab)
			if (isActive) {
				XclipsenShapes.roundedRect(context, lefts[index], top + TAB_INSET, rights[index], top + HEIGHT - TAB_INSET, XclipsenUiTokens.RADIUS_CONTROL, accent.selectedSurface)
			} else if (hoverAmount > 0f) {
				XclipsenShapes.roundedRect(context, lefts[index], top + TAB_INSET, rights[index], top + HEIGHT - TAB_INSET, XclipsenUiTokens.RADIUS_CONTROL, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_CARD_HOVER, hoverAmount))
			}
			val color = if (isActive || hoverAmount > 0f) XclipsenUiTokens.NEBULA_TEXT_PRIMARY else XclipsenUiTokens.NEBULA_TEXT_MUTED
			context.text(font, labels[index], (lefts[index] + rights[index] - font.width(labels[index])) / 2 + 1, textY, color, false)
			if (tab == focused) XclipsenNebulaControls.drawFocus(context, lefts[index], top + TAB_INSET, rights[index], top + HEIGHT - TAB_INSET, XclipsenUiTokens.RADIUS_CONTROL, accent)
		}
		context.fill(left, top + HEIGHT, right, top + HEIGHT + 1, XclipsenUiTokens.NEBULA_DIVIDER)
	}

	fun targetAt(mouseX: Int, mouseY: Int): XclipsenMenuTab? {
		if (mouseY < top + TAB_INSET || mouseY >= top + HEIGHT - TAB_INSET) return null
		for (index in tabs.indices) if (mouseX >= lefts[index] && mouseX < rights[index]) return tabs[index]
		return null
	}

	companion object {
		const val HEIGHT = 30
		private const val TAB_INSET = 7
		private const val EDGE = 8
		private const val TEXT_PAD = 8
		private const val MIN_TEXT_PAD = 3
		private const val BRAND = "Xclipsen"
		private const val BRAND_TEXT = 14
		private const val BRAND_GAP = 10
	}
}
