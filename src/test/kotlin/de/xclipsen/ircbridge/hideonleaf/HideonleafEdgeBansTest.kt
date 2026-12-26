package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.EtherwarpStep
import kotlin.test.Test
import kotlin.test.assertEquals

/** [HideonleafEdgeBans]: a lag spike must not cost a good etherwarp, a line that fails for a reason goes at once. */
class HideonleafEdgeBansTest {
	@Test
	fun `a timeout alone takes two failures on a line with room`() {
		assertEquals(2, HideonleafEdgeBans.afterNoTeleport(0.25, null))
		assertEquals(2, HideonleafEdgeBans.afterNoTeleport(EtherwarpRays.GOOD_CLEARANCE, null))
	}

	@Test
	fun `a narrow line is banned at once`() {
		assertEquals(1, HideonleafEdgeBans.afterNoTeleport(EtherwarpRays.MIN_CLEARANCE, null))
		assertEquals(1, HideonleafEdgeBans.afterNoTeleport(EtherwarpRays.NO_HIT, null))
	}

	@Test
	fun `a refusal is banned at once unless it was the mana`() {
		assertEquals(1, HideonleafEdgeBans.afterNoTeleport(0.25, EtherwarpStep.refusalOf("§cNo valid etherwarp target!")))
		assertEquals(HideonleafEdgeBans.NEVER, HideonleafEdgeBans.afterNoTeleport(0.01, EtherwarpStep.refusalOf("§cYou do not have enough mana to do this!")))
	}
}
