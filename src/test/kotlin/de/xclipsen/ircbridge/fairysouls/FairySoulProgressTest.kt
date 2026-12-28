package de.xclipsen.ircbridge.fairysouls

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.BridgeConfigManager
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.adoptRuntimeProgress
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The found souls in the config: one account's file, per SkyBlock profile, and never lost. */
class FairySoulProgressTest {
	@TempDir
	lateinit var configDir: Path

	private val account = UUID.fromString("0f8d2c3e-6a1b-4c5d-9e7f-102132435465")
	private val other = UUID.fromString("0f8d2c3e-6a1b-4c5d-9e7f-000000000000")
	private val pear = "11111111-2222-4333-8444-555555555555"
	private val soul = "hub_92_84_36"
	private val dir get() = configDir.resolve("Xclipsen")
	private val accountFile get() = dir.resolve("players").resolve("$account.json")

	private fun manager() = BridgeConfigManager(LoggerFactory.getLogger("fairy-soul-progress-test"), configDir)

	private fun progress(vararg souls: String) = mutableMapOf(
		pear to FairySoulProfile().also {
			for (id in souls) it.found[id] = FoundSoul(SoulEvidence.CLICK, 1_000)
			it.counts[IslandType.HUB.name] = SoulCount(80, 81, 900).also { count -> count.stale = true }
			it.imported += SoulImport.Source.SKYHANNI.id
		},
	)

	private fun json(path: Path): JsonObject = JsonParser.parseString(Files.readString(path)).asJsonObject

	private fun known(config: BridgeConfig): Set<String> = config.fairySoulProgress[pear]?.found?.keys.orEmpty()

	/** Files as after some days of playing, with [soul] found. */
	private fun played() {
		val manager = manager()
		manager.load(account).also { it.fairySoulProgress = progress(soul) }.let(manager::save)
		// The next start makes the day's backup.
		manager().load(account)
	}

	@Test
	fun `they are kept in the account's file only`() {
		played()
		assertTrue(json(accountFile).has("fairySoulProgress"))
		assertFalse(json(dir.resolve("config.json")).has("fairySoulProgress"))
		val loaded = assertNotNull(manager().load(account).fairySoulProgress[pear])
		assertEquals(SoulEvidence.CLICK, assertNotNull(loaded.found[soul]).by)
		assertEquals(1_000, loaded.found.getValue(soul).foundSince)
		assertEquals(listOf(80, 81), loaded.counts.getValue("HUB").let { listOf(it.found, it.total) })
		assertTrue(loaded.counts.getValue("HUB").stale)
		assertEquals(setOf("skyhanni"), loaded.imported)
		assertTrue(manager().load(other).fairySoulProgress.isEmpty(), "another account")
	}

	@Test
	fun `a background save changes nothing else`() {
		played()
		val before = json(accountFile)
		manager().saveFairySoulProgress(account, progress(soul, "hub_-262_102_67"))
		val after = json(accountFile)
		assertEquals(2, after["fairySoulProgress"].asJsonObject[pear].asJsonObject["found"].asJsonObject.size())
		before.remove("fairySoulProgress")
		after.remove("fairySoulProgress")
		assertEquals(before, after)
	}

	@Test
	fun `a copy is a copy`() {
		val config = BridgeConfig().also { it.fairySoulProgress = progress(soul) }
		val copy = config.copy()
		copy.fairySoulProgress.getValue(pear).found.clear()
		copy.fairySoulProgress.getValue(pear).counts.getValue("HUB").found = 0
		copy.fairySoulProgress.getValue(pear).imported.clear()
		assertEquals(setOf(soul), known(config))
		assertEquals(80, config.fairySoulProgress.getValue(pear).counts.getValue("HUB").found)
		assertEquals(1, config.fairySoulProgress.getValue(pear).imported.size)
	}

	@Test
	fun `a screen that opened before a find does not take it back`() {
		val live = BridgeConfig()
		val working = live.copy()
		live.fairySoulProgress = progress(soul)
		live.travelWarpsLocked["hub"] = 5
		adoptRuntimeProgress(working, live)
		assertEquals(setOf(soul), known(working))
		assertEquals(mapOf("hub" to 5L), working.travelWarpsLocked.toMap())
		live.fairySoulProgress.getValue(pear).found.clear()
		assertEquals(setOf(soul), known(working), "not the same object")
	}

	@Test
	fun `an unreadable account file gets them back from the newest backup`() {
		played()
		val daily = Files.list(dir.resolve("backups").resolve("daily")).use { files -> files.toList() }.single { "player-$account" in it.fileName.toString() }
		assertTrue(json(daily).has("fairySoulProgress"))
		// An older copy of another kind, with fewer souls.
		val older = dir.resolve("backups").resolve("pre-something").resolve("players").resolve("$account.json")
		Files.createDirectories(older.parent)
		Files.writeString(older, """{"fairySoulProgress": {"$pear": {"found": {"hub_1_2_3": {"by": "CLICK", "foundSince": 1}}}}}""")
		Files.setLastModifiedTime(older, FileTime.fromMillis(1_000))
		for (broken in listOf("{\"visitorSpokenTo\": [", "", "[]")) {
			Files.writeString(accountFile, broken)
			assertEquals(setOf(soul), known(manager().load(account)), "'$broken'")
		}
		// A find after such a start is written although the file is still broken.
		Files.writeString(accountFile, "{\"visitorSpokenTo\": [")
		val manager = manager()
		manager.load(account)
		manager.saveFairySoulProgress(account, progress(soul, "hub_-262_102_67"))
		assertEquals(2, known(manager().load(account)).size)

		Files.writeString(accountFile, "{")
		Files.writeString(daily, "{")
		assertEquals(setOf("hub_1_2_3"), known(manager().load(account)), "the next one that can be read")
	}

	@Test
	fun `unreadable settings do not cost the souls`() {
		played()
		Files.writeString(dir.resolve("config.json"), "{\"schemaVersion\": 2, ")
		assertEquals(setOf(soul), known(manager().load(account)))
	}

	@Test
	fun `without any backup it starts empty`() {
		Files.createDirectories(accountFile.parent)
		Files.writeString(dir.resolve("config.json"), "{\"schemaVersion\": 2}")
		Files.writeString(accountFile, "{")
		assertTrue(manager().load(account).fairySoulProgress.isEmpty())
	}

	@Test
	fun `what cannot be is dropped and unknown souls stay`() {
		Files.createDirectories(accountFile.parent)
		Files.writeString(dir.resolve("config.json"), "{\"schemaVersion\": 2}")
		Files.writeString(
			accountFile,
			"""{"fairySoulProgress": {
				"pear": {"found": {"$soul": {"by": "CLICK", "foundSince": 1}}},
				"$account": null,
				"$other": {"found": null, "counts": null, "imported": null},
				"$pear": {
					"found": {"hub_9_9_9": {"by": "CLICK", "foundSince": -5}, "$soul": {"by": "MAGIC"}, "Hub 1": {"by": "CLICK"}, "hub_1_1_1": null},
					"counts": {"HUB": {"found": 82, "total": 81, "at": 1}, "THE_PARK": {"found": 1, "total": 12, "at": 1}, "NARNIA": {"found": 1, "total": 2}, "WINTER": null},
					"imported": ["skyhanni", "elsewhere", null]
				}
			}}""",
		)
		val loaded = manager().load(account).fairySoulProgress
		assertEquals(setOf(other.toString(), pear), loaded.keys)
		assertTrue(loaded.getValue(other.toString()).found.isEmpty())
		val profile = loaded.getValue(pear)
		assertEquals(mapOf("hub_9_9_9" to SoulEvidence.CLICK, soul to SoulEvidence.IMPORT), profile.found.mapValues { it.value.by })
		assertEquals(0, profile.found.getValue("hub_9_9_9").foundSince)
		assertEquals(setOf("THE_PARK"), profile.counts.keys)
		assertEquals(setOf("skyhanni"), profile.imported)
	}

	private companion object {
		init {
			// Loading a config checks its sound ids.
			SharedConstants.tryDetectVersion()
			Bootstrap.bootStrap()
		}
	}
}
