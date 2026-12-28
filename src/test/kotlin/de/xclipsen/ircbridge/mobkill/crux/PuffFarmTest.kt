package de.xclipsen.ircbridge.mobkill.crux

import de.xclipsen.ircbridge.automation.travel.WalkGrid
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import de.xclipsen.ircbridge.mobkill.MobKillingRule
import de.xclipsen.ircbridge.mobkill.MobTemplate
import net.minecraft.core.BlockPos
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PuffFarmTest {
	/** The Mountaintop: a Puff every [every] ticks of laps, over the feet; they vanish after 2000 ticks, and a killed one takes the next within 10 blocks along, ten ticks later. */
	private class Top(val every: Int = 60, var canShoot: Boolean = true, val apart: Double = 2.0, var sees: (PuffFarm.Puff) -> Boolean = { true }, val height: Double = 8.0) {
		val farm = PuffFarm()
		val puffs = LinkedHashMap<Int, PuffFarm.Puff>()
		val born = HashMap<Int, Long>()
		var tick = 0L
		var laps = 0
		var nextId = 1
		var order: PuffFarm.Order = PuffFarm.Order.Laps
		var chain = 0
		val chains = ArrayList<Int>()
		var vanished = 0
		var shots = 0
		val gone = ArrayList<Int>()
		private var dying: PuffFarm.Puff? = null
		private var dyingAt = 0L

		fun add(x: Double, y: Double, z: Double) {
			puffs[nextId] = PuffFarm.Puff(nextId, x, y, z, 100.0)
			born[nextId] = tick
			nextId++
		}

		fun hit(id: Int, damage: Double) {
			val puff = puffs[id] ?: return
			val left = puff.health!! - damage
			if (left > 0) puffs[id] = PuffFarm.Puff(id, puff.x, puff.y, puff.z, left) else kill(puff)
		}

		private fun kill(puff: PuffFarm.Puff) {
			puffs.remove(puff.id)
			chain++
			dying = puff
			dyingAt = tick
		}

		fun step() {
			tick++
			for (id in born.filter { it.key in puffs && tick - it.value >= 2_000 }.keys) {
				puffs.remove(id)
				vanished++
			}
			dying?.let { last ->
				if (tick - dyingAt < 10) return@let
				val next = puffs.values.filter { hypot(hypot(it.x - last.x, it.y - last.y), it.z - last.z) <= 10.0 }.minByOrNull { hypot(it.x - last.x, it.z - last.z) }
				if (next != null) return@let kill(next)
				chains += chain
				chain = 0
				dying = null
			}
			order = farm.order(PuffFarm.View(tick, 0.0, 101.6, 0.0, puffs.values.toList(), canShoot, sees))
			farm.gone.mapTo(gone) { it.id }
			when (val order = order) {
				PuffFarm.Order.Laps -> if (++laps % every == 0) add((nextId % 5) * apart, 101.6 + height, (nextId % 3) * apart)
				is PuffFarm.Order.Shoot -> if (tick % 9 == 0L) {
					shots++
					farm.shot(order.id)
					hit(order.id, 25.0)
				}
				is PuffFarm.Order.Sword -> if (tick % 12 == 0L) order.ids.firstOrNull()?.let { hit(it, 23.0) }
				PuffFarm.Order.Wait -> Unit
			}
		}

		fun run(most: Int = 5_000, done: Top.() -> Boolean): Boolean {
			repeat(most) {
				step()
				if (done()) return true
			}
			return false
		}
	}

	@Test
	fun `runs until thirteen hang together, shoots one and lets the chain go`() {
		val top = Top()
		assertTrue(top.run { order is PuffFarm.Order.Shoot })
		assertEquals(13, top.puffs.size)
		assertTrue(top.run { order == PuffFarm.Order.Wait })
		assertEquals(4, top.shots)
		assertTrue(top.run { order == PuffFarm.Order.Laps })
		assertEquals(13, top.gone.toSet().size, "each of them is told once")
		assertEquals(13, top.gone.size)
		assertTrue(top.puffs.isEmpty(), "at once when the last one is gone")
		assertTrue(top.run(20) { chains.isNotEmpty() })
		assertEquals(listOf(13), top.chains)
	}

	@Test
	fun `starts over and over`() {
		val top = Top()
		assertTrue(top.run(20_000) { chains.size == 3 })
		assertEquals(0, top.vanished)
	}

	@Test
	fun `with few of them it starts before the oldest is gone`() {
		val top = Top(every = 300)
		assertTrue(top.run { order is PuffFarm.Order.Shoot })
		assertTrue(top.puffs.size in 2..8, "${top.puffs.size}")
		assertTrue(top.run { chains.isNotEmpty() })
		assertEquals(0, top.vanished)
	}

	@Test
	fun `counts only what one chain can reach`() {
		val top = Top()
		for (index in 0 until 8) top.add(index * 1.0, 110.0, 0.0)
		for (index in 0 until 8) top.add(40.0 + index, 110.0, 0.0)
		top.step()
		assertEquals(PuffFarm.Order.Laps, top.order)
		assertEquals(16, top.farm.count)
		assertEquals(8, top.farm.together)
		// A row of steps of nine blocks is one chain.
		val row = Top()
		for (index in 0 until 13) row.add(index * 9.0, 110.0, 0.0)
		row.step()
		assertIs<PuffFarm.Order.Shoot>(row.order)
	}

	@Test
	fun `shoots only what it sees, the nearest first, and stays on it`() {
		val top = Top(sees = { it.x > 3.0 })
		for (index in 0 until 13) top.add(index * 1.0, 108.0, 0.0)
		top.step()
		val first = assertIs<PuffFarm.Order.Shoot>(top.order).id
		assertEquals(4.0, top.puffs.getValue(first).x)
		top.sees = { true }
		top.step()
		assertEquals(first, assertIs<PuffFarm.Order.Shoot>(top.order).id)
	}

	@Test
	fun `shots that do nothing go to another one after six`() {
		val top = Top()
		for (index in 0 until 13) top.add(index * 1.0, 108.0, 0.0)
		top.step()
		val first = assertIs<PuffFarm.Order.Shoot>(top.order).id
		repeat(PuffFarm.VAIN_SHOTS) { top.farm.shot(first) }
		top.step()
		assertTrue(assertIs<PuffFarm.Order.Shoot>(top.order).id != first)
	}

	@Test
	fun `without the blowgun the sword takes one that hangs low`() {
		val top = Top(canShoot = false, height = 1.0)
		assertTrue(top.run { order is PuffFarm.Order.Sword })
		assertTrue(assertIs<PuffFarm.Order.Sword>(top.order).ids.isNotEmpty())
		assertTrue(top.run { chains.isNotEmpty() })
		assertEquals(13, top.chains.single())
	}

	@Test
	fun `with none in reach it runs on and tries again later`() {
		val top = Top(canShoot = false)
		assertTrue(top.run { puffs.size == 13 })
		repeat(100) {
			top.step()
			assertEquals(PuffFarm.Order.Laps, top.order)
		}
		// On the way one comes into sight.
		top.canShoot = true
		top.step()
		assertIs<PuffFarm.Order.Shoot>(top.order)
		top.canShoot = false
		repeat(250) { top.step() }
		top.canShoot = true
		top.step()
		assertEquals(PuffFarm.Order.Laps, top.order, "not right after it gave up")
		assertTrue(top.run(200) { order is PuffFarm.Order.Shoot })
	}

	@Test
	fun `the template is one of its own`() {
		val rules = ArrayList<MobKillingRule>()
		assertEquals(1, MobTemplate.RIFT_PUFFS.addTo(rules))
		assertTrue(rules.single().isPuffs())
		assertNull(CruxMobs.tactic(rules.single().name))
		assertFalse(MobKillingRule.named("Puffer").isPuffs())
		val cruxes = ArrayList<MobKillingRule>()
		MobTemplate.RIFT_CRUXES.addTo(cruxes)
		assertTrue(cruxes.none { it.isPuffs() })
	}

	// ── Laps ──────────────────────────────────────────────────────────

	/** A top of 25 by 25 over nothing, with a tower of 5 by 5 in its middle that leads up nowhere, and a ledge of three blocks off to one side. */
	private fun top(): WalkGrid = WalkGrid(bottom = 40).box(-12, 95, -12, 12, 99, 12).box(-2, 100, -2, 2, 108, 2).box(13, 99, -1, 30, 99, 1)

	private fun survey(grid: WalkGrid, from: Long) = WalkSearch(grid, from, maxNodes = 5_000, maxBlocks = 40.0).also { it.runAll() }

	@Test
	fun `laps go round the top and never near its edge`() {
		val grid = top()
		var at = cell(7, 100, 0)
		val track = ArrayList<Pair<Double, Double>>()
		val ran = ArrayList<Long>()
		repeat(20) {
			val search = survey(grid, at)
			val next = assertNotNull(PuffLaps.next(search, grid, track.takeLast(16)))
			val path = search.pathTo(next)!!.cells
			path.forEachIndexed { index, cell -> if (index % 2 == 0) track += BlockPos.getX(cell) + 0.5 to BlockPos.getZ(cell) + 0.5 }
			ran += path.toList()
			at = next
		}
		assertTrue(ran.none { PuffLaps.nearEdge(grid, it) })
		assertTrue(ran.any { BlockPos.getX(it) < -4 } && ran.any { BlockPos.getX(it) > 4 } && ran.any { BlockPos.getZ(it) < -4 } && ran.any { BlockPos.getZ(it) > 4 })
	}

	@Test
	fun `goes up to the higher place when there is room`() {
		// Steps of a block each lead up to a field ten blocks higher.
		val grid = WalkGrid(bottom = 40).box(-10, 95, -10, 10, 99, 10)
		for (step in 1..10) grid.box(10 + step, 95, -5, 10 + step, 99 + step, 5)
		grid.box(21, 95, -10, 41, 109, 10)
		val search = survey(grid, cell(18, 108, 0))
		assertTrue(BlockPos.getY(assertNotNull(PuffLaps.next(search, grid, emptyList()))) >= 106)
	}

	@Test
	fun `on a ledge there is no lap`() {
		val grid = WalkGrid(bottom = 40).box(-20, 99, -1, 20, 99, 1)
		assertNull(PuffLaps.next(survey(grid, cell(0, 100, 0)), grid, emptyList()))
	}

	@Test
	fun `from a ledge it goes to the open ground first`() {
		val grid = top()
		val next = assertNotNull(PuffLaps.next(survey(grid, cell(24, 100, 0)), grid, emptyList()))
		assertFalse(PuffLaps.nearEdge(grid, next))
	}

	@Test
	fun `an edge is a fall, no wall and no step`() {
		val grid = top()
		assertTrue(PuffLaps.nearEdge(grid, cell(11, 100, 8)))
		assertFalse(PuffLaps.nearEdge(grid, cell(10, 100, 8)))
		assertFalse(PuffLaps.nearEdge(grid, cell(4, 100, 0)), "beside the tower")
		assertFalse(PuffLaps.nearEdge(WalkGrid.floor().carve(3, 99, 0, 3, 99, 0).set(3, 97, 0), cell(1, 100, 0)), "two blocks down")
	}

	@Test
	fun `jumps only straight ahead on level ground`() {
		val grid = top()
		fun row(z: Int) = LongArray(12) { cell(it - 6, 100, z) }
		assertTrue(PuffLaps.canHop(grid, row(6), 0))
		assertFalse(PuffLaps.canHop(grid, row(6), 8), "the way ends")
		assertFalse(PuffLaps.canHop(grid, row(11), 0), "along the edge")
		assertFalse(PuffLaps.canHop(grid, LongArray(12) { if (it < 4) cell(it, 100, 6) else cell(4, 100, 6 + it - 4) }, 0), "round a corner")
		assertFalse(PuffLaps.canHop(top().set(0, 102, 6), row(6), 0), "under a beam")
		assertTrue(PuffLaps.canHop(grid, LongArray(12) { cell(-6 + it, 100, 4 + it / 3) }, 0), "a slant is straight, too")
	}
}
