package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.WarpPlace
import de.xclipsen.ircbridge.automation.travel.Warps
import de.xclipsen.ircbridge.automation.travel.BodyStep
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The bundled ways to the hard souls. */
class SoulRecipesTest {
	private val all = SoulRecipes.parse(SoulRecipes.resource())
	private val recipes = all.filter { it.steps.none { step -> step is SoulStep.Move || step is SoulStep.Dig } }

	@Test
	fun `where the body goes by itself it begins right beside the start, one short way after the other, and ends at the soul`() {
		val recipes = all - recipes.toSet()
		assertEquals(14 + 7, recipes.size)
		for (recipe in recipes) {
			val id = recipe.soul.id
			assertTrue(recipe.isOnlyWay, id)
			recipe.steps.forEachIndexed { index, step ->
				if (step !is SoulStep.Move) return@forEachIndexed
				// Where it digs it stays.
				val from = when (val before = recipe.steps.take(index).last { it !is SoulStep.Dig }) {
					is SoulStep.Go -> BodyStep(before.at.x + 0.5, before.at.y.toDouble(), before.at.z + 0.5)
					is SoulStep.Move -> before.points.last()
					else -> error(id)
				}
				val points = listOf(from) + step.points
				// Across a few blocks at a time, however far it goes up or down.
				points.zipWithNext { a, b -> assertTrue(hypot(a.x - b.x, a.z - b.z) < 10.0, "$id: ${a.x} ${a.y} ${a.z} to ${b.x} ${b.y} ${b.z}") }
			}
			val end = when (val last = recipe.steps.last()) {
				is SoulStep.Go -> Vec3.atCenterOf(last.at)
				is SoulStep.Move -> last.points.last().let { Vec3(it.x, it.y, it.z) }
				else -> error(id)
			}
			assertTrue(end.distanceTo(Vec3.atCenterOf(recipe.soul.at)) < 4.5, id)
		}
	}

	@Test
	fun `what is to be dug is next to where it stands, and leads on`() {
		val digs = all.filter { it.steps.any { step -> step is SoulStep.Dig } }
		assertEquals(
			setOf(
				"hub_-207_100_66", "spider_den_-180_68_-306", "spider_den_-194_67_-323", "the_park_-458_118_-85", "the_park_-475_100_-65", "dwarven_mines_111_160_412", "dwarven_mines_-19_121_397",
			),
			digs.map { it.soul.id }.toSet(),
		)
		assertEquals(listOf("the_park_-475_100_-65"), digs.filter { it.steps.any { step -> step is SoulStep.Dig && step.isBoom } }.map { it.soul.id })
		for (recipe in digs) assertTrue(recipe.isOnlyWay && recipe.steps.first() is SoulStep.Go, recipe.soul.id)
	}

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
		for (steps in listOf("[]", """[{"fly":[0,70,0]}]""", """[{"along":[[0,70,0]]}]""", """[{"along":[[0,70,0],[40,70,0]]}]""", """[{"go":[0,900,0]}]""", """[{"move":[0.5,70,0.5]}]""") + BAD_DIGS) assertFailsWith<IllegalArgumentException>(steps) { parse(steps) }
		assertEquals(2, assertIs<SoulStep.Move>(parse("""[{"go":[0,70,0]},{"move":[0.5,60,0.5]},{"move":[2.5,60,0.5]}]""").single().steps.last()).points.size)
		assertEquals(listOf(BlockPos(1, 71, 0), BlockPos(1, 70, 0)), assertIs<SoulStep.Dig>(parse("""[{"go":[0,70,0]},{"dig":[[1,71,0],[1,70,0]]},{"go":[2,70,0]}]""").single().steps[1]).blocks)
		assertTrue(assertIs<SoulStep.Dig>(parse("""[{"go":[0,70,0]},{"boom":[1,71,0]},{"go":[2,70,0]}]""").single().steps[1]).isBoom)
		assertFailsWith<IllegalArgumentException> { parse("""[{"go":[0,70,0]}]""", id = "safari_1_2_3") }
		assertFailsWith<IllegalArgumentException> { parse("""[{"go":[0,70,0]}]""", more = """,{"id":"safari_-76_40_-32","steps":[{"go":[0,70,0]}]}""") }
	}

	private companion object {
		/** Nothing before it, only a way before it, nothing after it, no blocks, the same one twice. */
		val BAD_DIGS = listOf(
			"""[{"dig":[[1,70,0]]},{"go":[2,70,0]}]""", """[{"along":[[0,70,0],[10,70,0]]},{"dig":[[11,70,0]]},{"go":[12,70,0]}]""", """[{"go":[0,70,0]},{"dig":[[1,70,0]]}]""",
			"""[{"go":[0,70,0]},{"dig":[]},{"go":[2,70,0]}]""", """[{"go":[0,70,0]},{"dig":[[1,70,0],[1,70,0]]},{"go":[2,70,0]}]""",
		)
	}
}
