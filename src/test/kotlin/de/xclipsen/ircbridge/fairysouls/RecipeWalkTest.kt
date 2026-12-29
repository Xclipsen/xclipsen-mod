package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.BodyStep
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which place of a known way comes next. */
class RecipeWalkTest {
	private val soul = FairySoul("safari_0_70_0", IslandType.SAFARI, BlockPos(0, 70, 0), BlockPos(0, 70, 1), emptySet(), null)

	/** A place every ten blocks from x 0 to 100. */
	private val straight = (0..10).map { BlockPos(it * 10, 70, 0) }
	private var loaded: (BlockPos) -> Boolean = { true }

	private fun walk(vararg steps: SoulStep = arrayOf(SoulStep.Along(straight))) = RecipeWalk(SoulRecipe(soul, false, steps.toList())) { loaded(it) }

	private fun RecipeWalk.goOn(at: BlockPos) = goOn(at.x + 0.5, at.y.toDouble(), at.z + 0.5)
	private fun RecipeWalk.goOn(x: Int) = goOn(BlockPos(x, 70, 0))?.x
	private fun RecipeWalk.fallBack(x: Int) = fallBack(x + 0.5, 70.0, 0.5)?.x

	@Test
	fun `each leg goes forty blocks ahead, to the end`() {
		val walk = walk()
		assertEquals(listOf(40, 80, 100, null), listOf(0, 40, 80, 100).map { walk.goOn(it) })
	}

	@Test
	fun `only as far as the world is loaded, or else to the next place`() {
		loaded = { it.x <= 60 }
		val walk = walk()
		assertEquals(listOf(40, 60, 70), listOf(0, 40, 60).map { walk.goOn(it) })
	}

	@Test
	fun `where the body goes on by itself there is no goal, and the one before is that very cell`() {
		val moves = listOf(BodyStep(12.5, 60.0, 0.5))
		val walk = walk(SoulStep.Along(straight.take(3)), SoulStep.Go(BlockPos(12, 70, 0)), SoulStep.Move(moves), SoulStep.Go(BlockPos(15, 60, 0)))
		assertEquals(20, walk.goOn(0))
		assertTrue(walk.hasMovesAhead && !walk.isExact)
		assertEquals(12, walk.goOn(20))
		assertTrue(walk.hasMovesAhead && walk.isExact && walk.moves == null)
		assertNull(walk.goOn(12))
		assertEquals(moves, walk.moves)
		assertFalse(walk.hasMovesAhead)
		assertEquals(15, walk.goOn(12))
		assertTrue(!walk.isExact && walk.moves == null)
		assertNull(walk.goOn(15))
		assertNull(walk.moves)
	}

	@Test
	fun `an etherwarp begins at the very cell too, and is no goal either`() {
		val block = BlockPos(40, 90, 0)
		val walk = walk(SoulStep.Go(BlockPos(12, 70, 0)), SoulStep.Etherwarp(block), SoulStep.Go(BlockPos(42, 91, 0)))
		assertEquals(12, walk.goOn(0))
		assertTrue(walk.hasMovesAhead && walk.isExact && walk.onto == null)
		assertNull(walk.goOn(12))
		assertEquals(block, walk.onto)
		assertNull(walk.moves)
		assertEquals(42, walk.goOn(40))
		assertTrue(!walk.isExact && walk.onto == null)
	}

	@Test
	fun `before it digs it goes to that very cell, and what it digs is no goal`() {
		val first = SoulStep.Dig(listOf(BlockPos(14, 70, 0)))
		val second = SoulStep.Dig(listOf(BlockPos(18, 70, 0)), isBoom = true)
		val walk = walk(SoulStep.Go(BlockPos(12, 70, 0)), first, SoulStep.Go(BlockPos(16, 70, 0)), second, SoulStep.Go(BlockPos(20, 70, 0)))
		assertEquals(12, walk.goOn(0))
		assertTrue(walk.isExact && walk.hasMovesAhead && walk.dig == null)
		assertNull(walk.goOn(12))
		assertTrue(walk.dig === first && walk.isFirstDig && walk.hasMovesAhead)
		assertEquals(16, walk.goOn(12))
		assertTrue(walk.isExact && walk.dig == null && !walk.isFirstDig)
		assertNull(walk.goOn(16))
		assertTrue(walk.dig === second && !walk.isFirstDig && !walk.hasMovesAhead)
		assertEquals(20, walk.goOn(16))
		assertTrue(!walk.isExact && walk.dig == null)
		assertNull(walk.goOn(20))
	}

	@Test
	fun `it joins the way where it is nearest, and not a floor above that`() {
		assertEquals(90, walk().goOn(BlockPos(52, 70, 7))?.x)
		// There on one floor and back on the one below.
		val floors = straight + straight.reversed().map { it.below(10) }
		assertEquals(BlockPos(10, 60, 0), walk(SoulStep.Along(floors)).goOn(BlockPos(46, 62, 0)))
	}

	@Test
	fun `without a way it tries half as far, down to the next place, and that is the end`() {
		val walk = walk()
		assertEquals(40, walk.goOn(0))
		assertEquals(20, walk.fallBack(0))
		assertEquals(10, walk.fallBack(0))
		// From there it looks as far ahead as ever, but not again to where no way led.
		assertEquals(50, walk.goOn(10))
		assertEquals(30, walk.fallBack(10))
		// Except to the very next place.
		assertEquals(20, walk.fallBack(10))
		assertNull(walk.fallBack(10))
	}

	@Test
	fun `carried off it joins the way anew, and does not try the same place for ever`() {
		val walk = walk()
		walk.goOn(0)
		assertEquals(80, walk.goOn(40))
		// A `/warp` was to help and led back to the start.
		assertEquals(20, walk.fallBack(0))
		assertEquals(60, walk.goOn(20))
		assertEquals(100, walk.goOn(60))
		assertEquals(20, walk.fallBack(0))
		assertEquals(60, walk.goOn(20))
		assertEquals(90, walk.goOn(60))
		assertEquals(10, walk.fallBack(0))
		var legs = 0
		var at = 10
		while (true) {
			val goal = walk.goOn(at) ?: break
			at = if (goal <= 60) goal else walk.fallBack(0) ?: break
			assertTrue(++legs < 30)
		}
	}

	@Test
	fun `the next goal is named on the run, but not at the end nor after a leg that had to fall back`() {
		val walk = walk()
		walk.goOn(0)
		assertFalse(walk.isClose(30.5, 70.0, 0.5))
		assertTrue(walk.isClose(34.5, 70.0, 0.5))
		walk.fallBack(0)
		assertFalse(walk.isClose(19.5, 70.0, 0.5))
		listOf(20, 60).forEach { walk.goOn(it) }
		assertFalse(walk.isClose(99.5, 70.0, 0.5))
	}

	@Test
	fun `one step after the other`() {
		val cell = BlockPos(103, 71, 2)
		val walk = walk(SoulStep.Along(straight), SoulStep.Go(cell))
		listOf(0, 40, 80).forEach { walk.goOn(it) }
		assertEquals(cell, walk.goOn(BlockPos(100, 70, 0)))
		assertNull(walk.goOn(cell))
		assertEquals(cell, walk(SoulStep.Go(cell)).goOn(BlockPos(0, 70, 0)))
	}
}
