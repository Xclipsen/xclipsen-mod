package de.xclipsen.ircbridge

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier

/** The 9x9 Nebula pixel icons, in atlas order (see the icon masks in `docs/nebula-ui-plan.md`). */
enum class XclipsenIcon {
	MINING,
	GARDEN,
	GALATEA,
	SAFARI,
	DUNGEON,
	SKYBLOCK,
	VISUALS,
	CONTROLS,
	SOCIAL,
	SYSTEM,
	HUD_EDITOR,

	// Control masks of the Nebula sub-screens (header, list and footer buttons).
	BACK,
	PLUS,
	TRASH,
	CHEVRON_UP,
	CHEVRON_DOWN,
	/** A collapsed tree row (its expanded state is [CHEVRON_DOWN]). */
	CHEVRON_RIGHT,
	/** The mark of a checked list checkbox. */
	CHECK,
	MAP,
	SHARE,
	/** A location, e.g. the island a list shows. */
	PIN,
	/** A funnel: what a list shows, e.g. the Dailies filter. */
	FILTER,
	/** A small cross that takes an entry away, e.g. on a chip. */
	CROSS,
	/** A favorite. */
	STAR,
}

/**
 * Draws [XclipsenIcon]s from `textures/gui/nebula_icons.png`, a white-on-transparent strip of 9x9 masks. The texture
 * colour is multiplied by the tint, so one mask serves every state (muted, hover, accent, disabled).
 */
object XclipsenIcons {
	const val SIZE = XclipsenUiTokens.NEBULA_ICON_SIZE

	private val ATLAS: Identifier = Identifier.fromNamespaceAndPath("xclipsen", "textures/gui/nebula_icons.png")
	private val ATLAS_WIDTH = SIZE * XclipsenIcon.entries.size

	/** Draws [icon] with its top-left corner at ([x], [y]), tinted with [argbTint] and enlarged by a whole [scale]. */
	fun draw(graphics: GuiGraphicsExtractor, icon: XclipsenIcon, x: Int, y: Int, argbTint: Int, scale: Int = 1) {
		val size = SIZE * scale.coerceAtLeast(1)
		graphics.blit(
			RenderPipelines.GUI_TEXTURED,
			ATLAS,
			x,
			y,
			(icon.ordinal * SIZE).toFloat(),
			0f,
			size,
			size,
			SIZE,
			SIZE,
			ATLAS_WIDTH,
			SIZE,
			argbTint,
		)
	}
}
