package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.cursor.CursorType
import com.mojang.blaze3d.platform.cursor.CursorTypes
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.abs

/**
 * What can be dragged to another size in the menu, kept in [BridgeConfig.menuLayout] under [key] for every page; without
 * an entry the default counts. Width and height are GUI pixels, the dividers shares of the space they divide. A narrow
 * window stacks its areas and has dividers of its own.
 */
enum class MenuDimension(val key: String, val min: Double, val max: Double) {
	WIDTH("width", 320.0, 4000.0),
	HEIGHT("height", 220.0, 4000.0),
	LIST("list", 0.15, 0.6),
	FORM("form", 0.15, 0.75),
	STACKED_LIST("stackedList", 0.15, 0.7),
	STACKED_FORM("stackedForm", 0.15, 0.75);

	fun of(layout: Map<String, Double>): Double? = layout[key]

	companion object {
		/** Only known keys with a finite value, each within its range. */
		fun normalize(layout: Map<String, Double?>?): MutableMap<String, Double> {
			val result = LinkedHashMap<String, Double>()
			if (layout == null) return result
			for (dimension in entries) {
				val value = layout[dimension.key]?.takeIf(Double::isFinite) ?: continue
				result[dimension.key] = value.coerceIn(dimension.min, dimension.max)
			}
			return result
		}

		/**
		 * The window size for a pointer that holds its edge: the window stays centred, so both sides move. Dragged to the
		 * edge of the screen ([available] is the room there) the window fills every screen, also a larger one later.
		 */
		fun windowSize(pointer: Double, screen: Int, available: Int, dimension: MenuDimension): Double {
			val size = abs(pointer - screen / 2.0) * 2
			return if (size >= available) dimension.max else size.coerceIn(dimension.min, dimension.max)
		}
	}
}

/**
 * The edges, corners and dividers of a menu window as handles: dragging one changes its [MenuDimension] at once for
 * every page, a double-click goes back to the default. The screen lays its handles out with its geometry and passes the
 * left button on before anything else.
 */
internal class XclipsenMenuGrips(private val host: Host) {
	interface Host {
		/** The sizes in the config the screen shows; changed here. */
		val layout: MutableMap<String, Double>

		fun relayout()

		/** The drag ended: keep the sizes. */
		fun saveLayout()
	}

	/** A change of one dimension by the pointer: [value] of its position along the axis. */
	class Axis(val dimension: MenuDimension, val value: (Double) -> Double)

	private class Grip(val area: XclipsenPickerBounds, val x: Axis?, val y: Axis?, val window: Boolean) {
		val cursor: CursorType = if (x != null && y != null) CursorTypes.RESIZE_ALL else if (x != null) CursorTypes.RESIZE_EW else CursorTypes.RESIZE_NS

		fun sameAs(other: Grip): Boolean = x?.dimension == other.x?.dimension && y?.dimension == other.y?.dimension
	}

	private val grips = ArrayList<Grip>()
	private var window = XclipsenPickerBounds(0, 0, 0, 0)
	private var held: Grip? = null
	private var moved = false

	val isHeld: Boolean get() = held != null

	fun clear() = grips.clear()

	/** Starts the handles of a new geometry with those of the window itself: its corners, sides, top and bottom. */
	fun layoutWindow(screenWidth: Int, screenHeight: Int, window: XclipsenPickerBounds) {
		grips.clear()
		this.window = window
		val margin = XclipsenNebulaChrome.margin(screenWidth, screenHeight)
		val x = Axis(MenuDimension.WIDTH) { MenuDimension.windowSize(it, screenWidth, screenWidth - margin * 2, MenuDimension.WIDTH) }
		val y = Axis(MenuDimension.HEIGHT) { MenuDimension.windowSize(it, screenHeight, screenHeight - margin * 2, MenuDimension.HEIGHT) }
		for (cornerX in intArrayOf(window.left, window.right)) for (cornerY in intArrayOf(window.top, window.bottom)) {
			grips += Grip(XclipsenPickerBounds(cornerX - CORNER, cornerY - CORNER, cornerX + CORNER, cornerY + CORNER), x, y, window = true)
		}
		for (side in intArrayOf(window.left, window.right)) {
			grips += Grip(XclipsenPickerBounds(side - EDGE, window.top, side + EDGE, window.bottom), x, null, window = true)
		}
		for (side in intArrayOf(window.top, window.bottom)) {
			grips += Grip(XclipsenPickerBounds(window.left, side - EDGE, window.right, side + EDGE), null, y, window = true)
		}
	}

	/** A divider in the gap [area]: a [vertical] one is dragged left and right, the other up and down. */
	fun addDivider(area: XclipsenPickerBounds, vertical: Boolean, axis: Axis) {
		grips += Grip(area, axis.takeIf { vertical }, axis.takeUnless { vertical }, window = false)
	}

	private fun at(mouseX: Double, mouseY: Double): Grip? = grips.firstOrNull { it.area.contains(mouseX.toInt(), mouseY.toInt()) }

	fun hits(mouseX: Double, mouseY: Double): Boolean = at(mouseX, mouseY) != null

	/** A left press; [doubled]: back to the default size. */
	fun press(mouseX: Double, mouseY: Double, doubled: Boolean): Boolean {
		val grip = at(mouseX, mouseY) ?: return false
		if (!doubled) {
			held = grip
			moved = false
			return true
		}
		held = null
		for (axis in listOfNotNull(grip.x, grip.y)) host.layout.remove(axis.dimension.key)
		host.relayout()
		host.saveLayout()
		return true
	}

	fun drag(mouseX: Double, mouseY: Double): Boolean {
		val grip = held ?: return false
		moved = true
		grip.x?.let { set(it, mouseX) }
		grip.y?.let { set(it, mouseY) }
		host.relayout()
		return true
	}

	private fun set(axis: Axis, pointer: Double) {
		host.layout[axis.dimension.key] = axis.value(pointer).coerceIn(axis.dimension.min, axis.dimension.max)
	}

	fun release(): Boolean {
		if (held == null) return false
		held = null
		if (moved) host.saveLayout()
		return true
	}

	/** A short bar in every divider and, under the pointer or held, the handle in the accent color with its cursor. */
	fun draw(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, enabled: Boolean) {
		val holding = held
		val active = if (holding != null) grips.firstOrNull(holding::sameAs) else if (enabled) at(mouseX.toDouble(), mouseY.toDouble()) else null
		if (active != null) context.requestCursor(active.cursor)
		for (index in grips.indices) {
			val grip = grips[index]
			if (!grip.window) drawBar(context, grip, if (grip === active) accent.accent else XclipsenUiTokens.NEBULA_BORDER_STRONG)
		}
		if (active == null || !active.window) return
		if (active.x != null) for (side in intArrayOf(window.left, window.right - 1)) {
			context.fill(side, window.top + XclipsenUiTokens.RADIUS_WINDOW, side + 1, window.bottom - XclipsenUiTokens.RADIUS_WINDOW, accent.accent)
		}
		if (active.y != null) for (side in intArrayOf(window.top, window.bottom - 1)) {
			context.fill(window.left + XclipsenUiTokens.RADIUS_WINDOW, side, window.right - XclipsenUiTokens.RADIUS_WINDOW, side + 1, accent.accent)
		}
	}

	private fun drawBar(context: GuiGraphicsExtractor, grip: Grip, color: Int) {
		val centerX = (grip.area.left + grip.area.right) / 2
		val centerY = (grip.area.top + grip.area.bottom) / 2
		if (grip.x != null) {
			context.fill(centerX, centerY - BAR / 2, centerX + 2, centerY + BAR / 2, color)
		} else {
			context.fill(centerX - BAR / 2, centerY - 1, centerX + BAR / 2, centerY + 1, color)
		}
	}

	private companion object {
		/** How far from the window's edge a press still takes it, to both sides. */
		const val EDGE = 3
		const val CORNER = 7
		const val BAR = 18
	}
}
