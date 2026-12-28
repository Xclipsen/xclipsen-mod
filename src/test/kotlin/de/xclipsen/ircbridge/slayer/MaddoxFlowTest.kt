package de.xclipsen.ircbridge.slayer

import de.xclipsen.ircbridge.slayer.MaddoxFlow.Action
import de.xclipsen.ircbridge.slayer.MaddoxFlow.Phase
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MaddoxFlowTest {
	private val slayerMenu = listOf(
		MaddoxTexts.MenuItem(10, "Revenant Horror", listOf("Click to view boss!")),
		MaddoxTexts.MenuItem(28, "Auto-Slayer", listOf("Click to toggle")),
	)
	private val tierMenu = (1..5).map { tier ->
		val lore = if (tier == 5) listOf("Requires Zombie Slayer LVL 7.") else listOf("Cost to start: ${listOf("2,000", "7,500", "20,000", "50,000")[tier - 1]} coins", "Click to slay!")
		MaddoxTexts.MenuItem(10 + tier, "Revenant Horror ${SlayerTiers.roman(tier)}", lore)
	}
	private val confirmMenu = listOf(
		MaddoxTexts.MenuItem(11, "Confirm", listOf("Kill Zombies to spawn the boss!", "Click to start quest!")),
		MaddoxTexts.MenuItem(15, "Cancel", listOf("Click to cancel")),
	)

	private fun flow() = MaddoxFlow(Random(1))

	/** Ticks until the flow returns an action (or [limitMs] passes). */
	private fun tickUntilAction(flow: MaddoxFlow, from: Long, starts: Int = 0, purse: Double? = 1e9, limitMs: Long = 20_000): Pair<Action, Long> {
		var now = from
		while (now - from <= limitMs) {
			val action = flow.tick(now, standing = true, starts = starts, purse = purse)
			if (action != Action.None) return action to now
			now += 50
		}
		return Action.None to now
	}

	/** The menu link comes at [at]: when it is followed. */
	private fun follow(flow: MaddoxFlow, at: Long): Long {
		assertTrue(flow.onLink("/cb 1234abcd-12ab-34cd-56ef-1234567890ab", at))
		val (command, now) = tickUntilAction(flow, at)
		assertEquals(Action.Command("cb 1234abcd-12ab-34cd-56ef-1234567890ab"), command)
		return now
	}

	@Test
	fun `auto-slayer gets its chance first and a start within it ends the restart`() {
		val flow = flow()
		flow.begin(0, tier = 4, autoMs = MaddoxFlow.AUTO_WAIT_MS, starts = 3, minPurse = 0)
		assertEquals(Phase.WAIT_AUTO, flow.phase)
		assertFalse(flow.busy)
		assertEquals(Action.None, flow.tick(4_000, true, 4, 1e9))
		assertEquals(Phase.DONE, flow.phase)
	}

	@Test
	fun `the whole call, link and three menus by name and lore`() {
		val flow = flow()
		flow.begin(0, tier = 4, autoMs = MaddoxFlow.AUTO_WAIT_MS, starts = 0, minPurse = 0)
		val (call, callAt) = tickUntilAction(flow, 0)
		assertEquals(Action.Command("call maddox"), call)
		assertTrue(callAt >= MaddoxFlow.AUTO_WAIT_MS)
		assertTrue(flow.busy)
		flow.onReply(MaddoxTexts.Reply.RINGING, callAt + 500)
		flow.onReply(MaddoxTexts.Reply.ANSWER, callAt + 1_500)
		assertFalse(flow.onLink("/pay someone 1000", callAt + 1_500))
		val linked = follow(flow, callAt + 1_500)
		assertTrue(linked - callAt - 1_500 >= MaddoxFlow.LINK_GAP_MIN_MS)
		assertEquals("call maddox", flow.workingCall)
		assertEquals(Phase.LINK, flow.phase)
		assertTrue(flow.acceptsScreen("Slayer", linked + 100))
		assertFalse(flow.acceptsScreen("Revenant Horror", linked + 100))

		var now = linked + 200
		flow.onMenu("Slayer", slayerMenu, now)
		val (revenant, at1) = tickUntilAction(flow, now)
		assertEquals(Action.Click(10, "Slayer"), revenant)
		assertTrue(at1 - now >= MaddoxFlow.CLICK_GAP_MIN_MS)
		now = at1 + 300
		assertTrue(flow.acceptsScreen("Revenant Horror", now))
		flow.onMenu("Revenant Horror", tierMenu, now)
		val (tier, at2) = tickUntilAction(flow, now)
		assertEquals(Action.Click(14, "Revenant Horror"), tier)
		assertNull(flow.cost)
		now = at2 + 300
		flow.onMenu("Confirm", confirmMenu, now)
		val (confirm, at3) = tickUntilAction(flow, now)
		assertEquals(Action.Click(11, "Confirm"), confirm)
		assertEquals(Phase.WAIT_START, flow.phase)
		assertEquals(50_000.0, flow.cost)
		assertEquals(Action.Close, flow.tick(at3 + 500, true, 1, 1e9))
		assertEquals(Phase.DONE, flow.phase)
	}

	@Test
	fun `an unanswered call tries call slayer once, then gives up for the run`() {
		val flow = flow()
		flow.begin(0, tier = 1, autoMs = 0, starts = 0, minPurse = 0)
		val (first, at) = tickUntilAction(flow, 0)
		assertEquals(Action.Command("call maddox"), first)
		val (second, at2) = tickUntilAction(flow, at + 50)
		assertEquals(Action.Command("call slayer"), second)
		assertTrue(at2 - at >= MaddoxFlow.CALL_REPLY_MS)
		tickUntilAction(flow, at2 + 50)
		assertEquals(Phase.UNAVAILABLE, flow.phase)
		assertEquals(0L, flow.retryAtMs)
		assertTrue(flow.problem.contains("Abiphone"))
	}

	@Test
	fun `the fallback that worked is kept for the next restart`() {
		val flow = flow()
		flow.begin(0, 1, 0, 0, 0)
		val (_, at) = tickUntilAction(flow, 0)
		val (_, at2) = tickUntilAction(flow, at + 50)
		flow.onReply(MaddoxTexts.Reply.ANSWER, at2 + 100)
		assertEquals("call slayer", flow.workingCall)
		flow.abort("test", at2 + 200)
		flow.begin(at2 + 1_000, 1, 0, 0, 0)
		assertEquals(Action.Command("call slayer"), tickUntilAction(flow, at2 + 1_000).first)
	}

	@Test
	fun `refusals make the slayer unavailable, a passing one is retried later`() {
		val flow = flow()
		flow.begin(0, 1, 0, 0, 0)
		val (_, at) = tickUntilAction(flow, 0)
		flow.onReply(MaddoxTexts.Reply.NO_RECEPTION, at + 100)
		assertEquals(Phase.UNAVAILABLE, flow.phase)
		assertEquals(0L, flow.retryAtMs)

		val other = flow()
		other.begin(0, 1, 0, 0, 0)
		val (_, at2) = tickUntilAction(other, 0)
		other.onReply(MaddoxTexts.Reply.NO_ANSWER, at2 + 100)
		assertEquals(Phase.UNAVAILABLE, other.phase)
		assertEquals(at2 + 100 + MaddoxFlow.RETRY_MS, other.retryAtMs)
		other.tick(other.retryAtMs, true, 0, 1e9)
		assertEquals(Phase.STOPPING, other.phase)
	}

	@Test
	fun `a locked tier closes the menu and makes the slayer unavailable`() {
		val flow = flow()
		flow.begin(0, 5, 0, 0, 0)
		val (_, at) = tickUntilAction(flow, 0)
		val linked = follow(flow, at + 100)
		flow.onMenu("Slayer", slayerMenu, linked + 100)
		val (_, at2) = tickUntilAction(flow, linked + 100)
		assertEquals(Action.Close, flow.onMenu("Revenant Horror", tierMenu, at2 + 100))
		assertEquals(Phase.UNAVAILABLE, flow.phase)
		assertTrue(flow.problem.contains("Requires"))
	}

	@Test
	fun `a purse below cost plus minimum never calls`() {
		val flow = flow()
		flow.begin(0, 4, 0, 0, minPurse = 1_000_000)
		assertEquals(Action.None, flow.tick(100, true, 0, purse = 1_020_000.0))
		assertEquals(Phase.UNAVAILABLE, flow.phase)
		assertTrue(flow.retryAtMs > 0L)
	}

	@Test
	fun `a menu that never opens times out and closes`() {
		val flow = flow()
		flow.begin(0, 1, 0, 0, 0)
		val (_, at) = tickUntilAction(flow, 0)
		val linked = follow(flow, at + 100)
		val (action, at2) = tickUntilAction(flow, linked + 50)
		assertEquals(Action.Close, action)
		assertEquals(Phase.FAILED, flow.phase)
		assertTrue(at2 - linked >= MaddoxFlow.MENU_MS)
		// It may still come: ours to close, but never read, and nobody else's.
		assertTrue(flow.acceptsScreen("Slayer", at2 + 500))
		assertFalse(flow.reads("Slayer") || flow.acceptsScreen("Bazaar", at2 + 500))
		assertFalse(flow.acceptsScreen("Slayer", at2 + MaddoxFlow.LATE_MS + 1))
	}

	@Test
	fun `the screen exemption needs the right title, the right step and the time window`() {
		val flow = flow()
		assertFalse(flow.acceptsScreen("Slayer", 0))
		flow.begin(0, 1, 0, 0, 0)
		val (_, at) = tickUntilAction(flow, 0)
		assertFalse(flow.acceptsScreen("Slayer", at + 100))
		val linked = follow(flow, at + 100)
		assertTrue(flow.acceptsScreen("Slayer", linked + 100))
		assertFalse(flow.acceptsScreen("Confirm", linked + 100))
		assertFalse(flow.acceptsScreen("Bazaar", linked + 100))
		assertFalse(flow.acceptsScreen("Slayer", at + MaddoxFlow.ACCEPT_WINDOW_MS + 1))
	}

	@Test
	fun `an abort in a menu closes it and the restart is not busy any more`() {
		val flow = flow()
		flow.begin(0, 1, 0, 0, 0)
		val (_, at) = tickUntilAction(flow, 0)
		val linked = follow(flow, at + 100)
		flow.onMenu("Slayer", slayerMenu, linked + 100)
		assertIs<Action.Close>(flow.abort("stopped", linked + 200))
		assertFalse(flow.busy)
		assertEquals(Phase.IDLE, flow.phase)
	}

	@Test
	fun `hung up in a menu, it is closed, and only a new try calls again`() {
		val flow = flow()
		assertEquals(Action.None, flow.hangUp("low health", 0))
		flow.begin(0, 1, 0, 0, 0)
		val (_, at) = tickUntilAction(flow, 0)
		val linked = follow(flow, at + 100)
		assertEquals(Action.Close, flow.hangUp("low health", linked + 100))
		assertEquals(Phase.FAILED, flow.phase)
		assertEquals("low health", flow.problem)
		assertEquals(Action.None, tickUntilAction(flow, linked + 150).first)
	}

	@Test
	fun `refused in combat, the call is tried again after a while`() {
		val flow = flow()
		flow.begin(0, 1, 0, 0, 0)
		val at = tickUntilAction(flow, 0).second
		flow.onReply(MaddoxTexts.Reply.IN_COMBAT, at + 100)
		assertEquals(Phase.UNAVAILABLE, flow.phase)
		val (again, at2) = tickUntilAction(flow, at + 100)
		assertEquals(Action.Command("call maddox"), again)
		assertTrue(at2 - at >= MaddoxFlow.COMBAT_RETRY_MS)
	}

	@Test
	fun `no command follows another one too closely`() {
		val flow = flow()
		flow.begin(0, 1, 0, 0, 0)
		assertEquals(Action.None, flow.tick(MaddoxFlow.STOP_MAX_MS + 100, true, 0, 1e9, mayCommand = false))
		assertEquals(Action.Command("call maddox"), flow.tick(MaddoxFlow.STOP_MAX_MS + 200, true, 0, 1e9))
		assertTrue(flow.onLink("/cb 1234abcd-12ab-34cd-56ef-1234567890ab", MaddoxFlow.STOP_MAX_MS + 300))
		assertEquals(Action.None, flow.tick(MaddoxFlow.STOP_MAX_MS + 2_000, true, 0, 1e9, mayCommand = false))
	}
}
