package de.xclipsen.ircbridge.loot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LootMessagesTest {
	// ── Drop lines ─────────────────────────────────────────────────────

	@Test
	fun `rare drop with and without magic find`() {
		assertEquals(DropMessages.Drop("RARE", "Enchanted Book", 1, 208), DropMessages.parse("RARE DROP! Enchanted Book (+208% ✯ Magic Find)"))
		assertEquals(DropMessages.Drop("RARE", "Enchanted Book", 1, 208), DropMessages.parse("RARE DROP! Enchanted Book (+208 ✯ Magic Find)"))
		assertEquals(DropMessages.Drop("RARE", "Enchanted Book", 1, null), DropMessages.parse("RARE DROP! Enchanted Book"))
		assertEquals(DropMessages.Drop("RARE", "Sorrow", 1, 210), DropMessages.parse("RARE DROP! Sorrow (+210%  Magic Find)"))
		assertEquals(DropMessages.Drop("RARE", "Hunk of Blue Ice", 1, 15), DropMessages.parse("RARE DROP! Hunk of Blue Ice (+15% Magic Find!)"))
	}

	@Test
	fun `formatting codes as Hypixel sends them`() {
		val drop = assertNotNull(DropMessages.parse("§6§lRARE DROP! §r§9Golden Powder §r§b(+§r§b123% §r§b✯ Magic Find§r§b)"))
		assertEquals("Golden Powder", drop.name)
		assertEquals(123, drop.magicFind)
		assertEquals("PET", assertNotNull(DropMessages.parse("§6§lPET DROP! §r§5Baby Yeti §r§b(+§r§b168% §r§b✯ Magic Find§r§b)")).kind)
	}

	@Test
	fun `every drop word`() {
		assertEquals("VERY RARE", assertNotNull(DropMessages.parse("VERY RARE DROP!  (◆ Pestilence Rune I) (+204% ✯ Magic Find)")).kind)
		assertEquals("◆ Pestilence Rune I", assertNotNull(DropMessages.parse("VERY RARE DROP!  (◆ Pestilence Rune I) (+204% ✯ Magic Find)")).name)
		assertEquals("CRAZY RARE", assertNotNull(DropMessages.parse("CRAZY RARE DROP!  (Pocket Espresso Machine) (+80% ✯ Magic Find)")).kind)
		assertEquals("INSANE", assertNotNull(DropMessages.parse("INSANE DROP! (Warden Heart)")).kind)
		assertEquals("PRAY TO RNGESUS", assertNotNull(DropMessages.parse("PRAY TO RNGESUS DROP! (Judgement Core)")).kind)
		assertEquals("Slug", assertNotNull(DropMessages.parse("PET DROP! Slug (+1300☘)")).name)
		assertEquals("Rat", assertNotNull(DropMessages.parse("PET DROP! Rat")).name)
	}

	@Test
	fun `amounts in all their forms`() {
		assertEquals(DropMessages.Drop("RARE", "Revenant Viscera", 2, 204), DropMessages.parse("RARE DROP! (2x Revenant Viscera) (+204% ✯ Magic Find)"))
		assertEquals(DropMessages.Drop("RARE", "Revenant Viscera", 1, null), DropMessages.parse("RARE DROP! (Revenant Viscera)"))
		assertEquals(DropMessages.Drop("RARE", "Mutant Nether Wart", 9, null), DropMessages.parse("RARE DROP! Mutant Nether Wart x9 (+134)"))
		assertEquals(DropMessages.Drop("RARE", "Enchanted Cookie", 9, null), DropMessages.parse("§6§lRARE DROP! §9Enchanted Cookie §8x9 §6(§6+1,810)"))
		assertEquals(DropMessages.Drop("UNCOMMON", "Enchanted Melon Slice", 24, null), DropMessages.parse("UNCOMMON DROP! You dropped 24x Enchanted Melon Slice!"))
		assertEquals(DropMessages.Drop("RARE", "Hideonleaf Shard", 3, null), DropMessages.parse("RARE DROP! Hideonleaf Shard (3x)"))
		assertEquals(DropMessages.Drop("RARE", "Griffin Feather", 1, null), DropMessages.parse("RARE DROP! You dug out a Griffin Feather!"))
	}

	@Test
	fun `lines that are not drops`() {
		assertNull(DropMessages.parse("[MVP+] Someone: RARE DROP! Enchanted Book (+208% ✯ Magic Find)"))
		assertNull(DropMessages.parse("Party > [VIP] Someone: RARE DROP! Golden Powder"))
		assertNull(DropMessages.parse("RARE DROP!"))
		assertNull(DropMessages.parse("RARE DROP! (+208% ✯ Magic Find)"))
		assertNull(DropMessages.parse("RARE DROP! (0x Revenant Viscera)"))
		assertNull(DropMessages.parse("You caught x3 Hideonleaf Shards!"))
		assertNull(DropMessages.parse("SUPER RARE DROP! Something"))
	}

	// ── Sacks ──────────────────────────────────────────────────────────

	@Test
	fun `sack summary hover lists`() {
		assertTrue(SackMessages.isSummary("[Sacks] +12 items. (Last 10s.)"))
		assertTrue(SackMessages.isSummary("§6[Sacks] §r§a+12§r§e items§r§e. (Last 10s.)"))
		assertTrue(!SackMessages.isSummary("[MVP+] Someone: [Sacks] +12 items"))
		val added = SackMessages.parseHover(
			"Added items:\n  §a+8 §fEnchanted Rotten Flesh §7(Combat Sack)\n  §a+1,204 §fBone §7(Combat Sack, Large Combat Sack)\n\n§8This message can be disabled in the settings.",
		)
		assertEquals(listOf(SackMessages.Change("Enchanted Rotten Flesh", 8), SackMessages.Change("Bone", 1_204)), added)
		val removed = SackMessages.parseHover("Removed items:\n  §c-64 §fRotten Flesh §7(Combat Sack)")
		assertEquals(listOf(SackMessages.Change("Rotten Flesh", -64)), removed)
	}

	@Test
	fun `sack lines without an item are skipped`() {
		assertEquals(emptyList(), SackMessages.parseHover("Added items:\n  +3 other items (Combat Sack)\n  +x Bone (Combat Sack)\n  +0 Bone (Combat Sack)"))
	}

	// ── Purse and Motes ────────────────────────────────────────────────

	@Test
	fun `purse and piggy lines`() {
		fun purse(line: String) = BalanceLines.purse(listOf(line))
		assertEquals(1_234_567.8, purse("Purse: 1,234,567.8"))
		assertEquals(423_085_776.0, purse("Purse: §6423,085,776 §e(+5)"))
		assertEquals(423_085_766.0, purse("Piggy: §6423,085,766"))
		assertEquals(301_788_444.0, purse("§6§fPiggy: §6301,788§j§6,444"))
		assertEquals(0.0, purse("Purse: 0"))
		assertNull(purse("Bits: 12,345"))
		assertNull(purse("Motes: 1,200"))
		assertNull(purse("Purse: lots"))
		assertEquals(5_000.0, BalanceLines.purse(listOf("12/08/26 m18CC", "", "Purse: 5,000", "Bits: 10")))
	}

	@Test
	fun `the Rift sidebar has Motes instead of the purse`() {
		fun motes(line: String) = BalanceLines.motes(listOf(line))
		assertEquals(137_242.0, motes("Motes: §5137,242"))
		assertEquals(137_242.0, motes(" §fMotes: §5137,2§j§542 §d(+200)"))
		assertEquals(0.0, motes("Motes: 0"))
		assertNull(motes("Purse: 5,000"))
		// A shortened amount would jump with every reading.
		assertNull(motes("Motes: 1.2M"))
		assertNull(motes("Lifetime Motes: 137,242"))
		val rift = listOf("12/28/26 m18CC", "ф Stillgore Château", "Motes: 137,242", "Hearts: 12")
		assertEquals(137_242.0, BalanceLines.motes(rift))
		assertNull(BalanceLines.purse(rift))
	}

	@Test
	fun `item names and guesses`() {
		assertEquals("baby yeti", LootText.nameKey("§6[Lvl 1] Baby Yeti"))
		assertEquals("ENCHANTED_ROTTEN_FLESH", LootText.guessId("Enchanted Rotten Flesh"))
		assertEquals("ARACHNE_S_KEEPER_FRAGMENT", LootText.guessId("Arachne's Keeper Fragment"))
		assertEquals("PESTILENCE_RUNE_I", LootText.guessId("◆ Pestilence Rune I"))
		assertNull(LootText.guessId("✯ ✯"))
	}
}
