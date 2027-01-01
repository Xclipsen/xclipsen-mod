package de.xclipsen.ircbridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class UiAccentTest {
	@Test
	fun `bright accents carry dark texts and dark accents white ones`() {
		assertEquals(0xFFFFFFFF.toInt(), XclipsenAccentPalette.of(0x8B5CF6).onAccent)
		assertEquals(0xFFFFFFFF.toInt(), XclipsenAccentPalette.of(0x202020).onAccent)
		assertNotEquals(0xFFFFFFFF.toInt(), XclipsenAccentPalette.of(XclipsenUiTokens.DEFAULT_ACCENT_RGB).onAccent)
		assertNotEquals(0xFFFFFFFF.toInt(), XclipsenAccentPalette.of(0xFFFFFF).onAccent)
	}

	@Test
	fun `a config from before the glass menu drops only the former default accent, once`() {
		fun accentAfter(accent: String, version: Int): String {
			val config = BridgeConfig()
			config.uiAccentColor = accent
			config.uiStyleVersion = version
			migrateAccent(config)
			assertEquals(1, config.uiStyleVersion)
			return config.uiAccentColor
		}
		assertEquals(XclipsenUiTokens.DEFAULT_ACCENT_HEX, accentAfter(XclipsenUiTokens.FORMER_ACCENT_HEX, 0))
		assertEquals("#FF0000", accentAfter("#FF0000", 0))
		assertEquals(XclipsenUiTokens.FORMER_ACCENT_HEX, accentAfter(XclipsenUiTokens.FORMER_ACCENT_HEX, 1))
	}
}
