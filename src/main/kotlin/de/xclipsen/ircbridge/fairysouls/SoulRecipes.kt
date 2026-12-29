package de.xclipsen.ircbridge.fairysouls

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.automation.travel.BodyStep
import de.xclipsen.ircbridge.automation.travel.BodySteps
import net.minecraft.core.BlockPos
import org.slf4j.LoggerFactory

/** One thing to do on the way to a soul. */
internal sealed interface SoulStep {
	/** To this feet cell, or as near to it as a way leads. */
	class Go(val at: BlockPos) : SoulStep

	/** Along the places of a known way, from where the island is entered on; each is a feet cell or the one above it. */
	class Along(val points: List<BlockPos>) : SoulStep

	/** From the very feet cell the step before leads to, by the body itself: through water, or down onto a ledge ([BodySteps]). */
	class Move(val points: List<BodyStep>) : SoulStep

	/** From the very place the step before leads to: an etherwarp onto the block [onto], where the traveler would not go ([SoulWarp]). */
	class Etherwarp(val onto: BlockPos) : SoulStep

	/**
	 * From the very place the step before leads to: breaks the [blocks], one after the other, or blows open the wall with the one
	 * block it looks at ([isBoom]) with Superboom TNT ([DigSteps]). Another step follows, to what they were in front of.
	 */
	class Dig(val blocks: List<BlockPos>, val isBoom: Boolean = false) : SoulStep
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
			val steps = ArrayList<SoulStep>()
			for (element in line["steps"].asJsonArray) {
				val step = step(id, element.asJsonObject)
				val before = steps.lastOrNull()
				// One after the other they are one way.
				if (step is SoulStep.Move && before is SoulStep.Move) steps[steps.lastIndex] = SoulStep.Move(before.points + step.points) else steps += step
			}
			require(steps.firstOrNull().let { it !is SoulStep.Move && it !is SoulStep.Etherwarp }) { "$id: nothing leads to where the body goes on by itself" }
			steps.forEachIndexed { index, step ->
				if (step !is SoulStep.Dig) return@forEachIndexed
				require(steps.getOrNull(index - 1).let { it is SoulStep.Go || it is SoulStep.Move || it is SoulStep.Etherwarp }) { "$id: nothing leads to where it digs" }
				require(index < steps.lastIndex) { "$id: it leads no further than to where it digs" }
			}
			require(steps.isNotEmpty()) { "$id: no steps" }
			SoulRecipe(soul, line["only"]?.asBoolean == true, steps)
		}
	}

	private fun step(id: String, step: JsonObject): SoulStep {
		val (word, value) = step.entrySet().single()
		return when (word) {
			"go" -> SoulStep.Go(FairySouls.place(id, value))
			"along" -> SoulStep.Along(points(id, value))
			"move" -> SoulStep.Move(listOf(value.asJsonArray.let { BodyStep(it[0].asDouble, it[1].asDouble, it[2].asDouble) }))
			"etherwarp" -> SoulStep.Etherwarp(FairySouls.place(id, value))
			"dig" -> SoulStep.Dig(value.asJsonArray.map { FairySouls.place(id, it) }.also { require(it.isNotEmpty() && it.distinct().size == it.size) { "$id: no list of blocks to dig" } })
			"boom" -> SoulStep.Dig(listOf(FairySouls.place(id, value)), isBoom = true)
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

	/** Blocks between two places of a way; the longest there is, down into the cave of the Dungeon Hub, has 41. */
	private const val MAX_GAP = 42.0
}
