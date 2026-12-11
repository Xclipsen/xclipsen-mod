package de.xclipsen.ircbridge.slayer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SlayerQuestStateTest {
	private fun chat(state: SlayerQuestState, text: String, now: Long) = state.onChat(SlayerChat.parse(text)!!, text, now)

	@Test
	fun `a start counts before the sidebar shows the quest, the sidebar then names type and tier`() {
		val state = SlayerQuestState()
		chat(state, "SLAYER QUEST STARTED!", 1_000)
		assertTrue(state.revenantActive(1_500))
		chat(state, "» Slay 10,000 Combat XP worth of Zombies.", 1_010)
		assertEquals(SlayerType.REVENANT, state.activeType(1_500))
		assertFalse(state.revenantActive(1_000 + SlayerQuestState.START_GRACE_MS + 1))
		state.onSidebar(SidebarQuest(SlayerType.REVENANT, 4, SidebarQuest.Phase.GRINDING), 2_000)
		assertTrue(state.revenantActive(60_000))
		assertEquals(4, state.revenantTier())
		assertEquals(4, state.lastRevenantTier)
		assertEquals(1, state.starts)
	}

	@Test
	fun `another slayer's quest is not ours`() {
		val state = SlayerQuestState()
		state.onSidebar(SidebarQuest(SlayerType.TARANTULA, 3, SidebarQuest.Phase.GRINDING), 1_000)
		assertTrue(state.active(1_000))
		assertFalse(state.revenantActive(1_000))
		assertEquals(SlayerType.TARANTULA, state.activeType(1_000))
	}

	@Test
	fun `complete, slain and failed ends are counted once each and keep the tier`() {
		val state = SlayerQuestState()
		state.onSidebar(SidebarQuest(SlayerType.REVENANT, 3, SidebarQuest.Phase.BOSS), 1_000)
		chat(state, "  NICE! SLAYER BOSS SLAIN!", 2_000)
		chat(state, "  » Talk to Maddox to claim your Zombie Slayer XP!", 2_050)
		assertEquals(SlayerQuestState.End.SLAIN, state.end)
		assertEquals(1, state.completes)
		assertNull(state.sidebar)
		assertEquals(3, state.lastRevenantTier)
		chat(state, "SLAYER QUEST STARTED!", 10_000)
		chat(state, "  SLAYER QUEST FAILED!", 200_000)
		assertEquals(1, state.failures)
		assertEquals(SlayerQuestState.End.FAILED, state.end)
		chat(state, "SLAYER QUEST COMPLETE!", 300_000)
		assertEquals(2, state.completes)
	}

	@Test
	fun `one empty sidebar read is a redraw, two clear the quest`() {
		val state = SlayerQuestState()
		state.onSidebar(SidebarQuest(SlayerType.REVENANT, 2, SidebarQuest.Phase.GRINDING), 1_000)
		state.onSidebar(null, 1_500)
		assertTrue(state.revenantActive(1_500))
		state.onSidebar(null, 2_000)
		assertFalse(state.revenantActive(2_000))
		assertEquals(2, state.lastRevenantTier)
	}

	@Test
	fun `a slain boss waiting at Maddox is no running quest`() {
		val state = SlayerQuestState()
		state.onSidebar(SidebarQuest(SlayerType.REVENANT, 2, SidebarQuest.Phase.SLAIN), 1_000)
		assertFalse(state.revenantActive(1_000))
	}

	@Test
	fun `auto-slayer bank payments are remembered`() {
		val state = SlayerQuestState()
		chat(state, "Took 50k coins from your bank for auto-slayer...", 5_000)
		assertEquals(50_000.0, state.autoSlayerCoins)
		assertEquals(5_000L, state.autoSlayerAtMs)
	}
}
