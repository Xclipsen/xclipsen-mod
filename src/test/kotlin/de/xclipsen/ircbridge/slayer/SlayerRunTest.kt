package de.xclipsen.ircbridge.slayer

import de.xclipsen.ircbridge.slayer.MaddoxFlow.Action
import de.xclipsen.ircbridge.slayer.MaddoxFlow.Phase
import java.util.Random
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SlayerRunTest {
	private val me = "Xclipsen"
	private val none = listOf("Purse: 5,000,000", "⏣ Graveyard")
	private var now = 0L

	private fun quest(line: String, tier: String = "IV", purse: String = "5,000,000") = listOf("Purse: $purse", "Slayer Quest", "Revenant Horror $tier", line)
	private fun run(tier: Int = 4, minPurse: Long = 0) = SlayerRun(tier, minPurse, Random(1)).also { it.onSidebar(none, now) }

	/** Goes on for [ms], with [sidebar] read every half second; the first thing to do, or null. */
	private fun SlayerRun.go(ms: Long, sidebar: List<String>, mayStart: Boolean = true): Action? {
		val end = now + ms
		while (now < end) {
			now += 50
			if (now % 500 == 0L) onSidebar(sidebar, now)
			tick(now, mayStart, standing = true, mayCommand = true).takeIf { it != Action.None }?.let { return it }
		}
		return null
	}

	private fun boss(name: String, owner: String? = me, id: Int = 1) = RevenantAttribution.Mob(id, UUID(0, id.toLong()), 3.0, 70.0, 0.0, name, owner)

	private fun SlayerRun.see(vararg mobs: RevenantAttribution.Mob) = onScan(mobs.toList(), me, 0.0, 70.0, 0.0, now / 50, now)

	@Test
	fun `without a quest Maddox is called once the sidebar had its time, for the tier of the settings`() {
		val run = run(tier = 4)
		assertEquals(Action.Command("call maddox"), run.go(20_000, none))
		assertTrue(now >= SlayerRun.SETTLE_MS)
		assertEquals(4, run.flow.tier)
		assertTrue(run.waits)
	}

	@Test
	fun `a running quest is left to run, and its tier comes again`() {
		val run = run(tier = 4)
		assertNull(run.go(30_000, quest("(1,234/5k) Combat XP", tier = "III")))
		assertFalse(run.waits)
		run.onChat("  NICE! SLAYER BOSS SLAIN!", now)
		run.onChat("   » Talk to Maddox to claim your Zombie Slayer XP!", now)
		val killed = now
		assertEquals(Action.Command("call maddox"), run.go(20_000, quest("Boss slain!", tier = "III")))
		assertTrue(now - killed >= MaddoxFlow.LOOK_MS)
		assertEquals(3, run.flow.tier)
	}

	@Test
	fun `Maddox is not called when the next quest comes by itself`() {
		val run = run()
		run.go(5_000, quest("Slay the boss!"))
		run.onChat("  SLAYER QUEST COMPLETE!", now)
		assertNull(run.go(4_500, none))
		// Auto-Slayer: no line in chat, only the sidebar.
		assertNull(run.go(60_000, quest("(0/40k) Combat XP")))
		assertEquals(Phase.DONE, run.flow.phase)
	}

	@Test
	fun `the next quest may start in the same moment the last one ends`() {
		val run = run()
		run.go(5_000, quest("Slay the boss!"))
		run.onChat("  SLAYER QUEST COMPLETE!", now)
		run.onChat("  SLAYER QUEST STARTED!", now)
		assertNull(run.go(60_000, quest("(0/40k) Combat XP")))
		assertEquals(Phase.DONE, run.flow.phase)
	}

	@Test
	fun `when Maddox takes the XP of a quest that was over before, his menu still counts`() {
		val run = run()
		assertEquals(Action.Command("call maddox"), run.go(20_000, quest("Boss slain!")))
		run.onChat("✆ Maddox: Hello!", now)
		run.flow.onLink("/cb 1234abcd-12ab-34cd-56ef-1234567890ab", now)
		assertNotNull(run.go(5_000, quest("Boss slain!")))
		run.onChat("  SLAYER QUEST COMPLETE!", now)
		assertNull(run.go(200, none))
		assertEquals(Phase.LINK, run.flow.phase)
		assertTrue(run.flow.acceptsScreen("Slayer", now))
	}

	@Test
	fun `once Auto-Slayer has paid for a quest it gets more time`() {
		val run = run()
		run.go(5_000, quest("Slay the boss!"))
		run.onChat("Took 50k coins from your bank for auto-slayer...", now)
		run.onChat("  SLAYER QUEST COMPLETE!", now)
		assertNull(run.go(MaddoxFlow.AUTO_ON_WAIT_MS - 1_000, none))
		assertEquals(50_000.0, run.takeCosts())
		assertEquals(0.0, run.takeCosts())
		assertEquals(Action.Command("call maddox"), run.go(10_000, none))
	}

	@Test
	fun `no call while the bot has something more urgent to do`() {
		val run = run()
		assertNull(run.go(20_000, none, mayStart = false))
		assertFalse(run.flow.busy)
		assertEquals(Action.Command("call maddox"), run.go(1_000, none))
	}

	@Test
	fun `the purse keeps its minimum`() {
		val run = SlayerRun(4, minPurse = 1_000_000, Random(1))
		assertNull(run.go(30_000, listOf("Purse: 1,049,999")))
		assertEquals(Phase.UNAVAILABLE, run.flow.phase)
		assertEquals(Action.Command("call maddox"), run.go(MaddoxFlow.RETRY_MS, listOf("Purse: 1,050,000")))
	}

	@Test
	fun `two quests lost in a row end the run, a won one between them does not`() {
		val run = run()
		run.go(1_000, quest("Slay the boss!"))
		run.onChat("  SLAYER QUEST FAILED!", now)
		run.go(1_000, none)
		assertEquals(1, run.losses)
		assertNull(run.stopReason)
		run.onChat("  SLAYER QUEST STARTED!", now)
		run.onChat("  NICE! SLAYER BOSS SLAIN!", now + 100)
		run.go(1_000, none)
		assertEquals(0, run.losses)
		repeat(2) {
			run.onChat("  SLAYER QUEST STARTED!", now)
			run.onChat("  SLAYER QUEST FAILED!", now)
			run.go(1_000, none)
		}
		assertEquals("2 slayer quests lost in a row", run.stopReason)
	}

	@Test
	fun `another slayer's quest is never touched`() {
		val run = run()
		run.onSidebar(listOf("Slayer Quest", "Sven Packmaster IV", "(1/2) Combat XP"), now)
		assertEquals(SlayerType.SVEN, run.otherQuest(now))
		assertNull(run.go(30_000, listOf("Slayer Quest", "Sven Packmaster IV", "(1/2) Combat XP")))
	}

	@Test
	fun `no ability for the T5 boss, and breaks wait while the own boss lives`() {
		val run = run()
		run.see(boss("Revenant Horror IV"))
		assertTrue(run.isOwn(1) && run.waits)
		assertFalse(run.isMeleeOnly)
		run.see(boss("Atoned Horror"))
		assertTrue(run.isMeleeOnly)
		run.see(boss("Atoned Horror", owner = "Other"))
		assertFalse(run.isMeleeOnly || run.waits)
		assertTrue(run.isForeign(1))
		// A label without the tier: the quest knows it.
		run.onSidebar(quest("Slay the boss!", tier = "V"), now)
		run.see(boss("Revenant Horror"))
		assertTrue(run.isMeleeOnly)
		run.see()
		assertFalse(run.isMeleeOnly || run.waits)
	}

	@Test
	fun `what Maddox takes is booked once the quest has started`() {
		val run = run()
		assertNotNull(run.go(20_000, none))
		run.onChat("✆ Maddox: Hello!", now)
		run.flow.onLink("/cb 1234abcd-12ab-34cd-56ef-1234567890ab", now)
		assertNotNull(run.go(5_000, none))
		val menus = listOf(
			"Slayer" to MaddoxTexts.MenuItem(10, "Revenant Horror", listOf("Click to view boss!")),
			"Revenant Horror" to MaddoxTexts.MenuItem(14, "Revenant Horror IV", listOf("Cost to start: 50,000 coins", "Click to slay!")),
			"Confirm" to MaddoxTexts.MenuItem(11, "Confirm", listOf("Click to start quest!")),
		)
		for ((title, item) in menus) {
			run.flow.onMenu(title, listOf(item), now)
			assertNull(run.flow.cost)
			assertEquals(Action.Click(item.slot, title), run.go(5_000, none))
		}
		assertEquals(0.0, run.takeCosts())
		run.onChat("  SLAYER QUEST STARTED!", now)
		assertEquals(Action.Close, run.go(100, none))
		assertEquals(50_000.0, run.takeCosts())
	}
}
