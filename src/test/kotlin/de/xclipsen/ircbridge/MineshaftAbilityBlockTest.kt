package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MineshaftAbilityBlockTest {
	@Test
	fun `a drill's right-click ability is read from its lore`() {
		assertEquals("Pickobulus", ability("Breaking Power 9", "", "Ability: Pickobulus  RIGHT CLICK", "Throw your pickaxe to create an"))
		assertEquals("Mining Speed Boost", ability("Breaking Power 5", "Ability: Mining Speed Boost RIGHT CLICK"))
	}

	@Test
	fun `colour codes and a prefix in the ability line do not matter`() {
		assertEquals("Tunnel Vision", ability("§8Breaking Power 10", "§6⦾ Ability: Tunnel Vision  §e§lRIGHT CLICK"))
	}

	@Test
	fun `mining tools without a right-click ability stay usable`() {
		assertNull(ability("Breaking Power 9", "-4% Pickaxe Ability Cooldown."))
		assertNull(ability("Breaking Power 9", "Ability: Something  LEFT CLICK"))
	}

	@Test
	fun `other items with a right-click ability are left alone`() {
		assertNull(ability("Damage: +100", "Ability: Instant Transmission  RIGHT CLICK"))
		assertNull(ability())
	}

	private fun ability(vararg lore: String): String? = MineshaftAbilityBlock.rightClickAbility(lore.toList())
}
