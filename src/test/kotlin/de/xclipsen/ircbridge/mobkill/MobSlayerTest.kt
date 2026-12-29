package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.slayer.RevenantNames
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the Revenant slayer adds to the list of the Mob Killing bot; the quest itself is in `SlayerRunTest`. */
class MobSlayerTest {
	private val config = BridgeConfig().apply {
		mobKillingWeaponSlot = 1
		mobKillingBossWeaponSlot = 2
		mobKillingMinibossWeaponSlot = 5
	}
	private val listed = mutableListOf<MobKillingRule>().also(MobTemplate.ZOMBIE_SLAYER::addTo)
	private val rules = listed + MobSlayer.rules(config)

	private fun match(vararg names: String): MobKillingRule? = MobMatcher.match(rules, MobFacts(names.toList(), "minecraft:zombie", emptyList()))

	private fun candidate(id: Int, rule: MobKillingRule?, comesFirst: Boolean = false, way: Double = 1.0) = MobCandidate(id, assertNotNull(rule).priority, comesFirst, way, way)

	@Test
	fun `the boss of every tier and the minibosses are known, each with its weapon`() {
		for (name in listOf("[Lv217] ☠ Revenant Horror IV 1.5M/1.5M❤", "[Lv7] ☠ Revenant Horror I 500/500❤", "Revenant Horror 400k❤", "[Lv377] ☠ Atoned Horror 10M/10M❤")) {
			assertEquals(2, match(name)?.weaponSlot, name)
		}
		for (name in RevenantNames.MINIBOSSES) assertEquals(5, match("[Lv165] ☠ $name 90k/90k❤")?.weaponSlot, name)
		assertEquals(0, match("[Lv33] ༕ Crypt Ghoul 2,000/2,000❤")?.weaponSlot, "the module's")
		assertNull(match("[Lv1] ༕ Zombie 100/100❤"))
	}

	@Test
	fun `the player's own entry for such a mob does not take its place`() {
		listed += MobKillingRule.named("Revenant", priority = MobKillingRule.MAX_PRIORITY)
		assertTrue(MobSlayer.isOwnRule(assertNotNull(MobMatcher.match(listed + MobSlayer.rules(config), MobFacts(listOf("Revenant Champion 90k❤"), "minecraft:zombie", emptyList())))))
		assertFalse(listed.any(MobSlayer::isOwnRule))
	}

	@Test
	fun `the own boss comes before the own minibosses, those before whoever attacks, and all before the ghouls`() {
		val boss = candidate(1, match("Revenant Horror IV 1.5M❤"), comesFirst = true, way = 40.0)
		val mini = candidate(2, match("Deformed Revenant 360k❤"), comesFirst = true, way = 20.0)
		val attacker = candidate(3, match("Golden Ghoul 20k❤"), comesFirst = true, way = 1.0)
		val freeMini = candidate(4, match("Revenant Champion 90k❤"), way = 30.0)
		val ghoul = candidate(5, match("Crypt Ghoul 2,000❤"), way = 1.0)
		val all = listOf(ghoul, freeMini, attacker, mini, boss)
		assertEquals(listOf(1, 2, 3, 4, 5), generateSequence(all) { left -> left - MobTargeting.choose(left, currentId = 5)!! }.takeWhile { it.isNotEmpty() }.map { MobTargeting.choose(it, currentId = 5)!!.id }.toList())
	}

	@Test
	fun `the template brings the ghouls and turns the slayer on`() {
		assertEquals(listOf("Crypt Ghoul", "Golden Ghoul"), listed.map { it.name })
		assertEquals(listOf(MobTemplate.ZOMBIE_SLAYER), MobTemplate.entries.filter { it.withSlayer })
	}
}
