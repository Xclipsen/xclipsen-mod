package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoMinerOptionsTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	@Test
	fun `custom block ids are namespaced, lower case, unique and well-formed`() {
		assertEquals(
			listOf("minecraft:polished_diorite", "minecraft:clay", "xclipsen:test_block"),
			AutoMinerOptions.parseBlockIds(" Polished_Diorite, clay;minecraft:clay  xclipsen:test_block, bad!id, :nope"),
		)
		assertEquals(emptyList(), AutoMinerOptions.parseBlockIds(null))
		val many = (1..100).joinToString(",") { "block_$it" }
		assertEquals(AutoMinerOptions.MAX_BLOCK_IDS, AutoMinerOptions.parseBlockIds(many).size)
		assertEquals("minecraft:clay, minecraft:stone", AutoMinerOptions.normalizeBlockIds("clay stone"))
	}

	@Test
	fun `modes and wished shafts fall back to their defaults`() {
		assertEquals(AutoMinerOptions.MODE_FASTEST, AutoMinerOptions.normalizeMode(" Fastest "))
		assertEquals(AutoMinerOptions.MODE_BEST, AutoMinerOptions.normalizeMode("quickest"))
		assertEquals(AutoMinerOptions.MODE_BEST, AutoMinerOptions.normalizeMode(null))
		assertEquals("titanium", AutoMinerOptions.normalizeWishedShaft("Titanium"))
		assertEquals("", AutoMinerOptions.normalizeWishedShaft("gold"))
		assertEquals("None", AutoMinerOptions.shaftLabel(""))
		assertTrue(AutoMinerOptions.SHAFT_CHOICES.first().isEmpty())
	}

	@Test
	fun `chat words are split on commas`() {
		assertEquals(listOf("Macro", "are you a bot"), AutoMinerOptions.parseChatWords(" Macro , are you a bot,, "))
	}

	@Test
	fun `normalize brings stored settings into range`() {
		val config = BridgeConfig().apply {
			autoMinerMode = "FASTEST"
			autoMinerTargets = mutableListOf("titanium", "nonsense", "mithril", "titanium")
			autoMinerIdleTimeoutSeconds = 5
			autoMinerLookSpeedPercent = 400
			autoMinerFailsafePlayerRadius = 0
			autoMinerPortalAlertSoundVolume = Float.NaN
		}
		AutoMinerOptions.normalize(config)
		assertEquals(AutoMinerOptions.MODE_FASTEST, config.autoMinerMode)
		assertEquals(listOf("mithril", "titanium"), config.autoMinerTargets)
		assertEquals(AutoMinerOptions.MIN_IDLE_TIMEOUT_SECONDS, config.autoMinerIdleTimeoutSeconds)
		assertEquals(AutoMinerOptions.MAX_LOOK_SPEED_PERCENT, config.autoMinerLookSpeedPercent)
		assertEquals(AutoMinerOptions.MIN_PLAYER_RADIUS, config.autoMinerFailsafePlayerRadius)
		assertEquals(AutoMinerOptions.DEFAULT_PORTAL_SOUND_VOLUME, config.autoMinerPortalAlertSoundVolume)
	}

	@Test
	fun `apply maps the module settings onto the runtime options`() {
		val config = BridgeConfig().apply {
			autoMinerFailsafePlayerNearby = false
			autoMinerTargets = mutableListOf("ruby", "mithril")
			autoMinerWishedShaft = ""
		}
		AutoMinerOptions.apply(config)
		assertEquals(0.0, AutoMinerOptions.engine.playerRadius)
		assertEquals(setOf("mithril", HypixelOres.GEMSTONE_PREFIX + "red"), AutoMinerOptions.families)
		assertEquals(null, AutoMinerOptions.wishedShaft)
		AutoMinerOptions.apply(BridgeConfig())
	}
}

class AutoMinerTargetsTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	@Test
	fun `stored keys keep the order of the choices and drop unknown ones`() {
		assertEquals(listOf("mithril", "titanium", "ruby"), AutoMinerTargets.normalize(listOf("Ruby", "titanium", "x", "mithril", "ruby")))
		assertEquals(emptyList(), AutoMinerTargets.normalize(null))
		assertEquals(AutoMinerTargets.DEFAULT_KEYS, AutoMinerTargets.normalize(BridgeConfig().autoMinerTargets))
	}

	@Test
	fun `a choice stands for its families`() {
		assertTrue("pure_iron" in AutoMinerTargets.families(listOf("pure_ores")))
		assertTrue("coal" in AutoMinerTargets.families(listOf("ores")))
		assertEquals("Ruby", AutoMinerTargets.label("ruby"))
	}

	@Test
	fun `gemstones are targets only in the Crystal Hollows and the Glacite area`() {
		val families = AutoMinerTargets.families(listOf("mithril", "ruby"))
		val ruby = HypixelOres.GEMSTONE_PREFIX + "red"
		assertFalse(ruby in AutoMinerTargets.usable(families, IslandType.DWARVEN_MINES, glacite = false))
		assertTrue("mithril" in AutoMinerTargets.usable(families, IslandType.DWARVEN_MINES, glacite = false))
		assertTrue(ruby in AutoMinerTargets.usable(families, IslandType.DWARVEN_MINES, glacite = true))
		assertTrue(ruby in AutoMinerTargets.usable(families, IslandType.CRYSTAL_HOLLOWS, glacite = false))
	}
}
