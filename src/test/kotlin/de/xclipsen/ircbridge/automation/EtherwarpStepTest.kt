package de.xclipsen.ircbridge.automation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** [EtherwarpStep.refusalOf]: Hypixel's lines for a use of the AOTV that did not warp. */
class EtherwarpStepTest {
	@Test
	fun `refusal lines are recognised, with or without colours`() {
		assertEquals("There are blocks in the way", EtherwarpStep.refusalOf("§cThere are blocks in the way!"))
		assertEquals("No valid etherwarp target", EtherwarpStep.refusalOf("No valid etherwarp target!"))
		assertEquals("not have enough mana", EtherwarpStep.refusalOf("§cYou do not have enough mana to do this!"))
		assertNull(EtherwarpStep.refusalOf("§c2,404/2,404❤     §a321❈ Defense     §b1,281/1,362✎ Mana"))
	}
}
