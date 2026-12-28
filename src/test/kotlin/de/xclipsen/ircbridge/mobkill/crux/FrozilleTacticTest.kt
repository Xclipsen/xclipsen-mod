package de.xclipsen.ircbridge.mobkill.crux

import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FrozilleTacticTest {
	/** Jumps 4 blocks away at 31 health into 26 blocks of ice, which break [answer] ticks after a click; [deaf] ones only after the third. */
	private class Frozille(val answer: Int = 3, val deaf: Int = 0, val hard: Int = 0, val hides: Boolean = false) : ArenaMob("Frozille", 135.0) {
		var since = -1L
		var over = false
		var boomed = false
		val ice = LinkedHashSet<Long>()
		private val clicks = HashMap<Long, Int>()
		private val breaking = HashMap<Long, Long>()
		private var now = 0L
		override val isVulnerable get() = since < 0
		override val blocks get() = ice

		/** The far side only from the other side. */
		private var playerZ = 0.0
		override fun sees(block: Long) = !hides || (BlockPos.getZ(block) < z) == (playerZ < z)

		override fun clicked(block: Long) {
			if (block !in ice) return
			val count = clicks.merge(block, 1, Int::plus)!!
			if (block in unbreakable || (block in tough && count < 3)) return
			breaking.putIfAbsent(block, now + answer)
		}

		private val unbreakable = HashSet<Long>()
		private val tough = HashSet<Long>()

		override fun tick(arena: CruxArena) {
			now = arena.tick
			playerZ = arena.z
			if (!over && since < 0 && health <= 31.0) {
				since = arena.tick
				z = -2.0
				for (dx in -1..1) for (dy in 0..2) for (dz in -1..1) if (dx != 0 || dy != 1 || dz != 0) ice += BlockPos.asLong(dx, 100 + dy, -2 + dz)
				unbreakable += ice.take(hard)
				tough += ice.take(deaf)
			}
			if (since < 0) return
			ice.removeAll { block -> breaking[block]?.let { it <= now } == true }
			if (ice.isEmpty()) {
				since = -1
				over = true
			} else if (arena.tick - since >= 200) {
				since = -1
				boomed = true
				ice.clear()
				if (arena.distance < 6.0) arena.lose(180)
			}
		}
	}

	@Test
	fun `breaks all of the ice in time with one click a block, one more hit and it is dead`() {
		val frozille = Frozille()
		val arena = CruxArena(FrozilleTactic(), frozille)
		assertTrue(arena.run { tactic.inPhase })
		assertEquals(5, arena.hits)
		val since = arena.tick
		assertTrue(arena.run { frozille.over || frozille.boomed })
		assertTrue(arena.tick - since < FrozilleTactic.RUN_TICKS, "${arena.tick - since} ticks")
		assertTrue(arena.run { frozille.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
		assertEquals(6, arena.hits)
	}

	@Test
	fun `a block that stands gets another click after a moment`() {
		val frozille = Frozille(deaf = 4)
		val arena = CruxArena(FrozilleTactic(), frozille)
		assertTrue(arena.run { frozille.over || frozille.boomed })
		assertTrue(frozille.over)
	}

	@Test
	fun `no click twice before the answer can be there`() {
		val tactic = FrozilleTactic()
		val cube = (0 until 12).map { BlockPos.asLong(it % 3, 100 + it / 3, 0) }
		fun view(tick: Long, health: Double?) = MobView(tick, 1.5, 100.0, 4.0, 101.62, 180.0f, 0.0f, 1.0, 100.0, 0.0, health, blocks = cube)
		tactic.order(MobView(1, 1.5, 100.0, 4.0, 101.62, 180.0f, 0.0f, 1.0, 100.0, 0.0, 50.0))
		val block = assertNotNull(assertIs<MobOrder.Break>(tactic.order(view(2, 27.0))).block)
		tactic.clicked(block, 2)
		assertTrue(block !in assertIs<MobOrder.Break>(tactic.order(view(3, 27.0))).due)
		assertTrue(block !in assertIs<MobOrder.Break>(tactic.order(view(7, 27.0))).due)
		assertTrue(block in assertIs<MobOrder.Break>(tactic.order(view(8, 27.0))).due)
	}

	@Test
	fun `ice left after 9 seconds means run, and later on a new start`() {
		val frozille = Frozille(hard = 2)
		val arena = CruxArena(FrozilleTactic(), frozille)
		assertTrue(arena.run { order is MobOrder.KeepAway })
		assertTrue(arena.tick - frozille.since in 178..182, "${arena.tick - frozille.since}")
		assertTrue(arena.run { frozille.boomed })
		assertEquals(0, arena.secondsLost)
		assertTrue(arena.run(100) { !tactic.inPhase })
	}

	@Test
	fun `ice that never shows means run as well`() {
		val tactic = FrozilleTactic()
		fun view(tick: Long, health: Double?) = MobView(tick, 1.5, 100.0, 4.0, 101.62, 180.0f, 0.0f, 1.0, 100.0, 0.0, health)
		tactic.order(view(1, 43.0))
		assertIs<MobOrder.Gaze>(tactic.order(view(2, 20.0)))
		assertIs<MobOrder.KeepAway>(tactic.order(view(182, 20.0)))
		assertIs<MobOrder.Leave>(tactic.order(view(242, 20.0)))
	}

	@Test
	fun `ice that does not show from here sends the feet round`() {
		val frozille = Frozille(hides = true)
		val arena = CruxArena(FrozilleTactic(), frozille)
		assertTrue(arena.run { order.let { it is MobOrder.Break && it.around } })
	}

	@Test
	fun `no Living Metal or too little Rift Time means no fight`() {
		assertNull(FrozilleTactic.problem(metal = true, riftSeconds = 240))
		assertTrue(FrozilleTactic.problem(metal = false, riftSeconds = 900)!!.contains("Living Metal"))
		assertTrue(FrozilleTactic.problem(metal = true, riftSeconds = 239)!!.contains("Rift Time"))
		assertNotNull(FrozilleTactic.problem(metal = true, riftSeconds = -1))
	}
}
