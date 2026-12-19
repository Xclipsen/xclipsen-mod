package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.PickaxeAbilityCooldownFeature.AbilityLine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PickaxeAbilityLinesTest {
	private fun parse(text: String, overlay: Boolean = false) = PickaxeAbilityCooldownFeature.parseLine(text, overlay)

	@Test
	fun `the use line names the ability, with or without colour codes`() {
		assertEquals(AbilityLine.Used("Pickobulus"), parse("You used your Pickobulus Pickaxe Ability!"))
		assertEquals(AbilityLine.Used("Mining Speed Boost"), parse("§aYou used your §r§6Mining Speed Boost §r§aPickaxe Ability!"))
		assertNull(parse("You used your Shovel Pickaxe Ability!"), "unknown ability")
	}

	@Test
	fun `the available line is the server's ready`() {
		assertEquals(AbilityLine.Available("Pickobulus"), parse("Pickobulus is now available!"))
		assertEquals(AbilityLine.Available("Pickobulus"), parse("§a§r§6Pickobulus §r§ais now available!"))
		assertNull(parse("Your Abiphone is now available!"))
	}

	@Test
	fun `the cooldown line gives its seconds, in chat and among action bar text`() {
		assertEquals(AbilityLine.OnCooldown(2.0), parse("This ability is on cooldown for 2s."))
		assertEquals(AbilityLine.OnCooldown(1.0), parse("§cThis ability is on cooldown for 1s."))
		assertEquals(AbilityLine.OnCooldown(3.5), parse("§c1200/1200❤     §cThis ability is on cooldown for 3.5s.     §b800/800✎ Mana", overlay = true))
		// The action bar never carries the use or available line as such.
		assertNull(parse("You used your Pickobulus Pickaxe Ability!", overlay = true))
		assertNull(parse("This ability is ready"))
	}
}
