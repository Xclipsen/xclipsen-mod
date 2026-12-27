package de.xclipsen.ircbridge.automation.travel

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.minecraft.world.level.ChunkPos
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.abs

/**
 * The files of the islands in [folder], and where they come from: `<island>.island` is the one of the mod's backend as it was downloaded, `<island>.seen`
 * has the chunks that looked otherwise when they were loaded here. The backend ([backend], docs/islands.md there) is asked for nothing but these files, and told nothing: no name,
 * no profile, no token. Whatever goes wrong only means that less is known. One thread, never the client's.
 */
internal class IslandFiles(private val folder: Path, private val backend: String, private val clock: () -> Long = { System.currentTimeMillis() }) {
	/** What is known of an island from before: [ofBackend] everybody's map of it, [seen] what was otherwise here. */
	class Remembered(val ofBackend: List<IslandMap.Known>, val seen: List<IslandMap.Known>)

	private val http = lazy { HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(CONNECT).followRedirects(HttpClient.Redirect.NEVER).build() }

	/** By the [clock]: before that nobody asks the backend, for this island or (after a failure) for any. */
	private val asksAgain = HashMap<String, Long>()
	private var restsUntil = 0L
	private var failures = 0

	fun read(island: String): Remembered = Remembered(read(file(island)), read(seen(island)))

	/** What is in [file]; nothing when it is damaged or of another version of the mod: then it is of no use any more. */
	private fun read(file: Path): List<IslandMap.Known> =
		try {
			if (Files.size(file) > IslandFile.MOST_BYTES) throw IOException("${Files.size(file)} bytes")
			IslandFile.read(Files.readAllBytes(file))
		} catch (_: NoSuchFileException) {
			emptyList()
		} catch (error: IOException) {
			LOGGER.warn("{} is not used: {}", file.fileName, error.message)
			delete(file)
			emptyList()
		}

	/**
	 * Asks the backend for a map of [island] that is newer than the one that is here, at most once a day; null when there is none. Such a map was made
	 * because the island changed: what was seen before it is forgotten.
	 */
	fun renew(island: String): List<IslandMap.Known>? {
		val now = clock()
		if (now < restsUntil || now < (asksAgain[island] ?: 0L)) return null
		val file = file(island)
		// The file tells when somebody asked last, also over a restart.
		if (abs(now - lastAsked(file)) < ASK_MILLIS) return null
		return try {
			val fetched = fetch(island, sum(file))
			val known = fetched?.let(IslandFile::read)
			failures = 0
			asksAgain[island] = now + ASK_MILLIS
			if (fetched != null) write(file, fetched)
			if (Files.exists(file)) Files.setLastModifiedTime(file, FileTime.fromMillis(now))
			if (known == null) return null
			delete(seen(island))
			LOGGER.info("The map of {} is here: {} chunks, {} KB", island, known.size, fetched.size / 1024)
			known
		} catch (error: Exception) {
			if (error is InterruptedException) Thread.currentThread().interrupt()
			// Later, and later still if that fails as well.
			restsUntil = now + (FIRST_REST_MILLIS shl minOf(failures++, MOST_DOUBLED))
			LOGGER.debug("No map of {} from the backend", island, error)
			null
		}
	}

	/** Keeps those of the [learned] chunks that are otherwise than the backend's map of [island] has them ([ofBackend]), beside those seen [before]: all of them. */
	fun save(island: String, learned: List<IslandMap.Known>, ofBackend: List<IslandMap.Known>, before: List<IslandMap.Known>): List<IslandMap.Known> {
		val theirs = ofBackend.associateBy(::key)
		val known = before.associateByTo(LinkedHashMap(), ::key)
		var isNew = false
		for (chunk in learned) {
			val old = known[key(chunk)]
			if (theirs[key(chunk)]?.let { isSame(it, chunk) } == true) {
				if (known.remove(key(chunk)) != null) isNew = true
			} else if (old == null || !isSame(old, chunk)) {
				known[key(chunk)] = chunk
				isNew = true
			}
		}
		if (!isNew) return before
		val chunks = known.values.toList()
		if (chunks.isEmpty()) delete(seen(island)) else {
			val bytes = IslandFile.write(chunks)
			if (bytes.size <= IslandFile.MOST_BYTES) write(seen(island), bytes)
		}
		return chunks
	}

	fun shutdown() {
		if (http.isInitialized()) http.value.shutdownNow()
	}

	private fun isSame(a: IslandMap.Known, b: IslandMap.Known): Boolean = a === b || a.stands.sameAs(b.stands) && a.ladders.contentEquals(b.ladders)

	private fun key(chunk: IslandMap.Known): Long = ChunkPos.pack(chunk.stands.chunkX, chunk.stands.chunkZ)

	private fun file(island: String): Path = folder.resolve("$island.island")

	private fun seen(island: String): Path = folder.resolve("$island.seen")

	private fun lastAsked(file: Path): Long = try {
		Files.getLastModifiedTime(file).toMillis()
	} catch (_: IOException) {
		-ASK_MILLIS
	}

	private fun sum(file: Path): String? = try {
		sum(Files.readAllBytes(file))
	} catch (_: IOException) {
		null
	}

	private fun sum(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

	private fun write(file: Path, bytes: ByteArray) {
		Files.createDirectories(folder)
		val made = Files.createTempFile(folder, file.fileName.toString(), ".tmp")
		try {
			Files.write(made, bytes)
			Files.move(made, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
		} finally {
			Files.deleteIfExists(made)
		}
	}

	private fun delete(file: Path) {
		try {
			Files.deleteIfExists(file)
		} catch (error: IOException) {
			LOGGER.debug("{} stays", file.fileName, error)
		}
	}

	// ── The backend ─────────────────────────────────────────────────────

	/** The backend's file of [island]; null when it has none, or the one with the sum [mine]. */
	private fun fetch(island: String, mine: String?): ByteArray? {
		val entry = entry(island) ?: return null
		val sum = entry["sha256"].asString
		val size = entry["size"].asInt
		if (!SUM.matches(sum) || size !in 1..IslandFile.MOST_BYTES) throw IOException("the backend's list is of no use")
		if (sum == mine) return null
		val bytes = get("/api/islands/file?version=${IslandFile.VERSION}&id=$island&sha256=$sum", size.toLong(), FILE_SECONDS)
		if (bytes.size != size || sum(bytes) != sum) throw IOException("the file is not the one that was asked for")
		return bytes
	}

	private fun entry(island: String): JsonObject? {
		val list = String(get("/api/islands/manifest?version=${IslandFile.VERSION}", LIST_BYTES, LIST_SECONDS), Charsets.UTF_8)
		return JsonParser.parseString(list).asJsonObject.getAsJsonArray("islands").map { it.asJsonObject }.firstOrNull { it["id"].asString == island }
	}

	/** The answer to a GET of [path]: no more than [most] bytes, and all of it within [seconds]. */
	private fun get(path: String, most: Long, seconds: Long): ByteArray {
		val request = HttpRequest.newBuilder(URI.create(backend + path)).timeout(Duration.ofSeconds(seconds)).GET().build()
		val answer = http.value.sendAsync(request, HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), most))
		val response = try {
			answer.get(seconds, TimeUnit.SECONDS)
		} catch (error: TimeoutException) {
			throw IOException("no answer in time", error)
		} catch (error: ExecutionException) {
			throw IOException(error.cause)
		} finally {
			answer.cancel(true)
		}
		if (response.statusCode() != 200) throw IOException("status ${response.statusCode()}")
		return response.body()
	}

	companion object {
		private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/travel")
		private val SUM = Regex("[0-9a-f]{64}")
		private val CONNECT = Duration.ofSeconds(5)
		private const val LIST_SECONDS = 10L
		private const val FILE_SECONDS = 60L
		private const val LIST_BYTES = 64L * 1024
		const val ASK_MILLIS = 24L * 60 * 60 * 1000
		const val FIRST_REST_MILLIS = 60_000L
		/** After so many failures the rests do not get longer: about an hour. */
		private const val MOST_DOUBLED = 6
	}
}
