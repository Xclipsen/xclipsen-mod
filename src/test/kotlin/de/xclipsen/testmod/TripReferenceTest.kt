package de.xclipsen.testmod

import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The calculated best time of a trip, on small made-up grounds. Feet stand at y 10. */
class TripReferenceTest {
	private val air = TripReference.Cell(0.0, 0.0)
	private val stone = TripReference.Cell(0.0, 1.0)

	/** la: Speed 330 with Autostep. */
	private val autostep = TripReference.Body(330, 1.2, 0.42, 0, 0.08, 53.0)
	private val jumping = TripReference.Body(330, 0.6, 0.42, 0, 0.08, 53.0)

	/** A floor of stone whose top is [height] (feet), null = nothing there. */
	private fun ground(height: (Int, Int) -> Int?) = TripReference.Terrain { x, y, z -> if (height(x, z)?.let { y in it - 1 downTo it - 3 } == true) stone else air }

	private fun way(body: TripReference.Body, to: BlockPos, height: (Int, Int) -> Int?): TripReference.Way? =
		TripReference(ground { x, z -> if (abs(x) > 60 || abs(z) > 20) null else height(x, z) }, body).way(BlockPos(0, 10, 0), to)

	private fun near(expected: Double, actual: Double, tolerance: Double) =
		assertTrue(abs(expected - actual) <= tolerance, "expected about $expected, got $actual")

	@Test
	fun `forty flat blocks take the sprint speed and the start`() {
		val way = assertNotNull(way(autostep, BlockPos(40, 10, 0)) { _, _ -> 10 })
		near(40 / 0.926 + 2, way.ticks, 0.2)
		near(40.0, way.blocks, 1.0E-6)
		near(143.0, 40 / TripReference.Body(100, 0.6, 0.42, 0, 0.08, 3.0).run, 1.0)
	}

	@Test
	fun `a slanted way over open ground is straight, not a staircase of grid steps`() {
		val way = assertNotNull(way(autostep, BlockPos(40, 10, 13)) { _, _ -> 10 })
		near(Math.hypot(40.0, 13.0), way.blocks, 0.3)
	}

	@Test
	fun `jump and fall times are vanilla's`() {
		assertEquals(12.0, jumping.jumpTicks(0.0))
		near(1.25, jumping.jumpHeight, 0.01)
		near(4.15, TripReference.Body(330, 0.6, 0.42, 4, 0.08, 53.0).jumpHeight, 0.05)
		assertTrue(jumping.jumpTicks(1.3).isInfinite())
		assertEquals(listOf(5.0, 9.0, 12.0, 17.0, 24.0), listOf(1.0, 3.0, 5.0, 10.0, 20.0).map(jumping::fallTicks))
	}

	@Test
	fun `a slope of full blocks costs nothing with Autostep and a jump each without`() {
		val slope = { x: Int, _: Int -> 10 + x.coerceIn(0, 10) }
		val stepped = assertNotNull(way(autostep, BlockPos(10, 20, 0), slope))
		val jumped = assertNotNull(way(jumping, BlockPos(10, 20, 0), slope))
		near(10 / 0.926 + 2, stepped.ticks, 1.0)
		assertTrue(jumped.ticks > 80, "${jumped.ticks}")
		near(10.0, stepped.rise, 1.0E-6)
	}

	@Test
	fun `one step on a flat way costs a jumper a few ticks, not the whole jump`() {
		val step = { x: Int, _: Int -> if (x < 20) 10 else 11 }
		val flat = 40 / 0.926 + 2
		val jumped = assertNotNull(way(jumping, BlockPos(40, 11, 0), step))
		assertTrue(jumped.ticks in flat + 2..flat + 6, "${jumped.ticks}")
	}

	@Test
	fun `a gap is jumped and a wide one is not`() {
		assertNotNull(way(autostep, BlockPos(20, 10, 0)) { x, _ -> if (x in 8..10) null else 10 })
		assertNull(way(autostep, BlockPos(30, 10, 0)) { x, _ -> if (x in 8..16) null else 10 })
	}

	@Test
	fun `a drop within the safe height is taken, a deeper one is not`() {
		val cliff = { x: Int, _: Int -> if (x < 10) 10 else -2 }
		val way = assertNotNull(way(autostep, BlockPos(20, -2, 0), cliff))
		near(12.0, way.deepest, 1.0E-6)
		assertNull(way(TripReference.Body(330, 1.2, 0.42, 0, 0.08, 3.0), BlockPos(20, -2, 0), cliff))
	}

	@Test
	fun `a wall is walked around and a closed room has no way`() {
		val around = assertNotNull(way(autostep, BlockPos(20, 10, 0)) { x, z -> if (x == 10 && z in -5..5) 14 else 10 })
		assertTrue(around.blocks > 22 && around.blocks < 27, "${around.blocks}")
		assertNull(way(autostep, BlockPos(20, 10, 0)) { x, z -> if (maxOf(abs(x - 20), abs(z)) == 3) 14 else 10 })
	}

	@Test
	fun `a passage two blocks high is open, one block is not`() {
		fun under(ceiling: Int): TripReference.Way? = TripReference(
			{ x, y, z -> if (y == 9 && abs(z) <= 1 && x in -2..22 || x == 10 && y == ceiling || abs(z) == 2 && y in 9..14) stone else air }, autostep,
		).way(BlockPos(0, 10, 0), BlockPos(20, 10, 0))
		assertNotNull(under(12))
		assertNull(under(11))
	}

	@Test
	fun `harmful ground is never walked on`() {
		val fire = TripReference.Cell(0.0, 1.0, harmful = true)
		val reference = TripReference({ x, y, z -> if (y != 9 || abs(z) > 3 || x !in -2..22) air else if (x in 9..12 && z != 3) fire else stone }, autostep)
		val way = assertNotNull(reference.way(BlockPos(0, 10, 0), BlockPos(20, 10, 0)))
		assertTrue(way.blocks > 20.4, "${way.blocks}")
	}
}
