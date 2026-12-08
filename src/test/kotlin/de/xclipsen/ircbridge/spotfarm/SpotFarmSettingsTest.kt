package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.BridgeConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpotFarmSettingsTest {
	@Test
	fun `every slider reads the defaults inside its range and keeps them through normalization`() {
		val config = BridgeConfig()
		for (slider in SpotFarmSlider.entries) {
			val value = slider.get(config)
			assertTrue(value in slider.min..slider.max, "$slider default $value in ${slider.min}..${slider.max}")
			slider.set(config, value)
		}
		val normalized = config.copy().also(SpotFarmOptions::clampValues)
		for (slider in SpotFarmSlider.entries) assertEquals(slider.get(normalized), slider.get(config), "$slider survives normalization")
		assertEquals(30, SpotFarmSlider.ATTACK_RANGE.get(config), "3.0 blocks in tenths")
		assertEquals(100, SpotFarmSlider.ALERT_VOLUME.get(config), "volume 1.0 in hundredths")
	}

	@Test
	fun `values snap to the step and the ends of the range stay reachable`() {
		assertEquals(1, SpotFarmSlider.BREAK_MIN.snap(2), "the minimum of a stepped range")
		assertEquals(5, SpotFarmSlider.BREAK_MIN.snap(3))
		assertEquals(600, SpotFarmSlider.BREAK_MIN.snap(9_999))
		assertEquals(150, SpotFarmSlider.MANA_RESERVE.snap(170))
		assertEquals(0, SpotFarmSlider.MANA_RESERVE.valueAt(0.0f))
		assertEquals(SpotFarmOptions.MAX_MANA_RESERVE, SpotFarmSlider.MANA_RESERVE.valueAt(1.0f))
		assertEquals(SpotFarmSlider.ALERT_PITCH.min, SpotFarmSlider.ALERT_PITCH.valueAt(-1.0f), "progress is clamped")
		assertEquals(SpotFarmOptions.MAX_TELEPORT_MIN_DISTANCE, SpotFarmSlider.TELEPORT_MIN_DISTANCE.valueAt(2.0f))
	}

	@Test
	fun `arrow keys step and stop at the ends`() {
		val config = BridgeConfig()
		SpotFarmSlider.MANA_RESERVE.step(config, 1)
		assertEquals(50, config.spotFarmManaReserve)
		SpotFarmSlider.MANA_RESERVE.step(config, -1)
		SpotFarmSlider.MANA_RESERVE.step(config, -1)
		assertEquals(0, config.spotFarmManaReserve)
		SpotFarmSlider.ATTACK_RANGE.step(config, 1)
		assertEquals(3.1, config.spotFarmAttackRange, 1e-9)
		config.spotFarmWeaponSlot = 9
		SpotFarmSlider.WEAPON_SLOT.step(config, 1)
		assertEquals(9, config.spotFarmWeaponSlot)
		SpotFarmSlider.ALERT_PITCH.set(config, 35)
		assertEquals(0.35f, config.spotFarmFailsafeAlertSoundPitch)
	}

	@Test
	fun `paired minimum and maximum sliders push each other`() {
		val config = BridgeConfig()
		SpotFarmSlider.MIN_CPS.set(config, 15)
		assertEquals(15, config.spotFarmMinCps)
		assertEquals(15, config.spotFarmMaxCps)
		SpotFarmSlider.MAX_CPS.set(config, 4)
		assertEquals(4, config.spotFarmMinCps)
		SpotFarmSlider.BREAK_EVERY_MAX.set(config, 10)
		assertEquals(10, config.spotFarmBreakEveryMinMinutes)
		SpotFarmSlider.BREAK_MIN.set(config, 300)
		assertEquals(300, config.spotFarmBreakMaxSeconds)
	}

	@Test
	fun `sliders follow the options they belong to`() {
		val config = BridgeConfig()
		assertTrue(SpotFarmSlider.TELEPORT_MIN_DISTANCE.enabled(config), "Teleport Shortcuts is on by default")
		config.spotFarmTeleports = false
		assertFalse(SpotFarmSlider.TELEPORT_MIN_DISTANCE.enabled(config))
		assertFalse(SpotFarmSlider.MANA_RESERVE.enabled(config))
		assertFalse(SpotFarmSlider.CROWD_PLAYERS.enabled(config), "Lobby Hop is off by default")
		assertFalse(SpotFarmSlider.NEARBY_SECONDS.enabled(config))
		config.spotFarmFailsafeAlertEnabled = false
		assertFalse(SpotFarmSlider.ALERT_VOLUME.enabled(config))
		assertTrue(SpotFarmSlider.WEAPON_SLOT.enabled(config))
	}

	@Test
	fun `values read with their unit`() {
		val config = BridgeConfig()
		assertEquals("Slot 1", SpotFarmSlider.WEAPON_SLOT.text(config, 1))
		assertEquals("None", SpotFarmSlider.MANA_RESERVE.text(config, 0))
		assertEquals("250 mana", SpotFarmSlider.MANA_RESERVE.text(config, 250))
		assertEquals("Off", SpotFarmSlider.KILL_LIMIT.text(config, 0))
		assertEquals("10 blocks", SpotFarmSlider.TELEPORT_MIN_DISTANCE.text(config, 10))
		assertEquals("4.5 (melee 3.0)", SpotFarmSlider.ATTACK_RANGE.text(config, 45), "a left click reaches 3 blocks")
		config.spotFarmAttackMode = SpotFarmAttackMode.RIGHT_CLICK
		assertEquals("4.5 blocks", SpotFarmSlider.ATTACK_RANGE.text(config, 45))
		assertEquals("0.35", SpotFarmSlider.ALERT_PITCH.text(config, 35))
		assertEquals("1 player", SpotFarmSlider.CROWD_PLAYERS.text(config, 1))
	}
}
