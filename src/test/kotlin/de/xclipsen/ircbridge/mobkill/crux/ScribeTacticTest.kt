package de.xclipsen.ircbridge.mobkill.crux

import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ScribeTacticTest {
	/**
	 * Draws a hollow X on 9 by 9 row by row, two blocks in five ticks, from 16 on. A block turns once the look was on it for three ticks, unless it is [hidden],
	 * or when somebody walks over it. Afterwards the beam takes 20 s a second from who stands still.
	 */
	private class Scribe(val hidden: Set<Long> = emptySet(), val stubborn: Set<Long> = emptySet(), val plan: List<Long> = X) : ArenaMob("Scribe", 130.0) {
		var since = -1L
		var over = false
		var drawn = 0
		val coal = LinkedHashSet<Long>()
		private val looked = HashMap<Long, Int>()
		var still = 0
		override fun takes(arena: CruxArena) = since < 0
		override val blocks get() = coal
		override fun sees(block: Long) = block !in hidden

		override fun tick(arena: CruxArena) {
			if (!over && since < 0 && health <= 66.0) since = arena.tick
			if (since < 0) return
			val ticks = arena.tick - since
			if (ticks > 15 && ticks % 5 < 2 && drawn < plan.size) coal += plan[drawn++]
			coal.removeAll { block ->
				val on = arena.angleTo(BlockPos.getX(block) + 0.5, BlockPos.getY(block) + 1.0, BlockPos.getZ(block) + 0.5) < 6.0 && block !in hidden && block !in stubborn
				if (on) looked.merge(block, 1, Int::plus)
				val over = floor(arena.x).toInt() == BlockPos.getX(block) && floor(arena.z).toInt() == BlockPos.getZ(block)
				over || (looked[block] ?: 0) >= 3
			}
			if (drawn < plan.size) return
			if (coal.isEmpty()) {
				since = -1
				over = true
				return
			}
			still = if (arena.speed < 0.1) still + 1 else 0
			if (still >= 40) {
				still = 0
				arena.lose(20)
			}
		}
	}

	@Test
	fun `turns the whole pattern with the look, always on the move, and finishes it`() {
		val scribe = Scribe()
		val arena = CruxArena(ScribeTactic(), scribe)
		assertTrue(arena.run { tactic.inPhase })
		assertEquals(3, arena.hits)
		assertTrue(arena.run { scribe.over }, "${scribe.coal.size} left")
		assertTrue(arena.tick - 0 < 400, "${arena.tick} ticks")
		assertTrue(arena.run { scribe.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
		assertEquals(6, arena.hits)
		assertTrue(arena.orders.filterIsInstance<MobOrder.Gaze>().count { !it.moving } < 25, "it stands only until the first block")
	}

	@Test
	fun `blocks that cannot be seen are walked over`() {
		val hidden = X.filterIndexed { index, _ -> index % 9 == 0 }.toSet()
		val scribe = Scribe(hidden = hidden)
		val arena = CruxArena(ScribeTactic(), scribe)
		assertTrue(arena.run { scribe.over }, "${scribe.coal.size} left")
		assertEquals(hidden, arena.orders.filterIsInstance<MobOrder.StepOn>().map { it.block }.toSet())
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `one the look does not turn is walked over, too`() {
		val scribe = Scribe(stubborn = setOf(X.last()))
		val arena = CruxArena(ScribeTactic(), scribe)
		assertTrue(arena.run { scribe.over })
		assertTrue(arena.orders.any { it is MobOrder.StepOn && it.block == X.last() })
	}

	@Test
	fun `a block that stays coal whatever is done ends with the time limit`() {
		val scribe = object : ArenaMob("Scribe", 60.0) {
			override fun takes(arena: CruxArena) = false
			override val blocks = listOf(BlockPos.asLong(3, 99, 3))
			override fun tick(arena: CruxArena) = Unit
		}
		val arena = CruxArena(ScribeTactic(), scribe)
		assertTrue(arena.run { order is MobOrder.Leave })
		assertTrue(arena.tick in ScribeTactic.SOLVE_LIMIT_TICKS..ScribeTactic.SOLVE_LIMIT_TICKS + 10)
	}

	@Test
	fun `the look goes to the nearest one first and stays on it`() {
		val tactic = ScribeTactic()
		val near = BlockPos.asLong(1, 99, 0)
		val far = BlockPos.asLong(-4, 99, -3)
		fun view(tick: Long, yaw: Float) = MobView(tick, 0.5, 100.0, 4.0, 101.62, yaw, 25.0f, 0.0, 103.0, 0.0, 43.0, blocks = listOf(far, near))
		val first = assertIs<MobOrder.Gaze>(tactic.order(view(1, 180.0f)))
		assertEquals(1.5, first.x)
		assertEquals(1.5, assertIs<MobOrder.Gaze>(tactic.order(view(2, 150.0f))).x, "also when the other one is nearer on the way")
	}

	private companion object {
		/** 28 blocks. */
		val X: List<Long> = buildList {
			for (z in -4..4) for (x in -4..4) if (abs(abs(x) - abs(z)) == 1 && (abs(x) + abs(z)) > 1) add(BlockPos.asLong(x, 99, z))
		}
	}
}
