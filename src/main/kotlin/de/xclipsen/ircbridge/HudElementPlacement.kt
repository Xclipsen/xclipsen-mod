package de.xclipsen.ircbridge

import kotlin.math.abs

/** What the place of a HUD element is measured from on one axis, so it stays there when the window changes its size. */
enum class HudAnchor {
	START,
	CENTER,
	END;

	/** How far a place set on [from] GUI pixels moves on [to] GUI pixels. */
	fun shift(from: Int, to: Int): Float = when (this) {
		START -> 0f
		CENTER -> Math.floorDiv(to - from, 2).toFloat()
		END -> (to - from).toFloat()
	}

	companion object {
		/** The edge or the middle of the [screen] an element of [size] pixels at [start] is closest to. */
		fun nearest(start: Float, size: Float, screen: Int): HudAnchor {
			val toStart = abs(start)
			val toEnd = abs(screen - start - size)
			val toCenter = abs(start + size / 2f - screen / 2f)
			return when {
				toCenter < toStart && toCenter < toEnd -> CENTER
				toEnd < toStart -> END
				else -> START
			}
		}
	}
}

/**
 * Where the player put a HUD element, as saved in `BridgeConfig.hudElements`. Only the HUD editor changes it; what a smaller
 * window makes of it is worked out per frame ([showOn]) and never written back.
 */
class HudElementPlacement() {
	@JvmField var x: Float = -1f
	@JvmField var y: Float = -1f
	@JvmField var scale: Float = 1f
	/** The GUI size [x] and [y] were set on; 0 in a config from before the anchors. */
	@JvmField var screenWidth: Int = 0
	@JvmField var screenHeight: Int = 0
	@JvmField var anchorX: HudAnchor? = null
	@JvmField var anchorY: HudAnchor? = null

	constructor(x: Float, y: Float, scale: Float) : this() {
		this.x = x
		this.y = y
		this.scale = scale
	}

	fun isValid(): Boolean = x.isFinite() && y.isFinite() && x >= 0f && y >= 0f

	/** False for a place from before the anchors: it is shown as it is, from the top left, until [anchorTo]. */
	fun isAnchored(): Boolean = screenWidth > 0 && screenHeight > 0 && anchorX != null && anchorY != null

	/** Says that [x] and [y] belong to this GUI size, with the element [width] x [height] pixels large before scaling. */
	fun anchorTo(guiWidth: Int, guiHeight: Int, width: Float, height: Float) {
		screenWidth = guiWidth
		screenHeight = guiHeight
		anchorX = HudAnchor.nearest(x, width * safeScale(scale), guiWidth)
		anchorY = HudAnchor.nearest(y, height * safeScale(scale), guiHeight)
	}

	/** Writes the place on a screen of this GUI size into [shown], without keeping it on the screen yet. */
	fun showOn(guiWidth: Int, guiHeight: Int, shown: HudPosition) {
		val anchored = isAnchored()
		shown.x = x + if (anchored) anchorX!!.shift(screenWidth, guiWidth) else 0f
		shown.y = y + if (anchored) anchorY!!.shift(screenHeight, guiHeight) else 0f
		shown.scale = safeScale(scale)
	}

	fun copy(): HudElementPlacement = HudElementPlacement(x, y, scale).also {
		it.screenWidth = screenWidth
		it.screenHeight = screenHeight
		it.anchorX = anchorX
		it.anchorY = anchorY
	}

	companion object {
		const val MIN_SCALE = 0.5f
		const val MAX_SCALE = 4f

		fun safeScale(scale: Float): Float = if (scale.isFinite()) scale.coerceIn(MIN_SCALE, MAX_SCALE) else 1f
	}
}

/** Where a HUD element is on the screen right now. */
class HudPosition {
	var x: Float = 0f
		internal set
	var y: Float = 0f
		internal set
	var scale: Float = 1f
		internal set

	/** Keeps an element of [width] x [height] pixels (before scaling) on the screen, at the top left if it is too large. */
	internal fun keepOn(guiWidth: Int, guiHeight: Int, width: Float, height: Float) {
		x = x.coerceIn(0f, (guiWidth - width * scale).coerceAtLeast(0f))
		y = y.coerceIn(0f, (guiHeight - height * scale).coerceAtLeast(0f))
	}
}
