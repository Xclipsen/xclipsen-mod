package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.travel.BlockBody
import de.xclipsen.ircbridge.automation.travel.BlockWorld
import de.xclipsen.ircbridge.automation.travel.SpotSteps
import de.xclipsen.ircbridge.automation.travel.Transmission
import de.xclipsen.ircbridge.automation.travel.WalkCells
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import de.xclipsen.ircbridge.automation.travel.bring
import de.xclipsen.ircbridge.fairysouls.SoulBody.Stand
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The exact places to click a soul from, on the real ground of the souls that need one. */
class SoulSpotsTest {
	/** Armor stands: the box around the head alone, and a whole one whose feet are 1.25 blocks below the listed place, as in the simulation. */
	private enum class Hitbox(val low: Double, val high: Double) {
		HEAD(0.0, 0.54),
		WHOLE(-1.25, 0.725);

		fun at(soul: BlockPos) = AABB(soul.x + 0.25, soul.y + low, soul.z + 0.25, soul.x + 0.75, soul.y + high, soul.z + 0.75)
	}

	private class Case(val world: BlockWorld, val box: AABB, val name: String) {
		val sight = world.sight()
		val spots = SoulSpots(world.cells, sight, box)

		/** What the bot goes to: the first kind there is. */
		val stand: Stand?
			get() = Stand.entries.firstOrNull { if (it.isExact) spots(it).isNotEmpty() else !SoulStands.find(world.cells, sight, box, clear = it.isClear).isEmpty() }

		fun spots(stand: Stand): Collection<SoulSpot> = when (stand) {
			Stand.SPOT, Stand.PART_SPOT -> spots.find(clear = stand.isClear)
			Stand.HOP, Stand.PART_HOP -> spots.findHops(WalkPhysics.VANILLA, clear = stand.isClear)
			else -> emptyMap()
		}.values
	}

	/** A soul with both boxes; where a block fills the place of the head, only the whole one can be clicked. */
	private fun cases(id: String): List<Case> {
		val world = SoulGround.all.getValue(id)
		val soul = FairySouls.all.first { it.id == id }.at
		return Hitbox.entries.filter { it == Hitbox.WHOLE || world.getBlockState(soul).getShape(world, soul).isEmpty }.map { Case(world, it.at(soul), "$id $it") }
	}

	private fun cases() = SoulGround.all.keys.flatMap(::cases)

	private fun eyes(x: Double, y: Double, z: Double, sneaks: Boolean) = Vec3(x, y + if (sneaks) 1.27 else 1.62, z)

	@Test
	fun `every soul on real ground has a place, and no more is asked for than it needs`() {
		assertEquals(NEEDS.entries.joinToString("\n"), SoulGround.all.keys.joinToString("\n") { id -> "$id=${cases(id).map { it.stand }}" })
	}

	@Test
	fun `a body at a spot stays there, and the game's crosshair meets the soul`() {
		for (case in cases()) for (spot in case.spots(Stand.SPOT) + case.spots(Stand.PART_SPOT)) {
			val name = "${case.name} at ${spot.x} ${spot.y} ${spot.z}"
			val body = BlockBody(case.world, spot.x, spot.y, spot.z, 0.4)
			repeat(20) { body.tick(sneak = spot.sneaks) }
			assertTrue(abs(body.x - spot.x) + abs(body.y - spot.y) + abs(body.z - spot.z) < 1.0E-3 && !body.hurt, name)
			val eye = eyes(spot.x, spot.y, spot.z, spot.sneaks)
			assertTrue(case.world.picks(eye, assertNotNull(SoulStands.aim(case.sight, eye, case.box), name), case.box), name)
			assertEquals(spot.isClear, SoulStands.isClear(case.sight, eye, case.box), name)
		}
	}

	@Test
	fun `in a jump on the spot the crosshair is on the soul for at least as long as it says`() {
		var hops = 0
		for (case in cases()) for (spot in case.spots(Stand.HOP) + case.spots(Stand.PART_HOP)) {
			val hop = assertNotNull(case.spots.hop(spot.x, spot.y, spot.z, WalkPhysics.VANILLA, spot.isClear))
			val body = BlockBody(case.world, spot.x, spot.y, spot.z, 0.4)
			var ticks = 0
			for (tick in 0 until 30) {
				body.tick(jump = tick == 0)
				if (case.world.picks(Vec3(body.x, body.y + 1.62, body.z), hop.yaw, hop.pitch, case.box)) ticks++
				if (body.onGround) break
			}
			assertTrue(hop.ticks in 3..ticks, "${case.name} at ${spot.x} ${spot.y} ${spot.z}: $ticks instead of ${hop.ticks}")
			assertEquals(spot.y, body.y, 1.0E-3)
			hops++
		}
		assertTrue(hops > 5)
	}

	@Test
	fun `a free look at the head is one with room around it`() {
		BlockWorld.boot()
		val box = Hitbox.WHOLE.at(BlockPos(0, 100, 0))
		val eye = Vec3(0.5, 101.62, -2.0)
		// A wall from so far beside the middle of the head on.
		for ((wall, isClear) in listOf(0.1 to true, 0.03 to false, -0.1 to false)) {
			assertEquals(isClear, SoulStands.isClear({ from, to -> maxOf(from.x, to.x) < 0.5 + wall }, eye, box), "$wall")
		}
		// Nothing but the head is to be seen.
		assertTrue(SoulStands.isClear({ _, to -> to.y > 100.0 }, eye, box))
	}

	@Test
	fun `small steps bring a body from anywhere in the cell to a place that will do, however fast it is, and it never falls`() {
		for (case in cases()) {
			val stand = case.stand?.takeIf { it.isExact } ?: continue
			val spots = case.spots(stand)
			for (spot in spots) for (speed in listOf(0.1, 0.4, 0.5)) {
				val random = Random(1)
				val physics = WalkPhysics(speed = speed)
				var starts = 0
				repeat(20) {
					val x = BlockPos.getX(spot.cell) + random.nextDouble()
					val z = BlockPos.getZ(spot.cell) + random.nextDouble()
					if (!Transmission.noCollision(case.world.cells, x, spot.y, z)) return@repeat
					starts++
					val body = BlockBody(case.world, x, spot.y, z, speed)
					body.yaw = random.nextFloat() * 360.0f
					val ticks = SpotSteps().bring(case.world.cells, body, physics, spot.x, spot.z) { px, py, pz ->
						if (spot.hops) case.spots.hop(px, py, pz, physics, spot.isClear) != null else case.spots.sees(px, py, pz, spot.sneaks, spot.isClear)
					}
					val name = "${case.name} ${spot.x} ${spot.y} ${spot.z}, speed $speed, from $x $z: in the end ${body.x} ${body.y} ${body.z}"
					assertTrue(ticks > 0, name)
					assertTrue(body.y > spot.y - WalkCells.STEP_HEIGHT && !body.hurt, name)
				}
				assertTrue(starts > 0)
			}
		}
	}

	@Test
	fun `the reach stays three blocks, and no spot is in a wall, in the soul or where it hurts`() {
		BlockWorld.boot()
		val stone = Blocks.STONE.defaultBlockState()
		val soul = BlockPos(0, 100, 0)
		val open = BlockWorld().box(-8, 99, -8, 8, 99, 8, stone)
		val case = Case(open, Hitbox.WHOLE.at(soul), "open")
		val spots = case.spots.find()
		assertTrue(spots.size > 20)
		for (spot in spots.values) {
			assertTrue(case.box.distanceToSqr(eyes(spot.x, spot.y, spot.z, spot.sneaks)) <= 9.0)
			assertTrue(!SoulStands.isInside(spot.x, spot.y, spot.z, case.box, 0.0))
		}
		// Asked for others, it names none of those again.
		assertTrue(case.spots.find(spots.keys).isEmpty())
		for (hurts in listOf(Blocks.FIRE, Blocks.LAVA)) {
			val world = BlockWorld().box(-8, 99, -8, 8, 99, 8, stone).box(-8, 100, -8, 8, 100, 8, hurts.defaultBlockState())
			assertTrue(SoulSpots(world.cells, world.sight(), Hitbox.WHOLE.at(soul)).find().isEmpty())
		}
		// Walled in on all sides.
		val shut = BlockWorld().box(-8, 99, -8, 8, 99, 8, stone).box(-1, 98, -1, 1, 102, 1, stone).set(0, 99, 0, Blocks.AIR.defaultBlockState()).set(0, 100, 0, Blocks.AIR.defaultBlockState())
		assertNull(Case(shut, Hitbox.WHOLE.at(soul), "shut").stand)
	}

	@Test
	fun `no jump beside an edge, neither to go to nor to stop at`() {
		BlockWorld.boot()
		val world = BlockWorld().box(-2, 99, -2, 2, 99, 2, Blocks.STONE.defaultBlockState())
		// Too high for a click from the ground.
		val case = Case(world, Hitbox.HEAD.at(BlockPos(0, 105, 0)), "platform")
		assertEquals(Stand.HOP, case.stand)
		assertNotNull(case.spots.hop(1.5, 100.0, 0.5, WalkPhysics.VANILLA))
		// Half a block of ground is left beside the middle of the feet there, and here less than that.
		assertNotNull(case.spots.hop(2.5, 100.0, 0.5, WalkPhysics.VANILLA))
		assertNull(case.spots.hop(2.6, 100.0, 0.5, WalkPhysics.VANILLA))
	}

	private companion object {
		/**
		 * What the souls need, with the box of the head alone and with a whole one, in the order of the file. From the middle of a cell
		 * beside them the head of the two in the Spider's Den that Hypixel gave no answer for is behind a block, and here it is not.
		 */
		val NEEDS = mapOf(
			"hub_-261_56_115" to listOf(Stand.SPOT, Stand.SPOT),
			"hub_-133_74_133" to listOf(Stand.MIDDLE, Stand.MIDDLE),
			"hub_-77_74_-152" to listOf(Stand.SPOT, Stand.SPOT),
			"hub_-52_161_73" to listOf(Stand.SPOT, Stand.SPOT),
			"hub_87_68_-154" to listOf(Stand.SPOT, Stand.SPOT),
			"deep_caverns_-79_98_-441" to listOf(Stand.SPOT, Stand.SPOT),
			"dwarven_mines_-139_220_-89" to listOf(Stand.SPOT, Stand.SPOT),
			"dwarven_mines_20_121_240" to listOf(Stand.PART_HOP, Stand.PART_HOP),
			"galatea_-696_76_-44" to listOf(Stand.SPOT, Stand.SPOT),
			"galatea_-586_90_-26" to listOf(Stand.HOP, Stand.HOP),
			"spider_den_-222_74_-361" to listOf(Stand.SPOT, Stand.SPOT),
			"spider_den_-309_63_-185" to listOf(Stand.SPOT, Stand.SPOT),
			"spider_den_-140_85_-335" to listOf(Stand.SPOT, Stand.SPOT),
			// A head block on a wall fills all of the stand but its top.
			"crimson_isle_-383_71_-883" to listOf(Stand.PART_HOP),
			"crimson_isle_-247_44_-512" to listOf(Stand.SPOT, Stand.SPOT),
		)
	}
}
