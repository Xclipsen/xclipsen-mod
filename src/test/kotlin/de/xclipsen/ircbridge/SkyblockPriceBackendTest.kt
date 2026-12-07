package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals

class SkyblockPriceBackendTest {
	@Test
	fun `production mode asks only the production backend`() {
		val config = BridgeConfig().apply { devModeEnabled = false }
		assertEquals(listOf(BridgeConfigManager.MOD_BACKEND_BASE_URL), skyblockPriceBackendBaseUrls(config))
	}

	@Test
	fun `developer mode asks the local backend first and falls back to production`() {
		val config = BridgeConfig().apply {
			devModeEnabled = true
			devBackendBaseUrl = "http://127.0.0.1:8765"
		}
		assertEquals(
			listOf("http://127.0.0.1:8765", BridgeConfigManager.MOD_BACKEND_BASE_URL),
			skyblockPriceBackendBaseUrls(config),
		)
	}

	@Test
	fun `developer mode without a local backend asks production once`() {
		val blank = BridgeConfig().apply {
			devModeEnabled = true
			devBackendBaseUrl = ""
		}
		assertEquals(listOf(BridgeConfigManager.MOD_BACKEND_BASE_URL), skyblockPriceBackendBaseUrls(blank))

		val production = BridgeConfig().apply {
			devModeEnabled = true
			devBackendBaseUrl = BridgeConfigManager.MOD_BACKEND_BASE_URL
		}
		assertEquals(listOf(BridgeConfigManager.MOD_BACKEND_BASE_URL), skyblockPriceBackendBaseUrls(production))
	}
}
