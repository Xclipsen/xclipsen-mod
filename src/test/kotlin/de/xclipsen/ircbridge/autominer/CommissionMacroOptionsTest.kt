package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.BridgeConfig
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CommissionMacroOptionsTest {
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	@Test
	fun `normalize brings the Commission Macro's settings into range`() {
		val config = BridgeConfig().apply {
			commissionMacroLookSpeedPercent = 1
			commissionMacroIdleTimeoutSeconds = 100_000
			commissionMacroFailsafePlayerRadius = 500
			commissionMacroMineshaftSoundVolume = Float.NaN
			commissionMacroFailsafeAlertSoundPitch = 9f
		}
		CommissionMacroOptions.normalize(config)
		assertEquals(AutoMinerOptions.MIN_LOOK_SPEED_PERCENT, config.commissionMacroLookSpeedPercent)
		assertEquals(AutoMinerOptions.MAX_IDLE_TIMEOUT_SECONDS, config.commissionMacroIdleTimeoutSeconds)
		assertEquals(AutoMinerOptions.MAX_PLAYER_RADIUS, config.commissionMacroFailsafePlayerRadius)
		assertEquals(AutoMinerOptions.DEFAULT_PORTAL_SOUND_VOLUME, config.commissionMacroMineshaftSoundVolume)
		assertEquals(2f, config.commissionMacroFailsafeAlertSoundPitch)
	}

	@Test
	fun `each module has its own engine settings`() {
		val config = BridgeConfig().apply {
			autoMinerLookSpeedPercent = 60
			autoMinerFailsafePlayerNearby = true
			commissionMacroLookSpeedPercent = 150
			commissionMacroFailsafePlayerNearby = false
			commissionMacroStopAtMineshaft = false
			commissionMacroEtherwarp = false
		}
		AutoMinerOptions.apply(config)
		CommissionMacroOptions.apply(config)
		try {
			assertEquals("Auto Miner", AutoMinerOptions.engine.label)
			assertEquals("Commission Macro", CommissionMacroOptions.engine.label)
			assertTrue(AutoMinerOptions.engine.playerRadius > 0.0)
			assertEquals(0.0, CommissionMacroOptions.engine.playerRadius)
			assertTrue(CommissionMacroOptions.engine.lookSpeed > AutoMinerOptions.engine.lookSpeed)
			assertFalse(CommissionMacroOptions.stopAtMineshaft)
			assertFalse(CommissionMacroOptions.etherwarp)
		} finally {
			AutoMinerOptions.apply(BridgeConfig())
			CommissionMacroOptions.apply(BridgeConfig())
		}
	}

	@Test
	fun `the macro stops at a Mineshaft and claims with the pigeon by default`() {
		val config = BridgeConfig()
		assertFalse(config.commissionMacroModuleEnabled)
		assertTrue(config.commissionMacroStopAtMineshaft)
		assertTrue(config.commissionMacroPigeonClaim)
		assertTrue(config.commissionMacroEtherwarp)
		val copy = config.copy().apply { commissionMacroStopAtMineshaft = false }
		assertTrue(config.commissionMacroStopAtMineshaft)
		assertFalse(copy.commissionMacroStopAtMineshaft)
	}
}
