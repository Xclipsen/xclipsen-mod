package de.xclipsen.ircbridge.hideonleaf

import kotlin.test.Test
import kotlin.test.assertEquals

/** Menu layouts from la's GUI scans of /boostercookie (2026-12-05). */
class HideonleafJumpBoostOffTest {
	private fun effect(index: Int, name: String, enabled: Boolean, description: String = "Increases your jump height.") =
		BoosterMenuItem(index, name, listOf(description, "Currently: ${if (enabled) "ENABLED" else "DISABLED"}", "Click to ${if (enabled) "disable" else "enable"}!"))

	private fun button(index: Int, name: String) = BoosterMenuItem(index, name, emptyList())

	private val cookieMenu = listOf(button(32, "Toggle Potion Effects"), button(48, "Go Back"))
	private val pageOne = listOf(effect(10, "Speed", enabled = true), button(48, "Go Back"), button(50, "Toggle All Effects"), button(53, "Next Page"))

	private fun pageTwo(jumpBoost: Boolean, rabbit: Boolean) = listOf(
		effect(10, "Jump Boost", jumpBoost),
		effect(22, "Rabbit", rabbit, description = "Grants Jump Boost and an increase"),
		button(45, "Previous Page"),
		button(49, "Close"),
	)

	@Test
	fun `the cookie menu opens Toggle Potion Effects`() {
		assertEquals(BoosterMenuStep.Click(32, null), HideonleafJumpBoostOff.menuStep("Booster Cookie", cookieMenu, emptySet()))
	}

	@Test
	fun `a cookie menu without its content waits`() {
		assertEquals(BoosterMenuStep.Wait, HideonleafJumpBoostOff.menuStep("Booster Cookie", emptyList(), emptySet()))
	}

	@Test
	fun `page one without the jump effects turns the page and leaves other effects alone`() {
		assertEquals(BoosterMenuStep.Click(53, null), HideonleafJumpBoostOff.menuStep("(1/2) Toggle Potion Effects", pageOne, emptySet()))
	}

	@Test
	fun `page two switches off Jump Boost, then Rabbit, then is done`() {
		val title = "(2/2) Toggle Potion Effects"
		assertEquals(BoosterMenuStep.Click(10, "Jump Boost"), HideonleafJumpBoostOff.menuStep(title, pageTwo(jumpBoost = true, rabbit = true), emptySet()))
		assertEquals(BoosterMenuStep.Click(22, "Rabbit"), HideonleafJumpBoostOff.menuStep(title, pageTwo(jumpBoost = false, rabbit = true), setOf("Jump Boost")))
		assertEquals(BoosterMenuStep.Done, HideonleafJumpBoostOff.menuStep(title, pageTwo(jumpBoost = false, rabbit = false), setOf("Jump Boost", "Rabbit")))
	}

	@Test
	fun `a clicked toggle that still shows enabled is never clicked again`() {
		assertEquals(BoosterMenuStep.Wait, HideonleafJumpBoostOff.menuStep("(2/2) Toggle Potion Effects", pageTwo(jumpBoost = true, rabbit = false), setOf("Jump Boost")))
	}

	@Test
	fun `an unknown menu waits`() {
		assertEquals(BoosterMenuStep.Wait, HideonleafJumpBoostOff.menuStep("SkyBlock Menu", pageTwo(jumpBoost = true, rabbit = true), emptySet()))
	}
}
