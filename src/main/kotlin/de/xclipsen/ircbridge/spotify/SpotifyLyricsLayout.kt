package de.xclipsen.ircbridge.spotify

import de.xclipsen.ircbridge.XclipsenMotion
import kotlin.math.abs
import kotlin.math.roundToInt

/** Ranges and defaults of the Spotify Lyrics settings, shared by the config normalisation and the ClickGUI. */
internal object SpotifyLyricsOptions {
	const val MIN_OFFSET_MS = -2_000
	const val MAX_OFFSET_MS = 2_000
	const val OFFSET_STEP_MS = 50
	const val DEFAULT_VISIBLE_LINES = 5
	val VISIBLE_LINE_CHOICES: List<Int> = listOf(3, 5, 7)

	/** Built-in lead: a line lights up this much before its time stamp, so it reads as on time. */
	const val LEAD_MS = 100L

	fun normalizeOffset(value: Int): Int {
		val clamped = value.coerceIn(MIN_OFFSET_MS, MAX_OFFSET_MS)
		return (clamped.toDouble() / OFFSET_STEP_MS).roundToInt() * OFFSET_STEP_MS
	}

	fun normalizeVisibleLines(value: Int): Int = VISIBLE_LINE_CHOICES.minBy { abs(it - value) }

	/** The time the lyrics are matched against: the song position plus the lead and the user's offset (positive = earlier). */
	fun lyricsPosition(positionMs: Long, offsetMs: Int): Long = positionMs + LEAD_MS + offsetMs

	fun offsetText(value: Int): String = if (value > 0) "+$value ms" else "$value ms"
}

/** A song time as `m:ss`, from an hour on `h:mm:ss`. */
internal fun formatTime(millis: Long): String {
	val totalSeconds = millis.coerceAtLeast(0L) / 1000L
	val hours = totalSeconds / 3600L
	val minutes = totalSeconds / 60L % 60L
	val seconds = totalSeconds % 60L
	val secondsText = if (seconds < 10L) "0$seconds" else seconds.toString()
	if (hours == 0L) return "$minutes:$secondsText"
	return "$hours:${if (minutes < 10L) "0$minutes" else minutes.toString()}:$secondsText"
}

/** Greedy word wrap for one lyric line; [measure] returns the drawn width of a string (the Minecraft font in game). */
internal object LyricsWrap {
	const val ELLIPSIS = "..."

	/**
	 * [text] split into rows no wider than [maxWidth]: whole words first, a word wider than a row is broken by
	 * characters. More than [maxRows] rows are cut, the last kept row then ends in [ELLIPSIS].
	 */
	fun wrap(text: String, maxWidth: Int, maxRows: Int, measure: (String) -> Int): List<String> {
		if (text.isEmpty()) return emptyList()
		val rows = ArrayList<String>(2)
		var current = ""
		for (word in text.split(' ')) {
			if (word.isEmpty()) continue
			val candidate = if (current.isEmpty()) word else "$current $word"
			if (measure(candidate) <= maxWidth) {
				current = candidate
				continue
			}
			if (current.isNotEmpty()) rows += current
			current = word
			// A single word wider than the row: break it by characters.
			while (measure(current) > maxWidth && current.length > 1) {
				val cut = fittingPrefix(current, maxWidth, measure)
				rows += current.substring(0, cut)
				current = current.substring(cut)
			}
		}
		if (current.isNotEmpty()) rows += current
		if (rows.size <= maxRows) return rows
		val kept = ArrayList(rows.subList(0, maxRows))
		kept[maxRows - 1] = ellipsize(kept[maxRows - 1], maxWidth, measure)
		return kept
	}

	/** The longest prefix length (at least one character, never splitting a surrogate pair) that fits [maxWidth]. */
	private fun fittingPrefix(text: String, maxWidth: Int, measure: (String) -> Int): Int {
		var end = if (Character.isHighSurrogate(text[0]) && text.length > 1) 2 else 1
		while (end < text.length) {
			val next = if (Character.isHighSurrogate(text[end]) && end + 1 < text.length) end + 2 else end + 1
			if (measure(text.substring(0, next)) > maxWidth) break
			end = next
		}
		return end
	}

	private fun ellipsize(row: String, maxWidth: Int, measure: (String) -> Int): String {
		var end = row.length
		while (end > 0 && measure(row.substring(0, end).trimEnd() + ELLIPSIS) > maxWidth) {
			end--
			if (end > 0 && Character.isLowSurrogate(row[end]) && Character.isHighSurrogate(row[end - 1])) end--
		}
		return row.substring(0, end).trimEnd() + ELLIPSIS
	}
}

/**
 * The lyric lines of one track laid out for the card: each line's wrapped rows, its block height and the running offset
 * of every block, so the renderer positions a line with one array read. Built once per lyrics and width (never per
 * frame). A song whose first line comes late gets an intro gap at 0 (shown as dots).
 */
internal class LyricsLayout private constructor(
	private val atMs: LongArray,
	/** The wrapped rows per entry; empty for an instrumental gap. */
	val rows: List<List<String>>,
	private val heights: IntArray,
	private val offsets: IntArray,
	private val durationMs: Long,
) {
	val size: Int get() = atMs.size

	fun isGap(index: Int): Boolean = rows[index].isEmpty()

	fun height(index: Int): Int = heights[index]

	/** The top of [index]'s block, relative to the first block. */
	fun top(index: Int): Int = offsets[index]

	/** The middle of [index]'s block, relative to the first block: the scroll value that centres it. */
	fun center(index: Int): Float = offsets[index] + heights[index] / 2f

	/** The entry sung at [lyricsPositionMs] (see [SpotifyLyricsOptions.lyricsPosition]); the first one before it starts. */
	fun activeIndex(lyricsPositionMs: Long): Int {
		var low = 0
		var high = atMs.size - 1
		var found = 0
		while (low <= high) {
			val mid = (low + high) ushr 1
			if (atMs[mid] <= lyricsPositionMs) {
				found = mid
				low = mid + 1
			} else {
				high = mid - 1
			}
		}
		return found
	}

	/** How far [lyricsPositionMs] is through entry [index] (0..1), until the next entry or the end of the song. */
	fun fraction(index: Int, lyricsPositionMs: Long): Float {
		val start = atMs[index]
		val end = if (index + 1 < atMs.size) atMs[index + 1] else durationMs
		if (end <= start) return 1f
		return ((lyricsPositionMs - start).toFloat() / (end - start)).coerceIn(0f, 1f)
	}

	companion object {
		const val ROW_HEIGHT = 10
		const val GAP_HEIGHT = 8
		const val LINE_SPACING = 3
		/** A taller block is cut with an ellipsis; four rows still fit the three-line view. */
		const val MAX_ROWS = 4
		/** The first line must start this late for an intro gap; an earlier one is simply shown from the start. */
		const val INTRO_MIN_MS = 1_500L

		fun build(lines: List<LyricLine>, durationMs: Long, maxWidth: Int, measure: (String) -> Int): LyricsLayout {
			val intro = lines.isNotEmpty() && lines[0].text.isNotEmpty() && lines[0].atMs >= INTRO_MIN_MS
			val count = lines.size + if (intro) 1 else 0
			val atMs = LongArray(count)
			val rows = ArrayList<List<String>>(count)
			val heights = IntArray(count)
			val offsets = IntArray(count)
			var index = 0
			if (intro) {
				rows.add(emptyList())
				index++
			}
			for (line in lines) {
				atMs[index] = line.atMs
				rows.add(LyricsWrap.wrap(line.text, maxWidth, MAX_ROWS, measure))
				index++
			}
			var offset = 0
			for (entry in 0 until count) {
				heights[entry] = if (rows[entry].isEmpty()) GAP_HEIGHT else rows[entry].size * ROW_HEIGHT
				offsets[entry] = offset
				offset += heights[entry] + LINE_SPACING
			}
			return LyricsLayout(atMs, rows, heights, offsets, durationMs)
		}
	}
}

/**
 * The lyric view's look per "Visible Lines" choice: how opaque a line is at a distance from the active one (the
 * active line 1, fading outwards, 0 at one line beyond the view so lines scroll in and out invisibly) and the height
 * of the lyric area.
 */
internal object LyricsStyle {
	private val ALPHA_3 = floatArrayOf(1f, 0.5f, 0f)
	private val ALPHA_5 = floatArrayOf(1f, 0.6f, 0.35f, 0f)
	private val ALPHA_7 = floatArrayOf(1f, 0.7f, 0.45f, 0.25f, 0f)

	fun alphas(visibleLines: Int): FloatArray = when {
		visibleLines <= 3 -> ALPHA_3
		visibleLines >= 7 -> ALPHA_7
		else -> ALPHA_5
	}

	/** The alpha at a (fractional) distance from the active line, linear between whole lines. */
	fun alphaAt(alphas: FloatArray, distance: Float): Float {
		val d = abs(distance)
		val whole = d.toInt()
		if (whole >= alphas.size - 1) return 0f
		return XclipsenMotion.lerp(alphas[whole], alphas[whole + 1], d - whole)
	}

	/** Lines of one row each with their spacing, plus a little air: 40, 66 or 92 GUI pixels. */
	fun areaHeight(visibleLines: Int): Int = visibleLines * LyricsLayout.ROW_HEIGHT + (visibleLines - 1) * LyricsLayout.LINE_SPACING + 4

	/** The soft fade at the top and bottom edge of the area. */
	fun edgeFade(visibleLines: Int): Float = if (visibleLines <= 3) 8f else 12f
}

/**
 * Pause handling of the card: dimmed while paused, hidden after [hideAfterMs] paused (fading out), shown again on play
 * (fading in if it had hidden). A new track starts fresh. Pure state machine, driven by the client tick with the
 * current snapshot; the time of the pause comes from the snapshot ([update]'s `pausedAtMs`), so a song paused long
 * before the player joined stays hidden.
 *
 * Spotifast reports `playing: false` while the next song loads, so the dim and the pause sign wait [DIM_DELAY_MS]: a
 * track change does not flash the card.
 */
internal class SpotifyPauseTimer(private val hideAfterMs: Long = HIDE_AFTER_MS) {
	/** When playback paused (from the snapshot), 0 while playing. */
	var pausedSinceMs = 0L
		private set
	/** When this client saw the pause, for the dim fade; 0 while playing. */
	private var pauseSeenAtMs = 0L
	/** When playback resumed, for the undim (and the fade-in after a hide); 0 when nothing to animate. */
	private var resumedAtMs = 0L
	/** The dim when playback resumed, faded back to 0 from there. */
	private var dimAtResume = 0f
	private var resumedAfterHide = false
	private var trackKey: String? = null

	fun update(trackKey: String?, playing: Boolean, pausedAtMs: Long, nowMs: Long, fadeMs: Long) {
		if (trackKey != this.trackKey) {
			reset()
			this.trackKey = trackKey
		}
		if (playing) {
			if (pausedSinceMs != 0L) {
				resumedAfterHide = visibility(nowMs, fadeMs) < 1f
				dimAtResume = dimAmount(nowMs, fadeMs)
				resumedAtMs = if (resumedAfterHide || dimAtResume > 0f) nowMs else 0L
				pausedSinceMs = 0L
				pauseSeenAtMs = 0L
			}
		} else if (pausedSinceMs == 0L) {
			pausedSinceMs = if (pausedAtMs in 1..nowMs) pausedAtMs else nowMs
			pauseSeenAtMs = nowMs
			resumedAtMs = 0L
			dimAtResume = 0f
			resumedAfterHide = false
		}
	}

	fun reset() {
		pausedSinceMs = 0L
		pauseSeenAtMs = 0L
		resumedAtMs = 0L
		dimAtResume = 0f
		resumedAfterHide = false
		trackKey = null
	}

	val paused: Boolean get() = pausedSinceMs != 0L

	/** Paused for longer than [DIM_DELAY_MS]: the card shows the pause sign and "Paused". */
	fun showsPaused(nowMs: Long): Boolean = pauseSeenAtMs != 0L && nowMs >= pauseSeenAtMs + DIM_DELAY_MS

	/** 1 while shown, falling to 0 over [fadeMs] once the pause outlasted [hideAfterMs]; 0 = hidden. */
	fun visibility(nowMs: Long, fadeMs: Long): Float {
		if (pausedSinceMs != 0L) {
			val hideAt = pausedSinceMs + hideAfterMs
			if (nowMs < hideAt) return 1f
			return 1f - XclipsenMotion.easeOutCubic(XclipsenMotion.progress(hideAt, fadeMs, nowMs))
		}
		if (resumedAfterHide) return XclipsenMotion.easeOutCubic(XclipsenMotion.progress(resumedAtMs, fadeMs, nowMs))
		return 1f
	}

	fun isHidden(nowMs: Long, fadeMs: Long): Boolean = visibility(nowMs, fadeMs) <= 0f

	/** How far the card is dimmed for the pause (0 playing, 1 fully dimmed), fading over [fadeMs] after [DIM_DELAY_MS]. */
	fun dimAmount(nowMs: Long, fadeMs: Long): Float {
		if (pauseSeenAtMs != 0L) {
			val dimAt = pauseSeenAtMs + DIM_DELAY_MS
			if (nowMs < dimAt) return 0f
			return XclipsenMotion.easeOutCubic(XclipsenMotion.progress(dimAt, fadeMs, nowMs))
		}
		if (resumedAtMs != 0L) return dimAtResume * (1f - XclipsenMotion.easeOutCubic(XclipsenMotion.progress(resumedAtMs, fadeMs, nowMs)))
		return 0f
	}

	companion object {
		const val HIDE_AFTER_MS = 30_000L
		/** Longer than Spotifast's usual "loading" pause between two songs. */
		const val DIM_DELAY_MS = 600L
	}
}
