package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.WarpPlace
import de.xclipsen.ircbridge.automation.travel.Warps
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The bundled ways to the hard souls. */
class SoulRecipesTest {
	private val recipes = SoulRecipes.parse(SoulRecipes.resource())

	@Test
	fun `every way is whole, from where the island is entered to its soul`() {
		assertEquals(mapOf(IslandType.DEEP_CAVERNS to 18, IslandType.LOTUS_ATOLL to 6, IslandType.BACKWATER_BAYOU to 5, IslandType.DUNGEON_HUB to 1, IslandType.SAFARI to 1), recipes.groupingBy { it.soul.island }.eachCount())
		for (recipe in recipes) {
			val id = recipe.soul.id
			// That there is no gap in it, the parser checks.
			val points = assertIs<SoulStep.Along>(recipe.steps.first(), id).points
			assertEquals(recipe.soul.near, points.last(), id)
			assertEquals(points.size, points.distinct().size, id)
			val entrances = if (recipe.soul.island == IslandType.SAFARI) listOf(WarpPlace(-49.5, 69.0, 22.5)) else Warps.on(recipe.soul.island).mapNotNull { it.landing }
			assertTrue(entrances.any { it.distance(points.first()) < 3.0 }, "$id begins at ${points.first()}")
			for (step in recipe.steps.drop(1)) assertTrue(assertIs<SoulStep.Go>(step, id).at.closerThan(recipe.soul.at, 4.0), id)
		}
	}

	private fun WarpPlace.distance(at: BlockPos) = distance(at.x + 0.5, at.y.toDouble(), at.z + 0.5)

	@Test
	fun `the usual way is left out only where the stored map has none`() {
		assertEquals(8, recipes.count { it.isOnlyWay })
		assertNull(SoulRecipes.of(FairySouls.all.first { it.id == "dungeon_hub_-139_46_-1" }), "it needs a word that is not there yet")
		assertNotNull(SoulRecipes.of(FairySouls.all.first { it.id == "safari_-76_40_-32" }))
	}

	@Test
	fun `a recipe with a mistake is refused`() {
		fun parse(steps: String, id: String = "safari_-76_40_-32", more: String = "") = SoulRecipes.parse("""{"format":1,"recipes":[{"id":"$id","steps":$steps}$more]}""")
		assertEquals(2, parse("""[{"along":[[0,70,0],[10,70,0]]},{"go":[12,70,0]}]""").single().steps.size)
		for (steps in listOf("[]", """[{"fly":[0,70,0]}]""", """[{"along":[[0,70,0]]}]""", """[{"along":[[0,70,0],[40,70,0]]}]""", """[{"go":[0,900,0]}]""")) assertFailsWith<IllegalArgumentException>(steps) { parse(steps) }
		assertFailsWith<IllegalArgumentException> { parse("""[{"go":[0,70,0]}]""", id = "safari_1_2_3") }
		assertFailsWith<IllegalArgumentException> { parse("""[{"go":[0,70,0]}]""", more = """,{"id":"safari_-76_40_-32","steps":[{"go":[0,70,0]}]}""") }
	}
}
