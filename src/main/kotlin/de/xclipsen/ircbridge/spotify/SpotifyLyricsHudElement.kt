package de.xclipsen.ircbridge.spotify

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.ClientColor
import de.xclipsen.ircbridge.Tuple
import de.xclipsen.ircbridge.XclipsenAccentPalette
import de.xclipsen.ircbridge.XclipsenHudElement
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.XclipsenNebulaChrome
import de.xclipsen.ircbridge.XclipsenShapes
import de.xclipsen.ircbridge.XclipsenUiTokens
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.locale.Language
import net.minecraft.network.chat.FormattedText
import net.minecraft.util.ARGB
import net.minecraft.util.FormattedCharSequence
import org.slf4j.LoggerFactory
import java.io.IOException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * The Spotify Lyrics card. la approved a background for this HUD element (template B "Karte", 2026-12-20): a dark
 * Nebula card in the accent colour, an exception to the plain-text HUD rule, so the lyrics stay readable on any sky.
 */
internal object SpotifyLyricsHudElement : XclipsenHudElement(
	id = "spotify_lyrics",
	displayName = "Spotify Lyrics",
) {
	private val liveCard = SpotifyLyricsCard()
	private val sampleCard = SpotifyLyricsCard()

	override fun isEnabled(config: BridgeConfig): Boolean = config.spotifyLyricsModuleEnabled

	override fun shouldDraw(config: BridgeConfig): Boolean = isEnabled(config) && SpotifyLyricsFeature.shouldDraw(config)

	override fun defaultX(context: GuiGraphicsExtractor): Float = XclipsenUiTokens.SPACING_XL.toFloat()

	override fun defaultY(context: GuiGraphicsExtractor): Float = (context.guiHeight() * 0.3f).coerceAtLeast(XclipsenUiTokens.SPACING_XL.toFloat())

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return 1f to 1f
		val now = XclipsenMotion.now()
		if (example) {
			val sample = SpotifyLyricsSample.snapshot
			return sampleCard.draw(context, config, sample, SpotifyLyricsSample.positionAt(now), coverReady = false, visibility = 1f, dimAmount = 0f, paused = false, now)
		}
		val snapshot = SpotifyLyricsFeature.visibleSnapshot() ?: return liveCard.lastWidth to liveCard.lastHeight
		val timer = SpotifyLyricsFeature.pauseTimer
		return liveCard.draw(
			context,
			config,
			snapshot,
			snapshot.positionAt(now),
			SpotifyLyricsFeature.coverReady(config),
			timer.visibility(now, SpotifyLyricsFeature.hideFadeMillis(config)),
			timer.dimAmount(now, SpotifyLyricsFeature.dimFadeMillis(config)),
			timer.showsPaused(now),
			now,
		)
	}
}

/**
 * Draws one card (the live one or the HUD editor's sample) and keeps its animation state and caches. Geometry in GUI
 * pixels from the approved template: 186 wide, 6 padding; lyric mode with a 32 px cover, title and artist beside it,
 * the time top right, a 2 px accent progress bar and the lyric area below (active line centred with an accent marker);
 * the compact card (no synced lyrics) with a 48 px cover, a 1.5x title, artist, album and `m:ss / m:ss`. The two morph
 * into each other over [XclipsenMotion.SLOW_MILLIS]; a new active line scrolls in over the same time.
 *
 * Layout work (wrapping, trimming, the time labels) is cached per track, lyrics, setting and second; a frame only reads
 * the caches, positions and draws.
 */
internal class SpotifyLyricsCard {
	var lastWidth = WIDTH
		private set
	var lastHeight = 1f
		private set
	private var lastDrawMs = 0L

	// Morph between lyric mode (0) and the compact card (1).
	private var morphFrom = 0f
	private var morphTo = 0f
	private var morphStart = 0L

	// Line scroll: the active entry [lineTo], the fractional index and the scroll value the animation started from.
	private var lineTo = 0
	private var lineStart = 0L
	private var indexFrom = 0f
	private var scrollFrom = 0f

	// Caches.
	private var layout: LyricsLayout? = null
	private var layoutLyrics: NowPlayingLyrics? = null
	private var layoutDurationMs = -1L
	private var layoutTrackKey: String? = null
	private var rowTexts: Array<Array<FormattedCharSequence>> = emptyArray()
	private var header: Header? = null
	private var timeSecond = -1L
	private var timeDurationMs = -1L
	private var positionLabel: FormattedCharSequence = FormattedCharSequence.EMPTY
	private var positionLabelWidth = 0
	private var fullLabel: FormattedCharSequence = FormattedCharSequence.EMPTY
	private var fullLabelWidth = 0
	private var pausedLabel: FormattedCharSequence? = null
	private var pausedLabelWidth = 0
	private var palette: XclipsenAccentPalette? = null
	private var placeholderEnd = 0

	private class Header(
		var track: NowPlayingTrack,
		val coverOn: Boolean,
		val title: FormattedCharSequence,
		val artist: FormattedCharSequence,
		val bigTitle: FormattedCharSequence,
		val bigArtist: FormattedCharSequence,
		val album: FormattedCharSequence,
	)

	fun draw(
		context: GuiGraphicsExtractor,
		config: BridgeConfig,
		snapshot: NowPlayingSnapshot,
		positionMs: Long,
		coverReady: Boolean,
		visibility: Float,
		dimAmount: Float,
		paused: Boolean,
		now: Long,
	): Tuple<Float, Float> {
		val track = snapshot.track ?: return lastWidth to lastHeight
		val font = Minecraft.getInstance().font
		val animate = config.uiAnimationsEnabled
		val coverOn = config.spotifyLyricsShowCover
		val visibleLines = config.spotifyLyricsVisibleLines
		val areaHeight = LyricsStyle.areaHeight(visibleLines)
		val lyricsPosition = SpotifyLyricsOptions.lyricsPosition(positionMs, config.spotifyLyricsOffsetMs)
		// Shown again after a pause in drawing (hidden, another screen, the editor): no animation from stale state.
		val fresh = now - lastDrawMs > FRESH_AFTER_MS
		lastDrawMs = now

		val header = header(font, track, coverOn)
		val layout = layout(font, snapshot, track)
		val target = if (snapshot.showsLyrics && layout != null && layout.size > 0) 0f else 1f
		if (fresh) {
			morphFrom = target
			morphTo = target
			morphStart = 0L
		} else if (target != morphTo) {
			morphFrom = morph(now)
			morphTo = target
			morphStart = if (animate) now else 0L
		}
		if (layout != null && layout.size > 0) {
			val active = layout.activeIndex(lyricsPosition)
			if (fresh || active != lineTo) {
				startScroll(layout, active, animate && !fresh, now)
			}
		}
		val m = morph(now)

		val alpha = visibility * XclipsenMotion.lerp(1f, PAUSE_DIM, dimAmount)
		val accent = XclipsenUiTokens.accentPalette(config.uiAccentColor)
		if (accent !== palette) {
			palette = accent
			placeholderEnd = XclipsenUiTokens.accentTranslucent(accent.gradientEnd)
		}

		val coverSize = XclipsenMotion.lerp(COVER_LYRICS, COVER_COMPACT, m)
		val textX = if (coverOn) PAD + coverSize + COVER_TEXT_GAP else PAD
		// Without a cover the lyric header is only as tall as its two text rows.
		val headerHeight = if (coverOn) coverSize else XclipsenMotion.lerp(TEXT_HEADER_LYRICS, COVER_COMPACT, m)
		val barY = PAD + headerHeight + BAR_GAP
		val lyricFactor = 1f - m
		val height = barY + BAR_HEIGHT + 6f + (areaHeight + 4f) * lyricFactor

		context.enableScissor(0, 0, WIDTH.toInt(), ceil(height).toInt())
		XclipsenShapes.roundedRect(context, 0f, 0f, WIDTH, height, RADIUS, XclipsenMotion.fade(CARD_SURFACE, alpha))
		XclipsenShapes.roundedRectGradient(
			context, 0f, 0f, WASH_WIDTH, height, RADIUS,
			XclipsenMotion.fade(accent.glowPrimary, alpha), accent.glowPrimary and RGB_MASK,
		)
		XclipsenShapes.roundedFrame(context, 0f, 0f, WIDTH, height, RADIUS, 1f, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_BORDER, alpha))

		if (coverOn) {
			if (coverReady) {
				drawCover(context, PAD, PAD, coverSize, alpha)
			} else {
				XclipsenShapes.roundedRectGradient(
					context, PAD, PAD, PAD + coverSize, PAD + coverSize, COVER_RADIUS,
					XclipsenMotion.fade(accent.translucent, alpha), XclipsenMotion.fade(placeholderEnd, alpha),
				)
			}
		}

		updateTimeLabels(font, positionMs, track.durationMs)
		val pausedText = pausedLabel(font)
		val lyricAlpha = alpha * (1f - m * 1.6f).coerceIn(0f, 1f)
		val compactAlpha = alpha * ((m - 0.35f) / 0.65f).coerceIn(0f, 1f)
		text(context, font, header.title, textX, PAD + 5f, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, lyricAlpha)
		text(context, font, header.artist, textX, PAD + 16f, XclipsenUiTokens.NEBULA_TEXT_MUTED, lyricAlpha)
		val lyricTime = if (paused) pausedText else positionLabel
		val lyricTimeWidth = if (paused) pausedLabelWidth else positionLabelWidth
		text(context, font, lyricTime, WIDTH - PAD - lyricTimeWidth, PAD + 16f, XclipsenUiTokens.NEBULA_TEXT_MUTED, lyricAlpha)
		text(context, font, header.bigTitle, textX, PAD + 3f, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, compactAlpha, TITLE_SCALE)
		text(context, font, header.bigArtist, textX, PAD + 19f, XclipsenUiTokens.NEBULA_TEXT_PRIMARY, compactAlpha * 0.9f)
		text(context, font, header.album, textX, PAD + 29f, XclipsenUiTokens.NEBULA_TEXT_MUTED, compactAlpha)
		val compactTime = if (paused) pausedText else fullLabel
		val compactTimeWidth = if (paused) pausedLabelWidth else fullLabelWidth
		text(context, font, compactTime, WIDTH - PAD - compactTimeWidth, PAD + 40f, XclipsenUiTokens.NEBULA_TEXT_MUTED, compactAlpha)

		if (paused && dimAmount > 0f) {
			val iconAlpha = visibility * dimAmount
			if (coverOn) {
				drawPauseIcon(context, PAD + coverSize - 9f, PAD + coverSize - 10f, iconAlpha)
			} else {
				drawPauseIcon(context, WIDTH - PAD - pausedLabelWidth - PAUSE_ICON_ROOM, XclipsenMotion.lerp(PAD + 16f, PAD + 40f, m), iconAlpha)
			}
		}

		drawProgress(context, accent, barY, if (track.durationMs > 0L) (positionMs.toFloat() / track.durationMs).coerceIn(0f, 1f) else 0f, alpha)

		val lyricsHeight = areaHeight * lyricFactor
		// A song without synced lyrics: the last lines stay and fade out with the shrinking card instead of vanishing at once.
		val shownLayout = layout ?: this.layout
		if (shownLayout != null && shownLayout.size > 0 && lyricsHeight > 0.5f) {
			drawLyrics(context, font, accent, shownLayout, barY + LYRICS_TOP_GAP, areaHeight, lyricsHeight, visibleLines, lyricsPosition, alpha * lyricFactor, paused, animate, now)
		}
		context.disableScissor()

		lastWidth = WIDTH
		lastHeight = height
		return WIDTH to height
	}

	private fun morph(now: Long): Float =
		XclipsenMotion.lerp(morphFrom, morphTo, XclipsenMotion.easeOutCubic(XclipsenMotion.progress(morphStart, XclipsenMotion.SLOW_MILLIS, now)))

	private fun scrollProgress(now: Long): Float = XclipsenMotion.easeOutCubic(XclipsenMotion.progress(lineStart, XclipsenMotion.SLOW_MILLIS, now))

	/** Makes [active] the active entry; animated, the scroll starts where the running one is now, so quick lines never jump. */
	private fun startScroll(layout: LyricsLayout, active: Int, animate: Boolean, now: Long) {
		val target = active.coerceIn(0, layout.size - 1)
		if (animate && lineTo < layout.size) {
			val e = scrollProgress(now)
			indexFrom = XclipsenMotion.lerp(indexFrom, lineTo.toFloat(), e)
			scrollFrom = XclipsenMotion.lerp(scrollFrom, layout.center(lineTo), e)
			lineStart = now
		} else {
			indexFrom = target.toFloat()
			scrollFrom = layout.center(target)
			lineStart = 0L
		}
		lineTo = target
	}

	private fun drawLyrics(
		context: GuiGraphicsExtractor,
		font: Font,
		accent: XclipsenAccentPalette,
		layout: LyricsLayout,
		top: Float,
		areaHeight: Int,
		lyricsHeight: Float,
		visibleLines: Int,
		lyricsPosition: Long,
		alpha: Float,
		paused: Boolean,
		animate: Boolean,
		now: Long,
	) {
		if (alpha <= MIN_ALPHA || lineTo >= layout.size) return
		val e = scrollProgress(now)
		val index = XclipsenMotion.lerp(indexFrom, lineTo.toFloat(), e)
		val scroll = XclipsenMotion.lerp(scrollFrom, layout.center(lineTo), e)
		val anchor = top + areaHeight / 2f
		val alphas = LyricsStyle.alphas(visibleLines)
		val edge = LyricsStyle.edgeFade(visibleLines)
		val bottom = top + areaHeight

		context.enableScissor(0, floor(top).toInt(), WIDTH.toInt(), ceil(top + lyricsHeight).toInt())
		val markerTop = anchor - scroll + layout.top(lineTo) - 1f
		XclipsenShapes.roundedRect(
			context, MARKER_X, markerTop, MARKER_X + MARKER_WIDTH, markerTop + maxOf(4, layout.height(lineTo)), 0f,
			XclipsenMotion.fade(accent.accent, alpha),
		)
		val first = maxOf(0, floor(index).toInt() - alphas.size)
		val last = minOf(layout.size - 1, ceil(index).toInt() + alphas.size)
		for (entry in first..last) {
			val distance = entry - index
			val lineAlpha = LyricsStyle.alphaAt(alphas, distance) * alpha
			if (lineAlpha <= MIN_ALPHA) continue
			val y = anchor - scroll + layout.top(entry)
			if (layout.isGap(entry)) {
				val dotsAlpha = lineAlpha * edgeFade(y + 4f, top, bottom, edge)
				drawDots(context, y, dotsAlpha, entry == lineTo, layout.fraction(entry, lyricsPosition), animate && !paused, now)
				continue
			}
			val color = XclipsenMotion.lerpColor(XclipsenUiTokens.TEXT_WHITE, XclipsenUiTokens.NEBULA_TEXT_MUTED, abs(distance).coerceAtMost(1f))
			val rows = rowTexts[entry]
			for (row in rows.indices) {
				val rowY = y + row * LyricsLayout.ROW_HEIGHT
				text(context, font, rows[row], LYRICS_X, rowY, color, lineAlpha * edgeFade(rowY + 4f, top, bottom, edge))
			}
		}
		context.disableScissor()
	}

	private fun edgeFade(y: Float, top: Float, bottom: Float, edge: Float): Float =
		((y - top) / edge).coerceIn(0f, 1f) * ((bottom - y) / edge).coerceIn(0f, 1f)

	/** Three squares that light up over an instrumental gap and breathe gently while it plays. */
	private fun drawDots(context: GuiGraphicsExtractor, y: Float, alpha: Float, active: Boolean, fraction: Float, breathe: Boolean, now: Long) {
		if (alpha <= MIN_ALPHA) return
		val scale = if (active && breathe) 1f + DOT_BREATHE * (2f * XclipsenMotion.pulse(now, DOT_PULSE_MILLIS) - 1f) else 1f
		val size = DOT_SIZE * scale
		for (dot in 0 until 3) {
			val lit = if (active) (fraction * 3f - dot).coerceIn(0f, 1f) else 0f
			val dotAlpha = alpha * (0.35f + 0.65f * lit)
			val centerX = LYRICS_X + dot * DOT_SPACING + DOT_SIZE / 2f
			val centerY = y + 2f + DOT_SIZE / 2f
			val left = centerX - size / 2f
			val top = centerY - size / 2f
			XclipsenShapes.roundedRect(context, left + 1f, top + 1f, left + 1f + size, top + 1f + size, 0f, XclipsenMotion.fade(SHADOW, dotAlpha))
			XclipsenShapes.roundedRect(context, left, top, left + size, top + size, 0f, XclipsenMotion.fade(XclipsenUiTokens.TEXT_WHITE, dotAlpha))
		}
	}

	/** Two bars with a text-style shadow, drawn as shapes (no glyph icon). */
	private fun drawPauseIcon(context: GuiGraphicsExtractor, x: Float, y: Float, alpha: Float) {
		if (alpha <= MIN_ALPHA) return
		val shadow = XclipsenMotion.fade(SHADOW, alpha)
		val white = XclipsenMotion.fade(XclipsenUiTokens.TEXT_WHITE, alpha)
		XclipsenShapes.roundedRect(context, x + 1f, y + 1f, x + 3f, y + 8f, 0f, shadow)
		XclipsenShapes.roundedRect(context, x + 5f, y + 1f, x + 7f, y + 8f, 0f, shadow)
		XclipsenShapes.roundedRect(context, x, y, x + 2f, y + 7f, 0f, white)
		XclipsenShapes.roundedRect(context, x + 4f, y, x + 6f, y + 7f, 0f, white)
	}

	private fun drawProgress(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, y: Float, fraction: Float, alpha: Float) {
		val right = WIDTH - PAD
		XclipsenShapes.roundedRect(context, PAD, y, right, y + BAR_HEIGHT, 1f, XclipsenMotion.fade(XclipsenUiTokens.NEBULA_TRACK, alpha))
		if (fraction <= 0f) return
		XclipsenShapes.roundedRectGradient(
			context, PAD, y, PAD + (right - PAD) * fraction, y + BAR_HEIGHT, 1f,
			XclipsenMotion.fade(accent.accent, alpha),
			XclipsenMotion.fade(XclipsenMotion.lerpColor(accent.accent, accent.gradientEnd, fraction), alpha),
		)
	}

	private fun drawCover(context: GuiGraphicsExtractor, x: Float, y: Float, size: Float, alpha: Float) {
		if (alpha <= MIN_ALPHA) return
		val texture = SpotifyCoverDecoder.SIZE
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(x, y)
		pose.scale(size / texture)
		context.blit(RenderPipelines.GUI_TEXTURED, SpotifyLyricsFeature.COVER_TEXTURE_ID, 0, 0, 0f, 0f, texture, texture, texture, texture, ARGB.white(alpha))
		pose.popMatrix()
	}

	/** Text with the Minecraft shadow at a sub-pixel position (smooth scrolling and morphing), optionally scaled. */
	private fun text(
		context: GuiGraphicsExtractor,
		font: Font,
		text: FormattedCharSequence,
		x: Float,
		y: Float,
		color: Int,
		alpha: Float,
		scale: Float = 1f,
	) {
		if (alpha <= MIN_ALPHA) return
		val pose = context.pose()
		pose.pushMatrix()
		pose.translate(x, y)
		if (scale != 1f) pose.scale(scale)
		context.text(font, text, 0, 0, XclipsenMotion.fade(color, alpha), true)
		pose.popMatrix()
	}

	// ── Caches ──────────────────────────────────────────────────────────────

	private fun header(font: Font, track: NowPlayingTrack, coverOn: Boolean): Header {
		header?.let { cached ->
			if (cached.coverOn == coverOn && (cached.track === track || cached.track == track)) {
				// An equal track from a newer snapshot: keep the texts, compare by reference from now on.
				cached.track = track
				return cached
			}
		}
		val lyricX = if (coverOn) PAD + COVER_LYRICS + COVER_TEXT_GAP else PAD
		val compactX = if (coverOn) PAD + COVER_COMPACT + COVER_TEXT_GAP else PAD
		val lyricWidth = (WIDTH - PAD - lyricX).toInt()
		val compactWidth = (WIDTH - PAD - compactX).toInt()
		// The artist shares its row with the time: keep room for the longest time of this track and "Paused" (with the
		// pause icon beside it when there is no cover to carry it).
		val timeReserve = maxOf(font.width(formatTime(track.durationMs)), font.width(PAUSED_TEXT)) + TIME_GAP +
			if (coverOn) 0 else PAUSE_ICON_ROOM
		val title = track.title.ifEmpty { UNTITLED_TEXT }
		return Header(
			track,
			coverOn,
			visual(XclipsenNebulaChrome.trim(font, title, lyricWidth)),
			visual(XclipsenNebulaChrome.trim(font, track.artists, lyricWidth - timeReserve)),
			visual(XclipsenNebulaChrome.trim(font, title, (compactWidth / TITLE_SCALE).toInt())),
			visual(XclipsenNebulaChrome.trim(font, track.artists, compactWidth)),
			visual(XclipsenNebulaChrome.trim(font, track.album, compactWidth)),
		).also { header = it }
	}

	/** The lyric layout of [snapshot], rebuilt only when its lyrics or the track length change; null without synced lines. */
	private fun layout(font: Font, snapshot: NowPlayingSnapshot, track: NowPlayingTrack): LyricsLayout? {
		val lyrics = snapshot.lyrics
		if (lyrics.state != LyricsState.SYNCED || lyrics.lines.isEmpty()) return null
		val cached = layout
		if (cached != null && layoutDurationMs == track.durationMs && (layoutLyrics === lyrics || layoutLyrics == lyrics)) {
			layoutLyrics = lyrics
			if (layoutTrackKey != track.key) {
				layoutTrackKey = track.key
				lineTo = Int.MAX_VALUE
			}
			return cached
		}
		val built = LyricsLayout.build(lyrics.lines, track.durationMs, LYRICS_WIDTH) { font.width(it) }
		rowTexts = Array(built.size) { entry -> built.rows[entry].map(::visual).toTypedArray() }
		layout = built
		layoutLyrics = lyrics
		layoutDurationMs = track.durationMs
		layoutTrackKey = track.key
		// New lines: the next frame jumps to the active one instead of scrolling from an index of the old lyrics.
		lineTo = Int.MAX_VALUE
		return built
	}

	private fun updateTimeLabels(font: Font, positionMs: Long, durationMs: Long) {
		val second = positionMs / 1000L
		if (second == timeSecond && durationMs == timeDurationMs) return
		timeSecond = second
		timeDurationMs = durationMs
		val position = formatTime(positionMs)
		positionLabel = visual(position)
		positionLabelWidth = font.width(position)
		val full = if (durationMs > 0L) "$position / ${formatTime(durationMs)}" else position
		fullLabel = visual(full)
		fullLabelWidth = font.width(full)
	}

	private fun pausedLabel(font: Font): FormattedCharSequence =
		pausedLabel ?: visual(PAUSED_TEXT).also {
			pausedLabel = it
			pausedLabelWidth = font.width(PAUSED_TEXT)
		}

	private fun visual(text: String): FormattedCharSequence = Language.getInstance().getVisualOrder(FormattedText.of(text))

	companion object {
		const val WIDTH = 186f
		private const val PAD = 6f
		private const val RADIUS = XclipsenUiTokens.RADIUS_CONTROL.toFloat()
		private const val COVER_LYRICS = 32f
		private const val COVER_COMPACT = 48f
		/** Title and artist rows of the lyric header without a cover. */
		private const val TEXT_HEADER_LYRICS = 26f
		private const val COVER_RADIUS = 3f
		private const val COVER_TEXT_GAP = 7f
		private const val BAR_GAP = 5f
		private const val BAR_HEIGHT = 2f
		/** From the progress bar to the top of the lyric area. */
		private const val LYRICS_TOP_GAP = 8f
		private const val LYRICS_X = 13f
		private const val LYRICS_WIDTH = 160
		private const val MARKER_X = 7f
		private const val MARKER_WIDTH = 2f
		private const val TITLE_SCALE = 1.5f
		private const val TIME_GAP = 4
		/** The pause icon (two bars and their shadow) and its gap to the "Paused" label. */
		private const val PAUSE_ICON_ROOM = 10
		/** The card's alpha while paused. */
		private const val PAUSE_DIM = 0.55f
		private const val DOT_SIZE = 2f
		private const val DOT_SPACING = 4f
		private const val DOT_BREATHE = 0.15f
		private const val DOT_PULSE_MILLIS = 1_600L
		private const val MIN_ALPHA = 0.02f
		/** The accent wash fades out across the card's left part. */
		private const val WASH_WIDTH = 110f
		private const val FRESH_AFTER_MS = 500L
		private const val RGB_MASK = 0xFFFFFF
		private const val PAUSED_TEXT = "Paused"
		private const val UNTITLED_TEXT = "Unknown title"
		/**
		 * The Nebula window surface, more opaque than the ClickGUI window (0xE0 instead of 0xC7) so the lyrics stay
		 * readable over a bright sky or snow.
		 */
		private val CARD_SURFACE = ClientColor.argb(XclipsenUiTokens.NEBULA_WINDOW, 0xE0)
		/** The pause bars' and dots' shadow, darkened like Minecraft's text shadow. */
		private val SHADOW = ARGB.scaleRGB(XclipsenUiTokens.TEXT_WHITE, 0.25f)
	}
}

/** The invented song the HUD editor shows (never real lyrics); its lines live in a resource. */
internal object SpotifyLyricsSample {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/spotify")
	private const val RESOURCE = "/assets/xclipsen/data/spotify-lyrics-sample.txt"
	const val DURATION_MS = 62_000L

	val snapshot: NowPlayingSnapshot by lazy {
		val lines = try {
			SpotifyLyricsSample::class.java.getResourceAsStream(RESOURCE)?.use { parseLines(it.readBytes().toString(Charsets.UTF_8)) }.orEmpty()
		} catch (exception: IOException) {
			LOGGER.warn("Could not read the Spotify Lyrics sample song", exception)
			emptyList()
		}
		NowPlayingSnapshot(
			pid = 1L,
			writtenAtMs = 0L,
			track = NowPlayingTrack("sample", "Lichterkette", "Mira Kale", "Nachtbus", DURATION_MS, null),
			playback = NowPlayingPlayback(playing = true, positionMs = 0L, positionAtMs = 0L, remote = false, positionReliable = true),
			lyrics = NowPlayingLyrics(if (lines.isEmpty()) LyricsState.NONE else LyricsState.SYNCED, lines),
		)
	}

	/** The song loops in the editor. */
	fun positionAt(nowMs: Long): Long = Math.floorMod(nowMs, DURATION_MS)

	/** `<ms>|<text>` per line, `#` comments; sanitised like Spotifast's lines. */
	fun parseLines(text: String): List<LyricLine> = text.lineSequence()
		.filter { it.isNotBlank() && !it.startsWith("#") }
		.mapNotNull { line ->
			val at = line.substringBefore('|').trim().toLongOrNull() ?: return@mapNotNull null
			LyricLine(at, NowPlayingParser.sanitizeText(line.substringAfter('|', "")))
		}
		.toList()
}
