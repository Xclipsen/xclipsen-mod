package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.BridgeConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Rows only sub-screen forms have: paragraphs and action chips. */
class FormRowsTest {
	private val config = BridgeConfig()

	@Test
	fun `a paragraph wraps to its column and grows with its text`() {
		var text: String? = "one two three\nfour"
		val form = settingsForm { group { paragraph { text } } }
		// Without a font a letter is 6 pixels wide.
		val narrow = SettingsLayout.build(form, 60, config).rows.single()
		assertEquals(listOf("one two", "three", "four"), (narrow.setting as ParagraphSetting).lines)
		val narrowHeight = narrow.height
		val wide = SettingsLayout.build(form, 190, config).rows.single()
		assertEquals(listOf("one two three", "four"), (wide.setting as ParagraphSetting).lines)
		assertTrue(narrowHeight > wide.height)

		val before = SettingsLayout.visibilityStamp(form, config)
		text = "one"
		assertNotEquals(before, SettingsLayout.visibilityStamp(form, config))
		text = null
		assertTrue(SettingsLayout.build(form, 190, config).rows.isEmpty())
	}

	@Test
	fun `action chips come and go with their condition`() {
		var shown = false
		var pressed = 0
		val form = settingsForm {
			group { actions(ChipAction({ "Play" }) { pressed++ }, ChipAction({ "Remove" }, danger = true, isVisible = { shown }) { pressed += 10 }) }
		}
		val row = form.settings.single() as ActionChipsSetting
		fun labels(): List<String> {
			SettingsLayout.build(form, 190, config)
			return row.chips.map { it.label }
		}
		assertEquals(listOf("Play"), labels())
		val before = SettingsLayout.visibilityStamp(form, config)
		shown = true
		assertNotEquals(before, SettingsLayout.visibilityStamp(form, config))
		assertEquals(listOf("Play", "Remove"), labels())
		row.chips.last().press(config)
		assertEquals(10, pressed)
	}
}
