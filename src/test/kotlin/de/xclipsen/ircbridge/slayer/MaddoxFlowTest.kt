package de.xclipsen.ircbridge.slayer

import de.xclipsen.ircbridge.slayer.MaddoxFlow.Action
import de.xclipsen.ircbridge.slayer.MaddoxFlow.Phase
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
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

	@Test
	fun `auto-slayer gets its chance first and a start within it ends the restart`() {
		val flow = flow()
		flow.begin(0, tier = 4, waitAuto = true, starts = 3, minPurse = 0)
		assertEquals(Phase.WAIT_AUTO, flow.phase)
		assertFalse(flow.busy)
		assertEquals(Action.None, flow.tick(4_000, true, 4, 1e9))
		assertEquals(Phase.DONE, flow.phase)
	}

	@Test
	fun `the whole call, link and three menus by name and lore`() {
		val flow = flow()
		flow.begin(0, tier = 4, waitAuto = true, starts = 0, minPurse = 0)
		val (call, callAt) = tickUntilAction(flow, 0)
		assertEquals(Action.Command("call maddox"), call)
		assertTrue(callAt >= MaddoxFlow.AUTO_WAIT_MS)
		assertTrue(flow.busy)
		flow.onReply(MaddoxTexts.Reply.RINGING, callAt + 500)
		flow.onReply(MaddoxTexts.Reply.ANSWER, callAt + 1_500)
		assertEquals(Action.None, flow.onLink("/pay someone 1000", callAt + 1_500))
		assertEquals(Action.Command("cb 1234abcd-12ab-34cd-56ef-1234567890ab"), flow.onLink("/cb 1234abcd-12ab-34cd-56ef-1234567890ab", callAt + 1_500))
		assertEquals("call maddox", flow.workingCall)
		assertEquals(Phase.LINK, flow.phase)
		assertTrue(flow.acceptsScreen("Slayer", callAt + 1_600))
		assertFalse(flow.acceptsScreen("Revenant Horror", callAt + 1_600))

		var now = callAt + 1_700
		flow.onMenu("Slayer", slayerMenu, now)
		val (revenant, at1) = tickUntilAction(flow, now)
		assertEquals(Action.Click(10, "Slayer"), revenant)
		assertTrue(at1 - now >= MaddoxFlow.CLICK_GAP_MIN_MS)
		now = at1 + 300
		assertTrue(flow.acceptsScreen("Revenant Horror", now))
		flow.onMenu("Revenant Horror", tierMenu, now)
		val (tier, at2) = tickUntilAction(flow, now)
		assertEquals(Action.Click(14, "Revenant Horror"), tier)
		assertEquals(50_000.0, flow.cost)
		now = at2 + 300
		flow.onMenu("Confirm", confirmMenu, now)
		val (confirm, at3) = tickUntilAction(flow, now)
		assertEquals(Action.Click(11, "Confirm"), confirm)
		assertEquals(Phase.WAIT_START, flow.phase)
		assertEquals(Action.Close, flow.tick(at3 + 500, true, 1, 1e9))
		assertEquals(Phase.DONE, flow.phase)
	}

	@Test
	fun `an unanswered call tries call slayer once, then gives up for the run`() {
		val flow = flow()
		flow.begin(0, tier = 1, waitAuto = false, starts = 0, minPurse = 0)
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
		flow.begin(0, 1, false, 0, 0)
		val (_, at) = tickUntilAction(flow, 0)
		val (_, at2) = tickUntilAction(flow, at + 50)
		flow.onReply(MaddoxTexts.Reply.ANSWER, at2 + 100)
		assertEquals("call slayer", flow.workingCall)
		flow.abort("test", at2 + 200)
		flow.begin(at2 + 1_000, 1, false, 0, 0)
		assertEquals(Action.Command("call slayer"), tickUntilAction(flow, at2 + 1_000).first)
	}

	@Test
	fun `refusals make the slayer unavailable, a passing one is retried later`() {
		val flow = flow()
		flow.begin(0, 1, false, 0, 0)
		val (_, at) = tickUntilAction(flow, 0)
		flow.onReply(MaddoxTexts.Reply.NO_RECEPTION, at + 100)
		assertEquals(Phase.UNAVAILABLE, flow.phase)
		assertEquals(0L, flow.retryAtMs)

		val other = flow()
		other.begin(0, 1, false, 0, 0)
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
		flow.begin(0, 5, false, 0, 0)
		val (_, at) = tickUntilAction(flow, 0)
		flow.onLink("/cb 1234abcd-12ab-34cd-56ef-1234567890ab", at + 100)
		flow.onMenu("Slayer", slayerMenu, at + 200)
		val (_, at2) = tickUntilAction(flow, at + 200)
		assertEquals(Action.Close, flow.onMenu("Revenant Horror", tierMenu, at2 + 100))
		assertEquals(Phase.UNAVAILABLE, flow.phase)
		assertTrue(flow.problem.contains("Requires"))
	}

	@Test
	fun `a purse below cost plus minimum never calls`() {
		val flow = flow()
		flow.begin(0, 4, false, 0, minPurse = 1_000_000)
		assertEquals(Action.None, flow.tick(100, true, 0, purse = 1_020_000.0))
		assertEquals(Phase.UNAVAILABLE, flow.phase)
		assertTrue(flow.retryAtMs > 0L)
	}

	@Test
	fun `a menu that never opens times out and closes`() {
		val flow = flow()
		flow.begin(0, 1, false, 0, 0)
		val (_, at) = tickUntilAction(flow, 0)
		flow.onLink("/cb 1234abcd-12ab-34cd-56ef-1234567890ab", at + 100)
		val (action, at2) = tickUntilAction(flow, at + 100)
		assertEquals(Action.Close, action)
		assertEquals(Phase.FAILED, flow.phase)
		assertTrue(at2 - at >= MaddoxFlow.MENU_MS)
	}

	@Test
	fun `the screen exemption needs the right title, the right step and the time window`() {
		val flow = flow()
		assertFalse(flow.acceptsScreen("Slayer", 0))
		flow.begin(0, 1, false, 0, 0)
		val (_, at) = tickUntilAction(flow, 0)
		assertFalse(flow.acceptsScreen("Slayer", at + 100))
		flow.onLink("/cb 1234abcd-12ab-34cd-56ef-1234567890ab", at + 100)
		assertTrue(flow.acceptsScreen("Slayer", at + 200))
		assertFalse(flow.acceptsScreen("Confirm", at + 200))
		assertFalse(flow.acceptsScreen("Bazaar", at + 200))
		assertFalse(flow.acceptsScreen("Slayer", at + MaddoxFlow.ACCEPT_WINDOW_MS + 1))
	}

	@Test
	fun `an abort in a menu closes it and the restart is not busy any more`() {
		val flow = flow()
		flow.begin(0, 1, false, 0, 0)
		val (_, at) = tickUntilAction(flow, 0)
		flow.onLink("/cb 1234abcd-12ab-34cd-56ef-1234567890ab", at + 100)
		flow.onMenu("Slayer", slayerMenu, at + 200)
		assertIs<Action.Close>(flow.abort("stopped", at + 300))
		assertFalse(flow.busy)
		assertEquals(Phase.IDLE, flow.phase)
	}

	@Test
	fun `in combat the call is tried again a few times`() {
		val flow = flow()
		flow.begin(0, 1, false, 0, 0)
		var at = tickUntilAction(flow, 0).second
		repeat(MaddoxFlow.MAX_COMBAT_RETRIES) {
			flow.onReply(MaddoxTexts.Reply.IN_COMBAT, at + 100)
			assertEquals(Phase.STOPPING, flow.phase)
			at = tickUntilAction(flow, at + 100).second
		}
		flow.onReply(MaddoxTexts.Reply.IN_COMBAT, at + 100)
		assertEquals(Phase.UNAVAILABLE, flow.phase)
	}
}
