package de.xclipsen.ircbridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class LoaderStateTest {
	@Test
	fun `the channel the loader downloaded from is read`() {
		assertEquals(LoaderBridge.Channel.PRIVAT, LoaderState.channel("""{"minecraft":"26.3","version":"1.5.0-dev.1","channel":"privat"}"""))
		assertEquals(LoaderBridge.Channel.DEV, LoaderState.channel("""{"channel":"dev"}"""))
	}

	@Test
	fun `a missing, unknown or broken state is no channel`() {
		for (json in listOf(null, "", "{}", """{"channel":null}""", """{"channel":"secret"}""", """{"channel":["privat"]}""", "[]", "{broken")) {
			assertNull(LoaderState.channel(json), "$json")
		}
	}
}
