package de.xclipsen.ircbridge.fairysouls

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.minecraft.core.BlockPos
import org.slf4j.LoggerFactory

/** One thing to do on the way to a soul. */
internal sealed interface SoulStep {
	/** To this feet cell, or as near to it as a way leads. */
	class Go(val at: BlockPos) : SoulStep

	/** Along the places of a known way, from where the island is entered on; each is a feet cell or the one above it. */
	class Along(val points: List<BlockPos>) : SoulStep
}

/** How to get to [soul] where the shared pathfinding finds no way by itself; [isOnlyWay]: it need not even try. */
internal class SoulRecipe(val soul: FairySoul, val isOnlyWay: Boolean, val steps: List<SoulStep>)

/** The recipes for the souls that need one (`assets/xclipsen/data/fairy-soul-recipes.json`, written by `scripts/fairy-soul-recipes.py`). */
internal object SoulRecipes {
	private val bySoul: Map<String, SoulRecipe> by lazy(::load)

	fun of(soul: FairySoul): SoulRecipe? = bySoul[soul.id]

	private fun load(): Map<String, SoulRecipe> = try {
		parse(resource()).associateBy { it.soul.id }
	} catch (exception: Exception) {
		LOGGER.error("Failed to load the ways to the hard Fairy Souls", exception)
		emptyMap()
	}

	internal fun resource(): String =
		requireNotNull(SoulRecipes::class.java.getResourceAsStream(RESOURCE)) { "bundled $RESOURCE is missing" }.bufferedReader().use { it.readText() }

	/** Every recipe checked; throws on the first bad one. */
	internal fun parse(json: String): List<SoulRecipe> {
		val root = JsonParser.parseString(json).asJsonObject
		require(root["format"].asInt == FORMAT) { "unknown format" }
		val souls = FairySouls.all.associateBy { it.id }
		val seen = HashSet<String>()
		return root["recipes"].asJsonArray.map { element ->
			val line = element.asJsonObject
			val id = line["id"].asString
			require(seen.add(id)) { "'$id' is there twice" }
			val soul = requireNotNull(souls[id]) { "'$id' is no soul of the list" }
			val steps = line["steps"].asJsonArray.map { step(id, it.asJsonObject) }
			require(steps.isNotEmpty()) { "$id: no steps" }
			SoulRecipe(soul, line["only"]?.asBoolean == true, steps)
		}
	}

	private fun step(id: String, step: JsonObject): SoulStep {
		val (word, value) = step.entrySet().single()
		return when (word) {
			"go" -> SoulStep.Go(FairySouls.place(id, value))
			"along" -> SoulStep.Along(points(id, value))
			else -> throw IllegalArgumentException("$id: unknown step '$word'")
		}
	}

	private fun points(id: String, value: JsonElement): List<BlockPos> {
		val points = value.asJsonArray.map { FairySouls.place(id, it) }
		require(points.size > 1) { "$id: no way" }
		points.zipWithNext { from, to -> require(from.distSqr(to) <= MAX_GAP * MAX_GAP) { "$id: a gap after ${from.toShortString()}" } }
		return points
	}

	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/fairysouls")
	private const val RESOURCE = "/assets/xclipsen/data/fairy-soul-recipes.json"
	private const val FORMAT = 1

	/** Blocks between two places of a way; the longest there is, up through the Lotus Atoll, has 30. */
	private const val MAX_GAP = 32.0
}
