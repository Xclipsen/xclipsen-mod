package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.BlockBody
import de.xclipsen.ircbridge.automation.travel.BlockWorld
import de.xclipsen.ircbridge.automation.travel.BodySteps
import de.xclipsen.ircbridge.automation.travel.BodyStepsRun
import de.xclipsen.ircbridge.automation.travel.LiquidPhysics
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import kotlin.math.floor
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Where the body goes by itself on the real ground, down ladders and into streams: it gets there from wherever it stands, stays, and what comes next is possible from there. */
class MoveGroundTest {
	private val grounds = SoulGround.ofMoves()
	private val recipes = SoulRecipes.parse(SoulRecipes.resource()).associateBy { it.soul.id }
	private val random = Random(11)

	/** Somewhere in the cell the traveler brought it to. */
	private fun start(world: BlockWorld, cell: BlockPos, speed: Double): BlockBody {
		val y = WalkCells.feetY(world.cells, cell.x, cell.y, cell.z)
		return generateSequence { BlockBody(world, cell.x + random.nextDouble(), y, cell.z + random.nextDouble(), speed) }.take(1000).first { it.fits() && it.held(0.1) }
	}

	/** Runs the move [key] names from many places at every speed, and shows [check] each body that arrived and stayed for two seconds. */
	private fun forEachEnd(key: String, check: (SoulRecipe, SoulStep?, BodyStepsRun, String) -> Unit) {
		val world = grounds.getValue(key)
		val recipe = recipes.getValue(key.substringBefore(' '))
		val index = key.substringAfter(' ').toInt()
		val points = assertIs<SoulStep.Move>(recipe.steps[index], key).points
		val from = assertIs<SoulStep.Go>(recipe.steps[index - 1], key).at
		for (speed in listOf(0.1, 0.4, 0.5)) repeat(12) {
			val body = start(world, from, speed)
			body.yaw = random.nextFloat() * 360.0f - 180.0f
			val run = BodyStepsRun(world, body, WalkPhysics(speed = speed, featherFalling = 10), LiquidPhysics(speed, 0.0), points)
			val name = "$key at speed $speed"
			assertEquals(BodySteps.State.THERE, run.toEnd(), "$name: ${run.steps.problem} at ${body.x} ${body.y} ${body.z}")
			repeat(40) { run.tick() }
			assertEquals(BodySteps.State.THERE, run.steps.state, name)
			assertTrue(!run.isHurt && run.air > 0, name)
			check(recipe, recipe.steps.getOrNull(index + 1), run, name)
		}
	}

	// Held, not on the ground: at the foot of a ladder the sneak key keeps the body from pressing down on it.
	@Test
	fun `every move on stored ground gets there and stays, also from where it is to walk on`() {
		for (key in grounds.keys) forEachEnd(key) { _, next, run, name -> if (next is SoulStep.Go) assertTrue(run.body.held(0.05), "$name: at ${run.body.x} ${run.body.y} ${run.body.z}") }
	}

	@Test
	fun `from the ladder over the fire the block to etherwarp onto is in sight`() {
		val key = grounds.keys.single { recipes.getValue(it.substringBefore(' ')).steps.getOrNull(it.substringAfter(' ').toInt() + 1) is SoulStep.Etherwarp }
		val cells = grounds.getValue(key).cells
		forEachEnd(key) { _, next, run, name ->
			val onto = assertIs<SoulStep.Etherwarp>(next).onto.asLong()
			assertNotEquals(EtherwarpRays.NONE, EtherwarpRays.etherwarpLanding(cells, onto), name)
			val aim = EtherwarpRays.bestAimPoint(cells, run.body.x, run.body.y + EtherwarpRays.SNEAK_EYE_HEIGHT, run.body.z, onto, 57.0)
			assertTrue(aim != null, "$name: from ${run.body.x} ${run.body.y} ${run.body.z}")
		}
	}

	@Test
	fun `in the stream under a block only a crouching body sees the head, in the other waters also a standing one`() {
		val crouched = HashMap<String, Int>()
		val all = HashMap<String, Int>()
		for (key in grounds.keys) forEachEnd(key) { recipe, next, run, name ->
			if (next != null || run.body.waterHeight <= 0.0) return@forEachEnd
			val sight = grounds.getValue(key).sight()
			val feet = Vec3(run.body.x, run.body.y, run.body.z)
			for (hitbox in Hitbox.entries) {
				val box = hitbox.at(recipe.soul.at)
				// The sneak key sinks the body to the ground.
				val ducks = SoulStands.isClearCrouched(sight, Vec3(feet.x, floor(feet.y), feet.z), box)
				assertTrue(ducks || SoulStands.isClear(sight, feet.add(0.0, WalkCells.EYE_HEIGHT, 0.0), box), "$name $hitbox from $feet")
				all.merge(recipe.soul.id, 1, Int::plus)
				if (!ducks) continue
				crouched.merge(recipe.soul.id, 1, Int::plus)
				assertTrue(run.body.waterHeight <= 1.0, "$name: too deep to crouch in")
			}
		}
		assertEquals(mapOf("deep_caverns_-53_50_-456" to 72), crouched)
		assertEquals(mapOf("deep_caverns_-53_50_-456" to 72, "spider_den_-301_92_-171" to 72, "gold_mines_41_62_-330" to 72), all)
	}
}
