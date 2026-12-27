package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.IslandType
import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** [VeinRegrowth]: which mined blocks of the Auto Miner's vein are still due back, and the islands' regrowth times. */
class VeinRegrowthTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val a = BlockPos.asLong(1, 64, 1)
	private val b = BlockPos.asLong(2, 64, 1)

	@Test
	fun `nothing mined means nothing is due`() {
		assertEquals(0, VeinRegrowth().due(1_000L))
	}

	@Test
	fun `a mined block is due until its regrowth plus the margin has passed`() {
		val regrowth = VeinRegrowth()
		regrowth.mined(a, 0L, 180_000L)
		assertEquals(1, regrowth.due(180_000L))
		assertEquals(1, regrowth.due(180_000L + VeinRegrowth.MARGIN_MS - 1))
		// Overdue: the normal idle timeout applies again.
		assertEquals(0, regrowth.due(180_000L + VeinRegrowth.MARGIN_MS))
	}

	@Test
	fun `a block that grew back is no longer due`() {
		val regrowth = VeinRegrowth()
		regrowth.mined(a, 0L, 120_000L)
		regrowth.mined(b, 0L, 120_000L)
		regrowth.grew(a)
		assertEquals(1, regrowth.due(1_000L))
		regrowth.grew(b)
		assertEquals(0, regrowth.due(1_000L))
	}

	@Test
	fun `the block mined first is due back first`() {
		val regrowth = VeinRegrowth()
		assertNull(regrowth.next { true })
		regrowth.mined(a, 0L, 20_000L)
		regrowth.mined(b, 1_000L, 20_000L)
		assertEquals(a, regrowth.next { true })
		assertEquals(b, regrowth.next { it != a })
		regrowth.mined(a, 2_000L, 20_000L)
		assertEquals(b, regrowth.next { true })
	}

	@Test
	fun `mining the same block again counts it once from the new time`() {
		val regrowth = VeinRegrowth()
		regrowth.mined(a, 0L, 15_000L)
		regrowth.mined(a, 40_000L, 15_000L)
		assertEquals(1, regrowth.due(50_000L))
		assertEquals(1, regrowth.due(40_000L + 15_000L + VeinRegrowth.MARGIN_MS - 1))
		assertEquals(0, regrowth.due(40_000L + 15_000L + VeinRegrowth.MARGIN_MS))
	}

	@Test
	fun `the oldest block makes room when the list is full`() {
		val regrowth = VeinRegrowth(capacity = 2)
		regrowth.mined(a, 0L, 180_000L)
		regrowth.mined(b, 0L, 180_000L)
		regrowth.mined(BlockPos.asLong(3, 64, 1), 0L, 180_000L)
		assertEquals(2, regrowth.due(1_000L))
		// a was dropped: it growing back changes nothing.
		regrowth.grew(a)
		assertEquals(2, regrowth.due(1_000L))
	}

	@Test
	fun `clear forgets every block`() {
		val regrowth = VeinRegrowth()
		regrowth.mined(a, 0L, 180_000L)
		regrowth.clear()
		assertEquals(0, regrowth.due(1_000L))
	}

	@Test
	fun `regrowth times follow the island and the ore`() {
		val dwarven = IslandType.DWARVEN_MINES
		// Glacite Tunnels (wiki): Glacite and gemstones 3 min, Umber and Tungsten 2 min, Mithril 15 s.
		assertEquals(180_000L, VeinRegrowth.regrowthMs(dwarven, glacite = true, family = "glacite"))
		assertEquals(180_000L, VeinRegrowth.regrowthMs(dwarven, glacite = true, family = "gemstone:green"))
		assertEquals(120_000L, VeinRegrowth.regrowthMs(dwarven, glacite = true, family = "umber"))
		assertEquals(120_000L, VeinRegrowth.regrowthMs(dwarven, glacite = true, family = "tungsten"))
		assertEquals(15_000L, VeinRegrowth.regrowthMs(dwarven, glacite = true, family = "mithril"))
		assertEquals(15_000L, VeinRegrowth.regrowthMs(dwarven, glacite = true, family = "titanium"))
		// The rest of the Dwarven Mines: at most 20 s for its ore (measured in game).
		assertEquals(20_000L, VeinRegrowth.regrowthMs(dwarven, glacite = false, family = "mithril"))
		assertEquals(20_000L, VeinRegrowth.regrowthMs(dwarven, glacite = false, family = "titanium"))
		// Unknown elsewhere: the normal idle timeout.
		assertNull(VeinRegrowth.regrowthMs(IslandType.CRYSTAL_HOLLOWS, glacite = false, family = "gemstone:green"))
		assertNull(VeinRegrowth.regrowthMs(IslandType.DEEP_CAVERNS, glacite = false, family = "gold"))
		assertNull(VeinRegrowth.regrowthMs(null, glacite = false, family = "mithril"))
	}
}
