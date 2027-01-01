package de.xclipsen.ircbridge

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class PlayerSyncTest {
	@BeforeEach
	fun startRegistries() {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private val settings = SettingsSnapshot.Kind.SETTINGS
	private val account = SettingsSnapshot.Kind.ACCOUNT

	private fun json(text: String): JsonObject = JsonParser.parseString(text).asJsonObject

	@Test
	fun `a backup holds no address, token or name of another player`() {
		val config = BridgeConfig().also {
			it.backendAuthToken = "secret"
			it.mineshaftAutoWarpInviteNames = "Steve"
			it.minigameProgress.recentOpponents += "Alex"
			it.linkedDiscordDisplayName = "someone"
		}
		val source = Gson().toJsonTree(config).asJsonObject
		val kept = SettingsSnapshot.of(settings, source)
		val progress = SettingsSnapshot.of(account, source)
		for (value in listOf("secret", "Steve", "Alex", "someone")) assertFalse(value in "$kept$progress", value)
		assertTrue(kept.has("waypointGroups") && kept.has("espRules") && !kept.has("dailiesProgress"))
		assertTrue(progress.has("dailiesProgress") && !progress.has("waypointGroups"))
		// What the backend refuses by name (`forbidden_field`).
		val refused = Regex("(token|password|credentials?|apikey|baseurl|webhookurl|secret)$", RegexOption.IGNORE_CASE)
		assertEquals(emptyList<String>(), (names(kept) + names(progress)).filter(refused::containsMatchIn))
	}

	private fun names(value: JsonElement): List<String> = when (value) {
		is JsonObject -> value.entrySet().flatMap { listOf(it.key) + names(it.value) }
		is JsonArray -> value.flatMap(::names)
		else -> emptyList()
	}

	@Test
	fun `the hash looks at the values, not at the text`() {
		val one = SettingsSnapshot.hash(json("""{"a":1.0,"b":{"x":[1,2],"y":"1"}}"""))
		assertEquals(one, SettingsSnapshot.hash(json("""{ "b": {"y":"1","x":[1,2.0]}, "a": 1 }""")))
		assertNotEquals(one, SettingsSnapshot.hash(json("""{"a":1,"b":{"x":[2,1],"y":"1"}}""")))
		assertNotEquals(one, SettingsSnapshot.hash(json("""{"a":1,"b":{"x":[1,2],"y":1}}""")))
		assertTrue(Regex("[0-9a-f]{64}").matches(one))
	}

	@Test
	fun `a restore takes the values of the backup and keeps the rest`() {
		val current = json("""{"schemaVersion":2,"backendAuthToken":"mine","uiAccentColor":"#111111","waypointGroups":[1,2,3],"own":true}""")
		val data = json("""{"schemaVersion":1,"backendAuthToken":"theirs","uiAccentColor":"#222222","waypointGroups":[1]}""")
		assertEquals(
			json("""{"schemaVersion":2,"backendAuthToken":"mine","uiAccentColor":"#222222","waypointGroups":[1],"own":true}"""),
			SettingsSnapshot.restore(settings, current, data),
		)
		assertEquals("Changes: waypoint groups 3 now, 1 in the backup · 1 other value", SettingsSnapshot.changes(current, SettingsSnapshot.of(settings, data)))
		assertEquals("It is the same as what you have now.", SettingsSnapshot.changes(current, json("""{"own":true}""")))
		val games = SettingsSnapshot.restore(account, json("""{"minigameProgress":{"recentOpponents":["Alex"],"wins":1}}"""), json("""{"minigameProgress":{"recentOpponents":["Steve"],"wins":5}}"""))
		assertEquals(json("""{"minigameProgress":{"recentOpponents":["Alex"],"wins":5}}"""), games)
	}

	@Test
	fun `the next start takes a laid down backup over, once, and keeps the files as they were`(@TempDir folder: Path) {
		val id = UUID.randomUUID()
		val manager = BridgeConfigManager(LoggerFactory.getLogger("test"), folder)
		val config = manager.load(id)
		config.uiAccentColor = "#112233"
		config.backendAuthToken = "mine"
		manager.save(config)
		val backup = checkNotNull(manager.snapshot(settings, id))
		config.uiAccentColor = "#445566"
		manager.save(config)
		manager.stageRestore(settings, id, backup)
		assertEquals("#445566", JsonParser.parseString(Files.readString(manager.sharedPath())).asJsonObject.get("uiAccentColor").asString)

		val restored = BridgeConfigManager(LoggerFactory.getLogger("test"), folder).load(id)
		assertEquals("#112233", restored.uiAccentColor)
		assertEquals("mine", restored.backendAuthToken)
		assertFalse(Files.exists(manager.stagedRestore(settings, id)))
		val kept = Files.list(folder.resolve("Xclipsen").resolve("backups")).use { files -> files.filter { it.fileName.toString().startsWith("pre-restore") }.toList() }
		assertEquals("#445566", JsonParser.parseString(Files.readString(kept.single().resolve("config.json"))).asJsonObject.get("uiAccentColor").asString)
	}

	@Test
	fun `a run sends what was measured and nothing else`() {
		val kills = MacroRun().also {
			it.id = "0123456789"
			it.macro = "mobkilling"
			it.startedAt = 10L
			it.endedAt = 5L
			it.stopReason = "x".repeat(500)
			it.modVersion = "1.5.0-dev (local)"
			it.count = 12L
			it.unit = "kill"
			it.profit = -3.5
		}
		val run = SyncJson.runs(listOf(kills, MacroRun(), MacroRun().also { it.count = 9L; it.unit = "commission" })).getAsJsonArray("runs")
		val first = run[0].asJsonObject
		assertEquals(12L, first.get("kills").asLong)
		assertEquals(-3.5, first.get("profit").asDouble)
		assertEquals(10L, first.get("endedAt").asLong)
		assertEquals(200, first.get("stopReason").asString.length)
		assertEquals("1.5.0-devlocal", first.get("modVersion").asString)
		assertNull(first.get("items"))
		for (field in listOf("kills", "profit", "items")) assertNull(run[1].asJsonObject.get(field), field)
		assertEquals(json("""{"commission":9}"""), run[2].asJsonObject.get("items"))
	}

	@Test
	fun `the list of backups skips kinds this version does not know`() {
		val versions = SyncJson.versions(
			"""{"versions":[{"id":"b","kind":"account","createdAt":2,"modVersion":"1.5.0"},{"id":"x","kind":"new","createdAt":1,"modVersion":"2"}]}""",
		)
		assertEquals(listOf("b" to account), versions.map { it.id to it.kind })
	}
}
