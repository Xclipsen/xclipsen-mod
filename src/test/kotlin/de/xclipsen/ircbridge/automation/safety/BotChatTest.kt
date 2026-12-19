package de.xclipsen.ircbridge.automation.safety

import de.xclipsen.ircbridge.automation.safety.BotChat.Channel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BotChatTest {
	private val me = "Xclipsen"

	@Test
	fun `player chat lines are told by channel, level or rank`() {
		val all = assertNotNull(BotChat.parsePlayerLine("[302] [MVP+] Notch: hello there"))
		assertEquals(Channel.ALL, all.channel)
		assertEquals("MVP+", all.rank)
		assertEquals("Notch", all.name)
		assertEquals("hello there", all.message)

		assertEquals("MVP++", assertNotNull(BotChat.parsePlayerLine("[MVP++] Some_Guy: gg")).rank)
		assertEquals("", assertNotNull(BotChat.parsePlayerLine("[12] Newbie: hi")).rank)
		assertEquals("Iron", assertNotNull(BotChat.parsePlayerLine("[245] ♲ Iron: no trading")).name)
		assertEquals("Tagged", assertNotNull(BotChat.parsePlayerLine("[120] [VIP] Tagged [GUILD]: hey")).name)

		val guild = assertNotNull(BotChat.parsePlayerLine("Guild > [VIP+] Friend [Officer]: on tonight?"))
		assertEquals(Channel.GUILD, guild.channel)
		assertEquals("Friend", guild.name)
		assertEquals("on tonight?", guild.message)
		assertEquals(Channel.PARTY, assertNotNull(BotChat.parsePlayerLine("Party > [MVP+] Leader: warp")).channel)
		assertEquals(Channel.COOP, assertNotNull(BotChat.parsePlayerLine("Co-op > Buddy: sold it")).channel)
		assertEquals(Channel.FROM, assertNotNull(BotChat.parsePlayerLine("From [MVP+] Stranger: you there?")).channel)
		assertEquals(Channel.TO, assertNotNull(BotChat.parsePlayerLine("To [MVP+] Stranger: yes")).channel)
	}

	@Test
	fun `formatting codes are ignored`() {
		val line = assertNotNull(BotChat.parsePlayerLine("§7[§a302§7] §b[MVP§c+§b] Notch§f: §fhi"))
		assertEquals("Notch", line.name)
		assertEquals("hi", line.message)
	}

	@Test
	fun `server lines are no player chat`() {
		assertNull(BotChat.parsePlayerLine("[NPC] Kat: Your pet is ready!"))
		assertNull(BotChat.parsePlayerLine("[BOSS] Revenant Horror: Ha!"))
		assertNull(BotChat.parsePlayerLine("Tip: you can sell items here"))
		assertNull(BotChat.parsePlayerLine("Profile ID: 1234-abcd"))
		assertNull(BotChat.parsePlayerLine("[Bazaar] Bought 64x Mithril for 1,234 coins!"))
		assertNull(BotChat.parsePlayerLine("COMMISSION COMPLETED! Mithril Miner"))
		assertNull(BotChat.parsePlayerLine("Your inventory is full!"))
	}

	@Test
	fun `the player's name in another player's chat is a mention, in any case and as a whole word`() {
		assertEquals("Notch mentioned you in all chat", BotChat.mentionReason("[302] [MVP+] Notch: hey xclipsen are you there", me))
		assertEquals("Friend mentioned you in guild chat", BotChat.mentionReason("Guild > Friend [Member]: @Xclipsen, gg", me))
		assertNull(BotChat.mentionReason("[302] [MVP+] Notch: Xclipsen_alt is here", me), "part of another name")
		assertNull(BotChat.mentionReason("[302] [MVP+] Notch: nice weather", me))
	}

	@Test
	fun `a private message to the player counts, their own lines and server lines do not`() {
		assertEquals("Stranger sent you a private message", BotChat.mentionReason("From [MVP+] Stranger: hi", me))
		assertNull(BotChat.mentionReason("To [MVP+] Stranger: Xclipsen here", me), "their own private message")
		assertNull(BotChat.mentionReason("[302] [MVP+] Xclipsen: I am Xclipsen", me), "their own chat line")
		assertNull(BotChat.mentionReason("[NPC] Banker: Welcome, Xclipsen!", me), "an NPC")
		assertNull(BotChat.mentionReason("Xclipsen joined the party.", me), "a server line")
		assertNull(BotChat.mentionReason("[302] [MVP+] Notch: hey Xclipsen", ""), "no name known")
	}

	@Test
	fun `staff in chat stops by rank`() {
		assertEquals("a staff member wrote in all chat ([ADMIN] Simon)", BotChat.staffReason("[ADMIN] Simon: hello", me))
		assertNotNull(BotChat.staffReason("From [MOD] Watcher: are you there?", me))
		assertNotNull(BotChat.staffReason("[GM] Helper_1: please respond", me))
		assertNull(BotChat.staffReason("[302] [MVP+] Notch: is that an admin?", me), "a player only talking about staff")
		assertNull(BotChat.staffReason("[302] [MVP+] Notch: hi", me))
	}

	@Test
	fun `moderation server lines stop, Watchdog's broadcast and item names do not`() {
		assertNotNull(BotChat.staffReason("A staff member is checking you for macros.", me))
		assertNotNull(BotChat.staffReason("This is a macro check, please respond.", me))
		assertNotNull(BotChat.staffReason("You have been muted for 7d.", me))
		assertNull(BotChat.staffReason("[WATCHDOG ANNOUNCEMENT]", me))
		assertNull(BotChat.staffReason("Watchdog has banned 5,231 players in the last 7 days.", me))
		assertNull(BotChat.staffReason("Staff have banned an additional 1,402 in the last 7 days.", me))
		assertNull(BotChat.staffReason("You sold Staff of the Volcano for 50,000 coins!", me))
		assertNull(BotChat.staffReason("[NPC] Kat: Welcome!", me))
	}

	@Test
	fun `extra words match other players' messages as whole words`() {
		val words = BotChat.normalizeWords(listOf("macro", "  is that a bot ", "", "MACRO"))
		assertEquals(listOf("macro", "is that a bot"), words)
		assertEquals("Notch wrote 'macro' in all chat", BotChat.wordReason("[302] [MVP+] Notch: nice MACRO lol", me, words))
		assertEquals("Leader wrote 'is that a bot' in party chat", BotChat.wordReason("Party > Leader: hm is that a bot?", me, words))
		assertNull(BotChat.wordReason("[302] [MVP+] Notch: macros are bannable", me, words), "macros is another word")
		assertNull(BotChat.wordReason("[302] [MVP+] Xclipsen: my macro", me, words), "their own line")
		assertNull(BotChat.wordReason("Macro settings saved", me, words), "a server line")
		assertNull(BotChat.wordReason("[302] [MVP+] Notch: macro", me, emptyList()))
	}

	@Test
	fun `words are limited`() {
		val many = List(BotChat.MAX_WORDS + 5) { "word$it" } + "x".repeat(BotChat.MAX_WORD_LENGTH + 1)
		val normalized = BotChat.normalizeWords(many)
		assertEquals(BotChat.MAX_WORDS, normalized.size)
		assertFalse(normalized.any { it.length > BotChat.MAX_WORD_LENGTH })
	}

	@Test
	fun `whole words need no letter, digit or underscore around them`() {
		assertTrue(BotChat.containsWord("hey, Bot!", "bot"))
		assertTrue(BotChat.containsWord("bot", "BOT"))
		assertFalse(BotChat.containsWord("robot", "bot"))
		assertFalse(BotChat.containsWord("bot_1", "bot"))
		assertTrue(BotChat.containsWord("robot bot", "bot"), "a later whole match counts")
	}
}
