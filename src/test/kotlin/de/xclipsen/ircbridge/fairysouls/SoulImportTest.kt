package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** With what SkyHanni and Skyblocker had written down for one profile by December 2026. */
class SoulImportTest {
	private val account = UUID.fromString("0f8d2c3e-6a1b-4c5d-9e7f-102132435465")
	private val profileId = "11111111-2222-4333-8444-555555555555"
	private val hub = FairySouls.on(IslandType.HUB)

	private fun places(list: String) = list.trim().split(Regex("\\s+")).map { checkNotNull(SoulImport.place(it)) }

	@Test
	fun `both lists of the Hub say the same`() {
		for (list in listOf(SKYHANNI_HUB, SKYBLOCKER_HUB)) {
			val places = places(list)
			assertEquals(80, places.size)
			val found = SoulImport.match(places, hub)
			assertEquals(68, found.size)
			assertEquals(MISSING, (hub - found.toSet()).map { it.id }.toSet())
		}
		val gone = places(GONE)
		assertEquals(12, gone.size)
		assertTrue(SoulImport.match(gone, hub).isEmpty())
	}

	@Test
	fun `the Dwarven Mines are complete to the last one written down`() {
		val places = places(SKYHANNI_DWARVEN)
		assertEquals(places.size, SoulImport.match(places, FairySouls.on(IslandType.DWARVEN_MINES)).size)
	}

	@Test
	fun `two places next to each other are two souls`() {
		val found = SoulImport.match(places("36:67:-36 39:67:-36"), hub).map { it.id }.toSet()
		assertEquals(setOf("hub_36_66_-35", "hub_38_67_-36"), found)
		// The same place twice is not the neighbour too.
		assertEquals(1, SoulImport.match(places("-262,102,67 -262,102,67"), hub).size)
	}

	private fun write(source: SoulImport.Source, configDir: Path, text: String) {
		val path = source.path(configDir)
		Files.createDirectories(path.parent)
		Files.writeString(path, text)
	}

	private fun read(source: SoulImport.Source, configDir: Path, name: String? = "pear") = SoulImport.read(source, configDir, account, profileId, name)

	@Test
	fun `SkyHanni's list hangs on the account and the profile's name`(@TempDir configDir: Path) {
		val skyHanni = SoulImport.Source.SKYHANNI
		assertEquals(configDir.resolve("skyhanni").resolve("config.json"), skyHanni.path(configDir))
		assertNull(read(skyHanni, configDir), "no file")
		fun profile(found: String) = """{"other": [1, {"a": null}], "fairySouls": {"count": 3, "found": $found}}"""
		write(
			skyHanni, configDir,
			"""{"about": {}, "storage": {"players": {
				"99999999-6a1b-4c5d-9e7f-102132435465": {"profiles": {"pear": ${profile("""{"HUB": ["1:2:3"]}""")}}},
				"$account": {"gexp": 1, "profiles": {
					"kiwi": ${profile("""{"HUB": ["4:5:6"]}""")},
					"pear": ${profile("""{"HUB": ["-38:57:-11", "36.5:67:-36", "odd", 7, null, ["8"]], "THE_PARK": [], "NARNIA": ["1:1:1"], "WINTER": 5}""")}
				}}
			}}, "after": true}""",
		)
		val hub = Vec3(-38.0, 57.0, -11.0)
		assertEquals(mapOf(IslandType.HUB to listOf(hub, Vec3(36.5, 67.0, -36.0)), IslandType.THE_PARK to emptyList()), read(skyHanni, configDir))
		assertEquals(emptyMap(), read(skyHanni, configDir, "lemon"), "SkyHanni does not know the profile")
		assertNull(read(skyHanni, configDir, null))
	}

	@Test
	fun `Skyblocker's list hangs on the profile's id`(@TempDir configDir: Path) {
		val skyblocker = SoulImport.Source.SKYBLOCKER
		assertEquals(configDir.resolve("skyblocker").resolve("found_fairy_souls.json"), skyblocker.path(configDir))
		write(skyblocker, configDir, """{"other": {"hub": ["1,2,3"]}, "$profileId": {"hub": ["-262,102,67"], "nowhere": ["1,2,3"], "mining_1": ["1, 2, 3"]}}""")
		assertEquals(
			mapOf(IslandType.HUB to listOf(Vec3(-262.0, 102.0, 67.0)), IslandType.GOLD_MINES to listOf(Vec3(1.0, 2.0, 3.0))),
			read(skyblocker, configDir, null),
		)
		write(skyblocker, configDir, "{}")
		assertEquals(emptyMap(), read(skyblocker, configDir))
	}

	@Test
	fun `strange files are ignored`(@TempDir configDir: Path) {
		for (source in SoulImport.Source.entries) {
			for (text in listOf("{\"storage\": ", "not json", "", "{\"$profileId\": {\"hub\": [\"1,2,3\"")) {
				write(source, configDir, text)
				assertNull(read(source, configDir), "${source.id}: $text")
			}
			for (text in listOf("[]", "7", "{\"storage\": [], \"$profileId\": []}")) {
				write(source, configDir, text)
				assertEquals(emptyMap(), read(source, configDir), "${source.id}: $text")
			}
			Files.delete(source.path(configDir))
			Files.createDirectory(source.path(configDir))
			assertNull(read(source, configDir), "a folder")
		}
	}

	@Test
	fun `odd places are no places`() {
		assertEquals(Vec3(1.0, -2.0, 3.5), SoulImport.place("1:-2:3.5"))
		for (text in listOf("", "1:2", "1:2:3:4", "a:b:c", "NaN:1:2", "1:Infinity:2", "1".repeat(80) + ":2:3")) assertNull(SoulImport.place(text), text)
	}

	@Test
	fun `an import does not contradict the menu`() {
		val profile = FairySoulProfile()
		SoulLedger.found(profile, hub.first { it.id == "hub_-262_102_67" }, SoulEvidence.ALREADY_FOUND, 1)
		val both = mapOf(IslandType.HUB to places(SKYHANNI_HUB), IslandType.THE_RIFT to places("1,2,3"))
		assertEquals(67, SoulImport.take(profile, both, FairySouls::on, 5))
		assertEquals(0, SoulImport.take(profile, both, FairySouls::on, 6), "both lists the same: nothing new")
		assertEquals(68, profile.found.size)
		assertEquals(SoulEvidence.ALREADY_FOUND, assertNotNull(profile.found["hub_-262_102_67"]).by)

		// As in the game: 80 of 81 found, 68 of them known, and only one is really missing.
		SoulLedger.count(profile, hub, 80, 81, 10)
		SoulLedger.status(profile, hub).let {
			assertEquals(listOf(68, 0, 13, 1), listOf(it.found.size, it.missing.size, it.unsure.size, it.left))
			assertTrue(it.unsure.any { soul -> soul.id == "hub_92_84_36" })
		}
		// The game counts fewer than were imported (another profile's list): the import is in doubt, the click is not.
		SoulLedger.count(profile, hub, 20, 81, 20)
		SoulLedger.status(profile, hub).let {
			assertEquals(listOf("hub_-262_102_67"), it.found.map(FairySoul::id))
			assertEquals(listOf(0, 80, 61), listOf(it.missing.size, it.unsure.size, it.left))
		}
	}

	private companion object {
		/** The Hub souls neither mod had: found since, or still to be found. */
		val MISSING = setOf(
			"hub_-92_41_-114", "hub_12_65_130", "hub_54_86_-136", "hub_63_72_-54", "hub_76_84_59",
			"hub_89_91_-4", "hub_92_58_-38", "hub_92_84_36", "hub_127_81_-33", "hub_147_60_141",
			"hub_151_56_129", "hub_185_62_149", "hub_190_90_112",
		)
		const val SKYHANNI_HUB = """
			-38,57,-11 -34,87,-36 -64,78,-71 -116,74,-19 -106,85,-24 -188,81,-55 -164,80,93 -151,68,124 -133,73,131 -195,58,153 -246,77,148 -183,81,29 -209,100,68 -215,103,88 -250,75,126
			-191,104,108 -259,116,86 -262,103,66 -261,97,48 -232,85,85 -228,124,84 -262,58,117 -15,102,-76 -16,89,-53 -119,73,-163 -128,75,-186 -76,76,-151 -90,60,-137 7,65,-136 12,88,-65
			36,67,-36 39,67,-36 17,68,-3 71,59,6 80,66,27 97,75,-28 147,84,-66 136,74,-106 106,64,-62 68,73,-105 90,68,-152 62,81,-141 -11,73,-165 -2,81,-147 15,83,-127
			77,102,-88 82,98,-138 157,94,8 152,64,44 163,47,69 67,98,-60 104,68,110 122,68,152 147,70,174 169,61,130 82,64,197 48,78,93 41,107,102 47,115,96 44,121,87
			27,85,80 146,54,89 119,120,124 130,146,113 78,110,88 -48,118,129 9,104,64 -50,132,62 -57,116,58 -60,108,33 13,134,71 45,149,98 -22,156,69 -51,160,75 -38,194,66
			-24,166,66 9,180,52 -10,189,70 -3,193,60 -252,134,52
		"""
		const val SKYBLOCKER_HUB = """
			-106,85,-22 -11,73,-164 -116,73,-20 -117,73,-163 -127,75,-185 -133,74,133 -15,101,-76 -15,87,-52 -152,67,123 -166,79,93 -183,80,29 -188,79,-56 -191,102,109 -195,55,153 -207,100,66
			-21,156,69 -214,103,89 -22,167,66 -229,123,84 -233,86,84 -245,75,149 -248,74,125 -252,132,51 -259,114,85 -260,96,48 -261,56,115 -262,102,67 -3,193,62 -3,79,-147 -34,86,-35
			-38,194,65 -39,56,-11 -48,117,129 -50,132,62 -52,161,73 -56,115,58 -60,107,33 -64,77,-72 -77,74,-152 -9,188,70 -92,59,-138 10,178,52 103,67,110 106,64,-62 119,119,124
			12,134,72 12,87,-66 123,68,152 132,144,114 136,74,-105 145,69,173 145,84,-67 147,53,88 15,82,-127 153,64,45 158,92,8 162,46,69 169,60,129 18,68,-3 27,84,83
			36,66,-35 38,67,-36 41,106,101 44,121,88 45,117,94 45,148,98 49,77,93 61,80,-139 66,98,-60 70,73,-106 73,59,6 77,102,-88 78,109,87 8,64,-137 80,66,26
			82,61,196 82,97,-139 87,68,-154 9,104,64 98,76,-29
		"""
		/** The Hub souls that were removed or moved in December 2026. */
		const val GONE = "-90,60,-137 71,59,6 97,75,-28 147,84,-66 106,64,-62 68,73,-105 77,102,-88 157,94,8 152,64,44 163,47,69 169,61,130 146,54,89"
		const val SKYHANNI_DWARVEN = """
			34,104,87 133,104,106 22,127,183 -204,132,197 -115,143,151 -109,142,144 -194,124,-14 -140,220,-86 -21,209,-59 -8,232,-134 -52,205,49 155,191,123
		"""
	}
}
