package de.xclipsen.ircbridge.automation.travel

import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [LavaRescue] and [LavaGuard]: a body in a lake of lava, its camera towards +x (yaw -90). */
class LavaRescueTest {
	init {
		BlockWorld.boot()
	}

	private val stone = Blocks.STONE.defaultBlockState()
	private val lava = Blocks.LAVA.defaultBlockState()

	/** A lake with its surface at y 100 between the shores at x [back] and [ahead]; the body swims at x 0.5. */
	private fun lake(back: Int, ahead: Int, bank: Int = 100): BlockWorld =
		BlockWorld().box(-60, 80, -40, 60, bank - 1, 40, stone).box(back + 1, 90, -40, ahead - 1, bank - 1, 40, Blocks.AIR.defaultBlockState())
			.box(back + 1, 90, -40, ahead - 1, 99, 40, lava)

	/** Everything [LavaRescue.aim] finds, call after call. */
	private fun LavaRescue.found(y: Double = 99.3): LavaRescue.Aim? {
		while (true) {
			val aim = aim(0.5, y, 0.5, -90f, 10f)
			if (aim != null || searched) return aim
		}
	}

	@Test
	fun `the shore with less turning wins over the nearer one`() {
		val world = lake(-3, 8)
		val rescue = LavaRescue(world.cells, 12.0, 0.0)
		val aim = assertNotNull(rescue.found())
		assertTrue(BlockPos.getX(aim.landing) >= 8 && !aim.sneak && !aim.up)
		assertTrue(aim.ticks < 5.0, "${aim.ticks} ticks")
		assertEquals(aim.landing, rescue.landing(0.5, 99.3, 0.5, aim.yaw, aim.pitch, sneak = false))
		assertEquals(LiquidCells.DRY, LiquidCells.kind(world.cells, aim.landing))
	}

	@Test
	fun `with nothing ahead it turns round`() {
		val aim = assertNotNull(LavaRescue(lake(-3, 40).cells, 12.0, 0.0).found())
		assertTrue(BlockPos.getX(aim.landing) <= -3)
		assertTrue(abs(aim.yaw - 90f) < 90f, "yaw ${aim.yaw}")
	}

	@Test
	fun `a click that was turned down is not aimed at again`() {
		val rescue = LavaRescue(lake(-3, 8).cells, 12.0, 0.0)
		val first = assertNotNull(rescue.found())
		rescue.refuse(first)
		assertFalse(rescue.searched)
		assertTrue(assertNotNull(rescue.found()).landing != first.landing)
		val open = LavaRescue(lake(-20, 20).cells, 12.0, 0.0)
		open.refuse(assertNotNull(open.found()))
		assertNull(open.found(y = 98.3))
	}

	@Test
	fun `a body that drifts gets another aim`() {
		val world = lake(-20, 9)
		val rescue = LavaRescue(world.cells, 12.0, 0.0)
		val first = assertNotNull(rescue.found())
		// A wall comes between: the shot is no longer the one that was found.
		world.box(4, 99, -40, 4, 101, 40, stone)
		val second = rescue.found()
		assertTrue(second == null || second.landing != first.landing || second.pitch != first.pitch)
		if (second != null && !second.up) assertEquals(second.landing, rescue.landing(0.5, 99.3, 0.5, second.yaw, second.pitch, second.sneak))
	}

	@Test
	fun `out of reach of a transmission an etherwarp goes onto the hill behind`() {
		val world = lake(-40, 20)
		for (x in 21..40) world.box(x, 100, -40, x, 79 + x, 40, stone)
		val aim = assertNotNull(LavaRescue(world.cells, 12.0, 57.0).found())
		assertTrue(aim.sneak && BlockPos.getX(aim.landing) > 20, "landing ${BlockPos.of(aim.landing)}")
	}

	@Test
	fun `from the air it looks down for the shore`() {
		val aim = assertNotNull(LavaRescue(lake(-20, 8).cells, 12.0, 0.0).found(y = 107.0))
		assertTrue(aim.pitch > 0f && BlockPos.getY(aim.landing) == 100 && BlockPos.getX(aim.landing) >= 8)
	}

	@Test
	fun `with no shore in reach it goes up, under a ceiling and without a wand it swims`() {
		val open = lake(-20, 20)
		val up = assertNotNull(LavaRescue(open.cells, 12.0, 0.0).found())
		assertTrue(up.up && up.pitch == -90f && BlockPos.getY(up.landing) >= 107)
		assertNull(LavaRescue(lake(-20, 20).box(-20, 104, -40, 20, 104, 40, stone).cells, 12.0, 0.0).found())
		assertNull(LavaRescue(open.cells, 0.0, 0.0).found())
	}

	@Test
	fun `the swim goes to the nearest bank that can be climbed`() {
		val flush = lake(-3, 8)
		val way = assertNotNull(LavaRescue(flush.cells, 0.0, 0.0).shore(0.5, 97.0, 0.5, WalkPhysics.VANILLA))
		assertEquals(BlockPos.asLong(0, 99, 0), way.first())
		assertEquals(BlockPos.asLong(-3, 100, 0), way.last())
		assertEquals(4, way.size)
		// The near bank a block higher: the far one, or none within reach.
		val high = lake(-3, 8).box(-9, 100, -40, -3, 100, 40, stone)
		assertEquals(8, BlockPos.getX(assertNotNull(LavaRescue(high.cells, 0.0, 0.0).shore(0.5, 99.3, 0.5, WalkPhysics.VANILLA)).last()))
		assertNull(LavaRescue(lake(-20, 20).cells, 0.0, 0.0).shore(0.5, 99.3, 0.5, WalkPhysics.VANILLA))
		assertNull(LavaRescue(flush.cells, 0.0, 0.0).shore(-10.5, 100.0, 0.5, WalkPhysics.VANILLA))
	}

	@Test
	fun `the same trap twice within two minutes stops the trip`() {
		fun second(after: Long): LavaGuard.Verdict {
			val guard = LavaGuard()
			for (tick in 100L..120L) assertFalse(guard.inLava(tick, 0, LavaGuard.NO_SHORE))
			assertEquals(LavaGuard.Verdict.GO_ON, guard.stands(121, 0.85))
			guard.inLava(100 + after, 0, LavaGuard.NO_SHORE)
			return guard.stands(110 + after, 0.85)
		}
		assertEquals(LavaGuard.Verdict.STOP, second(119 * 20))
		assertEquals(LavaGuard.Verdict.GO_ON, second(121 * 20))
	}

	@Test
	fun `with little health it waits, with less it stops`() {
		fun after(health: Double) = LavaGuard().apply { inLava(0, 0, LavaGuard.NO_SHORE) }.stands(20, health)
		assertEquals(LavaGuard.Verdict.GO_ON, after(0.85))
		assertEquals(LavaGuard.Verdict.WAIT, after(0.6))
		assertEquals(LavaGuard.Verdict.STOP, after(0.45))
		val guard = LavaGuard().apply { inLava(0, 0, LavaGuard.NO_SHORE) }
		assertEquals(LavaGuard.Verdict.WAIT, guard.stands(20, 0.6))
		assertEquals(LavaGuard.Verdict.WAIT, guard.stands(319, 0.6))
		assertEquals(LavaGuard.Verdict.GO_ON, guard.stands(320, 0.6))
	}

	@Test
	fun `a rescue that does not get out calls the player`() {
		val guard = LavaGuard()
		assertFalse(guard.inLava(1_000, 0, LavaGuard.NO_SHORE))
		assertFalse(guard.inLava(1_059, 1, LavaGuard.NO_SHORE))
		assertFalse(guard.inLava(1_059, 2, 3))
		assertTrue(guard.inLava(1_059, 2, 4))
		assertTrue(guard.inLava(1_060, 0, 1))
		guard.reset()
		assertFalse(guard.inLava(1_070, 0, 1))
		assertEquals(LavaGuard.Verdict.GO_ON, guard.stands(1_080, 1.0))
	}
}
