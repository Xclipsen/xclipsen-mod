package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.travel.BlockBody
import de.xclipsen.ircbridge.automation.travel.BlockWorld
import de.xclipsen.ircbridge.automation.travel.BodyStepsRun
import de.xclipsen.ircbridge.automation.travel.BodySteps
import de.xclipsen.ircbridge.automation.travel.LiquidPhysics
import de.xclipsen.ircbridge.automation.travel.Transmission
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import de.xclipsen.ircbridge.fairysouls.SoulBody.Stand
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext
import kotlin.math.floor
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The recipes that dig, step by step on the real ground: every block in sight, none under the feet, nothing that falls, a way on, and a free look at the soul's head in the end. */
class DigGroundTest {
	private val grounds = SoulGround.behindBlocks()
	private val recipes = SoulRecipes.parse(SoulRecipes.resource()).filter { it.steps.any { step -> step is SoulStep.Dig && !step.isBoom } }.associateBy { it.soul.id }

	/** What is left of the ground, and where the feet may be: anywhere in a cell, or where the body goes by itself. */
	private class Walker(val id: String, val world: BlockWorld, start: BlockPos) {
		var cell: BlockPos = start
		var feet: List<Vec3> = around(start)
		var crouched = false

		fun around(cell: BlockPos): List<Vec3> {
			assertTrue(WalkCells.standable(world.cells, cell.x, cell.y, cell.z), "$id: no place to stand at ${cell.toShortString()}")
			val y = WalkCells.feetY(world.cells, cell.x, cell.y, cell.z)
			return listOf(0.0, -0.25, 0.25).flatMap { dx -> listOf(0.0, -0.25, 0.25).map { Vec3(cell.x + 0.5 + dx, y, cell.z + 0.5 + it) } }.filter { Transmission.noCollision(world.cells, it.x, it.y, it.z) }
		}

		fun go(to: BlockPos) {
			val search = WalkSearch(world.cells, BlockPos.containing(feet.first()).asLong(), to.asLong())
			assertEquals(WalkSearch.Status.FOUND, search.runAll(), "$id: from ${cell.toShortString()} to ${to.toShortString()}")
			cell = to
			feet = around(to)
			crouched = false
		}

		fun eyes() = feet.map { it.add(0.0, if (crouched) 1.27 else 1.62, 0.0) }

		fun dig(block: BlockPos) {
			val name = "$id: ${block.toShortString()}"
			assertTrue(!world.getBlockState(block).getShape(world, block).isEmpty, "$name is not there")
			for (eye in eyes()) assertTrue(sees(eye, block), "$name is not in sight from $eye")
			assertTrue(feet.none { floor(it.x).toInt() == block.x && floor(it.z).toInt() == block.z && block.y < it.y }, "$name is under the feet")
			val above = world.getBlockState(block.above()).block
			assertTrue(above !is FallingBlock, "$name: what is on it falls")
			world.set(block.x, block.y, block.z, Blocks.AIR.defaultBlockState())
		}

		/** Some place on one of its sides is what the crosshair meets first, within the reach for blocks. */
		private fun sees(eye: Vec3, block: BlockPos): Boolean {
			val box = world.getBlockState(block).getShape(world, block).bounds().move(block)
			val shares = listOf(0.1, 0.3, 0.5, 0.7, 0.9)
			return shares.any { a ->
				shares.any { b ->
					listOf(Vec3(0.0, a, b), Vec3(1.0, a, b), Vec3(a, 0.0, b), Vec3(a, 1.0, b), Vec3(a, b, 0.0), Vec3(a, b, 1.0)).any { at ->
						val point = Vec3(box.minX + box.xsize * at.x, box.minY + box.ysize * at.y, box.minZ + box.zsize * at.z)
						val end = point.add(point.subtract(eye).normalize().scale(0.01))
						val hit = world.clip(ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, CollisionContext.empty()))
						point.distanceTo(eye) < BLOCK_REACH && hit.type == HitResult.Type.BLOCK && hit.blockPos == block
					}
				}
			}
		}

		/** The body goes by itself from any of the places, at any speed; where it ends up. */
		fun move(step: SoulStep.Move) {
			val random = Random(3)
			feet = feet.flatMap { from ->
				listOf(0.1, 0.25, 0.4, 0.5).map { speed ->
					val body = BlockBody(world, from.x, from.y, from.z, speed)
					body.yaw = random.nextFloat() * 360.0f - 180.0f
					val run = BodyStepsRun(world, body, WalkPhysics(speed = speed), LiquidPhysics(speed), step.points)
					assertEquals(BodySteps.State.THERE, run.toEnd(), "$id: from $from at speed $speed: ${run.steps.problem} at ${body.x} ${body.y} ${body.z}")
					// It holds that place, for a click or to dig.
					repeat(60) { run.tick() }
					assertEquals(BodySteps.State.THERE, run.steps.state, "$id: ${run.steps.problem}")
					assertTrue(!run.isHurt && run.air > 100, "$id: ${run.air}")
					Vec3(body.x, body.y, body.z)
				}
			}
			cell = BlockPos.containing(feet.first())
			crouched = !isWet()
		}

		fun isWet() = !world.getFluidState(cell).isEmpty
	}

	private fun follow(id: String): Walker {
		val recipe = recipes.getValue(id)
		val walker = Walker(id, grounds.getValue(id), assertIs<SoulStep.Go>(recipe.steps.first()).at)
		for (step in recipe.steps.drop(1)) when (step) {
			is SoulStep.Go -> walker.go(step.at)
			is SoulStep.Dig -> step.blocks.forEach(walker::dig)
			is SoulStep.Move -> walker.move(step)
			is SoulStep.Along, is SoulStep.Etherwarp -> error(id)
		}
		return walker
	}

	@Test
	fun `every recipe works out on the real ground and ends with a free look at the soul's head`() {
		assertEquals(recipes.keys, grounds.keys)
		assertEquals(NEEDS.entries.joinToString("\n"), NEEDS.keys.joinToString("\n") { id -> "$id=${end(id)}" })
	}

	/** What the soul is clicked from in the end; null: from where the body went by itself. */
	private fun end(id: String): Stand? {
		val walker = follow(id)
		val soul = recipes.getValue(id).soul.at
		val sight = walker.world.sight()
		if (recipes.getValue(id).steps.last() is SoulStep.Move) {
			for (hitbox in Hitbox.entries) for (eye in walker.eyes()) {
				val box = hitbox.at(soul)
				val head = Vec3(box.center.x, box.minY + box.ysize * HEAD, box.center.z)
				assertTrue(if (id == TIGHT) sight.isFree(eye, head) else SoulStands.isClear(sight, eye, box), "$id: no free look at the head from $eye")
				assertTrue(walker.world.picks(eye, assertNotNull(SoulStands.aim(sight, eye, box), "$id from $eye"), box), "$id from $eye")
			}
			return null
		}
		return Hitbox.entries.map { hitbox ->
			val box = hitbox.at(soul)
			val middles = SoulStands.find(walker.world.cells, sight, box)
			val cells = if (middles.isEmpty()) SoulSpots(walker.world.cells, sight, box).find().keys else middles.toSet()
			// One the feet get to from where the recipe ends.
			assertTrue(cells.any { WalkSearch(walker.world.cells, walker.cell.asLong(), it).runAll() == WalkSearch.Status.FOUND }, "$id: no way to ${cells.map { BlockPos.of(it).toShortString() }}")
			if (middles.isEmpty()) Stand.SPOT else Stand.MIDDLE
		}.distinct().single()
	}

	@Test
	fun `out of the barrel there is a way`() {
		val walker = follow("spider_den_-194_67_-323")
		walker.go(assertIs<SoulStep.Go>(recipes.getValue("spider_den_-194_67_-323").steps.first()).at)
	}

	private companion object {
		/** Vanilla's reach for blocks, less a little for the body that sways. */
		const val BLOCK_REACH = 4.4

		/** The middle of the head, as [SoulStands.isClear] takes it. */
		const val HEAD = 0.86

		/** The line to the head is free there, but nearer to a stair than [SoulStands.isClear] wants it; no place in the gap has more room. */
		const val TIGHT = "the_park_-458_118_-85"
		val NEEDS = mapOf(
			"hub_-207_100_66" to Stand.MIDDLE,
			"spider_den_-180_68_-306" to Stand.SPOT,
			"spider_den_-194_67_-323" to Stand.MIDDLE,
			"the_park_-458_118_-85" to null,
			"dwarven_mines_111_160_412" to Stand.MIDDLE,
			"dwarven_mines_-19_121_397" to Stand.MIDDLE,
		)
	}
}
