package de.xclipsen.ircbridge.fairysouls

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import de.xclipsen.ircbridge.IslandType
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The found souls other mods wrote down before this one did, read once per profile from their local files and never written.
 * Their places are up to four blocks off (where to stand, or an older list), so they are matched by distance.
 */
internal object SoulImport {
	enum class Source(
		/** Kept in [FairySoulProfile.imported]. */
		val id: String,
		private val file: String,
		/** Whether the file knows the profile by its name instead of its id. */
		val byName: Boolean,
	) {
		SKYHANNI("skyhanni", "skyhanni/config.json", byName = true),
		SKYBLOCKER("skyblocker", "skyblocker/found_fairy_souls.json", byName = false),
		;

		fun path(configDir: Path): Path = configDir.resolve(file)
	}

	/**
	 * The found places per island in [source]'s file for the profile, none when it does not know the profile. Null when there is
	 * no file or it cannot be read. Reads the disk; off the client thread.
	 */
	fun read(source: Source, configDir: Path, account: UUID, profileId: String, profileName: String?): Map<IslandType, List<Vec3>>? {
		val path = source.path(configDir)
		return try {
			if (!Files.isRegularFile(path) || Files.size(path) > MAX_BYTES) return null
			Files.newBufferedReader(path).use { file ->
				val reader = JsonReader(file)
				val way = when (source) {
					Source.SKYHANNI -> listOf("storage", "players", account.toString(), "profiles", profileName ?: return null, "fairySouls", "found")
					Source.SKYBLOCKER -> listOf(profileId)
				}
				if (way.all { reader.enter(it) }) reader.islands(source) else emptyMap()
			}
		} catch (exception: Exception) {
			// Another mod's file may look any way: without it the souls are found out by and by.
			LOGGER.debug("Could not read the found Fairy Souls of {}", source.id, exception)
			null
		}
	}

	/** Notes the souls of [places] as found; returns how many of them were not known yet. */
	fun take(profile: FairySoulProfile, places: Map<IslandType, List<Vec3>>, soulsOn: (IslandType) -> List<FairySoul>, now: Long): Int =
		places.entries.sumOf { (island, found) -> match(found, soulsOn(island)).count { SoulLedger.found(profile, it, SoulEvidence.IMPORT, now) } }

	/** The souls at [places], one to one and the nearest pairs first. A place without a soul (removed or moved) stays out. */
	fun match(places: List<Vec3>, souls: List<FairySoul>): List<FairySoul> {
		val pairs = places.flatMapIndexed { index, place -> souls.map { Triple(distance(place, it), index, it) } }
			.filter { it.first <= MAX_DISTANCE }.sortedBy { it.first }
		val taken = HashSet<Int>()
		val result = LinkedHashSet<FairySoul>()
		for ((_, index, soul) in pairs) if (index !in taken && result.add(soul)) taken += index
		return result.toList()
	}

	/** SkyHanni keeps the place near a soul, Skyblocker the soul's own. */
	private fun distance(place: Vec3, soul: FairySoul): Double = sqrt(min(
		place.distanceToSqr(soul.at.x.toDouble(), soul.at.y.toDouble(), soul.at.z.toDouble()),
		place.distanceToSqr(soul.near.x.toDouble(), soul.near.y.toDouble(), soul.near.z.toDouble()),
	))

	/** Goes on to the value of [name] in the object that comes next; false when there is none. */
	private fun JsonReader.enter(name: String): Boolean {
		if (peek() != JsonToken.BEGIN_OBJECT) return false
		beginObject()
		while (hasNext()) {
			if (nextName().equals(name, ignoreCase = true)) return true
			skipValue()
		}
		return false
	}

	/** The object of island -> list of places that comes next. */
	private fun JsonReader.islands(source: Source): Map<IslandType, List<Vec3>> {
		val result = LinkedHashMap<IslandType, List<Vec3>>()
		if (peek() != JsonToken.BEGIN_OBJECT) return result
		beginObject()
		while (hasNext()) {
			val name = nextName()
			// Skyblocker names the islands as Hypixel's servers do.
			val island = if (source == Source.SKYBLOCKER) IslandType.fromMode(name) else IslandType.entries.find { it.name == name }
			if (island == null || island == IslandType.UNKNOWN || peek() != JsonToken.BEGIN_ARRAY) {
				skipValue()
				continue
			}
			val places = ArrayList<Vec3>()
			beginArray()
			while (hasNext()) {
				if (peek() == JsonToken.STRING && places.size < MAX_PLACES) place(nextString())?.let(places::add) else skipValue()
			}
			endArray()
			result[island] = places
		}
		return result
	}

	/** "x:y:z" (SkyHanni) or "x,y,z" (Skyblocker). */
	internal fun place(text: String): Vec3? {
		if (text.length > MAX_PLACE_LENGTH) return null
		val parts = text.split(':', ',').map { it.trim().toDoubleOrNull()?.takeIf(Double::isFinite) ?: return null }
		return if (parts.size == 3) Vec3(parts[0], parts[1], parts[2]) else null
	}

	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/fairysouls")

	/** SkyHanni's whole config is a few megabytes. */
	private const val MAX_BYTES = 32L * 1024 * 1024
	private const val MAX_PLACES = 500
	private const val MAX_PLACE_LENGTH = 64

	/** The places of the same soul are up to 4.3 blocks apart, souls that were moved in the Hub more than 17. */
	private const val MAX_DISTANCE = 5.0
}
