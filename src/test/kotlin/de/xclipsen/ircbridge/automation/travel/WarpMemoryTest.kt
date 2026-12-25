package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.BridgeConfigManager
import de.xclipsen.ircbridge.IslandType
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What is learned about the destinations ([WarpMemory]) and where it is kept. */
class WarpMemoryTest {
	private val now = FakeWarpWorld.START_MS
	private val forge = assertNotNull(Warps.byName("forge"))
	private val camp = assertNotNull(Warps.byName("camp"))
	private val fake = FakeWarpMemory()

	private fun arrive(x: Double, ticks: Int = 40, lobbyChanged: Boolean? = false) =
		fake.memory.arrived(forge, FakeWarpWorld().apply { put(WarpPlace(x, 149.0, -67.5)) }.view(), ticks, lobbyChanged)

	@Test
	fun `a locked destination comes back after a week or once it worked`() {
		fake.memory.lock(forge, now)
		assertTrue(fake.memory.isLocked(forge, now + WarpMemory.LOCKED_MS - 1))
		assertFalse(fake.memory.isLocked(forge, now + WarpMemory.LOCKED_MS))
		arrive(0.5)
		assertFalse(fake.memory.isLocked(forge, now))
	}

	@Test
	fun `the menu locks and unlocks, and saves only what is new`() {
		fake.memory.onMenu(listOf(forge to false, camp to true), now)
		fake.memory.onMenu(listOf(forge to false, camp to true), now + 500)
		assertEquals(mapOf("forge" to now), fake.locked.toMap())
		assertEquals(1, fake.saves)
		fake.memory.onMenu(listOf(forge to true), now + 1_000)
		assertTrue(fake.locked.isEmpty())
		assertEquals(2, fake.saves)
	}

	@Test
	fun `the second arrival at the same place replaces the list's landing`() {
		arrive(30.0)
		assertEquals(0.5, fake.memory.landing(forge)?.x)
		arrive(30.4)
		assertEquals(30.4, fake.memory.landing(forge)?.x)
		arrive(60.0)
		assertEquals(0.5, fake.memory.landing(forge)?.x)
	}

	@Test
	fun `five times on the same island replace the assumed one with their median`() {
		for (ticks in listOf(30, 90, 34)) arrive(0.5, ticks)
		arrive(0.5, 400, lobbyChanged = null)
		arrive(0.5, 32)
		assertEquals(WarpChoice.WARP_TICKS, fake.memory.warpTicks(forge))
		arrive(0.5, 36)
		assertEquals(34 + TripWarp.MEAN_LOOK_TICKS, fake.memory.warpTicks(forge))
		assertEquals(LearnedWarp.SAME_LOBBY, fake.memory.learnedOf(forge)?.lobby)
	}

	@Test
	fun `what is off is back after a disconnect`() {
		fake.memory.switchOff(forge)
		assertFalse(forge in fake.memory.usable(IslandType.DWARVEN_MINES, now))
		fake.memory.onDisconnect()
		assertTrue(forge in fake.memory.usable(IslandType.DWARVEN_MINES, now))
	}

	@Test
	fun `the locked list belongs to its account, what was measured to all`(@TempDir directory: Path) {
		val (first, second) = UUID(1L, 1L) to UUID(2L, 2L)
		val manager = BridgeConfigManager(LoggerFactory.getLogger("warp-test"), directory)
		val config = manager.load(first)
		config.travelWarpsLocked["forge"] = now
		config.travelWarpsLocked["nowhere"] = now
		config.travelWarpsLearned["camp"] = LearnedWarp().apply {
			x = 0.5
			arrivals = 3
			ticks = mutableListOf(40, -5)
			lobby = "elsewhere"
		}
		manager.save(config)

		val other = manager.load(second)
		assertTrue(other.travelWarpsLocked.isEmpty())
		assertEquals(3, other.travelWarpsLearned["camp"]?.arrivals)
		manager.save(other)

		val again = manager.load(first)
		assertEquals(mapOf("forge" to now), again.travelWarpsLocked.toMap())
		assertEquals(listOf(40), again.travelWarpsLearned["camp"]?.ticks?.toList())
		assertEquals("", again.travelWarpsLearned["camp"]?.lobby)
		val shared = Files.walk(directory).use { files -> files.filter { it.fileName.toString() == "config.json" }.toList() }
		assertTrue(shared.isNotEmpty() && shared.none { "travelWarpsLocked" in Files.readString(it) })
	}

	@Test
	fun `nulls and unknown names from the disk are dropped`() {
		@Suppress("UNCHECKED_CAST")
		val learned = mapOf("forge" to null, "nowhere" to LearnedWarp(), "camp" to LearnedWarp().apply { x = Double.NaN }) as Map<String, LearnedWarp>
		assertTrue(WarpMemory.normalizeLearned(learned).isEmpty())
		assertTrue(WarpMemory.normalizeLocked(mapOf("forge" to 0L, "nowhere" to now)).isEmpty())
		assertTrue(WarpMemory.normalizeLocked(null).isEmpty())
	}

	@Test
	fun `the Fast Travel menu tells destination and state`() {
		assertTrue(WarpWatch.isFastTravel("§8Fast Travel"))
		assertTrue(WarpWatch.isFastTravel("Dwarven Mines Warps"))
		assertFalse(WarpWatch.isFastTravel("SkyBlock Menu"))
		assertEquals(camp to true, WarpWatch.menuEntry(listOf("§8/warp basecamp", "", "§7Teleports you to the camp.", "", "§eClick to warp!")))
		assertEquals(forge to false, WarpWatch.menuEntry(listOf("§8/warp forge", "", "§cWarp not unlocked!")))
		assertNull(WarpWatch.menuEntry(listOf("§8/warp carnival", "", "§cAvailable during Carnival!")))
		assertNull(WarpWatch.menuEntry(listOf("§7Use §e/warp forge §7to travel.", "§eClick to warp!")))
	}

	@Test
	fun `which commands count as a warp`() {
		for (command in listOf("warp forge", "hub", "is", "WARP camp", "travel camp")) assertTrue(WarpWatch.isWarp(command), command)
		for (command in listOf("pc warp me", "party warp", "xclipsen dev path warps")) assertFalse(WarpWatch.isWarp(command), command)
		assertEquals("forge", WarpWatch.destination("warp forge"))
		assertNull(WarpWatch.destination("warp"))
		assertNull(WarpWatch.destination("visit forge"))
	}

	private companion object {
		init {
			SharedConstants.tryDetectVersion()
			Bootstrap.bootStrap()
		}
	}
}
