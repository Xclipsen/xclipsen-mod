package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.ExperimentsProfitChat.Game
import de.xclipsen.ircbridge.ExperimentsProfitChat.Reward
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExperimentsProfitTest {
	// Lines as Hypixel sent them (la's latest.log, 2026-12-08).

	@Test
	fun `claim lines name the game`() {
		assertEquals(Game.SUPERPAIRS, ExperimentsProfitChat.claimedGame("You claimed the Superpairs rewards!"))
		assertEquals(Game.CHRONOMATRON, ExperimentsProfitChat.claimedGame("§aYou claimed the §dChronomatron §arewards!"))
		assertEquals(Game.ULTRASEQUENCER, ExperimentsProfitChat.claimedGame("You claimed the Ultrasequencer rewards!"))
		assertNull(ExperimentsProfitChat.claimedGame("[MVP+] Someone: You claimed the Superpairs rewards!"))
	}

	@Test
	fun `enchanting exp rewards with suffixes and separators`() {
		assertEquals(Reward.EnchantingXp(400_000), ExperimentsProfitChat.reward(" +400k Enchanting Exp"))
		assertEquals(Reward.EnchantingXp(42_000), ExperimentsProfitChat.reward(" +42,000 Enchanting Exp"))
		assertEquals(Reward.EnchantingXp(1_200_000), ExperimentsProfitChat.reward(" +1.2M Enchanting Exp"))
		assertEquals(Reward.EnchantingXp(136_000), ExperimentsProfitChat.reward("§8 +§b136k Enchanting Exp"))
	}

	@Test
	fun `item and click rewards`() {
		assertEquals(Reward.SuperpairsClicks(3), ExperimentsProfitChat.reward(" +3 Superpairs clicks"))
		assertEquals(Reward.Item("Grand Experience Bottle", 1), ExperimentsProfitChat.reward(" +Grand Experience Bottle"))
		assertEquals(Reward.Item("Butcher VI", 1), ExperimentsProfitChat.reward(" +§9Butcher VI"))
		assertEquals(Reward.Item("Guardian", 1), ExperimentsProfitChat.reward(" +[Lvl 1] Guardian"))
		assertEquals(Reward.Item("Enchanted Clock", 2), ExperimentsProfitChat.reward(" +2x Enchanted Clock"))
	}

	@Test
	fun `skill level up lines in between are not rewards`() {
		// The Enchanting level-up block lands between the rewards; its "+" lines are indented further.
		assertNull(ExperimentsProfitChat.reward("    §7§8+§c0.5%§c Ability Damage"))
		assertNull(ExperimentsProfitChat.reward("    +1,000,000 Coins"))
		assertNull(ExperimentsProfitChat.reward("  REWARDS"))
		assertNull(ExperimentsProfitChat.reward("+400k Enchanting Exp"))
	}

	@Test
	fun `bazaar bottle purchases are costs, other purchases are not`() {
		val purchase = ExperimentsProfitChat.bottlePurchase("[Bazaar] Bought 1x Titanic Experience Bottle for 600,182 coins!")
		assertEquals(ExperimentsProfitChat.BottlePurchase("Titanic Experience Bottle", 1, 600_182.0), purchase)
		assertNull(ExperimentsProfitChat.bottlePurchase("[Bazaar] Bought 64x Enchanted Diamond for 12,000 coins!"))
		assertNull(ExperimentsProfitChat.bottlePurchase("[Bazaar] Executing instant buy..."))
	}

	@Test
	fun `bonus charges cost rising bits`() {
		assertEquals(150L, ExperimentsProfitChat.bonusChargeBits("☕ You bought a bonus charge for the Experimentation Table! (1/3)"))
		assertEquals(300L, ExperimentsProfitChat.bonusChargeBits("☕ You bought a bonus charge for the Experimentation Table! (2/3)"))
		assertNull(ExperimentsProfitChat.bonusChargeBits("You cannot afford to reset your experiments!"))
	}

	@Test
	fun `bazaar ids of bottles and books`() {
		assertEquals("TITANIC_EXP_BOTTLE", ExperimentsBazaarIds.of("Titanic Experience Bottle"))
		assertEquals("EXP_BOTTLE", ExperimentsBazaarIds.of("Experience Bottle"))
		assertEquals("ENCHANTMENT_BUTCHER_6", ExperimentsBazaarIds.of("Butcher VI"))
		assertEquals("ENCHANTMENT_ENDER_SLAYER_6", ExperimentsBazaarIds.of("Ender Slayer VI"))
		assertEquals("ENCHANTMENT_TURBO_WHEAT_4", ExperimentsBazaarIds.of("Turbo-Wheat IV"))
		assertEquals("ENCHANTMENT_FEATHER_FALLING_9", ExperimentsBazaarIds.of("Feather Falling IX"))
		assertNull(ExperimentsBazaarIds.of("Guardian"))
		assertNull(ExperimentsBazaarIds.of("Enchanted Clock"))
	}

	@Test
	fun `drop value skips unpriced drops and counts them`() {
		val totals = ExperimentsProfitTotals()
		totals.addDrop("Butcher VI", 1)
		totals.addDrop("Grand Experience Bottle", 2)
		totals.addDrop("Guardian", 1)
		val prices = mapOf("Butcher VI" to 5_000_000.0, "Grand Experience Bottle" to 2_500.0)
		val (value, unpriced) = totals.dropValue(prices::get)
		assertEquals(5_005_000.0, value)
		assertEquals(1, unpriced)
	}

	@Test
	fun `sanitized drops broken values`() {
		val loaded = ExperimentsProfitTotals().apply {
			superpairs = -4
			coinsSpent = Double.NaN
			drops["Butcher VI"] = 2
			drops[""] = 5
			drops["Ender Slayer VI"] = -1
		}
		val clean = loaded.sanitized()
		assertEquals(0L, clean.superpairs)
		assertEquals(0.0, clean.coinsSpent)
		assertEquals(mapOf("Butcher VI" to 2L), clean.drops)
		assertTrue(ExperimentsProfitTotals().isEmpty())
	}

	@Test
	fun `shared tracker formatting`() {
		assertEquals("600.2K", TrackerFormat.compact(600_182.0))
		assertEquals("-1.80M", TrackerFormat.compact(-1_800_546.0))
		assertEquals("1,204", TrackerFormat.count(1_204))
	}
}
