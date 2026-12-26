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
	private fun LavaRescue.found(y: Double = 99.3, x: Double = 0.5): LavaRescue.Aim? {
		while (true) {
			val aim = aim(x, y, 0.5, -90f, 10f)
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
	fun `a drifting body has an aim nearly all the time, with one look a tick`() {
		val flat = lake(-20, 9)
		val blocks = lake(-20, 9)
		for (x in 9..20) for (z in -20..30) if ((x * 7 + z * 3) % 7 < 2) blocks.set(x, 100, z, stone)
		for ((world, most) in listOf(flat to 15, blocks to 30)) {
			val rescue = LavaRescue(world.cells, 12.0, 0.0, nanosPerTick = 0)
			var without = 0
			for (tick in 1..130) {
				val z = -4.0 + tick * 0.046
				val aim = rescue.aim(0.5, 99.3, z, -90f, 10f)
				if (aim == null) without++ else assertEquals(aim.landing, rescue.landing(0.5, 99.3, z, aim.yaw, aim.pitch, aim.sneak))
			}
			assertTrue(without <= most, "$without of 130 ticks without an aim")
		}
	}

	@Test
	fun `with nothing found it looks again a block further`() {
		val rescue = LavaRescue(lake(-40, 15).box(-40, 104, -40, 60, 104, 40, stone).cells, 12.0, 0.0)
		assertNull(rescue.found())
		assertNull(rescue.aim(1.2, 99.3, 0.5, -90f, 10f))
		assertTrue(rescue.searched)
		assertTrue(BlockPos.getX(assertNotNull(rescue.found(x = 4.5)).landing) >= 15)
	}

	@Test
	fun `a small shore close by is seen over the lava`() {
		val world = lake(-20, 20).box(4, 95, 0, 5, 99, 1, stone).box(-20, 104, -40, 20, 104, 40, stone)
		val aim = assertNotNull(LavaRescue(world.cells, 12.0, 0.0).found())
		assertTrue(aim.pitch > 0f && BlockPos.getX(aim.landing) in 4..5)
	}

	@Test
	fun `a rock in the lava is only for want of a shore`() {
		fun rock(back: Int) = lake(back, 40).box(4, 95, 0, 5, 99, 1, stone).cells
		val shore = assertNotNull(LavaRescue(rock(-3), 12.0, 0.0).found())
		assertTrue(BlockPos.getX(shore.landing) <= -3, "landing ${BlockPos.of(shore.landing)}")
		val rock = assertNotNull(LavaRescue(rock(-40), 12.0, 0.0).found())
		assertTrue(BlockPos.getX(rock.landing) in 4..5, "landing ${BlockPos.of(rock.landing)}")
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
		// The short range of an AOTV without Tuned Transmission is enough, wherever the body bobs.
		for (step in 0..18) {
			val y = 99.0 + step * 0.05
			val short = assertNotNull(LavaRescue(open.cells, 8.0, 0.0).found(y), "feet at $y")
			assertTrue(short.up && BlockPos.getY(short.landing) >= y + 7.0)
		}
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
			for (tick in 100L..120L) guard.inLava(tick)
			assertEquals(LavaGuard.Verdict.WAIT, guard.stands(121, 0.85))
			assertEquals(LavaGuard.Verdict.GO_ON, guard.stands(146, 0.85))
			guard.inLava(100 + after)
			guard.stands(110 + after, 0.85)
			return guard.stands(135 + after, 0.85)
		}
		assertEquals(LavaGuard.Verdict.STOP, second(119 * 20))
		assertEquals(LavaGuard.Verdict.GO_ON, second(121 * 20))
	}

	@Test
	fun `it waits for the last hit of the fire, but not for long, and with little health it stops`() {
		assertEquals(LavaGuard.Verdict.STOP, LavaGuard().apply { inLava(0) }.stands(20, 0.45))
		/** The tick it goes on in, and what it says then, with one hit of [loss] every 20 ticks while it burns. */
		fun after(burns: Int, loss: Double): Pair<Long, LavaGuard.Verdict> {
			val guard = LavaGuard().apply { inLava(0) }
			var health = 0.8
			for (tick in 20L..400L) {
				if (tick < 20 + burns && tick % 20 == 0L) health -= loss
				val verdict = guard.stands(tick, health)
				if (verdict != LavaGuard.Verdict.WAIT) return tick to verdict
			}
			error("it waits for ever")
		}
		assertEquals(45L to LavaGuard.Verdict.GO_ON, after(burns = 0, loss = 0.0))
		assertEquals(85L to LavaGuard.Verdict.GO_ON, after(burns = 50, loss = 0.02))
		assertEquals(120L to LavaGuard.Verdict.GO_ON, after(burns = 300, loss = 0.02))
		assertEquals(LavaGuard.Verdict.STOP, after(burns = 300, loss = 0.1).second)
	}
}
