package de.xclipsen.ircbridge.slayer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SlayerTextsTest {
	@Test
	fun `sidebar quest block in any order with grinding progress`() {
		val quest = SlayerSidebar.parse(listOf("Purse: 1,234", "(1,234/5k) Combat XP", "§cRevenant Horror IV", "www.hypixel.net", "Slayer Quest"))!!
		assertEquals(SlayerType.REVENANT, quest.type)
		assertEquals(4, quest.tier)
		assertEquals(SidebarQuest.Phase.GRINDING, quest.phase)
		assertEquals(1_234.0, quest.progress)
		assertEquals(5_000.0, quest.total)
	}

	@Test
	fun `sidebar boss and slain lines`() {
		assertEquals(SidebarQuest.Phase.BOSS, SlayerSidebar.parse(listOf("Slayer Quest", "Revenant Horror I", "Slay the boss!"))!!.phase)
		assertEquals(SidebarQuest.Phase.SLAIN, SlayerSidebar.parse(listOf("Boss slain!", "Revenant Horror II"))!!.phase)
		val t5 = SlayerSidebar.parse(listOf("Slayer Quest", "Revenant Horror V", "Slay the boss!"))!!
		assertEquals(5, t5.tier)
		assertEquals(5, SlayerSidebar.parse(listOf("Slayer Quest", "Atoned Horror"))!!.tier)
	}

	@Test
	fun `sidebar without a quest block or with another slayer`() {
		assertNull(SlayerSidebar.parse(listOf("Purse: 1,234", "Hub", "Revenant Horror IV")))
		assertNull(SlayerSidebar.parse(emptyList()))
		val spider = SlayerSidebar.parse(listOf("Slayer Quest", "Tarantula Broodfather III", "(10/2,000) Combat XP"))!!
		assertEquals(SlayerType.TARANTULA, spider.type)
		assertEquals(3, spider.tier)
	}

	@Test
	fun `quest chat lines`() {
		assertEquals(SlayerChatLine.Kind.QUEST_STARTED, SlayerChat.parse("  §5§lSLAYER QUEST STARTED!")!!.kind)
		val objective = SlayerChat.parse("   §5§l» §7Slay §c10,000 Combat XP §7worth of Zombies§7.")!!
		assertEquals(SlayerChatLine.Kind.OBJECTIVE, objective.kind)
		assertEquals(SlayerType.REVENANT, objective.type)
		assertEquals(SlayerType.TARANTULA, SlayerChat.parse("» Slay 2,000 Combat XP worth of Spiders.")!!.type)
		assertEquals(SlayerChatLine.Kind.QUEST_COMPLETE, SlayerChat.parse("  SLAYER QUEST COMPLETE!")!!.kind)
		assertEquals(SlayerChatLine.Kind.BOSS_SLAIN, SlayerChat.parse("  NICE! SLAYER BOSS SLAIN!")!!.kind)
		assertEquals(SlayerChatLine.Kind.QUEST_FAILED, SlayerChat.parse("  SLAYER QUEST FAILED!")!!.kind)
		assertEquals(SlayerChatLine.Kind.QUEST_CANCELLED, SlayerChat.parse("Your Slayer Quest has been cancelled!")!!.kind)
		val claim = SlayerChat.parse("   » Talk to Maddox to claim your Zombie Slayer XP!")!!
		assertEquals(SlayerChatLine.Kind.BOSS_SLAIN, claim.kind)
		assertEquals(SlayerType.REVENANT, claim.type)
		assertNull(SlayerChat.parse("Guild > someone: SLAYER QUEST STARTED!"))
		assertNull(SlayerChat.parse("[SkyHanni] Start a new slayer quest! You have no Auto-Slayer active!"))
		assertNull(SlayerChat.parse(""))
	}

	@Test
	fun `boss, miniboss and auto-slayer lines`() {
		val boss = SlayerChat.parse("SLAYER BOSS! The Revenant Horror spawned!")!!
		assertEquals(SlayerChatLine.Kind.BOSS_SPAWNED, boss.kind)
		assertEquals(SlayerType.REVENANT, boss.type)
		assertEquals("Revenant Horror IV", SlayerChat.parse("SLAYER BOSS! The Revenant Horror IV spawned!")!!.name)
		for (line in listOf("MINIBOSS! A Revenant Sycophant spawned!", "SLAYER MINIBOSS! The Revenant Sycophant spawned!", "SLAYER MINI-BOSS Revenant Sycophant has spawned!", "SLAYER MINIBOSS! Revenant Sycophant spawned! (x2)")) {
			val mini = SlayerChat.parse(line)!!
			assertEquals(SlayerChatLine.Kind.MINIBOSS_SPAWNED, mini.kind, line)
			assertEquals("Revenant Sycophant", mini.name, line)
		}
		val bank = SlayerChat.parse("Took 1.9k coins from your bank for auto-slayer...")!!
		assertEquals(SlayerChatLine.Kind.AUTO_SLAYER_BANK, bank.kind)
		assertEquals(1_900.0, bank.coins)
	}

	@Test
	fun `owner nametag new form, s-form and legacy`() {
		assertEquals("Xclipsen", SlayerOwnerTag.owner("§7Xclipsen's §c§lSLAYER BOSS"))
		assertEquals("Chris", SlayerOwnerTag.owner("Chris' SLAYER BOSS"))
		assertEquals("Xclipsen", SlayerOwnerTag.owner("[MVP+] Xclipsen's slayer boss"))
		assertEquals("Some_Player1", SlayerOwnerTag.owner("Spawned by: [MVP+] Some_Player1"))
		assertEquals("Other", SlayerOwnerTag.owner("Spawned by: Other"))
		assertNull(SlayerOwnerTag.owner("[Lv217] ☠ Revenant Horror IV 1.2M/1.5M❤"))
		assertNull(SlayerOwnerTag.owner("'s SLAYER BOSS"))
		assertNull(SlayerOwnerTag.owner("Xclipsen's pet"))
		assertNull(SlayerOwnerTag.owner("Not Xclipsen's SLAYER BOSS"))
		assertNull(SlayerOwnerTag.owner("02:59"))
		assertEquals("Xclipsen", SlayerOwnerTag.ownerOf(listOf("02:59", "Xclipsen's SLAYER BOSS", "[Lv7] Revenant Horror I 500/500❤")))
		assertTrue(SlayerOwnerTag.isPlayer("xclipsen", "Xclipsen"))
		assertFalse(SlayerOwnerTag.isPlayer("Xclipsen2", "Xclipsen"))
		assertFalse(SlayerOwnerTag.isPlayer(null, "Xclipsen"))
		assertFalse(SlayerOwnerTag.isPlayer("Xclipsen", ""))
	}

	@Test
	fun `revenant boss and miniboss names`() {
		assertEquals(4, RevenantNames.bossTier("Revenant Horror IV"))
		assertEquals(1, RevenantNames.bossTier("Revenant Horror I"))
		assertEquals(5, RevenantNames.bossTier("Atoned Horror"))
		assertNull(RevenantNames.bossTier("Revenant Sycophant"))
		assertNull(RevenantNames.bossTier("Revenant Horror"))
		assertTrue(listOf("Revenant Horror", "Revenant Horror IV", "Atoned Horror").all(RevenantNames::isBoss))
		assertFalse(RevenantNames.isBoss("Revenant Horrors"))
		assertTrue(RevenantNames.isMiniboss("Deformed Revenant"))
		assertFalse(RevenantNames.isMiniboss("Zombie"))
		assertEquals(100_000L, RevenantNames.questCost(5))
		assertEquals("IV", SlayerTiers.roman(4))
		assertEquals(3, SlayerTiers.value("iii"))
	}

	@Test
	fun `call replies`() {
		assertEquals(MaddoxTexts.Reply.RINGING, MaddoxTexts.reply("✆ Ring... "))
		assertEquals(MaddoxTexts.Reply.ANSWER, MaddoxTexts.reply("✆ Maddox: Hello! What can I do for you?"))
		assertEquals(MaddoxTexts.Reply.NO_ANSWER, MaddoxTexts.reply("§c✆ Please leave your message after the beep."))
		assertEquals(MaddoxTexts.Reply.NO_ANSWER, MaddoxTexts.reply("✆ No answer."))
		assertEquals(MaddoxTexts.Reply.NO_ANSWER, MaddoxTexts.reply("HEY IT'S NOT PICKING UP STOP TRYING!"))
		assertEquals(MaddoxTexts.Reply.NO_RECEPTION, MaddoxTexts.reply("There is no reception in here!"))
		assertEquals(MaddoxTexts.Reply.TOO_LATE, MaddoxTexts.reply("It's too late now, the phone line is off! Call again!"))
		assertEquals(MaddoxTexts.Reply.IN_COMBAT, MaddoxTexts.reply("You can't use this menu while in combat!"))
		assertNull(MaddoxTexts.reply("Hello there"))
		assertTrue(MaddoxTexts.isMenuCommand("/cb 1234abcd-12ab-34cd-56ef-1234567890ab"))
		assertFalse(MaddoxTexts.isMenuCommand("/cb x"))
		assertFalse(MaddoxTexts.isMenuCommand("/pay someone 1000000"))
		assertFalse(MaddoxTexts.isMenuCommand("/cb 1234abcd-12ab; /pay"))
	}

	@Test
	fun `menu items are picked by name and lore`() {
		val slayer = listOf(
			MaddoxTexts.MenuItem(10, "☠ Revenant Horror", listOf("Click to view boss!")),
			MaddoxTexts.MenuItem(11, "Tarantula Broodfather", listOf("Click to view boss!")),
			MaddoxTexts.MenuItem(28, "Auto-Slayer", listOf("Click to toggle")),
		)
		assertEquals(10, MaddoxTexts.revenantItem(slayer)!!.slot)
		assertNull(MaddoxTexts.revenantItem(listOf(MaddoxTexts.MenuItem(10, "Revenant Horror", listOf("Locked")))))
		val tiers = (1..5).map { tier ->
			val lore = if (tier == 5) listOf("Requires Zombie Slayer LVL 7.") else listOf("Cost to start: ${listOf("2,000", "7,500", "20,000", "50,000")[tier - 1]} coins", "Click to slay!")
			MaddoxTexts.MenuItem(10 + tier, "Revenant Horror ${SlayerTiers.roman(tier)}", lore)
		}
		val t4 = MaddoxTexts.tierItem(tiers, 4)!!
		assertEquals(14, t4.slot)
		assertNull(MaddoxTexts.tierProblem(t4))
		assertEquals(50_000.0, MaddoxTexts.cost(t4.lore))
		assertEquals("Requires Zombie Slayer LVL 7.", MaddoxTexts.tierProblem(MaddoxTexts.tierItem(tiers, 5)!!))
		assertEquals(12, MaddoxTexts.tierItem(tiers, 2)!!.slot)
		val confirm = listOf(
			MaddoxTexts.MenuItem(11, "Confirm", listOf("Kill Zombies to spawn the boss!", "Click to start quest!")),
			MaddoxTexts.MenuItem(15, "Cancel", listOf("Click to cancel")),
		)
		assertEquals(11, MaddoxTexts.confirmItem(confirm)!!.slot)
		assertNull(MaddoxTexts.confirmItem(confirm.drop(1)))
		assertNotNull(MaddoxTexts.cost(listOf("Cost to start: 2k coins")))
	}
}
