package de.xclipsen.ircbridge

import com.google.gson.JsonParser
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Locale

object VisitorCatalog {
	private val FORMATTING = Regex("§.")
	data class Visitor(
		val name: String,
		val island: IslandType?,
		val position: Vec3?,
		val skinTexture: String?,
		val entityType: String?,
	)

	val visitors: List<Visitor> = loadVisitors()
	private val byName = visitors.associateBy { cleanName(it.name) }

	fun find(name: String): Visitor? = byName[cleanName(name)]

	fun normalizeProgress(source: Map<String, Boolean?>?): MutableMap<String, Boolean> = linkedMapOf<String, Boolean>().apply {
		for ((rawName, unlocked) in source.orEmpty().entries.take(MAX_VISITORS)) {
			val visitor = find(rawName) ?: continue
			if (unlocked != null) put(visitor.name, unlocked)
		}
	}

	fun normalizeSpokenTo(source: Collection<String?>?): MutableList<String> = source.orEmpty().take(MAX_VISITORS)
		.mapNotNull { rawName -> rawName?.let(::find)?.name }.distinct().toMutableList()

	fun cleanName(raw: String): String = FORMATTING.replace(raw.take(256), "")
		.filterNot(Char::isISOControl).replace('’', '\'').trim().lowercase(Locale.ROOT)

	private fun loadVisitors(): List<Visitor> = try {
		val stream = VisitorCatalog::class.java.getResourceAsStream("/assets/xclipsen/data/visitors.json")
			requireNotNull(stream) { "Bundled visitor catalog is missing" }
		stream.bufferedReader().use { reader ->
			JsonParser.parseReader(reader).asJsonObject.getAsJsonArray("visitors").take(MAX_VISITORS).map { element ->
				val entry = element.asJsonObject
				val mode = entry.get("mode")?.asString
				// Normalize upstream legacy spellings for Dwarven NPCs and Trevor on the Farming Islands.
				val normalizedMode = when (mode) {
					"mines_3" -> "mining_3"
					"farming_3" -> "farming_1"
					else -> mode
				}
				val island = IslandType.fromMode(normalizedMode)
					.takeUnless { it == IslandType.UNKNOWN }
				val position = entry.getAsJsonArray("position")?.let {
					require(it.size() == 3)
					Vec3(it[0].asDouble, it[1].asDouble, it[2].asDouble).also { pos ->
						require(pos.x.isFinite() && pos.y.isFinite() && pos.z.isFinite())
					}
				}
				Visitor(entry.get("name").asString, island, position, entry.get("skinTexture")?.asString, entry.get("entityType")?.asString)
			}
		}
	} catch (exception: Exception) {
		LoggerFactory.getLogger("XclipsenVisitors").error("Failed to load bundled visitor catalog", exception)
		emptyList()
	}

	private const val MAX_VISITORS = 256
}
