package de.xclipsen.ircbridge.autominer

import com.google.gson.Gson
import de.xclipsen.ircbridge.BridgeConfig
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RouteMinerOptionsTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private fun read(json: String): BridgeConfig = Gson().fromJson(json, BridgeConfig::class.java).also(RouteMinerOptions::normalize)

	@Test
	fun `off by default, with Umber and Tungsten ticked`() {
		val config = read("{}")
		assertFalse(config.routeMinerModuleEnabled)
		assertEquals(setOf("umber", "tungsten"), config.routeMinerOres)
		assertTrue(config.routeMinerMineshaftAlertEnabled)
	}

	@Test
	fun `the ticked ores survive the file, unknown ones go`() {
		val config = BridgeConfig().apply { routeMinerOres = linkedSetOf("ruby", "umber") }
		assertEquals(setOf("umber", "ruby"), read(Gson().toJson(config)).routeMinerOres)
		assertEquals(setOf("jade"), read("""{"routeMinerOres": ["jade", "mithril", null]}""").routeMinerOres)
		assertEquals(emptySet<String>(), read("""{"routeMinerOres": []}""").routeMinerOres, "none ticked stays none")
		assertEquals(setOf("umber", "tungsten"), read("""{"routeMinerOres": null, "routeMinerBuiltRoute": null}""").routeMinerOres)
	}

	@Test
	fun `a copy has its own ores`() {
		val config = BridgeConfig()
		val copy = config.copy().apply { routeMinerOres.add("ruby") }
		assertFalse("ruby" in config.routeMinerOres)
		assertTrue("ruby" in copy.routeMinerOres)
	}

	@Test
	fun `the settings come into range and reach the engine`() {
		val config = BridgeConfig().apply {
			routeMinerLookSpeedPercent = 1
			routeMinerIdleTimeoutSeconds = 100_000
			routeMinerMineshaftSoundVolume = Float.NaN
			routeMinerFailsafeAlertSoundPitch = 9f
			routeMinerFailsafeRotation = false
			routeMinerOres = linkedSetOf("ruby")
		}
		RouteMinerOptions.normalize(config)
		assertEquals(AutoMinerOptions.MIN_LOOK_SPEED_PERCENT, config.routeMinerLookSpeedPercent)
		assertEquals(AutoMinerOptions.MAX_IDLE_TIMEOUT_SECONDS, config.routeMinerIdleTimeoutSeconds)
		assertEquals(AutoMinerOptions.DEFAULT_PORTAL_SOUND_VOLUME, config.routeMinerMineshaftSoundVolume)
		assertEquals(2f, config.routeMinerFailsafeAlertSoundPitch)
		RouteMinerOptions.apply(config)
		try {
			assertEquals("Route Miner", RouteMinerOptions.engine.label)
			assertFalse(RouteMinerOptions.engine.forcedRotation)
			assertEquals(listOf(RouteOre.RUBY), RouteMinerOptions.ores)
		} finally {
			RouteMinerOptions.apply(BridgeConfig())
		}
	}
}
