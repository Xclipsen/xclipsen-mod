package de.xclipsen.ircbridge

import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.random.Random

/**
 * The Nebula ("Purple Sky") screen backdrop, drawn at the start of a screen's `extractRenderState` over the vanilla
 * menu blur, which stays and follows the vanilla blurriness option: a translucent dark-violet wash, three soft glows
 * (two in the accent, one in the fixed deep violet) and about [STAR_COUNT] one-pixel stars.
 *
 * Per frame it costs one fill, three glow fans of fixed size and two cached star batches. Star positions are
 * computed once per screen size and GUI scale from a fixed seed, so they do not jump between frames or reopenings.
 */
object XclipsenNebulaBackdrop {
	const val STAR_COUNT = 40

	private var cachedWidth = -1
	private var cachedHeight = -1
	private var cachedScale = -1
	private var brightStars = XclipsenShapeSpans()
	private var dimStars = XclipsenShapeSpans()

	/** Draws the backdrop over the whole [width] x [height] GUI area with glows in [accent]. */
	fun draw(context: GuiGraphicsExtractor, width: Int, height: Int, accent: XclipsenAccentPalette) {
		if (width <= 0 || height <= 0) return
		context.fill(0, 0, width, height, XclipsenUiTokens.NEBULA_BACKDROP)

		val w = width.toFloat()
		val h = height.toFloat()
		val reach = maxOf(w, h)
		XclipsenShapes.radialGlow(context, w * 0.18f, h * 0.22f, reach * 0.42f, reach * 0.34f, accent.glowPrimary)
		XclipsenShapes.radialGlow(context, w * 0.84f, h * 0.80f, reach * 0.38f, reach * 0.30f, accent.glowSecondary)
		XclipsenShapes.radialGlow(context, w * 0.55f, h * 0.45f, reach * 0.30f, reach * 0.22f, XclipsenUiTokens.NEBULA_GLOW_DEEP)

		val scale = XclipsenShapes.pixelScale()
		if (width != cachedWidth || height != cachedHeight || scale != cachedScale) rebuildStars(width, height, scale)
		XclipsenShapes.submitCached(context, brightStars, scale, XclipsenUiTokens.NEBULA_STAR)
		XclipsenShapes.submitCached(context, dimStars, scale, XclipsenUiTokens.NEBULA_STAR_DIM)
	}

	/** New builders instead of reusing the old ones: last frame's render states may still hold their arrays. */
	private fun rebuildStars(width: Int, height: Int, scale: Int) {
		cachedWidth = width
		cachedHeight = height
		cachedScale = scale
		val random = Random(STAR_SEED)
		val pixelWidth = width * scale
		val pixelHeight = height * scale
		val bright = XclipsenShapeSpans().reset()
		val dim = XclipsenShapeSpans().reset()
		repeat(STAR_COUNT) { index ->
			val x = random.nextInt(pixelWidth)
			val y = random.nextInt(pixelHeight)
			// One star in four is bright; the rest are dim, so the sky stays quiet behind the window.
			(if (index % 4 == 0) bright else dim).add(x, y, x + 1, y + 1)
		}
		brightStars = bright
		dimStars = dim
	}

	private const val STAR_SEED = 0x5EB1A
}
