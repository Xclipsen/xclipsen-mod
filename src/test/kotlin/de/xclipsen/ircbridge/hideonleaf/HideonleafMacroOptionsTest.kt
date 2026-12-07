package de.xclipsen.ircbridge.hideonleaf

import kotlin.test.Test
import kotlin.test.assertEquals

class HideonleafMacroOptionsTest {
	@Test
	fun `variation percent becomes the 0 to 1 amount the macro uses`() {
		assertEquals(0f, HideonleafMacroOptions.variationFromPercent(0))
		assertEquals(HideonleafMacroOptions.DEFAULT_VARIATION, HideonleafMacroOptions.variationFromPercent(50))
		assertEquals(1f, HideonleafMacroOptions.variationFromPercent(100))
	}

	@Test
	fun `variation outside the slider range is clamped`() {
		assertEquals(0f, HideonleafMacroOptions.variationFromPercent(-20))
		assertEquals(1f, HideonleafMacroOptions.variationFromPercent(250))
	}

	@Test
	fun `look speed percent becomes a turn speed factor between half and one and a half`() {
		assertEquals(0.5f, HideonleafMacroOptions.lookSpeedFromPercent(50))
		assertEquals(HideonleafMacroOptions.DEFAULT_LOOK_SPEED, HideonleafMacroOptions.lookSpeedFromPercent(100))
		assertEquals(1.5f, HideonleafMacroOptions.lookSpeedFromPercent(150))
	}

	@Test
	fun `look speed outside the slider range is clamped`() {
		assertEquals(0.5f, HideonleafMacroOptions.lookSpeedFromPercent(0))
		assertEquals(1.5f, HideonleafMacroOptions.lookSpeedFromPercent(400))
	}
}
