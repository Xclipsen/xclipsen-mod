package de.xclipsen.ircbridge.spotify

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * The now-playing snapshot Spotifast writes to `$XDG_RUNTIME_DIR/spotifast/now-playing.json` (contract version 1). Pure
 * data and parsing, no Minecraft classes, so it is unit-tested. Everything in the file is untrusted: texts lose control
 * characters and Minecraft `§` codes and are cut to [NowPlayingParser.MAX_TEXT_LENGTH], lyrics to
 * [NowPlayingParser.MAX_LINES] lines in ascending time order.
 */
internal enum class LyricsState(val label: String) {
	LOADING("loading"),
	SYNCED("synced"),
	NONE("none"),
	;

	companion object {
		/** An unknown state counts as no lyrics. */
		fun of(value: String?): LyricsState = entries.firstOrNull { it.label == value } ?: NONE
	}
}

/** One lyric line; an empty [text] is an instrumental gap. */
internal data class LyricLine(val atMs: Long, val text: String)

internal data class NowPlayingLyrics(val state: LyricsState, val lines: List<LyricLine>) {
	/** At least one line with words: lines that are all gaps show the compact card. */
	val hasText: Boolean = lines.any { it.text.isNotEmpty() }

	companion object {
		val NONE = NowPlayingLyrics(LyricsState.NONE, emptyList())
	}
}

internal data class NowPlayingTrack(
	/** Identifies the track for the card's animations and the pause timer: the URI, else title, artists, album and length. */
	val key: String,
	val title: String,
	/** The artists joined with ", ". */
	val artists: String,
	val album: String,
	val durationMs: Long,
	/** Absolute path of a local JPEG or PNG; checked again when the cover is loaded. */
	val coverFile: String?,
)

internal data class NowPlayingPlayback(
	val playing: Boolean,
	val positionMs: Long,
	/** When [positionMs] was taken (epoch ms); 0 when unknown, then the position is not extrapolated. */
	val positionAtMs: Long,
	val remote: Boolean,
	val positionReliable: Boolean,
) {
	/**
	 * The position at [nowMs]: the reported one plus the time since it was taken while playing, clamped to `0..`[durationMs]
	 * ([durationMs] 0 or less: no upper bound). The file is only rewritten on changes, not as time passes.
	 */
	fun positionAt(nowMs: Long, durationMs: Long): Long {
		val elapsed = if (playing && positionAtMs > 0L) (nowMs - positionAtMs).coerceAtLeast(0L) else 0L
		val position = (positionMs + elapsed).coerceAtLeast(0L)
		return if (durationMs > 0L) position.coerceAtMost(durationMs) else position
	}

	companion object {
		val STOPPED = NowPlayingPlayback(playing = false, positionMs = 0L, positionAtMs = 0L, remote = false, positionReliable = false)
	}
}

internal data class NowPlayingSnapshot(
	val pid: Long,
	val writtenAtMs: Long,
	val track: NowPlayingTrack?,
	val playback: NowPlayingPlayback,
	val lyrics: NowPlayingLyrics,
) {
	fun positionAt(nowMs: Long): Long = playback.positionAt(nowMs, track?.durationMs ?: 0L)

	/**
	 * Lyric mode: synced lines with words and a position they can follow. Anything else (loading, none, an unreliable
	 * position) shows the compact card, without a "no lyrics" text.
	 */
	val showsLyrics: Boolean = track != null && playback.positionReliable && lyrics.state == LyricsState.SYNCED && lyrics.hasText
}

internal object NowPlayingParser {
	const val SUPPORTED_VERSION = 1L
	/** The whole file; 400 lines of 300 characters with JSON escapes stay well below it. */
	const val MAX_FILE_BYTES = 512 * 1024
	const val MAX_LINES = 400
	const val MAX_TEXT_LENGTH = 300
	const val MAX_ARTISTS = 16
	const val MAX_PATH_LENGTH = 4096

	sealed interface Result
	class Parsed(val snapshot: NowPlayingSnapshot, val warning: String?) : Result
	class Rejected(val reason: String) : Result

	fun parse(json: String): Result {
		val root = try {
			JsonParser.parseString(json)
		} catch (_: RuntimeException) {
			// JsonSyntaxException, JsonIOException and the nesting limit of the reader.
			return Rejected("invalid JSON")
		}
		if (!root.isJsonObject) return Rejected("not a JSON object")
		val obj = root.asJsonObject
		val version = obj.long("version") ?: return Rejected("missing version")
		if (version != SUPPORTED_VERSION) return Rejected("unsupported version $version")
		val pid = obj.long("pid")?.takeIf { it > 0L } ?: return Rejected("missing pid")
		val writtenAt = obj.long("written_at_ms")?.coerceAtLeast(0L) ?: 0L
		val track = obj.child("track")?.let(::parseTrack)
		val playback = obj.child("playback")?.let { parsePlayback(it, writtenAt) } ?: NowPlayingPlayback.STOPPED
		var warning: String? = null
		val lyrics = obj.child("lyrics")?.let { lyricsObject ->
			val parsed = parseLyrics(lyricsObject)
			warning = parsed.second
			parsed.first
		} ?: NowPlayingLyrics.NONE
		return Parsed(NowPlayingSnapshot(pid, writtenAt, track, playback, lyrics), warning)
	}

	private fun parseTrack(obj: JsonObject): NowPlayingTrack {
		val title = sanitizeText(obj.string("title").orEmpty())
		val artists = obj.array("artists")
			?.asSequence()
			?.mapNotNull { element -> element.takeIf(::isString)?.asString?.let(::sanitizeText)?.takeIf(String::isNotEmpty) }
			?.take(MAX_ARTISTS)
			?.joinToString(", ")
			?.let(::sanitizeText)
			.orEmpty()
		val album = sanitizeText(obj.string("album").orEmpty())
		val duration = obj.long("duration_ms")?.coerceAtLeast(0L) ?: 0L
		val uri = obj.string("uri")?.let(::sanitizeText)?.takeIf(String::isNotEmpty)
		val cover = obj.string("cover_file")?.takeIf(::isPlausiblePath)
		val key = uri ?: "$title\u0001$artists\u0001$album\u0001$duration"
		return NowPlayingTrack(key, title, artists, album, duration, cover)
	}

	/** A missing `position_at_ms` falls back to [writtenAtMs] (0 when that is missing too: no extrapolation). */
	private fun parsePlayback(obj: JsonObject, writtenAtMs: Long): NowPlayingPlayback = NowPlayingPlayback(
		playing = obj.boolean("playing") ?: false,
		positionMs = obj.long("position_ms")?.coerceAtLeast(0L) ?: 0L,
		positionAtMs = obj.long("position_at_ms")?.coerceAtLeast(0L) ?: writtenAtMs,
		remote = obj.boolean("remote") ?: false,
		// Missing counts as unreliable: the card then stays compact instead of showing lines at a guessed time.
		positionReliable = obj.boolean("position_reliable") ?: false,
	)

	/** The lyrics and a warning when lines were dropped or the whole set was refused. */
	private fun parseLyrics(obj: JsonObject): Pair<NowPlayingLyrics, String?> {
		val state = LyricsState.of(obj.string("state"))
		if (state != LyricsState.SYNCED) return NowPlayingLyrics(state, emptyList()) to null
		val array = obj.array("lines") ?: return NowPlayingLyrics(LyricsState.NONE, emptyList()) to "synced lyrics without lines"
		val lines = ArrayList<LyricLine>(minOf(array.size(), MAX_LINES))
		var warning: String? = null
		var previousAt = 0L
		for (element in array) {
			if (lines.size >= MAX_LINES) {
				warning = "lyrics cut to $MAX_LINES lines"
				break
			}
			val line = element.takeIf { it.isJsonObject }?.asJsonObject
			val at = line?.long("at_ms")
			if (line == null || at == null || at < 0L) {
				warning = "malformed lyric lines skipped"
				continue
			}
			if (at < previousAt) return NowPlayingLyrics(LyricsState.NONE, emptyList()) to "lyrics not in time order"
			previousAt = at
			val text = sanitizeText(line.string("text").orEmpty())
			// Two gaps in a row are one gap.
			if (text.isEmpty() && lines.lastOrNull()?.text?.isEmpty() == true) continue
			lines += LyricLine(at, text)
		}
		return NowPlayingLyrics(LyricsState.SYNCED, lines) to warning
	}

	/**
	 * [raw] as one line of plain text: Minecraft `§` codes and control and format characters removed, any whitespace run as
	 * one space, unpaired surrogates dropped, trimmed and cut to [maxLength] characters (never inside a surrogate pair).
	 */
	fun sanitizeText(raw: String, maxLength: Int = MAX_TEXT_LENGTH): String {
		val out = StringBuilder(minOf(raw.length, maxLength))
		var pendingSpace = false
		var index = 0
		while (index < raw.length) {
			val char = raw[index]
			when {
				char == SECTION_SIGN -> {
					index += 2
					continue
				}
				Character.isWhitespace(char) || Character.isSpaceChar(char) -> pendingSpace = out.isNotEmpty()
				Character.isISOControl(char) || Character.getType(char) == Character.FORMAT.toInt() -> Unit
				Character.isHighSurrogate(char) -> {
					val low = raw.getOrNull(index + 1)
					if (low != null && Character.isLowSurrogate(low)) {
						if (!append(out, pendingSpace, maxLength, char, low)) break
						pendingSpace = false
						index += 2
						continue
					}
				}
				Character.isLowSurrogate(char) -> Unit
				else -> {
					if (!append(out, pendingSpace, maxLength, char, null)) break
					pendingSpace = false
				}
			}
			index++
		}
		return out.toString()
	}

	private fun append(out: StringBuilder, space: Boolean, maxLength: Int, first: Char, second: Char?): Boolean {
		val needed = (if (space) 1 else 0) + (if (second != null) 2 else 1)
		if (out.length + needed > maxLength) return false
		if (space) out.append(' ')
		out.append(first)
		if (second != null) out.append(second)
		return true
	}

	private fun isPlausiblePath(value: String): Boolean =
		value.isNotEmpty() && value.length <= MAX_PATH_LENGTH && value.none { Character.isISOControl(it) }

	private fun isString(element: JsonElement): Boolean = element.isJsonPrimitive && element.asJsonPrimitive.isString

	private fun JsonObject.member(name: String): JsonElement? = get(name)?.takeUnless { it.isJsonNull }

	private fun JsonObject.child(name: String): JsonObject? = member(name)?.takeIf { it.isJsonObject }?.asJsonObject

	private fun JsonObject.array(name: String) = member(name)?.takeIf { it.isJsonArray }?.asJsonArray

	private fun JsonObject.string(name: String): String? = member(name)?.takeIf(::isString)?.asString

	private fun JsonObject.boolean(name: String): Boolean? =
		member(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

	/** A JSON number as a whole number; fractions are cut, huge values saturate. */
	private fun JsonObject.long(name: String): Long? {
		val primitive = member(name)?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.takeIf { it.isNumber } ?: return null
		val value = try {
			primitive.asDouble
		} catch (_: NumberFormatException) {
			return null
		}
		return if (value.isFinite()) value.toLong() else null
	}

	private const val SECTION_SIGN = '§'
}
