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
			autoMinerIdleTimeoutSeconds = 5
			autoMinerLookSpeedPercent = 400
			autoMinerPortalAlertSoundVolume = Float.NaN
		}
		AutoMinerOptions.normalize(config)
		assertEquals(AutoMinerOptions.MODE_FASTEST, config.autoMinerMode)
		assertEquals(AutoMinerOptions.MIN_IDLE_TIMEOUT_SECONDS, config.autoMinerIdleTimeoutSeconds)
		assertEquals(AutoMinerOptions.MAX_LOOK_SPEED_PERCENT, config.autoMinerLookSpeedPercent)
		assertEquals(AutoMinerOptions.DEFAULT_PORTAL_SOUND_VOLUME, config.autoMinerPortalAlertSoundVolume)
	}

	@Test
	fun `apply maps the module settings onto the runtime options`() {
		val config = BridgeConfig().apply {
			autoMinerFailsafeRotation = false
			autoMinerWishedShaft = ""
		}
		AutoMinerOptions.apply(config)
		assertFalse(AutoMinerOptions.engine.forcedRotation)
		assertEquals(null, AutoMinerOptions.wishedShaft)
		AutoMinerOptions.apply(BridgeConfig())
	}

	@Test
	fun `the way back to the vein warps unless that is off`() {
		val config = BridgeConfig()
		AutoMinerOptions.apply(config)
		assertTrue(AutoMinerOptions.warpsBack)
		config.autoMinerWarpsBack = false
		AutoMinerOptions.apply(config.copy())
		assertFalse(AutoMinerOptions.warpsBack)
		AutoMinerOptions.apply(BridgeConfig())
	}
}

class AutoMinerTargetsTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	@Test
	fun `gemstones are targets only in the Crystal Hollows and the Glacite area`() {
		val ruby = HypixelOres.GEMSTONE_PREFIX + "red"
		val families = setOf("mithril", ruby)
		assertFalse(ruby in AutoMinerTargets.usable(families, IslandType.DWARVEN_MINES, glacite = false))
		assertTrue("mithril" in AutoMinerTargets.usable(families, IslandType.DWARVEN_MINES, glacite = false))
		assertTrue(ruby in AutoMinerTargets.usable(families, IslandType.DWARVEN_MINES, glacite = true))
		assertTrue(ruby in AutoMinerTargets.usable(families, IslandType.CRYSTAL_HOLLOWS, glacite = false))
	}
}
