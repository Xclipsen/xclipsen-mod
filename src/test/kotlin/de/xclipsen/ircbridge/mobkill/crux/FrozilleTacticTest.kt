package de.xclipsen.ircbridge.mobkill.crux

import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FrozilleTacticTest {
	/**
	 * With the hit that takes it to 22 health or less it jumps 4 blocks away, half a second later with 26 blocks of ice around it, which break [answer] ticks after a click;
	 * [deaf] ones only after the third, [hard] ones never. With [isUnseen] only the line over its tag tells of it.
	 */
	private class Frozille(val answer: Int = 3, val deaf: Int = 0, val hard: Int = 0, val hides: Boolean = false, val isUnseen: Boolean = false) : ArenaMob("Frozille", 135.0) {
		var since = -1L
		var over = false
		var boomed = false
		val ice = LinkedHashSet<Long>()
		private val clicks = HashMap<Long, Int>()
		private val breaking = HashMap<Long, Long>()
		private var now = 0L
		override fun takes(arena: CruxArena) = since < 0
		override val blocks: Collection<Long> get() = if (isUnseen) emptyList() else ice
		override val names get() = if (ice.isEmpty()) emptyList() else listOf(NameAt(3, "BOOM! in ${(since + 210 - now) / 20.0}s", x, y + 3, z))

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
			if (!over && since < 0 && health <= 22.0) {
				since = arena.tick
				z = -2.0
			}
			if (since >= 0 && arena.tick - since == 9L) {
				for (dx in -1..1) for (dy in 0..2) for (dz in -1..1) if (dx != 0 || dy != 1 || dz != 0) ice += BlockPos.asLong(dx, 100 + dy, -2 + dz)
				unbreakable += ice.take(hard)
				tough += ice.take(deaf)
			}
			if (since < 0 || arena.tick - since < 9) return
			ice.removeAll { block -> breaking[block]?.let { it <= now } == true }
			if (ice.isEmpty()) {
				since = -1
				over = true
			} else if (arena.tick - since >= 210) {
				since = -1
				over = true
				boomed = true
				ice.clear()
				if (arena.distance < 6.0) arena.lose(180)
			}
		}
	}

	@Test
	fun `goes by the ice, breaks all of it in time with one click a block, one more hit and it is dead`() {
		val frozille = Frozille()
		val arena = CruxArena(FrozilleTactic(), frozille)
		assertTrue(arena.run { tactic.inPhase })
		assertTrue(frozille.ice.isNotEmpty())
		assertEquals(5, arena.hits)
		val since = arena.tick
		assertTrue(arena.run { frozille.over || frozille.boomed })
		assertTrue(arena.tick - since < FrozilleTactic.BOOM_TICKS - FrozilleTactic.RUN_TICKS, "${arena.tick - since} ticks")
		assertTrue(arena.run { frozille.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
		assertEquals(6, arena.hits)
	}

	@Test
	fun `a block that stands gets another click after a moment`() {
		val frozille = Frozille(deaf = 4)
		val arena = CruxArena(FrozilleTactic(), frozille)
		assertTrue(arena.run { frozille.over })
		assertTrue(!frozille.boomed)
	}

	@Test
	fun `with 26 damage it freezes at 5 health, and not at 31 before`() {
		val frozille = Frozille()
		val arena = CruxArena(FrozilleTactic(), frozille)
		arena.damage = 26.0
		assertTrue(arena.run { tactic.inPhase })
		assertEquals(5.0, frozille.health)
		assertTrue(arena.run { frozille.health <= 0.0 })
		assertEquals(0, arena.secondsLost)
	}

	@Test
	fun `no click twice before the answer can be there`() {
		val tactic = FrozilleTactic()
		val cube = (0 until 12).map { BlockPos.asLong(it % 3, 100 + it / 3, 0) }
		fun view(tick: Long) = MobView(tick, 1.5, 100.0, 4.0, 101.62, 180.0f, 0.0f, 1.0, 100.0, 0.0, 20.0, blocks = cube)
		val block = assertNotNull(assertIs<MobOrder.Break>(tactic.order(view(2))).block)
		tactic.clicked(block, 2)
		assertTrue(block !in assertIs<MobOrder.Break>(tactic.order(view(3))).due)
		assertTrue(block !in assertIs<MobOrder.Break>(tactic.order(view(7))).due)
		assertTrue(block in assertIs<MobOrder.Break>(tactic.order(view(8))).due)
	}

	@Test
	fun `ice left a second before the boom means run, and the hit after it kills`() {
		val frozille = Frozille(hard = 2)
		val arena = CruxArena(FrozilleTactic(), frozille)
		assertTrue(arena.run { order is MobOrder.KeepAway })
		assertTrue(arena.tick - frozille.since in 186..194, "${arena.tick - frozille.since}")
		assertTrue(arena.run { frozille.boomed })
		assertTrue(arena.run(20) { order == MobOrder.Hit })
		assertTrue(arena.run { frozille.health <= 0.0 })
	}

	@Test
	fun `ice that cannot be seen is run from by the line that counts down`() {
		val frozille = Frozille(isUnseen = true)
		val arena = CruxArena(FrozilleTactic(), frozille)
		assertTrue(arena.run { tactic.inPhase })
		assertIs<MobOrder.Gaze>(arena.order)
		assertTrue(arena.run { order is MobOrder.KeepAway })
		assertTrue(arena.tick - frozille.since in 186..194, "${arena.tick - frozille.since}")
		assertTrue(arena.run { frozille.health <= 0.0 })
	}

	@Test
	fun `hits that do nothing without ice or line leave it alone`() {
		val tactic = FrozilleTactic()
		fun view(tick: Long, vain: Long) = MobView(tick, 1.5, 100.0, 4.0, 101.62, 180.0f, 0.0f, 1.0, 100.0, 0.0, 43.0, vainTicks = vain)
		assertEquals(MobOrder.Hit, tactic.order(view(1, 0)))
		assertIs<MobOrder.Gaze>(tactic.order(view(30, 25)))
		assertIs<MobOrder.Leave>(tactic.order(view(70, 0)))
	}

	@Test
	fun `reads the countdown`() {
		assertEquals(9.5, FrozilleTactic.boomIn("BOOM! in 9.5s"))
		assertEquals(10.0, FrozilleTactic.boomIn("BOOM! in 10s"))
		assertNull(FrozilleTactic.boomIn("[Lv1] Frozille 5/135❤"))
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
