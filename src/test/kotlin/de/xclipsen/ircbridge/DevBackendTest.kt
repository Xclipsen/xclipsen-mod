package de.xclipsen.ircbridge

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DevBackendTest {
	init {
		// Loading and normalizing a config checks sound ids against the game's registries.
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val testServer = BridgeConfigManager.DEFAULT_DEV_BACKEND_BASE_URL
	private val production = BridgeConfigManager.MOD_BACKEND_BASE_URL

	private fun settings(json: String): JsonObject = JsonParser.parseString(json).asJsonObject

	@Test
	fun `developer mode defaults to the test server`() {
		assertEquals("https://api.test.xclipsen.de", testServer)
		assertEquals(testServer, BridgeConfig().devBackendBaseUrl)
		assertEquals(testServer, BridgeConfig().copy().devBackendBaseUrl)
	}

	@Test
	fun `the old local default moves to the test server`() {
		for (old in listOf("http://127.0.0.1:8765", "http://localhost:8765", " HTTP://LOCALHOST:8765/ ")) {
			assertEquals(testServer, devBackendBaseUrlFromLegacy(settings("""{"schemaVersion": 2, "devBackendBaseUrl": "$old"}""")), old)
		}
	}

	@Test
	fun `a custom dev backend stays`() {
		for (custom in listOf("http://127.0.0.1:9000", "http://localhost:8766", "https://dev.example.org", testServer)) {
			assertNull(devBackendBaseUrlFromLegacy(settings("""{"schemaVersion": 2, "devBackendBaseUrl": "$custom"}""")), custom)
		}
	}

	@Test
	fun `settings saved under the test server default keep a local backend set by hand`() {
		val saved = settings(
			"""{"schemaVersion": 2, "devBackendDefault": "$testServer", "devBackendBaseUrl": "http://127.0.0.1:8765"}""",
		)
		assertNull(devBackendBaseUrlFromLegacy(saved))
	}

	@Test
	fun `settings without a dev backend or with a broken one are left to the defaults`() {
		assertNull(devBackendBaseUrlFromLegacy(settings("""{"schemaVersion": 2}""")))
		assertNull(devBackendBaseUrlFromLegacy(settings("""{"devBackendBaseUrl": {"url": "http://127.0.0.1:8765"}}""")))
	}

	@Test
	fun `loading an older config moves the old default once and marks the file`(@TempDir configDir: Path) {
		val dir = configDir.resolve("Xclipsen")
		val profile = UUID.fromString("0f8d2c3e-6a1b-4c5d-9e7f-102132435465")
		val playerFile = dir.resolve("players").resolve("$profile.json")
		Files.createDirectories(playerFile.parent)
		Files.writeString(
			dir.resolve("config.json"),
			"""{"schemaVersion": 2, "hideonleafMacroEnabled": false, "devModeEnabled": true, "devBackendBaseUrl": "http://127.0.0.1:8765"}""",
		)
		Files.writeString(playerFile, """{"schemaVersion": 2}""")
		val manager = BridgeConfigManager(LoggerFactory.getLogger("dev-backend-test"), configDir)

		val loaded = manager.load(profile)
		assertEquals(testServer, loaded.devBackendBaseUrl)
		assertTrue(loaded.devModeEnabled)
		val written = settings(Files.readString(dir.resolve("config.json")))
		assertEquals(testServer, written.get("devBackendBaseUrl").asString)
		assertEquals(testServer, written.get("devBackendDefault").asString)

		// A local backend set by hand after that is kept on the next load.
		written.addProperty("devBackendBaseUrl", "http://127.0.0.1:8765")
		Files.writeString(dir.resolve("config.json"), written.toString())
		assertEquals("http://127.0.0.1:8765", manager.load(profile).devBackendBaseUrl)
	}

	@Test
	fun `a blank or broken dev backend normalizes to the test server`(@TempDir configDir: Path) {
		val manager = BridgeConfigManager(LoggerFactory.getLogger("dev-backend-test"), configDir)
		assertEquals(testServer, manager.normalize(BridgeConfig().apply { devBackendBaseUrl = "" }).devBackendBaseUrl)
		assertEquals(testServer, manager.normalize(BridgeConfig().apply { devBackendBaseUrl = "ftp://example.org" }).devBackendBaseUrl)
		assertEquals("http://127.0.0.1:9000", manager.normalize(BridgeConfig().apply { devBackendBaseUrl = "http://127.0.0.1:9000/" }).devBackendBaseUrl)
	}

	@Test
	fun `the status names production, the test server or a custom dev backend`() {
		assertEquals(
			"Developer mode off: mod backend = production ($production).",
			devModeStatusMessage(BridgeConfig().apply { devModeEnabled = false }),
		)
		assertEquals(
			"Developer mode on: mod backend = test server ($testServer). Logins, trackers and debug uploads go there; " +
				"/xclipsen dev off returns to production.",
			devModeStatusMessage(BridgeConfig().apply { devModeEnabled = true }),
		)
		val custom = BridgeConfig().apply {
			devModeEnabled = true
			devBackendBaseUrl = "http://127.0.0.1:9000"
		}
		assertTrue(devModeStatusMessage(custom).startsWith("Developer mode on: mod backend = custom dev backend (http://127.0.0.1:9000)."))
		val blank = BridgeConfig().apply {
			devModeEnabled = true
			devBackendBaseUrl = ""
		}
		assertEquals("custom dev backend (not set)", modBackendDescription(blank))
	}

	@Test
	fun `sign-in failures name developer mode and its backend only while it is on`() {
		assertNull(devModeLoginNote(BridgeConfig().apply { devModeEnabled = false }))
		assertEquals(
			"Developer mode is on: mod backend = test server ($testServer). /xclipsen dev off returns to production.",
			devModeLoginNote(BridgeConfig().apply { devModeEnabled = true }),
		)
	}
}
